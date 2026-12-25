// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Protocol ids of registry entries (entity types, sound events), from the server. */
final class Registries {
    private Registries() {}

    private static volatile Table entityTypes;
    private static volatile Table sounds;
    private static final Map<String, Table> TABLES = new java.util.concurrent.ConcurrentHashMap<>();

    /** The protocol ids of a registry, e.g. {@code minecraft:item}. */
    static Table table(String registry) {
        Table t = TABLES.get(registry);
        if (t == null) {
            t = Table.load(registry);
            if (!t.names().isEmpty()) {
                TABLES.put(registry, t);
            }
        }
        return t;
    }

    static Table items() {
        return table("minecraft:item");
    }

    /** The names of a registry in protocol id order and their ids. */
    record Table(List<String> names, Map<String, Integer> ids) {
        static Table load(String registry) {
            var s = Native.scratch();
            List<String> names =
                    Native.strings(sink -> SoulData.registry_entries(Native.plugin, s.str(registry), sink));
            if (names == null) {
                names = List.of();
            }
            Map<String, Integer> ids = new HashMap<>();
            for (int i = 0; i < names.size(); i++) {
                ids.put(names.get(i), i);
            }
            return new Table(names, ids);
        }

        String name(int id) {
            return id >= 0 && id < names.size() ? names.get(id) : null;
        }

        int id(String name) {
            return ids.getOrDefault(name, -1);
        }
    }

    private static Table entityTypes() {
        Table t = entityTypes;
        if (t == null) {
            t = Table.load("minecraft:entity_type");
            entityTypes = t;
        }
        return t;
    }

    private static Table sounds() {
        Table t = sounds;
        if (t == null) {
            t = Table.load("minecraft:sound_event");
            sounds = t;
        }
        return t;
    }

    static EntityType entityType(int id) {
        String name = entityTypes().name(id);
        if (name == null) {
            return EntityType.UNKNOWN;
        }
        for (EntityType type : EntityType.values()) {
            if (type != EntityType.UNKNOWN && type.getKey().toString().equals(name)) {
                return type;
            }
        }
        return EntityType.UNKNOWN;
    }

    static int entityTypeId(EntityType type) {
        if (type == null || type == EntityType.UNKNOWN) {
            throw new IllegalArgumentException("Open Bukkit Layer: entity type " + type + " has no protocol id");
        }
        int id = entityTypes().id(type.getKey().toString());
        if (id < 0) {
            throw new IllegalArgumentException("Open Bukkit Layer: unknown entity type " + type);
        }
        return id;
    }

    /** The sound of a registry id; null when Bukkit does not know it. */
    static Sound sound(int id) {
        String name = sounds().name(id);
        return name == null ? null : sound(name);
    }

    static Sound sound(String key) {
        NamespacedKey k = NamespacedKey.fromString(key);
        return k == null ? null : Registry.SOUNDS.get(k);
    }

    /** The registry id of a sound, -1 for one the server does not have. */
    static int soundId(Sound sound) {
        return sounds().id(sound.getKey().toString());
    }
}
