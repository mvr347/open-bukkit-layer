// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.SoundEventRegistryEntry;
import io.papermc.paper.registry.holder.RegistryHolder;
import io.papermc.paper.registry.tag.TagKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.key.Key;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;

/**
 * Sound events as Vanilla's holders hold them: a registered sound by its id ({@code "id"}), an
 * inlined one ({@link Sound#create(Key, Float)}) as its definition ({@code {sound_id, range}}).
 */
public final class SoundHolders {
    private SoundHolders() {}

    /** The sound of a holder's NBT value (an id or a definition); null when absent. */
    public static Sound read(Object v) {
        if (v instanceof Map<?, ?> m) {
            Object id = m.get("sound_id");
            if (!(id instanceof String s)) {
                return null;
            }
            Float range = m.get("range") instanceof Number n ? n.floatValue() : null;
            return new Inline(Key.key(s), range);
        }
        return v instanceof String s ? named(s) : null;
    }

    /** The registered sound of an id; an inlined sound of that location when none is registered. */
    public static Sound named(String id) {
        NamespacedKey k = NamespacedKey.fromString(id);
        Sound s = k == null ? null : Registry.SOUNDS.get(k);
        return s != null ? s : new Inline(Key.key(id), null);
    }

    /** The NBT value of a sound's holder: its id when registered, else its definition. */
    public static Object write(Sound sound) {
        if (sound instanceof Inline i) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sound_id", i.location().asString());
            if (i.fixedRange() != null) {
                m.put("range", i.fixedRange());
            }
            return m;
        }
        return sound.location().asString();
    }

    /** A holder of a data pack definition's sound field: a reference by id, or an inlined sound. */
    public static RegistryHolder<Sound, SoundEventRegistryEntry> holder(JsonElement e) {
        if (e instanceof JsonPrimitive p) {
            return new Holders.Reference<>(TypedKey.create(RegistryKey.SOUND_EVENT, Key.key(p.getAsString())));
        }
        if (e instanceof JsonObject o && o.get("sound_id") instanceof JsonPrimitive id) {
            Float range = o.get("range") instanceof JsonPrimitive r && r.isNumber() ? r.getAsFloat() : null;
            Inline sound = new Inline(Key.key(id.getAsString()), range);
            return new Holders.Inlined<>(RegistryKey.SOUND_EVENT, sound, sound);
        }
        return null;
    }

    /** A sound holder as a data pack definition writes it. */
    public static JsonElement json(RegistryHolder<Sound, SoundEventRegistryEntry> holder) {
        return switch (holder) {
            case RegistryHolder.Reference<Sound, SoundEventRegistryEntry> r ->
                new JsonPrimitive(r.key().key().asString());
            case RegistryHolder.Inlined<Sound, SoundEventRegistryEntry> i -> {
                JsonObject o = new JsonObject();
                o.addProperty("sound_id", i.entry().location().asString());
                if (i.entry().fixedRange() != null) {
                    o.addProperty("range", i.entry().fixedRange());
                }
                yield o;
            }
        };
    }

    /** {@code Sound.create}: a sound event that is not registered. */
    public static Sound inline(
            java.util.function.Consumer<
                            io.papermc.paper.registry.RegistryBuilderFactory<
                                    Sound, ? extends SoundEventRegistryEntry.Builder>>
                    value) {
        Objects.requireNonNull(value, "value");
        Builder builder = new Builder();
        value.accept(new io.papermc.paper.registry.RegistryBuilderFactory<>() {
            @Override
            public Builder empty() {
                return builder;
            }

            @Override
            public Builder copyFrom(TypedKey<Sound> key) {
                Sound from = Registry.SOUNDS.getOrThrow(key);
                builder.location(from.location());
                builder.fixedRange(from.getFixedRange());
                return builder;
            }
        });
        return builder.build();
    }

    /** The builder of an inlined sound ({@code Sound.create}). */
    static final class Builder implements SoundEventRegistryEntry.Builder {
        private Key location;
        private Float fixedRange;

        @Override
        public Key location() {
            return location;
        }

        @Override
        public Float fixedRange() {
            return fixedRange;
        }

        @Override
        public SoundEventRegistryEntry.Builder location(Key l) {
            location = Objects.requireNonNull(l, "location");
            return this;
        }

        @Override
        public SoundEventRegistryEntry.Builder fixedRange(Float r) {
            fixedRange = r;
            return this;
        }

        Sound build() {
            if (location == null) {
                throw new IllegalStateException("A sound event needs a location");
            }
            return new Inline(location, fixedRange);
        }
    }

    /** A sound event that is not registered: no registry key, never equal to a key or in a tag. */
    public record Inline(Key location, Float fixedRange) implements Sound, SoundEventRegistryEntry {
        @Override
        public Float getFixedRange() {
            return fixedRange;
        }

        @Override
        public NamespacedKey getKey() {
            throw new IllegalStateException("An inlined sound has no key");
        }

        @Override
        public String name() {
            throw new IllegalStateException("An inlined sound has no name");
        }

        @Override
        public int ordinal() {
            throw new IllegalStateException("An inlined sound has no ordinal");
        }

        @Override
        public int compareTo(Sound other) {
            throw new IllegalStateException("An inlined sound has no order");
        }

        @Override
        public boolean is(TypedKey<Sound> key) {
            return false;
        }

        @Override
        public boolean is(Key key) {
            return false;
        }

        @Override
        public boolean is(TagKey<Sound> tag) {
            return false;
        }
    }
}
