// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.ClientOption;
import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.player.PaperPlayerCustomClickEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.dialog.DialogLike;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.pointer.Pointers;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.translation.Translator;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@code AsyncPlayerConnectionConfigureEvent} in the connection's configuration, as on
 * Paper: the layer holds the connection there ({@code hold_configuration}) while the event runs
 * on a thread of its own, so a listener may wait (AuthMe waits for the answer to its login
 * dialog) without stopping the server or a network thread. The connection's audience shows and
 * closes dialogs with the configuration's packets, the client's custom clicks come as
 * {@code PlayerCustomClickEvent} with the same connection, resource packs go out and are answered
 * there ({@link ConfigurePacks}), and a connection that closes while
 * the event runs gets Paper's {@code PlayerConnectionCloseEvent} (a listener's wait ends).
 * Only while a plugin jar refers to the event.
 */
final class ConfigurePhase {
    private ConfigurePhase() {}

    /** Paper's {@code AsyncPlayerConnectionConfigureEvent} (internal name). */
    static final String EVENT = "io/papermc/paper/event/connection/configuration/AsyncPlayerConnectionConfigureEvent";

    /** From this minor on the server tells of the end of every login ({@code PLAYER_CONNECTION_CLOSE}). */
    private static final int TELLS_LOGINS = 98;

    /** Whether the event comes in the configuration (else with the login, without dialogs). */
    static volatile boolean installed;

    /** An admitted login whose configuration has not started yet. */
    private record Expected(PlayerProfile profile, InetAddress address, long since) {}

    private static final Map<UUID, Expected> EXPECTED = new ConcurrentHashMap<>();
    private static final int MAX_EXPECTED = 4096;
    private static final long STALE_NANOS = TimeUnit.MINUTES.toNanos(2);

    /** Held connections whose event runs, by connection number. */
    private static final Map<Long, VConfigConnection> ACTIVE = new ConcurrentHashMap<>();
    /** The connections of {@link #ACTIVE} and those whose event is over, until they join or close. */
    private static final Map<Long, VConfigConnection> CONFIGURING = new ConcurrentHashMap<>();
    /** The clicks of a held connection, one after the other. */
    private static final Map<Long, CompletableFuture<Void>> CLICKS = new ConcurrentHashMap<>();

