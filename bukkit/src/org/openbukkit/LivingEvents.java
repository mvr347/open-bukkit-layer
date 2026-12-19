// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.uuid;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.Event;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native events of living things → Bukkit events: food level, regained health, catching fire,
 * bow shots, entities changing blocks, splash potions and area effect clouds.
 */
final class LivingEvents {
    private LivingEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(FoodLevelChangeEvent.class, SoulEvents.event.PLAYER_FOOD_LEVEL_CHANGE);
        m.put(EntityRegainHealthEvent.class, SoulEvents.event.ENTITY_REGAIN_HEALTH);
        m.put(EntityCombustEvent.class, SoulEvents.event.ENTITY_COMBUST);
        m.put(EntityCombustByEntityEvent.class, SoulEvents.event.ENTITY_COMBUST);
        m.put(EntityCombustByBlockEvent.class, SoulEvents.event.ENTITY_COMBUST);
        m.put(EntityShootBowEvent.class, SoulEvents.event.ENTITY_SHOOT_BOW);
        m.put(EntityChangeBlockEvent.class, SoulEvents.event.ENTITY_CHANGE_BLOCK);
        m.put(PotionSplashEvent.class, SoulEvents.event.POTION_SPLASH);
        m.put(AreaEffectCloudApplyEvent.class, SoulEvents.event.AREA_EFFECT_CLOUD_APPLY);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.event.PLAYER_FOOD_LEVEL_CHANGE -> food(h.reinterpret(SoulEvents.FoodLevelEvent.SIZE));
            case SoulEvents.event.ENTITY_REGAIN_HEALTH -> regain(h.reinterpret(SoulEvents.RegainHealthEvent.SIZE));
            case SoulEvents.event.ENTITY_COMBUST -> combust(h.reinterpret(SoulEvents.CombustEvent.SIZE));
            case SoulEvents.event.ENTITY_SHOOT_BOW -> shoot(h.reinterpret(SoulEvents.ShootBowEvent.SIZE));
            case SoulEvents.event.ENTITY_CHANGE_BLOCK -> changeBlock(h.reinterpret(SoulEvents.ChangeBlockEvent.SIZE));
            case SoulEvents.event.POTION_SPLASH -> splash(h.reinterpret(SoulEvents.PotionSplashEvent.SIZE));
            case SoulEvents.event.AREA_EFFECT_CLOUD_APPLY -> cloud(h.reinterpret(SoulEvents.PotionSplashEvent.SIZE));
            default -> null;
        };
    }

    /** An entity of the event's world (the context's), a player wherever it is; null for none. */
    private static Entity entity(MemorySegment e, long offset) {
        UUID id = uuid(e, offset);
        if (id.equals(WorldEvents.NIL)) {
            return null;
        }
        VPlayer p = Layer.server.players.get(id);
        if (p != null) {
            return p;
        }
        VWorld w = WorldEvents.contextWorld();
        return w == null ? null : WorldEvents.entity(w, id, null);
    }

    private static Events.State food(MemorySegment e) {
        if (!Events.listens(FoodLevelChangeEvent.class)
                || !(Layer.server.players.get(uuid(e, SoulEvents.FoodLevelEvent.player)) instanceof HumanEntity who)) {
            return null;
        }
        var item = WorldEvents.stack(e, SoulEvents.FoodLevelEvent.item);
        int newLevel = e.get(JAVA_INT, SoulEvents.FoodLevelEvent.food_level);
        var event = new FoodLevelChangeEvent(
                who,
                newLevel,
                item.getType().isAir() ? null : item);
        return EventStates.Fire.of(
                e, event, () -> {
                    int applied = event.getFoodLevel();
                    e.set(JAVA_INT, SoulEvents.FoodLevelEvent.food_level, applied);
                    if (!event.isCancelled() && who instanceof VPlayer vp) {
                        vp.cachedProps.put(org.openbukkit.abi.SoulEntities.prop.PLAYER_FOOD, (double) applied);
                    }
                });
    }

    private static Events.State regain(MemorySegment e) {
        Entity who = entity(e, SoulEvents.RegainHealthEvent.entity);
        if (who == null || !Events.listens(EntityRegainHealthEvent.class)) {
            return null;
        }
        EntityRegainHealthEvent.RegainReason reason = switch (e.get(JAVA_INT, SoulEvents.RegainHealthEvent.reason)) {
            case SoulEvents.regain_reason.REGEN -> EntityRegainHealthEvent.RegainReason.REGEN;
            case SoulEvents.regain_reason.SATIATED -> EntityRegainHealthEvent.RegainReason.SATIATED;
            case SoulEvents.regain_reason.EATING -> EntityRegainHealthEvent.RegainReason.EATING;
            case SoulEvents.regain_reason.ENDER_CRYSTAL -> EntityRegainHealthEvent.RegainReason.ENDER_CRYSTAL;
            case SoulEvents.regain_reason.MAGIC -> EntityRegainHealthEvent.RegainReason.MAGIC;
            case SoulEvents.regain_reason.MAGIC_REGEN -> EntityRegainHealthEvent.RegainReason.MAGIC_REGEN;
            case SoulEvents.regain_reason.WITHER_SPAWN -> EntityRegainHealthEvent.RegainReason.WITHER_SPAWN;
            case SoulEvents.regain_reason.WITHER -> EntityRegainHealthEvent.RegainReason.WITHER;
            default -> EntityRegainHealthEvent.RegainReason.CUSTOM;
        };
        boolean fast = NativeProps.hasEvents18() && e.get(JAVA_INT, SoulEvents.RegainHealthEvent.fast) != 0;
        var event =
                new EntityRegainHealthEvent(who, e.get(JAVA_FLOAT, SoulEvents.RegainHealthEvent.amount), reason, fast);
        return EventStates.Fire.of(
                e, event, () -> e.set(JAVA_FLOAT, SoulEvents.RegainHealthEvent.amount, (float) event.getAmount()));
    }

    private static Events.State combust(MemorySegment e) {
        Entity who = entity(e, SoulEvents.CombustEvent.entity);
        if (who == null || !Events.listens(EntityCombustEvent.class)) {
            return null;
        }
        float seconds = e.get(JAVA_FLOAT, SoulEvents.CombustEvent.seconds);
        EntityCombustEvent event = switch (e.get(JAVA_INT, SoulEvents.CombustEvent.cause)) {
            case SoulEvents.combust_cause.ENTITY -> {
                Entity by = entity(e, SoulEvents.CombustEvent.combuster);
                yield by == null
                        ? new EntityCombustEvent(who, seconds)
                        : new EntityCombustByEntityEvent(by, who, seconds);
            }
            case SoulEvents.combust_cause.BLOCK ->
                who.getWorld() instanceof VWorld w
                        ? new EntityCombustByBlockEvent(
                                WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.CombustEvent.pos)), who, seconds)
                        : new EntityCombustEvent(who, seconds);
            default -> new EntityCombustEvent(who, seconds);
        };
        return EventStates.Fire.of(
                e, event, () -> e.set(JAVA_FLOAT, SoulEvents.CombustEvent.seconds, event.getDuration()));
    }

    private static Events.State shoot(MemorySegment e) {
        if (!Events.listens(EntityShootBowEvent.class)
                || !(entity(e, SoulEvents.ShootBowEvent.shooter) instanceof LivingEntity shooter)
                || !(shooter.getWorld() instanceof VWorld w)) {
            return null;
        }
        Location at = shooter.getEyeLocation();
        Entity projectile = VEntity.pending(
                w,
                uuid(e, SoulEvents.ShootBowEvent.projectile),
                VEntity.typeOf(WorldEvents.key(e, SoulEvents.ShootBowEvent.projectile_kind)),
                at);
        EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.ShootBowEvent.hand) == SoulCore.hand.OFF
                ? EquipmentSlot.OFF_HAND
                : EquipmentSlot.HAND;
        var event = new EntityShootBowEvent(
                shooter,
                WorldEvents.stack(e, SoulEvents.ShootBowEvent.bow),
                WorldEvents.stack(e, SoulEvents.ShootBowEvent.consumable),
                projectile,
                hand,
                e.get(JAVA_FLOAT, SoulEvents.ShootBowEvent.force),
                true);
        return EventStates.Fire.of(e, event);
    }

    private static Events.State changeBlock(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.ChangeBlockEvent.world);
        if (w == null || !Events.listens(EntityChangeBlockEvent.class)) {
            return null;
        }
        UUID id = uuid(e, SoulEvents.ChangeBlockEvent.entity);
        VPlayer p = Layer.server.players.get(id);
        Entity who = p != null ? p : WorldEvents.entity(w, id, WorldEvents.key(e, SoulEvents.ChangeBlockEvent.kind));
        if (who == null) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.ChangeBlockEvent.pos));
        return EventStates.Fire.of(
                e,
                new EntityChangeBlockEvent(
                        who, block, VBlockData.of(e.get(JAVA_INT, SoulEvents.ChangeBlockEvent.state))));
    }

    /** The potion's reach: plugins may change the intensities (0 or less leaves an entity out). */
    private static Events.State splash(MemorySegment e) {
        if (!Events.listens(PotionSplashEvent.class)
                || !(entity(e, SoulEvents.PotionSplashEvent.potion) instanceof ThrownPotion potion)) {
            return null;
        }
        int n = WorldEvents.count(e, SoulEvents.PotionSplashEvent.entities);
        MemorySegment ids = WorldEvents.items(e, SoulEvents.PotionSplashEvent.entities, SoulCore.Uuid.SIZE);
        MemorySegment values = WorldEvents.items(e, SoulEvents.PotionSplashEvent.intensities, JAVA_DOUBLE.byteSize());
        Map<LivingEntity, Double> affected = new HashMap<>();
        LivingEntity[] order = new LivingEntity[n];
        for (int i = 0; i < n; i++) {
            if (entity(ids, i * SoulCore.Uuid.SIZE) instanceof LivingEntity l) {
                order[i] = l;
                affected.put(l, values.getAtIndex(JAVA_DOUBLE, i));
            }
        }
        var event = new PotionSplashEvent(potion, affected);
        return EventStates.Fire.of(e, event, () -> {
            for (int i = 0; i < n; i++) {
                if (order[i] != null) {
                    values.setAtIndex(JAVA_DOUBLE, i, Math.max(0, event.getIntensity(order[i])));
                }
            }
        });
    }

    /**
     * An area effect cloud about to affect the living entities in reach (the splash record:
     * {@code potion} is the cloud). Those a plugin removes from the list get intensity 0.
     */
    private static Events.State cloud(MemorySegment e) {
        if (!Events.listens(AreaEffectCloudApplyEvent.class)
                || !(entity(e, SoulEvents.PotionSplashEvent.potion) instanceof AreaEffectCloud cloud)) {
            return null;
        }
        int n = WorldEvents.count(e, SoulEvents.PotionSplashEvent.entities);
        MemorySegment ids = WorldEvents.items(e, SoulEvents.PotionSplashEvent.entities, SoulCore.Uuid.SIZE);
        MemorySegment values = WorldEvents.items(e, SoulEvents.PotionSplashEvent.intensities, JAVA_DOUBLE.byteSize());
        LivingEntity[] order = new LivingEntity[n];
        List<LivingEntity> affected = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (entity(ids, i * SoulCore.Uuid.SIZE) instanceof LivingEntity l) {
                order[i] = l;
                affected.add(l);
            }
        }
        var event = new AreaEffectCloudApplyEvent(cloud, affected);
        return EventStates.Fire.of(e, event, () -> {
            for (int i = 0; i < n; i++) {
                values.setAtIndex(
                        JAVA_DOUBLE,
                        i,
                        order[i] != null && event.getAffectedEntities().contains(order[i]) ? 1 : 0);
            }
        });
    }
}
