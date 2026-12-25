// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.registry.RegistryBuilder;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.event.OpenBukkitRegistryEventTypes.EntryAdd;
import io.papermc.paper.registry.event.RegistryEntryAddEvent;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.key.Key;
import org.bukkit.Keyed;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@code RegistryEntryAddEvent}: plugins change entries of the data-driven registries
 * before they are frozen. The handlers of the bootstrap are handed to the server at the end of
 * the layer's load ({@code soulshale.data} 1.7 {@code modify_registry}); the server calls them
 * once per start while it loads its data packs, with each entry as merged from every pack (with
 * the plugins' own composed entries). Handlers run by priority (monitor last), then in order of
 * registration; each gets the entry's builder filled from its JSON, and a changed entry goes back
 * as JSON (and reaches clients whole). {@code /reload} keeps the registries, as on Paper.
 */
final class RegistryModifications {
    private RegistryModifications() {}

    private record Handler(Plugin plugin, EntryAdd<?> config, long order) {}

    /** Handlers by registry name ({@code minecraft:enchantment}). */
    private static final Map<String, List<Handler>> HANDLERS = new LinkedHashMap<>();

    private static long order;
    private static boolean installed;

    /** A plugin's handler (registered in its bootstrap). */
    static synchronized void add(Plugin plugin, EntryAdd<?> config) {
        String registry = config.registry().key().asString();
        if (installed) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    plugin.getName() + " registered a handler of registry_entry_add:" + registry
                            + " after the bootstrap: it never runs");
            return;
        }
        if (RegistryEntries.builder(config.registry()) == null) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Open Bukkit Layer: plugins cannot change entries of " + registry
                            + " (it is not loaded from data packs); the handler of " + plugin.getName()
                            + " never runs");
            return;
        }
        register(plugin, config);
    }

    /** Adds a handler without the checks of {@link #add} (the self test, after the bootstrap). */
    static synchronized void register(Plugin plugin, EntryAdd<?> config) {
        HANDLERS.computeIfAbsent(config.registry().key().asString(), r -> new ArrayList<>())
                .add(new Handler(plugin, config, order++));
    }

    /** In the layer's load, after the bootstrap: hands the handlers to the server. */
    static synchronized void install() {
        installed = true;
        if (HANDLERS.isEmpty()) {
            return;
        }
        MemorySegment run = Native.upcall(RegistryModifications.class, "modify", SoulData.Fn.RegistryEntryFn);
        for (var e : HANDLERS.entrySet()) {
            for (String entry : entries(e.getValue())) {
                var s = Native.scratchKept();
                MemorySegment spec = s.alloc(SoulData.RegistryModifierSpec.SIZE);
                spec.fill((byte) 0);
                spec.set(JAVA_INT, SoulData.RegistryModifierSpec.size, (int) SoulData.RegistryModifierSpec.SIZE);
                spec.asSlice(SoulData.RegistryModifierSpec.registry, SoulCore.Str.SIZE)
                        .copyFrom(s.str(e.getKey()));
                spec.asSlice(SoulData.RegistryModifierSpec.entry, SoulCore.Str.SIZE)
                        .copyFrom(s.str(entry));
                spec.set(ADDRESS, SoulData.RegistryModifierSpec.run, run);
                int status = SoulData.modify_registry(Native.plugin, spec);
                if (status != SoulCore.STATUS_OK) {
                    Native.log(
                            SoulCore.LOG_LEVEL_WARN,
                            "Open Bukkit Layer: the entries of " + e.getKey() + " cannot be changed ("
                                    + (status == SoulCore.STATUS_UNSUPPORTED
                                            ? "the server is too old, it needs data 1.7"
                                            : String.valueOf(Native.lastError()))
                                    + "); the plugins' changes are left out");
                }
            }
        }
    }

    /** The entries the server calls a registry's handlers for: their keys, or every entry ({@code ""}). */
    private static Set<String> entries(List<Handler> handlers) {
        Set<String> keys = new LinkedHashSet<>();
        for (Handler h : handlers) {
            TypedKey<?> key = h.config.key();
            if (key == null) {
                return Set.of("");
            }
            keys.add(key.key().asString());
        }
        return keys;
    }

    private static synchronized List<Handler> handlers(String registry) {
        List<Handler> list = new ArrayList<>(HANDLERS.getOrDefault(registry, List.of()));
        list.sort(Comparator.<Handler>comparingInt(h -> h.config.priority()).thenComparingLong(Handler::order));
        return list;
    }

    @SuppressWarnings("unused")
    private static int modify(
            MemorySegment user, MemorySegment registry, MemorySegment entry, MemorySegment json, MemorySegment out) {
        try {
            String name = Native.string(registry);
            String id = Native.string(entry);
            String changed = change(name, id, Native.string(json));
            if (changed != null) {
                Events.setText(out, changed, 0);
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Changing a registry entry failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    /** The entry {@code id} of {@code registry} as the handlers change it; null when unchanged. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static String change(String registry, String id, String json) {
        RegistryKey<?> key = BootstrapEvents.registryKey(registry);
        RegistryEntries.Builder builder = key == null ? null : RegistryEntries.builder(key);
        if (builder == null) {
            return null;
        }
        JsonObject original = JsonParser.parseString(json).getAsJsonObject();
        builder.load(original);
        TypedKey typed = TypedKey.create((RegistryKey) key, Key.key(id));
        RegistryEntryAddEvent event = new Event(key, typed, (RegistryBuilder) builder);
        for (Handler h : handlers(registry)) {
            EntryAdd config = h.config;
            if (!config.accepts(typed)) {
                continue;
            }
            try {
                config.run(event);
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "registry_entry_add:" + registry + " of " + h.plugin.getName() + " failed for " + id + ": "
                                + Native.trace(t));
            }
        }
        JsonObject now = builder.json();
        return now.equals(original) ? null : now.toString();
    }

    /** {@code RegistryEntryAddEvent} of one entry. */
    private record Event<T, B extends RegistryBuilder<T>>(RegistryKey<T> registryKey, TypedKey<T> key, B builder)
            implements RegistryEntryAddEvent<T, B> {
        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public <V extends Keyed> Tag<V> getOrCreateTag(TagKey<V> tag) {
            return new BootstrapEvents.TagRef(tag);
        }

        @Override
        public io.papermc.paper.registry.event.RegistryFactory factory() {
            return RegistryHolderFactory.INSTANCE;
        }
    }
}
