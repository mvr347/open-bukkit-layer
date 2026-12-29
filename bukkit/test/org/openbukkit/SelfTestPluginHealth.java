// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rolling a plugin update back and leaving out a plugin the server hangs in. */
final class SelfTestPluginHealth {
    private SelfTestPluginHealth() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("plugin health: " + what);
        }
    }

    private static PluginHealth update(Path plugins) throws Exception {
        Files.writeString(plugins.resolve("Shop-1.jar"), "old");
        PluginHealth health = new PluginHealth(plugins);
        health.keep("Shop", plugins.resolve("Shop-1.jar"));
        Files.delete(plugins.resolve("Shop-1.jar"));
        Files.writeString(plugins.resolve("Shop-2.jar"), "new");
        health.updated("Shop", "Shop-1.jar", "Shop-2.jar");
        return health;
    }

    /** A start as Layer runs it, on the state of the last one. */
    private static PluginHealth start(Path plugins) {
        PluginHealth health = new PluginHealth(plugins);
        health.countHang();
        health.rollBack();
        return health;
    }

    private static boolean rolledBack(Path plugins) throws Exception {
        return !Files.exists(plugins.resolve("Shop-2.jar"))
                && Files.readString(plugins.resolve("Shop-1.jar")).equals("old");
    }

    static void run() throws Exception {
        Path plugins = Files.createTempDirectory("health");
        update(plugins).started(Set.of(), List.of());
        start(plugins);
        check(rolledBack(plugins), "an update that does not enable goes back");

        plugins = Files.createTempDirectory("health");
        PluginHealth health = update(plugins);
        health.started(Set.of("Shop"), List.of());
        health.hung("Shop");
        start(plugins);
        check(rolledBack(plugins), "an update the server hangs in goes back");

        plugins = Files.createTempDirectory("health");
        health = update(plugins);
        health.started(Set.of("Shop"), List.of());
        health.cleanStop();
        health.hung("Shop");
        start(plugins);
        check(!rolledBack(plugins), "an update that ran to a clean stop stays");

        plugins = Files.createTempDirectory("health");
        for (int run = 0; run < 3; run++) {
            new PluginHealth(plugins).hung("Map");
            health = start(plugins);
        }
        check(health.quarantine(List.of("Map"), 3, Set.of("Map")).isEmpty(), "never-quarantine loads");
        check(health.quarantine(List.of("Map"), 3, Set.of()).equals(List.of("Map")), "three hangs leave it out");
        check(start(plugins).quarantine(List.of("Map"), 3, Set.of()).isEmpty(), "only for one start");

        health = start(plugins);
        health.hung("Map");
        health.recovered();
        check(start(plugins).quarantine(List.of("Map"), 1, Set.of()).isEmpty(), "a recovered hang counts nothing");

        StackTraceElement[] tick = {
            new StackTraceElement("java.lang.Thread", "sleep", null, 1),
            new StackTraceElement("me.map.render.Task", "run", null, 1),
            new StackTraceElement("org.openbukkit.VScheduler", "run", null, 1)
        };
        StackTraceElement[] own = {new StackTraceElement("me.shop.Db", "poll", null, 1)};
        Map<String, String> packages = Map.of("Map", "me.map", "Shop", "me.shop");
        check("Map".equals(PluginHealth.blame(List.of(own, tick), packages)), "the plugin of a server callback");
        check(PluginHealth.blame(List.<StackTraceElement[]>of(own), packages) == null, "not an own thread");
    }
}
