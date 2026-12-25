// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;
import static org.openbukkit.WorldEvents.NIL;
import static org.openbukkit.WorldEvents.block;
import static org.openbukkit.WorldEvents.blocks;
import static org.openbukkit.WorldEvents.count;
import static org.openbukkit.WorldEvents.entity;
import static org.openbukkit.WorldEvents.items;
import static org.openbukkit.WorldEvents.key;
import static org.openbukkit.WorldEvents.pos;

import java.lang.foreign.MemorySegment;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.openbukkit.abi.*;

/** The events of an explosion: which blocks it takes and how likely they drop. */
final class ExplodeEvents extends WorldEvents.Cancellable {
    private final List<Block> list;
    private final List<Block> original;
    /** The blocks this event took out ({@link Followed#keep}). */
    private final boolean[] taken;

    /** Whether a dragon flies through the blocks: they drop with the yield a plugin sets. */
    private final boolean flight;

    /** Whether it is the event of the blocks after the damage ({@link #blast}). */
    private final boolean blast;

    /** The yield the server's event holds now; only the event after the damage takes one. */
    private float yield;

    /** The last explosion event of this thread, for the answer of {@code createExplosion}. */
    private static final ThreadLocal<Event> LAST = new ThreadLocal<>();

    ExplodeEvents(MemorySegment e, Event event, List<Block> list, boolean flight, boolean blast) {
        super(e, event);
        this.flight = flight;
        this.blast = blast;
        this.yield = yieldOf(event);
        LAST.set(event);
        this.list = list;
        this.original = List.copyOf(list);
        this.taken = new boolean[original.size()];
    }

    private MemorySegment destroy() {
        return items(header, flagsAt(), flagSize());
    }

    private int flags() {
        return Math.min(original.size(), count(header, flagsAt()));
    }

    /** The flags of the older event are bytes. */
    private int flagSize() {
        return blast ? 4 : 1;
    }

    private long flagsAt() {
        return blast ? SoulEvents.ExplosionBlocksEvent.destroy : SoulEvents.ExplodeEvent.destroy;
    }

    /**
     * The server's event: Paper calls its own after the damage, only where the explosion takes or
     * triggers blocks. Older servers have only the one before the damage.
     */
    static int kind() {
        return SoulEvents.hostMinor() >= 73 ? SoulEvents.EVENT_EXPLOSION_BLOCKS : SoulEvents.EVENT_ENTITY_EXPLODE;
    }

    /** Runs {@code explosion}; whether no listener cancelled its event (Paper's {@code createExplosion}). */
    static boolean uncancelled(java.util.function.BooleanSupplier explosion) {
        Event outer = LAST.get();
        LAST.remove();
        try {
            return explosion.getAsBoolean()
                    && !(LAST.get() instanceof org.bukkit.event.Cancellable c && c.isCancelled());
        } finally {
            if (outer == null) LAST.remove();
            else LAST.set(outer);
        }
    }

    private static float yieldOf(Event event) {
        return event instanceof EntityExplodeEvent e ? e.getYield() : ((BlockExplodeEvent) event).getYield();
    }

    /** The event of the blocks, after the damage. */
    static ExplodeEvents blast(MemorySegment e) {
        VWorld w = world(e, SoulEvents.ExplosionBlocksEvent.world);
        if (w == null) {
            return null;
        }
        UUID sourceId = uuid(e, SoulEvents.ExplosionBlocksEvent.source);
        boolean byEntity = !sourceId.equals(NIL);
        if (!Events.listens(byEntity ? EntityExplodeEvent.class : BlockExplodeEvent.class)) {
            return null;
        }
        List<Block> list = blocks(w, e, SoulEvents.ExplosionBlocksEvent.blocks);
        ExplosionResult result = switch (e.get(JAVA_INT, SoulEvents.ExplosionBlocksEvent.effect)) {
            case SoulEvents.EXPLOSION_EFFECT_DESTROY_WITH_DECAY -> ExplosionResult.DESTROY_WITH_DECAY;
            case SoulEvents.EXPLOSION_EFFECT_TRIGGER -> ExplosionResult.TRIGGER_BLOCK;
            default -> ExplosionResult.DESTROY;
        };
        float yield = e.get(JAVA_FLOAT, SoulEvents.ExplosionBlocksEvent.drop_chance);
        Event event;
        if (byEntity) {
            Entity source = entity(w, sourceId, key(e, SoulEvents.ExplosionBlocksEvent.source_kind));
            if (source == null) {
                return null;
            }
            event = new EntityExplodeEvent(source, place(w, source, e), list, yield, result);
        } else {
            int[] p = pos(e, SoulEvents.ExplosionBlocksEvent.source_pos);
            int state = e.get(JAVA_INT, SoulEvents.ExplosionBlocksEvent.source_state);
            event = new BlockExplodeEvent(
                    block(w, p), VBlockState.create(w, p[0], p[1], p[2], Math.max(state, 0)), list, yield, result);
        }
        return new ExplodeEvents(e, event, list, false, true);
    }

    /** Where the source is; the centre for one that is gone (an end crystal). */
    private static Location place(VWorld w, Entity source, MemorySegment e) {
        Location at = null;
        try {
            at = source.getLocation();
        } catch (RuntimeException gone) {
            // the centre
        }
        if (at != null && at.getWorld() != null) {
            return at;
        }
        long c = SoulEvents.ExplosionBlocksEvent.center;
        return new Location(
                w,
                e.get(JAVA_DOUBLE, c + SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, c + SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, c + SoulCore.Vec3.z));
    }

