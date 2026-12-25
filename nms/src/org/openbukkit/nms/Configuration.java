// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

/**
 * Paper's configuration tasks on a tapped connection: when it enters the configuration, the
 * connection gets Mojang's configuration listener and Paper's
 * {@code PlayerConnectionInitialConfigureEvent}; plugins add their {@link ConfigurationTask}s to
 * the listener's queue (Emotecraft) and finish them from their handlers. Soulshale keeps the
 * client in configuration ({@link NmsHost#holdConfiguration}) until the last task is done, then
 * finishes the configuration itself. Only while some plugin listens to the event.
 */
final class Configuration {
    private Configuration() {}

    private static final Method START_NEXT_TASK;

    static {
        try {
            START_NEXT_TASK = ServerConfigurationPacketListenerImpl.class.getDeclaredMethod("startNextTask");
            START_NEXT_TASK.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The plugins' tasks of one connection: Mojang's listener finding none left releases the connection. */
    private static final class Tasks extends ConcurrentLinkedQueue<ConfigurationTask> {
        private final long connection;
        private volatile boolean released;

        Tasks(long connection) {
            this.connection = connection;
        }

        @Override
        public ConfigurationTask poll() {
            ConfigurationTask task = super.poll();
            if (task == null) {
                release();
            }
            return task;
        }

        void release() {
            if (!released) {
                released = true;
                Nms.host().releaseConfiguration(connection);
            }
        }
    }

    /** A body the client sent in configuration: its plugin messages go to the plugins' listeners. */
    static void received(TapChannel c, byte[] body) {
        ConfigurationConnection api = c.configuration;
        Object packet;
        try {
            packet = ConfigurationProtocols.SERVERBOUND.codec().decode(Unpooled.wrappedBuffer(body));
        } catch (RuntimeException e) {
            return;
        }
        if (packet instanceof ServerboundCustomPayloadPacket p && p.payload() instanceof DiscardedPayload d) {
            byte[] data = PaperBridge.discardedData(d);
            if (data != null) {
                c.loop.call(() -> {
                    Nms.host().configurationMessage(api, d.id().toString(), data);
                    return null;
                });
            }
        }
    }

    /** Paper's connection object of {@code c} in configuration, backed by a Mojang configuration listener. */
    private static ConfigurationConnection connection(TapChannel c, ConcurrentLinkedQueue<ConfigurationTask> tasks) {
        ServerConfigurationPacketListenerImpl listener = Fields.allocate(ServerConfigurationPacketListenerImpl.class);
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "server", Nms.server());
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", c.connection);
        Fields.set(listener, ServerConfigurationPacketListenerImpl.class, "gameProfile", c.profile);
        Fields.set(listener, ServerConfigurationPacketListenerImpl.class, "configurationTasks", tasks);
        Fields.set(
                listener,
                ServerConfigurationPacketListenerImpl.class,
                "clientInformation",
                ClientInformation.createDefault());
        ConfigurationConnection api = new ConfigurationConnection(listener, c);
        Fields.set(listener, ServerConfigurationPacketListenerImpl.class, "openbukkitApiConnection", api);
        return api;
    }

    /**
     * The connection leaves the configuration (on the network thread, before its first play
     * packet passes the plugins): Paper's {@code PlayerConnectionValidateLoginEvent} with its
     * configuration connection, as Paper fires it when the client finished the configuration.
     * PacketEvents holds the play packets from here until the player joined (its player is
     * known then); the channel puts them back in their place ({@link TapChannel#gate}).
     */
    static void finish(TapChannel c) {
        if (c.profile == null || !Nms.host().validatesConfiguration()) {
            return;
        }
        ConfigurationConnection api = c.configuration;
        if (api == null) {
            api = connection(c, new ConcurrentLinkedQueue<>());
        }
        c.gate = true;
        String kick = Nms.host().validateConfiguration(api);
        java.util.UUID player = c.player;
        if (kick != null && player != null) {
            // Not here, under the connection's state lock: the server's join waits for that lock
            // (Taps.joined) while the kick waits for the server.
            Nms.host().runOnServer(() -> Nms.host().kick(player, kick));
        }
    }

    /** The connection entered the configuration (on the network thread, before its first packet passes the plugins). */
    static void begin(TapChannel c) {
        GameProfile profile = c.profile;
        if (profile == null
                || !Nms.host().configuresConnections()
                || !Nms.host().holdConfiguration(c.id)) {
            return;
        }
        Tasks tasks = new Tasks(c.id);
        ConfigurationConnection api = connection(c, tasks);
        ServerConfigurationPacketListenerImpl listener = api.listener();
        c.configuration = api;
        c.loop.call(() -> {
            Fields.set(c.connection, Connection.class, "packetListener", listener);
            return null;
        });
        Nms.host().runOnServer(() -> {
            try {
                Nms.host().initialConfigure(api);
                c.loop.call(() -> {
                    try {
                        START_NEXT_TASK.invoke(listener);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                    return null;
                });
            } catch (Throwable t) {
                Nms.host().log(NmsHost.ERROR, "The configuration tasks of " + profile.name() + " failed: " + t);
                tasks.release();
            }
        });
    }
}
