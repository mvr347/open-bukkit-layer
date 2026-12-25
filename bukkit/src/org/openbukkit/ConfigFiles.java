// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/**
 * The Bukkit, Spigot and Paper files of the server folder that plugins read (#721). A broken
 * file is read as empty, so plugins get the defaults, as on Paper; it is reported with its line
 * and what is wrong (once per version of the file) and never written over.
 */
public final class ConfigFiles {
    private ConfigFiles() {}

    /** The files checked at the start. */
    static final List<String> FILES = List.of(
            "bukkit.yml",
            "spigot.yml",
            "commands.yml",
            "paper.yml",
            "config/paper-global.yml",
            "config/paper-world-defaults.yml");

    /** What a plugin gets instead of a broken file. */
    private static final Map<String, String> INSTEAD = Map.of(
            "bukkit.yml", "Bukkit's defaults (no world generators, the default spawn limits and settings)",
            "commands.yml", "no command aliases",
            "spigot.yml", "Spigot's defaults (bungeecord off)");

    /** The last modification time of each broken file already reported. */
    private static final Map<String, Long> REPORTED = new ConcurrentHashMap<>();

    /** Reports the broken files of {@link #FILES} at the start. */
    static void checkAtStart() {
        for (String name : FILES) {
            File file = new File(name);
            if (file.isFile()) {
                load(file);
            }
        }
    }

    /** {@code file} as YAML; empty when it is missing or broken (a broken one is reported). */
    public static YamlConfiguration load(File file) {
        YamlConfiguration yml = new YamlConfiguration();
        try {
            yml.load(file);
        } catch (FileNotFoundException e) {
            // none: the defaults
        } catch (IOException | InvalidConfigurationException e) {
            String path = file.getPath();
            Long modified = file.lastModified();
            if (!modified.equals(REPORTED.put(path, modified))) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, message(path, e));
            }
            return new YamlConfiguration();
        }
        return yml;
    }

    /** The report of the broken file {@code path}. */
    static String message(String path, Exception e) {
        String name = path.replace(File.separatorChar, '/');
        String instead = INSTEAD.getOrDefault(
                name,
                name.startsWith("config/paper") || name.equals("paper.yml") ? "Paper's defaults" : "the defaults");
        String what = e instanceof IOException
                ? "could not be read (" + e.getMessage() + ")"
                : "is no valid YAML (" + problem(e) + ")";
        return "Could not load " + name + ": it " + what + "; plugins get " + instead
                + " until it is fixed. The file is left as it is.";
    }

    /** Where and what the YAML error is. */
    private static String problem(Exception e) {
        if (e.getCause() instanceof MarkedYAMLException m && m.getProblemMark() != null) {
            return "line " + (m.getProblemMark().getLine() + 1) + ", column "
                    + (m.getProblemMark().getColumn() + 1) + ": " + reason(m.getProblem());
        }
        String message = String.valueOf(e.getMessage());
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }

    /** SnakeYAML's reason without the alias it names: an unquoted value like {@code *secret} is one. */
    private static String reason(String problem) {
        return problem != null && problem.startsWith("found undefined alias")
                ? "found undefined alias (put a value that starts with * in quotes)"
                : problem;
    }
}
