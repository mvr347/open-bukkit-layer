// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VItemMeta.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;

/** Item metas read from item components and from configuration: the meta kind of an item type, the components of flags and their registry order, attribute modifiers. */
final class VItemMetaReading {
    private VItemMetaReading() {}

    /** The meta interface of {@link VItemMeta#create}'s meta for {@code type}: the most specific of its kinds. */
    @SuppressWarnings("unchecked")
    static Class<? extends ItemMeta> metaInterface(Material type) {
        Class<?>[] kinds = kind(type);
        for (Class<?> k : kinds) {
            if (java.util.Arrays.stream(kinds).allMatch(o -> o.isAssignableFrom(k))) {
                return (Class<? extends ItemMeta>) k;
            }
        }
        return kinds.length > 0 ? (Class<? extends ItemMeta>) kinds[0] : ItemMeta.class;
    }

    static Class<?>[] kind(Material type) {
        String n = type.name();
        Class<?> k;
        if (n.endsWith("_SPAWN_EGG")) {
            k = org.bukkit.inventory.meta.SpawnEggMeta.class;
        } else if (n.startsWith("LEATHER_") || n.equals("WOLF_ARMOR")) {
            k = org.bukkit.inventory.meta.LeatherArmorMeta.class;
        } else if (n.endsWith("_BANNER") && !n.contains("WALL")) {
            k = org.bukkit.inventory.meta.BannerMeta.class;
        } else if (n.equals("SHIELD")) {
            // The base is the shield meta (a banner meta); the generated class adds the block state's.
            return new Class<?>[] {
                org.bukkit.inventory.meta.ShieldMeta.class, org.bukkit.inventory.meta.BlockStateMeta.class
            };
        } else if (n.endsWith("SHULKER_BOX")) {
            k = org.bukkit.inventory.meta.BlockStateMeta.class;
        } else {
            k = switch (n) {
                case "PLAYER_HEAD" -> org.bukkit.inventory.meta.SkullMeta.class;
                case "POTION", "SPLASH_POTION", "LINGERING_POTION", "TIPPED_ARROW" ->
                    org.bukkit.inventory.meta.PotionMeta.class;
                case "ENCHANTED_BOOK" -> org.bukkit.inventory.meta.EnchantmentStorageMeta.class;
                case "GOAT_HORN" -> org.bukkit.inventory.meta.MusicInstrumentMeta.class;
                case "WRITTEN_BOOK", "WRITABLE_BOOK" -> org.bukkit.inventory.meta.BookMeta.class;
                case "FIREWORK_ROCKET" -> org.bukkit.inventory.meta.FireworkMeta.class;
                case "FIREWORK_STAR" -> org.bukkit.inventory.meta.FireworkEffectMeta.class;
                case "FILLED_MAP" -> org.bukkit.inventory.meta.MapMeta.class;
                case "COMPASS" -> org.bukkit.inventory.meta.CompassMeta.class;
                case "CROSSBOW" -> org.bukkit.inventory.meta.CrossbowMeta.class;
                case "BUNDLE" -> org.bukkit.inventory.meta.BundleMeta.class;
                case "SUSPICIOUS_STEW" -> org.bukkit.inventory.meta.SuspiciousStewMeta.class;
                case "ARMOR_STAND" -> com.destroystokyo.paper.inventory.meta.ArmorStandMeta.class;
                case "KNOWLEDGE_BOOK" -> org.bukkit.inventory.meta.KnowledgeBookMeta.class;
                case "OMINOUS_BOTTLE" -> org.bukkit.inventory.meta.OminousBottleMeta.class;
                case "AXOLOTL_BUCKET" -> org.bukkit.inventory.meta.AxolotlBucketMeta.class;
                case "TROPICAL_FISH_BUCKET" -> org.bukkit.inventory.meta.TropicalFishBucketMeta.class;
                default -> null;
            };
        }
        if ((k == null || k == org.bukkit.inventory.meta.LeatherArmorMeta.class)
                && VMetaKinds.VArmorMeta.trimmable(type)) {
            // Armor that takes trims (the trimmable_armor item tag); dyeable armor is also colourable.
            return k == null
                    ? new Class<?>[] {org.bukkit.inventory.meta.ArmorMeta.class}
                    : new Class<?>[] {
                        org.bukkit.inventory.meta.ArmorMeta.class, k, org.bukkit.inventory.meta.ColorableArmorMeta.class
                    };
        }
        return k == null || k == ItemMeta.class ? new Class<?>[0] : new Class<?>[] {k};
    }

