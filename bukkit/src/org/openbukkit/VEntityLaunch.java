// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractWindCharge;
import org.bukkit.entity.BreezeWindCharge;
import org.bukkit.entity.DragonFireball;
import org.bukkit.entity.Egg;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.Firework;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.LingeringPotion;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.LlamaSpit;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.entity.SmallFireball;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Trident;
import org.bukkit.entity.WitherSkull;
import org.bukkit.util.Vector;

/**
 * {@code ProjectileSource.launchProjectile} of living entities (#587), as Paper launches each
 * projectile: thrown items and arrows from just below the eyes along the entity's rotation
 * ({@code shootFromRotation}: the throw's power and spread of the item that throws it, plus the
 * thrower's own movement), fireballs, spit, bullets and rockets from the eyes. The projectile is
 * added as {@code /summon} adds it, owned by the entity; a given velocity replaces the throw's.
 * The plugin initializes the projectile before its launch event and world insertion.
 */
public interface VEntityLaunch extends LivingEntity {
    /** Degrees to radians as Vanilla's {@code Mth.DEG_TO_RAD}. */
    float DEG_TO_RAD = (float) (Math.PI / 180.0);

    @Override
    @SuppressWarnings("unchecked")
    default <T extends Projectile> T launchProjectile(
            Class<? extends T> projectile, Vector velocity, Consumer<? super T> function) {
        java.util.Objects.requireNonNull(projectile, "projectile"); // as Paper: a NullPointerException
        Location eye = getEyeLocation();
        float yaw = eye.getYaw();
        float pitch = eye.getPitch();
        Location below = eye.clone().subtract(0, 0.1f, 0);
        EntityType type;
        Location at = below;
        Vector motion;
        Map<String, Object> nbt = new LinkedHashMap<>();
        nbt.put("Owner", VEntityKinds.uuidNbt(getUniqueId()));
        if (Snowball.class.isAssignableFrom(projectile)) {
            type = EntityType.SNOWBALL;
            motion = shootFromRotation(pitch, yaw, 0, 1.5f, 1);
        } else if (Egg.class.isAssignableFrom(projectile)) {
            type = EntityType.EGG;
            motion = shootFromRotation(pitch, yaw, 0, 1.5f, 1);
        } else if (EnderPearl.class.isAssignableFrom(projectile)) {
            type = EntityType.ENDER_PEARL;
            motion = shootFromRotation(pitch, yaw, 0, 1.5f, 1);
        } else if (AbstractArrow.class.isAssignableFrom(projectile)) {
            boolean trident = Trident.class.isAssignableFrom(projectile);
            type = trident
                    ? EntityType.TRIDENT
                    : SpectralArrow.class.isAssignableFrom(projectile) ? EntityType.SPECTRAL_ARROW : EntityType.ARROW;
            if (this instanceof Player) {
                // AbstractArrow.setOwner: a player's arrow may be picked up.
                nbt.put("pickup", (byte) 1);
            }
            motion = shootFromRotation(pitch, yaw, 0, trident ? 2.5f : 3.0f, 1);
        } else if (ThrownPotion.class.isAssignableFrom(projectile)) {
            type = LingeringPotion.class.isAssignableFrom(projectile)
                    ? EntityType.LINGERING_POTION
                    : EntityType.SPLASH_POTION;
            motion = shootFromRotation(pitch, yaw, -20, 0.5f, 1);
        } else if (ThrownExpBottle.class.isAssignableFrom(projectile)) {
            type = EntityType.EXPERIENCE_BOTTLE;
            motion = shootFromRotation(pitch, yaw, -20, 0.7f, 1);
        } else if (Fireball.class.isAssignableFrom(projectile)) {
            type = SmallFireball.class.isAssignableFrom(projectile)
                    ? EntityType.SMALL_FIREBALL
                    : WitherSkull.class.isAssignableFrom(projectile)
                            ? EntityType.WITHER_SKULL
                            : DragonFireball.class.isAssignableFrom(projectile)
                                    ? EntityType.DRAGON_FIREBALL
                                    : BreezeWindCharge.class.isAssignableFrom(projectile)
                                            ? EntityType.BREEZE_WIND_CHARGE
                                            : AbstractWindCharge.class.isAssignableFrom(projectile)
                                                    ? EntityType.WIND_CHARGE
                                                    : EntityType.FIREBALL;
            at = eye;
            // assignDirectionalMovement along the look with the default acceleration power (0.1).
            motion = eye.getDirection().normalize().multiply(0.1);
        } else if (LlamaSpit.class.isAssignableFrom(projectile)) {
            type = EntityType.LLAMA_SPIT;
            at = eye;
            motion = shoot(eye.getDirection(), 1.5f, 10);
        } else if (ShulkerBullet.class.isAssignableFrom(projectile)) {
            type = EntityType.SHULKER_BULLET;
            at = eye;
            motion = new Vector();
        } else if (Firework.class.isAssignableFrom(projectile)) {
            type = EntityType.FIREWORK_ROCKET;
            at = eye;
            motion = new Vector();
        } else if (FishHook.class.isAssignableFrom(projectile) && this instanceof Player) {
            type = EntityType.FISHING_BOBBER;
            at = hookStart(eye, yaw, pitch);
            motion = hookThrow(yaw, pitch);
        } else {
            throw new IllegalArgumentException("Projectile (" + projectile.getName() + ") not supported");
        }
        if (velocity != null) {
            motion = velocity.clone();
        }
        nbt.put("Motion", List.of(motion.getX(), motion.getY(), motion.getZ()));
        at.setYaw(yaw);
        at.setPitch(pitch);
        VWorld world = (VWorld) getWorld();
        return function == null
                ? (T) world.spawnType(at, type, Snbt.write(nbt))
                : world.configured(at, type, nbt, projectile, function, null);
    }

