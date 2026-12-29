// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Brings a plugin's YAML files up to date after the plugin was updated, before the plugin reads
 * them. The layer keeps the files each jar brought ({@code plugins/openbukkit/shipped/}); with
 * them it tells apart what the owner changed from what was only the old default:
 *
 * <ul>
 *   <li>a key the new jar adds is added, with its comments;
 *   <li>a value the owner left at the old default gets the new default;
 *   <li>a value the owner changed stays, and the log names it when the default changed too;
 *   <li>a key the owner removed stays removed, and no key is ever removed here.
 * </ul>
 *
 * <p>The file as it was goes to {@code plugins/openbukkit/shipped/<plugin>/before/}. Keys that
 * name a version are the plugin's own migrations and are left alone.
 */
final class ConfigUpdates {
    private ConfigUpdates() {}

    /** Larger files are data, not settings. */
    private static final int MAX_BYTES = 1 << 20;

    /** A separator no YAML key holds: keys such as permission nodes keep their dots. */
    private static final char SEPARATOR = '\u0001';

    /** What one merge did. */
    record Result(int added, int updated, List<String> kept) {
        boolean changed() {
            return added + updated > 0;
        }
    }

    /**
     * Merges the files of {@code jar} into those of {@code data}, then keeps the jar's files under
     * {@code shipped}. A file that cannot be read is left as it is.
     */
    static void apply(String plugin, File jar, Path data, Path shipped) {
        try (JarFile file = new JarFile(jar)) {
            for (JarEntry entry : (Iterable<JarEntry>) file.stream()::iterator) {
                String name = entry.getName();
                if (entry.isDirectory() || !isSettings(name) || entry.getSize() > MAX_BYTES) {
                    continue;
                }
                Path kept = shipped.resolve(name).normalize();
                Path own = data.resolve(name).normalize();
                if (!kept.startsWith(shipped) || !own.startsWith(data)) {
                    continue;
                }
                String bundled;
                try (InputStream in = file.getInputStream(entry)) {
                    bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                try {
                    update(plugin, name, bundled, own, kept, shipped);
                } catch (IOException | InvalidConfigurationException | RuntimeException e) {
                    log(plugin + ": " + name + " was not updated: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            log(plugin + ": could not look for new settings in " + jar.getName() + ": " + e);
        }
    }

    private static boolean isSettings(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".yml")
                && !lower.equals("plugin.yml")
                && !lower.equals("paper-plugin.yml")
                && !lower.startsWith("meta-inf/");
    }

    private static void update(String plugin, String name, String bundled, Path own, Path kept, Path shipped)
            throws IOException, InvalidConfigurationException {
        String before = Files.exists(kept) ? Files.readString(kept, StandardCharsets.UTF_8) : null;
        if (before != null && !before.equals(bundled) && Files.isRegularFile(own) && Files.size(own) <= MAX_BYTES) {
            YamlConfiguration owners = parse(Files.readString(own, StandardCharsets.UTF_8));
            Result result = merge(parse(before), parse(bundled), owners);
            if (result.changed()) {
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
                Path backup = shipped.resolve("before").resolve(name + "." + stamp);
                Files.createDirectories(backup.getParent());
                Files.copy(own, backup, StandardCopyOption.REPLACE_EXISTING);
                Path next = own.resolveSibling(own.getFileName() + ".tmp");
                Files.writeString(next, owners.saveToString(), StandardCharsets.UTF_8);
                Files.move(next, own, StandardCopyOption.REPLACE_EXISTING);
                log(plugin + ": " + name + " updated: " + result.added() + " new setting(s), "
                        + result.updated() + " new default(s). The old file is in " + backup);
            }
            if (!result.kept().isEmpty()) {
                log(plugin + ": " + name + " keeps your value where the default changed too: "
                        + String.join(", ", result.kept()));
            }
        }
        if (before == null || !before.equals(bundled)) {
            Files.createDirectories(kept.getParent());
            Files.writeString(kept, bundled, StandardCharsets.UTF_8);
        }
    }

    static YamlConfiguration parse(String text) throws InvalidConfigurationException {
        YamlConfiguration yml = new YamlConfiguration();
        yml.options().pathSeparator(SEPARATOR);
        yml.options().width(4096);
        yml.loadFromString(text);
        return yml;
    }

    /** Applies to {@code owners} what changed from {@code before} to {@code now}. */
    static Result merge(YamlConfiguration before, YamlConfiguration now, YamlConfiguration owners) {
        List<String> kept = new ArrayList<>();
        int[] counts = new int[2];
        merge(before, now, owners, "", counts, kept);
        return new Result(counts[0], counts[1], kept);
    }

    private static void merge(
            ConfigurationSection before,
            ConfigurationSection now,
            ConfigurationSection owners,
            String path,
            int[] counts,
            List<String> kept) {
        for (String key : now.getKeys(false)) {
            if (key.toLowerCase(Locale.ROOT).contains("version")) {
                continue;
            }
            String full = path.isEmpty() ? key : path + "." + key;
            Object next = now.get(key);
            if (!owners.contains(key, true)) {
                // Absent in the old jar too: new. Else the owner removed it.
                if (!before.contains(key, true)) {
                    copy(now, owners, key);
                    counts[0]++;
                }
                continue;
            }
            Object old = before.get(key);
            Object mine = owners.get(key);
            if (next instanceof ConfigurationSection to && mine instanceof ConfigurationSection own) {
                ConfigurationSection from = old instanceof ConfigurationSection s ? s : empty();
                merge(from, to, own, full, counts, kept);
            } else if (old != null && !same(old, next) && !same(mine, next)) {
                if (same(mine, old)) {
                    owners.set(key, next);
                    owners.setInlineComments(key, now.getInlineComments(key));
                    counts[1]++;
                } else {
                    kept.add(full);
                }
            }
        }
    }

    private static ConfigurationSection empty() {
        try {
            return parse("");
        } catch (InvalidConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void copy(ConfigurationSection from, ConfigurationSection to, String key) {
        if (from.get(key) instanceof ConfigurationSection section) {
            ConfigurationSection created = to.createSection(key);
            for (String child : section.getKeys(false)) {
                copy(section, created, child);
            }
        } else {
            to.set(key, from.get(key));
        }
        to.setComments(key, from.getComments(key));
        to.setInlineComments(key, from.getInlineComments(key));
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof ConfigurationSection x && b instanceof ConfigurationSection y) {
            return x.getKeys(false).equals(y.getKeys(false))
                    && x.getKeys(false).stream().allMatch(k -> same(x.get(k), y.get(k)));
        }
        return Objects.equals(a, b);
    }

    private static void log(String line) {
        Native.log(SoulCore.LOG_LEVEL_INFO, line);
    }
}
