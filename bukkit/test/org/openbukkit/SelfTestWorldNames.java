// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Paper's names of worlds of a plugin's key ({@code <namespace>_<path>}, the data pack dimensions
 * of the default world {@code <level>_<namespace>_<path>}) and the move of bukkit.yml and
 * spigot.yml settings from a world's former name: once, never over settings of the new name.
 */
final class SelfTestWorldNames {
    private SelfTestWorldNames() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /** Worlds of other plugins never share a name with a listed world. */
    private static void unique() {
        List<VWorld> listed = new java.util.ArrayList<>();
        String[][] worlds = {
            {"minecraft:the_nether", "false", "world_nether"},
            {"minecraft:world_nether", "true", "world_minecraft_world_nether"},
            {"a:b", "true", "a_b"},
            {"minecraft:a_b", "true", "world_minecraft_a_b"},
            {"minecraft:c_d", "true", "c_d"},
            {"c:d", "true", "world_c_d"},
            {"minecraft:e_f", "true", "e_f"},
            {"minecraft:world_e_f", "true", "world_e_f"},
            {"e:f", "true", "e:f"},
        };
        for (String[] w : worlds) {
            String name = WorldNames.unique(w[0], w[1].equals("true"), listed);
            check(name.equals(w[2]), w[0] + " is named " + name);
            try {
                listed.add((VWorld) VWorld.NEW.invokeExact(0L, w[0], name));
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
        }
        check(WorldNames.unique("c:d", true, listed).equals("world_c_d"), "a listed world keeps its name");
    }

    static void run() throws IOException {
        check(VWorld.defaultName("minecraft:overworld", false).equals("world"), "overworld");
        check(VWorld.defaultName("minecraft:the_nether", false).equals("world_nether"), "nether");
        check(VWorld.defaultName("minecraft:the_end", false).equals("world_the_end"), "end");
        check(VWorld.defaultName("pack:dim", false).equals("world_pack_dim"), "data pack dimension");
        check(VWorld.defaultName("worlds:scen", true).equals("worlds_scen"), "plugin world");
        check(VWorld.defaultName("minecraft:lobby", true).equals("lobby"), "extra world");
        check(WorldNames.legacyName("worlds:scen").equals("world_worlds_scen"), "former name");
        unique();

        File dir = Files.createTempDirectory("world-names").toFile();
        try {
            File bukkit = new File(dir, "bukkit.yml");
            File spigot = new File(dir, "spigot.yml");
            Files.writeString(
                    bukkit.toPath(),
                    "settings:\n  allow-end: true\nworlds:\n  world_worlds_scen:\n    generator: Gen:one\n");
            Files.writeString(
                    spigot.toPath(),
                    "world-settings:\n  world_worlds_scen:\n    view-distance: 4\n"
                            + "  worlds_scen:\n    view-distance: 6\n");
            List<String> report = WorldNames.migrate(dir, "worlds:scen", "world_worlds_scen", "worlds_scen");
            check(report.size() == 2, "two files reported: " + report);
            YamlConfiguration b = YamlConfiguration.loadConfiguration(bukkit);
            check("Gen:one".equals(b.getString("worlds.worlds_scen.generator")), "moved generator");
            check(!b.contains("worlds.world_worlds_scen"), "former bukkit.yml entry gone");
            check(b.getBoolean("settings.allow-end"), "other settings kept");
            YamlConfiguration s = YamlConfiguration.loadConfiguration(spigot);
            check(s.getInt("world-settings.worlds_scen.view-distance") == 6, "new settings not overwritten");
            check(s.getInt("world-settings.world_worlds_scen.view-distance") == 4, "former settings kept");
            check(!new File(dir, "bukkit.yml.tmp").exists(), "no temporary file left");
            // a second start: the bukkit.yml move is done, spigot.yml still warns
            report = WorldNames.migrate(dir, "worlds:scen", "world_worlds_scen", "worlds_scen");
            check(report.size() == 1 && report.get(0).startsWith("Kept "), "idempotent: " + report);
        } finally {
            for (File f : dir.listFiles()) {
                Files.delete(f.toPath());
            }
            Files.delete(dir.toPath());
        }
    }
}
