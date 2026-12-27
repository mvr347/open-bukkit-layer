// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.entity.CreeperIgniteEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.destroystokyo.paper.event.entity.ThrownEggHatchEvent;
import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import io.papermc.paper.event.player.PlayerItemCooldownEvent;
import io.papermc.paper.event.player.PlayerItemGroupCooldownEvent;
import io.papermc.paper.event.player.PlayerNameEntityEvent;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.event.Event;
import org.bukkit.event.entity.BatToggleSleepEvent;
import org.bukkit.event.entity.CreeperPowerEvent;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityEnterLoveModeEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.entity.ExpBottleEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.FireworkExplodeEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.SheepRegrowWoolEvent;
import org.bukkit.event.entity.SlimeSplitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native events 1.4 → Bukkit and Paper events: status effects ({@code ENTITY_POTION_EFFECT})
 * and the smaller actions of entities ({@code GAMEPLAY_ACTION}, {@code ENTITY_AIR_CHANGE},
 * {@code ENTITY_WORLD_CHANGE}), one record whose {@code action} names the event.
 */
final class ActionEvents {
    private ActionEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(EntityPotionEffectEvent.class, SoulEvents.EVENT_ENTITY_POTION_EFFECT);
        m.put(EntityAirChangeEvent.class, SoulEvents.EVENT_ENTITY_AIR_CHANGE);
        m.put(EntityAddToWorldEvent.class, SoulEvents.EVENT_ENTITY_WORLD_CHANGE);
        m.put(EntityRemoveFromWorldEvent.class, SoulEvents.EVENT_ENTITY_WORLD_CHANGE);
        m.put(EntityRemoveEvent.class, SoulEvents.EVENT_ENTITY_WORLD_CHANGE);
        for (Class<? extends Event> c : List.<Class<? extends Event>>of(
                ExplosionPrimeEvent.class,
                EntityTeleportEvent.class,
                CreeperPowerEvent.class,
                SlimeSplitEvent.class,
                EntityEnterLoveModeEvent.class,
                PlayerShearEntityEvent.class,
                PlayerLeashEntityEvent.class,
                EntityUnleashEvent.class,
                PlayerUnleashEntityEvent.class,
                ExpBottleEvent.class,
                FireworkExplodeEvent.class,
                PlayerPickupExperienceEvent.class,
                org.bukkit.event.player.PlayerExpCooldownChangeEvent.class,
                PlayerItemCooldownEvent.class,
                PlayerItemGroupCooldownEvent.class,
                io.papermc.paper.event.entity.EntityKnockbackEvent.class,
                io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent.class,
                com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent.class,
                org.bukkit.event.entity.EntityKnockbackEvent.class,
                org.bukkit.event.entity.EntityKnockbackByEntityEvent.class,
                PlayerElytraBoostEvent.class,
                PlayerRiptideEvent.class,
                EntityBreakDoorEvent.class,
                SheepRegrowWoolEvent.class,
                BatToggleSleepEvent.class,
                EnderDragonChangePhaseEvent.class,
                PlayerNameEntityEvent.class,
                PlayerStopUsingItemEvent.class,
                EndermanEscapeEvent.class,
                CreeperIgniteEvent.class,
                ThrownEggHatchEvent.class,
                PlayerJumpEvent.class)) {
            m.put(c, SoulEvents.EVENT_GAMEPLAY_ACTION);
        }
        TickActionEvents.kinds(m);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_ENTITY_POTION_EFFECT -> effect(h.reinterpret(SoulEvents.PotionEffectEvent.SIZE));
            case SoulEvents.EVENT_GAMEPLAY_ACTION,
                    SoulEvents.EVENT_ENTITY_AIR_CHANGE,
                    SoulEvents.EVENT_ENTITY_WORLD_CHANGE,
                    SoulEvents.EVENT_CLIENT_TICK_END,
                    SoulEvents.EVENT_ENTITY_MOVE,
                    SoulEvents.EVENT_PLAYER_CHUNK_SEND,
                    SoulEvents.EVENT_ENTITY_COLLIDE,
                    SoulEvents.EVENT_ENTITY_EFFECT_TICK,
                    SoulEvents.EVENT_ENTITY_JUMP,
                    SoulEvents.EVENT_ENTITY_PATHFIND,
                    TickActionEvents.KIND_ENDERMAN_ATTACK_PLAYER,
                    TickActionEvents.KIND_ENTITY_INSIDE_BLOCK,
                    TickActionEvents.KIND_SLIME_PATHFIND,
                    TickActionEvents.KIND_PLAYER_NATURAL_SPAWN -> action(h.reinterpret(SoulEvents.ActionEvent.SIZE));
            default -> null;
        };
    }

    // ----- status effects

    private static Events.State effect(MemorySegment e) {
        if (!Events.listens(EntityPotionEffectEvent.class)
                || !(EntityEvents.entity(e, SoulEvents.PotionEffectEvent.entity) instanceof LivingEntity who)) {
            return null;
        }
        String name = Api.keyName(e.get(JAVA_INT, SoulEvents.PotionEffectEvent.effect));
        NamespacedKey key = name == null ? null : NamespacedKey.fromString(name);
        PotionEffectType type = key == null ? null : org.bukkit.Registry.EFFECT.get(key);
        if (type == null) {
            return null;
        }
        // the event comes before the change: the entity still has the old effect
        PotionEffect old = PotionEffects.withHidden(
                who.getUniqueId(),
                e.get(JAVA_INT, SoulEvents.PotionEffectEvent.effect),
                state(
                        e,
                        type,
                        SoulEvents.PotionEffectEvent.had_old,
                        SoulEvents.PotionEffectEvent.old_amplifier,
                        SoulEvents.PotionEffectEvent.old_duration,
                        SoulEvents.PotionEffectEvent.old_flags));
        PotionEffect now = state(
                e,
                type,
                SoulEvents.PotionEffectEvent.has_new,
                SoulEvents.PotionEffectEvent.new_amplifier,
                SoulEvents.PotionEffectEvent.new_duration,
                SoulEvents.PotionEffectEvent.new_flags);
        EntityPotionEffectEvent.Action action = switch (e.get(JAVA_INT, SoulEvents.PotionEffectEvent.action)) {
            case SoulEvents.EFFECT_ACTION_CHANGED -> EntityPotionEffectEvent.Action.CHANGED;
            case SoulEvents.EFFECT_ACTION_CLEARED -> EntityPotionEffectEvent.Action.CLEARED;
            case SoulEvents.EFFECT_ACTION_REMOVED -> EntityPotionEffectEvent.Action.REMOVED;
            default -> EntityPotionEffectEvent.Action.ADDED;
        };
        Entity source = EntityEvents.entity(e, SoulEvents.PotionEffectEvent.source);
        EntityPotionEffectEvent event = new EntityPotionEffectEvent(
                who,
                old,
                now,
                source,
                effectCause(e.get(JAVA_INT, SoulEvents.PotionEffectEvent.cause)),
                action,
                e.get(JAVA_INT, SoulEvents.PotionEffectEvent.replace) != 0);
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.PotionEffectEvent.replace, event.isOverride() ? 1 : 0))
                .followsFlag(SoulEvents.PotionEffectEvent.replace, event::setOverride);
    }

    private static PotionEffect state(
            MemorySegment e, PotionEffectType type, long present, long amplifier, long duration, long flagsAt) {
        if (e.get(JAVA_INT, present) == 0) {
            return null;
        }
        int flags = e.get(JAVA_INT, flagsAt);
        return new PotionEffect(
                type,
                e.get(JAVA_INT, duration),
                e.get(JAVA_INT, amplifier),
                (flags & SoulEntities_effect_flag.AMBIENT) != 0,
                (flags & SoulEntities_effect_flag.HIDE_PARTICLES) == 0,
                (flags & SoulEntities_effect_flag.HIDE_ICON) == 0);
    }

    /** The bits of {@code effect_flag}. */
    private static final class SoulEntities_effect_flag {
        static final int AMBIENT = org.openbukkit.abi.SoulEntities.EFFECT_FLAG_AMBIENT;
        static final int HIDE_PARTICLES = org.openbukkit.abi.SoulEntities.EFFECT_FLAG_HIDE_PARTICLES;
        static final int HIDE_ICON = org.openbukkit.abi.SoulEntities.EFFECT_FLAG_HIDE_ICON;
    }

    private static EntityPotionEffectEvent.Cause effectCause(int c) {
        return switch (c) {
            case SoulEvents.EFFECT_CAUSE_AREA_EFFECT_CLOUD -> EntityPotionEffectEvent.Cause.AREA_EFFECT_CLOUD;
            case SoulEvents.EFFECT_CAUSE_ARROW -> EntityPotionEffectEvent.Cause.ARROW;
            case SoulEvents.EFFECT_CAUSE_ATTACK -> EntityPotionEffectEvent.Cause.ATTACK;
            case SoulEvents.EFFECT_CAUSE_AXOLOTL -> EntityPotionEffectEvent.Cause.AXOLOTL;
            case SoulEvents.EFFECT_CAUSE_BEACON -> EntityPotionEffectEvent.Cause.BEACON;
            case SoulEvents.EFFECT_CAUSE_COMMAND -> EntityPotionEffectEvent.Cause.COMMAND;
            case SoulEvents.EFFECT_CAUSE_CONDUIT -> EntityPotionEffectEvent.Cause.CONDUIT;
            case SoulEvents.EFFECT_CAUSE_CONVERSION -> EntityPotionEffectEvent.Cause.CONVERSION;
            case SoulEvents.EFFECT_CAUSE_DEATH -> EntityPotionEffectEvent.Cause.DEATH;
            case SoulEvents.EFFECT_CAUSE_DOLPHIN -> EntityPotionEffectEvent.Cause.DOLPHIN;
            case SoulEvents.EFFECT_CAUSE_EXPIRATION -> EntityPotionEffectEvent.Cause.EXPIRATION;
            case SoulEvents.EFFECT_CAUSE_FOOD -> EntityPotionEffectEvent.Cause.FOOD;
            case SoulEvents.EFFECT_CAUSE_ILLUSION -> EntityPotionEffectEvent.Cause.ILLUSION;
            case SoulEvents.EFFECT_CAUSE_MILK -> EntityPotionEffectEvent.Cause.MILK;
            case SoulEvents.EFFECT_CAUSE_POTION_DRINK -> EntityPotionEffectEvent.Cause.POTION_DRINK;
            case SoulEvents.EFFECT_CAUSE_POTION_SPLASH -> EntityPotionEffectEvent.Cause.POTION_SPLASH;
            case SoulEvents.EFFECT_CAUSE_SPIDER_SPAWN -> EntityPotionEffectEvent.Cause.SPIDER_SPAWN;
            case SoulEvents.EFFECT_CAUSE_TOTEM -> EntityPotionEffectEvent.Cause.TOTEM;
            case SoulEvents.EFFECT_CAUSE_TURTLE_HELMET -> EntityPotionEffectEvent.Cause.TURTLE_HELMET;
            case SoulEvents.EFFECT_CAUSE_VILLAGER_TRADE -> EntityPotionEffectEvent.Cause.VILLAGER_TRADE;
            case SoulEvents.EFFECT_CAUSE_WARDEN -> EntityPotionEffectEvent.Cause.WARDEN;
            case SoulEvents.EFFECT_CAUSE_WITHER_ROSE -> EntityPotionEffectEvent.Cause.WITHER_ROSE;
            case SoulEvents.EFFECT_CAUSE_NAUTILUS -> EntityPotionEffectEvent.Cause.NAUTILUS;
            case SoulEvents.EFFECT_CAUSE_PATROL_CAPTAIN -> EntityPotionEffectEvent.Cause.PATROL_CAPTAIN;
            case SoulEvents.EFFECT_CAUSE_PLUGIN -> EntityPotionEffectEvent.Cause.PLUGIN;
            default -> EntityPotionEffectEvent.Cause.UNKNOWN;
        };
    }

    // ----- actions

    /** The fields of one action record; {@code held}: plugins may hold the facade of a removed entity. */
    record A(MemorySegment e, Entity entity, Entity other, int cause, boolean held) {
        int value() {
            return e.get(JAVA_INT, SoulEvents.ActionEvent.value);
        }

        int extra() {
            return e.get(JAVA_INT, SoulEvents.ActionEvent.extra);
        }

        int flags() {
            return e.get(JAVA_INT, SoulEvents.ActionEvent.flags);
        }

        double amount() {
            return e.get(JAVA_DOUBLE, SoulEvents.ActionEvent.amount);
        }

        ItemStack item() {
            return WorldEvents.stack(e, SoulEvents.ActionEvent.item);
        }

        ItemStack otherItem() {
            return WorldEvents.stack(e, SoulEvents.ActionEvent.other_item);
        }

        String key() {
            return Api.keyName(e.get(JAVA_INT, SoulEvents.ActionEvent.key));
        }

        Location from() {
            return Events.location(e, SoulEvents.ActionEvent.from);
        }

        Location to() {
            return Events.location(e, SoulEvents.ActionEvent.to);
        }

        Vector vector() {
            return to().toVector();
        }

        Block block() {
            if (entity == null) {
                return null;
            }
            long p = SoulEvents.ActionEvent.pos;
            return entity.getWorld()
                    .getBlockAt(
                            e.get(JAVA_INT, p + SoulCore.BlockPos.x),
                            e.get(JAVA_INT, p + SoulCore.BlockPos.y),
                            e.get(JAVA_INT, p + SoulCore.BlockPos.z));
        }

        EquipmentSlot hand() {
            return cause == 1 ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        }

        void value(int v) {
            e.set(JAVA_INT, SoulEvents.ActionEvent.value, v);
        }

        void flags(boolean on) {
            e.set(JAVA_INT, SoulEvents.ActionEvent.flags, on ? 1 : 0);
        }

        void amount(double v) {
            e.set(JAVA_DOUBLE, SoulEvents.ActionEvent.amount, v);
        }

        void to(Vector v) {
            Location l = to();
            l.setX(v.getX());
            l.setY(v.getY());
            l.setZ(v.getZ());
            Events.writeLocation(e, SoulEvents.ActionEvent.to, l);
        }
    }

    private static Events.State action(MemorySegment e) {
        int action = e.get(JAVA_INT, SoulEvents.ActionEvent.action);
        // asked before the record makes one
        boolean held = action == SoulEvents.GAMEPLAY_ACTION_REMOVE_FROM_WORLD
                && Facades.held(
                        org.openbukkit.jvm.Native.uuid(e.asSlice(SoulEvents.ActionEvent.entity, SoulCore.Uuid.SIZE)));
        A a = new A(
                e,
                EntityEvents.entity(e, SoulEvents.ActionEvent.entity, SoulEvents.ActionEvent.kind),
                EntityEvents.entity(e, SoulEvents.ActionEvent.other, SoulEvents.ActionEvent.other_kind),
                e.get(JAVA_INT, SoulEvents.ActionEvent.cause),
                held);
        if (a.entity == null) {
            return null;
        }
        return switch (action) {
            case SoulEvents.GAMEPLAY_ACTION_EXPLOSION_PRIME -> {
                if (!Events.listens(ExplosionPrimeEvent.class)) {
                    yield null;
                }
                ExplosionPrimeEvent ev = new ExplosionPrimeEvent(a.entity, (float) a.amount(), (a.flags() & 1) != 0);
                yield EventStates.Fire.of(e, ev, () -> {
                            a.amount(ev.getRadius());
                            a.flags(ev.getFire());
                        })
                        .follows(JAVA_DOUBLE, SoulEvents.ActionEvent.amount, v -> ev.setRadius((float) v))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.flags, v -> ev.setFire(((int) v & 1) != 0));
            }
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_TELEPORT -> {
                if (!Events.listens(EntityTeleportEvent.class)) {
                    yield null;
                }
                EntityTeleportEvent ev = new EntityTeleportEvent(a.entity, a.from(), a.to());
                yield EventStates.Fire.of(e, ev, () -> {
                    if (ev.getTo() == null) {
                        ev.setCancelled(true);
                    } else {
                        Events.writeLocation(e, SoulEvents.ActionEvent.to, ev.getTo());
                    }
                });
            }
            case SoulEvents.GAMEPLAY_ACTION_CREEPER_POWER -> {
                if (!Events.listens(CreeperPowerEvent.class) || !(a.entity instanceof Creeper c)) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        e,
                        a.other instanceof LightningStrike l
                                ? new CreeperPowerEvent(c, l, CreeperPowerEvent.PowerCause.LIGHTNING)
                                : new CreeperPowerEvent(c, CreeperPowerEvent.PowerCause.SET_ON));
            }
            case SoulEvents.GAMEPLAY_ACTION_SLIME_SPLIT -> {
                if (!Events.listens(SlimeSplitEvent.class) || !(a.entity instanceof Slime slime)) {
                    yield null;
                }
                SlimeSplitEvent ev = new SlimeSplitEvent(slime, a.value());
                yield EventStates.Fire.of(e, ev, () -> a.value(ev.getCount()))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setCount((int) v));
            }
            case SoulEvents.GAMEPLAY_ACTION_ENTER_LOVE_MODE -> {
                if (!Events.listens(EntityEnterLoveModeEvent.class) || !(a.entity instanceof Animals animal)) {
                    yield null;
                }
                EntityEnterLoveModeEvent ev = new EntityEnterLoveModeEvent(
                        animal, a.other instanceof HumanEntity human ? human : null, a.value());
                yield EventStates.Fire.of(e, ev, () -> a.value(ev.getTicksInLove()))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setTicksInLove((int) v));
            }
            case SoulEvents.GAMEPLAY_ACTION_SHEAR_ENTITY -> {
                if (!Events.listens(PlayerShearEntityEvent.class)
                        || !(a.entity instanceof Player p)
                        || a.other == null) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        e, new PlayerShearEntityEvent(p, a.other, a.item(), a.hand(), new ArrayList<>()));
            }
            case SoulEvents.GAMEPLAY_ACTION_LEASH_ENTITY -> {
                Entity holder = EntityEvents.entity(e, SoulEvents.ActionEvent.holder);
                if (!Events.listens(PlayerLeashEntityEvent.class) || !(a.other instanceof Player p) || holder == null) {
                    yield null;
                }
                yield EventStates.Fire.of(e, new PlayerLeashEntityEvent(a.entity, holder, p, a.hand()));
            }
            case SoulEvents.GAMEPLAY_ACTION_UNLEASH_ENTITY -> unleash(a);
            case SoulEvents.GAMEPLAY_ACTION_CLIENT_TICK_END,
                    SoulEvents.GAMEPLAY_ACTION_ENTITY_MOVE,
                    SoulEvents.GAMEPLAY_ACTION_PLAYER_CHUNK_LOAD,
                    SoulEvents.GAMEPLAY_ACTION_PLAYER_CHUNK_UNLOAD,
                    SoulEvents.GAMEPLAY_ACTION_ENTITY_COLLIDE,
                    SoulEvents.GAMEPLAY_ACTION_EFFECT_TICK,
                    SoulEvents.GAMEPLAY_ACTION_ENTITY_JUMP,
                    SoulEvents.GAMEPLAY_ACTION_ENTITY_PATHFIND,
                    SoulEvents.GAMEPLAY_ACTION_PLAYER_VELOCITY,
                    SoulEvents.GAMEPLAY_ACTION_FAIL_MOVE,
                    TickActionEvents.ENDERMAN_ATTACK_PLAYER,
                    TickActionEvents.SPIN_ATTACK,
                    TickActionEvents.INSIDE_BLOCK,
                    TickActionEvents.SLIME_SWIM,
                    TickActionEvents.SLIME_TARGET,
                    TickActionEvents.SLIME_WANDER,
                    TickActionEvents.SLIME_CHANGE_DIRECTION,
                    TickActionEvents.PLAYER_NATURAL_SPAWN,
                    TickActionEvents.ENTITY_INTERACT -> TickActionEvents.create(action, a);
            default -> ActionEventsMore.create(action, a);
        };
    }

    private static Events.State unleash(A a) {
        boolean drop = (a.flags() & 1) != 0;
        if (a.other instanceof Player p) {
            if (!Events.listens(PlayerUnleashEntityEvent.class)) {
                return null;
            }
            PlayerUnleashEntityEvent ev = new PlayerUnleashEntityEvent(a.entity, p, EquipmentSlot.HAND, drop);
            return EventStates.Fire.of(a.e, ev, () -> a.flags(ev.isDropLeash()));
        }
        if (!Events.listens(EntityUnleashEvent.class)) {
            return null;
        }
        EntityUnleashEvent.UnleashReason reason = switch (a.cause) {
            case SoulEvents.UNLEASH_REASON_HOLDER_GONE -> EntityUnleashEvent.UnleashReason.HOLDER_GONE;
            case SoulEvents.UNLEASH_REASON_DISTANCE -> EntityUnleashEvent.UnleashReason.DISTANCE;
            case SoulEvents.UNLEASH_REASON_LEASHED_GONE -> EntityUnleashEvent.UnleashReason.LEASHED_GONE;
            case SoulEvents.UNLEASH_REASON_PLAYER_UNLEASH -> EntityUnleashEvent.UnleashReason.PLAYER_UNLEASH;
            default -> EntityUnleashEvent.UnleashReason.UNKNOWN;
        };
        EntityUnleashEvent ev = new EntityUnleashEvent(a.entity, reason, drop);
        return EventStates.Fire.of(a.e, ev, () -> a.flags(ev.isDropLeash()));
    }
}
