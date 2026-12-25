// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.plugin.entrypoint.classloader;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.VPluginClassLoader;

/**
 * The class loader of a Paper plugin ({@code paper-plugin.yml}), under Paper's name: plugins tell a
 * Paper plugin by its loader's class, and Libby's {@code PaperLibraryManager} (Sonar,
 * AdvancedServerList, NobleWhitelist) adds the libraries it downloads to the {@code libraryLoader}
 * it reads by reflection, and spark maps a class to its plugin through {@code loadedJavaPlugin}. The loader looks up classes as every plugin's loader does
 * ({@link VPluginClassLoader}), its libraries in {@code libraryLoader}.
 */
public class PaperPluginClassLoader extends VPluginClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** The plugin's libraries (empty without any); Paper's field name. */
    private final URLClassLoader libraryLoader;

    /** The plugin once it was created in this loader; Paper's field name. */
    private JavaPlugin loadedJavaPlugin;

    public PaperPluginClassLoader(
            File file,
            PluginDescriptionFile description,
            File dataFolder,
            Logger logger,
            ClassLoader parent,
            URLClassLoader libraryLoader,
            List<Path> pluginClasspath)
            throws java.net.MalformedURLException {
        super(file, description, dataFolder, logger, parent, libraryLoader, pluginClasspath);
        this.libraryLoader = libraryLoader;
    }

    @Override
    public void init(JavaPlugin plugin) {
        loadedJavaPlugin = plugin;
        super.init(plugin);
    }
}
