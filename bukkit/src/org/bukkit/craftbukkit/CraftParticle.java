// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit;

import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.BubbleColumnUpParticleOptions;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.DustColorTransitionOptions;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.PowerParticleOption;
import net.minecraft.core.particles.SculkChargeParticleOptions;
import net.minecraft.core.particles.ShriekParticleOption;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.particles.SpellParticleOption;
import net.minecraft.core.particles.TrailParticleOption;
import net.minecraft.core.particles.VibrationParticleOption;
import net.minecraft.core.particles.WaterCurrentDownParticleOptions;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.openbukkit.NmsMode;

/**
 * Compatibility name: Bukkit's particles and Mojang's particle types and options (NMS mode). Network
 * plugins convert with it (ProtocolLib's {@code WrappedParticle}; PacketEvents looks it up by name).
 */
public final class CraftParticle {
    private CraftParticle() {}

    public static Particle minecraftToBukkit(ParticleType<?> type) {
        NmsMode.require("CraftParticle.minecraftToBukkit");
        NamespacedKey key = NmsMode.registryKey("particle_type", type);
        return key == null ? null : org.bukkit.Registry.PARTICLE_TYPE.get(key);
    }

    public static ParticleType<?> bukkitToMinecraft(Particle particle) {
        NmsMode.require("CraftParticle.bukkitToMinecraft");
        Object type = NmsMode.registryValue("particle_type", particle.getKey());
        if (type == null) {
            throw new IllegalArgumentException("no particle type " + particle.getKey());
        }
        return (ParticleType<?>) type;
    }

    /** Mojang's options of a particle with its data ({@link Particle#getDataType()}; null for none). */
    public static <D> ParticleOptions createParticleParam(Particle particle, D data) {
        ParticleType<?> type = bukkitToMinecraft(particle);
        Class<?> wanted = particle.getDataType();
        if (data == null ? wanted != Void.class : !wanted.isInstance(data)) {
            throw new IllegalArgumentException(
                    "particle " + particle.getKey() + " needs data of type " + wanted.getName() + ", got "
                            + (data == null ? "null" : data.getClass().getName()));
        }
        return switch (data) {
            case null -> (SimpleParticleType) type;
            case Particle.DustTransition d ->
                new DustColorTransitionOptions(
                        d.getColor().asRGB(), d.getToColor().asRGB(), d.getSize());
            case Particle.DustOptions d -> new DustParticleOptions(d.getColor().asRGB(), d.getSize());
            case org.bukkit.inventory.ItemStack i ->
                new ItemParticleOption(
                        typed(type),
                        net.minecraft.world.item.ItemStackTemplate.fromNonEmptyStack(
                                (net.minecraft.world.item.ItemStack) NmsMode.toMojang(i)));
            case org.bukkit.block.data.BlockData b ->
                new BlockParticleOption(typed(type), ((org.bukkit.craftbukkit.block.data.CraftBlockData) b).getState());
            case Float f ->
                switch (particle) {
                    case SCULK_CHARGE -> new SculkChargeParticleOptions(f);
                    case CURRENT_DOWN -> new WaterCurrentDownParticleOptions(f);
                    case BUBBLE_COLUMN_UP -> new BubbleColumnUpParticleOptions(f);
                    default -> PowerParticleOption.create(typed(type), f);
                };
            case Integer delay -> new ShriekParticleOption(delay);
            case org.bukkit.Color c -> ColorParticleOption.create(typed(type), c.asARGB());
            case Particle.Spell s ->
                SpellParticleOption.create(typed(type), s.getColor().asARGB(), s.getPower());
            case Particle.Trail t ->
                new TrailParticleOption(
                        new net.minecraft.world.phys.Vec3(
                                t.getTarget().getX(),
                                t.getTarget().getY(),
                                t.getTarget().getZ()),
                        t.getColor().asRGB(),
                        t.getDuration());
            case org.bukkit.Vibration v -> new VibrationParticleOption(source(v.getDestination()), v.getArrivalTime());
            default ->
                throw new IllegalArgumentException(
                        "particle data " + data.getClass().getName());
        };
    }

    /** Where a vibration goes: a block's position or an entity at its eyes. */
    private static net.minecraft.world.level.gameevent.PositionSource source(org.bukkit.Vibration.Destination to) {
        return switch (to) {
            case org.bukkit.Vibration.Destination.BlockDestination b ->
                new net.minecraft.world.level.gameevent.BlockPositionSource(new net.minecraft.core.BlockPos(
                        b.getLocation().getBlockX(),
                        b.getLocation().getBlockY(),
                        b.getLocation().getBlockZ()));
            case org.bukkit.Vibration.Destination.EntityDestination e -> {
                var entity = ((org.bukkit.craftbukkit.entity.CraftEntity) e.getEntity()).getHandle();
                yield new net.minecraft.world.level.gameevent.EntityPositionSource(entity, entity.getEyeHeight());
            }
            default ->
                throw new IllegalArgumentException(
                        "vibration destination " + to.getClass().getName());
        };
    }

    @SuppressWarnings("unchecked")
    private static <T extends ParticleOptions> ParticleType<T> typed(ParticleType<?> type) {
        return (ParticleType<T>) type;
    }
}
