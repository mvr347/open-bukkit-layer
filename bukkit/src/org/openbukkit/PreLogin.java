// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.net.InetAddress;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerPreLoginEvent;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Bukkit's pre-login events ({@code AsyncPlayerPreLoginEvent}, then the deprecated {@code
 * PlayerPreLoginEvent}) on the server's login threads ({@code PLAYER_PRE_LOGIN}, soulshale.events
 * 1.10), as on Paper: handlers may wait (a ban database, an address lookup) without holding up a
 * tick, and several logins run at once. The handler runs outside the layer's lock and touches no
 * shared event state. A refusal is final: the server disconnects the player.
 */
final class PreLogin {
    private PreLogin() {}

    /** Whether the server fires the pre-login on its login threads (soulshale.events 1.10). */
    static final boolean SUPPORTED =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 10).equals(MemorySegment.NULL);

    /** The native kind the pre-login events come with: their own one where the server has it. */
    static final int KIND = SUPPORTED ? SoulEvents.EVENT_PLAYER_PRE_LOGIN : SoulEvents.EVENT_PLAYER_LOGIN;

    /** Whether the pre-login events come on the login threads (else with the login on the tick). */
    static volatile boolean async;

    /** Subscribes the concurrent handler; whether the server took it. */
    static boolean subscribe() {
        var upcall = Native.upcall(PreLogin.class, "event", SoulEvents.Fn.EventFn);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            MemorySegment out = arena.allocate(JAVA_LONG);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, SoulEvents.EVENT_PLAYER_PRE_LOGIN);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_LOWEST);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_CONCURRENT);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, upcall);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, MemorySegment.NULL);
            async = SoulEvents.subscribe(Native.plugin, spec, out) == SoulCore.STATUS_OK;
            if (async) {
                // The deprecated event under the layer's lock, as Paper runs it on its main thread.
                spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_NORMAL);
                spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_IGNORE_CANCELLED);
                spec.set(
                        ADDRESS,
                        SoulEvents.SubscribeSpec.run,
                        Native.upcall(PreLogin.class, "legacy", SoulEvents.Fn.EventFn));
                legacyOnMain = SoulEvents.subscribe(Native.plugin, spec, out) == SoulCore.STATUS_OK;
            }
        }
        return async;
    }

    /** Whether the deprecated {@code PlayerPreLoginEvent} comes in a handler of its own ({@link #legacy}). */
    private static volatile boolean legacyOnMain;

    /**
     * Bukkit's deprecated {@code PlayerPreLoginEvent} of a login the asynchronous pre-login let go
     * on: CraftBukkit runs it on the main thread when it has listeners, so its handlers run in this
     * callback under the layer's lock, and their calls reach the worlds as a main thread's do.
     */
    private static int legacy(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            MemorySegment e = header.reinterpret(SoulEvents.LoginEvent.SIZE);
            if (e.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0) {
                Component refused = legacyRefusal(
                        Events.uuid(e, SoulEvents.LoginEvent.player),
                        Events.str(e, SoulEvents.LoginEvent.name),
                        Events.str(e, SoulEvents.LoginEvent.address));
                if (refused != null) {
                    e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                    Events.setText(
                            e.get(ADDRESS, SoulEvents.LoginEvent.message_out),
                            Texts.json(refused),
                            SoulCore.TEXT_FORMAT_JSON);
                }
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Pre-login dispatch failed: " + Native.trace(t));
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        try {
            boolean profiles = NativeProps.hasEvents35();
            MemorySegment e = header.reinterpret(SoulEvents.LoginEvent.SIZE);
            UUID id = Events.uuid(e, SoulEvents.LoginEvent.player);
            PlayerProfile profile = VProfile.create(id, Events.str(e, SoulEvents.LoginEvent.name));
            if (profiles) {
                VProfile.readProperties(profile, Events.str(e, SoulEvents.LoginEvent.properties));
            }
            String before = VProfile.json(profile);
            PlayerProfile[] after = {profile};
            Component refusal = refusal(profile, Events.str(e, SoulEvents.LoginEvent.address), hostname(e), after);
            if (refusal != null) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                Events.setText(
                        e.get(ADDRESS, SoulEvents.LoginEvent.message_out),
                        Texts.json(refusal),
                        SoulCore.TEXT_FORMAT_JSON);
            } else if (profiles) {
                // Paper logs the player in with the profile the handlers left (setPlayerProfile or
                // changed in place), for this connection.
                String changed = VProfile.json(after[0]);
                if (!changed.equals(before)) {
                    Events.setText(
                            e.get(ADDRESS, SoulEvents.LoginEvent.profile_out), changed, SoulCore.TEXT_FORMAT_PLAIN);
                }
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Pre-login dispatch failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    /**
     * The address and port the client connected to as its handshake sent them (as on Paper with the
     * query clients since 26.4 append), empty when the server does not tell.
     */
    static String hostname(MemorySegment e) {
        if (NativeProps.hasEvents46()) {
            return Events.str(e, SoulEvents.LoginEvent.handshake_host);
        }
        return NativeProps.hasEvents18() ? Events.str(e, SoulEvents.LoginEvent.hostname) : "";
    }

    /**
     * Paper's {@code AsyncPlayerPreLoginEvent} with the login's connection and handshake host: the
     * refusal message, or null when the login goes on.
     */
    static Component preLogin(String name, InetAddress inet, UUID id, PlayerProfile profile, String hostname) {
        return preLogin(name, inet, id, profile, hostname, new PlayerProfile[1]);
    }

    /** {@link #preLogin}; {@code after[0]} is the profile the handlers left the event with. */
    static Component preLogin(
            String name, InetAddress inet, UUID id, PlayerProfile profile, String hostname, PlayerProfile[] after) {
        VLoginConnection connection = new VLoginConnection(profile, inet, hostname);
        AsyncPlayerPreLoginEvent pre = new AsyncPlayerPreLoginEvent(
                name, inet, new java.net.InetSocketAddress(inet, 0), id, false, profile, hostname, connection);
        Layer.server.pluginManager.fire(pre);
        after[0] = pre.getPlayerProfile();
        if (pre.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return pre.kickMessage();
        }
        return connection.kick();
    }

    private static volatile boolean forwardingWarned;

    /**
     * Paper's {@code PlayerHandshakeEvent} of a login (before its pre-login, as Paper fires it after the
     * handshake): the fail message when a listener let the handshake fail, else null. Forwarding data a
     * listener sets (a proxy's player address, id and properties) is not taken over: the server takes a
     * proxy's forwarding from its own settings.
     */
    static Component handshake(String address, String hostname) {
        if (!Events.listens(com.destroystokyo.paper.event.player.PlayerHandshakeEvent.class)) {
            return null;
        }
        int colon = hostname.lastIndexOf(':');
        String host = colon > 0 ? hostname.substring(0, colon) : hostname;
        var event = new com.destroystokyo.paper.event.player.PlayerHandshakeEvent(host, address, true);
        Layer.server.pluginManager.fire(event);
        if (event.isCancelled()) {
            return null;
        }
        if (event.isFailed()) {
            return event.failMessage();
        }
        if (!forwardingWarned
                && (event.getServerHostname() != null
                        || event.getSocketAddressHostname() != null
                        || event.getUniqueId() != null
                        || event.getPropertiesJson() != null)) {
            forwardingWarned = true;
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "A plugin's PlayerHandshakeEvent set proxy forwarding data: it is not used,"
                            + " the server takes a proxy's forwarding from its own settings");
        }
        return null;
    }

    /** Runs the pre-login listeners of a login: the refusal message, or null to let it go on. */
    static Component refusal(UUID id, String name, String address, String hostname) {
        return refusal(VProfile.create(id, name), address, hostname, new PlayerProfile[1]);
    }

    /**
     * {@link #refusal(UUID, String, String, String)} of a login with {@code profile} (its id, name
     * and properties); {@code after[0]} is the profile the player logs in with.
     */
    @SuppressWarnings("deprecation")
    static Component refusal(PlayerProfile profile, String address, String hostname, PlayerProfile[] after) {
        UUID id = profile.getId();
        String name = profile.getName();
        after[0] = profile;
        InetAddress inet;
        try {
            inet = InetAddress.getByName(address.isEmpty() ? "127.0.0.1" : address);
        } catch (java.net.UnknownHostException ex) {
            inet = InetAddress.getLoopbackAddress();
        }
        Component failed = handshake(address.isEmpty() ? "127.0.0.1" : address, hostname);
        if (failed != null) {
            return failed;
        }
        if (Events.listens(AsyncPlayerPreLoginEvent.class)) {
            Component refused = preLogin(name, inet, id, profile, hostname, after);
            if (refused != null) {
                return refused;
            }
        }
        return legacyOnMain ? null : legacyRefusal(id, name, inet);
    }

    /** {@link #legacyRefusal(UUID, String, InetAddress)} of the login's address text. */
    private static Component legacyRefusal(UUID id, String name, String address) {
        return legacyRefusal(id, name, inet(address));
    }

    /** Bukkit's deprecated {@code PlayerPreLoginEvent}: the refusal message, or null. */
    @SuppressWarnings("deprecation")
    private static Component legacyRefusal(UUID id, String name, InetAddress inet) {
        if (!Events.listens(PlayerPreLoginEvent.class)) {
            return null;
        }
        PlayerPreLoginEvent pre = new PlayerPreLoginEvent(name, inet, id);
        Layer.server.pluginManager.fire(pre);
        if (pre.getResult() != PlayerPreLoginEvent.Result.ALLOWED) {
            return pre.kickMessage() == null
                    ? Component.translatable("multiplayer.disconnect.generic")
                    : pre.kickMessage();
        }
        return null;
    }

    private static InetAddress inet(String address) {
        try {
            return InetAddress.getByName(address.isEmpty() ? "127.0.0.1" : address);
        } catch (java.net.UnknownHostException ex) {
            return InetAddress.getLoopbackAddress();
        }
    }
}
