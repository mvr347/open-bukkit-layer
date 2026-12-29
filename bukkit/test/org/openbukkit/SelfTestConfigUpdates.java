// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** A plugin update brings its new settings into the owner's files. */
final class SelfTestConfigUpdates {
    private SelfTestConfigUpdates() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("config updates: " + what);
        }
    }

    private static Path jar(Path dir, String name, String config) throws Exception {
        Path jar = dir.resolve(name);
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("config.yml"));
            out.write(config.getBytes(StandardCharsets.UTF_8));
        }
        return jar;
    }

    static void run() throws Exception {
        Path dir = Files.createTempDirectory("configs");
        Path data = Files.createDirectories(dir.resolve("data"));
        Path shipped = dir.resolve("shipped");
        Path own = data.resolve("config.yml");
        String first = """
                config-version: 1
                price: 10
                delay: 5
                gone: 1
                perms:
                  shop.use: true
                """;
        String owners = """
                # mine
                config-version: 1
                price: 10
                delay: 99
                perms:
                  shop.use: true
                """;
        Files.writeString(own, owners);
        ConfigUpdates.apply("Shop", jar(dir, "a.jar", first).toFile(), data, shipped);
        check(Files.readString(own).equals(owners), "the first run only keeps the jar's files");

        ConfigUpdates.apply("Shop", jar(dir, "b.jar", """
                config-version: 2
                price: 20
                delay: 7
                gone: 1
                perms:
                  shop.use: true
                  shop.admin: false
                # the new part
                sound:
                  name: ding
                """).toFile(), data, shipped);
        var merged = ConfigUpdates.parse(Files.readString(own));
        check(merged.getInt("price") == 20, "an untouched default follows the new one");
        check(merged.getInt("delay") == 99, "the owner's value stays");
        check(merged.getInt("config-version") == 1, "a version key is the plugin's");
        check(!merged.contains("gone"), "a removed key stays removed");
        var perms = merged.getConfigurationSection("perms");
        check(perms != null && perms.getKeys(false).equals(java.util.Set.of("shop.use", "shop.admin")), "keys with dots");
        var sound = merged.getConfigurationSection("sound");
        check(sound != null && "ding".equals(sound.getString("name")), "a new section");
        String text = Files.readString(own);
        check(text.contains("# mine") && text.contains("# the new part"), "comments stay: " + text);
        try (var files = Files.walk(shipped.resolve("before"))) {
            check(files.filter(Files::isRegularFile).count() == 1, "the old file is kept");
        }
    }
}
