// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.AbstractChannel;
import io.netty.channel.AbstractServerChannel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandler;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandler;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.EventLoop;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.util.ReferenceCountUtil;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketBundleUnpacker;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.SkipPacketDecoderException;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.BundlerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.status.StatusProtocols;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

/**
 * The channel of one Soulshale connection while a plugin taps the network (PacketEvents and the
 * like): from the handshake on, with Mojang's pipeline (splitter, prepender, encoder, the
 * {@code Connection} as {@code packet_handler}) on its own {@link InlineLoop}. Soulshale's
 * packets pass the plugins' handlers synchronously ({@link #feed}): a serverbound body enters
 * after the splitter and ends in the collector named {@code decoder} (Soulshale has decoded and
 * handles it); a clientbound body enters below the encoder and ends in the collector after the
 * prepender, so it never reaches the head and is not sent twice. What plugins send while a
 * packet is fed (their handlers' answers to it) reaches the head and goes to Soulshale as the
 * player's packet, past the packet listeners. What they send at any other time (from the server
 * thread, a scheduler) Soulshale queues behind the packets queued so far and feeds through the
 * pipeline when it writes it ({@link Deferred}): as on a Netty loop, the handlers see the
 * connection's packets in the order the client gets them.
 *
 * <p>Handlers between {@code decoder} and {@code packet_handler} (serverbound) or between
 * {@code packet_handler} and {@code encoder} (clientbound) work on Mojang's packet objects on
 * Paper (ProtocolLib-style injectors, TAB, chat rewriters). While such a handler is in the
 * pipeline, a fed body is decoded with Mojang's codec and passes them as a packet: a serverbound
 * one from the decoder up to {@code packet_handler}, where what arrives is encoded again for
 * Soulshale; a clientbound one from the tail (as the connection writes it on Paper, past handlers
 * after {@code packet_handler} too) down through the encoder, so the bytes handlers below see what
 * became of it. Without such a handler the bodies pass as bytes only.
 */
public final class TapChannel extends AbstractChannel {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    static final String DECODER = "decoder";
    static final String COLLECTOR = "openbukkit_tap";
    static final String DEFERRED = "openbukkit_deferred";
    static final String SENDER = "openbukkit_sender";
    static final String PACKET_HANDLER = "packet_handler";
    /** Right above the encoder: marks the encoding of the fed clientbound packet. */
    static final String ENCODING = "openbukkit_encoding";
    /** Only the warning is per packet id. A later body may be readable. */
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    final long id;
    final InlineLoop loop = new InlineLoop();
    final TapConnection connection;
    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final SocketAddress remote;
    private final SocketAddress local;
    volatile UUID player;
    private ProtocolInfo<?> playServerbound;
    /** The connection's state ({@link Taps#HANDSHAKE} ... {@link Taps#PLAY}), as the last packet had it. */
    volatile int state = Taps.HANDSHAKE;
    /** The protocol version of the client's handshake; -1 before it (a connection tapped late). */
    volatile int clientProtocol = -1;
    /** The profile of the login, once the server accepted it. */
    volatile com.mojang.authlib.GameProfile profile;
    /** The name the client logs in with (its hello, lower case) while it is in the login. */
    volatile String loginName;
    /** Mojang's login listener of the connection while the client logs in, as on Paper. */
    private ServerLoginPacketListenerImpl login;
    /** A plugin gave the login its profile and Soulshale has it. */
    private boolean loginGiven;
    /** Paper's connection object while plugins configure the connection ({@link Configuration}). */
    volatile ConfigurationConnection configuration;

    volatile long lastPacket = System.nanoTime();
    /** Held while the state changes and while {@link Taps} asks whether the connection is open. */
    final Object stateLock = new Object();
    /**
     * From the end of the configuration ({@link Configuration#finish}) until a clientbound play
     * packet passes the handlers: a handler may hold the play packets until the player joined
     * (PacketEvents does on Paper) and write them later, outside a fed packet. They wait in
     * {@link #early} and go right before the next clientbound packet, in their place: sent at
     * once they would queue behind Soulshale's packets written since (the client would get the
     * world before its login).
     */
    volatile boolean gate;
    /**
     * A clientbound play packet was fed. Before the first one, the login, a handler holds none of
     * Soulshale's: what is written then is a plugin's own (TAB's teams from the join event, while the
     * network is behind) and goes behind the login, which waits for the connection already.
     */
    private boolean played;
    /** Frames written outside a fed packet while {@link #gate} is up (on the loop only). */
    private final ArrayList<byte[]> early = new ArrayList<>();
    /** Closed by Soulshale (the player left, the tap stopped): no kick back. */
    volatile boolean quiet;
    /** When {@link Taps} began to close it. */
    volatile long closingSince;
    /** Done once it closed and the plugins' handlers saw it ({@link Taps#closeQuietly}). */
    final CompletableFuture<Void> closed = new CompletableFuture<>();

