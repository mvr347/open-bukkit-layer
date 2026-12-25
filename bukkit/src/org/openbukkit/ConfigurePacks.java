// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.resource.ResourcePackCallback;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.resource.ResourcePackStatus;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.jvm.Native;

/**
 * The resource packs of one connection held in its configuration ({@link ConfigurePhase}), as
 * Paper's configuration connection handles them: {@code sendResourcePacks} sends at once, the
 * client's answers reach the request's callback on the main thread and are the player's
 * {@code getResourcePackStatus} after the join, but fire no event, and nobody waits for them but
 * the plugin itself. The packs go past the server, which waits only for its own: their answers
 * stay here too.
 *
 * <p>Needs the server's {@code PLAYER_CONFIGURE} (soulshale.events 1.44), which tells the
 * client's own version; without it the connection's audience has no packs.
 */
final class ConfigurePacks {
    /** The first protocol whose clients hold several packs (1.20.3). */
    private static final int HOLDS_SEVERAL = 765;
    /** The server's packs per client version, beside {@code server.properties}. */
    private static final Path PER_VERSION = Path.of("multiversion-resource-packs.toml");
    /** Below the ids of plugins' transactions. */
    private static final int PING = 0x3b0a_c0de;
    /** How long the event waits for {@code PLAYER_CONFIGURE}: none comes for a Bedrock player. */
    private static final long ASKED_MILLIS = 500;
    /** How long it waits for a client's {@code pong}: every client answers, a broken bot may not. */
    private static final long PONG_MILLIS = 5000;

    private static final ResourcePackStatus[] STATUSES = {
        ResourcePackStatus.SUCCESSFULLY_LOADED,
        ResourcePackStatus.DECLINED,
        ResourcePackStatus.FAILED_DOWNLOAD,
        ResourcePackStatus.ACCEPTED,
        ResourcePackStatus.DOWNLOADED,
        ResourcePackStatus.INVALID_URL,
        ResourcePackStatus.FAILED_RELOAD,
        ResourcePackStatus.DISCARDED,
    };

    private static boolean supported;
    private static int push = -1;
    private static int pop = -1;
    private static int ping = -1;

    private final VConfigConnection view;
    /** The callbacks of the packs sent, by pack id, until the pack's final status. */
    private final Map<UUID, ResourcePackCallback> callbacks = new ConcurrentHashMap<>();
    /** Callbacks for the main thread, in the order of the answers. */
    private final Queue<Runnable> calls = new ConcurrentLinkedQueue<>();
    /** The packs a plugin sent. */
    private final Set<UUID> sent = ConcurrentHashMap.newKeySet();
    /** The client's last answer for any pack. */
    private volatile PlayerResourcePackStatusEvent.Status status;

    // Guarded by this; a change notifies.
    /** The server's own packs the client has not finished with. */
    private final Set<UUID> server = new HashSet<>();

    private boolean conduct;
    private boolean asked;
    private int protocol;
    private int pongs;
    private boolean closed;

    ConfigurePacks(VConfigConnection view) {
        this.view = view;
    }

    /** With the first part of {@link ConfigurePhase#install}: listens to the packs of configuring clients. */
    static void install() {
        if (SoulEvents.hostMinor() < 44) {
            return;
        }
        push = ConfigurePhase.packetId("minecraft:resource_pack_push");
        pop = ConfigurePhase.packetId("minecraft:resource_pack_pop");
        ping = ConfigurePhase.packetId("minecraft:ping");
        supported = push >= 0
                && pop >= 0
                && ping >= 0
                && listen(SoulNetwork.PACKET_DIRECTION_SERVERBOUND, "resource_pack", ConfigurePacks::answered)
                && listen(SoulNetwork.PACKET_DIRECTION_SERVERBOUND, "pong", ConfigurePacks::pong)
                && listen(SoulNetwork.PACKET_DIRECTION_SERVERBOUND, "accept_code_of_conduct", (c, p, a, b) -> {
                    change(c, packs -> packs.conduct = false);
                    return null;
                })
                && listen(SoulNetwork.PACKET_DIRECTION_CLIENTBOUND, "code_of_conduct", (c, p, a, b) -> {
                    change(c, packs -> packs.conduct = true);
                    return null;
                })
                && listen(SoulNetwork.PACKET_DIRECTION_CLIENTBOUND, "resource_pack_push", (c, p, a, b) -> {
                    UUID pack = uuid(b);
                    change(c, packs -> packs.server.add(pack));
                    return null;
                })
                && subscribe();
    }

