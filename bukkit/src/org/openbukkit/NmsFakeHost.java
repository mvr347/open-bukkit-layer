// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.NmsHost;

/**
 * {@link NmsBridge}'s part for players without a client: a bot plugin's own players, placed and
 * removed through Soulshale's {@code soulshale.fakeplayers}, and the packets their listeners get.
 */
abstract class NmsFakeHost implements NmsHost {
    @Override
    public int placeFake(
            UUID id,
            String name,
            String properties,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            int viewDistance) {
        if (!SoulFakePlayers.available()) {
            return FAKE_UNSUPPORTED;
        }
        VWorld world = null;
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                world = (VWorld) w;
            }
        }
        if (world == null) {
            return SoulCore.STATUS_NOT_FOUND;
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulFakePlayers.FakePlayerSpec.SIZE);
        spec.set(JAVA_INT, SoulFakePlayers.FakePlayerSpec.size, (int) SoulFakePlayers.FakePlayerSpec.SIZE);
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.id, SoulCore.Uuid.SIZE).copyFrom(s.uuid(id));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.name, SoulCore.Str.SIZE).copyFrom(s.str(name));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.properties, SoulCore.Str.SIZE)
                .copyFrom(s.str(properties));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.at, SoulCore.Location.SIZE)
                .copyFrom(s.location(world.handle, x, y, z, yaw, pitch));
        spec.set(JAVA_INT, SoulFakePlayers.FakePlayerSpec.view_distance, viewDistance);
        return SoulFakePlayers.place(Ctx.current(), spec);
    }

    @Override
    public void placing(UUID id, String name, String dimension, double x, double y, double z, float yaw, float pitch) {
        Layer.server.placing(id, name, new org.bukkit.Location(NmsBridge.world(dimension), x, y, z, yaw, pitch));
    }

    @Override
    public void placingFailed(UUID id) {
        Layer.server.placingFailed(id);
    }

    @Override
    public boolean removeFake(UUID id) {
        return SoulFakePlayers.available()
                && SoulFakePlayers.remove(Ctx.current(), Native.scratch().uuid(id)) == SoulCore.STATUS_OK;
    }

    @Override
    public byte[] takeFakePacket(UUID id) {
        if (SoulFakePlayers.hostMinor() < 1) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment out = Native.sink(s);
        if (SoulFakePlayers.take_packet(Ctx.current(), s.uuid(id), out) != SoulCore.STATUS_OK) {
            return null;
        }
        byte[] body = Native.sunkBytes();
        return body.length == 0 ? null : body;
    }

    /** A placed player's mirror and its motion before an event's listeners ran. */
    record Motion(
            VPlayer player, net.minecraft.server.level.ServerPlayer mirror, net.minecraft.world.phys.Vec3 before) {}

    /** The motion of {@code entity}'s mirror when it is a placed player; null for any other entity. */
    static Motion motion(org.bukkit.entity.Entity entity) {
        var mirror = entity instanceof VPlayer p ? org.openbukkit.nms.Nms.placedMirror(p.getUniqueId()) : null;
        return mirror == null ? null : new Motion((VPlayer) entity, mirror, mirror.getDeltaMovement());
    }

    /**
     * After an event's listeners: a motion they set on the mirror itself ({@code setDeltaMovement},
     * as bot plugins do on a hit) goes to Soulshale's player, as on Paper, where it is the player's
     * own and the knockback after the event starts from it.
     */
    static void motionSet(Motion m) {
        var now = m.mirror.getDeltaMovement();
        if (!now.equals(m.before)) {
            m.player.setVelocity(new org.bukkit.util.Vector(now.x, now.y, now.z));
            org.openbukkit.nms.Nms.motionSet(m.mirror);
        }
    }

    @Override
    public net.minecraft.world.phys.Vec3 velocity(UUID player) {
        var v = Layer.server.getPlayer(player) instanceof VPlayer p ? p.getVelocity() : null;
        return v == null ? null : new net.minecraft.world.phys.Vec3(v.getX(), v.getY(), v.getZ());
    }

    @Override
    public void betweenTicks(Runnable task) {
        Layer.server.scheduler.betweenTicks(task);
    }

    @Override
    public boolean receivePacket(UUID player, byte[] body) {
        var s = Native.scratch();
        return SoulNetwork.receive(Native.plugin, s.uuid(player), ServerPackets.bytes(s, body), 0)
                == SoulCore.STATUS_OK;
    }
}
