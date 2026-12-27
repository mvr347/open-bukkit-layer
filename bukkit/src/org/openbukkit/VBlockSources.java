// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractWindCharge;
import org.bukkit.entity.Egg;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LingeringPotion;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.SmallFireball;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.projectiles.BlockProjectileSource;
import org.bukkit.util.Vector;

/**
 * Dispensers as projectile sources ({@code Dispenser.getBlockProjectileSource}): a plugin launches
 * projectiles from a dispenser as the dispenser's own dispense behaviour shoots them (from 0.7
 * blocks out of its face, along the face raised by 0.1, with the item's power and uncertainty),
 * and the projectile's shooter is the dispenser until the projectile is gone. Paper does not save
 * a block shooter either.
 */
final class VBlockSources {
    private VBlockSources() {}

    /** The block shooters of projectiles plugins launched from dispensers or set as shooter. */
    private static final Map<UUID, BlockProjectileSource> SHOOTERS = new ConcurrentHashMap<>();
    /** Entries above which gone projectiles are swept out. */
    private static final int SWEEP_AT = 256;

    static BlockProjectileSource shooter(UUID projectile) {
        return SHOOTERS.isEmpty() ? null : SHOOTERS.get(projectile);
    }

    static void setShooter(UUID projectile, BlockProjectileSource source) {
        if (source == null) {
            SHOOTERS.remove(projectile);
            return;
        }
        if (SHOOTERS.size() >= SWEEP_AT) {
            SHOOTERS.keySet().removeIf(id -> {
                Entity e = org.bukkit.Bukkit.getEntity(id);
                return e == null || !VEntityBase.there(e);
            });
        }
        SHOOTERS.put(projectile, source);
    }

    /** The source of a placed dispenser, null for any other block. */
    static BlockProjectileSource of(Block block) {
        return block.getType() == Material.DISPENSER ? new Source(block) : null;
    }

    /** {@code CraftBlockProjectileSource}: a dispenser as the shooter. */
    static final class Source implements BlockProjectileSource {
        private final Block block;

        Source(Block block) {
            this.block = block;
        }

        @Override
        public Block getBlock() {
            return block;
        }

        @Override
        public <T extends Projectile> T launchProjectile(Class<? extends T> projectile) {
            return launchProjectile(projectile, null, null);
        }

        @Override
        public <T extends Projectile> T launchProjectile(Class<? extends T> projectile, Vector velocity) {
            return launchProjectile(projectile, velocity, null);
        }

        @Override
        public <T extends Projectile> T launchProjectile(
                Class<? extends T> projectile, Vector velocity, Consumer<? super T> function) {
            VEntityKinds.notNull(projectile, "Projectile class");
            if (block.getType() != Material.DISPENSER) {
                throw new IllegalArgumentException("Block is no longer dispenser");
            }
            BlockFace face = block.getBlockData() instanceof org.bukkit.block.data.Directional d
                    ? d.getFacing()
                    : BlockFace.NORTH;
            Location at = block.getLocation()
                    .add(0.5 + 0.7 * face.getModX(), 0.5 + 0.7 * face.getModY(), 0.5 + 0.7 * face.getModZ());
            Vector direction = new Vector(face.getModX(), face.getModY() + 0.1f, face.getModZ());
            Map<String, Object> nbt = new LinkedHashMap<>();
            EntityType type;
            Vector motion;
            if (Snowball.class.isAssignableFrom(projectile)) {
                type = EntityType.SNOWBALL;
                motion = shoot(direction, 1.1f, 6);
            } else if (Egg.class.isAssignableFrom(projectile)) {
                type = EntityType.EGG;
                motion = shoot(direction, 1.1f, 6);
            } else if (EnderPearl.class.isAssignableFrom(projectile)) {
                type = EntityType.ENDER_PEARL;
                motion = shoot(direction, 1.1f, 6);
            } else if (ThrownExpBottle.class.isAssignableFrom(projectile)) {
                type = EntityType.EXPERIENCE_BOTTLE;
                motion = shoot(direction, 1.375f, 3);
            } else if (ThrownPotion.class.isAssignableFrom(projectile)) {
                type = LingeringPotion.class.isAssignableFrom(projectile)
                        ? EntityType.LINGERING_POTION
                        : EntityType.SPLASH_POTION;
                motion = shoot(direction, 1.375f, 3);
            } else if (AbstractArrow.class.isAssignableFrom(projectile)) {
                type = SpectralArrow.class.isAssignableFrom(projectile) ? EntityType.SPECTRAL_ARROW : EntityType.ARROW;
                // ArrowItem.asProjectile of a dispenser: the arrow may be picked up.
                nbt.put("pickup", (byte) 1);
                motion = shoot(direction, 1.1f, 6);
            } else if (SmallFireball.class.isAssignableFrom(projectile)) {
                type = EntityType.SMALL_FIREBALL;
                Random r = ThreadLocalRandom.current();
                // FireChargeItem: the face with a triangular spread, at the default acceleration (0.1).
                motion = new Vector(
                                triangle(r, face.getModX()), triangle(r, face.getModY()), triangle(r, face.getModZ()))
                        .normalize()
                        .multiply(0.1);
            } else if (AbstractWindCharge.class.isAssignableFrom(projectile)) {
                type = EntityType.WIND_CHARGE;
                motion = shoot(direction, 1.0f, 6.6666665f);
            } else {
                throw new IllegalArgumentException("Projectile not supported");
            }
            if (velocity != null) {
                motion = velocity.clone();
            }
            nbt.put("Motion", List.of(motion.getX(), motion.getY(), motion.getZ()));
            UUID[] id = new UUID[1];
            try {
                T launched = ((VWorld) block.getWorld())
                        .configured(
                                at,
                                type,
                                nbt,
                                projectile,
                                entity -> {
                                    id[0] = entity.getUniqueId();
                                    setShooter(id[0], this);
                                    if (function != null) function.accept(entity);
                                },
                                null);
                if (!VWorldGaps.Unspawned.isUnspawned(launched)) id[0] = null;
                return launched;
            } finally {
                if (id[0] != null) SHOOTERS.remove(id[0]);
            }
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Source s && s.block.equals(block);
        }