    /** Blocks another plugin of the server keeps are not in the event's list, those it gives back are again. */
    @Override
    void stage(EventPriority p) {
        MemorySegment destroy = destroy();
        Set<Block> kept = null;
        for (int i = 0, n = flags(); i < n; i++) {
            if (Followed.restored(destroy, flagSize(), i, taken)) {
                list.add(original.get(i));
            } else if (!Followed.on(destroy, flagSize(), i) && !taken[i]) {
                if (kept == null) kept = new HashSet<>();
                kept.add(original.get(i));
            }
        }
        if (kept != null) list.removeIf(kept::contains);
        super.stage(p);
    }

    /** The event before the damage, of servers without {@link #blast}. */
    static ExplodeEvents of(MemorySegment e) {
        VWorld w = world(e, SoulEvents.ExplodeEvent.world);
        if (w == null) {
            return null;
        }
        float radius = e.get(JAVA_FLOAT, SoulEvents.ExplodeEvent.radius);
        List<Block> list = blocks(w, e, SoulEvents.ExplodeEvent.blocks);
        ExplosionResult result =
                (e.get(JAVA_INT, SoulEvents.ExplodeEvent.flags) & SoulWorlds.EXPLODE_FLAG_BREAK_BLOCKS) != 0
                        ? ExplosionResult.DESTROY
                        : ExplosionResult.KEEP;
        Entity source = entity(w, uuid(e, SoulEvents.ExplodeEvent.source), null);
        // The blocks a dragon flies through come with a radius of 0: they drop nothing.
        boolean flight = source instanceof org.bukkit.entity.EnderDragon && radius == 0;
        if (!flight && result == ExplosionResult.DESTROY && radius > 0 && decays(w, source)) {
            result = ExplosionResult.DESTROY_WITH_DECAY;
        }
        float yield = flight ? 0 : result == ExplosionResult.DESTROY_WITH_DECAY ? 1.0f / radius : 1.0f;
        Event event;
        if (source != null) {
            if (!Events.listens(EntityExplodeEvent.class)) {
                return null;
            }
            long c = SoulEvents.ExplodeEvent.center;
            Location center = new Location(
                    w,
                    e.get(JAVA_DOUBLE, c + SoulCore.Vec3.x),
                    e.get(JAVA_DOUBLE, c + SoulCore.Vec3.y),
                    e.get(JAVA_DOUBLE, c + SoulCore.Vec3.z));
            if (source instanceof org.bukkit.entity.TNTPrimed) {
                // primed TNT explodes a sixteenth of its height above its feet; the event has its location
                try {
                    center.subtract(0, source.getHeight() * 0.0625, 0);
                } catch (RuntimeException ex) {
                    // its size is not readable any more: the explosion's centre
                }
            }
            event = new EntityExplodeEvent(source, center, list, yield, result);
        } else {
            // Paper asks only about an explosion that takes blocks.
            if (result == ExplosionResult.KEEP || !Events.listens(BlockExplodeEvent.class)) {
                return null;
            }
            int[] p = pos(e, SoulEvents.ExplodeEvent.source_pos);
            int state = e.get(JAVA_INT, SoulEvents.ExplodeEvent.source_state);
            event = new BlockExplodeEvent(
                    block(w, p), VBlockState.create(w, p[0], p[1], p[2], Math.max(state, 0)), list, yield, result);
        }
        return new ExplodeEvents(e, event, list, flight, false);
    }

    /**
     * Whether the blocks of an explosion drop only by chance (yield {@code 1 / radius}): the
     * game rule of its kind, TNT's, a mob's or a block's (beds, anchors, end crystals).
     */
    static boolean decays(VWorld w, Entity source) {
        org.bukkit.GameRule<Boolean> rule = source instanceof org.bukkit.entity.TNTPrimed
                        || source instanceof org.bukkit.entity.minecart.ExplosiveMinecart
                ? org.bukkit.GameRules.TNT_EXPLOSION_DROP_DECAY
                : source == null || source instanceof org.bukkit.entity.EnderCrystal
                        ? org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY
                        : org.bukkit.GameRules.MOB_EXPLOSION_DROP_DECAY;
        Boolean on = w.getGameRuleValue(rule);
        return on == null ? rule != org.bukkit.GameRules.TNT_EXPLOSION_DROP_DECAY : on;
    }

    /**
     * The yield, and blocks plugins removed from the list are kept: their entries of {@code destroy} become 0
     * (the native explosion only takes away; blocks plugins add are not blown up).
     */
    @Override
    void after() {
        if (flight) {
            float yield = ((EntityExplodeEvent) event).getYield();
            header.set(JAVA_FLOAT, SoulEvents.ExplodeEvent.radius, yield > 0 ? 1.0f / yield : 0);
        } else if (blast && yieldOf(event) != yield) {
            yield = yieldOf(event);
            header.set(JAVA_FLOAT, SoulEvents.ExplosionBlocksEvent.drop_chance, Math.clamp(yield, 0, 1));
        }
        boolean whole = list.equals(original);
        if (whole && !changed) {
            return;
        }
        changed = true;
        Set<Block> left = whole ? null : new HashSet<>(list);
        MemorySegment destroy = destroy();
        for (int i = 0, n = flags(); i < n; i++) {
            Followed.keep(destroy, flagSize(), i, whole || left.contains(original.get(i)), taken);
        }
    }

    /** Whether listeners changed the list before. */
    private boolean changed;
}
