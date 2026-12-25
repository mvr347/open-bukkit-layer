// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.EntrypointHandler;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.provider.entrypoint.DependencyContext;
import io.papermc.paper.plugin.provider.type.paper.PaperPluginParent;
import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * A plugin jar behind Paper's plugin providers ({@code PluginProvider}): its description, and
 * creating and loading its plugin the way the layer does at start ({@link Layer#create},
 * {@link Layer#onLoad}). The layer registers a provider for every plugin found at start into
 * {@link LaunchEntryPointHandler}, as Paper does; plugin managers (PlugManX) make providers of a jar
 * through {@code FileProviderSource} and load them through the launch storages at run time.
 */
public final class PluginSource {
    private final Layer.Candidate candidate;
    /** The plugin once created; its {@code onLoad} runs in {@link #load}. */
    private Layer.Created created;

    private JarFile jar;

    private PluginSource(Layer.Candidate candidate) {
        this.candidate = candidate;
    }

    /** The plugin of a jar; null when the jar is no plugin. */
    public static PluginSource of(Path jar) throws Exception {
        Layer.Candidate c = Layer.instance.describe(jar.toFile());
        return c == null ? null : new PluginSource(c);
    }

    /** Registers the providers of a plugin found at start into the launch entry points. */
    static void launch(Layer.Candidate c) {
        try {
            register(LaunchEntryPointHandler.INSTANCE, new PluginSource(c));
        } catch (RuntimeException e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "No plugin provider for " + c.description().getName() + ": " + Native.trace(e));
        }
    }

    /**
     * Registers the providers of a plugin as Paper's file provider source does: a Paper plugin's
     * bootstrap provider (when it has a bootstrapper) and its plugin provider, else a Spigot
     * plugin's provider.
     */
    public static void register(EntrypointHandler handler, PluginSource source) {
        if (source.candidate.paper()) {
            PaperPluginParent parent = new PaperPluginParent(source);
            PaperPluginParent.PaperBootstrapProvider bootstrap = null;
            if (parent.shouldCreateBootstrap()) {
                bootstrap = parent.createBootstrapProvider();
                handler.register(Entrypoint.BOOTSTRAPPER, bootstrap);
            }
            handler.register(Entrypoint.PLUGIN, parent.createPluginProvider(bootstrap));
        } else {
            handler.register(Entrypoint.PLUGIN, new SpigotPluginProvider(source));
        }
    }

    public PluginMeta meta() {
        return candidate.description();
    }

    public Path path() {
        return candidate.file().toPath();
    }

    /** The jar, opened at the first call and kept open, as Paper's providers keep it. */
    public synchronized JarFile jar() {
        if (jar == null) {
            try {
                jar = new JarFile(candidate.file());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return jar;
    }

    public ComponentLogger logger() {
        return ComponentLogger.logger(meta().getName());
    }

    /** The required dependencies {@code context} does not have. */
    public List<String> missingDependencies(DependencyContext context) {
        List<String> missing = new ArrayList<>();
        for (String dependency : meta().getPluginDependencies()) {
            if (!context.hasDependency(dependency)) {
                missing.add(dependency);
            }
        }
        return missing;
    }

    /** Whether the plugin has a Paper bootstrapper. */
    public boolean bootstrapper() {
        return candidate.bootstrapper() != null;
    }

    /**
     * Creates the plugin (its class loader, bootstrapper and instance) and registers it, its
     * commands and permissions; it is listed like the plugins found at start. A plugin of the same
     * name that is loaded stays the only one.
     */
    public synchronized JavaPlugin create() throws Exception {
        String name = candidate.description().getName();
        if (created != null || Layer.server.pluginManager.getPlugin(name) != null) {
            throw new org.bukkit.plugin.InvalidPluginException("Plugin " + name + " is already loaded");
        }
        created = Layer.instance.create(candidate);
        Layer.server.pluginManager.found.putIfAbsent(name, candidate);
        return created.plugin();
    }

    /** Runs the {@code onLoad} of the plugin {@link #create} made; a failure is logged, as on Paper. */
    public synchronized void load(JavaPlugin plugin) {
        if (created == null || created.plugin() != plugin) {
            return;
        }
        try {
            Layer.instance.onLoad(created);
        } catch (Throwable t) {
            File file = candidate.file();
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Error initializing plugin '" + file.getName() + "' in folder '" + file.getParent()
                            + "' (Is it up to date?): " + Native.trace(t));
        }
    }

    @Override
    public String toString() {
        return candidate.file().getName();
    }
}
