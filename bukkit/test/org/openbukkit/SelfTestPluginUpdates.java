// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** New versions of plugins from the update folder: no way of installing them may lose a plugin. */
final class SelfTestPluginUpdates {
    private SelfTestPluginUpdates() {}

    private static Path plugins;

    static void run() throws IOException {
        fresh();
        jar("A.jar", "A", 1);
        jar("Bee-1.jar", "B", 1);
        jar("update/A.jar", "A", 2);
        jar("update/Bee-2.jar", "B", 2);
        jar("update/New.jar", "New", 1);
        Files.createDirectories(plugins.resolve("A"));
        update("update", Set.of());
        expect("replaced", "A", "A.jar=2", "Bee-2.jar=2", "update/New.jar=1");

        fresh();
        jar("A.jar", "A", 1);
        jar("C.jar", "C", 1);
        jar("update/C.jar", "A", 2);
        update("update", Set.of());
        expect("the name of another plugin's jar", "A.jar=2", "C.jar=1");

        fresh();
        jar("A.jar", "A", 1);
        jar("A-2.jar", "A", 1);
        jar("update/A-2.jar", "A", 2);
        update("update", Set.of());
        expect("the plugin's own second jar", "A-2.jar=2", "A.jar=1");

        fresh();
        jar("A.jar", "A", 1);
        jar("update/A.zip", "A", 2);
        update("update", Set.of());
        expect("a name that would not load", "A.jar=2");

        fresh();
        jar("A.jar", "A", 1);
        jar("B.jar", "B", 1);
        jar("update/A.jar", "A", 2);
        jar("update/B.jar", "B", 2);
        Path cut = plugins.resolve("update/A.jar");
        byte[] whole = Files.readAllBytes(cut);
        Files.write(cut, Arrays.copyOf(whole, whole.length / 2));
        Path damaged = plugins.resolve("update/B.jar");
        byte[] bytes = Files.readAllBytes(damaged);
        int data = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("version-2");
        bytes[data] ^= 1;
        Files.write(damaged, bytes);
        update("update", Set.of());
        expect("broken updates", "A.jar=1", "B.jar=1", "update/A.jar=?", "update/B.jar=?");

        fresh();
        jar("A.jar", "A", 1);
        jar("update/A.jar", "A", 2);
        update("", Set.of());
        update("other", Set.of());
        update(".", Set.of());
        update("A.jar", Set.of());
        expect("off or another folder", "A.jar=1", "update/A.jar=2");
        update("update", PluginUpdates.pins("A.jar=" + "0".repeat(64)));
        expect("a jar that is not pinned", "A.jar=1", "update/A.jar=2");
        String hash = PluginUpdates.sha256(plugins.resolve("update/A.jar"));
        update("update", PluginUpdates.pins("\"x, A.jar=" + hash.toUpperCase(java.util.Locale.ROOT) + "\""));
        expect("a pinned jar", "A.jar=2");

        jar("neu/A.jar", "A", 3);
        update("neu", PluginUpdates.pins("\"\""));
        expect("the folder of the setting", "A.jar=3");
    }

    private static void fresh() throws IOException {
        plugins = Files.createTempDirectory("updates");
        Files.createDirectories(plugins.resolve("update"));
    }

    private static void update(String folder, Set<String> pins) throws IOException {
        PluginUpdates.install(plugins, folder, pins, new PluginHealth(Files.createTempDirectory("health")));
    }

    /** A plugin jar whose file {@code v} (stored as it is) tells its version. */
    private static void jar(String file, String plugin, int version) throws IOException {
        Path path = plugins.resolve(file);
        Files.createDirectories(path.getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write(("name: " + plugin + "\nversion: '" + version + "'\nmain: a.B\n").getBytes());
            zip.setLevel(0);
            zip.putNextEntry(new ZipEntry("v"));
            zip.write(("version-" + version).getBytes());
        }
    }

    /** The files (and empty folders) of the plugins folder, each jar with its version. */
    private static void expect(String what, String... files) throws IOException {
        var found = new TreeSet<String>();
        try (var all = Files.walk(plugins)) {
            for (Path p : (Iterable<Path>) all::iterator) {
                String name = plugins.relativize(p).toString().replace('\\', '/');
                if (Files.isRegularFile(p)) {
                    found.add(name + "=" + version(p));
                } else if (!name.isEmpty() && !name.equals("update") && !name.equals("neu")) {
                    found.add(name);
                }
            }
        }
        if (!found.equals(new TreeSet<>(Set.of(files)))) {
            throw new AssertionError("plugin updates, " + what + ": " + found);
        }
    }

    private static String version(Path jar) {
        try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
            String v = new String(zip.getInputStream(zip.getEntry("v")).readAllBytes(), StandardCharsets.UTF_8);
            return v.startsWith("version-") ? v.substring(8) : "?";
        } catch (IOException e) {
            return "?";
        }
    }
}
