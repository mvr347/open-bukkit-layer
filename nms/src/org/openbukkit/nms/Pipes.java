// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.PacketFlow;

/**
 * What the tap reads of a pipeline for every packet, without Netty's own way: iterating a pipeline
 * or asking it for a name copies all its handlers into a map or walks it once per name.
 */
final class Pipes {
    private Pipes() {}

    private static final VarHandle NEXT, PREVIOUS, CHANNEL, PROTOCOL;
    /** {@code PacketEncoder.encode(ctx, packet, buf)}, which only the encoder's own write calls. */
    private static final MethodHandle ENCODE;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Class<?> context = Class.forName(
                    "io.netty.channel.AbstractChannelHandlerContext",
                    false,
                    ChannelHandlerContext.class.getClassLoader());
            MethodHandles.Lookup netty = MethodHandles.privateLookupIn(context, lookup);
            NEXT = netty.findVarHandle(context, "next", context);
            PREVIOUS = netty.findVarHandle(context, "prev", context);
            CHANNEL = MethodHandles.privateLookupIn(Connection.class, lookup)
                    .findVarHandle(Connection.class, "channel", Channel.class);
            PROTOCOL = MethodHandles.privateLookupIn(PacketEncoder.class, lookup)
                    .findVarHandle(PacketEncoder.class, "protocolInfo", ProtocolInfo.class);
            ENCODE = MethodHandles.privateLookupIn(PacketEncoder.class, lookup)
                    .findVirtual(
                            PacketEncoder.class,
                            "encode",
                            MethodType.methodType(
                                    void.class, ChannelHandlerContext.class, Object.class, ByteBuf.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The next handler towards the tail; null after the tail. */
    static ChannelHandlerContext next(ChannelHandlerContext ctx) {
        return (ChannelHandlerContext) NEXT.getVolatile(ctx);
    }

    /** The next handler towards the head; null before the head. */
    static ChannelHandlerContext previous(ChannelHandlerContext ctx) {
        return (ChannelHandlerContext) PREVIOUS.getVolatile(ctx);
    }

    /** The channel a connection holds, which a plugin may have replaced. */
    static Channel channel(Connection connection) {
        return (Channel) CHANNEL.get(connection);
    }

    /** Whether {@code encoder} is for the clientbound packets of the play state. */
    static boolean encodesPlay(PacketEncoder<?> encoder) {
        ProtocolInfo<?> info = (ProtocolInfo<?>) PROTOCOL.get(encoder);
        return info.id() == ConnectionProtocol.PLAY && info.flow() == PacketFlow.CLIENTBOUND;
    }

    /** What {@code encoder} makes of {@code packet}, into {@code out}. */
    static void encode(PacketEncoder<?> encoder, ChannelHandlerContext ctx, Object packet, ByteBuf out)
            throws Throwable {
        ENCODE.invokeExact((PacketEncoder) encoder, ctx, packet, out);
    }
}