    static ItemFlag flagOf(String component) {
        return switch (component.replace("minecraft:", "")) {
            case "enchantments" -> ItemFlag.HIDE_ENCHANTS;
            case "attribute_modifiers" -> ItemFlag.HIDE_ATTRIBUTES;
            case "unbreakable" -> ItemFlag.HIDE_UNBREAKABLE;
            case "can_break" -> ItemFlag.HIDE_DESTROYS;
            case "can_place_on" -> ItemFlag.HIDE_PLACED_ON;
            case "dyed_color" -> ItemFlag.HIDE_DYE;
            case "trim" -> ItemFlag.HIDE_ARMOR_TRIM;
            case "stored_enchantments" -> ItemFlag.HIDE_STORED_ENCHANTS;
            default -> null;
        };
    }

    static List<String> hiddenOf(ItemFlag f) {
        return switch (f.name()) {
            case "HIDE_ENCHANTS" -> List.of("minecraft:enchantments");
            case "HIDE_ATTRIBUTES" -> List.of("minecraft:attribute_modifiers");
            case "HIDE_UNBREAKABLE" -> List.of("minecraft:unbreakable");
            case "HIDE_DESTROYS" -> List.of("minecraft:can_break");
            case "HIDE_PLACED_ON" -> List.of("minecraft:can_place_on");
            case "HIDE_DYE" -> List.of("minecraft:dyed_color");
            case "HIDE_ARMOR_TRIM" -> List.of("minecraft:trim");
            case "HIDE_STORED_ENCHANTS" -> List.of("minecraft:stored_enchantments");
            case "HIDE_ADDITIONAL_TOOLTIP" ->
                List.of(
                        "minecraft:potion_contents",
                        "minecraft:written_book_content",
                        "minecraft:firework_explosion",
                        "minecraft:fireworks",
                        "minecraft:banner_patterns",
                        "minecraft:jukebox_playable");
            default -> List.of();
        };
    }

    /** The positions of the data component types in their registry (Vanilla's order). */
    private static volatile Map<String, Integer> componentOrder;

    /**
     * The components in the order of their types' registry, as the server writes a stack (a
     * component a plugin set first does not come first): its NBT and hover text then match.
     */
    static Map<String, Object> inRegistryOrder(Map<String, Object> components) {
        if (components.size() < 2) {
            return components;
        }
        Map<String, Integer> order = componentOrder;
        if (order == null) {
            try {
                Map<String, Integer> o = new java.util.HashMap<>();
                for (io.papermc.paper.datacomponent.DataComponentType type : org.bukkit.Registry.DATA_COMPONENT_TYPE) {
                    o.put(type.getKey().toString(), o.size());
                }
                if (o.isEmpty()) {
                    return components;
                }
                order = o;
                componentOrder = o;
            } catch (RuntimeException e) {
                return components;
            }
        }
        int n = components.size();
        String[] keys = components.keySet().toArray(new String[n]);
        int[] at = new int[n];
        boolean sorted = true;
        for (int i = 0; i < n; i++) {
            String k = keys[i];
            at[i] = order.getOrDefault(k.startsWith("!") ? k.substring(1) : k, Integer.MAX_VALUE);
            sorted &= i == 0 || at[i - 1] <= at[i];
        }
        if (sorted) {
            return components;
        }
        // a handful of entries: an insertion sort, stable for unknown components
        for (int i = 1; i < n; i++) {
            String k = keys[i];
            int position = at[i];
            int j = i;
            for (; j > 0 && at[j - 1] > position; j--) {
                keys[j] = keys[j - 1];
                at[j] = at[j - 1];
            }
            keys[j] = k;
            at[j] = position;
        }
        Map<String, Object> out = new LinkedHashMap<>(components.size() * 2);
        for (String k : keys) {
            out.put(k, components.get(k));
        }
        return out;
    }

