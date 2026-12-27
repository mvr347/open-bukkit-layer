// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.floatOf;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.entity.SizedFireball;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Trident;
import org.bukkit.entity.WitherSkull;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.Vector;

/**
 * The entity kinds of projectiles (arrows, tridents, thrown items, fireballs, shulker bullets,
 * fireworks) and of area effect clouds, over their data as Vanilla saves it.
 */
final class VEntityProjectiles {
    private VEntityProjectiles() {}

    static void register() {
        VEntityKinds.register(Projectile.class, KProjectile.class);
        VEntityKinds.register(AbstractArrow.class, KAbstractArrow.class);
        VEntityKinds.register(ThrowableProjectile.class, KThrowableProjectile.class);
        VEntityKinds.register(Trident.class, KTrident.class);
        VEntityKinds.register(SpectralArrow.class, KSpectralArrow.class);
        VEntityKinds.register(ThrownPotion.class, KThrownPotion.class);
        VEntityKinds.register(SizedFireball.class, KSizedFireball.class);
        VEntityKinds.register(WitherSkull.class, KWitherSkull.class);
        VEntityKinds.register(ShulkerBullet.class, KShulkerBullet.class);
        VEntityKinds.register(Firework.class, KFirework.class);
        VEntityKinds.register(AreaEffectCloud.class, KAreaEffectCloud.class);
    }

    /** Sets an owner (an entity's UUID) of a projectile or cloud; null for none. */
    static void owner(Entity e, String key, Object source, String what) {
        if (source == null) {
            VBlockSources.setShooter(e.getUniqueId(), null);
            VEntityKinds.clear(e, key);
            return;
        }
        if (source instanceof org.bukkit.projectiles.BlockProjectileSource block) {
            if (VEntityKinds.nbt(e).containsKey(key)) {
                // The nil UUID names no entity: the projectile has no entity owner any more.
                merge(e, key, VEntityKinds.uuidNbt(new java.util.UUID(0, 0)));
            }
            VBlockSources.setShooter(e.getUniqueId(), block);
            return;
        }
        if (!(source instanceof Entity owner)) {
            throw new IllegalArgumentException("Unknown " + what + ": " + source);
        }
        VBlockSources.setShooter(e.getUniqueId(), null);
        merge(e, key, VEntityKinds.uuidNbt(owner.getUniqueId()));
    }

    public interface KProjectile extends Projectile {
        @Override
        default void setShooter(ProjectileSource source) {
            owner(this, "Owner", source, "the shooter");
        }

        @Override
        default boolean hasLeftShooter() {
            return bool(this, "LeftOwner");
        }

        @Override
        default void setHasLeftShooter(boolean left) {
            merge(this, "LeftOwner", b(left));
        }

        @Override
        default boolean hasBeenShot() {
            return bool(this, "HasBeenShot");
        }

        @Override
        default void setHasBeenShot(boolean shot) {
            merge(this, "HasBeenShot", b(shot));
        }
    }

    public interface KAbstractArrow extends AbstractArrow {
        @Override
        default double getDamage() {
            return VEntityKinds.doubleOf(this, "damage", 2);
        }

        @Override
        default void setDamage(double damage) {
            if (damage < 0) {
                throw new IllegalArgumentException("Damage must not be negative");
            }
            merge(this, "damage", damage);
        }

        @Override
        default int getPierceLevel() {
            return integer(this, "PierceLevel", 0);
        }

        @Override
        default void setPierceLevel(int level) {
            if (level < 0 || level > 127) {
                throw new IllegalArgumentException("Pierce level must be between 0 and 127");
            }
            merge(this, "PierceLevel", (byte) level);
        }

        @Override
        default boolean isCritical() {
            return bool(this, "crit");
        }

        @Override
        default void setCritical(boolean critical) {
            merge(this, "crit", b(critical));
        }

        @Override
        default boolean isInBlock() {
            return bool(this, "inGround");
        }

