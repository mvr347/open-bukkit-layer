// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;

/**
 * The connections of logins the network tap does not see, in the shadow server's
 * {@code ServerConnectionListener.getConnections()} as on Paper from the login on: plugins look up a
 * login's connection there by the address object of its {@code PlayerConnection} (BlockReports
 * compares {@code getRemoteAddress().getAddress()} by identity) and add their handlers to its
 * channel. The player's mirror takes the connection when it is created; handlers on its channel
 * have the player's packets tapped once it plays ({@link Mirrors#pluginChannels}).
 */
final class LoginConnections {
    private LoginConnections() {}

    /** A login's connection and channel; {@code since} for logins that never join. */
    record Login(ShadowConnection connection, VirtualChannel channel, long since) {
        /** Closes the connection of a player who left or never joined. */
        void close() {
            connection.left();
            channel.close();
        }
    }

    /** A login that joined neither within this time is dropped (Paper drops it once it closes). */
    private static final long KEEP_NANOS = TimeUnit.MINUTES.toNanos(5);

    private static final Map<UUID, Login> LOGINS = new ConcurrentHashMap<>();

    /**
     * Lists the connection of a player's login with {@code address} as its remote address (the
     * same object); the address its connection has when it is listed already.
     */
    static InetSocketAddress list(UUID uuid, InetSocketAddress address) {
        Login login = LOGINS.computeIfAbsent(uuid, u -> {
            ShadowConnection connection = new ShadowConnection(u);
            VirtualChannel channel = new VirtualChannel(u, address);
            open(connection, channel);
            Taps.list(connection);
            return new Login(connection, channel, System.nanoTime());
        });
        return (InetSocketAddress) login.channel.remoteAddress();
    }

    /** Mojang's pipeline of a mirror's connection on its channel, registered and active. */
    static void open(Connection connection, VirtualChannel channel) {
        var pipeline = channel.pipeline();
        Connection.configureSerialization(pipeline, PacketFlow.SERVERBOUND, false, null);
        connection.configurePacketHandler(pipeline);
        VirtualChannel.loop().register(channel).syncUninterruptibly();
        // The register future completes before channelActive (which sets Connection.channel)
        // runs in the same loop task: wait for a task queued after it.
        channel.eventLoop().submit(() -> {}).syncUninterruptibly();
        connection.setupOutboundProtocol(Nms.clientbound());
    }

    /** The listed login of a player, null when there is none. */
    static Login get(UUID uuid) {
        return LOGINS.get(uuid);
    }

    /** The players whose listed login channel has a plugin's handler and who play. */
    static void withPluginHandlers(java.util.Set<UUID> out) {
        for (Map.Entry<UUID, Login> e : LOGINS.entrySet()) {
            VirtualChannel v = e.getValue().channel;
            if (v.isActive() && v.pluginHandlers() && Nms.host().online(e.getKey())) {
                out.add(e.getKey());
            }
        }
    }

    /** The login's connection left the list: tapped (its tapped channel is listed) or the player quit. */
    static Login forget(UUID uuid) {
        Login login = LOGINS.remove(uuid);
        if (login != null) {
            Taps.unlist(login.connection);
        }
        return login;
    }

    /** Drops logins that did not join in time (refused or closed before the join). */
    static void expire() {
        long now = System.nanoTime();
        for (Map.Entry<UUID, Login> e : LOGINS.entrySet()) {
            if (now - e.getValue().since > KEEP_NANOS
                    && !Nms.host().online(e.getKey())
                    && LOGINS.remove(e.getKey(), e.getValue())) {
                Taps.unlist(e.getValue().connection);
                e.getValue().close();
            }
        }
    }
}
