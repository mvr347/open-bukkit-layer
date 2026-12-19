// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConnectionListener;

/**
 * The shadow server's network ({@code MinecraftServer.getConnection()}) for plugins that tap
 * Netty (PacketEvents, ProtocolLib-like injectors): a listening channel in {@code channels} and
 * a {@link TapChannel} in {@code connections} for every Soulshale connection, from its handshake
 * on. Soulshale's packet stream is only tapped while some plugin has a handler on the listening
 * channel (checked every second); then every packet of every state passes the connection's
 * pipeline once, synchronously. Without such a handler nothing is subscribed and no channel
 * exists.
 */
public final class Taps {
    private Taps() {}

    /** Directions and states as the plugin ABI numbers them. */
    public static final int CLIENTBOUND = 0, SERVERBOUND = 1;

    public static final int HANDSHAKE = 0, STATUS = 1, LOGIN = 2, CONFIGURATION = 3, PLAY = 4;
    /** {@link #packet}: the plugins dropped the packet. */
    public static final byte[] CANCEL = new byte[0];

    /**
     * Sends a packet body right before or after the clientbound packet being fed (to its
     * connection only, past the packet listeners); false when it cannot.
     */
    @FunctionalInterface
    public interface Around {
        boolean insert(boolean after, byte[] body);
    }

    private static final String ACCEPTOR = "openbukkit_acceptor";
    /** Vanilla drops a connection that sends nothing for 30 s (its read timeout). */
    private static final long IDLE_NANOS = TimeUnit.SECONDS.toNanos(30);

    private static volatile TapChannel.Server server;
    private static volatile List<Connection> connections;
    private static volatile boolean tapping;
    /**
     * Players in play whose mirror's own channel has a plugin's handler: their connection is
     * tapped from its next packet on ({@link #late}).
     */
    private static volatile java.util.Set<UUID> late = java.util.Set.of();

    /** How long a connection's handshake waits at most for the shadow server's start. */
    private static final long START_WAIT_MILLIS = 60_000;

    private static boolean lateLogged;
    private static final Map<Long, TapChannel> BY_CONNECTION = new ConcurrentHashMap<>();
    private static final Map<UUID, TapChannel> BY_PLAYER = new ConcurrentHashMap<>();

