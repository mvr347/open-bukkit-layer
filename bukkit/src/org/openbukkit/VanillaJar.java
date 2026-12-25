// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Files of the Vanilla server jar the server runs with (the data of the built-in data pack), for
 * what plugins ask before the server has loaded its data packs (bootstrap events) and for the
 * built-in feature packs. The jar is read on demand; nothing stays cached but the small metadata.
 */
final class VanillaJar {
    private VanillaJar() {}

    private static Map<String, byte[]> meta;

    /** The entries of the server jar whose names {@code wanted} accepts; empty when the server has no jar. */
    static Map<String, byte[]> read(Predicate<String> wanted) {
        try {
            return readChecked(wanted);
        } catch (IOException | IllegalStateException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not read the Minecraft server jar: " + e);
            return Map.of();
        }
    }

    static Map<String, byte[]> readChecked(Predicate<String> wanted) throws IOException {
        Map<String, byte[]> out = new HashMap<>();
        var s = Native.scratch();
        MemorySegment buf = s.strBuf(4096);
        int status = SoulHosting.vanilla_server_jar(Native.plugin, buf);
        if (status == SoulCore.STATUS_NOT_FOUND) return out;
        if (status != SoulCore.STATUS_OK) throw new IOException("Cannot locate server jar (" + status + ")");
        try (ZipFile jar = new ZipFile(Native.string(buf, true))) {
            ZipEntry inner = null;
            for (Enumeration<? extends ZipEntry> e = jar.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                if (entry.getName().startsWith("META-INF/versions/")
                        && entry.getName().endsWith(".jar")) {
                    inner = entry;
                } else if (wanted.test(entry.getName())) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        out.put(entry.getName(), in.readAllBytes());
                    }
                }
            }
            if (inner != null) {
                try (ZipInputStream in = new ZipInputStream(jar.getInputStream(inner))) {
                    for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                        if (!entry.isDirectory() && wanted.test(entry.getName())) {
                            out.put(entry.getName(), in.readAllBytes());
                        }
                    }
                }
            }
        }
        return out;
    }

    /** {@code version.json} and the built-in packs' {@code pack.mcmeta}s (read once). */
    private static synchronized Map<String, byte[]> meta() {
        if (meta == null) {
            meta = read(n -> n.equals("version.json")
                    || n.startsWith("data/minecraft/datapacks/") && n.endsWith("/pack.mcmeta"));
        }
        return meta;
    }

    /** Mojang's {@code version.json}; null when the server has no jar. */
    static byte[] versionJson() {
        return meta().get("version.json");
    }

    /** A JSON file of the jar; null when missing or broken. */
    static JsonElement json(Map<String, byte[]> files, String name) {
        byte[] b = files.get(name);
        if (b == null) {
            return null;
        }
        try {
            return JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The built-in feature packs by name, with their {@code pack.mcmeta}. */
    static Map<String, JsonObject> featurePacks() {
        Map<String, JsonObject> out = new java.util.TreeMap<>();
        for (String name : meta().keySet()) {
            if (name.endsWith("/pack.mcmeta")) {
                String pack =
                        name.substring("data/minecraft/datapacks/".length(), name.length() - "/pack.mcmeta".length());
                if (json(meta(), name) instanceof JsonObject o) {
                    out.put(pack, o);
                }
            }
        }
        return out;
    }

    /** The data pack format of this game version (major, minor); {0, 0} when unknown. */
    static int[] dataPackFormat() {
        if (json(meta(), "version.json") instanceof JsonObject v && v.get("pack_version") instanceof JsonElement p) {
            if (p.isJsonObject()) {
                JsonObject o = p.getAsJsonObject();
                if (o.has("data_major")) {
                    return new int[] {
                        o.get("data_major").getAsInt(),
                        o.has("data_minor") ? o.get("data_minor").getAsInt() : 0
                    };
                }
                if (o.has("data")) {
                    return new int[] {o.get("data").getAsInt(), 0};
                }
            } else if (p.isJsonPrimitive()) {
                return new int[] {p.getAsInt(), 0};
            }
        }
        return new int[] {0, 0};
    }
}
