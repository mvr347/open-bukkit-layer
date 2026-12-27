// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.AbstractChannel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.EventLoop;
import io.netty.channel.FileRegion;
import io.netty.util.ReferenceCountUtil;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.WritableByteChannel;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;

/**
 * A connection to the game port that started with an HTTP request (plugin interface
 * {@code soulshale.network} 1.5), as a raw channel of the shadow server: it arrives on the
 * listening channel like any connection, so the plugins' server handlers, the acceptor's child
 * handler and Paper's channel listeners set it up, and its bytes go through the plugins'
 * handlers in front of Mojang's pipeline. A plugin that answers it (a resource pack server)
 * takes the connection; bytes that reach Mojang's decoder mean no plugin wanted them, and
 * Soulshale goes on as without plugins. What the handlers write goes to the connection as it is.
 */
public final class HttpChannel extends AbstractChannel {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    /** In front of Mojang's splitter: bytes that get here reached Mojang's decoder. */
    private static final String END = "openbukkit_http_end";
    /** Bytes per write to the server (its buffer holds 4 MiB per connection). */
    private static final int PIECE = 256 * 1024;

    private static final Map<Long, HttpChannel> BY_CONNECTION = new ConcurrentHashMap<>();
    private static volatile boolean subscribed;

    final long id;
    final InlineLoop loop = new InlineLoop();
    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final SocketAddress remote;
    private final SocketAddress local;
    private volatile boolean open = true;
    /** A plugin took the request: later bytes at Mojang's decoder end the connection. */
    private boolean taken;
    /** The request's bytes reached Mojang's decoder: no plugin took it. */
    private boolean declined;
    /** The server ended the connection (or never had it): nothing to close there. */
    private volatile boolean ended;
    /** Bytes of a file region taken out of it but not yet written (the server's buffer was full). */
    private byte[] carry;

    private HttpChannel(TapChannel.Server parent, long id, String address) {
        super(parent);
        this.id = id;
        this.remote = TapChannel.address(address);
        this.local = parent.localAddress();
    }

    /**
     * Starts or stops taking HTTP requests of the game port as plugins add or remove their
     * handlers (on the listening channel, as its child handler or as Paper's channel listeners).
     * Without a handler the connections taken so far close: their events go nowhere any more.
     */
    static void check(boolean wanted) {
        if (wanted == subscribed || !Nms.host().httpTap(wanted)) {
            return;
        }
        subscribed = wanted;
        if (!wanted) {
            BY_CONNECTION.values().forEach(HttpChannel::close);
        }
    }

    /**
     * An HTTP event of the server ({@code http_event}), on a network thread.
     *
     * @return for a request: whether a plugin took it
     */
    public static boolean event(int kind, long id, String address, byte[] data) {
        if (kind == 0) {
            return request(id, address, data);
        }
        HttpChannel c = BY_CONNECTION.get(id);
        if (c == null) {
            return false;
        }
        switch (kind) {
            case 1 ->
                c.loop.call(() -> {
                    if (c.isActive()) {
                        c.pipeline().fireChannelRead(Unpooled.wrappedBuffer(data));
                        c.pipeline().fireChannelReadComplete();
                    }
                    return null;
                });
            // The server's buffer has room again: what waits is written.
            case 2 -> c.flush();
            case 3 -> {
                BY_CONNECTION.remove(id, c);
                c.loop.call(() -> {
                    c.ended = true;
                    c.close();
                    return null;
                });
            }
            default -> {}
        }
        return true;
    }

    private static boolean request(long id, String address, byte[] head) {
        TapChannel.Server s = Taps.server();
        if (s == null) {
            return false;
        }
        HttpChannel c = new HttpChannel(s, id, address);
        BY_CONNECTION.put(id, c);
        c.closeFuture().addListener(f -> BY_CONNECTION.remove(id, c));
        boolean taken = false;
        try {
            // Plugins' server handlers see the channel first and the acceptor gives it its child
            // handler, which sets up its pipeline when it registers (configure).
            s.loop.call(() -> {
                s.pipeline().fireChannelRead(c);
                return null;
            });
            taken = c.loop.call(() -> c.offer(head));
        } finally {
            if (!taken) {
                BY_CONNECTION.remove(id, c);
                c.ended = true;
                c.loop.call(() -> {
                    c.close();
                    return null;
                });
            }
        }
        return taken;
    }

