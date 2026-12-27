// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractCubeMob;
import org.bukkit.entity.Bee;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Guardian;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Sniffer;
import org.bukkit.entity.SulfurCube;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.entity.Witch;
import org.bukkit.entity.Wither;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * The entity states and actions of {@code soulshale.entities} 1.13 (#739): fishing hooks,
 * guardian lasers, phantom spawners, piglin item lists, sniffer digging, sulfur cubes, wandering
 * traders, witches, withers, bees, cube mobs, falling blocks, experience orbs, projectile hits and
 * TNT minecarts, plus Paper's deprecated boat and hopper minecart methods. A server without
 * entities 1.13 answers the server-backed ones with an {@link UnsupportedOperationException}.
 */
final class VEntityRound3 {
    private VEntityRound3() {}

    static final int HOOK_MAX_DISTANCE = 268;
    static final int HOOK_RAIN_INFLUENCED = 269;
    static final int HOOK_SKY_INFLUENCED = 270;
    static final int GUARDIAN_LASER_TICKS = 271;
    static final int PHANTOM_SPAWNER = 272;
    static final int SKELETON_POWDER_SNOW_TICKS = 273;
    static final int SULFUR_CUBE_FUSE = 274;
    static final int TRADER_DRINKS_MILK = 275;
    static final int TRADER_DRINKS_POTION = 276;
    static final int WITHER_PORTALS = 277;
    static final int BEE_ROLLING_OVERRIDE = 278;
    static final int CUBE_WANDER = 279;
    static final int FALLING_BLOCK_AUTO_EXPIRE = 280;
    static final int XP_ORB_REASON = 281;
    static final int XP_ORB_SOURCE = 282;
    static final int XP_ORB_TRIGGER = 283;

    static final int PIGLIN_ITEMS = 84;
    static final int PIGLIN_SET_ITEMS = 85;
    static final int SNIFFER_EXPLORED = 86;
    static final int SNIFFER_EXPLORE = 87;
    static final int SNIFFER_DIG_POSITION = 88;
    static final int SULFUR_CUBE_IGNITE = 89;
    static final int SULFUR_CUBE_SWALLOW = 90;
    static final int POTION_SPLASH = 91;
    static final int WITCH_DRINK = 92;
    static final int EXPLODE_POWER = 93;
    static final int PROJECTILE_HIT = 94;
    static final int PROJECTILE_CAN_HIT = 95;
    static final int HOOK_RESET = 96;
    static final int HOOK_RETRIEVE = 97;

    /** Paper's spawn reasons in the order of {@code xp_orb_reason} (0 is unknown). */
    private static final ExperienceOrb.SpawnReason[] ORB_REASONS = {
        ExperienceOrb.SpawnReason.UNKNOWN, ExperienceOrb.SpawnReason.PLAYER_DEATH,
                ExperienceOrb.SpawnReason.ENTITY_DEATH,
        ExperienceOrb.SpawnReason.FURNACE, ExperienceOrb.SpawnReason.BREED, ExperienceOrb.SpawnReason.VILLAGER_TRADE,
        ExperienceOrb.SpawnReason.FISHING, ExperienceOrb.SpawnReason.BLOCK_BREAK, ExperienceOrb.SpawnReason.EXP_BOTTLE,
        ExperienceOrb.SpawnReason.GRINDSTONE,
    };

    /** Whether the server has entities 1.13 (asked once). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 13).equals(MemorySegment.NULL);
    }

    static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (entities 1.13)");
        }
    }

    static void register() {
        VEntityKinds.register(FishHook.class, KHook.class);
        VEntityKinds.register(Guardian.class, KGuardianLaser.class);
        VEntityKinds.register(Phantom.class, KPhantomSpawner.class);
        VEntityKinds.register(Piglin.class, KPiglinItems.class);
        VEntityKinds.register(Skeleton.class, KSkeletonSnow.class);
        VEntityKinds.register(Sniffer.class, KSnifferDig.class);
        VEntityKinds.register(SulfurCube.class, KSulfurCube.class);
        VEntityKinds.register(ThrownPotion.class, KPotionSplash.class);
        VEntityKinds.register(WanderingTrader.class, KTraderDrinks.class);
        VEntityKinds.register(Witch.class, KWitchDrink.class);
        VEntityKinds.register(Wither.class, KWitherPortals.class);
        VEntityKinds.register(Bee.class, KBeeRolling.class);
        VEntityKinds.register(AbstractCubeMob.class, KCubeWander.class);
        VEntityKinds.register(FallingBlock.class, KFallingState.class);
        VEntityKinds.register(ExperienceOrb.class, KOrbCause.class);
        VEntityKinds.register(Projectile.class, KProjectileHit.class);
        VEntityKinds.register(ExplosiveMinecart.class, KTntPower.class);
        VEntityKinds.register(HopperMinecart.class, KHopperCooldown.class);
        VEntityKinds.register(Boat.class, KBoatLegacy.class);
        VEntityKinds.register(AbstractArrow.class, KArrowCrossbow.class);
    }

    // ----- Reading, setting and acting

    static double number(Entity e, int prop, String what) {
        need(what);
        return Api.number(VEntityGameActs.value(e, prop, what));
    }

    static boolean flag(Entity e, int prop, String what) {
        return number(e, prop, what) != 0;
    }

    static void set(Entity e, int prop, double value, String what) {
        need(what);
        VEntityProps.set(e, prop, value, what);
    }

    static void set(Entity e, int prop, boolean value, String what) {
        set(e, prop, value ? 1 : 0, what);
    }

    static UUID uuid(Entity e, int prop, String what) {
        need(what);
        return VEntityTraits.uuid(e, prop, what);
    }

    /** Runs an action of entities 1.13; the {@code Value} it wrote. */
    static MemorySegment act(Entity e, int action, long arg, UUID target, String data, String what) {
        need(what);
        return NativeProps.act(e, action, arg, target, data, what);
    }

    static boolean actFlag(Entity e, int action, long arg, UUID target, String data, String what) {
        return act(e, action, arg, target, data, what).get(JAVA_LONG, SoulCore.Value.i) != 0;
    }

    static String actText(Entity e, int action, long arg, String what) {
        need(what);
        return NativeProps.actText(e, action, arg, what);
    }

    /** A block position the action wrote as a location in the entity's world, null for none. */
    static Location position(Entity e, MemorySegment v) {
        if (v.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_VEC3) {
            return null;
        }
        return new Location(
                e.getWorld(),
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y),
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z));
    }

    private static String itemSnbt(ItemStack item) {
        return item == null || item.isEmpty() ? "" : VItemStack.snbt(item);
    }

    // ----- Fishing hooks

    public interface KHook extends FishHook {
        @Override
        default float getMaxFishHookDistance() {
            return (float) number(this, HOOK_MAX_DISTANCE, "FishHook.getMaxFishHookDistance");
        }

        @Override
        default void setMaxFishHookDistance(float distance) {
            if (!(distance > 0)) {
                throw new IllegalArgumentException("Distance must be positive");
            }
            set(this, HOOK_MAX_DISTANCE, distance, "FishHook.setMaxFishHookDistance");
        }

        @Override
        default boolean isRainInfluenced() {
            return flag(this, HOOK_RAIN_INFLUENCED, "FishHook.isRainInfluenced");
        }

        @Override
        default void setRainInfluenced(boolean influenced) {
            set(this, HOOK_RAIN_INFLUENCED, influenced, "FishHook.setRainInfluenced");
        }

        @Override
        default boolean isSkyInfluenced() {
            return flag(this, HOOK_SKY_INFLUENCED, "FishHook.isSkyInfluenced");
        }

        @Override
        default void setSkyInfluenced(boolean influenced) {
            set(this, HOOK_SKY_INFLUENCED, influenced, "FishHook.setSkyInfluenced");
        }

        @Override
        default void resetFishingState() {
            act(this, HOOK_RESET, 0, null, null, "FishHook.resetFishingState");
        }

        /** Reels the hook in for its owner with the rod in {@code slot}: the damage the rod would take. */
        @Override
        default int retrieve(EquipmentSlot slot) {
            long hand = switch (slot) {
                case HAND -> 0;
                case OFF_HAND -> 1;
                default -> throw new IllegalArgumentException("The slot must be HAND or OFF_HAND");
            };
            try {
                return (int) act(this, HOOK_RETRIEVE, hand, null, null, "FishHook.retrieve")
                        .get(JAVA_LONG, SoulCore.Value.i);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("The hook has no player owner holding a fishing rod in " + slot);
            }
        }

        /**
         * The chance has no effect any more (as the API says); a plugin's value is kept with the
         * hook, else the old default: 1/300 in rain, 1/500 otherwise.
         */
        @Override
        @SuppressWarnings("deprecation")
        default double getBiteChance() {
            Double own = getPersistentDataContainer().get(BITE_CHANCE, PersistentDataType.DOUBLE);
            if (own != null) {
                return own;
            }
            Location l = getLocation();
            boolean rain = !getWorld().isClearWeather() && getWorld().getHighestBlockYAt(l) <= l.getBlockY();
            return rain ? 1 / 300.0 : 1 / 500.0;
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setBiteChance(double chance) {
            if (chance < 0 || chance > 1) {
                throw new IllegalArgumentException("The bite chance must be between 0 and 1");
            }
            getPersistentDataContainer().set(BITE_CHANCE, PersistentDataType.DOUBLE, chance);
        }
    }

    /** Where a hook keeps a plugin's bite chance. */
    static final NamespacedKey BITE_CHANCE = new NamespacedKey("openbukkit", "bite_chance");

    // ----- Mobs

    public interface KGuardianLaser extends Guardian {
        @Override
        default int getLaserTicks() {
            return (int) number(this, GUARDIAN_LASER_TICKS, "Guardian.getLaserTicks");
        }

        @Override
        default void setLaserTicks(int ticks) {
            if (ticks < -10) {
                throw new IllegalArgumentException("ticks must be at least -10");
            }
            set(this, GUARDIAN_LASER_TICKS, ticks, "Guardian.setLaserTicks");
        }
    }

    public interface KPhantomSpawner extends Phantom {
        @Override
        default UUID getSpawningEntity() {
            return uuid(this, PHANTOM_SPAWNER, "Phantom.getSpawningEntity");
        }
    }

    public interface KPiglinItems extends Piglin {
        private Set<Material> items(int list, String what) {
            Set<Material> out = new LinkedHashSet<>();
            for (String key : actText(this, PIGLIN_ITEMS, list, what).split(" ")) {
                NamespacedKey k = key.isEmpty() ? null : NamespacedKey.fromString(key);
                Material m = k == null ? null : org.bukkit.Registry.MATERIAL.get(k);
                if (m != null) {
                    out.add(m);
                }
            }
            return out;
        }

        private boolean change(int list, Material material, boolean add, String what) {
            need(what);
            if (material == null || !material.isItem()) {
                throw new IllegalArgumentException("material must be an item");
            }
            Set<Material> now = items(list, what);
            if (!(add ? now.add(material) : now.remove(material))) {
                return false;
            }
            StringBuilder keys = new StringBuilder();
            for (Material m : now) {
                keys.append(keys.isEmpty() ? "" : " ").append(m.getKey());
            }
            act(this, PIGLIN_SET_ITEMS, list, null, keys.toString(), what);
            return true;
        }

        @Override
        default boolean addBarterMaterial(Material material) {
            return change(0, material, true, "Piglin.addBarterMaterial");
        }

        @Override
        default boolean removeBarterMaterial(Material material) {
            return change(0, material, false, "Piglin.removeBarterMaterial");
        }

        @Override
        default boolean addMaterialOfInterest(Material material) {
            return change(1, material, true, "Piglin.addMaterialOfInterest");
        }

        @Override
        default boolean removeMaterialOfInterest(Material material) {
            return change(1, material, false, "Piglin.removeMaterialOfInterest");
        }

        @Override
        default Set<Material> getBarterList() {
            return Collections.unmodifiableSet(items(0, "Piglin.getBarterList"));
        }

        @Override
        default Set<Material> getInterestList() {
            return Collections.unmodifiableSet(items(1, "Piglin.getInterestList"));
        }
    }

    public interface KSkeletonSnow extends Skeleton {
        @Override
        default int inPowderedSnowTime() {
            return (int) number(this, SKELETON_POWDER_SNOW_TICKS, "Skeleton.inPowderedSnowTime");
        }
    }

    public interface KSnifferDig extends Sniffer {
        @Override
        default Collection<Location> getExploredLocations() {
            List<Location> out = new ArrayList<>();
            for (String line : actText(this, SNIFFER_EXPLORED, 0, "Sniffer.getExploredLocations")
                    .split("\n")) {
                String[] p = line.trim().split(" ");
                if (p.length != 4) {
                    continue;
                }
                NamespacedKey dim = NamespacedKey.fromString(p[0]);
                World w = dim == null ? null : Bukkit.getWorld(dim);
                if (w != null) {
                    out.add(new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])));
                }
            }
            return Collections.unmodifiableList(out);
        }

        private void explore(Location location, boolean add, String what) {
            if (location == null) {
                throw new IllegalArgumentException("location cannot be null");
            }
            if (location.getWorld() != null && !location.getWorld().equals(getWorld())) {
                return;
            }
            need(what);
            var s = Native.scratch();
            MemorySegment spec = s.alloc(SoulEntities.ActionSpec.SIZE);
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulEntities.ActionSpec.size, (int) SoulEntities.ActionSpec.SIZE);
            spec.set(JAVA_INT, SoulEntities.ActionSpec.action, SNIFFER_EXPLORE);
            spec.set(JAVA_LONG, SoulEntities.ActionSpec.arg, add ? 1 : 0);
            MemorySegment.copy(
                    s.pos(location.getBlockX(), location.getBlockY(), location.getBlockZ()),
                    0,
                    spec,
                    SoulEntities.ActionSpec.pos,
                    SoulCore.BlockPos.SIZE);
            MemorySegment out = s.alloc(SoulCore.Value.SIZE);
            Ctx.check(SoulEntities.act(Ctx.current(), s.uuid(getUniqueId()), spec, out), what);
        }

        @Override
        default void addExploredLocation(Location location) {
            explore(location, true, "Sniffer.addExploredLocation");
        }

        @Override
        default void removeExploredLocation(Location location) {
            explore(location, false, "Sniffer.removeExploredLocation");
        }

        @Override
        default Location findPossibleDigLocation() {
            return position(this, act(this, SNIFFER_DIG_POSITION, 0, null, null, "Sniffer.findPossibleDigLocation"));
        }

        @Override
        default boolean canDig() {
            return actFlag(this, SNIFFER_DIG_POSITION, 1, null, null, "Sniffer.canDig");
        }
    }

    /** A sulfur cube: an {@code AgeableMob} with its own age lock that Paper's breeding members leave alone. */
    public interface KSulfurCube extends SulfurCube, VEntityMobs.KAgeableMob {
        @Override
        default boolean canBreed() {
            return false;
        }

        @Override
        default void setBreed(boolean breed) {}

        @Override
        default int getFuseTicks() {
            return (int) number(this, SULFUR_CUBE_FUSE, "SulfurCube.getFuseTicks");
        }

        @Override
        default void setFuseTicks(int ticks) {
            set(this, SULFUR_CUBE_FUSE, ticks, "SulfurCube.setFuseTicks");
        }

        @Override
        default boolean ignite(boolean imminent) {
            return actFlag(this, SULFUR_CUBE_IGNITE, imminent ? 1 : 0, null, null, "SulfurCube.ignite");
        }

        /** Vanilla's swallowing; an empty item takes the swallowed one out without the swallow logic. */
        @Override
        default boolean swallow(ItemStack item) {
            if (item == null || item.isEmpty()) {
                boolean had = !getEquipped().isEmpty();
                setEquipped(ItemStack.empty());
                return had;
            }
            return actFlag(this, SULFUR_CUBE_SWALLOW, 0, null, itemSnbt(item), "SulfurCube.swallow");
        }
    }

    public interface KPotionSplash extends ThrownPotion {
        @Override
        default void splash() {
            act(this, POTION_SPLASH, 0, null, null, "ThrownPotion.splash");
        }
    }

    public interface KTraderDrinks extends WanderingTrader {
        @Override
        default boolean canDrinkMilk() {
            return flag(this, TRADER_DRINKS_MILK, "WanderingTrader.canDrinkMilk");
        }

        @Override
        default void setCanDrinkMilk(boolean drink) {
            set(this, TRADER_DRINKS_MILK, drink, "WanderingTrader.setCanDrinkMilk");
        }

        @Override
        default boolean canDrinkPotion() {
            return flag(this, TRADER_DRINKS_POTION, "WanderingTrader.canDrinkPotion");
        }

        @Override
        default void setCanDrinkPotion(boolean drink) {
            set(this, TRADER_DRINKS_POTION, drink, "WanderingTrader.setCanDrinkPotion");
        }
    }

    public interface KWitchDrink extends Witch {
        @Override
        default void setDrinkingPotion(ItemStack potion) {
            act(this, WITCH_DRINK, 0, null, itemSnbt(potion), "Witch.setDrinkingPotion");
        }
    }

    public interface KWitherPortals extends Wither {
        @Override
        default boolean canTravelThroughPortals() {
            return flag(this, WITHER_PORTALS, "Wither.canTravelThroughPortals");
        }

        @Override
        default void setCanTravelThroughPortals(boolean value) {
            set(this, WITHER_PORTALS, value, "Wither.setCanTravelThroughPortals");
        }
    }

    public interface KBeeRolling extends Bee {
        @Override
        default TriState getRollingOverride() {
            int v = (int) number(this, BEE_ROLLING_OVERRIDE, "Bee.getRollingOverride");
            return v < 0 ? TriState.NOT_SET : TriState.byBoolean(v != 0);
        }

        @Override
        default void setRollingOverride(TriState rolling) {
            int v = switch (rolling) {
                case NOT_SET -> -1;
                case TRUE -> 1;
                case FALSE -> 0;
            };
            set(this, BEE_ROLLING_OVERRIDE, v, "Bee.setRollingOverride");
        }
    }

    public interface KCubeWander extends AbstractCubeMob {
        @Override
        default boolean canWander() {
            return flag(this, CUBE_WANDER, "AbstractCubeMob.canWander");
        }

        @Override
        default void setWander(boolean wander) {
            set(this, CUBE_WANDER, wander, "AbstractCubeMob.setWander");
        }
    }

    // ----- Objects

    public interface KFallingState extends FallingBlock {
        @Override
        default boolean doesAutoExpire() {
            return flag(this, FALLING_BLOCK_AUTO_EXPIRE, "FallingBlock.doesAutoExpire");
        }

        @Override
        default void shouldAutoExpire(boolean expire) {
            set(this, FALLING_BLOCK_AUTO_EXPIRE, expire, "FallingBlock.shouldAutoExpire");
        }

        /** Its block data with the block entity data it places on landing ({@code TileEntityData}). */
        @Override
        @SuppressWarnings("unchecked")
        default BlockState getBlockState() {
            Object tile = VEntityKinds.nbt(this).get("TileEntityData");
            Map<String, Object> data = tile instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            BlockState state = ArgumentValues.blockState(getBlockData().getAsString(), data);
            return state == null ? getBlockData().createBlockState() : state;
        }

        @Override
        default void setBlockState(BlockState state) {
            VEntityKinds.notNull(state, "Block state");
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("BlockState", VEntityKinds.blockDataNbt(state.getBlockData()));
            if (state instanceof VTileState tile) {
                Map<String, Object> nbt = new java.util.LinkedHashMap<>(tile.nbt());
                nbt.remove("x");
                nbt.remove("y");
                nbt.remove("z");
                m.put("TileEntityData", nbt);
            }
            VEntityKinds.merge(this, m);
        }
    }

    public interface KOrbCause extends ExperienceOrb {
        @Override
        default ExperienceOrb.SpawnReason getSpawnReason() {
            int r = (int) number(this, XP_ORB_REASON, "ExperienceOrb.getSpawnReason");
            return r > 0 && r < ORB_REASONS.length ? ORB_REASONS[r] : ExperienceOrb.SpawnReason.UNKNOWN;
        }

        @Override
        default UUID getSourceEntityId() {
            return uuid(this, XP_ORB_SOURCE, "ExperienceOrb.getSourceEntityId");
        }

        @Override
        default UUID getTriggerEntityId() {
            return uuid(this, XP_ORB_TRIGGER, "ExperienceOrb.getTriggerEntityId");
        }
    }

    public interface KProjectileHit extends Projectile {
        @Override
        default boolean canHitEntity(Entity entity) {
            VEntityKinds.notNull(entity, "Entity");
            if (VWorldGaps.Unspawned.isUnspawned(this)) {
                // it left no shooter yet: Vanilla's canBeHitByProjectile
                return entity.isValid()
                        && !(entity instanceof org.bukkit.entity.HumanEntity h
                                && h.getGameMode() == org.bukkit.GameMode.SPECTATOR);
            }
            return actFlag(this, PROJECTILE_CAN_HIT, 0, entity.getUniqueId(), null, "Projectile.canHitEntity");
        }

        @Override
        default void hitEntity(Entity entity) {
            VEntityKinds.notNull(entity, "Entity");
            act(this, PROJECTILE_HIT, 0, entity.getUniqueId(), null, "Projectile.hitEntity");
        }

        @Override
        default void hitEntity(Entity entity, org.bukkit.util.Vector vector) {
            VEntityKinds.notNull(entity, "Entity");
            VEntityKinds.notNull(vector, "Vector");
            act(
                    this,
                    PROJECTILE_HIT,
                    0,
                    entity.getUniqueId(),
                    vector.getX() + " " + vector.getY() + " " + vector.getZ(),
                    "Projectile.hitEntity");
        }
    }

    public interface KTntPower extends ExplosiveMinecart {
        @Override
        default void explode(double power) {
            if (!(power >= 0) || Double.isInfinite(power)) {
                throw new IllegalArgumentException("Power must be a finite number of at least 0");
            }
            act(this, EXPLODE_POWER, Math.round(power * 1000), null, null, "ExplosiveMinecart.explode");
        }
    }

    /** Hopper minecarts have no pickup cooldown any more; as on Paper. */
    public interface KHopperCooldown extends HopperMinecart {
        @Override
        @SuppressWarnings("deprecation")
        default int getPickupCooldown() {
            throw new UnsupportedOperationException("Hopper minecarts don't have cooldowns anymore");
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setPickupCooldown(int cooldown) {
            throw new UnsupportedOperationException("Hopper minecarts don't have cooldowns anymore");
        }
    }

    /**
     * Boats move by Vanilla's own rules now; Paper still keeps these tunings as fields (unsaved,
     * without effect, Vanilla's defaults): read back as set.
     */
    public interface KBoatLegacy extends Boat {
        /** Kept values that are no server property: Paper's work-on-land flag and its tunings. */
        int KEPT_WORK_ON_LAND = -8;

        int KEPT_MAX_SPEED = -9;
        int KEPT_OCCUPIED_DECELERATION = -10;
        int KEPT_UNOCCUPIED_DECELERATION = -11;

        @Override
        @SuppressWarnings("deprecation")
        default double getMaxSpeed() {
            return ((VEntity) this).kept(KEPT_MAX_SPEED, 0.4);
        }

        /** As Paper: a negative speed is ignored. */
        @Override
        @SuppressWarnings("deprecation")
        default void setMaxSpeed(double speed) {
            if (speed >= 0) {
                ((VEntity) this).keep(KEPT_MAX_SPEED, speed);
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        default double getOccupiedDeceleration() {
            return ((VEntity) this).kept(KEPT_OCCUPIED_DECELERATION, 0.2);
        }

        /** As Paper: a negative rate is ignored. */
        @Override
        @SuppressWarnings("deprecation")
        default void setOccupiedDeceleration(double rate) {
            if (rate >= 0) {
                ((VEntity) this).keep(KEPT_OCCUPIED_DECELERATION, rate);
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        default double getUnoccupiedDeceleration() {
            return ((VEntity) this).kept(KEPT_UNOCCUPIED_DECELERATION, -1.0);
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setUnoccupiedDeceleration(double rate) {
            ((VEntity) this).keep(KEPT_UNOCCUPIED_DECELERATION, rate);
        }

        @Override
        @SuppressWarnings("deprecation")
        default boolean getWorkOnLand() {
            return ((VEntity) this).kept(KEPT_WORK_ON_LAND, 0) != 0;
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setWorkOnLand(boolean workOnLand) {
            ((VEntity) this).keep(KEPT_WORK_ON_LAND, workOnLand ? 1 : 0);
        }
    }

    /** Whether an arrow was shot from a crossbow follows from its weapon now; the API says this does nothing. */
    public interface KArrowCrossbow extends AbstractArrow {
        @Override
        @SuppressWarnings("deprecation")
        default void setShotFromCrossbow(boolean shotFromCrossbow) {}
    }
}
