// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.papermc.paper.datapack.DatapackRegistrar;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.registry.RegistryBuilder;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.event.RegistryComposeEvent;
import io.papermc.paper.registry.event.WritableRegistry;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import io.papermc.paper.tag.PostFlattenTagRegistrar;
import io.papermc.paper.tag.PreFlattenTagRegistrar;
import io.papermc.paper.tag.TagEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import org.bukkit.Keyed;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The lifecycle events of bootstrappers that act before the server loads its data packs:
 * {@code DATAPACK_DISCOVERY}, the tag events ({@code TAGS.preFlatten}/{@code postFlatten}) and
 * registry composition ({@code RegistryEvents.X.compose()}). They fire when the plugin's handlers
 * are handed over at load; what they change becomes the plugin's data packs ({@link PluginPacks}),
 * which the server then loads like any other. Tags start from the Vanilla jar's (with earlier
 * plugins' changes; other world packs are not seen). Registry entries of plugins: every data-driven
 * registry with a builder ({@link RegistryEntries}); changes of entries: {@link RegistryModifications}.
 */
final class BootstrapEvents {
    private BootstrapEvents() {}

    static final String DATAPACK_DISCOVERY = "datapack_discovery";
    static final String TAGS_PRE = "tags_pre_flatten:";
    static final String TAGS_POST = "tags_post_flatten:";
    static final String COMPOSE = "registry_compose:";

    /** Tags by registry path ({@code block}), then tag id, as raw tag entries ({@code #minecraft:logs}, {@code ?id} optional). */
    private static final Map<String, Map<String, List<String>>> TAGS = new HashMap<>();

    /** Whether the layer fires handlers of this type at hand-over. */
    static boolean handles(String type) {
        return type.equals(DATAPACK_DISCOVERY)
                || type.startsWith(TAGS_PRE)
                || type.startsWith(TAGS_POST)
                || type.startsWith(COMPOSE);
    }

