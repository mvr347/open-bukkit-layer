// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Fluid;
import org.bukkit.GameEvent;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A tag of the server's data packs as a Bukkit {@link Tag} (entries resolved on first use). */
public final class VTag<T extends Keyed> implements Tag<T> {
    private static final Map<String, Tag<?>> CACHE = new ConcurrentHashMap<>();

    private final String registry;
    private final NamespacedKey key;
    private final Class<T> type;
    /** Null until the data packs are loaded, for a tag asked for before them. */
    private volatile Set<T> values;

    private VTag(String registry, NamespacedKey key, Class<T> type, Set<T> values) {
        this.registry = registry;
        this.key = key;
        this.type = type;
        this.values = values;
    }

    /** The server registry of the tag, e.g. {@code minecraft:block}. */
    public String registry() {
        return registry;
    }

    /** The server registry of a Bukkit tag registry name, null for an unknown one. */
    private static String registry(String bukkit) {
        return switch (bukkit) {
            case Tag.REGISTRY_BLOCKS -> "minecraft:block";
            case Tag.REGISTRY_ITEMS -> "minecraft:item";
            case Tag.REGISTRY_FLUIDS -> "minecraft:fluid";
            case Tag.REGISTRY_ENTITY_TYPES -> "minecraft:entity_type";
            case Tag.REGISTRY_GAME_EVENTS -> "minecraft:game_event";
            case org.bukkit.tag.DamageTypeTags.REGISTRY_DAMAGE_TYPES -> "minecraft:damage_type";
            default -> null;
        };
    }

    /** The server registry of a Bukkit tag registry name; an unknown name is an IllegalArgumentException, as on Paper. */
    private static String known(String bukkit) {
        String registry = bukkit == null ? null : registry(bukkit);
        if (registry == null) {
            throw new IllegalArgumentException("Unknown tag registry " + bukkit);
        }
        return registry;
    }

    private static List<String> lines(String registry, String tag) {
        List<String> out = new ArrayList<>();
        return read(registry, tag, out) == SoulCore.STATUS_OK ? out : null;
    }

    /** Reads the tag names of a registry ({@code tag} empty) or a tag's entries into {@code out}; the status. */
    private static int read(String registry, String tag, List<String> out) {
        var s = Native.scratch();
        MemorySegment registryName = s.str(registry);
        MemorySegment tagName = tag.isEmpty() ? null : s.str(tag);
        int status = Native.forEach(
                sink -> tagName == null
                        ? SoulData.registry_tags(Native.plugin, registryName, sink)
                        : SoulData.tag_entries(Native.plugin, registryName, tagName, sink),
                item -> out.add(Native.string(item)));
        if (status == SoulCore.STATUS_WRONG_PHASE) {
            beforePacks = true;
        }
        return status;
    }

    /** Whether a tag was read before the server loaded its data packs (plugins load before them). */
    private static volatile boolean beforePacks;

    /**
     * Whether a tag was read before the data packs loaded since the last call: Paper has them
     * when plugins load, so such a plugin loads again once they are there.
     */
    public static boolean readBeforePacks() {
        boolean was = beforePacks;
        beforePacks = false;
        return was;
    }

    /** The entry ids of a server tag ({@code minecraft:block}, {@code minecraft:logs}); empty for an unknown one. */
    public static List<String> members(String registry, String tag) {
        List<String> l = lines(registry, tag);
        return l == null ? List.of() : l;
    }

    private static final Map<String, java.util.Set<String>> MEMBERS = new ConcurrentHashMap<>();

    /** Whether a server tag (e.g. {@code minecraft:curse} of {@code minecraft:enchantment}) holds an entry. */
    static boolean has(String registry, String tag, NamespacedKey entry) {
        String key = registry + "#" + tag;
        java.util.Set<String> members = MEMBERS.get(key);
        if (members == null) {
            List<String> l = lines(registry, tag);
            if (l == null && beforePacks) {
                return false; // not kept: the tag comes with the data packs
            }
            members = l == null ? java.util.Set.of() : java.util.Set.copyOf(l);
            MEMBERS.put(key, members);
        }
        return members.contains(entry.toString());
    }

    /** {@code Server.getTag}: null for an unknown registry or tag. */
    @SuppressWarnings("unchecked")
    public static <T extends Keyed> Tag<T> get(String bukkitRegistry, NamespacedKey key, Class<T> type) {
        String registry = known(bukkitRegistry);
        String cacheKey = registry + "#" + key + "#" + type.getName();
        Tag<?> cached = CACHE.get(cacheKey);
        if (cached != null) {
            return (Tag<T>) cached;
        }
        List<String> entries = new ArrayList<>();
        int status = read(registry, key.toString(), entries);
        if (status == SoulCore.STATUS_WRONG_PHASE) {
            // Before the data packs (plugins load before them here, after them on Paper): a tag
            // whose entries come with them, so org.bukkit.Tag's constants are not null for good.
            return new VTag<>(registry, key, type, null);
        }
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        Tag<T> tag = new VTag<>(registry, key, type, values(entries, type));
        CACHE.putIfAbsent(cacheKey, tag);
        return tag;
    }

    private static <T> Set<T> values(List<String> entries, Class<T> type) {
        Set<T> values = new LinkedHashSet<>();
        for (String e : entries) {
            T v = value(e, type);
            if (v != null) {
                values.add(v);
            }
        }
        return Collections.unmodifiableSet(values);
    }

    /** {@code Server.getTags}: every tag of a registry. */
    public static <T extends Keyed> Iterable<Tag<T>> all(String bukkitRegistry, Class<T> type) {
        List<String> names = lines(known(bukkitRegistry), "");
        List<Tag<T>> out = new ArrayList<>();
        if (names != null) {
            for (String n : names) {
                NamespacedKey k = NamespacedKey.fromString(n);
                Tag<T> tag = k == null ? null : get(bukkitRegistry, k, type);
                if (tag != null) {
                    out.add(tag);
                }
            }
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    private static <T> T value(String name, Class<T> type) {
        NamespacedKey k = NamespacedKey.fromString(name);
        if (k == null) {
            return null;
        }
        if (type == Material.class) {
            return (T) Material.getMaterial(k.getKey().toUpperCase(Locale.ROOT));
        }
        if (type == EntityType.class) {
            return (T) Registry.ENTITY_TYPE.get(k);
        }
        if (type == Fluid.class) {
            return (T) Registry.FLUID.get(k);
        }
        if (type == GameEvent.class) {
            return (T) Registry.GAME_EVENT.get(k);
        }
        if (type == org.bukkit.damage.DamageType.class) {
            return (T) Registry.DAMAGE_TYPE.get(k);
        }
        return null;
    }

    @Override
    public boolean isTagged(T item) {
        return getValues().contains(item);
    }

    /** The entries; for a tag asked for before the data packs, empty until they are loaded. */
    @Override
    public Set<T> getValues() {
        Set<T> v = values;
        if (v == null) {
            List<String> entries = new ArrayList<>();
            int status = read(registry, key.toString(), entries);
            if (status == SoulCore.STATUS_WRONG_PHASE) {
                return Set.of();
            }
            v = status == SoulCore.STATUS_OK ? values(entries, type) : Set.of();
            values = v;
        }
        return v;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public String toString() {
        return "Tag{" + registry + " " + key + " of " + type.getSimpleName() + "}";
    }
}
