// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** A plugin that cannot run here (CraftEngine) is refused with one line; the others load without it. */
final class SelfTestNotSupported {
    private SelfTestNotSupported() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    private static void add(Layer layer, Map<String, Layer.Candidate> found, File dir, String entry, String yml)
            throws Exception {
        File jar = new File(dir, found.size() + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            out.putNextEntry(new JarEntry(entry));
            out.write(yml.getBytes(StandardCharsets.UTF_8));
        }
        Layer.Candidate c = layer.describe(jar);
        found.put(c.description().getName(), c);
    }

    static void run() throws Exception {
        File dir = Files.createTempDirectory("not-supported").toFile();
        Layer layer = new Layer();
        for (String entry : new String[] {"plugin.yml", "paper-plugin.yml"}) {
            Map<String, Layer.Candidate> found = new LinkedHashMap<>();
            String rest = "\nversion: 1\nmain: a.Main\napi-version: '1.20'\n";
            add(layer, found, dir, entry, "name: CraftEngine" + rest + "bootstrapper: a.Boot\n");
            add(layer, found, dir, "plugin.yml", "name: Soft" + rest + "softdepend: [CraftEngine]\n");
            add(layer, found, dir, "plugin.yml", "name: Hard" + rest + "depend: [CraftEngine]\n");
            add(layer, found, dir, "plugin.yml", "name: Other" + rest);
            Layer.Candidate refused = found.get("CraftEngine");
            PrintStream err = System.err;
            var log = new ByteArrayOutputStream();
            Map<String, Layer.Candidate> out;
            List<String> order;
            System.setErr(new PrintStream(log, true, StandardCharsets.UTF_8));
            try {
                out = NotSupported.remove(found);
                order = Layer.order(found).stream()
                        .map(c -> c.description().getName())
                        .toList();
            } finally {
                System.setErr(err);
            }
            check(
                    log.toString(StandardCharsets.UTF_8)
                            .lines()
                            .toList()
                            .equals(List.of(
                                    "CraftEngine was not loaded: it adds its own blocks to Minecraft's Java code,"
                                            + " which this server does not have.",
                                    "Could not load 2.jar: it needs the plugin CraftEngine")),
                    "not supported: one line for CraftEngine and the usual one for the plugin that needs it, " + entry);
            check(
                    out.keySet().equals(java.util.Set.of("CraftEngine")) && order.equals(List.of("Soft", "Other")),
                    "not supported: the other plugins load, " + entry);
            boolean thrown = false;
            try {
                layer.create(refused);
            } catch (NotSupported e) {
                thrown = true;
            }
            check(thrown, "not supported: another plugin cannot load it either, " + entry);
        }
    }
}
