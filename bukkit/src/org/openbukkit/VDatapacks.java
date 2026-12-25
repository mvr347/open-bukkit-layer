// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.datapack.Datapack;
import io.papermc.paper.datapack.DatapackManager;
import io.papermc.paper.datapack.DatapackSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.FeatureFlag;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@link DatapackManager}: the server's pack repository as Vanilla builds it (the
 * Vanilla pack, the jar's feature packs, the world's {@code datapacks} folder), the selection
 * from the server; enabling and disabling run {@code /datapack}, which reloads as on Paper.
 */
final class VDatapacks implements DatapackManager {
    static final VDatapacks INSTANCE = new VDatapacks();

    private VDatapacks() {}

    /** The world's {@code datapacks} folder: the server's, else the main world's by {@code level-name}. */
    static Path folder() {
        String dir = Native.readString(buf -> org.openbukkit.abi.SoulData.data_pack_dir(Native.plugin, buf));
        if (dir != null && !dir.isEmpty()) {
            return Path.of(dir);
        }
        if (Ctx.primary() && !Ctx.mine())
            return Layer.server.getLevelDirectory().resolve("datapacks");
        throw new IllegalStateException("Data pack directory unavailable");
    }

    /** The selected packs in load order. */
    static List<String> selected() {
        return Ctx.strings(sink -> SoulData.data_packs(Native.plugin, sink), "selected data packs");
    }

    @Override
    public void refreshPacks() {
        // The repository is read again by every call.
    }

    @Override
    public Datapack getPack(String name) {
        for (Datapack p : getPacks()) {
            if (p.getName().equals(name)) {
                return p;
            }
        }
        return null;
    }

