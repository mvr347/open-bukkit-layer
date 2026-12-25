// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.network.StatusClient;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.util.CachedServerIcon;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Bukkit events that Paper fires from its network code, built here on the server's packet
 * interface: {@link PlayerCommandSendEvent} from the command tree a player is sent, and the
 * server list ping ({@link PaperServerListPingEvent}) from the status response. A packet
 * listener is only installed when a plugin jar refers to one of these events.
 */
public final class ServerPackets {
    private ServerPackets() {}

    /** Paper's {@code PlayerCodeOfConductSendEvent} (internal name). */
    private static final String CONDUCT =
            "io/papermc/paper/event/connection/configuration/PlayerCodeOfConductSendEvent";

    /** Paper's {@code PlayerConnectionReconfigureEvent} (internal name). */
    private static final String RECONFIGURE =
            "io/papermc/paper/event/connection/configuration/PlayerConnectionReconfigureEvent";

    /** Paper's {@code AsyncPlayerSendCommandsEvent} (internal name). */
    private static final String SEND_COMMANDS = "com/destroystokyo/paper/event/brigadier/AsyncPlayerSendCommandsEvent";

    /** Event classes (internal names) whose packets the layer listens to. */
    static final Set<String> CLASSES = Set.of(
            "org/bukkit/event/player/PlayerCommandSendEvent",
            SEND_COMMANDS,
            "org/bukkit/event/server/ServerListPingEvent",
            CONDUCT,
            RECONFIGURE,
            ConfigurePhase.EVENT,
            ClientEvents.VALIDATE,
            "com/destroystokyo/paper/event/server/PaperServerListPingEvent",
            "com/destroystokyo/paper/event/server/AsyncTabCompleteEvent");

    interface Handler {
        /** A replacement body, {@link #CANCEL}, or null to leave the packet as it is. */
        byte[] handle(long connection, UUID player, String address, byte[] body) throws Exception;
    }

    static final byte[] CANCEL = new byte[0];
    private static final List<Handler> HANDLERS = new ArrayList<>();
    /** The packet id each of {@link #HANDLERS} listens to. */
    private static final List<Integer> IDS = new ArrayList<>();
    /** The linked {@code PacketOut.set} (also used by the tap on network threads). */
    private record SetBody(long address, MethodHandle handle) {}

    private static volatile SetBody setBody;

    /** The handshake of a connection that asked for the status. */
    private record Hello(int protocol, String host, int port, String address) {}

    private static final Map<Long, Hello> HELLOS = new ConcurrentHashMap<>();
    private static final int MAX_HELLOS = 4096;

    /** Installs the packet listeners for the event classes the plugin jars refer to. */
    static void install(Set<String> referred) {
        if (referred.contains("org/bukkit/event/player/PlayerCommandSendEvent") || referred.contains(SEND_COMMANDS)) {
            listen(
                    SoulNetwork.PACKET_STATE_PLAY,
                    SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                    "minecraft:commands",
                    ServerPackets::commands);
        }
        if (referred.contains(CONDUCT)) {
            listen(
                    SoulNetwork.PACKET_STATE_CONFIGURATION,
                    SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                    "minecraft:code_of_conduct",
                    ServerPackets::conduct);
        }
        if (referred.contains(RECONFIGURE)) {
            listen(
                    SoulNetwork.PACKET_STATE_PLAY,
                    SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                    "minecraft:configuration_acknowledged",
                    ServerPackets::reconfigured);
            reconfigureListened = true;
        }
        ConfigurePhase.install(referred);
        if (referred.contains(ClientEvents.VALIDATE)) {
            listen(
                    SoulNetwork.PACKET_STATE_CONFIGURATION,
                    SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                    "minecraft:finish_configuration",
                    ClientEvents::configured,
                    false);
        }
        if (referred.contains("com/destroystokyo/paper/event/server/AsyncTabCompleteEvent")) {
            TabCompletes.subscribe();
        }
        if ((referred.contains("org/bukkit/event/server/ServerListPingEvent")
                        || referred.contains("com/destroystokyo/paper/event/server/PaperServerListPingEvent"))
                // The server's own ping event where it has one, else the status packets.
                && !(ServerPing.supported() && ServerPing.subscribe())) {
            listen(
                    SoulNetwork.PACKET_STATE_HANDSHAKE,
                    SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                    "minecraft:intention",
                    ServerPackets::hello);
            listen(
                    SoulNetwork.PACKET_STATE_STATUS,
                    SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                    "minecraft:status_response",
                    ServerPackets::status);
        }
    }

