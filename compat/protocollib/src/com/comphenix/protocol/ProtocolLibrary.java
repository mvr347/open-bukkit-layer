// SPDX-License-Identifier: GPL-3.0-only
package com.comphenix.protocol;

import org.bukkit.plugin.Plugin;
import org.openbukkit.compat.protocollib.OpenBukkitProtocolManager;

/** The entry point of ProtocolLib's API. */
public class ProtocolLibrary {
    public static final String MINIMUM_MINECRAFT_VERSION = "1.8";
    public static final String MAXIMUM_MINECRAFT_VERSION = "26.4.1";
    public static final String MINECRAFT_LAST_RELEASE_DATE = "2026-11-01";

    private static Plugin plugin;
    private static volatile boolean updatesDisabled;

    public ProtocolLibrary() {}

    static void init(Plugin owner) {
        plugin = owner;
    }

    public static Plugin getPlugin() {
        return plugin;
    }

    public static ProtocolManager getProtocolManager() {
        return OpenBukkitProtocolManager.INSTANCE;
    }

    public static void disableUpdates() {
        updatesDisabled = true;
    }

    public static boolean updatesDisabled() {
        return updatesDisabled;
    }
}