    private volatile boolean open = true;
    private Object fed;
    /** The body the fed packet came as. */
    private byte[] fedBody;

    private boolean fedServerbound;
    /** The fed serverbound body goes up to {@code packet_handler} as a packet object. */
    private boolean objects;
    /** The packet object of the fed body, once it is one. */
    private Packet<?> fedPacket;
    /** The fed clientbound packet reached the encoder: the next frame at the collector is what became of it. */
    private boolean encoding;
    /** The {@code encoder} {@link #objectHandlers} found last, maybe removed since; on the loop only. */
    private ChannelHandlerContext encoder;
    /** Packets the handlers passed on before the fed serverbound packet itself (a translator's). */
    private boolean extraBefore;
    /**
     * Serverbound packets went to Soulshale's queue (a translator's own tick task, its answers
     * while a clientbound packet passed, a handler's replacement of a fed packet): Soulshale may
     * not have taken them yet, so the next fed packet goes behind them.
     */
    private boolean queued;

    /** A frame for the player, with or without the packet listeners. */
    private record Frame(byte[] body, boolean skipListeners) {}

    /**
     * What tasks other threads queued (a plugin's packets) sent while the network thread passed a
     * packet of the client: sent by that thread, it would overtake the packets sent before it.
     * On the loop only; it goes out behind them, before anything sent later.
     */
    private final ArrayList<Frame> late = new ArrayList<>();

    private volatile boolean hasLate;

    private byte[] captured;
    /** While a clientbound packet is fed: where the frames plugins send meanwhile go. */
    private Taps.Around around;

    TapChannel(Server parent, long id, String address) {
        super(parent);
        this.id = id;
        this.remote = address(address);
        this.local = parent.localAddress0();
        this.connection = new TapConnection(this);
    }

    /**
     * The connection is in {@code state} now: packets plugins send through Mojang's encoder are
     * encoded for it (configuration or play).
     */
    void enter(int state) {
        if (this.state == state) {
            return;
        }
        this.state = state;
        if (state == Taps.LOGIN) {
            loop.call(() -> {
                login();
                return null;
            });
        }
        loop.call(() -> {
            if (state == Taps.PLAY) {
                playServerbound = Nms.bindServerbound(this);
            }
            decoder();
            if (state == Taps.CONFIGURATION || state == Taps.PLAY) {
                encoder();
            }
            return null;
        });
    }

    /** The collector at {@code decoder} as Mojang's decoder of the connection's new state. */
    private void decoder() {
        ProtocolInfo<?> info = protocol(true);
        if (info != null && pipeline().get(DECODER) instanceof Inbound) {
            pipeline().replace(DECODER, DECODER, new Inbound(info));
        }
    }

    /**
     * Mojang's login listener as the connection's listener while the client logs in, as on
     * Paper: a plugin may give the login its profile there ({@code startClientVerification},
     * Floodgate for Bedrock players), which Soulshale then takes ({@link #loginGiven}).
     */
    private void login() {
        ServerLoginPacketListenerImpl l = Fields.allocate(ServerLoginPacketListenerImpl.class);
        Fields.set(l, ServerLoginPacketListenerImpl.class, "server", Nms.server());
        Fields.set(l, ServerLoginPacketListenerImpl.class, "connection", connection);
        Fields.set(connection, Connection.class, "packetListener", l);
        login = l;
    }

