// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/**
 * A player mirror's connection: Mojang's {@code Connection} on a {@link VirtualChannel}.
 * Outbound packets take Mojang's own path to the channel; inbound packets that plugin handlers
 * pass on stop here (Soulshale already handles the player's packets), and a disconnect is
 * Soulshale's kick.
 */
public final class ShadowConnection extends Connection {
    private final java.util.UUID player;
    private volatile boolean left;

    ShadowConnection(java.util.UUID player) {
        super(PacketFlow.SERVERBOUND);
        this.player = player;
    }

    /**
     * The player left and the channel closes: its end is no kick. The channel closes on its own
     * thread, and by then the same player may be back on another connection.
     */
    void left() {
        left = true;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Packet<?> packet) {
        // Soulshale has handled the packet; the shadow listener must not.
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        if (!left) {
            Nms.host().kick(player, Values.toJson(details.reason()));
        }
    }
}
