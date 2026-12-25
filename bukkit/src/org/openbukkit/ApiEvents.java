// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulEvents;

/**
 * The events Paper fires while a plugin's own API call changes something (a potion effect, a pose,
 * a respawn point, a cooldown): the server's events for such a change would re-enter the
 * plugin's call and are not delivered, so the layer fires them in the call, before the change,
 * and a cancelled one stops it.
 */
final class ApiEvents {
    private ApiEvents() {}

    /** The entity a plugin's {@code kill} kills on this thread right now. */
    private static final ThreadLocal<java.util.UUID> KILLED = new ThreadLocal<>();

    /**
     * Runs a plugin's {@code kill} of {@code entity}: as on Paper it dies without the damage
     * event, and a player without the push's velocity event.
     */
    static void killing(Entity entity, Runnable kill) {
        java.util.UUID before = KILLED.get();
        KILLED.set(entity.getUniqueId());
        try {
            kill.run();
        } finally {
            KILLED.set(before);
        }
    }

    /** Whether {@code entity} is being killed by a plugin's {@code kill} on this thread. */
    static boolean killing(Entity entity) {
        java.util.UUID killed = KILLED.get();
        return killed != null && entity != null && killed.equals(entity.getUniqueId());
    }

    /** The death sound of {@code victim}: not played for a silent one, an armour stand or a plugin's kill. */
    static void deathSound(org.bukkit.event.entity.EntityDeathEvent event, org.bukkit.entity.LivingEntity victim) {
        event.setDeathSound(victim.getDeathSound());
        event.setDeathSoundCategory(victim.getSoundCategory());
        event.setDeathSoundVolume(1.0f);
        event.setShouldPlayDeathSound(
                !victim.isSilent() && !(victim instanceof org.bukkit.entity.ArmorStand) && !killing(victim));
    }

    /** Fires {@code event}; false when it is cancelled. */
    static boolean call(Event event) {
        Layer.server.pluginManager.callEvent(event);
        return !(event instanceof Cancellable c) || !c.isCancelled();
    }

    // ----- Potion effects

    /** A plugin removes an effect; false when the event is cancelled. */
    static boolean potionRemoved(Entity entity, PotionEffect before) {
        if (before == null
                || !(entity instanceof LivingEntity living)
                || entity instanceof Player
                || !Events.listens(EntityPotionEffectEvent.class)) {
            return true;
        }
        return call(new EntityPotionEffectEvent(
                living,
                before,
                null,
                null,
                EntityPotionEffectEvent.Cause.PLUGIN,
                EntityPotionEffectEvent.Action.REMOVED,
                false));
    }

    /** A plugin clears the effects: one event each; the effects whose event was not cancelled. */
    static List<PotionEffect> potionsCleared(Entity entity, Collection<PotionEffect> effects) {
        List<PotionEffect> out = new ArrayList<>(effects);
        if (!(entity instanceof LivingEntity living) || !Events.listens(EntityPotionEffectEvent.class)) {
            return out;
        }
        out.removeIf(e -> !call(new EntityPotionEffectEvent(
                living,
                e,
                null,
                null,
                EntityPotionEffectEvent.Cause.PLUGIN,
                EntityPotionEffectEvent.Action.CLEARED,
                false)));
        return out;
    }

    // ----- Removal

