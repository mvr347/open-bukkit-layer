// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.jvm.Native;

/**
 * Borders of single players ({@link Player#setWorldBorder}): a border of no world, made by
 * {@link org.bukkit.Server#createWorldBorder}, that only its players' clients see. It stays across
 * world changes and respawns until it is removed or the player leaves: with {@code soulshale.client}
 * the host keeps it and its world's border changes skip the player; otherwise the server's own
 * border packets to that player are dropped here.
 */
public interface VPlayerBorders extends Player {
    /** The players with their own border. */
    Map<UUID, Virtual> BORDERS = new ConcurrentHashMap<>();

    @Override
    default WorldBorder getWorldBorder() {
        return BORDERS.get(getUniqueId());
    }

    @Override
    default void setWorldBorder(WorldBorder border) {
        UUID id = getUniqueId();
        if (border == null) {
            Virtual old = BORDERS.remove(id);
            if (old != null) {
                old.viewers.remove(id);
                if (ClientApi.on()) {
                    ClientApi.setBorder(id, null, 0, 0, 0);
                    return;
                }
                ClientPackets.send(
                        id,
                        ((VWorldBorder) getWorld().getWorldBorder()).initializePacket(),
                        SoulNetwork.PACKET_SEND_SKIP_LISTENERS);
            }
            return;
        }
        if (!(border instanceof Virtual v)) {
            if (border.getWorld() != getWorld()) {
                throw new UnsupportedOperationException("The border of another world cannot be a player's border");
            }
            setWorldBorder(null);
            return;
        }
        if (!ClientApi.on()) {
            Listener.start();
        }
        Virtual old = BORDERS.put(id, v);
        if (old != null && old != v) {
            old.viewers.remove(id);
        }
        v.viewers.add(id);
        v.sendTo(id);
    }

    /** A player left: the border is not kept. */
    static void forget(UUID player) {
        Virtual v = BORDERS.remove(player);
        if (v != null) {
            v.viewers.remove(player);
        }
    }

    /** Drops the server's border packets to players with their own border. */
    final class Listener {
        private Listener() {}

        private static final String[] PACKETS = {
            "minecraft:initialize_border",
            "minecraft:set_border_center",
            "minecraft:set_border_lerp_size",
            "minecraft:set_border_size",
            "minecraft:set_border_warning_delay",
            "minecraft:set_border_warning_distance"
        };
        private static boolean started;

