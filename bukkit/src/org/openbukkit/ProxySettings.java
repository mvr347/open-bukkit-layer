// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulData;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.NmsHost;

/**
 * The proxy settings of soulshale.toml as plugins see them. They are in memory only: no file of the
 * server folder gets them, and the secret of the forwarding is never read.
 */
public final class ProxySettings {
    private ProxySettings() {}

    private static final String BUNGEE = "settings.bungeecord";

    /** spigot.yml with {@code settings.bungeecord} on when {@code proxy.bungeecord} is. */
    public static YamlConfiguration spigot(File file) {
        YamlConfiguration yml = ConfigFiles.load(file);
        if (rule("proxy.bungeecord", false)) {
            yml.set(BUNGEE, true);
        }
        return yml;
    }

    /** {@code yml} for writing to {@code file}: with the {@code settings.bungeecord} the file has. */
    static YamlConfiguration forFile(YamlConfiguration yml, File file) throws IOException {
        YamlConfiguration out = new YamlConfiguration();
        try {
            out.loadFromString(yml.saveToString());
        } catch (InvalidConfigurationException e) {
            throw new IOException(e);
        }
        YamlConfiguration there = ConfigFiles.load(file);
        out.set(BUNGEE, there.get(BUNGEE));
        if (!there.contains("settings")
                && out.isConfigurationSection("settings")
                && out.getConfigurationSection("settings").getKeys(false).isEmpty()) {
            out.set("settings", null);
        }
        return out;
    }

    /** What Paper's {@code proxies} section says: with a proxy, the forwarding is BungeeCord's or Velocity's. */
    static NmsHost.ProxySetup setup(boolean proxied, boolean onlineMode) {
        boolean bungee = proxied && rule("proxy.bungeecord", false);
        return new NmsHost.ProxySetup(bungee, proxied && !bungee, rule("proxy.online-mode", true), onlineMode);
    }

    /** As Paper: the server checks the accounts, or the proxy in front of it does. */
    static boolean onlineMode(boolean server, boolean proxied) {
        return server || proxied && rule("proxy.online-mode", true);
    }

    private static boolean rule(String name, boolean fallback) {
        try {
            var key = Native.scratch().str(name);
            String value = Native.readString(buf -> SoulData.server_rule(Native.plugin, key, buf));
            return value == null ? fallback : Boolean.parseBoolean(value.strip());
        } catch (UnsupportedOperationException e) {
            return fallback; // a host without the rules
        }
    }
}