    /** Plugin removals whose server event may arrive during the native call or later. */
    private static final Set<java.util.UUID> REMOVED_NOW = Collections.newSetFromMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<java.util.UUID, Boolean> eldest) {
            return size() > 1024;
        }
    });

    /** The entity this thread's plugin call removes, until its removal events ran. */
    private static final ThreadLocal<Entity> REMOVING = new ThreadLocal<>();

    /**
     * A plugin removes {@code entity} with {@code remove}: Paper's removal events run before the
     * exit events of its passengers, so when the server's own event arrives within the call, else
     * (a queued removal) after it. {@code keep} makes the entity answer from its last state once
     * the server has it no more: before the events of a queued removal, whose listeners read it.
     */
    static void removing(Entity entity, Runnable remove, Runnable keep) {
        synchronized (REMOVED_NOW) {
            REMOVED_NOW.add(entity.getUniqueId());
        }
        Entity outer = REMOVING.get();
        REMOVING.set(entity);
        try {
            remove.run();
            boolean announce = REMOVING.get() == entity;
            keep.run();
            if (announce) {
                removed(entity);
            }
        } catch (RuntimeException | Error failure) {
            removedNow(entity);
            throw failure;
        } finally {
            REMOVING.set(outer);
        }
    }

    /** The server removes {@code entity} for a plugin's call: false when no call handles its events. */
    static boolean removedByCall(Entity entity) {
        if (!removedNow(entity)) {
            return false;
        }
        Entity called = REMOVING.get();
        if (called != null && called.getUniqueId().equals(entity.getUniqueId())) {
            REMOVING.remove();
            removed(called);
        }
        return true;
    }

    /** The entity whose removal events a plugin's removal fires on this thread now. */
    private static final ThreadLocal<Entity> ANNOUNCING = new ThreadLocal<>();

    /** Whether a listener of the removal events of {@code entity} is called now: it goes already. */
    static boolean announcing(Entity entity) {
        return entity.equals(ANNOUNCING.get());
    }

    /** A plugin removes {@code entity}: Paper's removal events now, cause {@code PLUGIN}. */
    private static void removed(Entity entity) {
        VEntityBody.removed(entity, SoulEvents.REMOVE_CAUSE_PLUGIN);
        Entity outer = ANNOUNCING.get();
        ANNOUNCING.set(entity);
        try {
            if (!(entity instanceof VEntity v && v.unadded) && Events.listens(EntityRemoveFromWorldEvent.class)) {
                call(new EntityRemoveFromWorldEvent(entity, entity.getWorld()));
            }
            if (Events.listens(EntityRemoveEvent.class)) {
                call(new EntityRemoveEvent(entity, EntityRemoveEvent.Cause.PLUGIN));
            }
        } finally {
            ANNOUNCING.set(outer);
        }
    }

    /** A plugin removes {@code entity}, which is in no world (not yet, or no more): Paper's {@code EntityRemoveEvent} alone. */
    static void removedOutsideWorld(Entity entity) {
        VEntityBody.removed(entity, SoulEvents.REMOVE_CAUSE_PLUGIN);
        if (Events.listens(EntityRemoveEvent.class)) {
            call(new EntityRemoveEvent(entity, EntityRemoveEvent.Cause.PLUGIN));
        }
    }

    /** Whether a plugin call handles the removal events of {@code entity} (once). */
    private static boolean removedNow(Entity entity) {
        synchronized (REMOVED_NOW) {
            return REMOVED_NOW.remove(entity.getUniqueId());
        }
    }

    // ----- Entity state

    /** A plugin teleports an entity other than a player: where it goes, null when cancelled. */
    static Location teleport(Entity entity, Location to) {
        if (!Events.listens(org.bukkit.event.entity.EntityTeleportEvent.class)) {
            return to;
        }
        var event = new org.bukkit.event.entity.EntityTeleportEvent(entity, entity.getLocation(), to);
        return call(event) ? event.getTo() : null;
    }

    /**
     * A plugin seats {@code passenger} on {@code vehicle}: Bukkit's {@code VehicleEnterEvent} (a
     * vehicle) and {@code EntityMountEvent}; false when one is cancelled.
     */
    static boolean mount(Entity passenger, Entity vehicle) {
        if (vehicle instanceof org.bukkit.entity.Vehicle v
                && Events.listens(org.bukkit.event.vehicle.VehicleEnterEvent.class)
                && !call(new org.bukkit.event.vehicle.VehicleEnterEvent(v, passenger))) {
            return false;
        }
        return !Events.listens(org.bukkit.event.entity.EntityMountEvent.class)
                || call(new org.bukkit.event.entity.EntityMountEvent(passenger, vehicle));
    }

    /** A plugin changes an entity's pose (only a change fires). */
    static void pose(Entity entity, org.bukkit.entity.Pose before, org.bukkit.entity.Pose pose) {
        if (before != pose && Events.listens(org.bukkit.event.entity.EntityPoseChangeEvent.class)) {
            call(new org.bukkit.event.entity.EntityPoseChangeEvent(entity, pose));
        }
    }

    /** A plugin starts or stops an entity's swimming (only a change fires); false when cancelled. */
    static boolean swim(LivingEntity entity, boolean before, boolean swimming) {
        return before == swimming
                || !entity.isValid()
                || !Events.listens(org.bukkit.event.entity.EntityToggleSwimEvent.class)
                || call(new org.bukkit.event.entity.EntityToggleSwimEvent(entity, swimming));
    }

    /**
     * A plugin pushes a living entity ({@code knockback}): Paper's and Bukkit's knockback events
     * (cause unknown); the push to apply, or null when one is cancelled.
     */
    static Vector knockback(LivingEntity entity, double strength, Vector push) {
        Vector out = push;
        if (Events.listens(org.bukkit.event.entity.EntityKnockbackEvent.class)) {
            var bukkit = new org.bukkit.event.entity.EntityKnockbackEvent(
                    entity,
                    org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause.UNKNOWN,
                    strength,
                    push.clone(),
                    push.clone());
            if (!call(bukkit)) {
                return null;
            }
            out = bukkit.getFinalKnockback();
        }
        if (Events.listens(io.papermc.paper.event.entity.EntityKnockbackEvent.class)) {
            var paper = new io.papermc.paper.event.entity.EntityKnockbackEvent(
                    entity, io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.UNKNOWN, out.clone());
            if (!call(paper)) {
                return null;
            }
            out = paper.getKnockback();
        }
        return out;
    }

    /** A plugin hides an entity from players by default: {@code PlayerHideEntityEvent} for each who saw it. */
    static void hiddenByDefault(Entity entity) {
        if (!Events.listens(org.bukkit.event.player.PlayerHideEntityEvent.class)) {
            return;
        }
        for (Player p : Layer.server.getOnlinePlayers()) {
            if (!p.equals(entity) && p.canSee(entity)) {
                call(new org.bukkit.event.player.PlayerHideEntityEvent(p, entity));
            }
        }
    }

    /** A plugin sets a game rule ({@code rule} null: no event); the value to set, or null when cancelled. */
    static String gameRule(org.bukkit.World world, org.bukkit.GameRule<?> rule, String value) {
        if (rule == null || !Events.listens(io.papermc.paper.event.world.WorldGameRuleChangeEvent.class)) {
            return value;
        }
        var event = new io.papermc.paper.event.world.WorldGameRuleChangeEvent(world, null, rule, value);
        return call(event) ? event.getValue() : null;
    }

    // ----- Players

    /** A plugin sets a respawn point; the point to set, or null when an event is cancelled. */
    @SuppressWarnings("deprecation")
    static Location respawn(Player player, Location at, boolean force) {
        Location out = at;
        if (Events.listens(org.bukkit.event.player.PlayerSpawnChangeEvent.class)) {
            var bukkit = new org.bukkit.event.player.PlayerSpawnChangeEvent(
                    player, out, force, org.bukkit.event.player.PlayerSpawnChangeEvent.Cause.PLUGIN);
            if (!call(bukkit)) {
                return null;
            }
            out = bukkit.getNewSpawn();
        }
        if (Events.listens(com.destroystokyo.paper.event.player.PlayerSetSpawnEvent.class)) {
            var paper = new com.destroystokyo.paper.event.player.PlayerSetSpawnEvent(
                    player,
                    com.destroystokyo.paper.event.player.PlayerSetSpawnEvent.Cause.PLUGIN,
                    out,
                    force,
                    false,
                    null);
            if (!call(paper)) {
                return null;
            }
            out = paper.getLocation();
        }
        return out;
    }

    /** A plugin sets an item cooldown; the ticks to set, or -1 when the event is cancelled. */
    static int cooldown(Player player, org.bukkit.Material material, String group, int ticks) {
        org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(group);
        if (key == null) {
            return ticks;
        }
        io.papermc.paper.event.player.PlayerItemGroupCooldownEvent event;
        if (material != null) {
            if (!Events.listens(io.papermc.paper.event.player.PlayerItemCooldownEvent.class)) {
                return ticks;
            }
            event = new io.papermc.paper.event.player.PlayerItemCooldownEvent(player, material, key, ticks);
        } else {
            if (!Events.listens(io.papermc.paper.event.player.PlayerItemGroupCooldownEvent.class)) {
                return ticks;
            }
            event = new io.papermc.paper.event.player.PlayerItemGroupCooldownEvent(player, key, ticks);
        }
        return call(event) ? event.getCooldown() : -1;
    }

    /** A plugin sets the experience pickup cooldown; the ticks to set. */
    static int expCooldown(Player player, int ticks) {
        if (!Events.listens(org.bukkit.event.player.PlayerExpCooldownChangeEvent.class)) {
            return ticks;
        }
        var event = new org.bukkit.event.player.PlayerExpCooldownChangeEvent(
                player, ticks, org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason.PLUGIN);
        call(event);
        return event.getNewCooldown();
    }

    /** A plugin opens a sign's editor: Paper's and Bukkit's events; false when one is cancelled. */
    @SuppressWarnings("deprecation")
    static boolean signOpened(Player player, org.bukkit.block.Sign sign, org.bukkit.block.sign.Side side) {
        if (Events.listens(io.papermc.paper.event.player.PlayerOpenSignEvent.class)
                && !call(new io.papermc.paper.event.player.PlayerOpenSignEvent(
                        player, sign, side, io.papermc.paper.event.player.PlayerOpenSignEvent.Cause.PLUGIN))) {
            return false;
        }
        return !Events.listens(org.bukkit.event.player.PlayerSignOpenEvent.class)
                || call(new org.bukkit.event.player.PlayerSignOpenEvent(
                        player, sign, side, org.bukkit.event.player.PlayerSignOpenEvent.Cause.PLUGIN));
    }
}
