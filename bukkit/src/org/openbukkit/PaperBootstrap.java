// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.bootstrap.PluginProviderContext;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration;
import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.ClassPathLibrary;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The {@code loader} and {@code bootstrapper} of a {@code paper-plugin.yml}: the loader adds the
 * plugin's libraries (Maven artifacts, jars) to its class path; the bootstrapper runs before the
 * plugin exists and may create it. Lifecycle handlers it registers (commands) are handed to the
 * plugin's once the plugin exists.
 */
final class PaperBootstrap {
    private final PluginBootstrap bootstrapper;
    private final Context context;

    private PaperBootstrap(PluginBootstrap bootstrapper, Context context) {
        this.bootstrapper = bootstrapper;
        this.context = context;
    }

    /** A plugin's context as Paper gives it to loaders and bootstrappers. */
    private record Context(
            PluginDescriptionFile meta,
            Path data,
            ComponentLogger logger,
            Path source,
            List<LifecycleEventHandlerConfiguration<?>> handlers)
            implements BootstrapContext {
        @Override
        public PluginMeta getConfiguration() {
            return meta;
        }

        @Override
        public PluginMeta getPluginMeta() {
            return meta;
        }

        @Override
        public Path getDataDirectory() {
            return data;
        }

        @Override
        public ComponentLogger getLogger() {
            return logger;
        }

        @Override
        public Path getPluginSource() {
            return source;
        }

        @Override
        public LifecycleEventManager<BootstrapContext> getLifecycleManager() {
            return handlers::add;
        }
    }

    private static Context context(File jar, PluginDescriptionFile description, File data) {
        return new Context(
                description,
                data.toPath(),
                ComponentLogger.logger(description.getName()),
                jar.toPath(),
                new ArrayList<>());
    }

    /**
     * What a plugin's loader adds to its class path: the class loader of its libraries (null when
     * none), and the jars its own class loader searches after the plugin's.
     */
    record Classpath(ClassLoader libraries, List<Path> jars) {}

    /**
     * The class path the plugin's loader asks for, resolved as Paper does: each library registers
     * its paths. The loader class comes from the jar alone.
     */
    static Classpath classpath(File jar, PluginDescriptionFile description, File data, String loaderClass)
            throws Exception {
        Context context = context(jar, description, data);
        List<Path> paths = new ArrayList<>();
        List<Path> jars = new ArrayList<>();
        try (URLClassLoader own = new LoaderClassLoader(
                description.getName() + "-loader",
                new URL[] {jar.toURI().toURL()},
                PaperBootstrap.class.getClassLoader())) {
            PluginLoader loader = Class.forName(loaderClass, true, own)
                    .asSubclass(PluginLoader.class)
                    .getDeclaredConstructor()
                    .newInstance();
            List<ClassPathLibrary> wanted = new ArrayList<>();
            loader.classloader(new PluginClasspathBuilder() {
                @Override
                public PluginClasspathBuilder addLibrary(ClassPathLibrary library) {
                    wanted.add(library);
                    return this;
                }

                @Override
                public PluginClasspathBuilder addToPluginClasspath(Path path) {
                    if (path == null) {
                        throw new IllegalArgumentException("jar cannot be null");
                    }
                    if (!Files.isRegularFile(path)) {
                        throw new IllegalArgumentException("Could not find jar file at " + path);
                    }
                    jars.add(path);
                    return this;
                }

                @Override
                public PluginProviderContext getContext() {
                    return context;
                }
            });
            for (ClassPathLibrary library : wanted) {
                library.register(paths::add);
            }
        }
        if (paths.isEmpty()) {
            return new Classpath(null, List.copyOf(jars));
        }
        URL[] urls = new URL[paths.size()];
        for (int i = 0; i < urls.length; i++) {
            urls[i] = paths.get(i).toUri().toURL();
        }
        return new Classpath(
                new LoaderClassLoader(
                        description.getName() + "-libraries", urls, PaperBootstrap.class.getClassLoader()),
                List.copyOf(jars));
    }

    /**
     * The library loader of a Paper plugin's {@code PaperPluginClassLoader}: its libraries, else an
     * empty one that sees what the plugin sees, as on Paper (Libby adds jars to it).
     */
    static URLClassLoader libraryLoader(String plugin, ClassLoader libraries) {
        if (libraries instanceof URLClassLoader own) {
            return own;
        }
        return new LoaderClassLoader(
                plugin + "-libraries",
                new URL[0],
                libraries != null ? libraries : PaperBootstrap.class.getClassLoader());
    }

    /**
     * The class loader of a plugin's loader and libraries: a class of the layer like Paper's own,
     * not {@code java.net.URLClassLoader} itself, so that loaders may add jars with a private lookup
     * in it (Iris adds its packed runtime by {@code addURL}; java.base does not open java.net).
     */
    private static final class LoaderClassLoader extends URLClassLoader {
        static {
            registerAsParallelCapable();
        }

        LoaderClassLoader(String name, URL[] urls, ClassLoader parent) {
            super(name, urls, parent);
        }
    }

    /** Runs the plugin's bootstrapper (from its class loader). */
    static PaperBootstrap bootstrap(
            ClassLoader loader, File jar, PluginDescriptionFile description, File data, String bootstrapClass)
            throws Exception {
        PluginBootstrap bootstrapper = Class.forName(bootstrapClass, true, loader)
                .asSubclass(PluginBootstrap.class)
                .getDeclaredConstructor()
                .newInstance();
        Context context = context(jar, description, data);
        withoutServer(() -> bootstrapper.bootstrap(context));
        return new PaperBootstrap(bootstrapper, context);
    }

    /**
     * Runs a bootstrapper as Paper does, before the server exists: {@code Bukkit.getServer()} is
     * null meanwhile. Plugins tell the bootstrap from the plugin phase by it (the CommandAPI).
     */
    static void withoutServer(Runnable body) throws ReflectiveOperationException {
        java.lang.reflect.Field field = org.bukkit.Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object server = field.get(null);
        field.set(null, null);
        try {
            body.run();
        } finally {
            field.set(null, server);
        }
    }

    /** The plugin as the bootstrapper creates it; null for the default (its main class). */
    JavaPlugin createPlugin() {
        return bootstrapper.createPlugin(context);
    }

    /**
     * Whether every handler of the bootstrapper acts once at hand-over, before the data packs load
     * ({@link BootstrapEvents#handles}): the plugin can be created again later without them.
     */
    boolean onlyBeforePacks() {
        for (LifecycleEventHandlerConfiguration<?> config : context.handlers()) {
            if (!(config instanceof PaperCommands.Config<?> c && BootstrapEvents.handles(c.type))) {
                return false;
            }
        }
        return true;
    }

    /** The bootstrapper's lifecycle handlers become the plugin's. */
    void handOver(JavaPlugin plugin) {
        for (LifecycleEventHandlerConfiguration<?> config : context.handlers()) {
            PaperCommands.add(plugin, config);
        }
    }
}