    private static final ExecutorService EVENTS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "Open Bukkit Layer configuration");
        t.setDaemon(true);
        return t;
    });
    private static final ScheduledExecutorService WATCH = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Open Bukkit Layer configuration watch");
        t.setDaemon(true);
        return t;
    });
    private static ScheduledFuture<?> watching;

    private static int showDialog = -1;
    private static int clearDialog = -1;
    private static int disconnect = -1;

    /** Listens to the configuration when a plugin jar refers to the event and the server can hold it (network 1.1). */
    static void install(Set<String> referred) {
        if (!referred.contains(EVENT) || !SoulNetwork.available() || SoulNetwork.hostMinor() < 1) {
            return;
        }
        showDialog = packetId("minecraft:show_dialog");
        clearDialog = packetId("minecraft:clear_dialog");
        disconnect = packetId("minecraft:disconnect");
        if (showDialog < 0 || clearDialog < 0 || disconnect < 0) {
            return;
        }
        installed = ServerPackets.listen(
                        SoulNetwork.PACKET_STATE_CONFIGURATION,
                        SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                        "minecraft:custom_click_action",
                        ConfigurePhase::click,
                        true)
                && ServerPackets.listen(
                        SoulNetwork.PACKET_STATE_CONFIGURATION,
                        SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                        "minecraft:select_known_packs",
                        ConfigurePhase::configuring,
                        true);
        if (installed) {
            ConfigurePacks.install();
        }
    }

    static int packetId(String name) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulNetwork.packet_id(
                Native.plugin,
                SoulNetwork.PACKET_STATE_CONFIGURATION,
                SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                s.str(name),
                out);
        return status == SoulCore.STATUS_OK ? out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) : -1;
    }

    /** The login was admitted (its {@code MONITOR} stage): the event comes once its configuration starts. */
    static void expect(PlayerProfile profile, InetAddress address) {
        long now = System.nanoTime();
        if (EXPECTED.size() >= MAX_EXPECTED) {
            EXPECTED.values().removeIf(e -> now - e.since > STALE_NANOS);
        }
        EXPECTED.put(profile.getId(), new Expected(profile, address, now));
    }

    /**
     * The client answers the known packs (on a network thread, before the server handles it, so
     * before it can finish the configuration): holds the connection and starts the event.
     */
    private static byte[] configuring(long connection, UUID player, String address, byte[] body) {
        Expected e = player == null ? null : EXPECTED.remove(player);
        if (e == null || connection == 0 || ACTIVE.containsKey(connection)) {
            return null;
        }
        int held = SoulNetwork.hold_configuration(Native.plugin, connection);
        if (held != SoulCore.STATUS_OK) {
            // closed meanwhile, or no longer configuring: nothing to wait for
            return null;
        }
        VConfigConnection view = new VConfigConnection(e.profile, e.address, 0, connection);
        CONFIGURING.put(connection, view);
        ACTIVE.put(connection, view);
        watch();
        EVENTS.execute(() -> run(view));
        return null;
    }

    private static void run(VConfigConnection view) {
        try {
            if (Events.listens(AsyncPlayerConnectionConfigureEvent.class) && view.packs.awaitServer()) {
                Layer.server.pluginManager.fire(new AsyncPlayerConnectionConfigureEvent(view));
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "The configuration event failed: " + Native.trace(t));
        } finally {
            ACTIVE.remove(view.configuring);
            CLICKS.remove(view.configuring);
            view.release();
            // A connection a listener disconnected stays held: the client leaves with its message.
            if (view.kick == null) {
                SoulNetwork.release_configuration(Native.plugin, view.configuring);
            }
        }
    }

    /** A custom click of a held connection (network thread): fired on the event threads, in order. */
    private static byte[] click(long connection, UUID player, String address, byte[] body) {
        VConfigConnection view = ACTIVE.get(connection);
        if (view == null || view.kick != null) {
            return null;
        }
        Click c;
        try {
            c = Click.parse(body);
        } catch (RuntimeException e) {
            // As Vanilla for a packet it cannot read.
            view.disconnect(Component.translatable(
                    "disconnect.genericReason", Component.text("Internal Exception: " + e.getMessage())));
            return ServerPackets.CANCEL;
        }
        CLICKS.compute(
                connection,
                (k, before) -> (before == null ? CompletableFuture.<Void>completedFuture(null) : before)
                        .thenRunAsync(() -> fire(view, c), EVENTS));
        return null;
    }

    private static void fire(VConfigConnection view, Click c) {
        try {
            if (VDialogs.runCallback(c.id, c.payload, view.getAudience())
                    || !Events.listens(PlayerCustomClickEvent.class)) {
                return;
            }
            Layer.server.pluginManager.fire(new PaperPlayerCustomClickEvent(
                    Key.key(c.id),
                    view,
                    c.payload.isEmpty() ? null : BinaryTagHolder.binaryTagHolder(c.payload),
                    VDialogs.response(c.payload)));
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "A configuration custom click failed: " + Native.trace(t));
        }
    }

    /** A {@code custom_click_action}: its id and its payload as SNBT (empty for none). */
    record Click(String id, String payload) {
        /** Vanilla's limits of the payload: its bytes, then the size and nesting of the tag. */
        private static final int MAX_BYTES = 65536;

        private static final long MAX_SIZE = 32768;
        private static final int MAX_DEPTH = 16;

        static Click parse(byte[] body) {
            ServerPackets.Reader r = new ServerPackets.Reader(body);
            r.varInt();
            String id = r.string(32767);
            int len = r.varInt();
            if (len < 0 || len > MAX_BYTES || len > body.length - r.at) {
                throw new IllegalArgumentException("bad payload length " + len);
            }
            Object tag = BinaryNbt.readNetwork(Arrays.copyOfRange(body, r.at, r.at + len), MAX_SIZE, MAX_DEPTH);
            return new Click(id, tag == null ? "" : Snbt.write(tag));
        }
    }

    // ----- Packets to a held connection

    /** The configuration's {@code show_dialog} with an inline dialog. */
    static byte[] showDialogBody(int id, DialogLike dialog) {
        return body(id, BinaryNbt.writeNetwork(VDialogs.inline(dialog)));
    }

    /** The configuration's {@code disconnect} with its message. */
    static byte[] disconnectBody(int id, Component reason) {
        return body(id, BinaryNbt.writeNetwork(VDialogs.text(reason)));
    }

    static byte[] body(int id, byte[] fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(fields.length + 5);
        while ((id & ~0x7f) != 0) {
            out.write((id & 0x7f) | 0x80);
            id >>>= 7;
        }
        out.write(id);
        out.writeBytes(fields);
        return out.toByteArray();
    }

    static void send(long connection, byte[] body) {
        // NOT_FOUND: the client left; a dialog for nobody is not shown, as on Paper.
        SoulNetwork.send_connection(Native.plugin, connection, ServerPackets.bytes(Native.scratch(), body), 0);
    }

    /** The audience of a connection in configuration: dialogs and resource packs, as the configuration has no chat. */
    static Audience audience(VConfigConnection view) {
        PlayerProfile profile = view.getProfile();
        Pointers pointers = Pointers.builder()
                .withDynamic(Identity.NAME, profile::getName)
                .withDynamic(Identity.UUID, profile::getId)
                .withDynamic(Identity.LOCALE, () -> Translator.parseLocale(view.getClientOption(ClientOption.LOCALE)))
                .build();
        return new Audience() {
            @Override
            public Pointers pointers() {
                return pointers;
            }

            @Override
            public void showDialog(DialogLike dialog) {
                view.send(showDialogBody(showDialog, dialog));
            }

            @Override
            public void closeDialog() {
                view.send(body(clearDialog, new byte[0]));
            }

            @Override
            public void sendResourcePacks(ResourcePackRequest request) {
                view.packs.send(request);
            }

            @Override
            public void removeResourcePacks(UUID id, UUID... others) {
                view.packs.remove(id);
                for (UUID other : others) {
                    view.packs.remove(other);
                }
            }

            @Override
            public void clearResourcePacks() {
                view.packs.clear();
            }
        };
    }

    /** The resource packs of a connection in its configuration, null for any other. */
    static ConfigurePacks packs(long connection) {
        VConfigConnection view = CONFIGURING.get(connection);
        return view == null ? null : view.packs;
    }

    /** A player joined: the status of the packs its connection answered in the configuration, null for none. */
    static PlayerResourcePackStatusEvent.Status joined(UUID player) {
        for (VConfigConnection view : CONFIGURING.values()) {
            if (view.getProfile().getId().equals(player) && !ACTIVE.containsKey(view.configuring)) {
                CONFIGURING.remove(view.configuring);
                view.packs.runCalls();
                return view.packs.status();
            }
        }
        return null;
    }

    /** Sends the configuration's disconnect; the layer's hold keeps the client from joining. */
    static void disconnect(long connection, Component reason) {
        send(connection, disconnectBody(disconnect, reason));
    }

    /**
     * Whether a connection is still open. A held one is asked with a second hold (it changes
     * nothing), any other with a release (it holds none).
     */
    static boolean open(long connection) {
        int status = ACTIVE.containsKey(connection)
                ? SoulNetwork.hold_configuration(Native.plugin, connection)
                : SoulNetwork.release_configuration(Native.plugin, connection);
        return status != SoulCore.STATUS_NOT_FOUND;
    }

    // ----- Connections that close while the event runs

    private static synchronized void watch() {
        if (watching == null) {
            watching = WATCH.scheduleWithFixedDelay(ConfigurePhase::closed, 1, 1, TimeUnit.SECONDS);
        }
    }

    /**
     * A held connection that closed: what listeners wait for of it ends. An older server fires
     * Paper's {@code PlayerConnectionCloseEvent} only for joined players, so it comes from here.
     */
    private static void closed() {
        for (VConfigConnection view : CONFIGURING.values()) {
            if (open(view.configuring)) {
                continue;
            }
            CONFIGURING.remove(view.configuring);
            if (ACTIVE.remove(view.configuring) == null) {
                continue;
            }
            try {
                if (SoulEvents.hostMinor() < TELLS_LOGINS && Events.listens(PlayerConnectionCloseEvent.class)) {
                    PlayerProfile profile = view.getProfile();
                    Layer.server.pluginManager.fire(new PlayerConnectionCloseEvent(
                            profile.getId(),
                            profile.getName(),
                            new InetSocketAddress(view.getClientAddress().getAddress(), 0),
                            true));
                }
            } catch (Throwable t) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "PlayerConnectionCloseEvent failed: " + Native.trace(t));
            }
            view.packs.closed();
        }
    }
}
