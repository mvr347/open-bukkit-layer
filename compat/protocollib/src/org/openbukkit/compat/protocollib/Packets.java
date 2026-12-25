// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.ListeningWhitelist;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.events.PacketListener;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * ProtocolLib's packet listeners and packet sending on the Open Bukkit Layer's packet interface: one native
 * listener per packet type that has Java listeners, which runs them in priority order (monitors
 * last, read-only) and hands a changed packet back to the server.
 */
public final class Packets {
    private Packets() {}

    // ----- Ids and names

    public static int idOf(PacketType.Protocol protocol, PacketType.Sender sender, String vanilla) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulNetwork.packet_id(Native.plugin, protocol.state(), sender.direction(), s.str(vanilla), out);
        return status == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : -1;
    }

    public static String nameOf(PacketType.Protocol protocol, PacketType.Sender sender, int id) {
        var s = Native.scratch();
        MemorySegment buf = s.strBuf(128);
        if (SoulNetwork.packet_name(Native.plugin, protocol.state(), sender.direction(), id, buf)
                != SoulCore.STATUS_OK) {
            return null;
        }
        String name = Native.string(buf, true);
        return name != null && name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
    }

    // ----- Entities

    /** The entity with a network id in a world; null when there is none. From any thread, as ProtocolLib's. */
    public static Entity entity(World world, int id) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getEntityId() == id) {
                return p;
            }
        }
        return world == null ? null : org.openbukkit.NativeAccess.entity(world, id);
    }

    // ----- Listeners

    /**
     * The Java listeners of one packet type and direction, and its native listener. The listeners
     * run on network threads while plugins add and remove some: a change replaces the whole list.
     */
    private static final class Subscription {
        final PacketType type;
        volatile List<Entry> listeners = List.of();
        long handle;

        Subscription(PacketType type) {
            this.type = type;
        }
    }

    private record Entry(PacketListener listener, ListenerPriority priority) {}

    private static final Map<PacketType, Subscription> SUBSCRIPTIONS = new ConcurrentHashMap<>();
    private static final List<Subscription> BY_INDEX = new CopyOnWriteArrayList<>();
    private static final Set<PacketListener> LISTENERS = ConcurrentHashMap.newKeySet();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    private static volatile MemorySegment run;
    private static volatile MethodHandle setBody;
    private static volatile long setBodyAddress;

    public static Set<PacketListener> listeners() {
        return Set.copyOf(LISTENERS);
    }

    public static synchronized void add(PacketListener listener) {
        if (!LISTENERS.add(listener)) {
            return;
        }
        attach(listener, listener.getSendingWhitelist());
        attach(listener, listener.getReceivingWhitelist());
    }

    private static void attach(PacketListener listener, ListeningWhitelist whitelist) {
        if (ListeningWhitelist.isEmpty(whitelist)) {
            return;
        }
        for (PacketType listened : whitelist.getTypes()) {
            if (!listened.isSupported()) {
                warn(
                        listener,
                        "listens to " + listened.name() + " (" + listened.getProtocol() + "), which Minecraft "
                                + Bukkit.getMinecraftVersion() + " does not have; ignored");
                continue;
            }
            // An old name (BLOCK_PLACE) listens to its packet's type (USE_ITEM_ON), as ProtocolLib.
            PacketType type =
                    PacketType.byVanillaName(listened.getProtocol(), listened.getSender(), listened.vanillaName());
            if (type.getProtocol() == PacketType.Protocol.PLAY
                    && Codecs.of(type.isServer(), type.vanillaName()) == null) {
                warn(
                        listener,
                        "listens to " + type.name() + ": the Open Bukkit Layer delivers it (cancel, replace) but maps "
                                + "none of its fields");
            }
            Subscription sub = SUBSCRIPTIONS.computeIfAbsent(type, Subscription::new);
            List<Entry> sorted = new ArrayList<>(sub.listeners);
            sorted.add(new Entry(listener, whitelist.getPriority()));
            sorted.sort(Comparator.comparingInt(e -> e.priority().getSlot()));
            sub.listeners = List.copyOf(sorted);
            if (sub.handle == 0) {
                subscribe(sub);
            }
        }
    }

    private static void subscribe(Subscription sub) {
        if (run == null) {
            run = Native.upcall(Packets.class, "run", SoulNetwork.Fn.PacketFn);
        }
        int index = BY_INDEX.indexOf(sub);
        if (index < 0) {
            BY_INDEX.add(sub);
            index = BY_INDEX.size() - 1;
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
        spec.set(
                JAVA_INT, SoulNetwork.PacketSpec.direction, sub.type.getSender().direction());
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, sub.type.getProtocol().state());
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, sub.type.getCurrentId());
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.PRIORITY_NORMAL);
        // As ProtocolLib's listeners run in Netty's pipeline on Paper: on the network threads,
        // outside the layer's lock, so a busy server thread holds no client's packets back.
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.flags, SoulNetwork.PACKET_LISTEN_CONCURRENT);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.run, run);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.drop, MemorySegment.NULL);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.user, MemorySegment.ofAddress(index + 1L));
        MemorySegment out = s.alloc(8);
        int status = SoulNetwork.subscribe(Native.plugin, spec, out);
        if (status != SoulCore.STATUS_OK) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "[ProtocolLib] Could not listen to " + sub.type + " (status " + status + ")");
            return;
        }
        sub.handle = out.get(JAVA_LONG, 0);
    }

    public static synchronized void remove(PacketListener listener) {
        if (!LISTENERS.remove(listener)) {
            return;
        }
        for (Subscription sub : SUBSCRIPTIONS.values()) {
            sub.listeners =
                    sub.listeners.stream().filter(e -> e.listener() != listener).toList();
            if (sub.listeners.isEmpty() && sub.handle != 0) {
                SoulNetwork.unsubscribe(Native.plugin, sub.handle);
                sub.handle = 0;
            }
        }
    }

    public static synchronized void removeAll(org.bukkit.plugin.Plugin plugin) {
        for (PacketListener l : listeners()) {
            if (l.getPlugin() == plugin
                    || (l.getPlugin() != null
                            && plugin != null
                            && l.getPlugin().getName().equals(plugin.getName()))) {
                remove(l);
            }
        }
    }

    public static Set<PacketType> types(boolean sending) {
        Set<PacketType> out = ConcurrentHashMap.newKeySet();
        for (Subscription sub : SUBSCRIPTIONS.values()) {
            if (!sub.listeners.isEmpty() && sub.type.isServer() == sending) {
                out.add(sub.type);
            }
        }
        return out;
    }

    private static void warn(PacketListener listener, String what) {
        String text = "[ProtocolLib] "
                + (listener.getPlugin() == null
                        ? "A plugin"
                        : listener.getPlugin().getName()) + " " + what;
        if (WARNED.add(text)) {
            Native.log(SoulCore.LOG_LEVEL_WARN, text);
        }
    }

    /** Errors per plugin, as ProtocolLib counts them. */
    private static final Map<String, AtomicInteger> ERRORS = new ConcurrentHashMap<>();

    /** ProtocolLib's limit of errors reported one by one for a plugin. */
    private static final int MAX_ERRORS = 20;

    /**
     * Reports a listener's error as ProtocolLib does: the first ones of a plugin each, then only
     * those whose number is a power of two. The packet goes on with what the listeners left.
     */
    private static void failed(String plugin, String where, PacketType type, Throwable t) {
        int n = ERRORS.computeIfAbsent(plugin, k -> new AtomicInteger()).incrementAndGet();
        if (!reported(n)) {
            return;
        }
        Native.log(
                SoulCore.LOG_LEVEL_ERROR,
                "[ProtocolLib] Unhandled exception " + (n < MAX_ERRORS ? "" : "number " + n + " ") + "occurred in "
                        + where + " for " + plugin + (type == null ? "" : " on " + type.name()) + ": "
                        + Native.trace(t));
    }

    /** Whether a plugin's error number {@code n} is reported. */
    private static boolean reported(int n) {
        return n < MAX_ERRORS && n > 0 || Integer.bitCount(n) == 1;
    }

    /**
     * The native packet listener: runs the Java listeners of one packet type. On a network thread
     * (or the thread that encodes a packet) without the layer's lock and without a callback
     * context, as a Netty thread on Paper; the packets of one connection come in order.
     */
    @SuppressWarnings("unused")
    private static int run(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        try {
            int index = (int) user.address() - 1;
            Subscription sub = index >= 0 && index < BY_INDEX.size() ? BY_INDEX.get(index) : null;
            if (sub == null || sub.listeners.isEmpty()) {
                return SoulCore.STATUS_OK;
            }
            MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
            long len = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.body + SoulCore.Bytes.len);
            byte[] body = ev.get(ADDRESS, SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr)
                    .reinterpret(len)
                    .toArray(JAVA_BYTE);
            UUID uuid = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
            // A player who is still logging in (its login and first position packets) is no online
            // player yet; ProtocolLib's events name it all the same.
            Player player = uuid.getMostSignificantBits() == 0 && uuid.getLeastSignificantBits() == 0
                    ? null
                    : org.openbukkit.NativeAccess.joiningPlayer(uuid);
            boolean sending = sub.type.isServer();
            PacketContainer packet = PacketContainer.fromBody(sub.type, body);
            PacketEvent pe =
                    sending ? PacketEvent.fromServer(sub, packet, player) : PacketEvent.fromClient(sub, packet, player);
            pe.initCancelled(ev.get(JAVA_INT, SoulNetwork.PacketEvent.cancelled) != 0);
            for (Entry e : sub.listeners) {
                boolean monitor = e.priority() == ListenerPriority.MONITOR;
                pe.setReadOnly(monitor);
                try {
                    if (sending) {
                        e.listener().onPacketSending(pe);
                    } else {
                        e.listener().onPacketReceiving(pe);
                    }
                } catch (Throwable t) {
                    failed(
                            e.listener().getPlugin() == null
                                    ? "?"
                                    : e.listener().getPlugin().getName(),
                            sending ? "onPacketSending(PacketEvent)" : "onPacketReceiving(PacketEvent)",
                            sub.type,
                            t);
                }
            }
            ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, pe.isCancelled() ? 1 : 0);
            PacketContainer result = pe.getPacket();
            if (!pe.isCancelled() && (pe.isReplaced() || result.isChanged())) {
                replace(ev, result.encode());
            }
        } catch (Throwable t) {
            failed("ProtocolLib", "the packet listener", null, t);
        }
        return SoulCore.STATUS_OK;
    }

    private static void replace(MemorySegment ev, byte[] body) throws Throwable {
        MemorySegment out = ev.get(ADDRESS, SoulNetwork.PacketEvent.out).reinterpret(SoulNetwork.PacketOut.SIZE);
        long fn = out.get(ADDRESS, SoulNetwork.PacketOut.set).address();
        MethodHandle set = setBody;
        if (set == null || setBodyAddress != fn) {
            set = Native.LINKER.downcallHandle(MemorySegment.ofAddress(fn), SoulNetwork.Fn.PacketSetFn);
            setBody = set;
            setBodyAddress = fn;
        }
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        int status = (int) set.invokeExact(out.get(ADDRESS, SoulNetwork.PacketOut.state), bytes);
        if (status != SoulCore.STATUS_OK) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "[ProtocolLib] The server refused a changed packet (status " + status + ")");
        }
    }

    // ----- Sending

    /** Sends a play packet to a player; {@code filters}: through the packet listeners. */
    public static void send(Player player, PacketContainer packet, boolean filters) {
        if (!packet.getType().isServer() || packet.getType().getProtocol() != PacketType.Protocol.PLAY) {
            throw new IllegalArgumentException(
                    "The Open Bukkit Layer can only send play packets of the server, not " + packet.getType());
        }
        call(player, packet.encode(), filters, true);
    }

    /** Feeds a play packet into a player's connection as if the client sent it. */
    public static void receive(Player player, PacketContainer packet, boolean filters) {
        if (!packet.getType().isClient() || packet.getType().getProtocol() != PacketType.Protocol.PLAY) {
            throw new IllegalArgumentException(
                    "The Open Bukkit Layer can only receive play packets of the client, not " + packet.getType());
        }
        call(player, packet.encode(), filters, false);
    }

    /** Sends a raw packet body (id and fields). */
    public static void sendRaw(Player player, byte[] body) {
        call(player, body, false, true);
    }

    private static void call(Player player, byte[] body, boolean filters, boolean send) {
        var s = Native.scratch();
        MemorySegment uuid = s.uuid(player.getUniqueId());
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        int flags = filters ? 0 : SoulNetwork.PACKET_SEND_SKIP_LISTENERS;
        int status = send
                ? SoulNetwork.send(Native.plugin, uuid, bytes, flags)
                : SoulNetwork.receive(Native.plugin, uuid, bytes, flags);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return;
        }
        if (status != SoulCore.STATUS_OK) {
            throw new IllegalStateException("Open Bukkit Layer: the server refused the packet (status " + status + ")");
        }
    }

    /** The server's protocol version. */
    public static int protocolVersion() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SoulNetwork.protocol_version(Native.plugin, out) == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : -1;
    }
}
