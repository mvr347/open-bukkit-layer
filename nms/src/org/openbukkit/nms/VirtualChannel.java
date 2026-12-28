// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.channel.AbstractChannel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.UUID;

/**
 * The channel of a player mirror's {@code Connection}: Mojang's own pipeline (frame encoder,
 * packet encoder, bundle unpacker, the connection as {@code packet_handler}) runs on it, so a
 * packet a plugin sends is encoded exactly as by a Vanilla server, and plugins may add their
 * handlers as on Paper. What reaches the head of the pipeline goes to Soulshale as the
 * player's packet. All mirror channels share one event loop thread (started with the first).
 */
final class VirtualChannel extends AbstractChannel {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    private static volatile DefaultEventLoop loop;
    private static volatile DefaultEventLoop timers;

    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final UUID player;
    private final SocketAddress remote;
    private volatile boolean open = true;
    /** How long a channel whose handlers moved still takes packets. */
    private static final long MOVED_MILLIS = 500;
    /** The names Mojang gives its handlers ({@code HandlerNames}); any other handler is a plugin's. */
    private static final java.util.Set<String> MOJANG = java.util.Set.of(
            "decompress",
            "compress",
            "decoder",
            "encoder",
            "inbound_config",
            "outbound_config",
            "splitter",
            "prepender",
            "decrypt",
            "encrypt",
            "unbundler",
            "bundler",
            "packet_handler",
            "timeout",
            "legacy_query",
            "latency",
            "hackfix");

    /** Mojang's handler: by name, or its unnamed flow control (a tapped channel has none). */
    private static boolean mojang(String name, io.netty.channel.ChannelHandler handler) {
        return MOJANG.contains(name) || handler instanceof io.netty.handler.flow.FlowControlHandler;
    }

    VirtualChannel(UUID player, String address) {
        this(player, InetSocketAddress.createUnresolved(address == null ? "0.0.0.0" : address, 0));
    }

    /** A channel whose remote address is {@code remote} itself (plugins compare its address by identity). */
    VirtualChannel(UUID player, InetSocketAddress remote) {
        super(null);
        this.player = player;
        this.remote = remote;
    }

    /** Whether a plugin added a handler to this channel (FartherViewDistance at join). */
    boolean pluginHandlers() {
        for (var e : pipeline()) {
            if (!mojang(e.getKey(), e.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Moves the plugins' handlers to {@code to} (a tapped channel with Mojang's pipeline), each
     * right after the handler it followed here, and closes this channel without its connection
     * (which would take the close for the player's disconnect). A plugin's thread may still be
     * sending through it (TAB's teams for a player who joins): it stays open for {@link
     * #MOVED_MILLIS} more, and {@code sent} runs once what was sent before is out.
     */
    java.util.List<String> moveHandlers(
            io.netty.channel.Channel to, java.util.function.Consumer<Runnable> onLoop, Runnable sent) {
        java.util.List<String> moved = new java.util.ArrayList<>();
        java.util.List<java.util.Map.Entry<String, io.netty.channel.ChannelHandler>> entries =
                new java.util.ArrayList<>();
        pipeline().forEach(entries::add);
        String previous = null;
        for (var e : entries) {
            String name = e.getKey();
            if (mojang(name, e.getValue())) {
                previous = to.pipeline().get(name) != null ? name : previous;
                continue;
            }
            io.netty.channel.ChannelHandler handler = pipeline().remove(name);
            moved.add(name);
            if (handler instanceof io.netty.channel.ChannelHandlerAdapter adapter) {
                // Netty refuses to add a handler twice unless it is sharable; it left this pipeline.
                Fields.set(adapter, io.netty.channel.ChannelHandlerAdapter.class, "added", false);
            }
            String after = previous;
            onLoop.accept(() -> {
                if (to.pipeline().get(name) != null) {
                    // Already there (a channel listener added it to the new channel too).
                    return;
                }
                if (after == null) {
                    to.pipeline().addFirst(name, handler);
                } else {
                    to.pipeline().addAfter(after, name, handler);
                }
            });
            previous = name;
        }
        if (pipeline().get("packet_handler") != null) {
            pipeline().remove("packet_handler");
        }
        eventLoop().execute(sent);
        eventLoop().schedule(() -> close(), MOVED_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
        return moved;
    }

    /** Ends the shared event loop and the timers, if they run. */
    static synchronized void shutdown() {
        if (loop != null) {
            loop.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
            loop = null;
        }
        if (timers != null) {
            timers.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
            timers = null;
        }
    }

    /**
     * The shared event loop. The server thread waits for it at a login ({@link LoginConnections#open})
     * with the layer's lock held, so nothing that may wait for a world runs on it: a world's thread
     * may wait for that lock. Such tasks run on {@link #timers}.
     */
    static EventLoop loop() {
        DefaultEventLoop l = loop;
        if (l == null) {
            synchronized (VirtualChannel.class) {
                if (loop == null) {
                    loop = start("Open Bukkit Layer NMS network");
                }
                l = loop;
            }
        }
        return l;
    }

    /** The thread of the timed tasks: the tap's check and what plugins schedule on a tapped channel. */
    static EventLoop timers() {
        DefaultEventLoop l = timers;
        if (l == null) {
            synchronized (VirtualChannel.class) {
                if (timers == null) {
                    timers = start("Open Bukkit Layer NMS timers");
                }
                l = timers;
            }
        }
        return l;
    }

    private static DefaultEventLoop start(String name) {
        return new DefaultEventLoop(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    protected AbstractUnsafe newUnsafe() {
        return new AbstractUnsafe() {
            @Override
            public void connect(SocketAddress remoteAddress, SocketAddress localAddress, ChannelPromise promise) {
                promise.setFailure(new UnsupportedOperationException("a player mirror's channel is connected already"));
            }
        };
    }

    @Override
    protected boolean isCompatible(EventLoop eventLoop) {
        return eventLoop instanceof DefaultEventLoop;
    }

    @Override
    protected SocketAddress localAddress0() {
        return null;
    }

    @Override
    protected SocketAddress remoteAddress0() {
        return remote;
    }

    @Override
    protected void doBind(SocketAddress localAddress) {}

    @Override
    protected void doDisconnect() {
        open = false;
    }

    @Override
    protected void doClose() {
        open = false;
    }

    @Override
    protected void doBeginRead() {}

    @Override
    protected void doWrite(ChannelOutboundBuffer in) {
        for (Object msg = in.current(); msg != null; msg = in.current()) {
            if (msg instanceof ByteBuf frame) {
                send(frame);
            }
            in.remove();
        }
    }

    /** A frame ({@code VarInt} length, packet id, fields) to Soulshale without its length. */
    private void send(ByteBuf frame) {
        int i = frame.readerIndex();
        while ((frame.getByte(i) & 0x80) != 0) {
            i++;
        }
        i++;
        byte[] body = new byte[frame.writerIndex() - i];
        frame.getBytes(i, body);
        EntityIds.check();
        Nms.host().sendPacket(player, body);
    }

    @Override
    public ChannelConfig config() {
        return config;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public boolean isActive() {
        return open && isRegistered();
    }

    @Override
    public ChannelMetadata metadata() {
        return METADATA;
    }
}
