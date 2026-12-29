// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * What keeps a broken plugin from taking the server down for good:
 *
 * <ul>
 *   <li>an update from the update folder keeps the jar it replaced, and goes back to it when the
 *       new one does not enable or the server hangs in it before a clean stop;
 *   <li>a plugin the server hung in at several starts in a row is left out of one start.
 * </ul>
 *
 * <p>The state is {@code plugins/openbukkit/health.properties}; the hang report names the plugin
 * the server's threads were in ({@code plugins/openbukkit/.hang}), which a recovered server
 * removes again. A crash that names no plugin (out of memory, a JVM fault) changes nothing.
 */
final class PluginHealth {
    private final Path plugins;
    private final Path home;
    private final Properties state = new Properties();

    PluginHealth(Path plugins) {
        this.plugins = plugins;
        this.home = plugins.resolve("openbukkit");
        try (Reader in = Files.newBufferedReader(home.resolve("health.properties"), StandardCharsets.UTF_8)) {
            state.load(in);
        } catch (java.nio.file.NoSuchFileException e) {
            // the first start
        } catch (IOException | IllegalArgumentException e) {
            log("Could not read the plugin health state: " + e);
        }
    }

    // ----- Updates

    /** Keeps {@code jar} of {@code plugin} before an update replaces it. */
    void keep(String plugin, Path jar) throws IOException {
        Files.createDirectories(home.resolve("previous"));
        Files.copy(jar, previous(plugin), StandardCopyOption.REPLACE_EXISTING);
    }

    /** An update of {@code plugin} is installed: {@code newName} replaced {@code oldName}. */
    void updated(String plugin, String oldName, String newName) {
        state.setProperty("updated." + plugin, newName + "/" + oldName);
        state.remove("hangs." + plugin);
        save();
    }