    private static boolean listen(int direction, String name, ServerPackets.Handler handler) {
        return ServerPackets.listen(
                SoulNetwork.PACKET_STATE_CONFIGURATION, direction, "minecraft:" + name, handler, true);
    }

    private static boolean subscribe() {
        var upcall = Native.upcall(ConfigurePacks.class, "event", SoulEvents.Fn.EventFn);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, SoulEvents.EVENT_PLAYER_CONFIGURE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_LOWEST);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_CONCURRENT);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, upcall);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, MemorySegment.NULL);
            return SoulEvents.subscribe(Native.plugin, spec, arena.allocate(JAVA_LONG)) == SoulCore.STATUS_OK;
        }
    }

    /** {@code PLAYER_CONFIGURE}: the server asks for packs of its own to offer; the layer only takes the version. */
    @SuppressWarnings("unused")
    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        MemorySegment e = header.reinterpret(SoulEvents.PlayerConfigureEvent.SIZE);
        int protocol = e.get(JAVA_INT, SoulEvents.PlayerConfigureEvent.protocol);
        change(e.get(JAVA_LONG, SoulEvents.PlayerConfigureEvent.connection), packs -> {
            packs.protocol = protocol;
            packs.asked = true;
        });
        return SoulCore.STATUS_OK;
    }

    /** Changes the packs of a held connection and wakes the thread that waits for it. */
    private static void change(long connection, java.util.function.Consumer<ConfigurePacks> change) {
        ConfigurePacks packs = ConfigurePhase.packs(connection);
        if (packs != null) {
            synchronized (packs) {
                change.accept(packs);
                packs.notifyAll();
            }
        }
    }

    // ----- Before the event: Paper's tasks before its own (the code of conduct, the server's pack)

    /**
     * Waits (on the event's thread) until the client answered for the server's own pack: Paper's
     * event comes after it, so that plugins' packs lie on top. False when the connection closed.
     */
    synchronized boolean awaitServer() {
        if (!supported) {
            return true;
        }
        await(() -> asked || conduct, ASKED_MILLIS);
        if (conduct) {
            await(() -> !conduct, 0);
            await(() -> asked, ASKED_MILLIS);
        }
        if (!Layer.server.getResourcePack().isEmpty() || Files.exists(PER_VERSION)) {
            // Whether this client gets one: the server sent it before it read the first answer,
            // and it passed the listener before the second ping went out behind it.
            for (int answered = 1; answered <= 2 && !closed; answered++) {
                int until = answered;
                view.send(ConfigurePhase.body(
                        ping, ByteBuffer.allocate(4).putInt(PING).array()));
                if (!await(() -> pongs >= until, PONG_MILLIS)) {
                    break;
                }
            }
            await(server::isEmpty, 0);
        }
        return !closed;
    }

    /** Waits for {@code done} at most {@code millis} (0: no limit) while the connection is open. */
    private synchronized boolean await(BooleanSupplier done, long millis) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        try {
            while (!closed && !done.getAsBoolean()) {
                long left = millis == 0 ? 0 : TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                if (millis != 0 && left <= 0) {
                    return false;
                }
                wait(left);
            }
        } catch (InterruptedException e) {
            // The layer is unloaded.
            Thread.currentThread().interrupt();
            closed = true;
        }
        return !closed;
    }

    private static byte[] pong(long connection, UUID player, String address, byte[] body) {
        if (ByteBuffer.wrap(body).getInt(body.length - 4) != PING) {
            return null;
        }
        change(connection, packs -> packs.pongs++);
        return ServerPackets.CANCEL;
    }

    // ----- The audience's packs

    void send(ResourcePackRequest request) {
        if (!supported) {
            return;
        }
        if (request.replace()) {
            clear();
        }
        List<ResourcePackInfo> packs = request.packs();
        List<byte[]> bodies = new ArrayList<>(packs.size());
        boolean single;
        synchronized (this) {
            single = protocol != 0 && protocol < HOLDS_SEVERAL;
        }
        for (int i = 0; i < packs.size(); i++) {
            ResourcePackInfo pack = packs.get(i);
            boolean last = i == packs.size() - 1;
            byte[] body = pushBody(push, pack, request.required(), last ? request.prompt() : null);
            if (single) {
                // An older client holds one pack: the one it gets now takes the others' place.
                callbacks.keySet().forEach(this::discard);
            }
            if (request.callback() != ResourcePackCallback.noOp()) {
                callbacks.put(pack.id(), request.callback());
            }
            if (!single || last) {
                sent.add(pack.id());
                bodies.add(body);
            }
        }
        bodies.forEach(view::send);
    }

    void remove(UUID id) {
        if (supported) {
            view.send(popBody(pop, id));
        }
    }

    void clear() {
        if (supported) {
            view.send(popBody(pop, null));
        }
    }

    /** The configuration's {@code resource_pack_push}. */
    static byte[] pushBody(int id, ResourcePackInfo pack, boolean required, net.kyori.adventure.text.Component prompt) {
        String hash = pack.hash();
        if (hash.length() > 40) {
            throw new IllegalArgumentException("Hash is too long (max 40, was " + hash.length() + ")");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(bytes(pack.id()));
        for (String s : new String[] {pack.uri().toASCIIString(), hash}) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            ServerPackets.writeVarInt(out, utf8.length);
            out.writeBytes(utf8);
        }
        out.write(required ? 1 : 0);
        out.write(prompt == null ? 0 : 1);
        if (prompt != null) {
            out.writeBytes(BinaryNbt.writeNetwork(VDialogs.text(prompt)));
        }
        return ConfigurePhase.body(id, out.toByteArray());
    }

    /** The configuration's {@code resource_pack_pop} for one pack or, with null, all. */
    static byte[] popBody(int id, UUID pack) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(pack == null ? 0 : 1);
        if (pack != null) {
            out.writeBytes(bytes(pack));
        }
        return ConfigurePhase.body(id, out.toByteArray());
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .array();
    }

    /** The pack id a push or an answer starts with, after the packet's id. */
    private static UUID uuid(byte[] body) {
        ServerPackets.Reader r = new ServerPackets.Reader(body);
        r.varInt();
        ByteBuffer b = ByteBuffer.wrap(body, r.at, 16);
        return new UUID(b.getLong(), b.getLong());
    }

    // ----- The client's answers

    /** The client's answer for a pack (network thread): Paper's {@code handleResourcePackResponse}. */
    private static byte[] answered(long connection, UUID player, String address, byte[] body) {
        ConfigurePacks packs = ConfigurePhase.packs(connection);
        if (packs == null) {
            return null;
        }
        UUID id = uuid(body);
        int action = body[body.length - 1];
        if (action < 0 || action >= STATUSES.length) {
            return null;
        }
        ResourcePackStatus status = STATUSES[action];
        packs.status = PlayerResourcePackStatusEvent.Status.valueOf(status.name());
        ResourcePackCallback callback = status.intermediate() ? packs.callbacks.get(id) : packs.callbacks.remove(id);
        packs.call(callback, id, status);
        boolean own;
        synchronized (packs) {
            own = status.intermediate() ? packs.server.contains(id) : packs.server.remove(id);
            if (!own && !status.intermediate() && packs.server.size() == 1 && !packs.sent.contains(id)) {
                // A proxy that translates clients without pack ids may make one up.
                packs.server.clear();
            }
            packs.notifyAll();
        }
        // The server knows only its own packs. As on Paper it still disconnects a client that
        // declines any pack while server.properties requires one.
        boolean refused = status == ResourcePackStatus.DECLINED && Layer.server.isResourcePackRequired();
        return own || refused || !packs.sent.contains(id) ? null : ServerPackets.CANCEL;
    }

    private void call(ResourcePackCallback callback, UUID id, ResourcePackStatus status) {
        if (callback == null) {
            return;
        }
        Audience audience = view.getAudience();
        calls.add(() -> callback.packEventReceived(id, status, audience));
        Layer.server.scheduler.onMain(this::runCalls);
    }

    /** Runs the waiting callbacks (main thread): in the next tick, or before the player joins, as on Paper. */
    void runCalls() {
        for (Runnable call = calls.poll(); call != null; call = calls.poll()) {
            try {
                call.run();
            } catch (Throwable e) {
                RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A resource pack callback failed", e);
            }
        }
    }

    private void discard(UUID id) {
        call(callbacks.remove(id), id, ResourcePackStatus.DISCARDED);
    }

    /** The status after the join, null when the client answered for no pack. */
    PlayerResourcePackStatusEvent.Status status() {
        return status;
    }

    /**
     * The connection closed while the event runs. Its listener may wait for an answer that never
     * comes (on Paper its thread waits forever): the packs count as discarded.
     */
    void closed() {
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        callbacks.keySet().forEach(this::discard);
    }
}
