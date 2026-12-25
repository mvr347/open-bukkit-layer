// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonObject;
import io.papermc.paper.loot.LootContextKey;
import io.papermc.paper.loot.LootContextKeys;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;

/**
 * Vanilla's loot context parameter sets (the {@code type} of a loot table): the parameters each
 * requires and the ones it also allows, as Paper's {@link LootContextKey}s. A table names its set
 * in its definition; one without (or one this layer cannot read) uses {@code generic}.
 */
final class LootParamSets {
    private LootParamSets() {}

    /** A set's required and allowed parameters; {@code internal} when it requires one the API has no key for. */
    record ParamSet(Set<LootContextKey> required, Set<LootContextKey> allowed, boolean internal) {}

    private static final String ALL = "this_entity last_damage_player damage_source attacking_entity"
            + " direct_attacking_entity origin block_state block_entity tool explosion_radius"
            + " additional_cost_component_allowed container interacting_entity target_entity"
            + " enchantment_active enchantment_level";

    /** Vanilla's sets: name, then the required parameters, a bar, the optional ones. */
    private static final List<String> SETS = List.of(
            "empty |",
            "generic " + ALL + " |",
            "chest origin | this_entity",
            "command_predicate origin | this_entity",
            "command_modifier origin | this_entity",
            "command_slot_source origin container | this_entity",
            "command_compute_default origin | this_entity",
            "command_compute_position origin block_state | this_entity block_entity",
            "command_compute_entity origin target_entity | this_entity",
            "selector origin this_entity |",
            "villager_trade origin this_entity additional_cost_component_allowed |",
            "fishing origin tool | this_entity",
            "entity this_entity origin damage_source | attacking_entity direct_attacking_entity last_damage_player",
            "equipment origin this_entity |",
            "archaeology origin this_entity tool |",
            "gift origin this_entity |",
            "barter this_entity |",
            "vault origin | this_entity tool",
            "advancement_reward this_entity origin |",
            "advancement_entity this_entity origin |",
            "advancement_location this_entity origin tool block_state | block_entity",
            "block_use this_entity origin block_state |",
            "block block_state origin tool | this_entity block_entity explosion_radius",
            "shearing origin this_entity tool |",
            "entity_interact target_entity tool | interacting_entity",
            "block_interact block_state origin | block_entity interacting_entity tool",
            "container_process block_entity block_state container origin |",
            "enchanted_damage this_entity enchantment_level origin damage_source"
                    + " | direct_attacking_entity attacking_entity",
            "enchanted_item tool enchantment_level |",
            "enchanted_location this_entity enchantment_level origin enchantment_active |",
            "enchanted_entity this_entity enchantment_level origin |",
            "hit_block this_entity enchantment_level origin block_state |");

    private static final Map<String, ParamSet> BY_NAME = new HashMap<>();
    private static final Map<NamespacedKey, ParamSet> BY_TABLE = new ConcurrentHashMap<>();

    static {
        Map<String, LootContextKey> keys = new HashMap<>();
        for (var f : LootContextKeys.class.getFields()) {
            try {
                if (f.get(null) instanceof LootContextKey k) {
                    keys.put(k.key().value(), k);
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        for (String line : SETS) {
            String[] parts = line.split("\\|", -1);
            String[] head = parts[0].trim().split(" ");
            Set<LootContextKey> required = new LinkedHashSet<>();
            Set<LootContextKey> allowed = new LinkedHashSet<>();
            boolean internal = false;
            for (int i = 1; i < head.length; i++) {
                LootContextKey k = keys.get(head[i]);
                if (k == null) {
                    internal = true;
                } else {
                    required.add(k);
                    allowed.add(k);
                }
            }
            for (String name : parts[1].trim().split(" ")) {
                if (!name.isEmpty() && keys.get(name) != null) {
                    allowed.add(keys.get(name));
                }
            }
            BY_NAME.put("minecraft:" + head[0], new ParamSet(Set.copyOf(required), Set.copyOf(allowed), internal));
        }
    }

    /** The parameter set of a table: its definition's {@code type}, {@code generic} when unknown. */
    static ParamSet of(NamespacedKey table) {
        return BY_TABLE.computeIfAbsent(table, t -> {
            String name = "data/" + t.getNamespace() + "/loot_table/" + t.getKey() + ".json";
            Map<String, byte[]> files = VanillaJar.read(name::equals);
            String type = VanillaJar.json(files, name) instanceof JsonObject o && o.has("type")
                    ? o.get("type").getAsString()
                    : "minecraft:generic";
            return BY_NAME.getOrDefault(
                    type.contains(":") ? type : "minecraft:" + type, BY_NAME.get("minecraft:generic"));
        });
    }
}