        /** The blocks a stuck arrow is in: those whose collision shape meets its box grown by 0.06. */
        @Override
        default List<org.bukkit.block.Block> getAttachedBlocks() {
            if (!isInBlock()) {
                return List.of();
            }
            org.bukkit.util.BoundingBox box = getBoundingBox().expand(0.06);
            List<org.bukkit.block.Block> blocks = new java.util.ArrayList<>();
            for (int x = (int) Math.floor(box.getMinX()); x <= (int) Math.floor(box.getMaxX()); x++) {
                for (int y = (int) Math.floor(box.getMinY()); y <= (int) Math.floor(box.getMaxY()); y++) {
                    for (int z = (int) Math.floor(box.getMinZ()); z <= (int) Math.floor(box.getMaxZ()); z++) {
                        org.bukkit.block.Block block = getWorld().getBlockAt(x, y, z);
                        if (block.getCollisionShape().overlaps(box.clone().shift(-x, -y, -z))) {
                            blocks.add(block);
                        }
                    }
                }
            }
            return blocks;
        }

        @Override
        default org.bukkit.block.Block getAttachedBlock() {
            List<org.bukkit.block.Block> blocks = getAttachedBlocks();
            return blocks.isEmpty() ? null : blocks.getFirst();
        }

        @Override
        default AbstractArrow.PickupStatus getPickupStatus() {
            int p = integer(this, "pickup", 0);
            AbstractArrow.PickupStatus[] all = AbstractArrow.PickupStatus.values();
            return p >= 0 && p < all.length ? all[p] : AbstractArrow.PickupStatus.DISALLOWED;
        }

        @Override
        default void setPickupStatus(AbstractArrow.PickupStatus status) {
            merge(this, "pickup", (byte)
                    VEntityKinds.notNull(status, "Pickup status").ordinal());
        }

        @Override
        default boolean isShotFromCrossbow() {
            ItemStack weapon = getWeapon();
            return weapon != null && weapon.getType() == Material.CROSSBOW;
        }

        @Override
        default ItemStack getItem() {
            return VEntityKinds.item(nbt(this).get("item"));
        }

        @Override
        default void setItem(ItemStack item) {
            if (item == null || item.isEmpty()) {
                throw new IllegalArgumentException("The item cannot be empty");
            }
            VEntityKinds.setItem(this, "item", item);
        }

        @Override
        default ItemStack getItemStack() {
            return getItem();
        }

        @Override
        default void setItemStack(ItemStack item) {
            setItem(item);
        }

        @Override
        default ItemStack getWeapon() {
            if (this instanceof org.bukkit.entity.Trident) return getItem();
            ItemStack weapon = VEntityKinds.item(nbt(this).get("weapon"));
            return weapon == null || weapon.isEmpty() ? null : weapon;
        }

        @Override
        default void setWeapon(ItemStack weapon) {
            if (weapon == null) throw new IllegalArgumentException("ItemStack cannot be null");
            VEntityKinds.setItem(this, "weapon", weapon);
        }

        @Override
        default int getLifetimeTicks() {
            return integer(this, "life", 0);
        }

        @Override
        default void setLifetimeTicks(int ticks) {
            merge(this, "life", (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, ticks)));
        }

        @Override
        default Sound getHitSound() {
            String key = VEntityKinds.string(this, "SoundEvent");
            Sound s = VEntityKinds.registry(io.papermc.paper.registry.RegistryKey.SOUND_EVENT, key);
            if (s != null) {
                return s;
            }
            return VEntityKinds.registry(
                    io.papermc.paper.registry.RegistryKey.SOUND_EVENT,
                    this instanceof Trident ? "minecraft:item.trident.hit_ground" : "minecraft:entity.arrow.hit");
        }