    /** Fires a handed-over bootstrap handler of {@code plugin} once. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void fire(Plugin plugin, String type, Consumer<LifecycleEvent> handler) {
        LifecycleEvent event;
        if (type.equals(DATAPACK_DISCOVERY)) {
            DatapackRegistrar registrar = PluginPacks.registrar(plugin.getPluginMeta());
            event = (RegistrarEvent<DatapackRegistrar>) () -> registrar;
        } else if (type.startsWith(TAGS_PRE) || type.startsWith(TAGS_POST)) {
            boolean pre = type.startsWith(TAGS_PRE);
            RegistryKey<?> key = registryKey(type.substring((pre ? TAGS_PRE : TAGS_POST).length()));
            if (key == null) {
                return;
            }
            var registrar = pre ? new PreTags(plugin.getName(), key) : new PostTags(plugin.getName(), key);
            event = new ReloadableRegistrarEvent() {
                @Override
                public io.papermc.paper.plugin.lifecycle.event.registrar.Registrar registrar() {
                    return registrar;
                }

                @Override
                public Cause cause() {
                    return Cause.INITIAL;
                }
            };
        } else if (type.startsWith(COMPOSE)) {
            RegistryKey<?> key = registryKey(type.substring(COMPOSE.length()));
            if (key == null) {
                return;
            }
            event = compose(plugin.getName(), key);
        } else {
            return;
        }
        try {
            handler.accept(event);
        } catch (Throwable t) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Lifecycle event " + type + " of " + plugin.getName() + " failed: " + Native.trace(t));
        }
    }

    /** The registry key of a registry's name ({@code minecraft:block}). */
    static RegistryKey<?> registryKey(String name) {
        for (var field : RegistryKey.class.getFields()) {
            try {
                if (field.get(null) instanceof RegistryKey<?> k
                        && k.key().asString().equals(name)) {
                    return k;
                }
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }

    // ----- Tags

    /** The tags of a registry: the Vanilla jar's, with the plugins' changes so far. */
    private static synchronized Map<String, List<String>> tags(String path) {
        return TAGS.computeIfAbsent(path, p -> {
            String prefix = "data/";
            String infix = "/tags/" + p + "/";
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (var f : VanillaJar.read(n -> n.startsWith(prefix) && n.contains(infix) && n.endsWith(".json"))
                    .entrySet()) {
                String name = f.getKey();
                String ns = name.substring(prefix.length(), name.indexOf('/', prefix.length()));
                String id = ns + ":" + name.substring(name.indexOf(infix) + infix.length(), name.length() - 5);
                List<String> entries = new ArrayList<>();
                if (VanillaJar.json(Map.of(name, f.getValue()), name) instanceof JsonObject o
                        && o.get("values") instanceof JsonArray values) {
                    for (JsonElement v : values) {
                        if (v.isJsonPrimitive()) {
                            entries.add(v.getAsString());
                        } else if (v instanceof JsonObject e && e.has("id")) {
                            boolean required =
                                    !e.has("required") || e.get("required").getAsBoolean();
                            entries.add((required ? "" : "?") + e.get("id").getAsString());
                        }
                    }
                }
                out.put(id, entries);
            }
            return out;
        });
    }

    private static String path(RegistryKey<?> key) {
        return key.key().value();
    }

    /** A tag entry of the API as a raw entry. */
    private static String raw(TagEntry<?> e) {
        return (e.isRequired() ? "" : "?") + (e.isTag() ? "#" : "") + e.key().asString();
    }

    @SuppressWarnings("unchecked")
    private static <T> TagEntry<T> entry(RegistryKey<T> registry, String raw) {
        boolean required = !raw.startsWith("?");
        String s = required ? raw : raw.substring(1);
        return s.startsWith("#")
                ? TagEntry.tagEntry(TagKey.create(registry, Key.key(s.substring(1))), required)
                : TagEntry.valueEntry(TypedKey.create(registry, Key.key(s)), required);
    }

    /** The entries of a tag with nested tags resolved (optional missing ones left out). */
    private static Set<String> flatten(Map<String, List<String>> tags, String id, Set<String> seen) {
        Set<String> out = new LinkedHashSet<>();
        if (!seen.add(id)) {
            return out;
        }
        for (String raw : tags.getOrDefault(id, List.of())) {
            String s = raw.startsWith("?") ? raw.substring(1) : raw;
            if (s.startsWith("#")) {
                out.addAll(flatten(tags, s.substring(1), seen));
            } else {
                out.add(s);
            }
        }
        return out;
    }

    /** Records a plugin's change of a tag: {@code replace} for a set tag, else the entries are added. */
    private static synchronized void change(
            String plugin, RegistryKey<?> registry, Key tag, List<String> entries, boolean replace) {
        Map<String, List<String>> tags = tags(path(registry));
        List<String> now = replace ? new ArrayList<>() : new ArrayList<>(tags.getOrDefault(tag.asString(), List.of()));
        now.addAll(entries);
        tags.put(tag.asString(), now);
        String file = "data/" + tag.namespace() + "/tags/" + path(registry) + "/" + tag.value() + ".json";
        JsonObject json = PluginPacks.generated(plugin, file) instanceof JsonObject o ? o : new JsonObject();
        JsonArray values = json.get("values") instanceof JsonArray a ? a : new JsonArray();
        if (replace) {
            values = new JsonArray();
            json.addProperty("replace", true);
        } else if (!json.has("replace")) {
            json.addProperty("replace", false);
        }
        for (String raw : entries) {
            if (raw.startsWith("?")) {
                JsonObject optional = new JsonObject();
                optional.addProperty("id", raw.substring(1));
                optional.addProperty("required", false);
                values.add(optional);
            } else {
                values.add(raw);
            }
        }
        json.add("values", values);
        PluginPacks.generate(plugin, file, json);
    }

    /** Paper's {@code PreFlattenTagRegistrar}: tags with their entries as written. */
    private record PreTags<T>(String plugin, RegistryKey<T> registryKey) implements PreFlattenTagRegistrar<T> {
        @Override
        public Map<TagKey<T>, Collection<TagEntry<T>>> getAllTags() {
            Map<TagKey<T>, Collection<TagEntry<T>>> out = new LinkedHashMap<>();
            for (String id : tags(path(registryKey)).keySet()) {
                TagKey<T> key = TagKey.create(registryKey, Key.key(id));
                out.put(key, getTag(key));
            }
            return out;
        }

        @Override
        public boolean hasTag(TagKey<T> tag) {
            return tags(path(registryKey)).containsKey(tag.key().asString());
        }

        @Override
        public List<TagEntry<T>> getTag(TagKey<T> tag) {
            List<String> raw = tags(path(registryKey)).get(tag.key().asString());
            if (raw == null) {
                throw new IllegalArgumentException("Tag " + tag.key() + " does not exist");
            }
            List<TagEntry<T>> out = new ArrayList<>();
            for (String r : raw) {
                out.add(entry(registryKey, r));
            }
            return out;
        }

        @Override
        public void addToTag(TagKey<T> tag, Collection<TagEntry<T>> entries) {
            change(
                    plugin,
                    registryKey,
                    tag.key(),
                    entries.stream().map(BootstrapEvents::raw).toList(),
                    false);
        }

        @Override
        public void setTag(TagKey<T> tag, Collection<TagEntry<T>> entries) {
            change(
                    plugin,
                    registryKey,
                    tag.key(),
                    entries.stream().map(BootstrapEvents::raw).toList(),
                    true);
        }
    }

    /** Paper's {@code PostFlattenTagRegistrar}: tags with nested tags resolved. */
    private record PostTags<T>(String plugin, RegistryKey<T> registryKey) implements PostFlattenTagRegistrar<T> {
        @Override
        public Map<TagKey<T>, Collection<TypedKey<T>>> getAllTags() {
            Map<TagKey<T>, Collection<TypedKey<T>>> out = new LinkedHashMap<>();
            for (String id : tags(path(registryKey)).keySet()) {
                TagKey<T> key = TagKey.create(registryKey, Key.key(id));
                out.put(key, getTag(key));
            }
            return out;
        }

        @Override
        public boolean hasTag(TagKey<T> tag) {
            return tags(path(registryKey)).containsKey(tag.key().asString());
        }

        @Override
        public Collection<TypedKey<T>> getTag(TagKey<T> tag) {
            if (!hasTag(tag)) {
                throw new IllegalArgumentException("Tag " + tag.key() + " does not exist");
            }
            List<TypedKey<T>> out = new ArrayList<>();
            for (String id : flatten(tags(path(registryKey)), tag.key().asString(), new java.util.HashSet<>())) {
                out.add(TypedKey.create(registryKey, Key.key(id)));
            }
            return out;
        }

        @Override
        public void addToTag(TagKey<T> tag, Collection<TypedKey<T>> entries) {
            change(
                    plugin,
                    registryKey,
                    tag.key(),
                    entries.stream().map(k -> k.key().asString()).toList(),
                    false);
        }

        @Override
        public void setTag(TagKey<T> tag, Collection<TypedKey<T>> entries) {
            change(
                    plugin,
                    registryKey,
                    tag.key(),
                    entries.stream().map(k -> k.key().asString()).toList(),
                    true);
        }
    }

    // ----- Registry composition

    /** A tag by its key only (for builders, which write {@code #tag}). */
    record TagRef<T extends Keyed>(TagKey<T> tagKey) implements Tag<T> {
        @Override
        public Collection<TypedKey<T>> values() {
            Map<String, List<String>> tags = tags(path(tagKey.registryKey()));
            List<TypedKey<T>> out = new ArrayList<>();
            for (String id : flatten(tags, tagKey.key().asString(), new java.util.HashSet<>())) {
                out.add(TypedKey.create(tagKey.registryKey(), Key.key(id)));
            }
            return out;
        }

        @Override
        public Collection<T> resolve() {
            return resolve(
                    io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(registryKey()));
        }

        @Override
        public Collection<T> resolve(org.bukkit.Registry<T> registry) {
            List<T> out = new ArrayList<>();
            for (TypedKey<T> k : values()) {
                T v = registry.get(k.key());
                if (v != null) {
                    out.add(v);
                }
            }
            return out;
        }

        @Override
        public boolean contains(TypedKey<T> key) {
            return values().contains(key);
        }

        @Override
        public RegistryKey<T> registryKey() {
            return tagKey.registryKey();
        }
    }

    /** A registry plugins add entries to in {@code compose()}: each entry becomes a file of the plugin's generated pack. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    record Writable(String plugin, RegistryKey<?> registry) implements WritableRegistry {
        @Override
        public void registerWith(TypedKey key, Consumer factory) {
            TypedKey<?> typed = key;
            RegistryEntries.Builder builder = RegistryEntries.builder(registry);
            if (builder == null) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: plugins cannot add entries to " + registry.key() + " yet");
            }
            factory.accept(new RegistryBuilderFactory() {
                @Override
                public RegistryBuilder empty() {
                    return (RegistryBuilder) builder;
                }

                @Override
                public RegistryBuilder copyFrom(TypedKey from) {
                    String file = "data/" + from.key().namespace() + "/" + path(registry) + "/"
                            + from.key().value() + ".json";
                    Map<String, byte[]> read = VanillaJar.read(file::equals);
                    if (!(VanillaJar.json(read, file) instanceof JsonObject o)) {
                        throw new IllegalArgumentException("No such entry: " + from.key());
                    }
                    builder.load(o);
                    return (RegistryBuilder) builder;
                }
            });
            PluginPacks.generate(
                    plugin,
                    "data/" + typed.key().namespace() + "/" + path(registry) + "/"
                            + typed.key().value() + ".json",
                    builder.json());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static RegistryComposeEvent<?, ?> compose(String plugin, RegistryKey<?> registry) {
        WritableRegistry writable = new Writable(plugin, registry);
        return new RegistryComposeEvent() {
            @Override
            public WritableRegistry registry() {
                return writable;
            }

            @Override
            public Tag getOrCreateTag(TagKey tag) {
                return new TagRef(tag);
            }

            @Override
            public io.papermc.paper.registry.event.RegistryFactory factory() {
                return RegistryHolderFactory.INSTANCE;
            }

            @Override
            public RegistryKey registryKey() {
                return registry;
            }
        };
    }
}
