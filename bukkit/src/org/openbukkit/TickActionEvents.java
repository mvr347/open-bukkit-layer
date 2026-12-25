// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.entity.EndermanAttackPlayerEvent;
import com.destroystokyo.paper.event.entity.EntityJumpEvent;
import com.destroystokyo.paper.event.entity.EntityPathfindEvent;
import com.destroystokyo.paper.event.entity.PlayerNaturallySpawnCreaturesEvent;
import com.destroystokyo.paper.event.entity.SlimeChangeDirectionEvent;
import com.destroystokyo.paper.event.entity.SlimePathfindEvent;
import com.destroystokyo.paper.event.entity.SlimeSwimEvent;
import com.destroystokyo.paper.event.entity.SlimeTargetLivingEntityEvent;
import com.destroystokyo.paper.event.entity.SlimeWanderEvent;
import io.papermc.paper.event.entity.EntityAttemptSpinAttackEvent;
import io.papermc.paper.event.entity.EntityCollideWithEntityEvent;
import io.papermc.paper.event.entity.EntityEffectTickEvent;
import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import io.papermc.paper.event.entity.EntityMoveEvent;
import io.papermc.paper.event.packet.ClientTickEndEvent;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.event.player.PlayerFailMoveEvent;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractCubeMob;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * The actions of soulshale.events 1.16 → Paper events: the frequent ones of players' clients
 * and mobs' ticks (each its own native kind, so a plugin that listens to one does not make the
 * server build the others) and the player velocity and failed moves ({@code GAMEPLAY_ACTION}).
 */
final class TickActionEvents {
    private TickActionEvents() {}

    /** Events 2.22: its actions and their own kinds. */
    static final int ENDERMAN_ATTACK_PLAYER = SoulEvents.GAMEPLAY_ACTION_ENDERMAN_ATTACK_PLAYER;

    static final int SPIN_ATTACK = SoulEvents.GAMEPLAY_ACTION_SPIN_ATTACK;
    static final int INSIDE_BLOCK = SoulEvents.GAMEPLAY_ACTION_INSIDE_BLOCK;
    static final int KIND_ENDERMAN_ATTACK_PLAYER = SoulEvents.EVENT_ENDERMAN_ATTACK_PLAYER;
    static final int KIND_ENTITY_INSIDE_BLOCK = SoulEvents.EVENT_ENTITY_INSIDE_BLOCK;
    /** Events 2.23: the slime pathfinder events and the players' natural spawn radius. */
    static final int SLIME_SWIM = SoulEvents.GAMEPLAY_ACTION_SLIME_SWIM;

    static final int SLIME_TARGET = SoulEvents.GAMEPLAY_ACTION_SLIME_TARGET;
    static final int SLIME_WANDER = SoulEvents.GAMEPLAY_ACTION_SLIME_WANDER;
    static final int SLIME_CHANGE_DIRECTION = SoulEvents.GAMEPLAY_ACTION_SLIME_CHANGE_DIRECTION;
    static final int PLAYER_NATURAL_SPAWN = SoulEvents.GAMEPLAY_ACTION_PLAYER_NATURAL_SPAWN;
    static final int ENTITY_INTERACT = SoulEvents.GAMEPLAY_ACTION_ENTITY_INTERACT;
    static final int KIND_SLIME_PATHFIND = SoulEvents.EVENT_SLIME_PATHFIND;
    static final int KIND_PLAYER_NATURAL_SPAWN = SoulEvents.EVENT_PLAYER_NATURAL_SPAWN;

    /** Events 1.47, {@code fail_move_flag}: what a failed move with cause 1 failed for. */
    private static final int FAIL_MOVE_CLIPPED = 4;

