// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.Listener;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.InvalidPluginException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginLoader;
import org.bukkit.plugin.RegisteredListener;

/**
 * The plugin loader object plugins see ({@code getPluginLoader()}): as on Paper it hands every call
 * to the plugin manager (QualityArmory disables itself through it); loading itself is done by {@link Layer}.
 */
public abstract class VPluginLoader implements PluginLoader {
    public VPluginLoader() {}

    @Override
    public Plugin loadPlugin(File file) throws InvalidPluginException {
        try {
            return Bukkit.getPluginManager().loadPlugin(file);
        } catch (InvalidDescriptionException e) {
            throw new InvalidPluginException(e);
        }
    }

    @Override
    public PluginDescriptionFile getPluginDescription(File file) throws InvalidDescriptionException {
        try (JarFile jar = new JarFile(file)) {
            if (jar.getJarEntry("paper-plugin.yml") != null) {
                throw new InvalidDescriptionException("A Paper plugin has no plugin.yml to read a description from");
            }
            JarEntry yml = jar.getJarEntry("plugin.yml");
            if (yml == null) {
                throw new FileNotFoundException("The jar has no plugin.yml");
            }
            try (InputStream in = jar.getInputStream(yml)) {
                return new PluginDescriptionFile(in);
            }
        } catch (IOException e) {
            throw new InvalidDescriptionException(e);
        }
    }

    @Override
    public Pattern[] getPluginFileFilters() {
        return new Pattern[0];
    }

    @Override
    public Map<Class<? extends Event>, Set<RegisteredListener>> createRegisteredListeners(
            Listener listener, Plugin plugin) {
        return VPluginManager.createRegisteredListeners(listener, plugin);
    }

    @Override
    public void enablePlugin(Plugin plugin) {
        Bukkit.getPluginManager().enablePlugin(plugin);
    }

    @Override
    public void disablePlugin(Plugin plugin) {
        Bukkit.getPluginManager().disablePlugin(plugin);
    }
}