    /** Registers the channel and passes it the request's head; whether a plugin took it. */
    private boolean offer(byte[] head) {
        loop.register(this);
        if (!isActive()) {
            return false;
        }
        if (pipeline().get("splitter") == null) {
            // A plugin replaced the child handler without calling it.
            configure();
        }
        if (pipeline().get("splitter") != null) {
            pipeline().addBefore("splitter", END, new End());
        } else {
            pipeline().addLast(END, new End());
        }
        pipeline().fireChannelRead(Unpooled.wrappedBuffer(head));
        pipeline().fireChannelReadComplete();
        taken = !declined;
        return taken;
    }

    /** The pipeline as Mojang's server builds it, then Paper's channel listeners. */
    void configure() {
        Connection.configureSerialization(pipeline(), PacketFlow.SERVERBOUND, false, null);
        pipeline().addLast(TapChannel.PACKET_HANDLER, new ChannelInboundHandlerAdapter());
        ChannelInitializeListenerHolder.callListeners(this);
    }

    /** Where bytes no plugin took arrive: in front of Mojang's decoder. */
    private final class End extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            ReferenceCountUtil.release(msg);
            if (taken) {
                // As Mojang's decoder would fail on them.
                ctx.close();
            } else {
                declined = true;
            }
        }
    }

    /** The server thread does not run the close itself: plugins' handlers see it ({@link InlineLoop}). */
    @Override
    public ChannelFuture close() {
        return close(newPromise());
    }

    @Override
    public ChannelFuture close(ChannelPromise promise) {
        if (Nms.host().isServerThread()) {
            loop.handOver(() -> super.close(promise));
            return promise;
        }
        return super.close(promise);
    }

    @Override
    protected void doWrite(ChannelOutboundBuffer in) throws Exception {
        for (Object msg = in.current(); msg != null; msg = in.current()) {
            if (msg instanceof ByteBuf buf) {
                if (!buf.isReadable()) {
                    in.remove();
                    continue;
                }
                int n = Math.min(buf.readableBytes(), PIECE);
                byte[] bytes = new byte[n];
                buf.getBytes(buf.readerIndex(), bytes);
                if (!write(bytes)) {
                    return;
                }
                in.removeBytes(n);
            } else if (msg instanceof FileRegion region) {
                if (carry == null && region.transferred() >= region.count()) {
                    in.remove();
                    continue;
                }
                if (carry == null) {
                    carry = piece(region);
                }
                if (!write(carry)) {
                    return;
                }
                in.progress(carry.length);
                carry = null;
            } else {
                in.remove(new UnsupportedOperationException(
                        "unsupported message type: " + msg.getClass().getSimpleName()));
            }
        }
    }

    /**
     * Writes bytes to the server; false when its buffer is full (the rest waits for the event
     * that it has room).
     */
    private boolean write(byte[] bytes) throws IOException {
        int status = Nms.host().httpWrite(id, bytes);
        if (status == NmsHost.HTTP_FULL) {
            return false;
        }
        if (status != NmsHost.HTTP_OK) {
            throw new ClosedChannelException();
        }
        return true;
    }

    /** The next bytes of a file region, at most {@link #PIECE}. */
    private static byte[] piece(FileRegion region) throws IOException {
        ByteBuffer into = ByteBuffer.allocate((int) Math.min(PIECE, region.count() - region.transferred()));
        WritableByteChannel sink = new WritableByteChannel() {
            @Override
            public int write(ByteBuffer src) {
                int n = Math.min(src.remaining(), into.remaining());
                ByteBuffer part = src.slice(src.position(), n);
                into.put(part);
                src.position(src.position() + n);
                return n;
            }

            @Override
            public boolean isOpen() {
                return true;
            }

            @Override
            public void close() {}
        };
        long n = region.transferTo(sink, region.transferred());
        byte[] bytes = new byte[(int) Math.max(n, 0)];
        into.flip().get(bytes);
        return bytes;
    }

    @Override
    protected AbstractUnsafe newUnsafe() {
        return new AbstractUnsafe() {
            @Override
            public void connect(SocketAddress remoteAddress, SocketAddress localAddress, ChannelPromise promise) {
                promise.setFailure(new UnsupportedOperationException("a server connection is connected already"));
            }
        };
    }

    @Override
    protected boolean isCompatible(EventLoop eventLoop) {
        return eventLoop == loop;
    }

    @Override
    protected SocketAddress localAddress0() {
        return local;
    }

    @Override
    protected SocketAddress remoteAddress0() {
        return remote;
    }

    @Override
    protected void doBind(SocketAddress localAddress) {}

    @Override
    protected void doDisconnect() {
        doClose();
    }

    @Override
    protected void doClose() {
        if (open) {
            open = false;
            if (!ended) {
                ended = true;
                Nms.host().httpClose(id);
            }
        }
    }

    @Override
    protected void doBeginRead() {}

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
