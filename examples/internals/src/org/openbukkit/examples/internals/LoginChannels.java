// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.internals;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

/**
 * A login's connection as packet plugins find it while the login is validated (BlockReports):
 * among the server's connections, by the address object of the event's connection (compared by
 * identity), with a handler added before {@code packet_handler} that counts the packets the
 * client sends from then on.
 */
final class LoginChannels implements Listener {
    private static final String NAME = "internals_login_probe";

    private int validated;
    private int found;
    private final AtomicInteger read = new AtomicInteger();

    @EventHandler
    public void validate(PlayerConnectionValidateLoginEvent e) throws ReflectiveOperationException {
        validated++;
        InetAddress address = e.getConnection().getClientAddress().getAddress();
        MinecraftServer server = ((CraftServer) (Object) Bukkit.getServer()).getServer();
        java.lang.reflect.Field channel = Connection.class.getDeclaredField("channel");
        channel.setAccessible(true);
        for (Connection c : server.getConnection().getConnections()) {
            if (c.getRemoteAddress() instanceof InetSocketAddress remote && remote.getAddress() == address) {
                found++;
                var pipeline = ((io.netty.channel.Channel) channel.get(c)).pipeline();
                if (pipeline.get(NAME) == null && pipeline.get("packet_handler") != null) {
                    pipeline.addBefore("packet_handler", NAME, new ChannelDuplexHandler() {
                        @Override
                        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                            read.incrementAndGet();
                            super.channelRead(ctx, msg);
                        }
                    });
                }
                return;
            }
        }
    }

    void report(Logger log) {
        log.info("login channels: validated " + (validated > 0) + ", all found " + (found == validated)
                + ", packets read " + (read.get() > 0));
    }
}
