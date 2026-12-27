// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * One facade per entity, as Paper has one entity object: every lookup of an entity in its world
 * answers the facade the plugins already hold while one does. The facade of an entity an
 * event or a lookup hands out (but {@link #passing}) watches its removal ({@code entities.watch_removal}, 1.22): when the
 * server removes or unloads it, the facade keeps its last state ({@link VEntityCommon#keepRemoved})
 * and answers from it, as Paper's removed entity answers its fields (not one moved to another
 * world: it lives on). A facade no plugin holds any more is dropped and its watch
 * ends; a removed one leaves the cache (a later lookup of its UUID is a new entity, as on Paper).
 */
final class Facades {
    private Facades() {}

    /** Whether the server watches removals for the layer (entities 1.22). */
    private static final boolean WATCH =
            !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 22).equals(MemorySegment.NULL);

    /** A facade by its entity, held weakly: the plugins' references keep it. */
    private static final class Ref extends WeakReference<VEntity> {
        final UUID uuid;
        /** Whether its entity's removal is watched. */
        final boolean watched;

        Ref(VEntity e, boolean watched) {
            super(e, GONE);
            this.uuid = e.uuid;
            this.watched = watched;
        }
    }

    private static final ReferenceQueue<VEntity> GONE = new ReferenceQueue<>();
    private static final ConcurrentHashMap<UUID, Ref> BY_UUID = new ConcurrentHashMap<>();

    /** Whether the layer heard {@code ENTITY_WORLD_CHANGE} for watched removals already. */
    private static volatile boolean subscribed;

    /**
     * The facade of the entity in {@code world} plugins may already hold, when it fits: of that
     * world, not removed, and of the type asked for ({@code null}: any). Null otherwise.
     */
    static VEntity cached(VWorld world, UUID uuid, EntityType type) {
        Ref ref = BY_UUID.get(uuid);
        VEntity e = ref == null ? null : ref.get();
        // not an entity made before its spawn (createEntity, a spawn consumer's): its events
        // read the spawned entity
        if (e == null || e.world != world || e.removedData != null || e.draft != null) {
            return null;
        }
        if (type == null || e.knownType == type) {
            return e;
        }
        return e.knownType == null
                        && type.getEntityClass() != null
                        && type.getEntityClass().isInstance(e)
                ? e
                : null;
    }

    /** {@code e}, the new facade of its entity: the one later lookups answer. */
    static VEntity put(VEntity e) {
        sweep();
        Ref before = BY_UUID.get(e.uuid);
        BY_UUID.put(e.uuid, new Ref(e, before != null && before.watched));
        return e;
    }

    /**
     * {@code e}, a facade an event or a lookup hands to plugins, which may keep it: its
     * removal is watched from now on (a facade of a bulk lookup, such as {@code getEntities}, only
     * once a plugin asks it for more than its place: {@link VEntityBase#checkReadable}).
     */
    static <E extends org.bukkit.entity.Entity> E watch(E e) {
        if (e instanceof VEntity v && !v.watched) {
            v.watched = true;
            watchNow(v);
        }
        return e;
    }

    /** Whether it is of a kind that comes and goes by the hundreds and that plugins do not keep. */
    private static boolean passing(VEntity v) {
        return switch (v.knownType) {
            case null -> !(v instanceof org.bukkit.entity.LivingEntity);
            case ITEM, EXPERIENCE_ORB, FALLING_BLOCK, TNT, AREA_EFFECT_CLOUD, LIGHTNING_BOLT -> true;
            default -> v instanceof org.bukkit.entity.Projectile;
        };
    }

    private static void watchNow(VEntity v) {
        if (!WATCH || passing(v) || v instanceof org.bukkit.entity.Player || v.knownType == EntityType.PLAYER) {
            return;
        }
        Ref ref = BY_UUID.get(v.uuid);
        if (ref == null || ref.watched || ref.get() != v || !subscribe()) {
            return;
        }
        var s = Native.scratch();
        if (SoulEntities.watch_removal(Native.plugin, s.uuid(v.uuid), 1) == org.openbukkit.abi.SoulCore.STATUS_OK
                && !BY_UUID.replace(v.uuid, ref, new Ref(v, true))) {
            // another facade took its place meanwhile: it is not watched
            unwatch(v.uuid);
        }
    }

    /**
     * The entity {@code v}, made outside the world (a spawn consumer's), is in it now: lookups find
     * the object the plugin got, and its removal is watched.
     */
    static void added(VEntity v) {
        put(v);
        v.watched = false;
        watch(v);
    }

    /** The entity {@code v}, made outside the world, got the UUID {@code to} with the data a plugin loaded into it. */
    static void renamed(VEntity v, UUID to) {
        BY_UUID.computeIfPresent(v.uuid, (uuid, ref) -> ref.get() == v ? null : ref);
        v.uuid = to;
    }

    /** The entity of the facade {@code v} goes on in another world: lookups there find the same object, as on Paper. */
    static void moving(VEntity v) {
        v.watched = false; // the server forgot the watch
        BY_UUID.put(v.uuid, new Ref(v, false));
    }

    /**
     * A plugin hid the entity from a player (or showed it one): its removal is watched, as the
     * hide ends with it ({@link VPlayerViews#removed}).
     */
    static void watchHidden(org.bukkit.entity.Entity e) {
        if (WATCH && !(e instanceof org.bukkit.entity.Player) && subscribe()) {
            var s = Native.scratch();
            SoulEntities.watch_removal(Native.plugin, s.uuid(e.getUniqueId()), 1);
        }
    }

    /** Ends the server's watch of an entity's removal, unless a hide still needs it. */
    private static void unwatch(UUID uuid) {
        if (!VPlayerViews.told(uuid)) {
            var s = Native.scratch();
            SoulEntities.watch_removal(Native.plugin, s.uuid(uuid), 0);
        }
    }

    /**
     * The server is about to remove the entity: its cached facade keeps its state now and leaves
     * the cache (the server forgot the watch). The facade, null when none.
     */
    static VEntity removing(UUID uuid) {
        Ref ref = BY_UUID.remove(uuid);
        return ref == null ? null : ref.get();
    }

    /** The facades of entities in {@code world} that plugins may hold. */
    static java.util.List<VEntity> of(VWorld world) {
        java.util.List<VEntity> all = new java.util.ArrayList<>();
        for (Ref ref : BY_UUID.values()) {
            VEntity e = ref.get();
            if (e != null && e.world == world && e.removedData == null && e.draft == null) all.add(e);
        }
        return all;
    }

    /** Whether plugins may hold a facade of the entity. */
    static boolean held(UUID uuid) {
        Ref ref = BY_UUID.get(uuid);
        return ref != null && ref.get() != null;
    }

    /** Ends the watches of facades no plugin holds any more. */
    private static void sweep() {
        for (Object o = GONE.poll(); o != null; o = GONE.poll()) {
            Ref ref = (Ref) o;
            if (BY_UUID.remove(ref.uuid, ref) && ref.watched) {
                unwatch(ref.uuid);
            }
        }
    }

    /** Subscribes {@code ENTITY_WORLD_CHANGE} (resting while no listener hears it): watched removals reach the layer through it. */
    private static boolean subscribe() {
        if (!subscribed) {
            subscribed = Events.need(SoulEvents.EVENT_ENTITY_WORLD_CHANGE);
        }
        return subscribed;
    }
}
