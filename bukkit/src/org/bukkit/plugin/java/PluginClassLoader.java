// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.plugin.java;

import io.papermc.paper.plugin.provider.entrypoint.DependencyContext;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.openbukkit.VPluginClassLoader;

/**
 * The class loader of a Bukkit plugin ({@code plugin.yml}), under the API's name: it stands in for
 * the API's class, so that a plugin's loader is a {@code PluginClassLoader} as on Paper. Plugins
 * tell a Bukkit plugin by it and read its fields by reflection: spark and ParticleLib map a class
 * to its plugin through {@code plugin}, ViaVersion names a plugin through {@code description},
 * Iris swaps {@code jar} for its unpacked classes (which it also adds to the loader's URLs, where
 * this loader finds them), WorldGuard asks other plugins' loaders for classes through
 * {@code loadClass0}. The lookup itself is every plugin loader's ({@link VPluginClassLoader}).
 */
public final class PluginClassLoader extends VPluginClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    private final PluginDescriptionFile description;
    private final File file;
    /** The plugin's jar; non-final, since plugins replace it (Iris). */
    private JarFile jar;
    /** The plugin once it was created in this loader (Paper's field name). */
    JavaPlugin plugin;

    /** The server's dependency context of the plugin; null: the layer has none of its own. */
    public DependencyContext dependencyContext;

    public PluginClassLoader(
            ClassLoader parent,
            PluginDescriptionFile description,
            File dataFolder,
            File file,
            ClassLoader libraryLoader,
            JarFile jarFile,
            DependencyContext dependencyContext)
            throws IOException, org.bukkit.plugin.InvalidPluginException, java.net.MalformedURLException {
        this(parent, description, dataFolder, file, libraryLoader, jarFile, dependencyContext, List.of());
    }

    /** Also searches {@code pluginClasspath}, the jars the plugin's loader added, after the plugin's. */
    public PluginClassLoader(
            ClassLoader parent,
            PluginDescriptionFile description,
            File dataFolder,
            File file,
            ClassLoader libraryLoader,
            JarFile jarFile,
            DependencyContext dependencyContext,
            List<Path> pluginClasspath)
            throws IOException, org.bukkit.plugin.InvalidPluginException, java.net.MalformedURLException {
        super(file, description, dataFolder, pluginLogger(description), parent, libraryLoader, pluginClasspath);
        this.description = description;
        this.file = file;
        this.jar = jarFile;
        this.dependencyContext = dependencyContext;
    }

    @Override
    public void init(JavaPlugin javaPlugin) {
        initialize(javaPlugin);
    }

    /** Hands the plugin its server, description and folders, once (as {@link #init}). */
    public synchronized void initialize(JavaPlugin javaPlugin) {
        if (javaPlugin == null) {
            throw new IllegalArgumentException("Initializing plugin cannot be null");
        }
        if (javaPlugin.getClass().getClassLoader() != this) {
            throw new IllegalArgumentException("Cannot initialize plugin outside of this class loader");
        }
        if (plugin != null) {
            throw new IllegalArgumentException("Plugin already initialized!");
        }
        plugin = javaPlugin;
        super.init(javaPlugin);
    }

    /** A class as this plugin sees it (Paper's lookup with its switches, see {@link #loadClass(String, boolean, boolean, boolean)}). */
    Class<?> loadClass0(String name, boolean resolve, boolean checkGlobal, boolean checkLibraries)
            throws ClassNotFoundException {
        return loadClass(name, resolve, checkGlobal, checkLibraries);
    }

    @Override
    public void close() throws IOException {
        try {
            super.close();
        } finally {
            // The jar as it is now: a plugin may have swapped it (Iris), as on Paper.
            JarFile current = jar;
            if (current != null) {
                current.close();
            }
        }
    }
}
