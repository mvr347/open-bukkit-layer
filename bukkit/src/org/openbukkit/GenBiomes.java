// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Biome;

/** The numeric biome ids of a generated world (the server's registry order) and their Bukkit biomes. */
final class GenBiomes {
    private final String[] keys;
    private final Biome[] biomes;
    private final Map<String, Integer> ids = new ConcurrentHashMap<>();
    private final Map<Biome, Integer> byBiome = new ConcurrentHashMap<>();

    GenBiomes(String[] keys) {
        this.keys = keys;
        this.biomes = new Biome[keys.length];
        for (int i = 0; i < keys.length; i++) {
            ids.put(keys[i], i);
        }
    }

    /** The biome of an id, plains for an unknown one. */
    Biome biome(int id) {
        if (id < 0 || id >= biomes.length) {
            return Biome.PLAINS;
        }
        Biome b = biomes[id];
        if (b == null) {
            NamespacedKey key = NamespacedKey.fromString(keys[id]);
            b = key == null ? null : Registry.BIOME.get(key);
            biomes[id] = b = b != null ? b : Biome.PLAINS;
        }
        return b;
    }

    /** The key of an id, plains for an unknown one. */
    String key(int id) {
        return id < 0 || id >= keys.length ? "minecraft:plains" : keys[id];
    }

    /** The id of a biome key, -1 for null or one the world does not have. */
    int id(String key) {
        Integer id = key == null ? null : ids.get(key);
        return id == null ? -1 : id;
    }

    /** The id of a biome, -1 for null or one the world does not have. */
    int id(Biome biome) {
        if (biome == null) {
            return -1;
        }
        Integer id = byBiome.get(biome);
        if (id == null) {
            Integer known = ids.get(biome.getKey().toString());
            id = known == null ? -1 : known;
            byBiome.put(biome, id);
        }
        return id;
    }
}
