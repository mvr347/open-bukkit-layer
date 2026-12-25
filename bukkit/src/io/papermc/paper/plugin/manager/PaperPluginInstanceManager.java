// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.plugin.manager;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.dependency.MetaDependencyTree;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.InvalidPluginException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.UnknownDependencyException;

/**
 * The loaded plugins, under Paper's name and with Paper's fields: {@code plugins} in load order and
 * {@code lookupNames} by lower-case name and provided name. The layer's plugin manager keeps its
 * plugins here, and plugin managers (PlugManX, GadgetsMenu, BetterStructures' hot swap) take an
 * unloaded plugin out of both by reflection; every lookup reads the fields anew (PlugManX also sets
 * {@code lookupNames}). Enabling, disabling and loading a jar go to the server's plugin manager.
 */
public final class PaperPluginInstanceManager {
    private final List<Plugin> plugins = new ArrayList<>();
    private final Map<String, Plugin> lookupNames = new HashMap<>();
    private final MetaDependencyTree dependencyTree = new MetaDependencyTree();

    public PaperPluginInstanceManager() {}

    public Plugin getPlugin(String name) {
        return lookupNames.get(name.replace(' ', '_').toLowerCase(Locale.ENGLISH));
    }

    public Plugin[] getPlugins() {
        return plugins.toArray(Plugin[]::new);
    }

    public boolean isPluginEnabled(String name) {
        return isPluginEnabled(getPlugin(name));
    }

    public synchronized boolean isPluginEnabled(Plugin plugin) {
        return plugin != null && plugins.contains(plugin) && plugin.isEnabled();
    }

    /** Registers a created plugin under its name and the names it provides. */
    public void loadPlugin(Plugin provided) {
        PluginMeta meta = provided.getPluginMeta();
        plugins.add(provided);
        lookupNames.put(meta.getName().toLowerCase(Locale.ENGLISH), provided);
        for (String name : meta.getProvidedPlugins()) {
            lookupNames.putIfAbsent(name.toLowerCase(Locale.ENGLISH), provided);
        }
        dependencyTree.add(meta);
    }

    /** Loads a plugin jar at run time as {@code PluginManager.loadPlugin} does (not a Paper plugin). */
    public Plugin loadPlugin(Path path) throws InvalidPluginException, UnknownDependencyException {
        try {
            return Bukkit.getPluginManager().loadPlugin(path.toFile());
        } catch (InvalidDescriptionException e) {
            throw new InvalidPluginException(e);
        }
    }

    public void enablePlugin(Plugin plugin) {
        Bukkit.getPluginManager().enablePlugin(plugin);
    }

    public void disablePlugin(Plugin plugin) {
        Bukkit.getPluginManager().disablePlugin(plugin);
    }

    public boolean hasDependency(String pluginIdentifier) {
        return getPlugin(pluginIdentifier) != null;
    }

    public boolean isTransitiveDepend(PluginMeta plugin, PluginMeta depend) {
        return dependencyTree.isTransitiveDependency(plugin, depend);
    }

    /** The layer: takes a plugin out of the lists (it loads again later or an admin unloaded it). */
    public void forget(Plugin plugin) {
        plugins.remove(plugin);
        lookupNames.values().removeIf(p -> p == plugin);
        dependencyTree.remove(plugin.getPluginMeta());
    }

    public void clearPlugins() {
        for (Plugin p : plugins) {
            dependencyTree.remove(p.getPluginMeta());
        }
        plugins.clear();
        lookupNames.clear();
    }
}
