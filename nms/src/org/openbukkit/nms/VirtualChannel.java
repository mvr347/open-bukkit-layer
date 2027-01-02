// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.channel.AbstractChannel;
import io.netty.channel.Channel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerAdapter;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The channel of a player mirror's {@code Connection}: Mojang's own pipeline (frame encoder,
 * packet encoder, bundle unpacker, the connection as {@code packet_handler}) runs on it, so a
 * packet a plugin sends is encoded exactly as by a Vanilla server, and plugins may add their
 * handlers as on Paper. What reaches the head of the pipeline goes to Soulshale as the
 * player's packet. All mirror channels share one event loop thread (started with the first).
 */
public final class VirtualChannel extends AbstractChannel {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    private static volatile DefaultEventLoop loop;
    private static volatile DefaultEventLoop timers;

    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final UUID player;
    private final SocketAddress remote;
    private volatile boolean open = true;
    /**
     * How long a channel whose handlers moved still takes packets: the first joins after the start can
     * hold a plugin's thread that has the channel for a second.
     */
    private static final long MOVED_MILLIS = 5_000;
    /** How often it looks for handlers added since, at first and once {@link #SOON_MILLIS} are over. */
    private static final long MOVE_AGAIN_MILLIS = 10;

    private static final long MOVE_LATER_MILLIS = 100;
    private static final long SOON_MILLIS = 500;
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
     * (which would take the close for the player's disconnect). A plugin's thread may have taken
     * this channel right before and still send through it (TAB's teams for a player who joins) or
     * add its handler to it (TAB's own, next to {@code packet_handler}): it stays open for {@link
     * #MOVED_MILLIS} more, what is added meanwhile moves too, and {@code sent} runs once what was
     * sent before is out.
     */
    java.util.List<String> moveHandlers(Channel to, Consumer<Runnable> onLoop, Runnable sent) {
        Map<String, String> last = new ConcurrentHashMap<>();
        List<String> moved = moveAdded(to, onLoop, last);
        eventLoop().execute(sent);
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MOVED_MILLIS);
        moveLater(to, onLoop, last, end);
        return moved;
    }

    /** Not on the shared event loop: moving waits for the tapped channel's loop. */
    private void moveLater(Channel to, Consumer<Runnable> onLoop, Map<String, String> last, long end) {
        long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
        timers().schedule(
                        () -> {
                            if (to.isOpen()) {
                                moveAdded(to, onLoop, last);
                                if (System.nanoTime() < end) {
                                    moveLater(to, onLoop, last, end);
                                    return;
                                }
                            }
                            if (pipeline().get("packet_handler") != null) {
                                pipeline().remove("packet_handler");
                            }
                            close();
                        },
                        left > MOVED_MILLIS - SOON_MILLIS ? MOVE_AGAIN_MILLIS : MOVE_LATER_MILLIS,
                        TimeUnit.MILLISECONDS);
    }

    /**
     * Moves the plugins' handlers this channel has now. {@code last} names the handler moved last
     * behind each of Mojang's: one that moves later goes behind it, as it was added here.
     */
    private List<String> moveAdded(Channel to, Consumer<Runnable> onLoop, Map<String, String> last) {
        List<String> moved = new ArrayList<>();
        List<Map.Entry<String, ChannelHandler>> entries = new ArrayList<>();
        pipeline().forEach(entries::add);
        String mojang = "";
        for (var e : entries) {
            String name = e.getKey();
            if (mojang(name, e.getValue())) {
                mojang = to.pipeline().get(name) != null ? name : mojang;
                continue;
            }
            ChannelHandler handler;
            try {
                handler = pipeline().remove(name);
            } catch (NoSuchElementException gone) {
                // the plugin took it out again
                continue;
            }
            moved.add(name);
            if (handler instanceof ChannelHandlerAdapter adapter) {
                // Netty refuses to add a handler twice unless it is sharable; it left this pipeline.
                Fields.set(adapter, ChannelHandlerAdapter.class, "added", false);
            }
            String behind = mojang;
            onLoop.accept(() -> {
                if (to.pipeline().get(name) != null) {
                    // Already there (a channel listener added it to the new channel too).
                    return;
                }
                String after = last.getOrDefault(behind, behind);
                if (to.pipeline().get(after) == null) {
                    after = behind;
                }
                if (after.isEmpty()) {
                    to.pipeline().addFirst(name, handler);
                } else {
                    to.pipeline().addAfter(after, name, handler);
                }
                last.put(behind, name);
            });
        }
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
        return new Loop(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Netty's default loop ends for good with the first task that throws, and with it the packets of
     * every player. A server's network loop reports the exception of a plugin's task and goes on.
     */
    public static final class Loop extends DefaultEventLoop {
        Loop(java.util.concurrent.ThreadFactory threads) {
            super(threads);
        }

        @Override
        protected void run() {
            do {
                Runnable task = takeTask();
                if (task != null) {
                    safeExecute(task);
                    updateLastExecutionTime();
                }
            } while (!confirmShutdown());
        }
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
