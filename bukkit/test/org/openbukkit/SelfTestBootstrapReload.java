// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.File;
import org.bukkit.plugin.PluginDescriptionFile;

/**
 * A plugin with a bootstrapper loads again after the data packs (TARDIS reads tags when it is
 * created) only when all its bootstrap handlers act before them, so none is lost or doubled.
 */
final class SelfTestBootstrapReload {
    private SelfTestBootstrapReload() {}

    /** Registers only a data pack discovery handler (TARDIS). */
    public static final class PacksOnly implements PluginBootstrap {
        @Override
        public void bootstrap(BootstrapContext context) {
            context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, e -> {});
        }
    }

    /** Also registers commands, which need the plugin later. */
    public static final class WithCommands implements PluginBootstrap {
        @Override
        public void bootstrap(BootstrapContext context) {
            context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, e -> {});
            context.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, e -> {});
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok: " + what);
    }

    static void run() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("bootstrap-reload").toFile();
        var description = new PluginDescriptionFile("BootstrapReload", "1", "x.Main");
        ClassLoader loader = SelfTestBootstrapReload.class.getClassLoader();
        check(
                PaperBootstrap.bootstrap(loader, dir, description, dir, PacksOnly.class.getName())
                        .onlyBeforePacks(),
                "a bootstrapper with only pack handlers can load its plugin again (TARDIS)");
        check(
                !PaperBootstrap.bootstrap(loader, dir, description, dir, WithCommands.class.getName())
                        .onlyBeforePacks(),
                "a bootstrapper with command handlers keeps its plugin's first creation");
    }
}
