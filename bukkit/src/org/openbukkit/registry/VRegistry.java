// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import com.google.common.collect.Iterators;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * A registry of the server, by name (e.g. {@code minecraft:enchantment}). Entries are created on
 * first use: block and item types with their Vanilla facts, enum constants by key, and for every
 * other type a keyed stand-in whose other methods throw {@link UnsupportedOperationException}.
 */
final class VRegistry<T extends Keyed> implements Registry<T> {
    private final RegistryKey<T> key;
    private final Class<T> type;
    private final Function<NamespacedKey, T> factory;
    private final Map<NamespacedKey, T> entries = new ConcurrentHashMap<>();
    private final Map<T, NamespacedKey> keys = new ConcurrentHashMap<>();
    /** Entry names of the server's registry; null when the server does not know it. */
    private volatile Set<NamespacedKey> names;

    VRegistry(RegistryKey<T> key, Class<T> type) {
        this.key = key;
        this.type = type;
        this.factory = factory(key, type);
    }

    @SuppressWarnings("unchecked")
    private static <T> Function<NamespacedKey, T> factory(RegistryKey<T> registry, Class<T> type) {
        if (type == BlockType.class) {
            return k -> (T) VBlockType.create(k);
        }
        if (type == ItemType.class) {
            return k -> (T) VItemType.create(k);
        }
        if (type.isEnum()) {
            return k -> {
                for (T c : type.getEnumConstants()) {
                    if (c instanceof Keyed keyed && k.equals(keyOf(keyed))) {
                        return c;
                    }
                }
                return null;
            };
        }
        String kind = registry.key().value();
        String prefix = kind.substring(kind.lastIndexOf('/') + 1);
        Function<NamespacedKey, Object> data =
                type.isInterface() ? VDataEntry.factory(type, registry.key().asString()) : null;
        if (data != null) {
            return k -> {
                initialize(type);
                return (T) data.apply(k);
            };
        }
        if (type.isInterface()) {
            Class<?>[][] faces = {standInInterfaces(type)};
            return k -> {
                // The type's own static constants read this registry: initialise it first, so a
                // proxy is never made while its class is half initialised.
                initialize(type);
                try {
                    return (T)
                            Proxy.newProxyInstance(type.getClassLoader(), faces[0], new KeyedStandIn(k, type, prefix));
                } catch (RuntimeException | Error e) {
                    if (faces[0].length == 1) {
                        throw e;
                    }
                    // A sub-interface the proxy cannot implement: fall back to the type alone.
                    faces[0] = new Class<?>[] {type};
                    return (T)
                            Proxy.newProxyInstance(type.getClassLoader(), faces[0], new KeyedStandIn(k, type, prefix));
                }
            };
        }
        if (Modifier.isAbstract(type.getModifiers())) {
            return k -> (T) KeyedClasses.create(type, k, prefix);
        }
        return k -> null;
    }

