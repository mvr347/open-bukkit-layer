// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Color;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Vibration;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * Particles and level events (Bukkit's {@link Effect}s) for players: particles as {@code
 * /particle} takes them (id and options as SNBT), level events as Vanilla's packet.
 */
final class VParticles {
    private VParticles() {}

    /** Vanilla's ranges of particles: 32 blocks, 512 when forced. */
    private static final double RANGE = 32;

    private static final double FORCED_RANGE = 512;

    /** The UTF-8 keys of the particles without data, as {@link #text} gives them, once checked. */
    private static final java.util.concurrent.atomic.AtomicReferenceArray<byte[]> KEYS =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(Particle.values().length);

    /** {@link #text} as UTF-8; a particle without data reuses its key. */
    private static byte[] textBytes(Particle particle, Object data) {
        byte[] key = data == null ? KEYS.get(particle.ordinal()) : null;
        if (key != null) {
            return key;
        }
        byte[] bytes = text(particle, data).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (data == null) {
            // text accepted no data: the particle takes none, its text is its key
            KEYS.set(particle.ordinal(), bytes);
        }
        return bytes;
    }

    /** A particle with its options as {@code /particle} takes it, e.g. {@code minecraft:dust{color:16711680,scale:1.0f}}. */
    static String text(Particle particle, Object data) {
        Class<?> type = particle.getDataType();
        if (data == null && type != Void.class) {
            throw new IllegalArgumentException(
                    "The particle " + particle.getKey() + " needs data of " + type.getName());
        }
        if (data != null && !type.isInstance(data)) {
            throw new IllegalArgumentException("The data of " + particle.getKey() + " must be " + type.getName()
                    + ", was " + data.getClass().getName());
        }
        Map<String, Object> options = options(particle, data);
        return options.isEmpty() ? particle.getKey().toString() : particle.getKey() + Snbt.write(options);
    }

