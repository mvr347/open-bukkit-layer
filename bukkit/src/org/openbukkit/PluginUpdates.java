// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.jvm.Native;

/**
 * Installs the new versions of plugins from the update folder ({@code plugins/update}) before the
 * plugins load. As on Paper, a jar there replaces the installed one of the same plugin name and
 * brings its file name along. Unlike there, an update that fails leaves the old version running.
 */
final class PluginUpdates {
    private PluginUpdates() {}

    private static volatile String folder;

    /** The update folder's name as the server started with it; blank: no updates. */
    static String folder() {
        String name = folder;
        if (name == null) {
            folder = name = configured();
        }
        return name;
    }

    /** Paper's setting; without it {@code bukkit.yml}'s, which Paper moves there. */
    private static String configured() {
        String bukkit = ConfigFiles.load(VServer.BUKKIT_YML).getString("settings.update-folder", "update");
        return ConfigFiles.load(CustomPermissions.PAPER_GLOBAL).getString("misc.update-folder", bukkit);
    }

    /** Installs the updates of the configured folder; whatever goes wrong, the plugins then load as they are. */
    static void install(Path plugins, PluginHealth health) {
        folder = configured();
        try {
            install(plugins, folder, pins(), health);
        } catch (IOException | RuntimeException e) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not update plugins from the folder " + folder + ": " + e);
        }
    }

    /** Installs the updates in {@code plugins/<folder>}; with {@code pins} only jars of these SHA-256 hashes. */
    static void install(Path plugins, String folder, Set<String> pins, PluginHealth health) throws IOException {
        Path updates = plugins.resolve(folder);
        if (folder.isBlank() || Files.notExists(updates)) {
            return;
        }
        if (!Files.isDirectory(updates) || Files.isSameFile(updates, plugins)) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "The update folder " + updates + " has to be a folder inside the plugins folder: no plugin is"
                            + " updated from it");
            return;
        }
        List<Path> waiting = files(updates);
        if (waiting.isEmpty()) {
            return;
        }
        for (Path jar : files(plugins)) {
            String plugin = jar.toString().endsWith(".jar") ? pluginName(jar) : null;
            if (plugin == null) {
                continue;
            }
            for (Path update : waiting) {
                if (plugin.equals(pluginName(update))) {
                    try {
                        replace(jar, update, plugin, pins, health);
                    } catch (IOException e) {
                        Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not update " + jar + " with " + update + ": " + e);
                    }
                    break;
                }
            }
        }
    }

    /**
     * Puts {@code update} in the place of {@code jar}. At every moment one whole version of the
     * plugin is in the plugins folder, and the update is only deleted once it is installed.
     */
    private static void replace(Path jar, Path update, String plugin, Set<String> pins, PluginHealth health)
            throws IOException {
        // No .jar at the end: neither the server nor the layer takes a rest of it for a plugin.
        Path copy = jar.resolveSibling(jar.getFileName() + ".update");
        try {
            Files.copy(update, copy, StandardCopyOption.REPLACE_EXISTING);
            verify(copy, pins);
            try (FileChannel written = FileChannel.open(copy, StandardOpenOption.WRITE)) {
                written.force(true);
            }
            health.keep(plugin, jar);
            Files.move(copy, jar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(copy);
        }
        String oldName = jar.getFileName().toString();
        String newName = oldName;
        Path renamed = jar.resolveSibling(update.getFileName());
        // The old name stays where the new one belongs to another file or would not load.
        if (renamed.toString().endsWith(".jar")
                && !renamed.equals(jar)
                && (Files.notExists(renamed) || plugin.equals(pluginName(renamed)))) {
            Files.move(jar, renamed, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            newName = renamed.getFileName().toString();
        }
        health.updated(plugin, oldName, newName);
        Files.delete(update);
    }

    /** Fails when {@code jar} is damaged or not among the {@code pins}. */
    private static void verify(Path jar, Set<String> pins) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : (Iterable<ZipEntry>) zip.stream().map(ZipEntry.class::cast)::iterator) {
                try (var in = new CheckedInputStream(zip.getInputStream(entry), new CRC32())) {
                    in.transferTo(java.io.OutputStream.nullOutputStream());
                    if (entry.getCrc() != -1 && in.getChecksum().getValue() != entry.getCrc()) {
                        throw new IOException("the new jar is damaged (" + entry.getName() + ")");
                    }
                }
            }
        }
        if (!pins.isEmpty()) {
            String hash = sha256(jar);
            if (!pins.contains(hash)) {
                throw new IOException("its SHA-256 " + hash + " is not in plugins.openbukkit.pins");
            }
        }
    }

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            in.transferTo(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest));
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** The hashes of {@code plugins.openbukkit.pins}; the server checked the installed jars before the layer started. */
    private static Set<String> pins() {
        String value;
        try {
            var key = Native.scratch().str("plugins.openbukkit.pins");
            value = Native.readString(buf -> SoulData.server_rule(Native.plugin, key, buf));
        } catch (UnsupportedOperationException e) {
            return Set.of(); // a host without the rules
        }
        return value == null ? Set.of() : pins(value);
    }

    /** {@code hex} or {@code name=hex}, separated by commas; as TOML text, so in quotes. */
    static Set<String> pins(String value) {
        return Stream.of(value.replaceAll("[\"']", "").split(","))
                .map(pin -> pin.substring(pin.lastIndexOf('=') + 1).strip().toLowerCase(Locale.ROOT))
                .filter(pin -> !pin.isEmpty())
                .collect(Collectors.toSet());
    }

    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile).sorted().toList();
        }
    }

    /** The name of the plugin in {@code jar}; null when it is none or cannot be read. */
    private static String pluginName(Path jar) {
        try {
            Layer.Candidate c = Layer.read(jar.toFile());
            return c == null ? null : c.description().getName();
        } catch (Exception e) {
            return null;
        }
    }
}
