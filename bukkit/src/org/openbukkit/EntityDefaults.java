// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.EntityType;

/**
 * The default attribute bases of entity types ({@code DefaultAttributes}), from the server's
 * {@code minecraft:entity_type} entries; unknown on a server that does not give them.
 */
final class EntityDefaults {
    private EntityDefaults() {}

    private static final Map<EntityType, Map<String, Double>> BASES = new ConcurrentHashMap<>();

    /** Whether the server gives the type's defaults. */
    static boolean known(EntityType type) {
        return type != null && type != EntityType.UNKNOWN && bases(type) != null;
    }

    /** The default base of an attribute of the type, null when the type does not have it or is unknown. */
    static Double base(EntityType type, String attribute) {
        Map<String, Double> bases = type == null || type == EntityType.UNKNOWN ? null : bases(type);
        return bases == null ? null : bases.get(attribute);
    }

    private static Map<String, Double> bases(EntityType type) {
        Map<String, Double> bases = BASES.computeIfAbsent(type, EntityDefaults::read);
        return bases == MISSING ? null : bases;
    }

    /** Marks a type whose entry has no defaults (an older server). */
    private static final Map<String, Double> MISSING = new java.util.HashMap<>();

    private static Map<String, Double> read(EntityType type) {
        com.google.gson.JsonObject entry;
        try {
            entry = VWorldRules.registryEntry(
                    "minecraft:entity_type", type.getKey().toString());
        } catch (UnsupportedOperationException older) {
            return MISSING; // a server without registry entries
        }
        if (!(entry.get("attributes") instanceof com.google.gson.JsonObject o)) return MISSING;
        Map<String, Double> read = new java.util.HashMap<>();
        for (var e : o.entrySet()) read.put(e.getKey(), e.getValue().getAsDouble());
        return Map.copyOf(read);
    }
}
