// SPDX-License-Identifier: GPL-3.0-only
package org.spigotmc;

import java.io.File;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Present as on Paper and Spigot, where it is the server's spigot.yml: plugins look this class up
 * by name to tell Spigot-based servers from CraftBukkit (DeluxeHub, ItemEdit) and read its
 * {@link #config} and {@link #bungee}. The layer's configuration is Soulshale's.
 */
public final class SpigotConfig {
    private SpigotConfig() {}

    /**
     * spigot.yml in the server folder (empty when there is none); {@code settings.bungeecord} is also on
     * when only soulshale.toml says so.
     */
    public static YamlConfiguration config = org.openbukkit.ProxySettings.spigot(new File("spigot.yml"));

    /** {@code settings.bungeecord} of {@link #config}. */
    public static boolean bungee = config.getBoolean("settings.bungeecord");
}
