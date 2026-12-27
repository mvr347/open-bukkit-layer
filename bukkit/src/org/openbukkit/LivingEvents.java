// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.uuid;

import io.papermc.paper.event.entity.EntityLoadCrossbowEvent;
import io.papermc.paper.event.entity.WaterBottleSplashEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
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
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native events of living things → Bukkit events: food level, regained health, catching fire,
 * loading crossbows, bow shots, entities changing blocks, splash potions and area effect clouds.
 */
final class LivingEvents {
    private LivingEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(FoodLevelChangeEvent.class, SoulEvents.EVENT_PLAYER_FOOD_LEVEL_CHANGE);
        m.put(EntityRegainHealthEvent.class, SoulEvents.EVENT_ENTITY_REGAIN_HEALTH);
        m.put(EntityCombustEvent.class, SoulEvents.EVENT_ENTITY_COMBUST);
        m.put(EntityCombustByEntityEvent.class, SoulEvents.EVENT_ENTITY_COMBUST);
        m.put(EntityCombustByBlockEvent.class, SoulEvents.EVENT_ENTITY_COMBUST);
        m.put(EntityShootBowEvent.class, SoulEvents.EVENT_ENTITY_SHOOT_BOW);
        m.put(EntityLoadCrossbowEvent.class, SoulEvents.EVENT_ENTITY_LOAD_CROSSBOW);
        m.put(EntityChangeBlockEvent.class, SoulEvents.EVENT_ENTITY_CHANGE_BLOCK);
        m.put(PotionSplashEvent.class, SoulEvents.EVENT_POTION_SPLASH);
        m.put(WaterBottleSplashEvent.class, SoulEvents.EVENT_POTION_WATER_SPLASH);
        m.put(AreaEffectCloudApplyEvent.class, SoulEvents.EVENT_AREA_EFFECT_CLOUD_APPLY);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_FOOD_LEVEL_CHANGE -> food(h.reinterpret(SoulEvents.FoodLevelEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_REGAIN_HEALTH -> regain(h.reinterpret(SoulEvents.RegainHealthEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_COMBUST -> combust(h.reinterpret(SoulEvents.CombustEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_SHOOT_BOW -> shoot(h.reinterpret(SoulEvents.ShootBowEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_LOAD_CROSSBOW -> load(h.reinterpret(SoulEvents.LoadCrossbowEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_CHANGE_BLOCK -> changeBlock(h.reinterpret(SoulEvents.ChangeBlockEvent.SIZE));
            case SoulEvents.EVENT_POTION_SPLASH -> splash(h.reinterpret(SoulEvents.PotionSplashEvent.SIZE));
            case SoulEvents.EVENT_POTION_WATER_SPLASH -> waterSplash(h.reinterpret(SoulEvents.PotionSplashEvent.SIZE));
            case SoulEvents.EVENT_AREA_EFFECT_CLOUD_APPLY -> cloud(h.reinterpret(SoulEvents.PotionSplashEvent.SIZE));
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
        var event = new FoodLevelChangeEvent(
                who,
                e.get(JAVA_INT, SoulEvents.FoodLevelEvent.food_level),
                item.getType().isAir() ? null : item);
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.FoodLevelEvent.food_level, event.getFoodLevel()))
                .follows(JAVA_INT, SoulEvents.FoodLevelEvent.food_level, v -> event.setFoodLevel((int) v));
    }

    private static Events.State regain(MemorySegment e) {
        Entity who = entity(e, SoulEvents.RegainHealthEvent.entity);
        if (who == null || !Events.listens(EntityRegainHealthEvent.class)) {
            return null;
        }
        EntityRegainHealthEvent.RegainReason reason = switch (e.get(JAVA_INT, SoulEvents.RegainHealthEvent.reason)) {
            case SoulEvents.REGAIN_REASON_REGEN -> EntityRegainHealthEvent.RegainReason.REGEN;
            case SoulEvents.REGAIN_REASON_SATIATED -> EntityRegainHealthEvent.RegainReason.SATIATED;
            case SoulEvents.REGAIN_REASON_EATING -> EntityRegainHealthEvent.RegainReason.EATING;
            case SoulEvents.REGAIN_REASON_ENDER_CRYSTAL -> EntityRegainHealthEvent.RegainReason.ENDER_CRYSTAL;
            case SoulEvents.REGAIN_REASON_MAGIC -> EntityRegainHealthEvent.RegainReason.MAGIC;
            case SoulEvents.REGAIN_REASON_MAGIC_REGEN -> EntityRegainHealthEvent.RegainReason.MAGIC_REGEN;
            case SoulEvents.REGAIN_REASON_WITHER_SPAWN -> EntityRegainHealthEvent.RegainReason.WITHER_SPAWN;
            case SoulEvents.REGAIN_REASON_WITHER -> EntityRegainHealthEvent.RegainReason.WITHER;
            default -> EntityRegainHealthEvent.RegainReason.CUSTOM;
        };
        boolean fast = NativeProps.hasEvents18() && e.get(JAVA_INT, SoulEvents.RegainHealthEvent.fast) != 0;
        var event =
                new EntityRegainHealthEvent(who, e.get(JAVA_FLOAT, SoulEvents.RegainHealthEvent.amount), reason, fast);
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_FLOAT, SoulEvents.RegainHealthEvent.amount, (float) event.getAmount()))
                .follows(JAVA_FLOAT, SoulEvents.RegainHealthEvent.amount, v -> event.setAmount(v));
    }

    private static Events.State combust(MemorySegment e) {
        Entity who = entity(e, SoulEvents.CombustEvent.entity);
        if (who == null || !Events.listens(EntityCombustEvent.class)) {
            return null;
        }
        float seconds = e.get(JAVA_FLOAT, SoulEvents.CombustEvent.seconds);
        EntityCombustEvent event = switch (e.get(JAVA_INT, SoulEvents.CombustEvent.cause)) {
            case SoulEvents.COMBUST_CAUSE_ENTITY -> {
                Entity by = entity(e, SoulEvents.CombustEvent.combuster);
                yield by == null
                        ? new EntityCombustEvent(who, seconds)
                        : new EntityCombustByEntityEvent(by, who, seconds);
            }
            case SoulEvents.COMBUST_CAUSE_BLOCK ->
                who.getWorld() instanceof VWorld w
                        ? new EntityCombustByBlockEvent(
                                WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.CombustEvent.pos)), who, seconds)
                        : new EntityCombustEvent(who, seconds);
            default -> new EntityCombustEvent(who, seconds);
        };
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_FLOAT, SoulEvents.CombustEvent.seconds, event.getDuration()))
                .follows(JAVA_FLOAT, SoulEvents.CombustEvent.seconds, v -> event.setDuration((float) v));
    }

    private static Events.State shoot(MemorySegment e) {
        if (!Events.listens(EntityShootBowEvent.class)
                || !(entity(e, SoulEvents.ShootBowEvent.shooter) instanceof LivingEntity shooter)
                || !(shooter.getWorld() instanceof VWorld w)) {
            return null;
        }
        boolean made = NativeProps.hasEvents49();
        UUID id = uuid(e, SoulEvents.ShootBowEvent.projectile);
        EntityType type = VEntity.typeOf(WorldEvents.key(e, SoulEvents.ShootBowEvent.projectile_kind));
        Location at = made ? VEntity.create(w, id, type).getLocation() : shooter.getEyeLocation();
        Entity projectile = VEntity.pending(w, id, type, at);
        if (made) ((VEntity) projectile).unadded(true);
        EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.ShootBowEvent.hand) == SoulCore.HAND_OFF
                ? EquipmentSlot.OFF_HAND
                : EquipmentSlot.HAND;
        ItemStack bow = WorldEvents.stack(e, SoulEvents.ShootBowEvent.bow);
        var event = new EntityShootBowEvent(
                shooter,
                bow,
                WorldEvents.stack(e, SoulEvents.ShootBowEvent.consumable),
                projectile,
                hand,
                force(
                        bow != null && bow.getType() == Material.CROSSBOW,
                        shooter instanceof Player,
                        e.get(JAVA_FLOAT, SoulEvents.ShootBowEvent.force),
                        NativeProps.hasEvents48()),
                true);
        // The projectile has its motion and fire before the event: no fresh values for it.
        return ((VEntity) projectile)
                .announcedBy(EventStates.Fire.of(e, event), false, made ? () -> shot(e, event, projectile) : null);
    }

