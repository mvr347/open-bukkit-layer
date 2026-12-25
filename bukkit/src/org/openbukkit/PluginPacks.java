// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.papermc.paper.datapack.Datapack;
import io.papermc.paper.datapack.DatapackRegistrar;
import io.papermc.paper.datapack.DatapackSource;
import io.papermc.paper.datapack.DiscoveredDatapack;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The data packs of plugins, as folders of the world's {@code datapacks} folder that the server
 * finds at the start (Vanilla enables new packs there): the packs plugins discover in
 * {@code LifecycleEvents.DATAPACK_DISCOVERY} (copied from the plugin's jar or a path) and one
 * generated pack per plugin with the tags and registry entries of its bootstrap events. A file
 * {@value #MARKER} marks them; marked packs no plugin provided at this start are removed, so a
 * removed plugin leaves no pack behind.
 */
final class PluginPacks {
    private PluginPacks() {}

    /** The file that marks a pack as a plugin's (its text: the pack's title). */
    static final String MARKER = ".openbukkit-pack";

    private static final Set<String> PROVIDED = new HashSet<>();
    private static final Map<String, Generated> GENERATED = new LinkedHashMap<>();
    private static boolean finished;

    /** A plugin's generated pack: files by path inside the pack. */
    private record Generated(String plugin, Map<String, JsonElement> files) {}

    /** The folder name of a plugin's pack (lower case, no characters a pack id cannot have). */
    static String folderName(String plugin, String id) {
        String raw = ("plugin_" + plugin + (id.isEmpty() ? "" : "_" + id)).toLowerCase(Locale.ROOT);
        return raw.replaceAll("[^a-z0-9_.-]", "_");
    }

    /** What lay in the {@code datapacks} folder when Paper would have read it; null once the packs are up. */
    private static Set<String> found;

    /** Before plugins are created: what they put into the folder from now on, Paper finds at the first reload. */
    static void beforePlugins() {
        try {
            found = Native.loads > 1 || SoulData.hostMinor() < 10 ? null : names();
        } catch (java.io.UncheckedIOException e) {
            found = null; // no pack is told from another: the start loads them all
        }
    }

    /** Runs a plugin's bootstrapper, which Paper runs before it reads the folder. */
    static <T> T inBootstrap(java.util.concurrent.Callable<T> bootstrap) throws Exception {
        if (found == null) return bootstrap.call();
        Set<String> before = names();
        T made = bootstrap.call();
        for (String name : names()) {
            if (!before.contains(name)) found.add(name);
        }
        return made;
    }

    /**
     * Plugins were created and ran {@code onLoad}: the start leaves the packs they put into the
     * folder themselves for the first reload, so a broken one fails that reload and not the start.
     */
    static void deferNew() {
        if (found == null) return;
        for (String name : names()) {
            if (!found.contains(name)
                    && !Files.exists(VDatapacks.folder().resolve(name).resolve(MARKER))) {
                Ctx.check(
                        SoulData.defer_data_pack(Native.plugin, Native.scratch().str(name)), "deferred data pack");
            }
        }
        found = null;
    }

    private static Set<String> names() {
        Set<String> names = new HashSet<>();
        Path folder = VDatapacks.folder();
        if (Files.isDirectory(folder)) {
            try (var files = Files.list(folder)) {
                files.forEach(f -> names.add(f.getFileName().toString()));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return names;
    }

    /** The title a plugin gave its pack (the marker's text), else the folder name. */
    static Component title(Path pack, String name) {
        try {
            Path marker = pack.resolve(MARKER);
            if (Files.isRegularFile(marker)) {
                String json = Files.readString(marker).strip();
                if (!json.isEmpty()) {
                    return GsonComponentSerializer.gson().deserialize(json);
                }
            }
        } catch (IOException | RuntimeException e) {
            return Component.text(name);
        }
        return Component.text(name);
    }

    /** The registrar of one plugin's {@code DATAPACK_DISCOVERY} handler. */
    static DatapackRegistrar registrar(PluginMeta plugin) {
        return new Registrar(plugin);
    }

    private static final class Registrar implements DatapackRegistrar {
        private final PluginMeta plugin;
        private final Map<String, DiscoveredDatapack> discovered = new LinkedHashMap<>();

        Registrar(PluginMeta plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean hasPackDiscovered(String name) {
            return discovered.containsKey(name);
        }

        @Override
        public DiscoveredDatapack getDiscoveredPack(String name) {
            DiscoveredDatapack p = discovered.get(name);
            if (p == null) {
                throw new java.util.NoSuchElementException("No pack discovered with the name " + name);
            }
            return p;
        }

        @Override
        public boolean removeDiscoveredPack(String name) {
            DiscoveredDatapack p = discovered.remove(name);
            if (p == null) {
                return false;
            }
            String folder = name.substring("file/".length());
            PROVIDED.remove(folder);
            delete(VDatapacks.folder().resolve(folder));
            return true;
        }

        @Override
        public Map<String, DiscoveredDatapack> getDiscoveredPacks() {
            return java.util.Collections.unmodifiableMap(discovered);
        }

        @Override
        public DiscoveredDatapack discoverPack(URI uri, String id, Consumer<Configurer> configurer) throws IOException {
            return discoverPack(plugin, uri, id, configurer);
        }

        @Override
        public DiscoveredDatapack discoverPack(Path path, String id, Consumer<Configurer> configurer)
                throws IOException {
            return discoverPack(plugin, path, id, configurer);
        }

        @Override
        public DiscoveredDatapack discoverPack(PluginMeta owner, URI uri, String id, Consumer<Configurer> configurer)
                throws IOException {
            if ("jar".equals(uri.getScheme())) {
                String text = uri.toString();
                int bang = text.indexOf("!/");
                URI jar = URI.create(bang < 0 ? text : text.substring(0, bang));
                FileSystem fs;
                boolean opened = false;
                try {
                    fs = FileSystems.newFileSystem(jar, Map.of());
                    opened = true;
                } catch (FileSystemAlreadyExistsException e) {
                    fs = FileSystems.getFileSystem(jar);
                }
                try {
                    return discover(owner, fs.getPath(bang < 0 ? "/" : text.substring(bang + 1)), id, configurer);
                } finally {
                    if (opened) {
                        fs.close();
                    }
                }
            }
            return discover(owner, Path.of(uri), id, configurer);
        }

        @Override
        public DiscoveredDatapack discoverPack(PluginMeta owner, Path path, String id, Consumer<Configurer> configurer)
                throws IOException {
            return discover(owner, path, id, configurer);
        }

        private DiscoveredDatapack discover(PluginMeta owner, Path source, String id, Consumer<Configurer> configurer)
                throws IOException {
            Component[] title = {Component.text(id)};
            configurer.accept(new Configurer() {
                @Override
                public Configurer title(Component value) {
                    title[0] = value;
                    return this;
                }

                @Override
                public Configurer autoEnableOnServerStart(boolean value) {
                    return this;
                }

                @Override
                public Configurer position(boolean fixed, Datapack.Position position) {
                    return this;
                }
            });
            if (Files.isRegularFile(source) && source.getFileName().toString().endsWith(".zip")) {
                try (FileSystem zip = FileSystems.newFileSystem(source)) {
                    return copy(owner, zip.getPath("/"), id, title[0]);
                }
            }
            return copy(owner, source, id, title[0]);
        }

        private DiscoveredDatapack copy(PluginMeta owner, Path source, String id, Component title) throws IOException {
            Path meta = source.resolve("pack.mcmeta");
            if (!Files.isRegularFile(meta)) {
                throw new IOException("No pack.mcmeta in " + source);
            }
            String folder = folderName(owner.getName(), id);
            Path target = VDatapacks.folder().resolve(folder);
            refuseForeign(target);
            delete(target);
            Files.createDirectories(target);
            try (var files = Files.walk(source)) {
                for (Path p : files.toList()) {
                    Path to = target.resolve(source.relativize(p).toString());
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(to);
                    } else {
                        Files.copy(p, to);
                    }
                }
            }
            Files.writeString(
                    target.resolve(MARKER), GsonComponentSerializer.gson().serialize(title));
            PROVIDED.add(folder);
            DiscoveredDatapack pack =
                    VDatapacks.of("file/" + folder, title, VDatapacks.meta(target), DatapackSource.PLUGIN);
            discovered.put(pack.getName(), pack);
            return pack;
        }
    }

    /** Sets a file of a plugin's generated pack (a tag or a registry entry). */
    static synchronized void generate(String plugin, String path, JsonElement content) {
        GENERATED
                .computeIfAbsent(plugin, p -> new Generated(p, new LinkedHashMap<>()))
                .files()
                .put(path, content);
    }

    /** A file of a plugin's generated pack so far; null when none. */
    static synchronized JsonElement generated(String plugin, String path) {
        Generated g = GENERATED.get(plugin);
        return g == null ? null : g.files().get(path);
    }

    /**
     * After the bootstrap events: writes the generated packs and removes marked packs no plugin
     * provided at this start (before the server loads its data packs).
     */
    static synchronized void finish() {
        finished = true;
        Path folder = VDatapacks.folder();
        for (Generated g : GENERATED.values()) {
            String name = folderName(g.plugin(), "generated");
            Path target = folder.resolve(name);
            try {
                refuseForeign(target);
                delete(target);
                Files.createDirectories(target);
                JsonObject pack = new JsonObject();
                JsonObject inner = new JsonObject();
                inner.addProperty("description", "Tags and registry entries of " + g.plugin());
                // Every format from the first with minor versions on: the pack never turns incompatible.
                inner.addProperty("min_format", 82);
                inner.addProperty("max_format", Integer.MAX_VALUE);
                pack.add("pack", inner);
                Files.writeString(target.resolve("pack.mcmeta"), pack.toString());
                for (var f : g.files().entrySet()) {
                    Path file = target.resolve(f.getKey());
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, f.getValue().toString(), StandardCharsets.UTF_8);
                }
                Files.writeString(
                        target.resolve(MARKER), GsonComponentSerializer.gson().serialize(Component.text(g.plugin())));
                PROVIDED.add(name);
            } catch (IOException e) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not write the data pack of " + g.plugin() + ": " + e);
            }
        }
        GENERATED.clear();
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (var files = Files.list(folder)) {
            for (Path p : files.toList()) {
                if (Files.isRegularFile(p.resolve(MARKER))
                        && !PROVIDED.contains(p.getFileName().toString())) {
                    Native.log(
                            SoulCore.LOG_LEVEL_INFO,
                            "Removing the data pack of a plugin that no longer provides it: " + p.getFileName());
                    delete(p);
                }
            }
        } catch (IOException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not list the data packs: " + e);
        }
    }

    /** Whether the bootstrap is over (packs written; later bootstrap handlers never run). */
    static synchronized boolean finished() {
        return finished;
    }

    /** Throws for a folder that exists without being a plugin's pack (never overwritten). */
    private static void refuseForeign(Path dir) throws IOException {
        if (Files.exists(dir) && !Files.isRegularFile(dir.resolve(MARKER))) {
            throw new IOException(dir + " exists and is no plugin's data pack");
        }
    }

    private static void delete(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (var files = Files.walk(dir)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        } catch (IOException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not remove " + dir + ": " + e);
        }
    }
}