        @Override
        default void setHitSound(Sound sound) {
            merge(this, "SoundEvent", VEntityKinds.notNull(sound, "Sound").key().asString());
        }
    }

    public interface KThrowableProjectile extends ThrowableProjectile {
        @Override
        default ItemStack getItem() {
            return VEntityKinds.item(nbt(this).get("Item"));
        }

        @Override
        default void setItem(ItemStack item) {
            if (item == null || item.isEmpty()) {
                throw new IllegalArgumentException("The item cannot be empty");
            }
            VEntityKinds.setItem(this, "Item", item);
        }
    }

    /** A trident is an arrow (its item is the arrow's {@code item}) and a thrown item. */
    public interface KTrident extends Trident, KAbstractArrow, KThrowableProjectile {
        @Override
        default ItemStack getItem() {
            return KAbstractArrow.super.getItem();
        }

        @Override
        default void setItem(ItemStack item) {
            KAbstractArrow.super.setItem(item);
        }

        @Override
        default boolean hasDealtDamage() {
            return bool(this, "DealtDamage");
        }

        @Override
        default void setHasDealtDamage(boolean dealt) {
            merge(this, "DealtDamage", b(dealt));
        }

        @Override
        default double getDamage() {
            return VEntityKinds.doubleOf(this, "damage", 8);
        }

        @Override
        default void setDamage(double damage) {
            KAbstractArrow.super.setDamage(damage);
        }
    }

    public interface KSpectralArrow extends SpectralArrow {
        @Override
        default int getGlowingTicks() {
            return integer(this, "Duration", 200);
        }

        @Override
        default void setGlowingTicks(int ticks) {
            merge(this, "Duration", ticks);
        }
    }

    public interface KThrownPotion extends ThrownPotion, KThrowableProjectile {
        @Override
        default ItemStack getItem() {
            return KThrowableProjectile.super.getItem();
        }

        @Override
        default void setItem(ItemStack item) {
            KThrowableProjectile.super.setItem(item);
        }

        @Override
        default PotionMeta getPotionMeta() {
            return (PotionMeta) getItem().getItemMeta();
        }

        @Override
        default void setPotionMeta(PotionMeta meta) {
            ItemStack item = getItem();
            if (item.isEmpty()) {
                item = ItemStack.of(Material.SPLASH_POTION);
            }
            item.setItemMeta(meta);
            setItem(item);
        }
    }

    public interface KSizedFireball extends SizedFireball {
        @Override
        default ItemStack getDisplayItem() {
            ItemStack item = VEntityKinds.item(nbt(this).get("Item"));
            return item.isEmpty() ? ItemStack.of(Material.FIRE_CHARGE) : item;
        }

        @Override
        default void setDisplayItem(ItemStack item) {
            VEntityKinds.setItem(this, "Item", item);
        }
    }

    public interface KWitherSkull extends WitherSkull {
        @Override
        default boolean isCharged() {
            return bool(this, "dangerous");
        }

        @Override
        default void setCharged(boolean charged) {
            merge(this, "dangerous", b(charged));
        }
    }

    /** Vanilla's 3D direction ids. */
    static final BlockFace[] DIRECTIONS = {
        BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST
    };

    static int directionId(BlockFace face) {
        for (int i = 0; i < DIRECTIONS.length; i++) {
            if (DIRECTIONS[i] == face) {
                return i;
            }
        }
        throw new IllegalArgumentException("Not a cartesian direction: " + face);
    }

    public interface KShulkerBullet extends ShulkerBullet {
        @Override
        default Entity getTarget() {
            return VEntityKinds.entity(VEntityKinds.uuid(nbt(this).get("Target")));
        }

        @Override
        default void setTarget(Entity target) {
            if (VEntityKinds.live(this, VEntityMobState.DETAILS)
                    && (target == null || getWorld().equals(target.getWorld()))) {
                // The bullet turns to it now.
                VEntityMobState.setEntity(this, VEntityMobState.BULLET_TARGET, target, "ShulkerBullet.setTarget");
                return;
            }
            owner(this, "Target", target, "a shulker bullet's target");
        }

        @Override
        default Vector getTargetDelta() {
            Map<String, Object> n = nbt(this);
            return new Vector(num(n.get("TXD")), num(n.get("TYD")), num(n.get("TZD")));
        }

        @Override
        default void setTargetDelta(Vector delta) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("TXD", delta.getX());
            m.put("TYD", delta.getY());
            m.put("TZD", delta.getZ());
            merge(this, m);
        }

        @Override
        default BlockFace getCurrentMovementDirection() {
            return nbt(this).get("Dir") instanceof Number n && n.intValue() >= 0 && n.intValue() < 6
                    ? DIRECTIONS[n.intValue()]
                    : null;
        }

        @Override
        default void setCurrentMovementDirection(BlockFace face) {
            if (face == null) {
                VEntityKinds.clear(this, "Dir");
                return;
            }
            merge(this, "Dir", directionId(face));
        }

        @Override
        default int getFlightSteps() {
            return integer(this, "Steps", 0);
        }

        @Override
        default void setFlightSteps(int steps) {
            merge(this, "Steps", steps);
        }
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    public interface KFirework extends Firework {
        /** The entity that used the rocket: its owner, as the server sets it when a player or crossbow launches it. */
        @Override
        default java.util.UUID getSpawningEntity() {
            java.util.UUID owner = VEntityKinds.uuid(nbt(this).get("Owner"));
            return owner == null || owner.getMostSignificantBits() == 0 && owner.getLeastSignificantBits() == 0
                    ? null
                    : owner;
        }

        @Override
        default ItemStack getItem() {
            ItemStack item = VEntityKinds.item(nbt(this).get("FireworksItem"));
            return item.isEmpty() ? ItemStack.of(Material.FIREWORK_ROCKET) : item;
        }

        @Override
        default void setItem(ItemStack item) {
            VEntityKinds.setItem(
                    this,
                    "FireworksItem",
                    item == null || item.isEmpty() ? ItemStack.of(Material.FIREWORK_ROCKET) : item);
        }
    }

    // ----- Area effect clouds

    public interface KAreaEffectCloud extends AreaEffectCloud {
        @Override
        default int getDuration() {
            return integer(this, "Duration", 600);
        }

        @Override
        default void setDuration(int ticks) {
            merge(this, "Duration", ticks);
        }

        @Override
        default int getWaitTime() {
            return integer(this, "WaitTime", 20);
        }

        @Override
        default void setWaitTime(int ticks) {
            merge(this, "WaitTime", ticks);
        }

        @Override
        default int getReapplicationDelay() {
            return integer(this, "ReapplicationDelay", 20);
        }

        @Override
        default void setReapplicationDelay(int ticks) {
            merge(this, "ReapplicationDelay", ticks);
        }

        @Override
        default int getDurationOnUse() {
            return integer(this, "DurationOnUse", 0);
        }

        @Override
        default void setDurationOnUse(int ticks) {
            merge(this, "DurationOnUse", ticks);
        }

        @Override
        default float getRadius() {
            return floatOf(this, "Radius", 3);
        }

        @Override
        default void setRadius(float radius) {
            merge(this, "Radius", radius);
        }

        @Override
        default float getRadiusOnUse() {
            return floatOf(this, "RadiusOnUse", 0);
        }

        @Override
        default void setRadiusOnUse(float radius) {
            merge(this, "RadiusOnUse", radius);
        }

        @Override
        default float getRadiusPerTick() {
            return floatOf(this, "RadiusPerTick", 0);
        }

        @Override
        default void setRadiusPerTick(float radius) {
            merge(this, "RadiusPerTick", radius);
        }

        @Override
        default void setOwnerUniqueId(UUID owner) {
            if (owner == null) {
                VEntityKinds.clear(this, "Owner");
                return;
            }
            merge(this, "Owner", VEntityKinds.uuidNbt(owner));
        }

        @Override
        default ProjectileSource getSource() {
            return VEntityKinds.entity(getOwnerUniqueId()) instanceof ProjectileSource s ? s : null;
        }

        @Override
        default void setSource(ProjectileSource source) {
            owner(this, "Owner", source, "a cloud's source");
        }

        @Override
        default Color getColor() {
            return ((VEntity) this).potionColor();
        }

        @Override
        default void setColor(Color color) {
            if (color == null) {
                VEntityKinds.removeField(this, "potion_contents", "custom_color");
                return;
            }
            merge(this, "potion_contents", new LinkedHashMap<>(Map.of("custom_color", color.asARGB())));
        }

        @Override
        default void setBasePotionType(PotionType type) {
            if (type == null) {
                VEntityKinds.removeField(this, "potion_contents", "potion");
                return;
            }
            merge(
                    this,
                    "potion_contents",
                    new LinkedHashMap<>(Map.of("potion", type.getKey().toString())));
        }

        @Override
        default void clearCustomEffects() {
            merge(this, "potion_contents", new LinkedHashMap<>(Map.of("custom_effects", List.of())));
        }
    }
}
