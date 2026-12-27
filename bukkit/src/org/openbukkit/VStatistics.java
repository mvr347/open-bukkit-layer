// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Locale;
import java.util.Map;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.EntityType;

/** Bukkit's statistics as Vanilla's scoreboard criteria names ({@code minecraft.custom:minecraft.jump}). */
final class VStatistics {
    private VStatistics() {}

    /** Bukkit names whose Vanilla statistic is named differently; the others are the lower-case name. */
    private static final Map<String, String> RENAMED = Map.ofEntries(
            Map.entry("armor_cleaned", "clean_armor"),
            Map.entry("banner_cleaned", "clean_banner"),
            Map.entry("drop_count", "drop"),
            Map.entry("cake_slices_eaten", "eat_cake_slice"),
            Map.entry("item_enchanted", "enchant_item"),
            Map.entry("cauldron_filled", "fill_cauldron"),
            Map.entry("cauldron_used", "use_cauldron"),
            Map.entry("dispenser_inspected", "inspect_dispenser"),
            Map.entry("dropper_inspected", "inspect_dropper"),
            Map.entry("hopper_inspected", "inspect_hopper"),
            Map.entry("beacon_interaction", "interact_with_beacon"),
            Map.entry("brewingstand_interaction", "interact_with_brewingstand"),
            Map.entry("crafting_table_interaction", "interact_with_crafting_table"),
            Map.entry("furnace_interaction", "interact_with_furnace"),
            Map.entry("chest_opened", "open_chest"),
            Map.entry("enderchest_opened", "open_enderchest"),
            Map.entry("shulker_box_opened", "open_shulker_box"),
            Map.entry("noteblock_played", "play_noteblock"),
            Map.entry("noteblock_tuned", "tune_noteblock"),
            Map.entry("record_played", "play_record"),
            Map.entry("play_one_minute", "play_time"),
            Map.entry("flower_potted", "pot_flower"),
            Map.entry("trapped_chest_triggered", "trigger_trapped_chest"));

    /** The Vanilla statistic type of Bukkit's typed statistics. */
    private static final Map<Statistic, String> TYPES = Map.of(
            Statistic.MINE_BLOCK, "mined",
            Statistic.CRAFT_ITEM, "crafted",
            Statistic.USE_ITEM, "used",
            Statistic.BREAK_ITEM, "broken",
            Statistic.PICKUP, "picked_up",
            Statistic.DROP, "dropped",
            Statistic.KILL_ENTITY, "killed",
            Statistic.ENTITY_KILLED_BY, "killed_by");

    /** An untyped statistic. */
    static String criteria(Statistic statistic) {
        if (statistic == null) {
            throw new IllegalArgumentException("Statistic cannot be null");
        }
        if (statistic.getType() != Statistic.Type.UNTYPED) {
            throw new IllegalArgumentException("Must supply additional parameter for this statistic");
        }
        String name = statistic.name().toLowerCase(Locale.ROOT);
        return "minecraft.custom:minecraft." + RENAMED.getOrDefault(name, name);
    }

    /** A block or item statistic. */
    static String criteria(Statistic statistic, Material material) {
        if (statistic == null || material == null) {
            throw new IllegalArgumentException("Statistic and material cannot be null");
        }
        Statistic.Type type = statistic.getType();
        if (type != Statistic.Type.BLOCK && type != Statistic.Type.ITEM) {
            throw new IllegalArgumentException("This statistic does not take a Material parameter");
        }
        if (type == Statistic.Type.BLOCK && !material.isBlock()) {
            throw new IllegalArgumentException("Material must be a block");
        }
        return typed(statistic, material, MATERIALS);
    }

    /** An entity statistic. */
    static String criteria(Statistic statistic, EntityType entity) {
        if (statistic == null || entity == null) {
            throw new IllegalArgumentException("Statistic and entity type cannot be null");
        }
        if (statistic.getType() != Statistic.Type.ENTITY) {
            throw new IllegalArgumentException("This statistic does not take an EntityType parameter");
        }
        return typed(statistic, entity, ENTITIES);
    }

    private static final int MATERIALS = Material.values().length;
    private static final int ENTITIES = EntityType.values().length;

    /**
     * The names of the typed statistics that were asked for, by statistic and block, item or entity type:
     * a plugin that saves its players asks for each of them for every player. Threads may write the same name.
     */
    private static final String[][] NAMES = new String[Statistic.values().length][];

    private static <T extends Enum<T> & Keyed> String typed(Statistic statistic, T of, int count) {
        String[] names = NAMES[statistic.ordinal()];
        if (names == null) {
            NAMES[statistic.ordinal()] = names = new String[count];
        }
        String name = names[of.ordinal()];
        if (name == null) {
            String key = of.getKey().toString().replace(':', '.');
            names[of.ordinal()] = name = "minecraft." + TYPES.get(statistic) + ":" + key;
        }
        return name;
    }

    /** A statistic named by its criteria name, with its block or item, or its entity type. */
    record Parsed(Statistic statistic, Material material, EntityType entity) {}

    private static volatile Map<String, Statistic> untyped;

    /** The statistic of a criteria name ({@code minecraft.picked_up:minecraft.stone}); null for none. */
    static Parsed parse(String name) {
        int colon = name.indexOf(':');
        if (colon < 0 || !name.startsWith("minecraft.")) {
            return null;
        }
        String type = name.substring("minecraft.".length(), colon);
        String value = name.substring(colon + 1).replaceFirst("\\.", ":");
        if (type.equals("custom")) {
            Map<String, Statistic> byName = untyped;
            if (byName == null) {
                Map<String, Statistic> m = new java.util.HashMap<>();
                for (Statistic s : Statistic.values()) {
                    if (s.getType() == Statistic.Type.UNTYPED) {
                        m.put(criteria(s), s);
                    }
                }
                untyped = byName = m;
            }
            Statistic s = byName.get(name);
            return s == null ? null : new Parsed(s, null, null);
        }
        for (Map.Entry<Statistic, String> t : TYPES.entrySet()) {
            if (!t.getValue().equals(type)) {
                continue;
            }
            Statistic s = t.getKey();
            if (s.getType() == Statistic.Type.ENTITY) {
                org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(value);
                EntityType entity = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
                return entity == null ? null : new Parsed(s, null, entity);
            }
            Material material = Material.matchMaterial(value);
            return material == null ? null : new Parsed(s, material, null);
        }
        return null;
    }
}