    /**
     * Whether a plugin's handler gave the login its profile while it took the client's hello:
     * Soulshale's login then uses that profile (no Mojang authentication), and the hello goes
     * on to Soulshale.
     */
    private boolean loginGiven(byte[] body) {
        if (state != Taps.LOGIN || login == null || loginGiven || Taps.packetId(body) != 0) {
            return false;
        }
        if (!(givenProfile(login) instanceof com.mojang.authlib.GameProfile p)) {
            return false;
        }
        com.google.gson.JsonArray properties = new com.google.gson.JsonArray();
        for (com.mojang.authlib.properties.Property property : p.properties().values()) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", property.name());
            o.addProperty("value", property.value());
            if (property.signature() != null) {
                o.addProperty("signature", property.signature());
            }
            properties.add(o);
        }
        loginGiven = Nms.host().loginProfile(id, p.id(), p.name(), properties.isEmpty() ? "" : properties.toString());
        if (!loginGiven) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "A plugin gave the login of " + p.name()
                                    + " its profile, but the server does not take it (proxy forwarding, or a server"
                                    + " too old)");
        }
        return loginGiven;
    }

    /** The profile a plugin gave the login ({@code startClientVerification}), or null. */
    static Object givenProfile(ServerLoginPacketListenerImpl login) {
        return Fields.get(login, ServerLoginPacketListenerImpl.class, "resolvedUserProfile");
    }

    /** Ends a login a plugin disconnected (Floodgate's kick) with Mojang's login disconnect. */
    private void loginDisconnect(net.minecraft.network.chat.Component reason) {
        ByteBuf buf = Unpooled.buffer();
        try {
            LoginProtocols.CLIENTBOUND.codec().encode(buf, new ClientboundLoginDisconnectPacket(reason));
            byte[] body = new byte[buf.readableBytes()];
            buf.readBytes(body);
            Nms.host().sendConnection(id, body);
        } finally {
            buf.release();
        }
    }

    /**
     * Mojang's encoder (and bundle unpacker) for the connection's state. Mojang's encoder and
     * unpacker give way to {@code outbound_config} after a packet that ends a state
     * (finish_configuration) until the server names the next protocol; Soulshale keeps the
     * state, so they come back at once.
     */
    private void encoder() {
        if (state != Taps.CONFIGURATION && state != Taps.PLAY) {
            return;
        }
        ChannelPipeline p = pipeline();
        String name =
                p.get("encoder") != null ? "encoder" : p.get("outbound_config") != null ? "outbound_config" : null;
        if (name == null) {
            return;
        }
        ProtocolInfo<?> info = state == Taps.PLAY ? Nms.clientbound() : ConfigurationProtocols.CLIENTBOUND;
        p.replace(name, "encoder", new PacketEncoder<>(info));
        BundlerInfo bundler = info.bundlerInfo();
        if (bundler != null && p.get("unbundler") == null) {
            p.addAfter(p.get(ENCODING) != null ? ENCODING : "encoder", "unbundler", new PacketBundleUnpacker(bundler));
        }
    }

    /** The pipeline as Mojang's server builds it, with the collectors in place of the decoding. */
    void configure() {
        ChannelPipeline pipeline = pipeline();
        Connection.configureSerialization(pipeline, PacketFlow.SERVERBOUND, false, null);
        // Soulshale feeds whole frames: no read demand to wait for.
        pipeline.remove(FlowControlHandler.class);
        pipeline.replace(DECODER, DECODER, new Inbound(protocol(true)));
        pipeline.addAfter("prepender", COLLECTOR, new Outbound());
        // Until the protocol is set the encoder is Mojang's outbound_config, replaced in place later.
        pipeline.addAfter(pipeline.get("encoder") != null ? "encoder" : "outbound_config", ENCODING, new Encoding());
        connection.configurePacketHandler(pipeline);
        pipeline.addLast(DEFERRED, new Deferred());
        pipeline.addFirst(SENDER, new Sender());
        // As Paper's channel initializer ends: ViaVersion adds its handlers here.
        ChannelInitializeListenerHolder.callListeners(this);
    }

    /**
     * One of Soulshale's packet bodies through the plugins' handlers, on the calling thread.
     *
     * @return null when they left it as it is, {@link Taps#CANCEL} when they dropped it, else
     *     the body they made of it
     */
    byte[] feed(boolean serverbound, byte[] body, Taps.Around around) {
        if (!serverbound) {
            return loop.call(() -> pass(false, body, around));
        }
        try {
            return loop.receive(() -> pass(true, body, around));
        } finally {
            if (hasLate) {
                InlineLoop.onThreads(() -> loop.call(() -> {
                    sendLate();
                    return null;
                }));
            }
        }
    }

    private byte[] pass(boolean serverbound, byte[] body, Taps.Around around) {
        lastPacket = System.nanoTime();
        if (!isActive()) {
            return null;
        }
        if (!serverbound) {
            played |= state == Taps.PLAY;
            if (!early.isEmpty()) {
                sendEarly(around);
            }
        }
        boolean packets = objectHandlers(serverbound);
        Packet<?> packet = packets && !serverbound ? decode(false, body) : null;
        // An object handler was found above the encoder, so that one is there.
        ChannelHandlerContext encoder = this.encoder;
        ChannelHandlerContext start =
                packet != null ? encoder : pipeline().context(serverbound ? "splitter" : "encoder");
        if (start == null && !serverbound) {
            start = pipeline().context("outbound_config");
        }
        if (start == null) {
            return null;
        }
        boolean behind = serverbound && queued;
        if (serverbound) {
            queued = false;
        }
        ByteBuf buf = packet != null ? null : Unpooled.buffer(body.length).writeBytes(body);
        fed = packet != null ? packet : buf;
        fedBody = body;
        fedServerbound = serverbound;
        objects = serverbound && packets;
        fedPacket = packet;
        encoding = false;
        extraBefore = false;
        captured = null;
        this.around = around;
        try {
            if (serverbound) {
                start.fireChannelRead(buf);
            } else if (packet != null) {
                // From the tail, as Connection.send writes on Paper: through the channel the
                // connection holds, which a plugin may have wrapped (ProtocolLib's proxy calls
                // its outbound packet listeners there, then writes to this channel).
                io.netty.channel.Channel held = Pipes.channel(connection);
                if (held != null && held != this) {
                    held.write(packet, newPromise());
                } else {
                    pipeline().write(packet, newPromise());
                }
                // Mojang's encoder leaves the pipeline when it gives way.
                if (encoder.isRemoved() && pipeline().get("outbound_config") != null) {
                    encoder();
                }
            } else {
                start.write(buf, newPromise());
            }
            byte[] out = captured;
            // A handler that drops a packet may also pass it on emptied (PacketEvents does
            // for serverbound ones); Mojang's decoder skips empty frames, so it is dropped.
            if (out == null || out.length == 0) {
                return serverbound && loginGiven(body) ? null : Taps.CANCEL;
            }
            if (!serverbound) {
                gate = false;
            }
            if ((extraBefore || behind) && Nms.host().receiveConnection(id, out)) {
                // Behind the packets that came before it (ViaBackwards ends the client's
                // previous tick before a movement, or from its tick task).
                return Taps.CANCEL;
            }
            return out == body || Arrays.equals(out, body) ? null : out;
        } finally {
            fed = null;
            fedBody = null;
            objects = false;
            fedPacket = null;
            encoding = false;
            captured = null;
            this.around = null;
        }
    }

    /** A frame outside the fed packet to the player, in order with those sent before it. */
    private void sendPacket(UUID p, byte[] body, boolean skipListeners) {
        if (fed == null && loop.receiving()) {
            late.add(new Frame(body, skipListeners));
            hasLate = true;
            return;
        }
        sendLate();
        Nms.host().sendPacket(p, body, skipListeners);
    }

    private void sendLate() {
        if (late.isEmpty() || loop.receiving()) {
            return;
        }
        UUID p = player;
        if (p != null) {
            for (Frame frame : late) {
                Nms.host().sendPacket(p, frame.body(), frame.skipListeners());
            }
        }
        late.clear();
        hasLate = false;
    }

    /**
     * Whether a plugin's handler works on packet objects in this direction: an inbound handler
     * between {@code decoder} and {@code packet_handler}, or an outbound one (not Mojang's) above
     * {@code encoder}.
     */
    private boolean objectHandlers(boolean serverbound) {
        if (!serverbound && state != Taps.CONFIGURATION && state != Taps.PLAY) {
            // The encoder only writes configuration and play packets.
            return false;
        }
        if (!serverbound && encoder != null && !encoder.isRemoved()) {
            // From the tail: a plugin's handler is mostly the first or second there.
            boolean found = false;
            for (ChannelHandlerContext ctx = pipeline().lastContext();
                    ctx != null && ctx != encoder && !found;
                    ctx = Pipes.previous(ctx)) {
                found = ctx.handler() instanceof ChannelOutboundHandler && !mojangOutbound(ctx.name());
            }
            if (!encoder.isRemoved()) {
                return found;
            }
        }
        boolean between = false;
        for (ChannelHandlerContext ctx = pipeline().firstContext(), next; ctx != null; ctx = next) {
            next = Pipes.next(ctx);
            if (next == null) {
                // the tail
                return false;
            }
            String name = ctx.name();
            if (serverbound && name.equals(PACKET_HANDLER)) {
                return false;
            }
            if (name.equals(serverbound ? DECODER : "encoder")) {
                between = true;
                if (!serverbound) {
                    encoder = ctx;
                }
            } else if (between
                    && (serverbound
                            ? ctx.handler() instanceof ChannelInboundHandler
                            : ctx.handler() instanceof ChannelOutboundHandler && !mojangOutbound(name))) {
                return true;
            }
        }
        return false;
    }

    /** Mojang's and the tap's outbound handlers between the encoder and {@code packet_handler}. */
    private static boolean mojangOutbound(String name) {
        return name.equals("unbundler") || name.equals("hackfix") || name.equals(ENCODING) || name.equals(DEFERRED);
    }

    /** Mojang's codec of the connection's state in one direction; null where the tap has none. */
    private ProtocolInfo<?> protocol(boolean serverbound) {
        return switch (state) {
            case Taps.HANDSHAKE -> serverbound ? HandshakeProtocols.SERVERBOUND : null;
            case Taps.STATUS -> serverbound ? StatusProtocols.SERVERBOUND : null;
            case Taps.LOGIN -> serverbound ? LoginProtocols.SERVERBOUND : null;
            case Taps.CONFIGURATION ->
                serverbound ? ConfigurationProtocols.SERVERBOUND : ConfigurationProtocols.CLIENTBOUND;
            case Taps.PLAY -> serverbound ? playServerbound : Nms.clientbound();
            default -> null;
        };
    }

    /** A body as Mojang's packet; null when the codec cannot read it whole (it passes as bytes). */
    private Packet<?> decode(boolean serverbound, byte[] body) {
        ProtocolInfo<?> info = protocol(serverbound);
        if (info == null || body.length == 0) {
            return null;
        }
        ByteBuf buf = Unpooled.wrappedBuffer(body);
        String why = "bytes left over";
        try {
            Packet<?> packet =
                    state == Taps.HANDSHAKE ? handshake(buf) : info.codec().decode(buf);
            if (!buf.isReadable()) {
                return packet;
            }
        } catch (SkipPacketDecoderException e) {
            return null;
        } catch (RuntimeException e) {
            why = e.toString();
        }
        if (state == Taps.LOGIN && clientProtocol != -1 && clientProtocol != SharedConstants.getProtocolVersion()) {
            // A client of an older version that Soulshale translates logs in in its own form:
            // what this version's codec cannot read (the RSA key answer before 26.4) passes as
            // bytes without a warning.
            return null;
        }
        int id = Taps.packetId(body);
        String key =
                state + (serverbound ? "/serverbound/" : "/clientbound/") + (id >= 0 && id <= 255 ? id : "unknown");
        if (WARNED.add(key)) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "Plugin handlers that work on packet objects do not see packet " + key
                                    + ", Mojang's codec cannot read it: " + why);
        }
        return null;
    }

    /**
     * The handshake read as Paper reads it: the host name may be longer than Mojang's 255
     * characters (a proxy's or Floodgate's data in it).
     */
    private static ClientIntentionPacket handshake(ByteBuf buf) {
        FriendlyByteBuf b = new FriendlyByteBuf(buf);
        if (b.readVarInt() != 0) {
            throw new IllegalArgumentException("not a handshake");
        }
        int protocol = b.readVarInt();
        String host = b.readUtf(Short.MAX_VALUE);
        int port = b.readUnsignedShort();
        int intent = b.readVarInt();
        return new ClientIntentionPacket(
                protocol,
                host,
                port,
                switch (intent) {
                    case 1 -> ClientIntent.STATUS;
                    case 2 -> ClientIntent.LOGIN;
                    case 3 -> ClientIntent.TRANSFER;
                    default -> throw new IllegalArgumentException("unknown intent " + intent);
                });
    }

    /** A serverbound packet as Soulshale's body; null when Mojang's codec cannot write it. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private byte[] encode(Packet<?> packet) {
        ProtocolInfo<?> info = protocol(true);
        if (info == null) {
            return null;
        }
        ByteBuf buf = Unpooled.buffer();
        try {
            ((StreamCodec) info.codec()).encode(buf, packet);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } catch (RuntimeException e) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "A plugin's serverbound packet " + packet.getClass().getSimpleName()
                                    + " cannot be encoded, it is dropped: " + e);
            return null;
        } finally {
            buf.release();
        }
    }

    /**
     * A serverbound packet object reached {@code packet_handler}: the fed one (or what a handler
     * made of it in place) is Soulshale's body now; any other goes to Soulshale after it.
     */
    void arrived(Packet<?> packet) {
        if (fed != null && fedServerbound && fedPacket == packet && captured == null) {
            byte[] out = encode(packet);
            captured = out != null ? out : new byte[0];
            return;
        }
        byte[] body = encode(packet);
        if (body != null && body.length > 0 && Nms.host().receiveConnection(id, body)) {
            if (packet instanceof ClientIntentionPacket intention && state == Taps.HANDSHAKE) {
                // A handshake a plugin held (Floodgate reads its data first): the client's next
                // packets are login (or status) packets already.
                enter(intention.intention() == ClientIntent.STATUS ? Taps.STATUS : Taps.LOGIN);
            }
            queued = true;
            if (fed != null && fedServerbound && captured == null) {
                extraBefore = true;
            }
        }
    }

    /** The frames held since the configuration ended, right before the clientbound packet being fed. */
    private void sendEarly(Taps.Around before) {
        UUID p = player;
        EntityIds.check();
        for (byte[] body : early) {
            if (before != null && before.insert(false, body)) {
                continue;
            }
            if (p != null) {
                Nms.host().sendPacket(p, body, true);
            }
        }
        early.clear();
    }

    /**
     * Takes the fed packet when it arrives at a collector; false for any other message. A handler
     * that translates packets (ViaVersion's decoder and encoder) releases the fed buffer and
     * passes a new one on: the first buffer that arrives after that is what became of it.
     */
    private boolean capture(Object msg, boolean serverbound) {
        if (!serverbound && encoding && msg instanceof ByteBuf frame && captured == null) {
            encoding = false;
            byte[] out = new byte[frame.readableBytes()];
            frame.getBytes(frame.readerIndex(), out);
            captured = out;
            ReferenceCountUtil.release(frame);
            return true;
        }
        if (!(msg instanceof ByteBuf buf)
                || !(fed instanceof ByteBuf original)
                || captured != null
                || serverbound != fedServerbound
                || (msg != original && original.refCnt() != 0)) {
            return false;
        }
        byte[] out = new byte[buf.readableBytes()];
        buf.getBytes(buf.readerIndex(), out);
        captured = out;
        ReferenceCountUtil.release(buf);
        return true;
    }

    /**
     * Where serverbound packets end: Soulshale decodes and handles them. It is Mojang's decoder
     * of the connection's state as far as plugins look ({@link #decoder}): ProtocolLib finds the
     * inbound protocol in the {@code PacketDecoder} of the pipeline and passes the packets of a
     * protocol it does not know to the server unseen, so its listeners could not cancel them.
     */
    public final class Inbound extends PacketDecoder<PacketListener> implements ChannelOutboundHandler {
        @SuppressWarnings("unchecked")
        Inbound(ProtocolInfo<?> info) {
            super((ProtocolInfo<PacketListener>) info);
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, java.util.List<Object> out) {
            // Never called: channelRead takes every message.
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {
            ctx.fireChannelReadComplete();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            ctx.fireChannelInactive();
        }

        @Override
        public void bind(ChannelHandlerContext ctx, SocketAddress address, ChannelPromise promise) {
            ctx.bind(address, promise);
        }

        @Override
        public void connect(
                ChannelHandlerContext ctx, SocketAddress remote, SocketAddress local, ChannelPromise promise) {
            ctx.connect(remote, local, promise);
        }

        @Override
        public void disconnect(ChannelHandlerContext ctx, ChannelPromise promise) {
            ctx.disconnect(promise);
        }

        @Override
        public void close(ChannelHandlerContext ctx, ChannelPromise promise) {
            ctx.close(promise);
        }

        @Override
        public void deregister(ChannelHandlerContext ctx, ChannelPromise promise) {
            ctx.deregister(promise);
        }

        @Override
        public void read(ChannelHandlerContext ctx) {
            ctx.read();
        }

        @Override
        public void flush(ChannelHandlerContext ctx) {
            ctx.flush();
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (capture(msg, true)) {
                Packet<?> packet = objects ? TapChannel.this.decode(true, captured) : null;
                if (packet != null) {
                    // The handlers above work on packet objects: what reaches packet_handler counts.
                    captured = null;
                    fedPacket = packet;
                    ctx.fireChannelRead(packet);
                }
            } else {
                if (msg instanceof ByteBuf buf) {
                    // More than the fed packet (a translator's extra packets, its answers in the
                    // client's place while a clientbound packet passes, a plugin's own): Soulshale
                    // handles them after it.
                    if (buf.isReadable()) {
                        byte[] body = new byte[buf.readableBytes()];
                        buf.getBytes(buf.readerIndex(), body);
                        Packet<?> packet = objectHandlers(true) ? TapChannel.this.decode(true, body) : null;
                        if (packet != null) {
                            // Up through the handlers that work on packet objects first.
                            ctx.fireChannelRead(packet);
                            if (loginGiven(body)) {
                                Nms.host().receiveConnection(id, body);
                            }
                        } else if (Nms.host().receiveConnection(id, body)) {
                            // Soulshale may not have taken it when the next fed packet comes
                            // back (PacketEvents' replacement of a dropped movement): that one
                            // goes behind it.
                            queued = true;
                            if (fed != null && fedServerbound && captured == null) {
                                extraBefore = true;
                            }
                        }
                    }
                    ReferenceCountUtil.release(msg);
                } else if (msg instanceof Packet<?>) {
                    ReferenceCountUtil.release(msg);
                } else {
                    ctx.fireChannelRead(msg);
                }
            }
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof UnconfiguredPipelineHandler.InboundConfigurationTask) {
                // Soulshale keeps the protocol state; there is no Mojang decoder to swap.
                promise.setSuccess();
            } else {
                ctx.write(msg, promise);
            }
        }
    }

    /**
     * Where a packet a plugin writes to the channel starts. Outside a fed packet its body goes
     * to Soulshale with the packet listeners: the tap feeds it through the handlers when the
     * connection writes it, after the packets queued before it. Passing the handlers at once
     * would show it to them before those packets while the client gets it after them (an
     * anti-cheat's transaction would count as sent before a teleport it follows).
     */
    private final class Deferred extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            UUID p = player;
            if (fed == null && p != null && state == Taps.PLAY && msg instanceof ByteBuf buf) {
                byte[] body = new byte[buf.readableBytes()];
                buf.getBytes(buf.readerIndex(), body);
                ReferenceCountUtil.release(buf);
                if (body.length > 0) {
                    EntityIds.check();
                    sendPacket(p, body, false);
                }
                promise.trySuccess();
                return;
            }
            ctx.write(msg, promise);
        }
    }

    /**
     * Right above the encoder: when the fed clientbound packet (or the packet object a handler
     * changed in place) is encoded, the frame that arrives at the collector next is what became
     * of it. A packet a handler wrote in its place or next to it goes around it, in order. With no
     * handler between Mojang's encoder and the collector the packet is encoded here ({@link #encoded}).
     */
    private final class Encoding extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg == fedPacket && fedPacket != null && !fedServerbound) {
                if (captured == null && encoded(ctx, fedPacket)) {
                    promise.trySuccess();
                    return;
                }
                encoding = true;
            } else if (msg instanceof ClientboundTabListPacket list) {
                ByteBuf body = plainTabList(ctx, list);
                if (body != null) {
                    ctx.write(body, promise);
                    return;
                }
            }
            ctx.write(msg, promise);
        }
    }

    /** The packet id of a tab list's header and footer; null until one was sent. */
    private static volatile byte[] tabListId;

    /**
     * The body Mojang's encoder below {@code ctx} makes of a header and footer a plugin sends, which
     * passes that encoder as it is; null when the encoder has to do it ({@link PlainTexts}).
     */
    private static ByteBuf plainTabList(ChannelHandlerContext ctx, ClientboundTabListPacket packet) {
        ChannelHandlerContext below = Pipes.previous(ctx);
        if (below.handler().getClass() == PacketBundleUnpacker.class) {
            below = Pipes.previous(below);
        }
        if (!(below.handler() instanceof PacketEncoder<?> encoder)
                || encoder.getClass() != PacketEncoder.class
                || !Pipes.encodesPlay(encoder)) {
            return null;
        }
        byte[] id = tabListId;
        if (id == null) {
            // Its two empty texts are an NBT string without letters, three bytes each.
            byte[] sample = Nms.encode(new ClientboundTabListPacket(Component.empty(), Component.empty()));
            if (sample == null) {
                return null;
            }
            tabListId = id = Arrays.copyOf(sample, sample.length - 6);
        }
        Tag header = PlainTexts.tag(packet.header());
        Tag footer = header == null ? null : PlainTexts.tag(packet.footer());
        if (footer == null) {
            return null;
        }
        ByteBuf body = ctx.alloc().ioBuffer();
        try {
            body.writeBytes(id);
            FriendlyByteBuf.writeNbt(body, header);
            FriendlyByteBuf.writeNbt(body, footer);
            return body;
        } catch (RuntimeException e) {
            // Mojang's encoder fails on it, too, and says so.
            body.release();
            return null;
        }
    }

    /** The buffer a network thread encodes into again and again ({@link #encoded}); larger ones are not kept. */
    private static final ThreadLocal<ByteBuf[]> ENCODED = ThreadLocal.withInitial(() -> new ByteBuf[1]);

    private static final int ENCODED_MAX = 64 << 10;

    /**
     * Encodes the fed clientbound packet as Mojang's encoder below {@code ctx} does and keeps the body
     * for {@link #feed}, without the pipeline's buffers and promises; false when a handler between that
     * encoder and the collector has to see the bytes (or the encoder is not Mojang's own).
     */
    private boolean encoded(ChannelHandlerContext ctx, Packet<?> packet) {
        ChannelHandlerContext below = Pipes.previous(ctx);
        if (below.handler().getClass() == PacketBundleUnpacker.class
                && !(packet instanceof BundlePacket)
                && !packet.isTerminal()) {
            // It passes such a packet on as it is.
            below = Pipes.previous(below);
        }
        if (!(below.handler() instanceof PacketEncoder<?> encoder)
                || encoder.getClass() != PacketEncoder.class
                || !(Pipes.previous(below).handler() instanceof Outbound)) {
            return false;
        }
        byte[] body = fedBody;
        ByteBuf[] kept = ENCODED.get();
        ByteBuf buf = kept[0];
        // Taken while in use, should encoding a packet encode another one.
        kept[0] = null;
        buf = buf == null ? Unpooled.buffer(Math.max(body.length + 16, 1024)) : buf.clear();
        try {
            Pipes.encode(encoder, below, packet, buf);
            int length = buf.readableBytes();
            int from = buf.arrayOffset() + buf.readerIndex();
            captured = Arrays.equals(buf.array(), from, from + length, body, 0, body.length)
                    ? body
                    : Arrays.copyOfRange(buf.array(), from, from + length);
        } catch (Throwable e) {
            encoding = true;
            throw e instanceof EncoderException known ? known : new EncoderException(e);
        } finally {
            if (buf.refCnt() == 1 && buf.capacity() <= ENCODED_MAX) {
                kept[0] = buf;
            } else {
                buf.release();
            }
            ReferenceCountUtil.release(packet);
        }
        return true;
    }

    /**
     * Next to the head: a frame a plugin sends goes to Soulshale when it is written, not when the
     * channel is flushed (a handler that writes without a flush while a clientbound packet is fed
     * still gets its frame around that packet).
     */
    private final class Sender extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof ByteBuf frame) {
                try {
                    if (frame.isReadable()) {
                        send(frame);
                    }
                } finally {
                    ReferenceCountUtil.release(frame);
                }
                promise.trySuccess();
            } else {
                ctx.write(msg, promise);
            }
        }
    }

    /** Where Soulshale's clientbound packets end after the plugins' handlers. */
    private final class Outbound extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (capture(msg, false)) {
                promise.trySuccess();
            } else {
                ctx.write(msg, promise);
            }
        }
    }

    /** The connection of a tapped channel; a player mirror takes it over at join. */
    public static final class TapConnection extends Connection {
        final TapChannel channel;

        TapConnection(TapChannel channel) {
            super(PacketFlow.SERVERBOUND);
            this.channel = channel;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Packet<?> packet) {
            // Soulshale handles the packets: what plugins' handlers passed on goes back to it.
            channel.arrived(packet);
        }

        @Override
        public void disconnect(DisconnectionDetails details) {
            UUID p = channel.player;
            if (p != null && !channel.quiet) {
                channel.quiet = true;
                Nms.host().kick(p, Values.toJson(details.reason()));
            } else if (p == null && channel.state == Taps.LOGIN && !channel.quiet) {
                channel.quiet = true;
                channel.loginDisconnect(details.reason());
            }
        }
    }

    @Override
    protected void doWrite(ChannelOutboundBuffer in) {
        for (Object msg = in.current(); msg != null; msg = in.current()) {
            if (msg instanceof ByteBuf frame && frame.isReadable()) {
                send(frame);
            }
            in.remove();
        }
    }

    /** A frame a plugin sent ({@code VarInt} length, packet id, fields) to Soulshale without its length. */
    private void send(ByteBuf frame) {
        int i = frame.readerIndex();
        while (i < frame.writerIndex() && (frame.getByte(i) & 0x80) != 0) {
            i++;
        }
        i++;
        if (i >= frame.writerIndex()) {
            return;
        }
        byte[] body = new byte[frame.writerIndex() - i];
        frame.getBytes(i, body);
        UUID p = player;
        if (p == null || state != Taps.PLAY) {
            // Before the player is in play (a translator answering in the server's place, a
            // configuration task): to the connection, after the packet that passes.
            Nms.host().sendConnection(id, body);
            return;
        }
        if (gate && played && fed == null) {
            early.add(body);
            return;
        }
        EntityIds.check();
        // Sent while a clientbound packet passes (an anti-cheat's transaction around an entity
        // move): right before it if it has not reached the collector yet, else right after.
        Taps.Around a = around;
        if (a != null && a.insert(captured != null, body)) {
            return;
        }
        sendPacket(p, body, true);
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

    static SocketAddress address(String text) {
        if (text != null) {
            int colon = text.lastIndexOf(':');
            if (colon > 0) {
                String host = text.substring(0, colon);
                if (host.startsWith("[") && host.endsWith("]")) {
                    host = host.substring(1, host.length() - 1);
                }
                try {
                    return new InetSocketAddress(
                            InetAddress.ofLiteral(host), Integer.parseInt(text.substring(colon + 1)));
                } catch (IllegalArgumentException e) {
                    // a virtual connection's own text
                }
            }
        }
        return new InetSocketAddress(InetAddress.ofLiteral("0.0.0.0"), 0);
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
        open = false;
    }

    @Override
    protected void doClose() {
        open = false;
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

    /**
     * The shadow server's listening channel ({@code ServerConnectionListener.channels}): plugins
     * add their handlers to it, and every new Soulshale connection arrives on it as a child
     * channel ({@code channelRead}), as on a Netty server.
     */
    public static final class Server extends AbstractServerChannel {
        final InlineLoop loop = new InlineLoop();
        private final ChannelConfig config = new DefaultChannelConfig(this);
        private volatile boolean open = true;

        @Override
        protected boolean isCompatible(EventLoop eventLoop) {
            return eventLoop == loop;
        }

        /**
         * The game port as Paper's listening channel is bound to ({@code server-ip}, else the
         * wildcard address): plugins compare their channels' local port with the server's port
         * before they serve them (resource pack servers on the game port).
         */
        @Override
        protected SocketAddress localAddress0() {
            InetAddress address = InetAddress.ofLiteral("0.0.0.0");
            int port;
            try {
                port = org.bukkit.Bukkit.getPort();
                String ip = org.bukkit.Bukkit.getIp();
                if (ip != null && !ip.isBlank()) {
                    address = InetAddress.ofLiteral(ip.trim());
                }
            } catch (IllegalArgumentException e) {
                // a host name: the wildcard address
                port = org.bukkit.Bukkit.getPort();
            } catch (RuntimeException e) {
                // before the server runs
                port = 0;
            }
            return new InetSocketAddress(address, port);
        }

        /** Not cached: the port is known only once the server runs. */
        @Override
        public SocketAddress localAddress() {
            return localAddress0();
        }

        @Override
        protected void doBind(SocketAddress localAddress) {}

        @Override
        protected void doClose() {
            open = false;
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
    }
}