    /** Puts back the jars that were marked to; runs before any jar is opened. */
    void rollBack() {
        for (String key : new TreeSet<>(state.stringPropertyNames())) {
            if (!key.startsWith("rollback.")) {
                continue;
            }
            String plugin = key.substring("rollback.".length());
            String[] names = state.getProperty(key).split("/", 2);
            try {
                if (names.length == 2 && Files.exists(previous(plugin))) {
                    Path broken = plugins.resolve(names[0]);
                    Files.createDirectories(home.resolve("failed"));
                    if (Files.exists(broken)) {
                        Files.move(
                                broken,
                                home.resolve("failed").resolve(names[0]),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                    Files.move(previous(plugin), plugins.resolve(names[1]), StandardCopyOption.REPLACE_EXISTING);
                    log("Rolled " + plugin + " back to " + names[1] + ": the update " + names[0]
                            + " is now in plugins/openbukkit/failed/");
                }
                state.remove(key);
            } catch (IOException e) {
                log("Could not roll " + plugin + " back, trying again at the next start: " + e);
            }
        }
        save();
    }

    /** The start enabled {@code enabled}: an update that is not among them goes back at the next start. */
    void started(Set<String> enabled, Collection<String> skipped) {
        for (String key : new TreeSet<>(state.stringPropertyNames())) {
            if (!key.startsWith("updated.")) {
                continue;
            }
            String plugin = key.substring("updated.".length());
            if (!enabled.contains(plugin) && !skipped.contains(plugin)) {
                state.setProperty("rollback." + plugin, state.getProperty(key));
                state.remove(key);
                log("The updated plugin " + plugin + " did not enable: its previous version comes back"
                        + " at the next server start");
            }
        }
        save();
    }

    /** The server stops as asked: the updates held up and the hangs were not in a row. */
    void cleanStop() {
        for (String key : state.stringPropertyNames()) {
            if (key.startsWith("updated.") || key.startsWith("hangs.")) {
                state.remove(key);
            }
        }
        save();
        recovered();
    }

    // ----- Hangs

    /** The plugin whose code the last run hung in, if it did not recover: counted once. */
    void countHang() {
        Path file = home.resolve(".hang");
        String plugin;
        try {
            plugin = Files.readString(file, StandardCharsets.UTF_8).strip();
            Files.delete(file);
        } catch (java.nio.file.NoSuchFileException e) {
            return;
        } catch (IOException e) {
            log("Could not read " + file + ": " + e);
            return;
        }
        if (plugin.isEmpty()) {
            return;
        }
        String update = state.getProperty("updated." + plugin);
        if (update != null) {
            state.setProperty("rollback." + plugin, update);
            state.remove("updated." + plugin);
            log("The server hung in " + plugin + " after its update: rolling it back");
        } else {
            int hangs = hangs(plugin) + 1;
            state.setProperty("hangs." + plugin, Integer.toString(hangs));
            log("The server hung in " + plugin + " at the last run (" + hangs + " in a row)");
        }
        save();
    }

    /**
     * The plugins of {@code found} to leave out of this start: hung in {@code limit} times in a
     * row and not in {@code never}. Each is left out once, then tried again.
     */
    List<String> quarantine(Collection<String> found, int limit, Set<String> never) {
        List<String> out = new ArrayList<>();
        for (String plugin : found) {
            if (limit > 0 && hangs(plugin) >= limit) {
                if (never.contains(plugin)) {
                    log("The server hung in " + plugin + " " + hangs(plugin) + " times in a row, but it is in"
                            + " safety.never-quarantine: it loads");
                } else {
                    out.add(plugin);
                    state.remove("hangs." + plugin);
                    log("NOT loading " + plugin + " for this start: the server hung in it " + limit
                            + " times in a row. It loads again at the next start");
                }
            }
        }
        if (!out.isEmpty()) {
            save();
        }
        return out;
    }

    /** Notes the plugin of the running hang; removed by {@link #recovered} if the server goes on. */
    void hung(String plugin) {
        try {
            Files.createDirectories(home);
            Files.writeString(home.resolve(".hang"), plugin, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log("Could not note the hang: " + e);
        }
    }

    /** The server ticks again. */
    void recovered() {
        try {
            Files.deleteIfExists(home.resolve(".hang"));
        } catch (IOException e) {
            log("Could not remove the hang note: " + e);
        }
    }

    /**
     * The plugin the server is stuck in: of the stacks that run a server callback (an event or a
     * scheduled task), the innermost frame of a plugin's package. Null when there is none.
     *
     * @param packages the package of each plugin's main class, by plugin name
     */
    static String blame(Collection<StackTraceElement[]> stacks, Map<String, String> packages) {
        for (StackTraceElement[] stack : stacks) {
            boolean serverCall = false;
            for (StackTraceElement frame : stack) {
                String type = frame.getClassName();
                if (type.startsWith("org.openbukkit.Events")
                        || type.startsWith("org.openbukkit.VScheduler")
                        || type.startsWith("org.openbukkit.Commands")) {
                    serverCall = true;
                    break;
                }
            }
            if (!serverCall) {
                continue;
            }
            for (StackTraceElement frame : stack) {
                String best = null;
                int length = 0;
                for (var p : packages.entrySet()) {
                    if (p.getValue().length() > length
                            && frame.getClassName().startsWith(p.getValue() + ".")) {
                        best = p.getKey();
                        length = p.getValue().length();
                    }
                }
                if (best != null) {
                    return best;
                }
            }
        }
        return null;
    }

    private int hangs(String plugin) {
        try {
            return Integer.parseInt(state.getProperty("hangs." + plugin, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Path previous(String plugin) {
        return home.resolve("previous").resolve(plugin + ".jar");
    }

    private void save() {
        try {
            Files.createDirectories(home);
            Path next = home.resolve("health.properties.tmp");
            try (Writer out = Files.newBufferedWriter(next, StandardCharsets.UTF_8)) {
                state.store(out, "Plugin health (updates to confirm, hangs in a row)");
            }
            Files.move(next, home.resolve("health.properties"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log("Could not save the plugin health state: " + e);
        }
    }

    private static void log(String line) {
        Native.log(SoulCore.LOG_LEVEL_WARN, line);
    }
}
