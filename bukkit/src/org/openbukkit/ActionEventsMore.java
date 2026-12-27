// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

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
import java.util.ArrayList;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Bat;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Egg;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.event.Event;
import org.bukkit.event.entity.BatToggleSleepEvent;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ExpBottleEvent;
import org.bukkit.event.entity.FireworkExplodeEvent;
import org.bukkit.event.entity.SheepRegrowWoolEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulEvents;

/**
 * The rest of {@link ActionEvents}: experience, armour, cooldowns, knockback, air, boosts and
 * the actions of single mob kinds, and entities entering and leaving the world.
 */
final class ActionEventsMore {
    private ActionEventsMore() {}

    static Events.State create(int action, ActionEvents.A a) {
        return switch (action) {
            case SoulEvents.GAMEPLAY_ACTION_EXP_BOTTLE -> {
                if (!Events.listens(ExpBottleEvent.class) || !(a.entity() instanceof ThrownExpBottle b)) {
                    yield null;
                }
                // Flag 2: it hit the block at the face of the cause.
                boolean block = (a.flags() & 2) != 0;
                ExpBottleEvent ev = new ExpBottleEvent(
                        b, a.other(), block ? a.block() : null, block ? WorldEvents.face(a.cause()) : null, a.value());
                ev.setShowEffect((a.flags() & 1) != 0);
                yield EventStates.Fire.of(a.e(), ev, () -> {
                            a.value(ev.getExperience());
                            a.flags(ev.getShowEffect());
                        })
                        .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setExperience((int) v))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.flags, v -> ev.setShowEffect(((int) v & 1) != 0));
            }
            case SoulEvents.GAMEPLAY_ACTION_FIREWORK_EXPLODE ->
                a.entity() instanceof Firework f && Events.listens(FireworkExplodeEvent.class)
                        ? EventStates.Fire.of(a.e(), new FireworkExplodeEvent(f))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_PICKUP_EXPERIENCE -> pickupExperience(a);
            case SoulEvents.GAMEPLAY_ACTION_ITEM_COOLDOWN -> cooldown(a);
            case SoulEvents.GAMEPLAY_ACTION_KNOCKBACK -> knockback(a);
            case SoulEvents.GAMEPLAY_ACTION_AIR_CHANGE -> {
                if (!Events.listens(EntityAirChangeEvent.class)) {
                    yield null;
                }
                EntityAirChangeEvent ev = new EntityAirChangeEvent(a.entity(), a.value());
                yield EventStates.Fire.of(a.e(), ev, () -> a.value(ev.getAmount()))
                        .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setAmount((int) v));
            }
            case SoulEvents.GAMEPLAY_ACTION_ELYTRA_BOOST -> {
                if (!Events.listens(PlayerElytraBoostEvent.class)
                        || !(a.entity() instanceof Player p)
                        || !(a.other() instanceof Firework f)) {
                    yield null;
                }
                PlayerElytraBoostEvent ev = new PlayerElytraBoostEvent(p, a.item(), f, a.hand());
                ev.setShouldConsume((a.flags() & 1) != 0);
                yield EventStates.Fire.of(a.e(), ev, () -> a.flags(ev.shouldConsume()));
            }
            case SoulEvents.GAMEPLAY_ACTION_RIPTIDE -> {
                if (!Events.listens(PlayerRiptideEvent.class) || !(a.entity() instanceof Player p)) {
                    yield null;
                }
                PlayerRiptideEvent ev = new PlayerRiptideEvent(p, a.item(), a.vector());
                yield EventStates.Fire.of(a.e(), ev, () -> a.to(ev.getVelocity()));
            }
            case SoulEvents.GAMEPLAY_ACTION_BREAK_DOOR -> {
                Block door = a.block();
                if (!Events.listens(EntityBreakDoorEvent.class)
                        || !(a.entity() instanceof LivingEntity l)
                        || door == null) {
                    yield null;
                }
                yield EventStates.Fire.of(a.e(), new EntityBreakDoorEvent(l, door, door.getBlockData()));
            }
            case SoulEvents.GAMEPLAY_ACTION_SHEEP_REGROW_WOOL ->
                a.entity() instanceof Sheep s && Events.listens(SheepRegrowWoolEvent.class)
                        ? EventStates.Fire.of(a.e(), new SheepRegrowWoolEvent(s))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_BAT_TOGGLE_SLEEP ->
                a.entity() instanceof Bat b && Events.listens(BatToggleSleepEvent.class)
                        ? EventStates.Fire.of(a.e(), new BatToggleSleepEvent(b, (a.flags() & 1) == 0))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_ADD_TO_WORLD -> {
                if (!Events.listens(EntityAddToWorldEvent.class)) {
                    yield null;
                }
                Entity entity = a.entity();
                if (entity.getType() == EntityType.PLAYER
                        && ArrivingPlayers.placed(entity.getUniqueId()) instanceof Player p) {
                    entity = p;
                }
                yield EventStates.Fire.of(a.e(), new EntityAddToWorldEvent(entity, entity.getWorld()));
            }
            case SoulEvents.GAMEPLAY_ACTION_REMOVE_FROM_WORLD -> removed(a);
            case SoulEvents.GAMEPLAY_ACTION_DRAGON_PHASE -> dragon(a);
            case SoulEvents.GAMEPLAY_ACTION_NAME_ENTITY -> {
                if (!Events.listens(PlayerNameEntityEvent.class)
                        || !(a.entity() instanceof Player p)
                        || !(a.other() instanceof LivingEntity named)) {
                    yield null;
                }
                net.kyori.adventure.text.Component name =
                        a.item().hasItemMeta() ? a.item().getItemMeta().customName() : null;
                yield EventStates.Fire.of(a.e(), new PlayerNameEntityEvent(p, named, name, true));
            }
            case SoulEvents.GAMEPLAY_ACTION_STOP_USING_ITEM ->
                a.entity() instanceof Player p && Events.listens(PlayerStopUsingItemEvent.class)
                        ? EventStates.Fire.of(a.e(), new PlayerStopUsingItemEvent(p, a.item(), a.value()))
                        : null;
            case SoulEvents.GAMEPLAY_ACTION_ENDERMAN_ESCAPE -> escape(a);
            case SoulEvents.GAMEPLAY_ACTION_CREEPER_IGNITE -> {
                if (!Events.listens(CreeperIgniteEvent.class) || !(a.entity() instanceof Creeper c)) {
                    yield null;
                }
                CreeperIgniteEvent ev = new CreeperIgniteEvent(c, (a.flags() & 1) != 0);
                yield EventStates.Fire.of(a.e(), ev, () -> a.flags(ev.isIgnited()));
            }
            case SoulEvents.GAMEPLAY_ACTION_EGG_HATCH -> hatch(a);
            case SoulEvents.GAMEPLAY_ACTION_PLAYER_JUMP ->
                a.entity() instanceof Player p && Events.listens(PlayerJumpEvent.class)
                        ? EventStates.Fire.of(a.e(), new PlayerJumpEvent(p, a.from(), a.to()))
                        : null;
            default -> ProtectionEvents.action(action, a);
        };
    }

    private static Events.State cooldown(ActionEvents.A a) {
        if (!(a.entity() instanceof Player p)
                || !EventStates.listens(PlayerItemCooldownEvent.class, PlayerItemGroupCooldownEvent.class)) {
            return null;
        }
        String group = a.key();
        NamespacedKey key = group == null ? null : NamespacedKey.fromString(group);
        if (key == null) {
            return null;
        }
        PlayerItemCooldownEvent ev = new PlayerItemCooldownEvent(p, a.item().getType(), key, a.value());
        return EventStates.Fire.of(a.e(), ev, () -> a.value(ev.getCooldown()))
                .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setCooldown((int) v));
    }

    /**
     * Paper's {@code PlayerPickupExperienceEvent}, then (when it goes through) Bukkit's
     * {@code PlayerExpCooldownChangeEvent} of the pickup's cooldown, which a listener may change (events 1.19).
     */
    private static Events.State pickupExperience(ActionEvents.A a) {
        if (!(a.entity() instanceof Player p) || !(a.other() instanceof ExperienceOrb o)) {
            return null;
        }
        boolean cooldown =
                NativeProps.hasEvents19() && Events.listens(org.bukkit.event.player.PlayerExpCooldownChangeEvent.class);
        if (!Events.listens(PlayerPickupExperienceEvent.class) && !cooldown) {
            return null;
        }
        List<Event> events = new ArrayList<>();
        if (Events.listens(PlayerPickupExperienceEvent.class)) {
            events.add(new PlayerPickupExperienceEvent(p, o));
        }
        org.bukkit.event.player.PlayerExpCooldownChangeEvent change = cooldown
                ? new org.bukkit.event.player.PlayerExpCooldownChangeEvent(
                        p, a.value(), org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason.PICKUP_ORB)
                : null;
        if (change != null) {
            events.add(change);
        }
        // the cooldown's event only after a pickup that went through
        var fire = new EventStates.Fire(a.e(), events, change == null ? null : () -> a.value(change.getNewCooldown()))
                .chain();
        return change == null
                ? fire
                : fire.follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> change.setNewCooldown((int) v));
    }

    /**
     * What Paper fires before it pushes: Bukkit's event, then Paper's. For a hit both name the
     * attacker; for an explosion Bukkit's names what exploded and Paper's who caused it, and only
     * living entities have them; the smash of a mace has Paper's event of a push alone.
     */
    private static Events.State knockback(ActionEvents.A a) {
        Vector push = a.vector();
        if (a.cause() == SoulEvents.KNOCKBACK_CAUSE_PUSH) {
            if (a.other() == null || !Events.listens(io.papermc.paper.event.entity.EntityKnockbackEvent.class)) {
                return null;
            }
            var event = new io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent(
                    a.entity(), io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.PUSH, a.other(), push.clone());
            return EventStates.Fire.of(a.e(), event, () -> a.to(event.getKnockback()));
        }
        boolean explosion = a.cause() == SoulEvents.KNOCKBACK_CAUSE_EXPLOSION;
        LivingEntity living = a.entity() instanceof LivingEntity l ? l : null;
        if (explosion && living == null) {
            return null;
        }
        Entity pusher = a.other();
        Entity attacker = pusher;
        if (explosion && EntityEvents.entity(a.e(), SoulEvents.ActionEvent.holder) instanceof Entity causer) {
            attacker = causer;
        }
        // Bukkit's final knockback is the velocity the entity ends with: its current one plus the push.
        // Since events 1.20 the server tells the velocity the push starts from.
        Vector velocity =
                NativeProps.hasEvents20() ? a.from().toVector() : a.entity().getVelocity();
        Vector after = velocity.clone().add(push);
        io.papermc.paper.event.entity.EntityKnockbackEvent.Cause cause = explosion
                ? io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.EXPLOSION
                : pusher != null && living != null
                        ? io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.ENTITY_ATTACK
                        : a.cause() == SoulEvents.KNOCKBACK_CAUSE_DAMAGE
                                ? io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.DAMAGE
                                : io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.UNKNOWN;
        org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause legacy = explosion
                ? org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause.EXPLOSION
                : pusher != null
                        ? org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause.ENTITY_ATTACK
                        : org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause.DAMAGE;
        List<Event> events = new ArrayList<>();
        io.papermc.paper.event.entity.EntityKnockbackEvent paper = null;
        org.bukkit.event.entity.EntityKnockbackEvent bukkit = null;
        // Bukkit's event first, then Paper's (as Paper fires them).
        if (living != null && Events.listens(org.bukkit.event.entity.EntityKnockbackEvent.class)) {
            bukkit = pusher != null
                    ? new org.bukkit.event.entity.EntityKnockbackByEntityEvent(
                            living, pusher, legacy, a.amount(), push.clone(), after.clone())
                    : new org.bukkit.event.entity.EntityKnockbackEvent(
                            living, legacy, a.amount(), push.clone(), after.clone());
            events.add(bukkit);
        }
        if (Events.listens(io.papermc.paper.event.entity.EntityKnockbackEvent.class)) {
            paper = attacker != null && living != null
                    ? new com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent(
                            living, attacker, cause, (float) a.amount(), push.clone())
                    : new io.papermc.paper.event.entity.EntityKnockbackEvent(a.entity(), cause, push.clone());
            events.add(paper);
        }
        if (events.isEmpty()) {
            return null;
        }
        io.papermc.paper.event.entity.EntityKnockbackEvent p = paper;
        org.bukkit.event.entity.EntityKnockbackEvent b = bukkit;
        return new EventStates.Fire(a.e(), events, () -> {
            Vector v = p != null ? p.getKnockback() : push;
            if (b != null && !b.getFinalKnockback().equals(after)) {
                v = b.getFinalKnockback().clone().subtract(velocity);
            }
            a.to(v);
        });
    }

    /** {@code gone} keeps its last state; its health too, unless it died or turned into another entity. */
    private static void keep(VEntity gone, int cause) {
        gone.keepRemoved(
                cause == SoulEvents.REMOVE_CAUSE_UNLOAD,
                cause != SoulEvents.REMOVE_CAUSE_DEATH && cause != SoulEvents.REMOVE_CAUSE_TRANSFORMATION);
    }

    private static Events.State removed(ActionEvents.A a) {
        // The facade plugins hold keeps the entity's last state (after the listeners, which see
        // it in its world); not one that moves to another world, which lives on (Paper's entity
        // object moves with it). Servers before events 1.72 do not tell it from an unloaded one.
        VEntity kept = Facades.removing(a.entity().getUniqueId());
        if (a.entity().getType() != org.bukkit.entity.EntityType.PLAYER) {
            VPlayerViews.removed(a.entity().getUniqueId());
        }
        boolean unloads = a.cause() == SoulEvents.REMOVE_CAUSE_UNLOAD;
        boolean moves = unloads && (a.flags() & 1) != 0;
        if (moves || unloads && SoulEvents.hostMinor() < 72) {
            if (kept != null) Facades.moving(kept);
            kept = null;
        }
        if (a.cause() == SoulEvents.REMOVE_CAUSE_PLUGIN && ApiEvents.removedByCall(a.entity())) {
            return null;
        }
        boolean again = VEntityBody.removedByPlugin(a.entity());
        if (!again) {
            VEntityBody.removed(a.entity(), a.cause());
        }
        List<Event> events = new ArrayList<>(2);
        // Paper's ArmorStand.kill removes the stand without a cause: no EntityRemoveEvent.
        boolean standKilled =
                a.cause() == SoulEvents.REMOVE_CAUSE_DEATH && a.entity() instanceof org.bukkit.entity.ArmorStand;
        // Paper removes a player (quit, world change) without an EntityRemoveEvent.
        // (a quitting player's entity may already answer as a plain entity of type PLAYER).
        boolean player = a.entity() instanceof org.bukkit.entity.Player
                || a.entity().getType() == org.bukkit.entity.EntityType.PLAYER;
        // So does a move to another world.
        // Nor does it name a cause where an entity makes way for something else (a copper golem for its statue).
        boolean discarded = a.cause() == SoulEvents.REMOVE_CAUSE_DISCARD;
        if (!standKilled && !discarded && !player && !moves && Events.listens(EntityRemoveEvent.class)) {
            EntityRemoveEvent.Cause cause = switch (a.cause()) {
                case SoulEvents.REMOVE_CAUSE_DEATH -> EntityRemoveEvent.Cause.DEATH;
                case SoulEvents.REMOVE_CAUSE_DESPAWN -> EntityRemoveEvent.Cause.DESPAWN;
                case SoulEvents.REMOVE_CAUSE_DROP -> EntityRemoveEvent.Cause.DROP;
                case SoulEvents.REMOVE_CAUSE_ENTER_BLOCK -> EntityRemoveEvent.Cause.ENTER_BLOCK;
                case SoulEvents.REMOVE_CAUSE_EXPLODE -> EntityRemoveEvent.Cause.EXPLODE;
                case SoulEvents.REMOVE_CAUSE_HIT -> EntityRemoveEvent.Cause.HIT;
                case SoulEvents.REMOVE_CAUSE_MERGE -> EntityRemoveEvent.Cause.MERGE;
                case SoulEvents.REMOVE_CAUSE_OUT_OF_WORLD -> EntityRemoveEvent.Cause.OUT_OF_WORLD;
                case SoulEvents.REMOVE_CAUSE_PICKUP -> EntityRemoveEvent.Cause.PICKUP;
                case SoulEvents.REMOVE_CAUSE_PLUGIN -> EntityRemoveEvent.Cause.PLUGIN;
                case SoulEvents.REMOVE_CAUSE_TRANSFORMATION -> EntityRemoveEvent.Cause.TRANSFORMATION;
                case SoulEvents.REMOVE_CAUSE_UNLOAD -> EntityRemoveEvent.Cause.UNLOAD;
                case SoulEvents.REMOVE_CAUSE_PLAYER_QUIT -> EntityRemoveEvent.Cause.PLAYER_QUIT;
                default -> EntityRemoveEvent.Cause.DISCARD;
            };
            events.add(new EntityRemoveEvent(a.entity(), cause));
        }
        // As Paper: after the removal event, and the entity is in no world while it runs.
        boolean leaves = !again && Events.listens(EntityRemoveFromWorldEvent.class);
        if (leaves) {
            events.add(new EntityRemoveFromWorldEvent(a.entity(), a.entity().getWorld()));
        }
        if (events.isEmpty()) {
            if (kept != null && a.held()) keep(kept, a.cause());
            return null;
        }
        var fire = new EventStates.Fire(a.e(), events, null).inTurn();
        VEntity last = kept;
        int cause = a.cause();
        if (!leaves || !(a.entity() instanceof VEntityBase leaving)) {
            return last == null ? fire : fire.then(() -> keep(last, cause));
        }
        // A single event has no beginning.
        leaving.outside = events.size() == 1;
        return fire.beginning(event -> leaving.outside = event instanceof EntityRemoveFromWorldEvent)
                .then(() -> {
                    leaving.outside = false;
                    if (last != null) keep(last, cause);
                });
    }

    private static Events.State dragon(ActionEvents.A a) {
        if (!Events.listens(EnderDragonChangePhaseEvent.class) || !(a.entity() instanceof EnderDragon d)) {
            return null;
        }
        EnderDragon.Phase[] phases = EnderDragon.Phase.values();
        int now = a.value();
        int before = a.extra();
        EnderDragonChangePhaseEvent ev = new EnderDragonChangePhaseEvent(
                d,
                before >= 0 && before < phases.length ? phases[before] : null,
                phases[Math.clamp(now, 0, phases.length - 1)]);
        return EventStates.Fire.of(a.e(), ev, () -> a.value(ev.getNewPhase().ordinal()))
                .follows(
                        JAVA_INT,
                        SoulEvents.ActionEvent.value,
                        v -> ev.setNewPhase(phases[Math.clamp((int) v, 0, phases.length - 1)]));
    }

    private static Events.State escape(ActionEvents.A a) {
        if (!Events.listens(EndermanEscapeEvent.class) || !(a.entity() instanceof Enderman m)) {
            return null;
        }
        EndermanEscapeEvent.Reason reason = switch (a.cause()) {
            case SoulEvents.ESCAPE_REASON_INDIRECT -> EndermanEscapeEvent.Reason.INDIRECT;
            case SoulEvents.ESCAPE_REASON_CRITICAL_HIT -> EndermanEscapeEvent.Reason.CRITICAL_HIT;
            case SoulEvents.ESCAPE_REASON_STARE -> EndermanEscapeEvent.Reason.STARE;
            case SoulEvents.ESCAPE_REASON_DROWN -> EndermanEscapeEvent.Reason.DROWN;
            default -> EndermanEscapeEvent.Reason.RUNAWAY;
        };
        return EventStates.Fire.of(a.e(), new EndermanEscapeEvent(m, reason));
    }

    private static Events.State hatch(ActionEvents.A a) {
        if (!Events.listens(ThrownEggHatchEvent.class) || !(a.entity() instanceof Egg egg)) {
            return null;
        }
        String type = a.key();
        NamespacedKey key = type == null ? null : NamespacedKey.fromString(type);
        EntityType hatched = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
        ThrownEggHatchEvent ev = new ThrownEggHatchEvent(
                egg, (a.flags() & 1) != 0, (byte) a.value(), hatched == null ? EntityType.CHICKEN : hatched);
        return EventStates.Fire.of(a.e(), ev, () -> {
                    a.value(ev.getNumHatches());
                    a.flags(ev.isHatching());
                })
                .follows(JAVA_INT, SoulEvents.ActionEvent.value, v -> ev.setNumHatches((byte) v))
                .follows(JAVA_INT, SoulEvents.ActionEvent.flags, v -> ev.setHatching(((int) v & 1) != 0));
    }

    /** Paper's lightning events of a conversion ({@code ENTITY_TRANSFORM} with {@code LIGHTNING}). */
    static Event zap(Entity from, org.bukkit.entity.LightningStrike bolt, Entity to) {
        if (from instanceof org.bukkit.entity.Pig pig && to instanceof org.bukkit.entity.PigZombie z) {
            return Events.listens(org.bukkit.event.entity.PigZapEvent.class)
                    ? new org.bukkit.event.entity.PigZapEvent(pig, bolt, z)
                    : null;
        }
        if (Events.listens(com.destroystokyo.paper.event.entity.EntityZapEvent.class)) {
            return new com.destroystokyo.paper.event.entity.EntityZapEvent(from, bolt, to);
        }
        return null;
    }
}