        static synchronized void start() {
            if (started) {
                return;
            }
            started = true;
            MemorySegment run = Native.upcall(Listener.class, "packet", SoulNetwork.Fn.PacketFn);
            var s = Native.scratch();
            MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
            MemorySegment handle = s.alloc(8);
            MemorySegment id = s.alloc(4);
            for (String name : PACKETS) {
                if (SoulNetwork.packet_id(
                                Native.plugin,
                                SoulNetwork.PACKET_STATE_PLAY,
                                SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                                s.str(name),
                                id)
                        != SoulCore.STATUS_OK) {
                    continue;
                }
                spec.fill((byte) 0);
                spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
                spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, SoulNetwork.PACKET_STATE_PLAY);
                spec.set(JAVA_INT, SoulNetwork.PacketSpec.direction, SoulNetwork.PACKET_DIRECTION_CLIENTBOUND);
                spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, id.get(JAVA_INT, 0));
                spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.PRIORITY_NORMAL);
                // Runs on the network threads; it only reads a concurrent map.
                spec.set(
                        JAVA_INT,
                        SoulNetwork.PacketSpec.flags,
                        SoulNetwork.PACKET_LISTEN_IGNORE_CANCELLED | SoulNetwork.PACKET_LISTEN_CONCURRENT);
                spec.set(ADDRESS, SoulNetwork.PacketSpec.run, run);
                SoulNetwork.subscribe(Native.plugin, spec, handle);
            }
        }

        @SuppressWarnings("unused")
        private static int packet(MemorySegment user, MemorySegment ctx, MemorySegment event) {
            MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
            if (ev.get(JAVA_INT, SoulNetwork.PacketEvent.size) >= SoulNetwork.PacketEvent.SIZE && !BORDERS.isEmpty()) {
                UUID player = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
                if (BORDERS.containsKey(player)) {
                    ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, 1);
                }
            }
            return SoulCore.STATUS_OK;
        }
    }

    /**
     * A border of no world, with Vanilla's defaults of a new border. It moves in server ticks as
     * the clients that see it do; changes go to them at once.
     */
    final class Virtual implements WorldBorder {
        private static final double MAX_SIZE = 5.9999968E7;
        private static final double MAX_CENTER = 2.9999984E7;

        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        private double centerX;
        private double centerZ;
        private double from = MAX_SIZE;
        private double to = MAX_SIZE;
        private long startTick;
        private long lerpTicks;
        private double damageBuffer = 5;
        private double damageAmount = 0.2;
        private int warningBlocks = 5;
        private int warningTicks = 300;

        private static long now() {
            return Layer.server.getCurrentTick();
        }

        /** Ticks left of the movement; 0 when the border stands. */
        private synchronized long remaining() {
            return lerpTicks == 0 ? 0 : Math.max(0, startTick + lerpTicks - now());
        }

        private synchronized void sendTo(UUID player) {
            long left = remaining();
            if (ClientApi.on()) {
                ClientApi.setBorder(
                        player, new double[] {centerX, centerZ, getSize(), to}, left, warningBlocks, warningTicks / 20);
                return;
            }
            ClientPackets.send(
                    player,
                    ClientPackets.of(
                            "minecraft:initialize_border",
                            new ClientPackets.Buf()
                                    .f64(centerX)
                                    .f64(centerZ)
                                    .f64(getSize())
                                    .f64(to)
                                    .varLong(left)
                                    .varInt(Layer.server.getMaxWorldSize())
                                    .varInt(warningBlocks)
                                    .varInt(warningTicks)),
                    SoulNetwork.PACKET_SEND_SKIP_LISTENERS);
        }

        private void changed() {
            for (UUID v : viewers) {
                sendTo(v);
            }
        }

        @Override
        public World getWorld() {
            return null;
        }

        @Override
        public synchronized void reset() {
            centerX = 0;
            centerZ = 0;
            from = MAX_SIZE;
            to = MAX_SIZE;
            lerpTicks = 0;
            damageBuffer = 5;
            damageAmount = 0.2;
            warningBlocks = 5;
            warningTicks = 300;
            changed();
        }

        @Override
        public synchronized double getSize() {
            long left = remaining();
            if (left == 0) {
                return to;
            }
            double progress = (double) (lerpTicks - left) / lerpTicks;
            return from + (to - from) * progress;
        }

        @Override
        public synchronized void setSize(double size) {
            checkSize(size);
            from = size;
            to = size;
            lerpTicks = 0;
            changed();
        }

        @Override
        public synchronized void changeSize(double size, long ticks) {
            checkSize(size);
            if (ticks < 0) {
                throw new IllegalArgumentException("Ticks must not be negative");
            }
            if (ticks == 0) {
                setSize(size);
                return;
            }
            from = getSize();
            to = size;
            startTick = now();
            lerpTicks = ticks;
            changed();
        }

        private static void checkSize(double size) {
            if (!(size >= 1 && size <= MAX_SIZE)) {
                throw new IllegalArgumentException("The border's size must be between 1 and 59999968 (" + size + ")");
            }
        }

        @Override
        public synchronized Location getCenter() {
            return new Location(null, centerX, 0, centerZ);
        }

        @Override
        public synchronized void setCenter(double x, double z) {
            if (Math.abs(x) > MAX_CENTER || Math.abs(z) > MAX_CENTER) {
                throw new IllegalArgumentException("The border's center must be within 29999984 blocks");
            }
            centerX = x;
            centerZ = z;
            changed();
        }

        @Override
        public void setCenter(Location location) {
            setCenter(location.getX(), location.getZ());
        }

        @Override
        public synchronized double getDamageBuffer() {
            return damageBuffer;
        }

        @Override
        public synchronized void setDamageBuffer(double blocks) {
            damageBuffer = blocks;
        }

        @Override
        public synchronized double getDamageAmount() {
            return damageAmount;
        }

        @Override
        public synchronized void setDamageAmount(double damage) {
            damageAmount = damage;
        }

        @Override
        public synchronized int getWarningTimeTicks() {
            return warningTicks;
        }

        @Override
        public synchronized void setWarningTimeTicks(int ticks) {
            warningTicks = Math.max(0, ticks);
            changed();
        }

        @Override
        public synchronized int getWarningDistance() {
            return warningBlocks;
        }

        @Override
        public synchronized void setWarningDistance(int distance) {
            warningBlocks = distance;
            changed();
        }

        /** {@code WorldBorder.isWithinBounds}: min inclusive, max exclusive; a border of no world holds in every world. */
        @Override
        public synchronized boolean isInside(Location location) {
            double half = getSize() / 2;
            return location.getX() >= centerX - half
                    && location.getX() < centerX + half
                    && location.getZ() >= centerZ - half
                    && location.getZ() < centerZ + half;
        }

        @Override
        public double getMaxSize() {
            return MAX_SIZE;
        }

        @Override
        public double getMaxCenterCoordinate() {
            return MAX_CENTER;
        }
    }
}
