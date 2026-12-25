// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.channel.ChannelFutureListener;
import java.util.Set;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;

/**
 * A player mirror's {@code connection} ({@code ServerGamePacketListenerImpl}), created without
 * its constructor: {@code send} is Mojang's own and ends in the mirror's {@link ShadowConnection};
 * a disconnect is Soulshale's kick. It handles only the packets of menus that plugins run
 * ({@link ShadowMenus}), and tells those menus which screens it opens.
 */
final class ShadowListener extends ServerGamePacketListenerImpl {
    private ShadowListener() {
        super(null, null, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        Nms.host().kick(player.getUUID(), Values.toJson(details.reason()));
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener) {
        ShadowMenus.sent(player, packet);
        super.send(packet, listener);
    }

    @Override
    public void tick() {}

    /**
     * Soulshale moves the player and sends the position with its own teleport id (a mirror's id
     * would not match what the client confirms); the mirror takes the new position at once. As
     * Paper's, a teleport to where the mirror already is fires no teleport event: Mojang's
     * {@code startRiding} sends the rider's position so (a sit plugin seating a player).
     */
    @Override
    public void teleport(PositionMoveRotation pos, Set<Relative> relatives) {
        PositionMoveRotation from = PositionMoveRotation.of(player);
        PositionMoveRotation to = PositionMoveRotation.calculateAbsolute(from, pos, relatives);
        player.teleportSetPosition(pos, relatives);
        if (!(player.level() instanceof ShadowLevel level)) {
            return;
        }
        if (to.position().equals(from.position()) && to.yRot() == from.yRot() && to.xRot() == from.xRot()) {
            Nms.host()
                    .internalTeleport(
                            player.getUUID(),
                            level.dimensionName(),
                            to.position().x,
                            to.position().y,
                            to.position().z,
                            to.yRot(),
                            to.xRot());
        } else {
            Nms.host()
                    .teleport(
                            player.getUUID(),
                            level.dimensionName(),
                            to.position().x,
                            to.position().y,
                            to.position().z,
                            to.yRot(),
                            to.xRot());
        }
    }
}