    @ChannelHandler.Sharable
    private static final class Acceptor extends ChannelInboundHandlerAdapter {
        /**
         * As in Netty's {@code ServerBootstrapAcceptor}: plugins read it to set up channels of
         * their own (Geyser) or wrap it (Spigot-style injectors).
         */
        private volatile ChannelHandler childHandler = new LocalRelay();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            // The child is registered by open(), after the plugins' handlers saw it.
            if (msg instanceof io.netty.channel.Channel child) {
                child.pipeline().addLast(childHandler);
            }
        }
    }

    /** Gives the shadow server its network (at start, before plugins enable). */
    @SuppressWarnings("unchecked")
    static void init(MinecraftServer s) {
        ServerConnectionListener listener = new ServerConnectionListener(s);
        TapChannel.Server channel = new TapChannel.Server();
        channel.loop.register(channel).syncUninterruptibly();
        channel.pipeline().addLast(ACCEPTOR, new Acceptor());
        ChannelFuture future = channel.newSucceededFuture();
        ((List<ChannelFuture>) Fields.get(listener, ServerConnectionListener.class, "channels")).add(future);
        connections = (List<Connection>) Fields.get(listener, ServerConnectionListener.class, "connections");
        Fields.set(s, MinecraftServer.class, "connection", listener);
        server = channel;
        VirtualChannel.loop().scheduleWithFixedDelay(Taps::check, 1, 1, TimeUnit.SECONDS);
    }

    /** Checks whether to tap at once (a plugin added its first channel listener). */
    public static void wake() {
        if (server != null) {
            VirtualChannel.loop().execute(Taps::check);
        }
    }

    /**
     * After the player's join listeners: Paper tells the client its chunk cache center only
     * then, Soulshale already did with the join. A tapped connection gets it once more through
     * the plugins' handlers, for plugins that learn a player's view from it (BetterView).
     */
    static void afterJoin(UUID player) {
        TapChannel c = BY_PLAYER.get(player);
        net.minecraft.server.level.ServerPlayer p = Mirrors.player(player);
        if (c != null
                && c.isActive()
                && p != null
                && Fields.get(
                                p.connection,
                                net.minecraft.server.network.ServerCommonPacketListenerImpl.class,
                                "connection")
                        == c.connection) {
            net.minecraft.world.level.ChunkPos pos = p.chunkPosition();
            p.connection.send(
                    new net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket(pos.x(), pos.z()));
        }
    }

    /**
     * Starts or stops tapping as plugins add or remove their handlers (on the listening channel
     * or as Paper's {@link ChannelInitializeListenerHolder} listeners); drops idle connections.
     */
    static void check() {
        try {
            TapChannel.Server s = server;
            late = Mirrors.pluginChannels();
            boolean wanted = ChannelInitializeListenerHolder.any()
                    || s.pipeline().names().stream()
                            .anyMatch(n -> !n.equals(ACCEPTOR) && !n.startsWith("DefaultChannelPipeline$TailContext"))
                    || !late.isEmpty()
                    || BY_CONNECTION.values().stream().anyMatch(c -> c.late);
            if (wanted != tapping) {
                if (wanted && !Nms.host().packetTap(true)) {
                    return;
                }
                tapping = wanted;
                if (!wanted) {
                    Nms.host().packetTap(false);
                    BY_CONNECTION.values().forEach(Taps::closeQuietly);
                } else {
                    Nms.host()
                            .log(
                                    NmsHost.INFO,
                                    "A plugin taps the network (" + s.pipeline().names()
                                            + "): the server's packets pass the Netty pipelines from now on");
                }
            }
            long now = System.nanoTime();
            for (TapChannel c : BY_CONNECTION.values()) {
                if (now - c.lastPacket > IDLE_NANOS
                        && (c.player == null || Nms.host().player(c.player) == null)) {
                    closeQuietly(c);
                } else if (c.player == null) {
                    // A connection that ends before the login is finished gets no quit: its
                    // channel goes as soon as the server no longer knows it.
                    boolean closed;
                    synchronized (c.stateLock) {
                        closed = c.state < CONFIGURATION && !Nms.host().connectionOpen(c.id);
                    }
                    if (closed) {
                        closeQuietly(c);
                    }
                }
            }
        } catch (Throwable t) {
            Nms.host().log(NmsHost.ERROR, "Network tap check failed: " + t);
        }
    }

    /**
     * One of Soulshale's packets through its connection's pipeline (on the network thread that
     * writes or reads it).
     *
     * @param player the player, null before the login
     * @param around where packets the plugins send while a clientbound packet passes go (in
     *     order around it, as on a Netty channel), null to send them after it
     * @return null to leave it, {@link #CANCEL} to drop it, else the new body
     */
    public static byte[] packet(
            int direction, int state, long connection, UUID player, String address, byte[] body, Around around) {
        if (!tapping || connection == 0) {
            return null;
        }
        TapChannel c = BY_CONNECTION.get(connection);
        if (c == null) {
            if (state == PLAY && player != null && late.contains(player)) {
                c = late(connection, address, player);
            } else if (state == HANDSHAKE
                    && direction == SERVERBOUND
                    && Nms.awaitClientbound(START_WAIT_MILLIS) != null) {
                // A client that connects while the plugins load (a plugin tapped the listening
                // channel, the shadow server has no registries yet) waits for them: on Paper the
                // server listens only once they are loaded, and the plugins see every connection.
                // Without a shadow server it stays untapped.
                c = open(connection, address);
            }
            // Other connections that started before the tap stay untapped.
            if (c == null) {
                return null;
            }
        }
        if (player != null && c.player == null) {
            c.player = player;
            BY_PLAYER.put(player, c);
        }
        if (state == LOGIN && direction == CLIENTBOUND && c.profile == null) {
            c.profile = profile(body);
        }
        if (state == HANDSHAKE && direction == SERVERBOUND) {
            c.clientProtocol = protocol(body);
        }
        if (state != c.state) {
            // Not while check() asks whether the connection is open (that would release the
            // hold Configuration.begin takes).
            synchronized (c.stateLock) {
                boolean configured = c.state == CONFIGURATION && state == PLAY;
                c.enter(state);
                if (state == CONFIGURATION) {
                    Configuration.begin(c);
                } else if (configured) {
                    Configuration.finish(c);
                }
            }
        }
        byte[] out = c.feed(direction == SERVERBOUND, body, direction == SERVERBOUND ? null : around);
        if (state == CONFIGURATION && direction == SERVERBOUND && c.configuration != null && out != CANCEL) {
            Configuration.received(c, out != null ? out : body);
        }
        // A dropped handshake is one a plugin holds (Floodgate), no translation.
        boolean changed = state == HANDSHAKE && out != null && out != CANCEL && protocol(out) != protocol(body);
        if (changed && Nms.host().connections()) {
            // A plugin translates the client itself (ViaVersion and its add-ons for a version
            // Soulshale does not translate): it answers and feeds packets in the client's place
            // from now on.
            Nms.host().log(NmsHost.INFO, "A plugin translates a client of protocol " + protocol(body));
        } else if (changed) {
            // Translating a client needs a server that sends and feeds packets in any state
            // (NmsHost.connections); without, Soulshale answers the real version (it translates
            // it or turns the client away).
            Nms.host()
                    .log(
                            NmsHost.INFO,
                            "A plugin changed the protocol version of a client's handshake (" + protocol(body) + " -> "
                                    + protocol(out) + "); the server keeps the client's version");
            closeQuietly(c);
            return null;
        }
        return out;
    }

    /** The profile of a login's {@code login_finished} body; null for other bodies. */
    private static com.mojang.authlib.GameProfile profile(byte[] body) {
        ByteBuf buf = Unpooled.wrappedBuffer(body);
        try {
            if (LoginProtocols.CLIENTBOUND.codec().decode(buf) instanceof ClientboundLoginFinishedPacket p) {
                return p.gameProfile();
            }
        } catch (RuntimeException e) {
            // not a body Mojang's code reads
        }
        return null;
    }

    /** The packet id of a body (its leading {@code VarInt}); -1 when unreadable. */
    static int packetId(byte[] body) {
        int value = 0;
        for (int i = 0, shift = 0; i < body.length && shift < 35; i++, shift += 7) {
            value |= (body[i] & 0x7F) << shift;
            if ((body[i] & 0x80) == 0) {
                return value;
            }
        }
        return -1;
    }

    /** The protocol version of a handshake body ({@code VarInt} id, {@code VarInt} version); -1 when unreadable. */
    static int protocol(byte[] body) {
        int i = 0;
        while (i < body.length && (body[i] & 0x80) != 0) {
            i++;
        }
        int value = 0;
        for (int shift = 0; ++i < body.length && shift < 35; shift += 7) {
            value |= (body[i] & 0x7F) << shift;
            if ((body[i] & 0x80) == 0) {
                return value;
            }
        }
        return -1;
    }

    private static TapChannel open(long id, String address) {
        TapChannel.Server s = server;
        TapChannel c = new TapChannel(s, id, address);
        // Plugins' server handlers see the new channel first (and add their initializers); the
        // acceptor's child handler builds Mojang's pipeline when the channel registers, as on
        // Paper: the plugins' initializers and Paper's channel listeners find the channel on
        // its loop.
        s.loop.call(() -> {
            s.pipeline().fireChannelRead(c);
            return null;
        });
        c.loop.call(() -> {
            c.loop.register(c);
            if (c.isRegistered() && c.pipeline().get(TapChannel.DECODER) == null) {
                // A plugin replaced the child handler without calling it.
                c.configure();
            }
            return null;
        });
        if (!c.isActive()) {
            return null;
        }
        // Clientbound packets of plugins are encoded for play (the only state they send in).
        c.loop.call(() -> {
            c.connection.setupOutboundProtocol(Nms.clientbound());
            return null;
        });
        BY_CONNECTION.put(id, c);
        connections.add(c.connection);
        c.closeFuture().addListener(f -> forget(c));
        return c;
    }

    /**
     * Taps a connection in play whose player's mirror has a plugin's handler on its own channel
     * (added at join, after the connection started): a channel with Mojang's pipeline in play,
     * Paper's channel listeners called on it, the plugins' handlers moved there and the mirror's
     * connection that of the channel. The player's packets pass the handlers from now on.
     */
    private static synchronized TapChannel late(long id, String address, UUID player) {
        TapChannel c = BY_CONNECTION.get(id);
        if (c != null) {
            return c;
        }
        c = new TapChannel(server, id, address);
        c.player = player;
        c.late = true;
        TapChannel channel = c;
        // Mojang's pipeline as the server's initializer builds it when the channel registers (not
        // through the listening channel: its handlers saw this connection start long ago).
        c.pipeline().addLast(new LocalRelay());
        c.loop.call(() -> {
            channel.loop.register(channel);
            return null;
        });
        if (!c.isActive()) {
            return null;
        }
        // After the registration's channelActive (which gives the connection its channel)
        c.loop.call(() -> {
            channel.connection.setupOutboundProtocol(Nms.clientbound());
            return null;
        });
        synchronized (c.stateLock) {
            c.enter(PLAY);
        }
        BY_CONNECTION.put(id, c);
        BY_PLAYER.put(player, c);
        connections.add(c.connection);
        c.closeFuture().addListener(f -> forget(channel));
        java.util.List<String> moved = Mirrors.tapped(player, c);
        java.util.Set<UUID> waiting = new java.util.HashSet<>(late);
        waiting.remove(player);
        late = waiting;
        if (!lateLogged) {
            lateLogged = true;
            Nms.host()
                    .log(
                            NmsHost.INFO,
                            "A plugin adds network handlers to players in play (" + moved
                                    + "): their packets pass them from then on");
        }
        return c;
    }

    private static void forget(TapChannel c) {
        BY_CONNECTION.remove(c.id, c);
        UUID p = c.player;
        if (p != null) {
            BY_PLAYER.remove(p, c);
        }
        connections.remove(c.connection);
    }

    private static void closeQuietly(TapChannel c) {
        c.quiet = true;
        c.close();
    }

    /** The tapped channel of an online player, null when the player's connection is not tapped. */
    static TapChannel channel(UUID player) {
        return BY_PLAYER.get(player);
    }

    /**
     * A player joined: Soulshale has the connection in play, but under load its first play
     * packet may pass the handlers only later. Plugins send play packets from their join
     * listeners at once (TAB's teams and tab list): Mojang's encoder must be the play one by then,
     * or it fails on them and the channel's exception kicks the player.
     */
    static void joined(UUID player) {
        TapChannel c = BY_PLAYER.get(player);
        if (c == null) {
            return;
        }
        synchronized (c.stateLock) {
            if (c.state == CONFIGURATION) {
                c.enter(PLAY);
                Configuration.finish(c);
            }
        }
    }

    /** A player left: the channel closes (plugins see the disconnect). */
    static void quit(UUID player) {
        TapChannel c = BY_PLAYER.remove(player);
        if (c != null) {
            closeQuietly(c);
        }
    }
}
