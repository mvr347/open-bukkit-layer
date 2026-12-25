// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.datacomponent.DataComponentType;
import java.lang.foreign.MemorySegment;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.inventory.meta.ItemMeta;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.abi.SoulItems;
import org.openbukkit.jvm.Native;

/**
 * The facts of an item type that live in its default components (Vanilla's item prototype), read
 * from a fresh stack of it on the server: {@code ItemType.getDefaultData}, fuel and compost
 * values, the meta class.
 */
public final class ItemDefaults {
    private ItemDefaults() {}

    private static final String COMPOSTABLE = "minecraft:compostable";

    /** Compost chances of {@code context_int_provider} ids, read once each. */
    private static final Map<String, Float> CHANCES = new ConcurrentHashMap<>();

    /** The default component {@code id} of {@code item} as SNBT, null when the item has none. */
    static String component(NamespacedKey item, String id) {
        Native.scratch();
        long stack = Api.stackOrEmpty("{id:" + Snbt.quote(item.toString()) + ",count:1}");
        if (stack == SoulCore.ITEM_STACK_EMPTY) {
            return null;
        }
        try {
            return Native.readString(buf -> SoulItems.component(
                    Native.plugin, stack, Native.scratchKept().str(id), buf));
        } finally {
            Api.release(stack);
        }
    }

    /** {@code ItemType.getDefaultData}: the API value of a default component, null without it. */
    @SuppressWarnings("unchecked")
    public static <T> T data(NamespacedKey item, DataComponentType.Valued<T> type) {
        String id = VComponents.id(type);
        String snbt = component(item, id);
        return snbt == null ? null : (T) VComponents.read(id, Snbt.parse(snbt));
    }

    /** {@code ItemType.hasDefaultData}. */
    public static boolean has(NamespacedKey item, DataComponentType type) {
        return component(item, VComponents.id(type)) != null;
    }

    /** {@code ItemType.getDefaultDataTypes}: every component type the item has by default. */
    public static Set<DataComponentType> types(NamespacedKey item) {
        Set<DataComponentType> out = new LinkedHashSet<>();
        for (DataComponentType type : Registry.DATA_COMPONENT_TYPE) {
            if (has(item, type)) {
                out.add(type);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    /** The furnace burn time of the item in ticks ({@code minecraft:cooking_fuel}), 0 for no fuel. */
    public static int fuelTicks(NamespacedKey item) {
        long stack = Api.stackOrEmpty("{id:" + Snbt.quote(item.toString()) + ",count:1}");
        if (stack == SoulCore.ITEM_STACK_EMPTY) {
            return 0;
        }
        try {
            MemorySegment out = Native.scratch().alloc(4);
            Ctx.check(SoulItems.fuel_ticks(Native.plugin, stack, out), "ItemType.isFuel");
            return out.get(JAVA_INT, 0);
        } finally {
            Api.release(stack);
        }
    }

    /**
     * The chance that the item raises a composter's level ({@code ComposterBlock}'s chances),
     * from the {@code context_int_provider} its {@code compostable} component names; 0 when it
     * does not compost.
     */
    public static float compostChance(NamespacedKey item) {
        String snbt = component(item, COMPOSTABLE);
        if (snbt == null) {
            return 0;
        }
        Object v = Snbt.parse(snbt);
        Object layers = v instanceof Map<?, ?> m ? m.get("layers") : v;
        if (layers instanceof Number n) {
            return n.intValue() > 0 ? 1 : 0;
        }
        if (layers == null) {
            return 0;
        }
        String id = layers.toString().contains(":") ? layers.toString() : "minecraft:" + layers;
        return CHANCES.computeIfAbsent(id, ItemDefaults::providerChance);
    }

    private static float providerChance(String id) {
        JsonElement json = null;
        var s = Native.scratch();
        if (SoulData.registry_entry(Native.plugin, s.str("minecraft:context_int_provider"), s.str(id), Native.sink(s))
                == SoulCore.STATUS_OK) {
            json = JsonParser.parseString(Native.sunk());
        } else {
            int colon = id.indexOf(':');
            String path =
                    "data/" + id.substring(0, colon) + "/context_int_provider/" + id.substring(colon + 1) + ".json";
            json = VanillaJar.json(VanillaJar.read(path::equals), path);
        }
        return json == null ? 0 : chance(json);
    }

    /**
     * The chance that a compost provider gives at least one layer: a number counts fully or not
     * at all, a weighted list by the weight of its non-zero entries, a dispatcher by its default
     * (a composter that is not empty; an empty one always takes compostable items).
     */
    static float chance(JsonElement provider) {
        if (provider == null || provider.isJsonNull()) {
            return 0;
        }
        if (provider.isJsonPrimitive()) {
            return provider.getAsInt() > 0 ? 1 : 0;
        }
        if (!(provider instanceof JsonObject o) || !o.has("type")) {
            return 0;
        }
        String type = o.get("type").getAsString().replace("minecraft:", "");
        switch (type) {
            case "constant" -> {
                return o.get("value").getAsInt() > 0 ? 1 : 0;
            }
            case "number_dispatcher" -> {
                return chance(o.get("default"));
            }
            case "weighted_list" -> {
                if (!(o.get("distribution") instanceof JsonArray list)) {
                    return 0;
                }
                double total = 0;
                double hits = 0;
                for (JsonElement e : list) {
                    JsonObject entry = e.getAsJsonObject();
                    double weight = entry.get("weight").getAsDouble();
                    total += weight;
                    hits += weight * chance(entry.get("data"));
                }
                return total <= 0 ? 0 : (float) (hits / total);
            }
            default -> {
                return 0;
            }
        }
    }

    /** {@code ItemType.getItemMetaClass}: the meta interface the layer gives stacks of {@code type}. */
    public static Class<? extends ItemMeta> metaClass(Material type) {
        return VItemMetaReading.metaInterface(type);
    }
}
