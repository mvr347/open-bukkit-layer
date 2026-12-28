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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The names of worlds a {@code WorldCreator} with a key of another namespace than {@code minecraft}
 * creates: the creator's name, as on Paper ({@code WorldCreator.ofKey(worlds:scen)} is
 * {@code worlds_scen}). Earlier layers named them {@code <level-name>_<namespace>_<path>}, the
 * {@linkplain #legacyName former name}; the world's files never depended on it (they are in the
 * default world's {@code dimensions/<namespace>/<path>/}, as on Paper), but bukkit.yml and
 * spigot.yml keep settings under it, which {@link #created} moves to the new name once.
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

    private static KeptWorldNames kept;

    /** The names the worlds of this server got before. */
    static synchronized KeptWorldNames kept() {
        if (Layer.server == null) {
            return new KeptWorldNames(new File("world", "openbukkit/world-names.yml"));
        }
        if (kept == null) {
            kept = new KeptWorldNames(new File(Layer.server.levelName(), "openbukkit/world-names.yml"));
        }
        return kept;
    }

    /**
     * The name of the world {@code key} its creator calls {@code name}. A name another world has,
     * loaded or not, is never given twice: the world gets its {@linkplain #legacyName former name}
     * then (with a warning) and stays with it. Otherwise the settings bukkit.yml and spigot.yml
     * keep under the former name of a world of a plugin's key move to the new one.
     */
    static String created(String key, String name, Iterable<VWorld> listed) {
        String had = kept().of(key);
        String legacy = legacyName(key);
        boolean moved = had != null && (had.equalsIgnoreCase(legacy) || had.equals(key));
        if (!name.equalsIgnoreCase(had) && (moved || taken(key, name, listed, kept()))) {
            String other = free(key, listed, kept(), had, legacy);
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "World " + key + ": another world has or had its name " + name + "; it is named " + other);
            return other;
        }
        if (!key.startsWith("minecraft:") && !legacy.equalsIgnoreCase(name) && !taken(key, legacy, listed, kept())) {
            migrate(new File("."), key, legacy, name);
        }
        return name;
    }

    /** Keeps the name of the loaded world {@code world} for the next starts, if it is an extra one. */
    static void keep(VWorld world, WorldApi.Info info) {
        if ((info.flags() & SoulWorlds.WORLD_FLAG_EXTRA) != 0) {
            String folder = info.dimensionDir().isEmpty() ? info.folder() : info.dimensionDir();
            kept().keep(world.dimensionKey(), world.getName(), folder);
        }
    }

    /**
     * The name of the world {@code key} no {@code WorldCreator} of this run named (another
     * plugin's, the configuration's): for an extra world the one it had last, else
     * {@link VWorld#defaultName}. One whose name another world has (minecraft:world_nether next to
     * the Nether) gets the {@linkplain #legacyName former name}, and the key when that is taken
     * too. No two worlds share a name: plugins keep their data under it.
     */
    static String unique(String key, boolean extra, Iterable<VWorld> listed) {
        return unique(key, extra, listed, kept());
    }

    static String unique(String key, boolean extra, Iterable<VWorld> listed, KeptWorldNames kept) {
        String name = VWorld.defaultName(key, extra);
        return extra ? free(key, listed, kept, kept.of(key), name, legacyName(key)) : name;
    }

    /** The first of {@code names} (null: none) no other world has; the key when all are taken. */
    private static String free(String key, Iterable<VWorld> listed, KeptWorldNames kept, String... names) {
        for (String name : names) {
            if (name != null && !taken(key, name, listed, kept)) {
                return name;
            }
        }
        return key;
    }

    private static boolean taken(String key, String name, Iterable<VWorld> listed, KeptWorldNames kept) {
        for (VWorld w : listed) {
            if (w != null
                    && w.getName().equalsIgnoreCase(name)
                    && !w.dimensionKey().equals(key)) {
                return true;
            }
        }
        return kept.ofAnother(key, name);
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
            (file.getName().equals("spigot.yml") ? ProxySettings.forFile(yml, file) : yml).save(tmp);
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
