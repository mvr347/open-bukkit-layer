// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.material.MaterialData;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Pre-1.13 ("legacy") materials with their data values and today's materials and block states,
 * for plugins without an {@code api-version} as on Paper. The table is Vanilla's own: Minecraft's
 * data fixers upgrade every legacy item (id and damage) and block (id and data) from 1.12 to the
 * current version. It is made once per Minecraft version from the server jar (a few seconds) and
 * kept next to the unpacked jar; without the jar a legacy material maps to the material of the
 * same name.
 */
public final class LegacyMaterials {
    private LegacyMaterials() {}

    /** Part of the cache file name: raise when the table's content changes. */
    private static final int VERSION = 1;

    private static final Material[] ALL = Material.values();
    /** Ordinal of the first legacy material (Bukkit declares them last). */
    static final int FIRST = Material.LEGACY_AIR.ordinal();

    private static final int COUNT = ALL.length - FIRST;

    private static volatile Table table;

    /** A legacy property set of one block state and its legacy index ({@code (ordinal - FIRST) * 16 + data}). */
    private record Variant(int index, Map<String, String> props) {}

    /** The converted table; arrays by legacy index, or by modern ordinal for the reverse ones. */
    private record Table(
            Material[] item,
            Material[] block,
            String[] state,
            Material[] legacyItem,
            Material[] legacyBlock,
            Map<Material, List<Variant>> variants) {}

    /** The table, made or read on first use. */
    private static Table table() {
        Table t = table;
        if (t == null) {
            synchronized (LegacyMaterials.class) {
                t = table;
                if (t == null) {
                    t = load();
                    table = t;
                }
            }
        }
        return t;
    }

    /** Makes the table now (a plugin without api-version loads), so no plugin event waits for it. */
    static void prepare() {
        table();
    }

    /** Uses the table of Minecraft's jars (the self test). */
    static void useJars(URL[] jars) throws Exception {
        table = parse(extract(jars));
    }