    private static void initialize(Class<?> type) {
        try {
            Class.forName(type.getName(), true, type.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The interfaces a stand-in implements: the type and its nested sub-interfaces (e.g.
     * {@code MenuType.Typed}), because API constants cast registry entries to those.
     */
    private static Class<?>[] standInInterfaces(Class<?> type) {
        java.util.List<Class<?>> out = new java.util.ArrayList<>();
        out.add(type);
        for (Class<?> c : type.getClasses()) {
            if (c.isInterface() && type.isAssignableFrom(c)) {
                out.add(c);
            }
        }
        return out.toArray(Class<?>[]::new);
    }

    private static NamespacedKey keyOf(Keyed keyed) {
        try {
            return keyed.getKey();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Set<NamespacedKey> names() {
        Set<NamespacedKey> n = names;
        if (n == null) {
            synchronized (this) {
                n = names;
                if (n == null) {
                    n = load();
                    if (n == null) {
                        // The server does not answer while plugins load: ask again later.
                        return Set.of();
                    }
                    names = n;
                }
            }
        }
        return n;
    }

    private Set<NamespacedKey> load() {
        MemorySegment registry = Native.scratch().str(key.key().asString());
        int[] status = {SoulCore.STATUS_OK};
        List<String> entries;
        try {
            entries = Native.strings(sink -> status[0] = SoulData.registry_entries(Native.plugin, registry, sink));
        } catch (UnsupportedOperationException e) {
            // No server (the self test) or one without the call: every key is taken as known.
            return Set.of();
        }
        if (entries == null) {
            return status[0] == SoulCore.STATUS_WRONG_PHASE ? null : Set.of();
        }
        Set<NamespacedKey> out = new LinkedHashSet<>();
        for (String line : entries) {
            NamespacedKey k = line.isEmpty() ? null : NamespacedKey.fromString(line);
            if (k != null) {
                out.add(k);
            }
        }
        return out;
    }

    @Override
    public T get(NamespacedKey k) {
        T v = entries.get(k);
        if (v != null) {
            return v;
        }
        Set<NamespacedKey> known = names();
        boolean gone = !known.isEmpty() && !known.contains(k);
        if (gone && !inConstants()) {
            return null;
        }
        v = factory.apply(k);
        if (v == null) {
            return null;
        }
        if (gone) {
            keys.put(v, k);
            logStandIn(k);
            return v;
        }
        T prev = entries.putIfAbsent(k, v);
        if (prev != null) {
            return prev;
        }
        keys.put(v, k);
        return v;
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /**
     * Whether the API's constants ask (a class initialiser of the type or of an API class that
     * holds its constants, {@code DataComponentTypes}): a constant whose entry the server does not
     * have gets a stand-in, so that the class still initialises; plugins asking for that key get
     * null. Such entries: those this Minecraft version no longer has ({@code Fluid.FLOWING_WATER}
     * and {@code Sound.INTENTIONALLY_EMPTY} since 26.4), and on a server of an older Minecraft
     * version the newer ones (logged once per registry at debug level).
     */
    private boolean inConstants() {
        return WALKER.walk(frames -> frames.anyMatch(f -> f.getMethodName().equals("<clinit>")
                && (f.getDeclaringClass() == type || apiConstants(f.getDeclaringClass()))));
    }

    /** A class of the Bukkit or Paper API, loaded with the type (not a plugin's or the layer's). */
    private boolean apiConstants(Class<?> c) {
        String name = c.getName();
        return (name.startsWith("org.bukkit.") || name.startsWith("io.papermc.paper."))
                && c.getClassLoader() == type.getClassLoader();
    }

    /** Whether the stand-ins of this registry were logged. */
    private volatile boolean standInsLogged;

    private void logStandIn(NamespacedKey k) {
        if (!standInsLogged) {
            standInsLogged = true;
            // Debug level: it comes when a plugin first touches the constants, amid its own output.
            Native.log(
                    SoulCore.LOG_LEVEL_DEBUG,
                    "The server has no " + k + " in " + key.key().asString() + " (and maybe more entries the API "
                            + "names): their API constants are stand-ins, lookups by key give null");
        }
    }

    @Override
    public NamespacedKey getKey(T value) {
        NamespacedKey k = keys.get(value);
        return k != null ? k : keyOf(value);
    }

    // ----- Paper's registry tags: the server's tags of this registry (data packs included)

    /** The names of the server's tags of this registry ({@code minecraft:logs}). */
    private List<String> tagNames() {
        return VTag.members(key.key().asString(), "");
    }

    @Override
    public boolean hasTag(TagKey<T> tag) {
        return tag.registryKey().equals(key) && tagNames().contains(tag.key().asString());
    }

    @Override
    public Tag<T> getTag(TagKey<T> tag) {
        if (!hasTag(tag)) {
            throw new java.util.NoSuchElementException("No tag " + tag.key().asString() + " in registry "
                    + key.key().asString());
        }
        return tag(key, tag);
    }

    @Override
    public Collection<Tag<T>> getTags() {
        List<Tag<T>> out = new java.util.ArrayList<>();
        for (String name : tagNames()) {
            out.add(tag(key, TagKey.create(key, net.kyori.adventure.key.Key.key(name))));
        }
        return out;
    }

    /** A tag of a registry with the entries the server resolves it to. */
    static <T extends Keyed> Tag<T> tag(RegistryKey<T> registry, TagKey<T> tag) {
        List<io.papermc.paper.registry.TypedKey<T>> values = new java.util.ArrayList<>();
        for (String id : VTag.members(registry.key().asString(), tag.key().asString())) {
            values.add(io.papermc.paper.registry.TypedKey.create(registry, net.kyori.adventure.key.Key.key(id)));
        }
        return new RegistryTag<>(registry, tag, List.copyOf(values));
    }

    /**
     * A holder set of a data-driven definition as Paper's key set: a {@code #tag}, one id or a
     * list of ids; empty when absent.
     */
    static <T extends Keyed> io.papermc.paper.registry.set.RegistryKeySet<T> holderSet(
            RegistryKey<T> registry, com.google.gson.JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsString().startsWith("#")) {
            return tag(
                    registry,
                    TagKey.create(
                            registry,
                            net.kyori.adventure.key.Key.key(e.getAsString().substring(1))));
        }
        List<io.papermc.paper.registry.TypedKey<T>> keys = new java.util.ArrayList<>();
        if (e != null && e.isJsonArray()) {
            e.getAsJsonArray()
                    .forEach(x -> keys.add(io.papermc.paper.registry.TypedKey.create(
                            registry, net.kyori.adventure.key.Key.key(x.getAsString()))));
        } else if (e != null && e.isJsonPrimitive()) {
            keys.add(io.papermc.paper.registry.TypedKey.create(
                    registry, net.kyori.adventure.key.Key.key(e.getAsString())));
        }
        return io.papermc.paper.registry.set.RegistrySet.keySet(registry, keys);
    }

    /** Paper's registry tag: its key and the keys of its entries. */
    record RegistryTag<T extends Keyed>(
            RegistryKey<T> registryKey, TagKey<T> tagKey, List<io.papermc.paper.registry.TypedKey<T>> values)
            implements Tag<T> {
        @Override
        public Collection<T> resolve() {
            return resolve(
                    io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(registryKey()));
        }

        @Override
        public Collection<T> resolve(Registry<T> registry) {
            List<T> out = new java.util.ArrayList<>();
            for (io.papermc.paper.registry.TypedKey<T> k : values) {
                T v = registry.get(NamespacedKey.fromString(k.key().asString()));
                if (v == null) {
                    throw new java.util.NoSuchElementException("No " + k.key().asString() + " in "
                            + registryKey.key().asString());
                }
                out.add(v);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override
        public boolean contains(io.papermc.paper.registry.TypedKey<T> valueKey) {
            return values.contains(valueKey);
        }
    }

    @Override
    public Stream<T> stream() {
        return names().stream().map(this::get).filter(java.util.Objects::nonNull);
    }

    @Override
    public Stream<NamespacedKey> keyStream() {
        return names().stream();
    }

    @Override
    public int size() {
        return names().size();
    }

    @Override
    public Iterator<T> iterator() {
        return Iterators.unmodifiableIterator(stream().iterator());
    }

    @Override
    public String toString() {
        return "OpenBukkitRegistry{" + key.key().asString() + " of " + type.getSimpleName() + "}";
    }
}