    /** Where {@code FishingHook}'s constructor puts a player's hook: 0.3 blocks aside of the eyes along the yaw. */
    private Location hookStart(Location eye, float yaw, float pitch) {
        float cos = (float) Math.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float sin = (float) Math.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        Location at = eye.clone();
        at.setX(eye.getX() - sin * 0.3);
        at.setZ(eye.getZ() - cos * 0.3);
        return at;
    }

    /** The motion {@code FishingHook}'s constructor gives a player's hook: 0.6 along the look plus a triangular spread. */
    private static Vector hookThrow(float yaw, float pitch) {
        float cos = (float) Math.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float sin = (float) Math.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        float pitchCos = -(float) Math.cos(-pitch * DEG_TO_RAD);
        float pitchSin = (float) Math.sin(-pitch * DEG_TO_RAD);
        Vector d = new Vector(-sin, Math.clamp(-(pitchSin / pitchCos), -5.0f, 5.0f), -cos);
        double len = d.length();
        Random r = ThreadLocalRandom.current();
        return new Vector(
                d.getX() * (0.6 / len + triangle(r)),
                d.getY() * (0.6 / len + triangle(r)),
                d.getZ() * (0.6 / len + triangle(r)));
    }

    /** {@code RandomSource.triangle(0.5, 0.0103365)}. */
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    private static double triangle(Random r) {
        return 0.5 + 0.0103365 * (r.nextDouble() - r.nextDouble());
    }

    /**
     * {@code Projectile.shootFromRotation}: along the rotation (the pitch raised by {@code offset}),
     * with the shooter's movement added (vertically only while it is in the air).
     */
    private Vector shootFromRotation(float pitch, float yaw, float offset, float power, float inaccuracy) {
        float x = -(float) Math.sin(yaw * DEG_TO_RAD) * (float) Math.cos(pitch * DEG_TO_RAD);
        float y = -(float) Math.sin((pitch + offset) * DEG_TO_RAD);
        float z = (float) Math.cos(yaw * DEG_TO_RAD) * (float) Math.cos(pitch * DEG_TO_RAD);
        Vector v = shoot(new Vector(x, y, z), power, inaccuracy);
        Vector own = getVelocity();
        return v.add(new Vector(own.getX(), isOnGround() ? 0 : own.getY(), own.getZ()));
    }

    /** {@code Projectile.shoot}: the direction with a triangular spread of {@code inaccuracy}, times the power. */
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    private static Vector shoot(Vector direction, float power, float inaccuracy) {
        Random r = ThreadLocalRandom.current();
        double spread = 0.0172275 * inaccuracy;
        Vector d = direction.clone().normalize();
        return d.add(new Vector(
                        spread * (r.nextDouble() - r.nextDouble()),
                        spread * (r.nextDouble() - r.nextDouble()),
                        spread * (r.nextDouble() - r.nextDouble())))
                .multiply(power);
    }
}