    private static Table load() {
        Path file = null;
        try {
            Path dir = NmsMode.unpacked();
            file = dir.resolve("legacy-materials-" + VERSION + ".txt");
            if (Files.isRegularFile(file)) {
                return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
            }
            long start = System.nanoTime();
            List<String> lines = extract(NmsMode.jarsOf(dir));
            Path tmp = Files.createTempFile(dir, "legacy-materials", ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "Legacy material support: converted the pre-1.13 materials with Minecraft's data fixers in "
                            + (System.nanoTime() - start) / 1_000_000 + " ms (once per Minecraft version)");
            return parse(lines);
        } catch (Throwable e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Legacy material support without Minecraft's data fixers (legacy materials map by name only): "
                            + e);
            return parse(List.of());
        }
    }

    /**
     * Upgrades every legacy material with Minecraft's data fixers in a loader of its own (dropped
     * afterwards): lines {@code <legacy name> <data> <item or -> <block state or ->}. Items take
     * Vanilla's steps of an item stack (numeric id to name, 1.13's flattening by damage, or of
     * the block of that name) and then every later rename of item names; blocks 1.13's flattened
     * state, upgraded to today's. Spawn eggs are left to {@link #modern} (by entity id).
     */
    static List<String> extract(URL[] jars) throws Exception {
        List<String> lines = new ArrayList<>();
        try (URLClassLoader mc =
                new URLClassLoader("openbukkit-legacy-materials", jars, ClassLoader.getPlatformClassLoader())) {
            mc.loadClass("net.minecraft.SharedConstants")
                    .getMethod("tryDetectVersion")
                    .invoke(null);
            Object version = mc.loadClass("net.minecraft.SharedConstants")
                    .getMethod("getCurrentVersion")
                    .invoke(null);
            Object dataVersion = mc.loadClass("net.minecraft.WorldVersion")
                    .getMethod("dataVersion")
                    .invoke(version);
            int current = (int) mc.loadClass("net.minecraft.world.level.storage.DataVersion")
                    .getMethod("version")
                    .invoke(dataVersion);
            Class<?> dynamic = mc.loadClass("com.mojang.serialization.Dynamic");
            Class<?> opsType = mc.loadClass("com.mojang.serialization.DynamicOps");
            Object ops = mc.loadClass("com.mojang.serialization.JavaOps")
                    .getField("INSTANCE")
                    .get(null);
            Constructor<?> newDynamic = dynamic.getConstructor(opsType, Object.class);
            Method convert = dynamic.getMethod("convert", opsType);
            Method value = dynamic.getMethod("getValue");
            Class<?> references = mc.loadClass("net.minecraft.util.datafix.fixes.References");
            Object itemName = references.getField("ITEM_NAME").get(null);
            Object blockState = references.getField("BLOCK_STATE").get(null);
            Object fixer = mc.loadClass("net.minecraft.util.datafix.DataFixers")
                    .getMethod("getDataFixer")
                    .invoke(null);
            Method update = mc.loadClass("com.mojang.datafixers.DataFixer")
                    .getMethod(
                            "update",
                            mc.loadClass("com.mojang.datafixers.DSL$TypeReference"),
                            dynamic,
                            int.class,
                            int.class);
            Class<?> blocks = mc.loadClass("net.minecraft.util.datafix.fixes.BlockStateData");
            Method flattened = blocks.getMethod("getTag", int.class);
            Method blockName = blocks.getMethod("upgradeBlock", String.class);
            Method itemOfId =
                    mc.loadClass("net.minecraft.util.datafix.fixes.ItemIdFix").getMethod("getItem", int.class);
            Method flattenItem = mc.loadClass("net.minecraft.util.datafix.fixes.ItemStackTheFlatteningFix")
                    .getMethod("updateItem", String.class, int.class);
            for (int i = FIRST; i < ALL.length; i++) {
                Material m = ALL[i];
                int id = m.getId();
                String old = (String) itemOfId.invoke(null, id);
                for (int data = 0; data < 16; data++) {
                    String item = "-";
                    if (old != null && !old.equals("minecraft:spawn_egg")) {
                        // Data version 102: names, before 1.13's flattening (1451).
                        String name = (String) flattenItem.invoke(null, old, data);
                        if (name == null) {
                            name = (String) blockName.invoke(null, old);
                        }
                        Object fixed = value.invoke(update.invoke(
                                fixer,
                                itemName,
                                newDynamic.newInstance(ops, name.equals(old) ? old : name),
                                name.equals(old) ? 102 : 1451,
                                current));
                        item = fixed instanceof String s ? s : "-";
                    }
                    String state = "-";
                    if (id < 256) {
                        // The block of 1.13's flattening (data version 1451), then upgraded.
                        Object tag =
                                update.invoke(fixer, blockState, flattened.invoke(null, id << 4 | data), 1451, current);
                        state = stateString(value.invoke(convert.invoke(tag, ops)));
                    }
                    lines.add(m.name() + ' ' + data + ' ' + item + ' ' + state);
                }
            }
        }
        return lines;
    }

    /** {@code minecraft:oak_stairs[facing=east,half=bottom]} of a block state tag as Java maps. */
    private static String stateString(Object tag) {
        if (!(tag instanceof Map<?, ?> map)) {
            return "-";
        }
        Object name = map.containsKey("Name") ? map.get("Name") : map.get("id");
        Object props = map.containsKey("Properties") ? map.get("Properties") : map.get("properties");
        if (!(name instanceof String n)) {
            return "-";
        }
        StringBuilder b = new StringBuilder(n);
        if (props instanceof Map<?, ?> p && !p.isEmpty()) {
            b.append('[');
            new java.util.TreeMap<>(p)
                    .forEach((k, v) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",")
                            .append(k)
                            .append('=')
                            .append(v));
            b.append(']');
        }
        return b.toString();
    }

    private static Table parse(List<String> lines) {
        Material[] item = new Material[COUNT * 16];
        Material[] block = new Material[COUNT * 16];
        String[] state = new String[COUNT * 16];
        for (String line : lines) {
            String[] f = line.split(" ");
            Material legacy = f.length == 4 ? Material.getMaterial(f[0]) : null;
            if (legacy == null || !legacy.isLegacy()) {
                continue;
            }
            int index = (legacy.ordinal() - FIRST) * 16 + (Integer.parseInt(f[1]) & 15);
            Material i = byKey(f[2]);
            // Air: a legacy block without an item (wheat, the bed block).
            item[index] = i == Material.AIR && legacy != Material.LEGACY_AIR ? null : i;
            if (!f[3].equals("-")) {
                int open = f[3].indexOf('[');
                Material b = byKey(open < 0 ? f[3] : f[3].substring(0, open));
                if (b != null) {
                    block[index] = b;
                    state[index] = f[3];
                }
            }
        }
        // Without a converted entry (no jar, or a material the fixers do not know): the material
        // of the same name, as data 0 of the legacy one.
        for (int i = 0; i < COUNT; i++) {
            Material same = Material.getMaterial(ALL[FIRST + i].name().substring(Material.LEGACY_PREFIX.length()));
            if (same == null) {
                String to = LegacyNames.newName(
                        "org/bukkit/Material", ALL[FIRST + i].name().substring(Material.LEGACY_PREFIX.length()));
                same = to != null ? Material.getMaterial(to) : null;
            }
            if (same != null && item[i * 16] == null && block[i * 16] == null) {
                item[i * 16] = same;
            }
        }
        Material[] legacyItem = new Material[FIRST];
        Material[] legacyBlock = new Material[FIRST];
        Map<Material, List<Variant>> variants = new HashMap<>();
        for (int index = 0; index < COUNT * 16; index++) {
            Material legacy = ALL[FIRST + index / 16];
            if (item[index] != null && legacyItem[item[index].ordinal()] == null) {
                legacyItem[item[index].ordinal()] = legacy;
            }
            if (block[index] != null) {
                if (legacyBlock[block[index].ordinal()] == null) {
                    legacyBlock[block[index].ordinal()] = legacy;
                }
                variants.computeIfAbsent(block[index], k -> new ArrayList<>())
                        .add(new Variant(index, state[index] != null ? props(state[index]) : Map.of()));
            }
        }
        return new Table(item, block, state, legacyItem, legacyBlock, variants);
    }

    private static Material byKey(String key) {
        if (key.equals("-")) {
            return null;
        }
        return Material.getMaterial(key.substring(key.indexOf(':') + 1).toUpperCase(Locale.ROOT));
    }

    private static Map<String, String> props(String state) {
        Map<String, String> out = new HashMap<>();
        int open = state.indexOf('[');
        if (open < 0) {
            return out;
        }
        for (String p : state.substring(open + 1, state.length() - 1).split(",")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                out.put(p.substring(0, eq), p.substring(eq + 1));
            }
        }
        return out;
    }

    private static int index(Material legacy, int data) {
        return (legacy.ordinal() - FIRST) * 16 + (data & 15);
    }

    /**
     * Today's material of a legacy one with a data value ({@code LEGACY_WOOL}, 14: {@code RED_WOOL}),
     * the item or the block first; {@code AIR} when there is none. A modern material is returned as it is.
     */
    public static Material modern(Material material, int data, boolean itemPriority) {
        if (material == null || !material.isLegacy()) {
            return material;
        }
        if (material == Material.LEGACY_MONSTER_EGG && data != 0) {
            // The data value of a spawn egg is the legacy id of its entity.
            org.bukkit.entity.EntityType entity = org.bukkit.entity.EntityType.fromId(data & 0xff);
            Material egg = entity == null ? null : Material.getMaterial(entity.name() + "_SPAWN_EGG");
            if (egg != null) {
                return egg;
            }
        }
        Table t = table();
        int at = index(material, data);
        int base = index(material, 0);
        Material[] first = itemPriority ? t.item : t.block;
        Material[] second = itemPriority ? t.block : t.item;
        Material m = first[at] != null
                ? first[at]
                : second[at] != null ? second[at] : first[base] != null ? first[base] : second[base];
        return m != null ? m : Material.AIR;
    }

    /** The block state of a legacy block with a data value, null when it is no block. */
    public static BlockData blockData(Material material, int data) {
        if (material == null || !material.isLegacy()) {
            return material != null && material.isBlock() ? material.createBlockData() : null;
        }
        Table t = table();
        String state = t.state[index(material, data)];
        if (state != null) {
            try {
                return org.bukkit.Bukkit.createBlockData(state);
            } catch (IllegalArgumentException e) {
                // a property Soulshale names otherwise: the block's default state
            }
        }
        Material m = modern(material, data, false);
        return m.isBlock() ? m.createBlockData() : null;
    }

    /**
     * The legacy material of today's one ({@code RED_WOOL}: {@code LEGACY_WOOL}), the item or the
     * block first; {@code LEGACY_AIR} when there is none, as on Paper. A legacy one is returned as it is.
     */
    public static Material legacy(Material material, boolean itemPriority) {
        if (material == null || material.isLegacy()) {
            return material;
        }
        if (material.name().endsWith("_SPAWN_EGG")) {
            return Material.LEGACY_MONSTER_EGG;
        }
        Table t = table();
        Material[] first = itemPriority ? t.legacyItem : t.legacyBlock;
        Material[] second = itemPriority ? t.legacyBlock : t.legacyItem;
        Material m = first[material.ordinal()] != null ? first[material.ordinal()] : second[material.ordinal()];
        return m != null ? m : Material.LEGACY_AIR;
    }

    /** The legacy material and data value of a block state ({@code Block.getData}, {@code BlockState.getData}). */
    @SuppressWarnings("deprecation")
    public static MaterialData data(BlockData block) {
        Material type = block.getMaterial();
        List<Variant> list = table().variants.get(type);
        if (list == null) {
            return new MaterialData(legacy(type, false));
        }
        Map<String, String> props = props(block.getAsString());
        Variant best = null;
        int bestMatches = -1;
        for (Variant v : list) {
            int matches = 0;
            boolean fits = true;
            for (var e : v.props.entrySet()) {
                String now = props.get(e.getKey());
                if (now == null) {
                    continue;
                }
                if (now.equals(e.getValue())) {
                    matches++;
                } else {
                    fits = false;
                    break;
                }
            }
            if (fits && matches > bestMatches) {
                best = v;
                bestMatches = matches;
            }
        }
        if (best == null) {
            best = list.get(0);
        }
        Material legacy = ALL[FIRST + best.index / 16];
        return legacy.getNewData((byte) (best.index % 16));
    }
}
