package org.openbukkit;

import org.bukkit.configuration.ConfigurationSection;

/**
 * The dimensions the server owner closed. Paper has {@code misc.enable-nether} and
 * {@code misc.enable-end} in config/paper-global.yml and moves {@code allow-nether} of
 * server.properties and {@code settings.allow-end} of bukkit.yml there; the host moves nothing and
 * does not load a dimension either file closes.
 */
record ClosedDimensions(boolean nether, boolean end) {
    static ClosedDimensions of(ConfigurationSection bukkit, ConfigurationSection paper, String allowNether) {
        return new ClosedDimensions(
                !paper.getBoolean("misc.enable-nether", true) || !allowNether.equals("true"),
                !paper.getBoolean("misc.enable-end", true) || !bukkit.getBoolean("settings.allow-end", true));
    }
}
