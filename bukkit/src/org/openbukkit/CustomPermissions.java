// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.permissions.Permission;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/**
 * The server's own permissions file ({@code permissions.yml}), as Paper reads it: permissions with
 * their default, description and children. They are registered before the plugins' own
 * ({@code misc.load-permissions-yml-before-plugins}, on by default), so an entry replaces what a
 * plugin or the server declares under the same name.
 */
final class CustomPermissions {
    private CustomPermissions() {}

    private static final File PAPER_GLOBAL = new File("config/paper-global.yml");

    /** Whether the file comes before the plugins' permissions, else after the server's own. */
    static boolean beforePlugins() {
        return ConfigFiles.load(PAPER_GLOBAL).getBoolean("misc.load-permissions-yml-before-plugins", true);
    }

    /** Paper's setting; without it {@code bukkit.yml}'s, which Paper moves there. */
    static File file() {
        String bukkit = ConfigFiles.load(VServer.BUKKIT_YML).getString("settings.permissions-file", "permissions.yml");
        return new File(ConfigFiles.load(PAPER_GLOBAL).getString("misc.permissions-file", bukkit));
    }

    /** Registers the file's permissions; nothing without a file. */
    static void load() {
        load(file(), Layer.server.getLogger());
    }

    static void load(File file, Logger log) {
        if (!file.isFile()) {
            return;
        }
        Map<?, ?> entries;
        try (InputStream in = new FileInputStream(file)) {
            entries = (Map<?, ?>) new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        } catch (FileNotFoundException e) {
            return;
        } catch (MarkedYAMLException e) {
            log.log(Level.WARNING, "Server permissions file " + file + " is not valid YAML: " + e);
            return;
        } catch (Exception e) {
            log.log(Level.WARNING, "Server permissions file " + file + " is not valid YAML.", e);
            return;
        }
        if (entries == null) {
            log.log(Level.INFO, "Server permissions file " + file + " is empty, ignoring it");
            return;
        }
        for (Permission permission : Permission.loadPermissions(
                entries, "Permission node '%s' in " + file + " is invalid", Permission.DEFAULT_PERMISSION)) {
            try {
                Layer.server.pluginManager.addPermission(permission);
            } catch (IllegalArgumentException e) {
                log.log(Level.SEVERE, "Permission in " + file + " was already defined", e);
            }
        }
    }
}
