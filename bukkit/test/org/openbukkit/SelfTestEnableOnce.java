// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.StringReader;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.java.JavaPluginLoader;

/**
 * A STARTUP generator plugin whose enabling failed at start is not enabled a second time when a
 * world asks for its generator later, as on Paper (each plugin is enabled once): the world gets no
 * generator from it.
 */
final class SelfTestEnableOnce {
    private SelfTestEnableOnce() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** A plugin whose {@code onEnable} always throws. */
    static final class Failing extends JavaPlugin {
        int enables;

        @SuppressWarnings("deprecation")
        Failing(PluginDescriptionFile description) {
            super(
                    new JavaPluginLoader(Layer.server),
                    description,
                    new File("enable-once"),
                    new File("enable-once.jar"));
        }

        @Override
        public void onEnable() {
            enables++;
            throw new IllegalStateException("fails on purpose");
        }
    }

    /** A plugin with a generator of its own. */
    abstract static class Generating extends JavaPlugin {
        @Override
        public ChunkGenerator getDefaultWorldGenerator(String world, String id) {
            return null;
        }
    }

    /** One that inherits it. */
    abstract static class Inheriting extends Generating {}

    /** Enables the plugin; without a server, up to telling the host its plugin list. */
    private static void enable(JavaPlugin plugin) {
        try {
            Layer.server.pluginManager.enablePlugin(plugin);
        } catch (UnsupportedOperationException e) {
            // no host to tell: the plugin is already disabled again
        }
    }

    static void run() throws Exception {
        check(
                Generators.offers(Generating.class)
                        && Generators.offers(Inheriting.class)
                        && !Generators.offers(Failing.class),
                "only plugins with a generator of their own are listed as generators");
        // the service classes a plugin needs, made as Layer.load makes them
        Impl.of(VBridge.class);
        Impl.of(VPluginLoader.class);
        Failing plugin = new Failing(new PluginDescriptionFile(new StringReader(
                "name: FailingGenerator\nversion: '1'\nload: STARTUP\nmain: " + Failing.class.getName() + "\n")));
        Layer.server.pluginManager.instances.loadPlugin(plugin);
        try {
            enable(plugin);
            ChunkGenerator generator = null;
            try {
                generator = Generators.fromPlugin("plots", "FailingGenerator");
            } catch (UnsupportedOperationException e) {
                // enabled again, up to the host's plugin list (as below)
            }
            check(
                    plugin.enables == 1 && !plugin.isEnabled() && generator == null,
                    "a generator plugin that failed to enable is not enabled again for a world");
        } finally {
            Layer.server.pluginManager.instances.forget(plugin);
        }
    }
}