    @Override
    public Collection<Datapack> getPacks() {
        List<Datapack> out = new ArrayList<>();
        out.add(new Pack(
                "vanilla",
                Component.translatable("dataPack.vanilla.name"),
                Component.translatable("dataPack.vanilla.description"),
                Datapack.Compatibility.COMPATIBLE,
                Set.of(),
                DatapackSource.BUILT_IN,
                true));
        for (var f : VanillaJar.featurePacks().entrySet()) {
            out.add(of(
                    f.getKey(),
                    Component.translatable("dataPack." + f.getKey() + ".name"),
                    f.getValue(),
                    DatapackSource.FEATURE));
        }
        Path folder = folder();
        if (!Files.notExists(folder)) {
            try (var files = Files.list(folder)) {
                for (Path p : files.sorted().toList()) {
                    String name = p.getFileName().toString();
                    JsonObject meta = meta(p);
                    if (meta != null) {
                        DatapackSource source = Files.isRegularFile(p.resolve(PluginPacks.MARKER))
                                ? DatapackSource.PLUGIN
                                : DatapackSource.WORLD;
                        try {
                            out.add(of("file/" + name, PluginPacks.title(p, name), meta, source));
                        } catch (IllegalArgumentException | IllegalStateException e) {
                            Native.log(SoulCore.LOG_LEVEL_WARN, "Invalid data pack metadata at " + p + ": " + e);
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot list data packs in " + folder, e);
            }
        }
        return out;
    }

    @Override
    public Collection<Datapack> getEnabledPacks() {
        List<String> selected = selected();
        List<Datapack> out = new ArrayList<>();
        Map<String, Datapack> all = new java.util.HashMap<>();
        for (Datapack p : getPacks()) {
            all.put(p.getName(), p);
        }
        for (String name : selected) {
            Datapack p = all.get(name);
            if (p == null) throw new IllegalStateException("Selected data pack unavailable: " + name);
            out.add(p);
        }
        return out;
    }

    /** The {@code pack.mcmeta} of a pack folder or zip; null when it has none. */
    static JsonObject meta(Path pack) {
        try {
            var attrs = Files.readAttributes(pack, java.nio.file.attribute.BasicFileAttributes.class);
            if (attrs.isDirectory()) {
                Path meta = pack.resolve("pack.mcmeta");
                if (Files.notExists(meta)) return null;
                return JsonParser.parseString(Files.readString(meta)).getAsJsonObject();
            }
            if (pack.getFileName().toString().endsWith(".zip") && attrs.isRegularFile()) {
                try (ZipFile zip = new ZipFile(pack.toFile())) {
                    var entry = zip.getEntry("pack.mcmeta");
                    if (entry == null) {
                        return null;
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                                .getAsJsonObject();
                    }
                }
            }
        } catch (java.util.zip.ZipException | RuntimeException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Invalid data pack metadata at " + pack + ": " + e);
            return null;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read data pack " + pack, e);
        }
        return null;
    }

    /** A pack from its {@code pack.mcmeta}: description, supported formats, required features. */
    static Pack of(String name, Component title, JsonObject meta, DatapackSource source) {
        JsonObject pack = meta.get("pack") instanceof JsonObject o ? o : new JsonObject();
        Component description = Component.empty();
        if (pack.get("description") instanceof JsonElement d) {
            try {
                description = GsonComponentSerializer.gson().deserializeFromTree(d);
            } catch (RuntimeException e) {
                description = Component.text(d.toString());
            }
        }
        Set<FeatureFlag> features = new LinkedHashSet<>();
        if (meta.get("features") instanceof JsonObject f && f.get("enabled") instanceof com.google.gson.JsonArray a) {
            for (JsonElement e : a) {
                FeatureFlag flag = FeatureFlag.ALL_FLAGS.value(Key.key(e.getAsString()));
                if (flag != null) {
                    features.add(flag);
                }
            }
        }
        return new Pack(name, title, description, compatibility(pack), Set.copyOf(features), source, false);
    }

    /** {@code PackCompatibility.forVersion}: the declared formats against this version's. */
    private static Datapack.Compatibility compatibility(JsonObject pack) {
        int[] current = VanillaJar.dataPackFormat();
        if (current[0] == 0) {
            return Datapack.Compatibility.COMPATIBLE;
        }
        int[] min = format(pack.get("min_format"), 0);
        int[] max = format(pack.get("max_format"), Integer.MAX_VALUE);
        if (min == null || max == null) {
            int[] range = null;
            if (pack.get("supported_formats") instanceof JsonElement s) {
                range = supported(s);
            }
            if (range == null && pack.get("pack_format") instanceof JsonElement f && f.isJsonPrimitive()) {
                range = new int[] {f.getAsInt(), f.getAsInt()};
            }
            if (range == null) {
                return Datapack.Compatibility.COMPATIBLE;
            }
            min = new int[] {range[0], 0};
            max = new int[] {range[1], Integer.MAX_VALUE};
        }
        if (compare(max, current) < 0) {
            return Datapack.Compatibility.TOO_OLD;
        }
        if (compare(min, current) > 0) {
            return Datapack.Compatibility.TOO_NEW;
        }
        return Datapack.Compatibility.COMPATIBLE;
    }

    private static int[] format(JsonElement e, int defaultMinor) {
        if (e == null) {
            return null;
        }
        if (e.isJsonPrimitive()) {
            return new int[] {e.getAsInt(), defaultMinor};
        }
        if (e.isJsonArray() && !e.getAsJsonArray().isEmpty()) {
            var a = e.getAsJsonArray();
            return new int[] {a.get(0).getAsInt(), a.size() > 1 ? a.get(1).getAsInt() : defaultMinor};
        }
        return null;
    }

    private static int[] supported(JsonElement e) {
        if (e.isJsonPrimitive()) {
            return new int[] {e.getAsInt(), e.getAsInt()};
        }
        if (e.isJsonArray() && e.getAsJsonArray().size() == 2) {
            return new int[] {
                e.getAsJsonArray().get(0).getAsInt(), e.getAsJsonArray().get(1).getAsInt()
            };
        }
        if (e instanceof JsonObject o && o.has("min_inclusive") && o.has("max_inclusive")) {
            return new int[] {
                o.get("min_inclusive").getAsInt(), o.get("max_inclusive").getAsInt()
            };
        }
        return null;
    }

    private static int compare(int[] a, int[] b) {
        return a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]);
    }

    /** One pack of the repository. */
    record Pack(
            String name,
            Component title,
            Component description,
            Datapack.Compatibility compatibility,
            Set<FeatureFlag> features,
            DatapackSource source,
            boolean required)
            implements Datapack {
        @Override
        public String getName() {
            return name;
        }

        @Override
        public Component getTitle() {
            return title;
        }

        @Override
        public Component getDescription() {
            return description;
        }

        @Override
        public boolean isRequired() {
            return required;
        }

        @Override
        public Datapack.Compatibility getCompatibility() {
            return compatibility;
        }

        @Override
        public Set<FeatureFlag> getRequiredFeatures() {
            return features;
        }

        @Override
        public DatapackSource getSource() {
            return source;
        }

        @Override
        public boolean isEnabled() {
            return selected().contains(name);
        }

        /** {@code /datapack enable|disable}: the server reloads its data packs. */
        @Override
        public void setEnabled(boolean enabled) {
            if (enabled == isEnabled() || required && !enabled) {
                return;
            }
            VanillaDispatch.apply(
                    "datapack " + (enabled ? "enable " : "disable ")
                            + com.mojang.brigadier.arguments.StringArgumentType.escapeIfRequired(name),
                    "Datapack.setEnabled");
        }

        /** {@code Pack.getChatLink}: the title in brackets, green when enabled, the description on hover. */
        @Override
        public Component computeDisplayName() {
            Component hover = title.append(Component.newline()).append(description);
            return Component.text("[")
                    .append(title)
                    .append(Component.text("]"))
                    .color(isEnabled() ? NamedTextColor.GREEN : NamedTextColor.RED)
                    .hoverEvent(HoverEvent.showText(hover));
        }
    }
}
