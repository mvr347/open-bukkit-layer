// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Entities plugins hold that left the world with their chunk. As on Paper they are the same ones
 * while the chunk is in memory (entities 1.35): a removal counts, what a plugin changes is saved with
 * the chunk (1.36, {@link #open}), and once the chunk loads again the object is valid again. After that
 * an entity loaded again is another one.
 *
 * <p>An entity whose whole world was unloaded stays valid, as on Paper, until a plugin removes it
 * ({@link #worldLeft}): what a plugin does with it stays in the object and reaches no world and no file.
 *
 * <p>Not saved: a change by another thread, and one in an event whose place does not let go of the world.
 */
final class UnloadedEntities {
    private UnloadedEntities() {}

    /** {@code Entity.remove}: the entity does not come back with its chunk; when it is too late only the event is called. */
    static void remove(VEntityCommon e) {
        VEntityCommon last = kept(e);
        if (last == null) return;
        PaperRefusals.syncEvent("EntityRemoveEvent");
        rides(last, null, List.of());
        last.removeAsked = true;
        ApiEvents.removedOutsideWorld(e);
        if (worldLeft(e)) return;
        if (SoulEntities.hostMinor() >= 35 && !removeStored(last)) {
            // An event whose place does not let go of the world: once it is over.
            Layer.server.scheduler.onMain(() -> {
                if (last.goneNow() || !inMemory(last)) {
                    removeStored(last);
                } else {
                    // loaded again meanwhile
                    SoulEntities.remove(Ctx.current(), Native.scratch().uuid(last.uuid));
                }
            });
        }
    }

    /** Takes the entity out of its chunk's stored ones; false where this thread's callback may not. */
    private static boolean removeStored(VEntityCommon e) {
        var s = Native.scratch();
        int status = SoulEntities.remove_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid), s.alloc(4));
        return status != SoulCore.STATUS_WRONG_OWNER;
    }

    /** The facade that keeps the state of the entity, which left with its chunk and no plugin removed since; else null. */
    private static VEntityCommon kept(VEntityCommon e) {
        VEntityCommon last = e.life != 0 ? e : VEntityCommon.REMOVED.get(e.uuid);
        return last != null && last.removedData == e.removedData && last.life != 0 && !last.removeAsked ? last : null;
    }

    /** Whether {@code e} left with its chunk and was not removed: what it holds is still in it, not dropped. */
    static boolean left(Entity e) {
        return e instanceof VEntity v && v.removedData != null && kept(v) != null;
    }

    /** Whether the server has the entity as the same one, stored with its chunk or in the world again. */
    private static boolean inMemory(VEntityCommon e) {
        if (SoulEntities.hostMinor() < 35) return false;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SoulEntities.is_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid), out) == SoulCore.STATUS_OK
                && out.get(JAVA_INT, 0) != 0;
    }

    /** Whether the entity out of its world is not dead: Paper's is not while its chunk is only hidden. */
    static boolean alive(VEntityCommon e) {
        return kept(e) != null
                && !(e instanceof org.bukkit.entity.LivingEntity living && !(living.getHealth() > 0))
                && (worldLeft(e) || inMemory(e));
    }

    /** Whether the entity was in its world when that was unloaded. */
    static boolean worldLeft(VEntityBase e) {
        return e instanceof VEntity v && v.removedData != null && v.kept(VEntityBase.KEPT_WORLD_LEFT, 0) != 0;
    }

    /** {@code world} is about to be unloaded: reads what the entities plugins hold keep if it is ({@link #left}). */
    static void leaving(VWorld world) {
        List<VEntityCommon> hidden;
        synchronized (VEntityCommon.REMOVED) {
            hidden = new ArrayList<>(VEntityCommon.REMOVED.values());
        }
        for (VEntityCommon e : hidden) {
            if (e.world == world && e.removedData != null) sameAgain(e); // nobody asked since its chunk loaded again
        }
        List<Runnable> keeps = new ArrayList<>();
        var seen = new java.util.HashSet<UUID>();
        boolean more = true;
        while (more) { // a read may hand out who rides whom
            more = false;
            for (VEntity e : Facades.of(world)) {
                if (!seen.add(e.uuid)) continue;
                more = true;
                Runnable keep = leaving(e);
                if (keep != null) keeps.add(keep);
            }
        }
        world.leaving = keeps;
    }

    private static Runnable leaving(VEntity e) {
        try {
            if (e instanceof org.bukkit.entity.Player || e.goneNow()) return null;
            e.getLocation();
            boolean living = e instanceof org.bukkit.entity.LivingEntity;
            double health = living ? e.prop(SoulEntities.PROP_HEALTH, 0) : 0;
            Object[] now = e.dataNow();
            Entity vehicle = e.getVehicle();
            List<Entity> riders = e.getPassengers();
            return () -> {
                if (e.removedData != null) return; // a plugin removed it meanwhile
                if (living) e.keep(SoulEntities.PROP_HEALTH, health);
                e.keep(VEntityBase.KEPT_WORLD_LEFT, 1);
                e.keepData(now, true);
                rides(e, vehicle, riders);
            };
        } catch (IllegalStateException gone) {
            return null;
        }
    }

    /** The unloaded {@code world} is gone: the entities plugins hold answer from what {@link #leaving(VWorld)} read. */
    static void left(VWorld world) {
        List<Runnable> keeps;
        synchronized (world) {
            keeps = world.leaving;
            world.leaving = null;
        }
        if (keeps != null) keeps.forEach(Runnable::run);
    }

    /** Whether the entity is in the world again before its chunk left memory; its facade is valid again from now on. */
    static boolean sameAgain(VEntityCommon e) {
        if (e.life == 0 || e.removeAsked || !Ctx.mine() || !inMemory(e) || e.goneNow()) return false;
        e.life = 0;
        e.removedGoals = null;
        e.removedRiders = null;
        e.removedVehicle = null;
        e.leftFirst = null;
        e.lastEpoch = -1;
        VEntityCommon.REMOVED.remove(e.uuid, e);
        e.removedData = null;
        Facades.added((VEntity) e);
        return true;
    }

    /** The facade of the entity {@code uuid} from before its chunk was hidden, when it is that one again ({@link #sameAgain}). */
    static VEntity backAgain(VWorld world, UUID uuid) {
        return VEntityCommon.REMOVED.get(uuid) instanceof VEntity v
                        && v.world == world
                        && v.removedData != null
                        && sameAgain(v)
                ? v
                : null;
    }

    /**
     * Before a plugin's write to {@code self} ({@link Impl}): when it is stored with its chunk, it is in
     * the world until {@link #close}, and the write goes to the facade returned too. Null for any other
     * entity; one that is in the world again is valid from here on.
     */
    static VEntity open(Object self) {
        if (!(self instanceof VEntity e) || e.removedData == null || SoulEntities.hostMinor() < 36 || !Ctx.mine()) {
            return null;
        }
        VEntityCommon last = kept(e);
        if (last == null || again(e, last)) return null;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulEntities.open_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid), out);
        return status == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0 ? VEntityBase.another(e) : null;
    }

    /**
     * Ends {@link #open}: the entity is stored as the write left it. True when it is in the world now
     * (moved into a loaded chunk): its own facade has the write already.
     */
    static boolean close(Object self) {
        VEntity e = (VEntity) self;
        var s = Native.scratch();
        SoulEntities.close_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid));
        // what the write's events handed out answers as the stored entity
        Facades.removing(e.uuid);
        VEntityCommon last = kept(e);
        return last != null && again(e, last);
    }

    /** {@link #sameAgain} of {@code last}, which keeps the state for the facade {@code e} too. */
    private static boolean again(VEntity e, VEntityCommon last) {
        if (!sameAgain(last)) return false;
        if (e != last) {
            e.removedGoals = null;
            e.removedRiders = null;
            e.removedVehicle = null;
            e.lastEpoch = -1;
            e.removedData = null;
        }
        return true;
    }

    /**
     * The entity {@code self}, stored with its chunk, gets on, off or takes a rider: the stored one does
     * it, and {@code self} answers with whom it is then. False when it is not stored any more.
     */
    static boolean act(VEntityCommon self, java.util.function.Predicate<VEntity> what) {
        VEntity e = (VEntity) self;
        VEntityCommon last = e.removedData == null ? null : kept(e);
        VEntity live = open(e);
        if (live == null) return last != null && e.removedData == null && what.test(e);
        boolean done = false;
        Entity vehicle = null;
        List<Entity> riders = List.of();
        try {
            done = what.test(live);
            if (done) {
                vehicle = live.getVehicle();
                riders = live.getPassengers();
            }
        } finally {
            if (!close(e) && done) rides(last, vehicle, riders);
        }
        return done;
    }

    /** {@code passenger}, in the world or stored too, gets on the stored {@code vehicle}. */
    static boolean mount(VEntityCommon vehicle, Entity passenger) {
        VEntity rider = open(passenger);
        try {
            return act(vehicle, live -> live.addPassenger(rider != null ? rider : passenger));
        } finally {
            // after the vehicle, with which it is stored
            if (rider != null) close(passenger);
        }
    }

    /**
     * What {@code e}, out of its world, rides: as on Paper what it rode when its chunk was hidden, until
     * the chunk leaves memory, where everyone gets off. Its riders are settled with it.
     */
    static Entity vehicle(VEntityCommon e) {
        VEntityCommon last = kept(e);
        if (last == null || last.removedVehicle == null) return null;
        if (Ctx.mine() && !worldLeft(last) && !inMemory(last)) rides(last, null, List.of());
        return last.removedVehicle[0];
    }

    /** Keeps what the unloaded {@code last} rides and what rides it, on both sides. */
    static void rides(VEntityCommon last, Entity vehicle, List<Entity> riders) {
        if (last.removedVehicle == null) last.removedVehicle = new Entity[1];
        Entity before = last.removedVehicle[0];
        if (before != null && !before.equals(vehicle)) seats(before).remove(last);
        last.removedVehicle[0] = vehicle == null ? null : held(vehicle);
        if (last.removedVehicle[0] instanceof VEntity v && !seats(v).contains(last)) {
            if (v.removedRiders != null) {
                v.removedRiders.add(last);
            } else { // it leaves after its riders
                if (v.leftFirst == null) v.leftFirst = new ArrayList<>();
                v.leftFirst.add(last);
            }
        }
        for (Entity r : seats(last)) {
            if (!riders.contains(r) && r instanceof VEntity v && v.removedVehicle != null) v.removedVehicle[0] = null;
        }
        List<Entity> now = riders.stream().map(UnloadedEntities::held).toList();
        for (Entity r : now) {
            if (!(r instanceof VEntity v) || v.removedVehicle == null) continue;
            Entity old = v.removedVehicle[0];
            if (old != null && !old.equals(last)) seats(old).remove(r);
            v.removedVehicle[0] = last;
        }
        seats(last).clear();
        seats(last).addAll(now);
    }

    /** The kept riders of {@code e}; of one in the world a list nobody reads. */
    private static List<Entity> seats(Entity e) {
        List<Entity> riders = e instanceof VEntity v ? v.removedRiders : null;
        return riders != null ? riders : new ArrayList<>();
    }

    /** The facade that keeps the state of {@code e} when it is out of the world, else {@code e}. */
    private static Entity held(Entity e) {
        return VEntityCommon.REMOVED.get(e.getUniqueId()) instanceof VEntity v && v.removedData != null ? v : e;
    }

    /** A write of {@code e}'s equipment, inventory, attributes or persistent data: also to the stored entity. */
    static void change(Entity e, java.util.function.Consumer<VEntity> write) {
        VEntity live = open(e);
        if (live == null) return;
        try {
            write.accept(live);
        } finally {
            close(e);
        }
    }
}
