// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.RegisteredListener;

/**
 * The login's connection and the configuration connection a joining player is checked with
 * again report the same address, as on Paper where both are the one channel: plugins tell the
 * connections of a login apart by it (AuthMe keys its pending logins by {@code getAddress()}
 * and turned every player away as "already playing" when they differed).
 */
final class SelfTestLoginAddress {
    private SelfTestLoginAddress() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static void run() throws Exception {
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestLoginAddress.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        List<String> seen = new ArrayList<>();
        var handlers = PlayerConnectionValidateLoginEvent.getHandlerList();
        var listener = new RegisteredListener(
                new org.bukkit.event.Listener() {},
                (l, event) -> seen.add(String.valueOf(((PlayerConnectionValidateLoginEvent) event)
                        .getConnection()
                        .getAddress())),
                EventPriority.LOW,
                plugin,
                false);
        handlers.register(listener);
        UUID id = UUID.randomUUID();
        try {
            InetSocketAddress socket = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0);
            String login =
                    String.valueOf(new VLoginConnection(VProfile.create(id, "Alex"), socket, "", null).getAddress());
            Layer.server.pending(id, "Alex").loginAddress(socket);
            check(
                    socket.equals(Layer.server.joining(id).getAddress()),
                    "the logging-in player reports its login connection's address");
            check(ClientEvents.joinChecks(id, "Alex") == null, "the join check lets the player in");
            check(
                    seen.equals(List.of(login)),
                    "the join check's connection reports the login's address " + login + ", not " + seen);
        } finally {
            Layer.server.dropPending(id);
            handlers.unregister(listener);
        }
    }
}