        @Override
        public int hashCode() {
            return block.hashCode();
        }
    }

    /** {@code Projectile.shoot}: the direction with a triangular spread of {@code inaccuracy}, times the power. */
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    private static Vector shoot(Vector direction, float power, float inaccuracy) {
        Random r = ThreadLocalRandom.current();
        double spread = 0.0172275 * inaccuracy;
        return direction
                .clone()
                .normalize()
                .add(new Vector(
                        spread * (r.nextDouble() - r.nextDouble()),
                        spread * (r.nextDouble() - r.nextDouble()),
                        spread * (r.nextDouble() - r.nextDouble())))
                .multiply(power);
    }

    /** {@code RandomSource.triangle(mode, 0.11485)}. */
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    private static double triangle(Random r, double mode) {
        return mode + 0.11485000000000001 * (r.nextDouble() - r.nextDouble());
    }

    /** A block call of {@code soulshale.blocks} at a position that writes a flag. */
    interface PosCall {
        int call(
                java.lang.foreign.MemorySegment ctx,
                java.lang.foreign.MemorySegment world,
                java.lang.foreign.MemorySegment pos,
                java.lang.foreign.MemorySegment out);
    }

    static boolean blockCall(VWorld world, int x, int y, int z, PosCall call, String what) {
        var s = org.openbukkit.jvm.Native.scratch();
        java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, x);
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, y);
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, z);
        java.lang.foreign.MemorySegment out = s.alloc(4);
        Ctx.check(call.call(Ctx.current(), Api.world(world.id), pos, out), what);
        return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) != 0;
    }

    /** A dispenser's state: its projectile source and a dispense as on a redstone pulse. */
    public abstract static class VDispenser extends VContainerState
            implements org.bukkit.block.Dispenser, VLootRecords {
        protected VDispenser(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public BlockProjectileSource getBlockProjectileSource() {
            return isPlaced() ? of(getBlock()) : null;
        }

        /** {@code DispenserBlock.dispenseFrom}: false when the block is no dispenser any more. */
        @Override
        public boolean dispense() {
            if (!isPlaced()) {
                throw new IllegalStateException("The block state is not placed");
            }
            return getBlock().getType() == Material.DISPENSER
                    && blockCall(world, x, y, z, org.openbukkit.abi.SoulBlocks::dispense, "Dispenser.dispense");
        }
    }

    /** A dropper's state: a drop as on a redstone pulse. */
    public abstract static class VDropper extends VContainerState implements org.bukkit.block.Dropper, VLootRecords {
        protected VDropper(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public void drop() {
            if (!isPlaced()) {
                throw new IllegalStateException("The block state is not placed");
            }
            if (getBlock().getType() == Material.DROPPER) {
                blockCall(world, x, y, z, org.openbukkit.abi.SoulBlocks::dispense, "Dropper.drop");
            }
        }
    }
}