    /**
     * What the listeners left of the shot, as Paper does it: the event's projectile goes with a
     * cancelled shot, also one a plugin put in; another entity than the server's flies in its place.
     */
    private static void shot(MemorySegment e, EntityShootBowEvent event, Entity made) {
        try {
            Entity flies = event.getProjectile();
            if (event.isCancelled()) {
                if (flies != null) flies.remove();
            } else if (flies == null || !flies.getUniqueId().equals(made.getUniqueId())) {
                UUID id = flies == null ? WorldEvents.NIL : flies.getUniqueId();
                long at = SoulEvents.ShootBowEvent.projectile;
                e.set(JAVA_LONG, at + SoulCore.Uuid.hi, id.getMostSignificantBits());
                e.set(JAVA_LONG, at + SoulCore.Uuid.lo, id.getLeastSignificantBits());
            }
        } finally {
            ((VEntity) made).unadded(false);
        }
    }

    /**
     * {@code EntityShootBowEvent.getForce} as Paper has it: a bow's draw, 1 for every shot of a
     * crossbow (the server reports its projectile's speed). A server whose event lacks the draw
     * ({@code draws} false) reports the arrow's speed: three times a player's draw, a fixed one for
     * mobs, which shoot fully drawn.
     */
    static float force(boolean crossbow, boolean player, float reported, boolean draws) {
        if (crossbow) {
            return 1f;
        }
        if (draws) {
            return reported;
        }
        return player ? reported / 3f : 1f;
    }