    /** A text of a configuration map: JSON as CraftBukkit writes it, else legacy text. */
    static Component configText(Object v) {
        String s = String.valueOf(v);
        String t = s.strip();
        if (t.startsWith("{") || t.startsWith("[") || t.startsWith("\"")) {
            try {
                return GsonComponentSerializer.gson().deserialize(t);
            } catch (RuntimeException e) {
                // not JSON after all
            }
        }
        return LEGACY.deserialize(s);
    }
    /** An enchantment by key or old Bukkit name ({@code DAMAGE_ALL}). */
    @SuppressWarnings("deprecation")
    static Enchantment enchantmentNamed(String name) {
        NamespacedKey key = NamespacedKey.fromString(name.toLowerCase(Locale.ROOT));
        Enchantment e = key == null ? null : Registry.ENCHANTMENT.get(key);
        if (e != null) {
            return e;
        }
        for (Enchantment x : Registry.ENCHANTMENT) {
            if (x.getName().equalsIgnoreCase(name)) {
                return x;
            }
        }
        return null;
    }
    /** An item of CraftBukkit's meta type names, for maps without an item type. */
    static Material metaTypeMaterial(String metaType) {
        Material m = switch (metaType) {
            case "SKULL" -> Material.PLAYER_HEAD;
            case "LEATHER_ARMOR", "COLORABLE_ARMOR" -> Material.LEATHER_CHESTPLATE;
            case "MAP" -> Material.FILLED_MAP;
            case "POTION" -> Material.POTION;
            case "ENCHANTED" -> Material.ENCHANTED_BOOK;
            case "BOOK" -> Material.WRITABLE_BOOK;
            case "BOOK_SIGNED" -> Material.WRITTEN_BOOK;
            case "FIREWORK" -> Material.FIREWORK_ROCKET;
            case "FIREWORK_EFFECT" -> Material.FIREWORK_STAR;
            case "BANNER" -> Material.WHITE_BANNER;
            case "SPAWN_EGG" -> Material.PIG_SPAWN_EGG;
            case "CROSSBOW" -> Material.CROSSBOW;
            case "SUSPICIOUS_STEW" -> Material.SUSPICIOUS_STEW;
            case "COMPASS" -> Material.COMPASS;
            case "BUNDLE" -> Material.BUNDLE;
            default -> Material.STONE;
        };
        return m;
    }

