// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.WorldEvents.block;
import static org.openbukkit.WorldEvents.pos;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.event.block.BlockBreakBlockEvent;
import io.papermc.paper.event.block.BlockBreakProgressUpdateEvent;
import io.papermc.paper.event.block.BlockPreDispenseEvent;
import io.papermc.paper.event.block.CompostItemEvent;
import io.papermc.paper.event.block.PlayerShearBlockEvent;
import io.papermc.paper.event.block.TargetHitEvent;
import io.papermc.paper.event.entity.EntityCompostItemEvent;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.UUID;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulEvents;

/** The rest of {@link BlockSystemEvents}: blocks broken by blocks, digging progress, dispensers, shears, targets, composters. */
final class BlockSystemEventsMore {
    private BlockSystemEventsMore() {}

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_BLOCK_BREAK_BLOCK -> breakBlock(h.reinterpret(SoulEvents.BlockBreakBlockEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_BREAK_PROGRESS -> progress(h.reinterpret(SoulEvents.BreakProgressEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_PRE_DISPENSE -> preDispense(h.reinterpret(SoulEvents.PreDispenseEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_SHEAR_BLOCK -> shear(h.reinterpret(SoulEvents.ShearBlockEvent.SIZE));
            case SoulEvents.EVENT_TARGET_HIT -> target(h.reinterpret(SoulEvents.TargetHitEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DESTROY -> destroy(h.reinterpret(SoulEvents.BlockDestroyEvent.SIZE));
            case SoulEvents.EVENT_COMPOST_ITEM -> compost(h.reinterpret(SoulEvents.CompostEvent.SIZE));
            default -> WorldSystemEvents.create(kind, h);
        };
    }

    private static Events.State breakBlock(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.BlockBreakBlockEvent.world);
        if (w == null || !Events.listens(BlockBreakBlockEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.BlockBreakBlockEvent.pos));
        Block source = block(w, pos(e, SoulEvents.BlockBreakBlockEvent.source));
        List<ItemStack> drops = WorldEvents.stacks(e, SoulEvents.BlockBreakBlockEvent.drops);
        List<ItemStack> before = BlockSystemEvents.copy(drops);
        var event = new BlockBreakBlockEvent(block, source, drops);
        return EventStates.Fire.of(e, event, () -> {
            if (!event.getDrops().equals(before)) {
                WorldEvents.setStacks(e.get(ADDRESS, SoulEvents.BlockBreakBlockEvent.drops_out), event.getDrops());
            }
        });
    }

    private static Events.State progress(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.BreakProgressEvent.world);
        if (w == null || !Events.listens(BlockBreakProgressUpdateEvent.class)) {
            return null;
        }
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.BreakProgressEvent.entity), null);
        if (entity == null) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new BlockBreakProgressUpdateEvent(
                        block(w, pos(e, SoulEvents.BreakProgressEvent.pos)),
                        e.get(JAVA_FLOAT, SoulEvents.BreakProgressEvent.progress),
                        entity));
    }

    private static Events.State preDispense(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.PreDispenseEvent.world);
        if (w == null || !Events.listens(BlockPreDispenseEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new BlockPreDispenseEvent(
                        block(w, pos(e, SoulEvents.PreDispenseEvent.pos)),
                        WorldEvents.stack(e, SoulEvents.PreDispenseEvent.item),
                        e.get(JAVA_INT, SoulEvents.PreDispenseEvent.slot)));
    }

    private static Events.State shear(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.ShearBlockEvent.world);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.ShearBlockEvent.player));
        if (w == null || player == null || !Events.listens(PlayerShearBlockEvent.class)) {
            return null;
        }
        List<ItemStack> drops = WorldEvents.stacks(e, SoulEvents.ShearBlockEvent.drops);
        List<ItemStack> before = BlockSystemEvents.copy(drops);
        EquipmentSlot hand =
                e.get(JAVA_INT, SoulEvents.ShearBlockEvent.hand) == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var event = new PlayerShearBlockEvent(
                player,
                block(w, pos(e, SoulEvents.ShearBlockEvent.pos)),
                WorldEvents.stack(e, SoulEvents.ShearBlockEvent.item),
                hand,
                drops);
        return EventStates.Fire.of(e, event, () -> {
            if (!event.getDrops().equals(before)) {
                WorldEvents.setStacks(e.get(ADDRESS, SoulEvents.ShearBlockEvent.drops_out), event.getDrops());
            }
        });
    }

    private static Events.State target(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.TargetHitEvent.world);
        if (w == null || !Events.listens(TargetHitEvent.class)) {
            return null;
        }
        if (!(WorldEvents.entity(w, uuid(e, SoulEvents.TargetHitEvent.projectile), null)
                instanceof Projectile projectile)) {
            return null;
        }
        var event = new TargetHitEvent(
                projectile,
                block(w, pos(e, SoulEvents.TargetHitEvent.pos)),
                WorldEvents.face(e.get(JAVA_INT, SoulEvents.TargetHitEvent.face)),
                e.get(JAVA_INT, SoulEvents.TargetHitEvent.signal));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.TargetHitEvent.signal, event.getSignalStrength()))
                .follows(JAVA_INT, SoulEvents.TargetHitEvent.signal, v -> event.setSignalStrength((int) v));
    }

    private static Events.State destroy(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.BlockDestroyEvent.world);
        if (w == null || !Events.listens(BlockDestroyEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.BlockDestroyEvent.pos));
        var event = new BlockDestroyEvent(
                block,
                VBlockData.of(e.get(JAVA_INT, SoulEvents.BlockDestroyEvent.new_state)),
                VBlockData.of(e.get(JAVA_INT, SoulEvents.BlockDestroyEvent.old_state)),
                0,
                e.get(JAVA_INT, SoulEvents.BlockDestroyEvent.drops) != 0);
        event.setPlayEffect(e.get(JAVA_INT, SoulEvents.BlockDestroyEvent.effect) != 0);
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.BlockDestroyEvent.drops, event.willDrop() ? 1 : 0);
                    e.set(JAVA_INT, SoulEvents.BlockDestroyEvent.effect, event.playEffect() ? 1 : 0);
                })
                .followsFlag(SoulEvents.BlockDestroyEvent.effect, event::setPlayEffect)
                .followsFlag(SoulEvents.BlockDestroyEvent.drops, event::setWillDrop);
    }

    /** A hopper's is a {@code CompostItemEvent}, a player's and villager's names the entity and can be cancelled. */
    private static Events.State compost(MemorySegment e) {
        VWorld w = BlockSystemEvents.w(e, SoulEvents.CompostEvent.world);
        if (w == null || !Events.listens(CompostItemEvent.class)) {
            return null;
        }
        Block composter = block(w, pos(e, SoulEvents.CompostEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.CompostEvent.item);
        boolean counts = NativeProps.hasEvents52();
        int levels = counts
                ? e.get(JAVA_INT, SoulEvents.CompostEvent.levels)
                : e.get(JAVA_INT, SoulEvents.CompostEvent.raise) != 0 ? 1 : 0;
        UUID id = uuid(e, SoulEvents.CompostEvent.entity);
        Entity by = Layer.server.players.get(id);
        if (by == null && !id.equals(WorldEvents.NIL)) {
            by = WorldEvents.entity(w, id, null);
        }
        CompostItemEvent event = by == null
                ? new CompostItemEvent(composter, item, levels)
                : new EntityCompostItemEvent(by, composter, item, levels);
        var fire = EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.CompostEvent.raise, event.getLevelsToRaise() > 0 ? 1 : 0);
                    if (counts) {
                        e.set(JAVA_INT, SoulEvents.CompostEvent.levels, event.getLevelsToRaise());
                    }
                })
                .follows(
                        JAVA_INT,
                        SoulEvents.CompostEvent.raise,
                        v -> event.setLevelsToRaise(v == 0 ? 0 : Math.max(1, event.getLevelsToRaise())));
        if (counts) {
            fire.follows(JAVA_INT, SoulEvents.CompostEvent.levels, v -> event.setLevelsToRaise((int) v));
        }
        return fire;
    }
}