    /** The crossbow is the one in the entity's hand, as on Paper: what listeners change in it stays. */
    private static Events.State load(MemorySegment e) {
        if (!Events.listens(EntityLoadCrossbowEvent.class)
                || !(entity(e, SoulEvents.LoadCrossbowEvent.entity) instanceof LivingEntity who)) {
            return null;
        }
        EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.LoadCrossbowEvent.hand) == SoulCore.HAND_OFF
                ? EquipmentSlot.OFF_HAND
                : EquipmentSlot.HAND;
        ItemStack crossbow = who.getEquipment() == null ? null : VEquipment.live(who, hand);
        if (crossbow == null || crossbow.getType() != Material.CROSSBOW) {
            crossbow = WorldEvents.stack(e, SoulEvents.LoadCrossbowEvent.crossbow);
        }
        var event = new EntityLoadCrossbowEvent(who, crossbow, hand);
        event.setConsumeItem(e.get(JAVA_INT, SoulEvents.LoadCrossbowEvent.consume) != 0);
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.LoadCrossbowEvent.consume, event.shouldConsumeItem() ? 1 : 0))
                .followsFlag(SoulEvents.LoadCrossbowEvent.consume, event::setConsumeItem);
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
            return null; // a dispenser with honeycomb, for which Paper has no event but the dispense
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
        Hit hit = Hit.of(e, potion);
        var event = new PotionSplashEvent(potion, hit.entity, hit.block, hit.face, affected);
        return EventStates.Fire.of(e, event, () -> {
            for (int i = 0; i < n; i++) {
                if (order[i] != null) {
                    values.setAtIndex(JAVA_DOUBLE, i, Math.max(0, event.getIntensity(order[i])));
                }
            }
        });
    }

    /** What a breaking potion hit: an entity, a block and its face, or nothing (nulls). */
    private record Hit(Entity entity, Block block, BlockFace face) {
        static Hit of(MemorySegment e, ThrownPotion potion) {
            if (!NativeProps.hasEvents59()) {
                return new Hit(null, null, null);
            }
            Entity entity = LivingEvents.entity(e, SoulEvents.PotionSplashEvent.hit);
            if (e.get(JAVA_INT, SoulEvents.PotionSplashEvent.state) == SoulCore.BLOCK_STATE_NONE
                    || !(potion.getWorld() instanceof VWorld w)) {
                return new Hit(entity, null, null);
            }
            return new Hit(
                    entity,
                    WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.PotionSplashEvent.pos)),
                    WorldEvents.face(e.get(JAVA_INT, SoulEvents.PotionSplashEvent.face)));
        }
    }

    /**
     * Any potion that breaks, before its water works: Paper fires {@code WaterBottleSplashEvent}, a
     * {@code PotionSplashEvent}, for every one, with those the water hurts, puts out and rehydrates.
     */
    private static Events.State waterSplash(MemorySegment e) {
        if (!Events.listens(PotionSplashEvent.class)
                || !(entity(e, SoulEvents.PotionSplashEvent.potion) instanceof ThrownPotion potion)) {
            return null;
        }
        int n = WorldEvents.count(e, SoulEvents.PotionSplashEvent.entities);
        MemorySegment ids = WorldEvents.items(e, SoulEvents.PotionSplashEvent.entities, SoulCore.Uuid.SIZE);
        MemorySegment hurt = WorldEvents.items(e, SoulEvents.PotionSplashEvent.intensities, JAVA_DOUBLE.byteSize());
        MemorySegment water = WorldEvents.items(e, SoulEvents.PotionSplashEvent.water, JAVA_INT.byteSize());
        Map<LivingEntity, Double> damage = new HashMap<>();
        Set<LivingEntity> rehydrate = new HashSet<>();
        Set<LivingEntity> extinguish = new HashSet<>();
        List<LivingEntity> order = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            LivingEntity l = entity(ids, i * SoulCore.Uuid.SIZE) instanceof LivingEntity living ? living : null;
            order.add(l);
            if (l == null) {
                continue;
            }
            int does = water.getAtIndex(JAVA_INT, i);
            if (hurt.getAtIndex(JAVA_DOUBLE, i) > 0) damage.put(l, 1.0);
            if ((does & SoulEvents.POTION_WATER_REHYDRATE) != 0) rehydrate.add(l);
            if ((does & SoulEvents.POTION_WATER_EXTINGUISH) != 0) extinguish.add(l);
        }
        Hit hit = Hit.of(e, potion);
        var event = new WaterBottleSplashEvent(potion, hit.entity, hit.block, hit.face, damage, rehydrate, extinguish);
        return EventStates.Fire.of(e, event, () -> {
                    for (int i = 0; i < n; i++) {
                        LivingEntity l = order.get(i);
                        if (l != null) {
                            hurt.setAtIndex(JAVA_DOUBLE, i, event.getIntensity(l) > 0 ? 1 : 0);
                            water.setAtIndex(
                                    JAVA_INT,
                                    i,
                                    (rehydrate.contains(l) ? SoulEvents.POTION_WATER_REHYDRATE : 0)
                                            | (extinguish.contains(l) ? SoulEvents.POTION_WATER_EXTINGUISH : 0));
                        }
                    }
                })
                .then(() -> {
                    if (!event.isCancelled()) {
                        waterAdded(event, order);
                    }
                });
    }

    /** What the water does to the entities listeners added: the server knows only those it named ({@code named}). */
    private static void waterAdded(WaterBottleSplashEvent event, List<LivingEntity> named) {
        for (LivingEntity l : event.getToDamage()) {
            if (!named.contains(l)) {
                DamageSource.Builder source =
                        DamageSource.builder(DamageType.INDIRECT_MAGIC).withDirectEntity(event.getPotion());
                if (event.getPotion().getShooter() instanceof Entity thrower) {
                    source.withCausingEntity(thrower);
                }
                l.damage(1, source.build());
            }
        }
        for (LivingEntity l : event.getToExtinguish()) {
            if (!named.contains(l) && l.getFireTicks() > 0) {
                l.setFireTicks(0);
                l.getWorld()
                        .playSound(
                                l.getLocation(),
                                Sound.ENTITY_GENERIC_EXTINGUISH_FIRE,
                                l instanceof Player ? SoundCategory.PLAYERS : SoundCategory.NEUTRAL,
                                0.7f,
                                1.6f);
            }
        }
        for (LivingEntity l : event.getToRehydrate()) {
            if (!named.contains(l) && l instanceof Axolotl axolotl) {
                axolotl.setRemainingAir(Math.min(axolotl.getRemainingAir() + 1800, axolotl.getMaximumAir()));
            }
        }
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