    /** The {@code meta-type} of a {@link VItemMeta#serialize()} map: the kind of meta, as Paper names it. */
    static String metaType(ItemMeta m, Material type) {
        if (m instanceof org.bukkit.inventory.meta.BookMeta) {
            return type == Material.WRITTEN_BOOK ? "BOOK_SIGNED" : "BOOK";
        }
        if (m instanceof org.bukkit.inventory.meta.ColorableArmorMeta) {
            return "COLORABLE_ARMOR";
        }
        if (m instanceof org.bukkit.inventory.meta.LeatherArmorMeta) {
            return "LEATHER_ARMOR";
        }
        if (m instanceof org.bukkit.inventory.meta.ArmorMeta) {
            return "ARMOR";
        }
        return switch (m) {
            case org.bukkit.inventory.meta.ShieldMeta x -> "SHIELD";
            case org.bukkit.inventory.meta.BannerMeta x -> "BANNER";
            case org.bukkit.inventory.meta.FireworkMeta x -> "FIREWORK";
            case org.bukkit.inventory.meta.FireworkEffectMeta x -> "FIREWORK_EFFECT";
            case org.bukkit.inventory.meta.PotionMeta x -> "POTION";
            case org.bukkit.inventory.meta.SkullMeta x -> "SKULL";
            case org.bukkit.inventory.meta.EnchantmentStorageMeta x -> "ENCHANTED";
            case org.bukkit.inventory.meta.BlockStateMeta x -> "TILE_ENTITY";
            case org.bukkit.inventory.meta.MapMeta x -> "MAP";
            case org.bukkit.inventory.meta.CompassMeta x -> "COMPASS";
            case org.bukkit.inventory.meta.CrossbowMeta x -> "CROSSBOW";
            case org.bukkit.inventory.meta.BundleMeta x -> "BUNDLE";
            case org.bukkit.inventory.meta.SuspiciousStewMeta x -> "SUSPICIOUS_STEW";
            case org.bukkit.inventory.meta.KnowledgeBookMeta x -> "KNOWLEDGE_BOOK";
            case org.bukkit.inventory.meta.SpawnEggMeta x -> "SPAWN_EGG";
            case org.bukkit.inventory.meta.MusicInstrumentMeta x -> "MUSIC_INSTRUMENT";
            case org.bukkit.inventory.meta.OminousBottleMeta x -> "OMINOUS_BOTTLE";
            case org.bukkit.inventory.meta.AxolotlBucketMeta x -> "AXOLOTL_BUCKET";
            case org.bukkit.inventory.meta.TropicalFishBucketMeta x -> "TROPICAL_FISH_BUCKET";
            case com.destroystokyo.paper.inventory.meta.ArmorStandMeta x -> "ARMOR_STAND";
            default -> "UNSPECIFIC";
        };
    }

    static Integer rgb(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        return v instanceof Map<?, ?> m && m.get("rgb") instanceof Number n ? n.intValue() : null;
    }

    // ----- Attribute modifiers

    static String operation(org.bukkit.attribute.AttributeModifier.Operation op) {
        return switch (op) {
            case ADD_NUMBER -> "add_value";
            case ADD_SCALAR -> "add_multiplied_base";
            case MULTIPLY_SCALAR_1 -> "add_multiplied_total";
        };
    }

    static org.bukkit.attribute.AttributeModifier.Operation operation(Object name) {
        return switch (String.valueOf(name)) {
            case "add_multiplied_base" -> org.bukkit.attribute.AttributeModifier.Operation.ADD_SCALAR;
            case "add_multiplied_total" -> org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1;
            default -> org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER;
        };
    }

    static List<Map.Entry<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>> modifiers(Object v) {
        if (v instanceof Map<?, ?> m) {
            v = m.get("modifiers");
        }
        List<Map.Entry<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>> out = new ArrayList<>();
        if (!(v instanceof List<?> l)) {
            return out;
        }
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> e)) {
                continue;
            }
            NamespacedKey type = NamespacedKey.fromString(String.valueOf(e.get("type")));
            NamespacedKey id = NamespacedKey.fromString(String.valueOf(e.get("id")));
            org.bukkit.attribute.Attribute attribute = type == null ? null : Registry.ATTRIBUTE.get(type);
            if (attribute == null || id == null) {
                continue;
            }
            org.bukkit.inventory.EquipmentSlotGroup slot = e.get("slot") == null
                    ? null
                    : org.bukkit.inventory.EquipmentSlotGroup.getByName(String.valueOf(e.get("slot")));
            out.add(Map.entry(
                    attribute,
                    new org.bukkit.attribute.AttributeModifier(
                            id,
                            e.get("amount") instanceof Number n ? n.doubleValue() : 0,
                            operation(e.get("operation")),
                            slot == null ? org.bukkit.inventory.EquipmentSlotGroup.ANY : slot)));
        }
        return out;
    }

    static com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>
            multimap(List<Map.Entry<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>> all) {
        com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> out =
                com.google.common.collect.LinkedHashMultimap.create();
        all.forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }
}
