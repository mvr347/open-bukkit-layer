// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** The load order of plugins whose soft dependencies form a cycle. */
final class SelfTestLoadOrder {
    private SelfTestLoadOrder() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    private static void add(Layer layer, Map<String, Layer.Candidate> found, File dir, String name, String rest)
            throws Exception {
        File jar = new File(dir, found.size() + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            out.putNextEntry(new JarEntry("plugin.yml"));
            out.write(("name: " + name + "\nversion: 1\nmain: a.Main\napi-version: '1.20'\n" + rest)
                    .getBytes(StandardCharsets.UTF_8));
        }
        found.put(name, layer.describe(jar));
    }

    static void run() throws Exception {
        File dir = Files.createTempDirectory("load-order").toFile();
        Layer layer = new Layer();
        Map<String, Layer.Candidate> found = new LinkedHashMap<>();
        // Above the cycle in file order, and only depending on it.
        add(layer, found, dir, "User", "depend: [Hunt]\n");
        // Hunt needs Clans; Clans only prefers to come after Hunt.
        add(layer, found, dir, "Hunt", "depend: [Clans]\n");
        add(layer, found, dir, "Clans", "softdepend: [Hunt]\n");
        List<String> order = Layer.order(found).stream()
                .map(c -> c.description().getName())
                .toList();
        check(order.equals(List.of("Clans", "Hunt", "User")), "load order with a cycle: " + order);
    }
}
