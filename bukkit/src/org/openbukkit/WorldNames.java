// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The names of worlds a {@code WorldCreator} with a key of another namespace than {@code minecraft}
 * creates: the creator's name, as on Paper ({@code WorldCreator.ofKey(worlds:scen)} is
 * {@code worlds_scen}). Earlier layers named them {@code <level-name>_<namespace>_<path>}, the
 * {@linkplain #legacyName former name}; the world's files never depended on it (they are in the
 * default world's {@code dimensions/<namespace>/<path>/}, as on Paper), but bukkit.yml and
 * spigot.yml keep settings under it, which {@link #paperName} moves to the new name once.
 */
final class WorldNames {
    private WorldNames() {}

    /** The former names a plugin asked for and was told about ({@link #missed}). */
    private static final Set<String> TOLD = ConcurrentHashMap.newKeySet();

    /** The name earlier layers gave the world of a plugin's key of another namespace. */
    static String legacyName(String key) {
        String level = Layer.server == null ? "world" : Layer.server.levelName();
        int colon = key.indexOf(':');
        return level + "_" + key.substring(0, colon) + "_"
                + key.substring(colon + 1).replace('/', '_');
    }

    /**
     * The name of the keyed world {@code key} its creator calls {@code name}; {@code taken} is
     * another loaded world of that name, or null. A taken name is never given twice: the world
     * keeps its former name then (with a warning). Otherwise the settings bukkit.yml and
     * spigot.yml keep under the former name move to the new one.
     */
    static String paperName(String key, String name, World taken) {
        String legacy = legacyName(key);
        if (taken != null) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "World " + key + ": its name " + name + " is the name of the world " + taken.getName()
                            + "; it keeps its former name " + legacy);
            return legacy;
        }
        if (!legacy.equalsIgnoreCase(name)) {
            migrate(new File("."), key, legacy, name);
        }
        return name;
    }

    /**
     * The name of the world {@code key} no {@code WorldCreator} of this run named (another
     * plugin's, the configuration's): {@link VWorld#defaultName}, for an extra world whose name
     * another world of {@code listed} has (minecraft:world_nether next to the Nether) the
     * {@linkplain #legacyName former name}, and the key when that is taken too. No two worlds
     * share a name: plugins keep their data under it.
     */
    static String unique(String key, boolean extra, Iterable<VWorld> listed) {
        String name = VWorld.defaultName(key, extra);
        if (!extra || !taken(key, name, listed)) {
            return name;
        }
        String legacy = legacyName(key);
        return taken(key, legacy, listed) ? key : legacy;
    }

    private static boolean taken(String key, String name, Iterable<VWorld> listed) {
        for (VWorld w : listed) {
            if (w != null
                    && w.getName().equalsIgnoreCase(name)
                    && !w.dimensionKey().equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Moves the settings of the world {@code key} from its former name {@code legacy} to
     * {@code name} in bukkit.yml ({@code worlds.<name>}) and spigot.yml ({@code
     * world-settings.<name>}) of {@code dir}. Each file is replaced at once (a crash leaves it
     * old or new, and the next start goes on); settings already under the new name are never
     * overwritten: the former ones stay and a warning says so. Returns the log lines.
     */
    static List<String> migrate(File dir, String key, String legacy, String name) {
        List<String> report = new ArrayList<>();
        File bukkit = new File(dir, "bukkit.yml");
        File spigot = new File(dir, "spigot.yml");
        boolean live = dir.equals(new File("."));
        move(bukkit, ConfigFiles.load(bukkit), "worlds", key, legacy, name, report);
        YamlConfiguration spigotYml = live ? org.spigotmc.SpigotConfig.config : ConfigFiles.load(spigot);
        move(spigot, spigotYml, "world-settings", key, legacy, name, report);
        for (String line : report) {
            Native.log(line.startsWith("World ") ? SoulCore.LOG_LEVEL_INFO : SoulCore.LOG_LEVEL_WARN, line);
        }
        return report;
    }

    private static void move(
            File file,
            YamlConfiguration yml,
            String parent,
            String key,
            String legacy,
            String name,
            List<String> report) {
        ConfigurationSection from = yml.getConfigurationSection(parent + "." + legacy);
        if (from == null) {
            return;
        }
        String what = file.getName() + " " + parent + "." + legacy;
        if (yml.contains(parent + "." + name)) {
            report.add("Kept " + what + " of the world " + key + ", now named " + name + " as on Paper: " + parent + "."
                    + name + " exists too; merge them by hand");
            return;
        }
        copy(from, yml.createSection(parent + "." + name));
        yml.set(parent + "." + legacy, null);
        try {
            File tmp = new File(file.getPath() + ".tmp");
            yml.save(tmp);
            Files.move(
                    tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            report.add("World " + key + " is named " + name + " as on Paper (was " + legacy + "): moved " + what
                    + " to " + parent + "." + name);
        } catch (IOException e) {
            // the file keeps the former name; the next start tries again
            copy(yml.getConfigurationSection(parent + "." + name), yml.createSection(parent + "." + legacy));
            yml.set(parent + "." + name, null);
            report.add("Could not move " + what + " of the world " + key + " to " + parent + "." + name + ": " + e);
        }
    }

    /** Copies the values of {@code from} into {@code to}. */
    private static void copy(ConfigurationSection from, ConfigurationSection to) {
        for (String path : from.getKeys(true)) {
            if (!from.isConfigurationSection(path)) {
                to.set(path, from.get(path));
            }
        }
    }

    /**
     * A plugin asked for a world by a name no world has: when it is the former name of a loaded
     * world (a plugin's config written before), the log says its new name, once per name.
     */
    static void missed(String name, Iterable<VWorld> worlds) {
        for (VWorld w : worlds) {
            String key = w == null ? null : w.dimensionKey();
            if (key == null || key.startsWith("minecraft:") || !legacyName(key).equalsIgnoreCase(name)) {
                continue;
            }
            if (TOLD.add(name.toLowerCase(Locale.ROOT))) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        "A plugin asked for the world " + name + ", which is named " + w.getName()
                                + " as on Paper now; change the name in its config");
            }
            return;
        }
    }
}
