// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The Bukkit names the extra worlds got, kept in {@code <level-name>/openbukkit/world-names.yml}.
 * Different keys can have the same name ({@code a:b_c} and {@code a_b:c} are both {@code a_b_c}),
 * and a key does not tell whether such a world exists. Paper refuses the second one; here both load,
 * so the names are kept: each world has its name again after a restart, whichever loads first.
 * The name of a world whose folder is gone is free.
 */
final class KeptWorldNames {
    private record Kept(String name, String folder) {
        boolean exists() {
            return new File(folder).isDirectory();
        }
    }

    private final File file;
    private final Map<String, Kept> names = new LinkedHashMap<>();
    /** Whether the file is broken: it is left as it is. */
    private final boolean broken;

    KeptWorldNames(File file) {
        this.file = file;
        List<Map<?, ?>> worlds = ConfigFiles.load(file).getMapList("worlds");
        for (Map<?, ?> world : worlds) {
            if (world.get("key") instanceof String key
                    && world.get("name") instanceof String name
                    && world.get("folder") instanceof String folder) {
                names.put(key, new Kept(name, folder));
            }
        }
        broken = worlds.isEmpty() && file.length() > 0;
    }

    /** The name the world {@code key} had last; null when it has none yet or its folder is gone. */
    synchronized String of(String key) {
        Kept kept = names.get(key);
        return kept != null && kept.exists() ? kept.name : null;
    }

    /** Whether {@code name} is the name of another world than {@code key}, loaded or not. */
    synchronized boolean ofAnother(String key, String name) {
        for (Map.Entry<String, Kept> kept : names.entrySet()) {
            if (!kept.getKey().equals(key)
                    && kept.getValue().name.equalsIgnoreCase(name)
                    && kept.getValue().exists()) {
                return true;
            }
        }
        return false;
    }

    /** Keeps the name of the world {@code key} in {@code folder}. */
    synchronized void keep(String key, String name, String folder) {
        Kept kept = new Kept(name, folder);
        if (kept.equals(names.put(key, kept)) || broken) {
            return;
        }
        names.entrySet().removeIf(k -> !k.getKey().equals(key) && !k.getValue().exists());
        List<Map<String, String>> worlds = new ArrayList<>(names.size());
        names.forEach((k, v) -> {
            Map<String, String> world = new LinkedHashMap<>();
            world.put("key", k);
            world.put("name", v.name);
            world.put("folder", v.folder);
            worlds.add(world);
        });
        YamlConfiguration yml = new YamlConfiguration();
        yml.options()
                .setHeader(List.of(
                        "The names plugins know the extra worlds by. Plugins keep their data under them:",
                        "changing or deleting one can give a world the data of another."));
        yml.set("worlds", worlds);
        try {
            Files.createDirectories(file.toPath().getParent());
            File tmp = new File(file.getPath() + ".tmp");
            yml.save(tmp);
            Files.move(
                    tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Could not save " + file + ": " + e + "; worlds that share a name may swap it after a restart");
        }
    }
}