    static Map<String, Object> options(Particle particle, Object data) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (data) {
            case null -> {}
            case Particle.DustTransition d -> {
                m.put("from_color", d.getColor().asRGB());
                m.put("to_color", d.getToColor().asRGB());
                m.put("scale", d.getSize());
            }
            case Particle.DustOptions d -> {
                m.put("color", d.getColor().asRGB());
                m.put("scale", d.getSize());
            }
            case BlockData b -> m.put("block_state", VEntityKinds.blockDataNbt(b));
            case ItemStack i -> m.put("item", VTileState.itemNbt(i));
            case Color c -> m.put("color", c.asARGB());
            case Particle.Spell s -> {
                m.put("color", s.getColor().asRGB());
                m.put("power", s.getPower());
            }
            case Float f ->
                m.put(
                        switch (particle) {
                            case SCULK_CHARGE -> "roll";
                            case CURRENT_DOWN -> "radius";
                            case BUBBLE_COLUMN_UP -> "pop_chance";
                            default -> "power";
                        },
                        f);
            case Integer i -> m.put("delay", i);
            case Particle.Trail t -> {
                m.put(
                        "target",
                        List.of(
                                t.getTarget().getX(),
                                t.getTarget().getY(),
                                t.getTarget().getZ()));
                m.put("color", t.getColor().asRGB());
                m.put("duration", t.getDuration());
            }
            case Particle.GeyserBase g -> {
                m.put("water_blocks", g.getWaterBlocks());
                m.put("burst_impulse_base", g.getBurstImpulse());
            }
            case Particle.Geyser g -> m.put("water_blocks", g.getWaterBlocks());
            case Vibration v -> {
                Map<String, Object> to = new LinkedHashMap<>();
                switch (v.getDestination()) {
                    case Vibration.Destination.BlockDestination b -> {
                        to.put("type", "minecraft:block");
                        Location l = b.getLocation();
                        to.put("pos", new int[] {l.getBlockX(), l.getBlockY(), l.getBlockZ()});
                    }
                    case Vibration.Destination.EntityDestination e -> {
                        to.put("type", "minecraft:entity");
                        to.put("source_entity", uuid(e.getEntity().getUniqueId()));
                        to.put("y_offset", (float) e.getEntity().getHeight() / 2);
                    }
                    default ->
                        throw new IllegalArgumentException("Unknown vibration destination " + v.getDestination());
                }
                m.put("destination", to);
                m.put("arrival_in_ticks", v.getArrivalTime());
            }
            default ->
                throw new IllegalArgumentException(
                        "Particle data " + data.getClass().getName() + " is not supported");
        }
        return m;
    }

    private static int[] uuid(UUID id) {
        long most = id.getMostSignificantBits();
        long least = id.getLeastSignificantBits();
        return new int[] {(int) (most >> 32), (int) most, (int) (least >> 32), (int) least};
    }

    /** Shows particles to one player. */
    static void send(
            UUID player,
            String particle,
            double x,
            double y,
            double z,
            int count,
            double dx,
            double dy,
            double dz,
            double speed,
            boolean force) {
        send(
                player,
                particle.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                x,
                y,
                z,
                count,
                dx,
                dy,
                dz,
                speed,
                force);
    }

    private static void send(
            UUID player,
            byte[] particle,
            double x,
            double y,
            double z,
            int count,
            double dx,
            double dy,
            double dz,
            double speed,
            boolean force) {
        var s = Native.scratch();
        MemorySegment spec = spec(s, particle, x, y, z, count, dx, dy, dz, speed, force);
        SoulPlayers.spawn_particle(Native.plugin, s.uuid(player), spec);
    }

    private static MemorySegment spec(
            Native.Scratch s,
            byte[] particle,
            double x,
            double y,
            double z,
            int count,
            double dx,
            double dy,
            double dz,
            double speed,
            boolean force) {
        MemorySegment spec = s.alloc(SoulPlayers.ParticleSpec.SIZE);
        spec.set(JAVA_INT, SoulPlayers.ParticleSpec.size, (int) SoulPlayers.ParticleSpec.SIZE);
        MemorySegment text = s.alloc(Math.max(particle.length, 1));
        MemorySegment.copy(particle, 0, text, JAVA_BYTE, 0, particle.length);
        spec.set(ADDRESS, SoulPlayers.ParticleSpec.particle + SoulCore.Str.ptr, text);
        spec.set(JAVA_LONG, SoulPlayers.ParticleSpec.particle + SoulCore.Str.len, particle.length);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.pos + SoulCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.pos + SoulCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.pos + SoulCore.Vec3.z, z);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.delta + SoulCore.Vec3.x, dx);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.delta + SoulCore.Vec3.y, dy);
        spec.set(JAVA_DOUBLE, SoulPlayers.ParticleSpec.delta + SoulCore.Vec3.z, dz);
        spec.set(JAVA_FLOAT, SoulPlayers.ParticleSpec.speed, (float) speed);
        spec.set(JAVA_INT, SoulPlayers.ParticleSpec.count, count);
        spec.set(JAVA_INT, SoulPlayers.ParticleSpec.force, force ? 1 : 0);
        return spec;
    }

    /** Bukkit's particle call: only the default spread can be sent (Vanilla's particle packet has no other). */
    static void checkRandomization(Particle.RandomizationType type) {
        if (type != null && type != Particle.RandomizationType.DEFAULT) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: particle randomization " + type + " is not implemented yet");
        }
    }

    /**
     * Shows particles to players of a world (the given ones, else all in it) within Vanilla's range,
     * leaving out those who cannot see {@code source}.
     */
    static void spawn(
            VWorld world,
            Particle particle,
            List<Player> receivers,
            Player source,
            double x,
            double y,
            double z,
            int count,
            double dx,
            double dy,
            double dz,
            double speed,
            Object data,
            boolean force) {
        byte[] text = textBytes(particle, data);
        if (receivers == null
                && source == null
                && NativeBatch.particles(
                        world, spec(Native.scratch(), text, x, y, z, count, dx, dy, dz, speed, force))) {
            // one call: the server picks the players in range
            return;
        }
        double range = force ? FORCED_RANGE : RANGE;
        Iterable<? extends Player> to = receivers != null ? receivers : world.getPlayers();
        for (Player p : to) {
            if (p.getWorld() != world || (source != null && !p.canSee(source))) {
                continue;
            }
            Location at = p.getLocation();
            double ox = at.getX() - x;
            double oy = at.getY() - y;
            double oz = at.getZ() - z;
            if (ox * ox + oy * oy + oz * oz <= range * range) {
                send(p.getUniqueId(), text, x, y, z, count, dx, dy, dz, speed, force);
            }
        }
    }

    // ----- Level events

    /** The data of a level event from Bukkit's form (a number, block, direction or colour). */
    static int effectData(Effect effect, Object data) {
        if (data != null && effect.getData() != null && !effect.getData().isInstance(data)) {
            throw new IllegalArgumentException("The data of " + effect + " must be "
                    + effect.getData().getName() + ", was " + data.getClass().getName());
        }
        return switch (data) {
            case null -> 0;
            case Integer i -> i;
            case BlockData b -> ((VBlockData) b).stateId();
            case org.bukkit.Material m when m.isBlock() -> ((VBlockData) m.createBlockData()).stateId();
            case BlockFace f ->
                switch (f) {
                    case DOWN -> 0;
                    case UP -> 1;
                    case NORTH -> 2;
                    case SOUTH -> 3;
                    case WEST -> 4;
                    case EAST -> 5;
                    default -> throw new IllegalArgumentException("A level event takes a cardinal direction, not " + f);
                };
            case org.bukkit.Axis a -> a.ordinal();
            case Color c -> c.asRGB();
            default ->
                throw new IllegalArgumentException(
                        "Level event data " + data.getClass().getName() + " is not supported");
        };
    }

    /** Vanilla's level event packet (event id, block position, data, global). */
    static ClientPackets.Packet levelEvent(Effect effect, Location at, int data) {
        long pos = ((long) (at.getBlockX() & 0x3FFFFFF) << 38)
                | ((long) (at.getBlockZ() & 0x3FFFFFF) << 12)
                | (at.getBlockY() & 0xFFF);
        ClientPackets.Buf b =
                new ClientPackets.Buf().i32(effect.getId()).i64(pos).i32(data).bool(false);
        return ClientPackets.of("minecraft:level_event", b);
    }

    /** Plays a level event for the players of a world within a radius of it. */
    static void effect(VWorld world, Location at, Effect effect, Object data, int radius) {
        effectRaw(world, at, effect, effectData(effect, data), radius);
    }

    /** A level event with its raw data, as Paper's int overloads send it whatever data the effect takes. */
    static void effectRaw(VWorld world, Location at, Effect effect, int data, int radius) {
        double r2 = (double) radius * radius;
        java.util.List<java.util.UUID> near = new java.util.ArrayList<>();
        for (Player p : world.getPlayers()) {
            Location l = p.getLocation();
            double dx = l.getX() - at.getX();
            double dy = l.getY() - at.getY();
            double dz = l.getZ() - at.getZ();
            if (dx * dx + dy * dy + dz * dz <= r2) {
                near.add(p.getUniqueId());
            }
        }
        send(at, effect, data, near);
    }

    /** A level event for players: through {@code soulshale.client}, else as Vanilla's packet. */
    static void send(Location at, Effect effect, int data, java.util.Collection<java.util.UUID> players) {
        if (players.isEmpty()) {
            return;
        }
        if (ClientApi.on() && at.getWorld() instanceof VWorld) {
            ClientApi.levelEvent(at, effect.getId(), data, players);
            return;
        }
        ClientPackets.Packet packet = levelEvent(effect, at, data);
        for (java.util.UUID p : players) {
            ClientPackets.send(p, packet);
        }
    }
}