    private static final int FAIL_MOVE_UNLOADED_CHUNK = 8;

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(ClientTickEndEvent.class, SoulEvents.EVENT_CLIENT_TICK_END);
        m.put(EntityMoveEvent.class, SoulEvents.EVENT_ENTITY_MOVE);
        m.put(PlayerChunkLoadEvent.class, SoulEvents.EVENT_PLAYER_CHUNK_SEND);
        m.put(PlayerChunkUnloadEvent.class, SoulEvents.EVENT_PLAYER_CHUNK_SEND);
        m.put(EntityCollideWithEntityEvent.class, SoulEvents.EVENT_ENTITY_COLLIDE);
        m.put(EntityEffectTickEvent.class, SoulEvents.EVENT_ENTITY_EFFECT_TICK);
        m.put(EntityJumpEvent.class, SoulEvents.EVENT_ENTITY_JUMP);
        m.put(EntityPathfindEvent.class, SoulEvents.EVENT_ENTITY_PATHFIND);
        m.put(PlayerVelocityEvent.class, SoulEvents.EVENT_GAMEPLAY_ACTION);
        m.put(PlayerFailMoveEvent.class, SoulEvents.EVENT_GAMEPLAY_ACTION);
        if (NativeProps.hasEvents22()) {
            m.put(EndermanAttackPlayerEvent.class, KIND_ENDERMAN_ATTACK_PLAYER);
            m.put(EntityInsideBlockEvent.class, KIND_ENTITY_INSIDE_BLOCK);
            m.put(EntityAttemptSpinAttackEvent.class, SoulEvents.EVENT_GAMEPLAY_ACTION);
        }
        if (NativeProps.hasEvents23()) {
            m.put(SlimePathfindEvent.class, KIND_SLIME_PATHFIND);
            m.put(SlimeSwimEvent.class, KIND_SLIME_PATHFIND);
            m.put(SlimeTargetLivingEntityEvent.class, KIND_SLIME_PATHFIND);
            m.put(SlimeWanderEvent.class, KIND_SLIME_PATHFIND);
            m.put(SlimeChangeDirectionEvent.class, KIND_SLIME_PATHFIND);
            m.put(PlayerNaturallySpawnCreaturesEvent.class, KIND_PLAYER_NATURAL_SPAWN);
            m.put(EntityInteractEvent.class, SoulEvents.EVENT_GAMEPLAY_ACTION);
        }
    }

    /** The event of one of these actions; null when nobody listens or it does not fit. */
    static Events.State create(int action, ActionEvents.A a) {
        return switch (action) {
            case SoulEvents.GAMEPLAY_ACTION_CLIENT_TICK_END ->
                a.entity() instanceof Player p && Events.listens(ClientTickEndEvent.class)
                        ? EventStates.Fire.of(a.e(), new ClientTickEndEvent(p))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_MOVE -> move(a);
            case SoulEvents.GAMEPLAY_ACTION_PLAYER_CHUNK_LOAD, SoulEvents.GAMEPLAY_ACTION_PLAYER_CHUNK_UNLOAD ->
                chunk(action, a);
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_COLLIDE ->
                a.other() != null && Events.listens(EntityCollideWithEntityEvent.class)
                        ? EventStates.Fire.of(a.e(), new EntityCollideWithEntityEvent(a.entity(), a.other()))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_EFFECT_TICK -> effectTick(a);
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_JUMP ->
                a.entity() instanceof LivingEntity l && Events.listens(EntityJumpEvent.class)
                        ? EventStates.Fire.of(a.e(), new EntityJumpEvent(l))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_PATHFIND -> {
                if (!Events.listens(EntityPathfindEvent.class) || a.block() == null) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        a.e(), new EntityPathfindEvent(a.entity(), a.block().getLocation(), a.other()));
            }
            case SoulEvents.GAMEPLAY_ACTION_PLAYER_VELOCITY -> {
                if (!Events.listens(PlayerVelocityEvent.class)
                        || !(a.entity() instanceof Player p)
                        || ApiEvents.killing(p)) {
                    yield null;
                }
                PlayerVelocityEvent ev = new PlayerVelocityEvent(p, a.vector());
                yield EventStates.Fire.of(a.e(), ev, () -> a.to(ev.getVelocity()));
            }
            case SoulEvents.GAMEPLAY_ACTION_FAIL_MOVE -> failMove(a);
            case ENDERMAN_ATTACK_PLAYER ->
                a.entity() instanceof Enderman e
                                && a.other() instanceof Player p
                                && Events.listens(EndermanAttackPlayerEvent.class)
                        ? EventStates.Fire.of(a.e(), new EndermanAttackPlayerEvent(e, p))
                        : null;
            case SPIN_ATTACK ->
                a.entity() instanceof LivingEntity l
                                && a.other() instanceof LivingEntity target
                                && Events.listens(EntityAttemptSpinAttackEvent.class)
                        ? EventStates.Fire.of(a.e(), new EntityAttemptSpinAttackEvent(l, target))
                        : null;
            case INSIDE_BLOCK ->
                a.block() != null && Events.listens(EntityInsideBlockEvent.class)
                        ? EventStates.Fire.of(a.e(), new EntityInsideBlockEvent(a.entity(), a.block()))
                        : null;
            case SLIME_SWIM, SLIME_TARGET, SLIME_WANDER, SLIME_CHANGE_DIRECTION -> slime(action, a);
            case ENTITY_INTERACT ->
                a.block() != null && Events.listens(EntityInteractEvent.class)
                        ? EventStates.Fire.of(a.e(), new EntityInteractEvent(a.entity(), a.block()))
                        : null;
            case PLAYER_NATURAL_SPAWN -> {
                if (!(a.entity() instanceof Player p) || !Events.listens(PlayerNaturallySpawnCreaturesEvent.class)) {
                    yield null;
                }
                PlayerNaturallySpawnCreaturesEvent ev = new PlayerNaturallySpawnCreaturesEvent(p, (byte) a.value());
                yield EventStates.Fire.of(a.e(), ev, () -> a.value(ev.getSpawnRadius()))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setSpawnRadius((byte) v));
            }
            default -> null;
        };
    }

    /** Paper's slime pathfinder events of a slime, magma cube or sulfur cube. */
    private static Events.State slime(int action, ActionEvents.A a) {
        if (!(a.entity() instanceof AbstractCubeMob cube)) {
            return null;
        }
        return switch (action) {
            case SLIME_SWIM ->
                Events.listens(SlimeSwimEvent.class) ? EventStates.Fire.of(a.e(), new SlimeSwimEvent(cube)) : null;
            case SLIME_TARGET ->
                a.other() instanceof LivingEntity target && Events.listens(SlimeTargetLivingEntityEvent.class)
                        ? EventStates.Fire.of(a.e(), new SlimeTargetLivingEntityEvent(cube, target))
                        : null;
            case SLIME_WANDER ->
                Events.listens(SlimeWanderEvent.class) ? EventStates.Fire.of(a.e(), new SlimeWanderEvent(cube)) : null;
            default -> {
                if (!Events.listens(SlimeChangeDirectionEvent.class)) {
                    yield null;
                }
                SlimeChangeDirectionEvent ev = new SlimeChangeDirectionEvent(cube, (float) a.amount());
                yield EventStates.Fire.of(a.e(), ev, () -> a.amount(ev.getNewYaw()))
                        .follows(JAVA_DOUBLE, SoulEvents.ActionEvent.amount, v -> ev.setNewYaw((float) v));
            }
        };
    }

    private static Events.State move(ActionEvents.A a) {
        if (!Events.listens(EntityMoveEvent.class) || !(a.entity() instanceof LivingEntity l)) {
            return null;
        }
        Location to = a.to();
        EntityMoveEvent ev = new EntityMoveEvent(l, a.from(), to.clone());
        return EventStates.Fire.of(a.e(), ev, () -> Events.writeLocation(a.e(), SoulEvents.ActionEvent.to, ev.getTo()));
    }

    private static Events.State chunk(int action, ActionEvents.A a) {
        if (!(a.entity() instanceof Player p)) {
            return null;
        }
        long pos = SoulEvents.ActionEvent.pos;
        org.bukkit.Chunk chunk = VChunk.create(
                (VWorld) p.getWorld(),
                a.e().get(JAVA_INT, pos + SoulCore.BlockPos.x),
                a.e().get(JAVA_INT, pos + SoulCore.BlockPos.z));
        if (action == SoulEvents.GAMEPLAY_ACTION_PLAYER_CHUNK_LOAD) {
            return Events.listens(PlayerChunkLoadEvent.class)
                    ? EventStates.Fire.of(a.e(), new PlayerChunkLoadEvent(chunk, p))
                    : null;
        }
        return Events.listens(PlayerChunkUnloadEvent.class)
                ? EventStates.Fire.of(a.e(), new PlayerChunkUnloadEvent(chunk, p))
                : null;
    }

    private static Events.State effectTick(ActionEvents.A a) {
        if (!Events.listens(EntityEffectTickEvent.class) || !(a.entity() instanceof LivingEntity l)) {
            return null;
        }
        String name = a.key();
        NamespacedKey key = name == null ? null : NamespacedKey.fromString(name);
        PotionEffectType type = key == null ? null : org.bukkit.Registry.EFFECT.get(key);
        return type == null ? null : EventStates.Fire.of(a.e(), new EntityEffectTickEvent(l, type, a.value()));
    }

    private static Events.State failMove(ActionEvents.A a) {
        if (!Events.listens(PlayerFailMoveEvent.class) || !(a.entity() instanceof Player p)) {
            return null;
        }
        int flags = a.flags();
        PlayerFailMoveEvent.FailReason reason;
        if (a.cause() != 1) {
            reason = PlayerFailMoveEvent.FailReason.MOVED_TOO_QUICKLY;
        } else if ((flags & FAIL_MOVE_CLIPPED) != 0) {
            reason = PlayerFailMoveEvent.FailReason.CLIPPED_INTO_BLOCK;
        } else if ((flags & FAIL_MOVE_UNLOADED_CHUNK) != 0) {
            reason = PlayerFailMoveEvent.FailReason.MOVED_INTO_UNLOADED_CHUNK;
        } else {
            reason = PlayerFailMoveEvent.FailReason.MOVED_WRONGLY;
        }
        PlayerFailMoveEvent ev =
                new PlayerFailMoveEvent(p, reason, (flags & 1) != 0, (flags & 2) != 0, a.from(), a.to());
        return EventStates.Fire.of(
                a.e(),
                ev,
                () -> a.e().set(
                                JAVA_INT,
                                SoulEvents.ActionEvent.flags,
                                (flags & ~3) | (ev.isAllowed() ? 1 : 0) | (ev.getLogWarning() ? 2 : 0)));
    }
}
