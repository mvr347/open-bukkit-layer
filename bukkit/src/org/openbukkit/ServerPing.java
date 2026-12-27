// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.net.InetSocketAddress;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.event.server.ServerListPingEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulServer;
import org.openbukkit.jvm.Native;

/**
 * Paper's server list ping ({@link PaperServerListPingEvent}) from the server's own event
 * ({@code SERVER_LIST_PING}, soulshale.events 1.30): it fires on a thread of the server's network
 * side for each status request, with the status the server would send, and the handlers' changes go
 * back into it. Servers without the event keep the packet path of {@link ServerPackets}.
 */
final class ServerPing {
    private ServerPing() {}

    /**
     * Sets the server list's message of the day; whether the server took it. One it refuses as too
     * long for clients is logged: Paper takes any text, so the plugin gets no exception.
     */
    static boolean setMotd(Component motd) {
        var s = Native.scratch();
        int status = SoulServer.set_motd(Native.plugin, s.text(Texts.json(motd), SoulCore.TEXT_FORMAT_JSON));
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            Bukkit.getLogger().warning("The server list keeps its text: " + Native.lastError());
            return false;
        }
        Ctx.check(status, "Server.motd");
        return true;
    }

    /** Whether the server fires the ping itself. */
    static boolean supported() {
        return ServerStateEvents.NATIVE;
    }

    /**
     * Counts the starts and ends of reloads of plugins that listen to the ping: odd while one runs.
     * Written on the server's thread.
     */
    private static volatile int reloads;

    /**
     * Reloads the plugins {@code chain} with {@code reload}. While their listeners are gone the
     * server list would name players they leave out: until it ends nobody is named.
     */
    static void reloading(java.util.Collection<? extends org.bukkit.plugin.Plugin> chain, Runnable reload) {
        boolean listens = java.util.Arrays.stream(
                        ServerListPingEvent.getHandlerList().getRegisteredListeners())
                .anyMatch(l -> chain.contains(l.getPlugin()));
        if (!listens || isReloading(reloads)) {
            reload.run();
            return;
        }
        reloads++;
        try {
            reload.run();
        } finally {
            reloads++;
        }
    }

    private static boolean isReloading(int reloads) {
        return (reloads & 1) != 0;
    }

    /** {@link #reloads} for {@link #withheld}. */
    static int begun() {
        return reloads;
    }

    /** Whether a reload ran at any time since a ping that began at {@code before}. */
    static boolean withheld(int before) {
        return isReloading(before) || reloads != before;
    }

    /** Subscribes the concurrent handler; whether the server took it. */
    static boolean subscribe() {
        var upcall = Native.upcall(ServerPing.class, "event", SoulEvents.Fn.EventFn);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            MemorySegment out = arena.allocate(JAVA_LONG);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, SoulEvents.EVENT_SERVER_LIST_PING);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_LOWEST);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_CONCURRENT);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, upcall);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, MemorySegment.NULL);
            return SoulEvents.subscribe(Native.plugin, spec, out) == SoulCore.STATUS_OK;
        }
    }

    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        try {
            ping(header.reinterpret(SoulEvents.ServerListPingEvent.SIZE));
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Server list ping dispatch failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    private static void ping(MemorySegment e) {
        int before = begun();
        String motdJson = Events.str(e, SoulEvents.ServerListPingEvent.motd);
        Component motd = motdJson.isEmpty()
                ? Component.empty()
                : GsonComponentSerializer.gson().deserialize(motdJson);
        String favicon = Events.str(e, SoulEvents.ServerListPingEvent.favicon);
        VServerIcon icon = favicon.isEmpty() ? null : new VServerIcon(favicon);
        String hostname = Events.str(
                e,
                NativeProps.hasEvents46()
                        ? SoulEvents.ServerListPingEvent.handshake_host
                        : SoulEvents.ServerListPingEvent.hostname);
        int protocol = e.get(JAVA_INT, SoulEvents.ServerListPingEvent.protocol);
        var client = new ServerPackets.Client(
                ServerPackets.address(Events.str(e, SoulEvents.ServerListPingEvent.address)),
                e.get(JAVA_INT, SoulEvents.ServerListPingEvent.client_protocol),
                virtualHost(hostname));
        String version = Events.str(e, SoulEvents.ServerListPingEvent.version);
        var ping = new ServerPackets.Ping(
                client,
                motd,
                e.get(JAVA_INT, SoulEvents.ServerListPingEvent.online),
                e.get(JAVA_INT, SoulEvents.ServerListPingEvent.max),
                version,
                protocol,
                icon,
                Bukkit.getServer().getContact());
        String sample = Events.str(e, SoulEvents.ServerListPingEvent.sample);
        if (!sample.isEmpty()) {
            for (JsonElement el : JsonParser.parseString(sample).getAsJsonArray()) {
                JsonObject p = el.getAsJsonObject();
                ping.getListedPlayers()
                        .add(new PaperServerListPingEvent.ListedPlayerInfo(
                                p.get("name").getAsString(),
                                UUID.fromString(p.get("id").getAsString())));
            }
        }
        ping.setHidePlayers(e.get(JAVA_INT, SoulEvents.ServerListPingEvent.hide_players) != 0);
        Bukkit.getPluginManager().callEvent(ping);
        if (ping.isCancelled()) {
            e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
            return;
        }
        e.set(JAVA_INT, SoulEvents.ServerListPingEvent.online, ping.getNumPlayers());
        e.set(JAVA_INT, SoulEvents.ServerListPingEvent.max, ping.getMaxPlayers());
        e.set(JAVA_INT, SoulEvents.ServerListPingEvent.hide_players, ping.shouldHidePlayers() ? 1 : 0);
        e.set(JAVA_INT, SoulEvents.ServerListPingEvent.protocol, ping.getProtocolVersion());
        String newMotd = GsonComponentSerializer.gson().serialize(ping.motd());
        if (!newMotd.equals(motdJson)) {
            Events.setText(e.get(ADDRESS, SoulEvents.ServerListPingEvent.motd_out), newMotd, SoulCore.TEXT_FORMAT_JSON);
        }
        if (!ping.getVersion().equals(version)) {
            Events.setText(
                    e.get(ADDRESS, SoulEvents.ServerListPingEvent.version_out),
                    ping.getVersion(),
                    SoulCore.TEXT_FORMAT_PLAIN);
        }
        String newIcon = ping.getServerIcon() instanceof VServerIcon i && i.getData() != null ? i.getData() : "";
        if (!newIcon.equals(favicon)) {
            Events.setText(
                    e.get(ADDRESS, SoulEvents.ServerListPingEvent.favicon_out), newIcon, SoulCore.TEXT_FORMAT_PLAIN);
        }
        JsonArray listed = new JsonArray();
        for (PaperServerListPingEvent.ListedPlayerInfo info : ping.getListedPlayers()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", info.name());
            entry.addProperty("id", info.id().toString());
            listed.add(entry);
        }
        // A reload that ran meanwhile may have taken the listener that leaves players out.
        String newSample = withheld(before) ? "[]" : listed.toString();
        if (!newSample.equals(
                sample.isEmpty() ? "[]" : JsonParser.parseString(sample).toString())) {
            Events.setText(
                    e.get(ADDRESS, SoulEvents.ServerListPingEvent.sample_out), newSample, SoulCore.TEXT_FORMAT_PLAIN);
        }
    }

    /**
     * The host and port the client connected to, of its handshake's {@code host:port} as Paper's
     * {@code PaperNetworkClient.prepareVirtualHost} reads them: without the dot at the end, with the
     * query clients since 26.4 append ({@code localhost?_o=127.0.0.1%3A25565}). Null when the server
     * did not tell.
     */
    static InetSocketAddress virtualHost(String hostname) {
        int colon = hostname.lastIndexOf(':');
        if (colon < 0) {
            return null;
        }
        String host = hostname.substring(0, colon);
        try {
            return InetSocketAddress.createUnresolved(
                    host.endsWith(".") ? host.substring(0, colon - 1) : host,
                    Integer.parseInt(hostname.substring(colon + 1)));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
