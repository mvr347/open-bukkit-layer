// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.util.ReferenceCountUtil;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The child handler of the shadow server's listening channel ({@code childHandler} of its
 * acceptor, as Netty's {@code ServerBootstrapAcceptor} has it). Plugins that serve connections in
 * process take it to set up their own channels like the server's (Geyser's direct connection
 * binds a local Netty server with it): such a channel is relayed byte for byte to Soulshale's
 * own listener over loopback, where it is an ordinary connection. For Soulshale's tapped
 * connections ({@link TapChannel}) it builds Mojang's pipeline, as the server's initializer does.
 */
final class LocalRelay extends ChannelInitializer<Channel> {
    /** Geyser adds its handlers after the one named so (Mojang's packet encoder). */
    private static final String NAME = "encoder";

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final byte[] END = new byte[0];

    @Override
    protected void initChannel(Channel ch) {
        if (ch instanceof TapChannel tapped) {
            tapped.configure();
        } else if (ch instanceof HttpChannel http) {
            http.configure();
        } else {
            // The relay reads everything; plugins that add their handlers before packet_handler
            // (Floodgate) find one, and act on the relayed connection at Soulshale's end.
            ch.pipeline().addLast(NAME, new Pipe()).addLast("packet_handler", new ChannelInboundHandlerAdapter());
        }
    }

    /** Where Soulshale listens, as seen from this process. */
    private static InetSocketAddress target() {
        String ip = org.bukkit.Bukkit.getIp();
        InetAddress address = InetAddress.getLoopbackAddress();
        if (ip != null && !ip.isBlank()) {
            try {
                InetAddress configured = InetAddress.ofLiteral(ip.trim());
                if (!configured.isAnyLocalAddress()) {
                    address = configured;
                }
            } catch (IllegalArgumentException e) {
                // a host name: loopback reaches a wildcard listener as well
            }
        }
        return new InetSocketAddress(address, org.bukkit.Bukkit.getPort());
    }

    /** One relayed channel: what it reads goes to the socket, what the socket reads is written to it. */
    private static final class Pipe extends ChannelInboundHandlerAdapter {
        private final BlockingQueue<byte[]> out = new LinkedBlockingQueue<>();
        private volatile Socket socket;

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            Channel ch = ctx.channel();
            Thread.ofVirtual().name("openbukkit-local-relay").start(() -> run(ch));
            ctx.fireChannelActive();
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof ByteBuf buf) {
                byte[] bytes = new byte[buf.readableBytes()];
                buf.readBytes(bytes);
                if (bytes.length > 0) {
                    out.add(bytes);
                }
            }
            ReferenceCountUtil.release(msg);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            out.add(END);
            closeSocket();
            ctx.fireChannelInactive();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }

        private void run(Channel ch) {
            try (Socket s = new Socket()) {
                s.setTcpNoDelay(true);
                s.connect(target(), CONNECT_TIMEOUT_MS);
                socket = s;
                if (!ch.isActive()) {
                    return;
                }
                InputStream in = s.getInputStream();
                Thread.ofVirtual().name("openbukkit-local-relay").start(() -> write(s));
                byte[] buf = new byte[16384];
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    if (n > 0) {
                        ch.writeAndFlush(Unpooled.copiedBuffer(buf, 0, n));
                    }
                }
            } catch (IOException e) {
                // the server or the channel closed the connection
            } finally {
                out.add(END);
                ch.close();
            }
        }

        private void write(Socket s) {
            try {
                OutputStream o = s.getOutputStream();
                for (byte[] b = out.take(); b != END; b = out.take()) {
                    o.write(b);
                    if (out.isEmpty()) {
                        o.flush();
                    }
                }
            } catch (IOException e) {
                // closed
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                closeSocket();
            }
        }

        private void closeSocket() {
            Socket s = socket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException e) {
                    // already closed
                }
            }
        }
    }
}