    static void listen(int state, int direction, String name, Handler handler) {
        listen(state, direction, name, handler, false);
    }

    /**
     * Listens to a packet; {@code concurrent}: the handler runs on the network threads without
     * the layer's lock and without a callback context (it must be thread-safe and must not wait).
     * Whether the server took the listener.
     */
    static boolean listen(int state, int direction, String name, Handler handler, boolean concurrent) {
        int id = packetId(state, direction, name);
        if (id < 0) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "The server has no packet " + name + "; its Bukkit event is not delivered");
            return false;
        }
        var s = Native.scratch();
        HANDLERS.add(handler);
        IDS.add(id);
        MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.direction, direction);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, state);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, id);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.PRIORITY_NORMAL);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.flags, concurrent ? SoulNetwork.PACKET_LISTEN_CONCURRENT : 0);
        spec.set(
                ADDRESS,
                SoulNetwork.PacketSpec.run,
                Native.upcall(ServerPackets.class, concurrent ? "runConcurrent" : "run", SoulNetwork.Fn.PacketFn));
        spec.set(ADDRESS, SoulNetwork.PacketSpec.drop, MemorySegment.NULL);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.user, MemorySegment.ofAddress(HANDLERS.size()));
        int status = SoulNetwork.subscribe(Native.plugin, spec, s.alloc(8));
        if (status != SoulCore.STATUS_OK) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not listen to " + name + " (status " + status + ")");
            return false;
        }
        return true;
    }

    /** A packet's id, -1 where the server has none of that name. */
    private static int packetId(int state, int direction, String name) {
        var s = Native.scratch();
        MemorySegment idOut = s.alloc(4);
        return SoulNetwork.packet_id(Native.plugin, state, direction, s.str(name), idOut) == SoulCore.STATUS_OK
                ? idOut.get(JAVA_INT, 0)
                : -1;
    }

    @SuppressWarnings("unused")
    private static int run(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            dispatch(user, event);
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    /** A concurrent listener's call: no context, the layer's epoch left alone (other threads run). */
    @SuppressWarnings("unused")
    private static int runConcurrent(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        dispatch(user, event);
        return SoulCore.STATUS_OK;
    }

    private static void dispatch(MemorySegment user, MemorySegment event) {
        try {
            int index = (int) user.address() - 1;
            if (index < 0 || index >= HANDLERS.size()) {
                return;
            }
            MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
            // A listener before may have replaced the body by another packet.
            if (ev.get(JAVA_INT, SoulNetwork.PacketEvent.cancelled) != 0
                    || ev.get(JAVA_INT, SoulNetwork.PacketEvent.id) != IDS.get(index)) {
                return;
            }
            long len = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.body + SoulCore.Bytes.len);
            byte[] body = ev.get(ADDRESS, SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr)
                    .reinterpret(len)
                    .toArray(JAVA_BYTE);
            UUID player = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
            long connection = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.connection);
            String address = Native.string(ev.asSlice(SoulNetwork.PacketEvent.address, SoulCore.Str.SIZE));
            byte[] out = HANDLERS.get(index).handle(connection, player, address, body);
            if (out == CANCEL) {
                ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, 1);
            } else if (out != null) {
                replace(ev, out);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A Bukkit network event failed", t);
        }
    }

    static void replace(MemorySegment ev, byte[] body) throws Throwable {
        MemorySegment out = ev.get(ADDRESS, SoulNetwork.PacketEvent.out).reinterpret(SoulNetwork.PacketOut.SIZE);
        long fn = out.get(ADDRESS, SoulNetwork.PacketOut.set).address();
        SetBody cached = setBody;
        if (cached == null || cached.address != fn) {
            cached = new SetBody(
                    fn, Native.LINKER.downcallHandle(MemorySegment.ofAddress(fn), SoulNetwork.Fn.PacketSetFn));
            setBody = cached;
        }
        MethodHandle set = cached.handle;
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        int status = (int) set.invokeExact(out.get(ADDRESS, SoulNetwork.PacketOut.state), bytes);
        if (status != SoulCore.STATUS_OK) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "The server refused a changed packet (status " + status + ")");
        }
    }

    private static volatile SetBody insertBody;

    /**
     * Sends {@code body} right before or after the packet of {@code ev} ({@code PacketOut.insert});
     * false where the server cannot (not a clientbound play packet).
     */
    static boolean insert(MemorySegment ev, boolean after, byte[] body) {
        MemorySegment out = ev.get(ADDRESS, SoulNetwork.PacketEvent.out).reinterpret(SoulNetwork.PacketOut.SIZE);
        long fn = out.get(ADDRESS, SoulNetwork.PacketOut.insert).address();
        if (fn == 0) {
            return false;
        }
        SetBody cached = insertBody;
        if (cached == null || cached.address != fn) {
            cached = new SetBody(
                    fn, Native.LINKER.downcallHandle(MemorySegment.ofAddress(fn), SoulNetwork.Fn.PacketInsertFn));
            insertBody = cached;
        }
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        try {
            return (int) cached.handle.invokeExact(
                            out.get(ADDRESS, SoulNetwork.PacketOut.state),
                            after ? SoulNetwork.PACKET_PLACE_AFTER : SoulNetwork.PACKET_PLACE_BEFORE,
                            bytes)
                    == SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return false;
        }
    }

    // ----- PlayerCodeOfConductSendEvent

    /** Paper's {@code PlayerCodeOfConductSendEvent}: plugins may change the code of conduct a configuring player is sent. */
    private static byte[] conduct(long connection, UUID uuid, String address, byte[] body) {
        Reader r = new Reader(body);
        int packetId = r.varInt();
        String text = r.string(1 << 18);
        VPlayer p = Layer.server.joining(uuid);
        var profile = VProfile.create(uuid, p == null ? null : p.getName());
        InetSocketAddress socket = address(address);
        var connectionView = new VConfigConnection(
                profile, socket == null ? java.net.InetAddress.getLoopbackAddress() : socket.getAddress());
        var event =
                new io.papermc.paper.event.connection.configuration.PlayerCodeOfConductSendEvent(connectionView, text);
        event.callEvent();
        String now = event.getCodeOfConduct();
        if (now == null || now.equals(text)) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, packetId);
        byte[] bytes = now.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
        return out.toByteArray();
    }

    // ----- PlayerConnectionReconfigureEvent

    /** Whether the layer listens to the acknowledgements of {@code start_configuration}. */
    static volatile boolean reconfigureListened;
    /** Players a plugin sent back to configuration, until their client acknowledges it: their names. */
    private static final Map<UUID, String> RECONFIGURING = new ConcurrentHashMap<>();

    /**
     * A plugin sends a player back to configuration ({@code reenterConfiguration}); false when
     * the player was already on its way (a second call).
     */
    static boolean reconfiguring(UUID player, String name) {
        if (!reconfigureListened) {
            return false;
        }
        if (RECONFIGURING.size() >= MAX_HELLOS) {
            RECONFIGURING.clear();
        }
        return RECONFIGURING.put(player, name) == null;
    }

    /** The server refused to send the player back: forgets a request {@link #reconfiguring} added. */
    static void reconfigureFailed(UUID player) {
        RECONFIGURING.remove(player);
    }

    /**
     * The client acknowledged {@code start_configuration} (Vanilla's {@code switchToConfig}, the
     * player has left the world): Paper's {@code PlayerConnectionReconfigureEvent} with its
     * configuration connection, as Paper fires it when the configuration listener starts.
     */
    static byte[] reconfigured(long connection, UUID uuid, String address, byte[] body) {
        String name = uuid == null ? null : RECONFIGURING.remove(uuid);
        if (name == null || connection == 0) {
            return null;
        }
        InetSocketAddress socket = address(address);
        var view = new VConfigConnection(
                VProfile.create(uuid, name),
                socket == null ? java.net.InetAddress.getLoopbackAddress() : socket.getAddress(),
                connection);
        new io.papermc.paper.event.connection.configuration.PlayerConnectionReconfigureEvent(view).callEvent();
        return null;
    }

    /** Releases the layer's hold on a connection sent back to configuration: the client joins again. */
    static void releaseReconfiguration(long connection) {
        if (!Native.table(SoulNetwork.NAME, SoulNetwork.MAJOR, 1).equals(MemorySegment.NULL)) {
            // NOT_FOUND: the client left meanwhile; a second release changes nothing.
            SoulNetwork.release_configuration(Native.plugin, connection);
        }
    }

    // ----- PlayerCommandSendEvent

    /** Connections whose login command tree went out (the first one, built before the plugins' permissions). */
    private static final Set<Long> LOGIN_TREES = ConcurrentHashMap.newKeySet();

    /**
     * The command tree: the root's children are the commands. Soulshale numbers the nodes
     * breadth-first from the root, so the root is node 0 and its children (literals) follow it;
     * removing a command removes it from the root's children (the client ignores nodes it cannot
     * reach). A tree of another shape is left as it is.
     */
    private static byte[] commands(long connection, UUID uuid, String address, byte[] body) {
        // The tree of the login is sent again after the join (Events.Join), as Paper sends it once then.
        if (LOGIN_TREES.add(connection)) {
            if (LOGIN_TREES.size() > MAX_HELLOS) {
                LOGIN_TREES.clear();
                LOGIN_TREES.add(connection);
            }
            return null;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player == null) {
            return null;
        }
        Reader r = new Reader(body);
        r.varInt();
        int count = r.varInt();
        int rootStart = r.at;
        int rootFlags = r.u8();
        if (count < 1 || (rootFlags & 0x03) != 0) {
            return null;
        }
        int children = r.varInt();
        if (children < 0 || children >= count) {
            return null;
        }
        int[] childIds = new int[children];
        for (int i = 0; i < children; i++) {
            childIds[i] = r.varInt();
        }
        if ((rootFlags & 0x08) != 0) {
            return null;
        }
        int rootEnd = r.at;
        // The literals 1..children, in order.
        String[] names = new String[children + 1];
        for (int node = 1; node <= children; node++) {
            int flags = r.u8();
            if ((flags & 0x03) != 1) {
                return null;
            }
            int n = r.varInt();
            if (n < 0 || n > count) {
                return null;
            }
            for (int i = 0; i < n; i++) {
                r.varInt();
            }
            if ((flags & 0x08) != 0) {
                r.varInt();
            }
            names[node] = r.string(32767);
        }
        Set<String> commands = new LinkedHashSet<>();
        for (int id : childIds) {
            if (id < 1 || id > children) {
                return null;
            }
            commands.add(names[id]);
        }
        Set<String> before = Set.copyOf(commands);
        Bukkit.getPluginManager().callEvent(new PlayerCommandSendEvent(player, commands));
        if (Events.listens(com.destroystokyo.paper.event.brigadier.AsyncPlayerSendCommandsEvent.class)) {
            // Paper's tree event, with the top-level commands (their arguments are not given): the
            // commands a plugin removes from it are not sent
            var root = new com.mojang.brigadier.tree.RootCommandNode<
                    io.papermc.paper.command.brigadier.CommandSourceStack>();
            for (String c : commands) {
                root.addChild(com.mojang.brigadier.builder.LiteralArgumentBuilder
                        .<io.papermc.paper.command.brigadier.CommandSourceStack>literal(c)
                        .build());
            }
            Layer.server.pluginManager.fire(
                    new com.destroystokyo.paper.event.brigadier.AsyncPlayerSendCommandsEvent<>(player, root, false));
            Set<String> kept = new java.util.HashSet<>();
            root.getChildren().forEach(n -> kept.add(n.getName()));
            commands.retainAll(kept);
        }
        if (commands.containsAll(before)) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length);
        out.write(body, 0, rootStart);
        out.write(rootFlags);
        List<Integer> kept = new ArrayList<>();
        for (int id : childIds) {
            if (commands.contains(names[id])) {
                kept.add(id);
            }
        }
        writeVarInt(out, kept.size());
        for (int id : kept) {
            writeVarInt(out, id);
        }
        out.write(body, rootEnd, body.length - rootEnd);
        return out.toByteArray();
    }

    // ----- Server list ping

    private static byte[] hello(long connection, UUID player, String address, byte[] body) {
        Reader r = new Reader(body);
        int protocol;
        String host;
        int port;
        int intent;
        try {
            r.varInt();
            protocol = r.varInt();
            // Long with a proxy's or Floodgate's data, as Paper reads it.
            host = r.string(Short.MAX_VALUE);
            port = r.u16();
            intent = r.varInt();
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            // Not a handshake: a client's next packet while a plugin holds its handshake (Floodgate).
            return null;
        }
        if (intent == 1) {
            if (HELLOS.size() >= MAX_HELLOS) {
                HELLOS.clear();
            }
            HELLOS.put(connection, new Hello(protocol, host, port, address));
        }
        return null;
    }

    private static byte[] status(long connection, UUID player, String address, byte[] body) {
        Hello hello = HELLOS.remove(connection);
        Reader r = new Reader(body);
        int id = r.varInt();
        JsonObject json = JsonParser.parseString(r.string(32767)).getAsJsonObject();
        JsonObject version = json.has("version") ? json.getAsJsonObject("version") : new JsonObject();
        JsonObject players = json.has("players") ? json.getAsJsonObject("players") : null;
        Component motd = json.has("description")
                ? GsonComponentSerializer.gson().deserializeFromTree(json.get("description"))
                : Component.empty();
        int online =
                players != null && players.has("online") ? players.get("online").getAsInt() : 0;
        int max = players != null && players.has("max") ? players.get("max").getAsInt() : Bukkit.getMaxPlayers();
        String versionName = version.has("name") ? version.get("name").getAsString() : Bukkit.getMinecraftVersion();
        int protocol = version.has("protocol") ? version.get("protocol").getAsInt() : 0;
        VServerIcon icon =
                json.has("favicon") ? new VServerIcon(json.get("favicon").getAsString()) : null;
        Client client = new Client(
                address(address.isEmpty() && hello != null ? hello.address() : address),
                hello == null ? protocol : hello.protocol(),
                hello == null ? null : InetSocketAddress.createUnresolved(hello.host(), hello.port()));
        String contact = json.has("contact")
                ? json.get("contact").getAsString()
                : Bukkit.getServer().getContact();
        Ping ping = new Ping(client, motd, online, max, versionName, protocol, icon, contact);
        if (players != null && players.has("sample")) {
            for (JsonElement e : players.getAsJsonArray("sample")) {
                JsonObject p = e.getAsJsonObject();
                ping.getListedPlayers()
                        .add(new PaperServerListPingEvent.ListedPlayerInfo(
                                p.get("name").getAsString(),
                                UUID.fromString(p.get("id").getAsString())));
            }
        }
        Bukkit.getPluginManager().callEvent(ping);
        if (ping.isCancelled()) {
            return CANCEL;
        }
        JsonObject out = new JsonObject();
        JsonObject v = new JsonObject();
        v.addProperty("name", ping.getVersion());
        v.addProperty("protocol", ping.getProtocolVersion());
        out.add("version", v);
        if (!ping.shouldHidePlayers()) {
            JsonObject p = new JsonObject();
            p.addProperty("max", ping.getMaxPlayers());
            p.addProperty("online", ping.getNumPlayers());
            if (!ping.getListedPlayers().isEmpty()) {
                JsonArray sample = new JsonArray();
                for (PaperServerListPingEvent.ListedPlayerInfo info : ping.getListedPlayers()) {
                    JsonObject entry = new JsonObject();
                    entry.addProperty("name", info.name());
                    entry.addProperty("id", info.id().toString());
                    sample.add(entry);
                }
                p.add("sample", sample);
            }
            out.add("players", p);
        }
        out.add("description", GsonComponentSerializer.gson().serializeToTree(ping.motd()));
        if (ping.getServerIcon() instanceof VServerIcon i && i.getData() != null) {
            out.addProperty("favicon", i.getData());
        }
        if (ping.getContact() != null) {
            out.addProperty("contact", ping.getContact());
        }
        for (Map.Entry<String, JsonElement> e : json.entrySet()) {
            if (!out.has(e.getKey())
                    && !e.getKey().equals("players")
                    && !e.getKey().equals("favicon")
                    && !e.getKey().equals("contact")) {
                out.add(e.getKey(), e.getValue());
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(body.length + 64);
        writeVarInt(bytes, id);
        byte[] text = out.toString().getBytes(StandardCharsets.UTF_8);
        writeVarInt(bytes, text.length);
        bytes.write(text, 0, text.length);
        return bytes.toByteArray();
    }

    /** An address as the server writes it ({@code ip:port}, IPv6 in brackets); 0.0.0.0 without one. */
    static InetSocketAddress address(String text) {
        int colon = text.lastIndexOf(':');
        if (colon > 0) {
            String host = text.substring(0, colon);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            try {
                return new InetSocketAddress(
                        java.net.InetAddress.ofLiteral(host), Integer.parseInt(text.substring(colon + 1)));
            } catch (IllegalArgumentException e) {
                // fall through
            }
        }
        return new InetSocketAddress(java.net.InetAddress.ofLiteral("0.0.0.0"), 0);
    }

    record Client(InetSocketAddress address, int protocol, InetSocketAddress virtualHost) implements StatusClient {
        @Override
        public SocketAddress getSocketAddress() {
            return address;
        }

        @Override
        public InetSocketAddress getAddress() {
            return address;
        }

        @Override
        public int getProtocolVersion() {
            return protocol;
        }

        @Override
        public InetSocketAddress getVirtualHost() {
            return virtualHost;
        }
    }

    /** Paper's ping event with the server's online players. */
    static final class Ping extends PaperServerListPingEvent {
        Ping(
                StatusClient client,
                Component motd,
                int online,
                int max,
                String version,
                int protocol,
                CachedServerIcon icon,
                String contact) {
            super(client, motd, online, max, version, protocol, icon, contact);
        }

        @Override
        protected Object[] getOnlinePlayers() {
            return Bukkit.getOnlinePlayers().toArray();
        }

        @Override
        protected Player getBukkitPlayer(Object player) {
            return (Player) player;
        }
    }

    // ----- Wire format

    static final class Reader {
        final byte[] b;
        int at;

        Reader(byte[] b) {
            this.b = b;
        }

        int u8() {
            if (at >= b.length) {
                throw new IllegalArgumentException("packet too short");
            }
            return b[at++] & 0xff;
        }

        int u16() {
            return (u8() << 8) | u8();
        }

        int varInt() {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int x = u8();
                value |= (x & 0x7f) << shift;
                if ((x & 0x80) == 0) {
                    return value;
                }
            }
            throw new IllegalArgumentException("VarInt too long");
        }

        String string(int maxChars) {
            int len = varInt();
            if (len < 0 || len > maxChars * 3 || at + len > b.length) {
                throw new IllegalArgumentException("bad string length " + len);
            }
            String s = new String(b, at, len, StandardCharsets.UTF_8);
            at += len;
            return s;
        }
    }

    /** A packet body as the {@code Bytes} the server takes. */
    static MemorySegment bytes(Native.Scratch s, byte[] body) {
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        return bytes;
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7f) != 0) {
            out.write((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }
}
