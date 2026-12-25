// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.placeholderapi;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.clip.placeholderapi.events.ExpansionRegisterEvent;
import me.clip.placeholderapi.events.ExpansionUnregisterEvent;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * Connects PlaceholderAPI with the server's placeholder contract in both directions, started by
 * the layer when PlaceholderAPI is enabled: every namespace native plugins provide becomes an
 * expansion ({@link NativeExpansion}), and every expansion Paper plugins register becomes a
 * native namespace. A bridge never wraps the other direction's bridge.
 */
public final class PlaceholderBridge implements Listener {
    private PlaceholderBridge() {}

    /** The expansions the layer provides to native plugins, by identifier. */
    private static final Map<String, PlaceholderExpansion> BRIDGED = new ConcurrentHashMap<>();

    /** PlaceholderAPI is enabled: registers the native namespaces and follows its expansions. */
    public static void enable(Plugin placeholderApi) {
        Bukkit.getPluginManager().registerEvents(new PlaceholderBridge(), placeholderApi);
        for (String namespace : NativeServices.foreignNamespaces()) {
            new NativeExpansion(namespace).register();
        }
    }

    /** PlaceholderAPI is disabled: its expansions no longer answer native plugins. */
    public static void disable(Plugin placeholderApi) {
        for (String identifier : BRIDGED.keySet()) {
            NativeServices.withdrawNamespace(identifier);
        }
        BRIDGED.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void registered(ExpansionRegisterEvent e) {
        PlaceholderExpansion expansion = e.getExpansion();
        String identifier = expansion.getIdentifier();
        if (expansion instanceof NativeExpansion || identifier == null) {
            return;
        }
        String key = identifier.toLowerCase(java.util.Locale.ROOT);
        if (NativeServices.provideNamespace(
                key, SoulServices.SERVICE_PRIORITY_NORMAL, (player, params) -> resolve(expansion, player, params))) {
            BRIDGED.put(key, expansion);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void unregistered(ExpansionUnregisterEvent e) {
        PlaceholderExpansion expansion = e.getExpansion();
        String identifier = expansion.getIdentifier();
        if (identifier == null) {
            return;
        }
        String key = identifier.toLowerCase(java.util.Locale.ROOT);
        if (BRIDGED.remove(key, expansion)) {
            NativeServices.withdrawNamespace(key);
        }
    }

    private static String resolve(PlaceholderExpansion expansion, UUID player, String params) {
        OfflinePlayer p = player == null ? null : Bukkit.getOfflinePlayer(player);
        return expansion.onRequest(p, params);
    }
}
