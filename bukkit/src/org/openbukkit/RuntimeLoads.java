// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.plugin.InvalidPluginException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.UnknownDependencyException;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Plugin jars another plugin loads while the server runs or loads ({@code PluginManager.loadPlugin},
 * {@code loadPlugins}), as on Paper: each is created with its own class loader (its classes are
 * visible to every plugin, as those of the plugins found at start), registered and its {@code onLoad}
 * runs at once; it is not enabled here. Loaded during the load phase, it is enabled with the others
 * in load order; loaded later, the caller enables it ({@code PluginManager.enablePlugin}). Paper
 * plugins ({@code paper-plugin.yml}) cannot be loaded at run time, as on Paper.
 */
final class RuntimeLoads {
    private RuntimeLoads() {}

    /** One plugin jar: the plugin, or null when the file is no plugin. */
    static Plugin loadOne(File file) throws InvalidPluginException, UnknownDependencyException {
        Layer.Candidate c = describe(file);
        if (c == null) {
            return null;
        }
        List<String> missing = new ArrayList<>();
        for (String d : c.description().getDepend()) {
            if (Layer.server.pluginManager.getPlugin(d) == null) {
                missing.add(d);
            }
        }
        if (!missing.isEmpty()) {
            throw new UnknownDependencyException(missing, c.description().getFullName());
        }
        Layer.Created created;
        try {
            created = Layer.instance.create(c);
        } catch (Throwable t) {
            throw new InvalidPluginException(t);
        }
        found(c);
        onLoad(created);
        return created.plugin();
    }

    /** Several plugin jars in dependency order; those that fail are logged and left out. */
    static List<Plugin> load(List<File> files) {
        Map<String, Layer.Candidate> batch = new LinkedHashMap<>();
        for (File file : files) {
            try {
                Layer.Candidate c = describe(file);
                if (c != null && batch.putIfAbsent(c.description().getName(), c) != null) {
                    throw new InvalidPluginException(
                            "Ambiguous plugin name " + c.description().getName());
                }
            } catch (Throwable t) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not load " + file.getName() + ": " + Native.trace(t));
            }
        }
        Set<String> present = new HashSet<>();
        for (Plugin p : Layer.server.pluginManager.getPlugins()) {
            present.add(p.getName());
            present.addAll(p.getPluginMeta().getProvidedPlugins());
        }
        List<Layer.Created> created = new ArrayList<>();
        for (Layer.Candidate c : Layer.order(batch, present)) {
            try {
                created.add(Layer.instance.create(c));
                found(c);
            } catch (NotSupported e) {
                e.log();
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR, "Could not load " + c.file().getName() + ": " + Native.trace(t));
            }
        }
        List<Plugin> out = new ArrayList<>();
        for (Layer.Created p : created) {
            onLoad(p);
            out.add(p.plugin());
        }
        return out;
    }

    /** The description of a jar to load now; null when it is no plugin. */
    private static Layer.Candidate describe(File file) throws InvalidPluginException {
        if (!file.isFile()) {
            throw new InvalidPluginException(new java.io.FileNotFoundException(file.getPath() + " does not exist"));
        }
        Layer.Candidate c;
        try {
            c = Layer.instance.describe(file);
        } catch (Exception e) {
            throw new InvalidPluginException(e);
        }
        if (c == null) {
            return null;
        }
        if (c.paper()) {
            throw new InvalidPluginException("Cannot register paper plugins during runtime!");
        }
        if (Layer.server.pluginManager.getPlugin(c.description().getName()) != null) {
            throw new InvalidPluginException("Plugin " + c.description().getName() + " is already loaded");
        }
        return c;
    }

    /** Listed like the plugins found at start ({@code /plugins}, disabled until enabled). */
    private static void found(Layer.Candidate c) {
        Layer.server.pluginManager.found.putIfAbsent(c.description().getName(), c);
    }

    /** Runs the plugin's {@code onLoad}; a failure is logged and the plugin stays loaded, as on Paper. */
    private static void onLoad(Layer.Created created) {
        try {
            Layer.instance.onLoad(created);
        } catch (Throwable t) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Error initializing plugin '" + created.candidate().file().getName() + "' in folder '"
                            + created.candidate().file().getParent() + "' (Is it up to date?): " + Native.trace(t));
        }
    }
}
