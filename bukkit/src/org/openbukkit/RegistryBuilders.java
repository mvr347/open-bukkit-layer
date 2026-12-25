// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.BannerPatternRegistryEntry;
import io.papermc.paper.registry.data.CatTypeRegistryEntry;
import io.papermc.paper.registry.data.ChickenVariantRegistryEntry;
import io.papermc.paper.registry.data.CowVariantRegistryEntry;
import io.papermc.paper.registry.data.DamageTypeRegistryEntry;
import io.papermc.paper.registry.data.FrogVariantRegistryEntry;
import io.papermc.paper.registry.data.InstrumentRegistryEntry;
import io.papermc.paper.registry.data.JukeboxSongRegistryEntry;
import io.papermc.paper.registry.data.PaintingVariantRegistryEntry;
import io.papermc.paper.registry.data.PigVariantRegistryEntry;
import io.papermc.paper.registry.data.SoundEventRegistryEntry;
import io.papermc.paper.registry.data.TimelineRegistryEntry;
import io.papermc.paper.registry.data.TrimMaterialRegistryEntry;
import io.papermc.paper.registry.data.TrimPatternRegistryEntry;
import io.papermc.paper.registry.data.WolfVariantRegistryEntry;
import io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry;
import io.papermc.paper.registry.data.client.ClientTextureAsset;
import io.papermc.paper.registry.holder.RegistryHolder;
import io.papermc.paper.world.WorldClock;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Sound;
import org.bukkit.damage.DamageEffect;
import org.bukkit.damage.DamageScaling;
import org.bukkit.damage.DeathMessageType;

/**
 * Paper's registry entry builders of the data-driven registries as the entry's data pack JSON
 * (Vanilla's field names; fields without a setter, such as spawn conditions, stay as copied).
 */
final class RegistryBuilders {
    private RegistryBuilders() {}

    /** The builder of a registry's entries; null for one the layer has no builder for. */
    static RegistryEntries.Builder of(RegistryKey<?> registry) {
        if (registry == RegistryKey.BANNER_PATTERN) {
            return new BannerPattern();
        }
        if (registry == RegistryKey.CAT_VARIANT) {
            return new Cat();
        }
        if (registry == RegistryKey.CHICKEN_VARIANT) {
            return new Chicken();
        }
        if (registry == RegistryKey.COW_VARIANT) {
            return new Cow();
        }
        if (registry == RegistryKey.PIG_VARIANT) {
            return new Pig();
        }
        if (registry == RegistryKey.FROG_VARIANT) {
            return new Frog();
        }
        if (registry == RegistryKey.WOLF_VARIANT) {
            return new Wolf();
        }
        if (registry == RegistryKey.ZOMBIE_NAUTILUS_VARIANT) {
            return new ZombieNautilus();
        }
        if (registry == RegistryKey.DAMAGE_TYPE) {
            return new Damage();
        }
        if (registry == RegistryKey.INSTRUMENT) {
            return new Instrument();
        }
        if (registry == RegistryKey.JUKEBOX_SONG) {
            return new JukeboxSong();
        }
        if (registry == RegistryKey.PAINTING_VARIANT) {
            return new Painting();
        }
        if (registry == RegistryKey.TRIM_MATERIAL) {
            return new TrimMaterial();
        }
        if (registry == RegistryKey.TRIM_PATTERN) {
            return new TrimPattern();
        }
        if (registry == RegistryKey.TIMELINE) {
            return new Timeline();
        }
        return null;
    }

    /** An entry's JSON with typed accessors. */
    abstract static class Json implements RegistryEntries.Builder {
        JsonObject json = new JsonObject();

        @Override
        public void load(JsonObject from) {
            json = from.deepCopy();
        }

        @Override
        public JsonObject json() {
            return json;
        }

        String string(String field) {
            return json.get(field) instanceof JsonPrimitive p ? p.getAsString() : null;
        }

        Key key(String field) {
            String s = string(field);
            return s == null ? null : Key.key(s);
        }

        void key(String field, Key value) {
            json.addProperty(field, value.asString());
        }

        float number(String field) {
            return json.get(field) instanceof JsonPrimitive p && p.isNumber() ? p.getAsFloat() : 0.0F;
        }

        Component text(String field) {
            JsonElement e = json.get(field);
            return e == null
                    ? Component.empty()
                    : GsonComponentSerializer.gson().deserializeFromTree(e);
        }

        void text(String field, Component value) {
            json.add(field, GsonComponentSerializer.gson().serializeToTree(value));
        }

        /** A texture asset field: {@code asset_id}-style identifier. */
        static ClientTextureAsset asset(JsonObject o, String field) {
            return o.get(field) instanceof JsonPrimitive p
                    ? ClientTextureAsset.clientTextureAsset(Key.key(p.getAsString()))
                    : null;
        }

        static void asset(JsonObject o, String field, ClientTextureAsset asset) {
            o.addProperty(field, asset.identifier().asString());
        }

        <E extends Enum<E>> E model(Class<E> type) {
            String m = string("model");
            return m == null ? type.getEnumConstants()[0] : Enum.valueOf(type, m.toUpperCase(Locale.ROOT));
        }

        void model(Enum<?> model) {
            json.addProperty("model", model.name().toLowerCase(Locale.ROOT));
        }

        /** A sound event field: an id, or an inline {@code sound_id}/{@code range}. */
        RegistryHolder<Sound, SoundEventRegistryEntry> sound(String field) {
            return org.openbukkit.registry.SoundHolders.holder(json.get(field));
        }

        void sound(String field, TypedKey<Sound> key) {
            json.addProperty(field, key.key().asString());
        }

        void sound(
                String field,
                Consumer<
                                io.papermc.paper.registry.RegistryBuilderFactory<
                                        Sound, ? extends SoundEventRegistryEntry.Builder>>
                        inline) {
            SoundBuilder b = new SoundBuilder();
            inline.accept(new io.papermc.paper.registry.RegistryBuilderFactory<>() {
                @Override
                public SoundBuilder empty() {
                    return b;
                }

                @Override
                public SoundBuilder copyFrom(TypedKey<Sound> from) {
                    b.location = from.key();
                    return b;
                }
            });
            if (b.location == null) {
                throw new IllegalArgumentException("An inline sound event needs a location");
            }
            JsonObject o = new JsonObject();
            o.addProperty("sound_id", b.location.asString());
            if (b.range != null) {
                o.addProperty("range", b.range);
            }
            json.add(field, o);
        }

        void sound(String field, RegistryHolder<Sound, SoundEventRegistryEntry> holder) {
            json.add(field, org.openbukkit.registry.SoundHolders.json(holder));
        }
    }

    /** An inline sound event ({@code sound_id}, optional fixed {@code range}). */
    static final class SoundBuilder implements SoundEventRegistryEntry.Builder {
        Key location;
        Float range;

        @Override
        public Key location() {
            return location;
        }

        @Override
        public Float fixedRange() {
            return range;
        }

        @Override
        public SoundBuilder location(Key location) {
            this.location = location;
            return this;
        }

        @Override
        public SoundBuilder fixedRange(Float range) {
            this.range = range;
            return this;
        }
    }

    static final class BannerPattern extends Json implements BannerPatternRegistryEntry.Builder {
        @Override
        public Key assetId() {
            return key("asset_id");
        }

        @Override
        public String translationKey() {
            return string("translation_key");
        }

        @Override
        public BannerPattern assetId(Key id) {
            key("asset_id", id);
            return this;
        }

        @Override
        public BannerPattern translationKey(String key) {
            json.addProperty("translation_key", key);
            return this;
        }
    }

    /** A variant with an adult and a baby texture ({@code asset_id}, {@code baby_asset_id}). */
    abstract static class Textured extends Json {
        public ClientTextureAsset clientTextureAsset() {
            return asset(json, "asset_id");
        }

        public ClientTextureAsset babyClientTextureAsset() {
            return asset(json, "baby_asset_id");
        }

        void adult(ClientTextureAsset a) {
            asset(json, "asset_id", a);
        }

        void baby(ClientTextureAsset a) {
            asset(json, "baby_asset_id", a);
        }
    }

    static final class Cat extends Textured implements CatTypeRegistryEntry.Builder {
        @Override
        public Cat clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }

        @Override
        public Cat babyClientTextureAsset(ClientTextureAsset a) {
            baby(a);
            return this;
        }
    }

    static final class Chicken extends Textured implements ChickenVariantRegistryEntry.Builder {
        @Override
        public ChickenVariantRegistryEntry.Model model() {
            return model(ChickenVariantRegistryEntry.Model.class);
        }

        @Override
        public Chicken clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }

        @Override
        public Chicken babyClientTextureAsset(ClientTextureAsset a) {
            baby(a);
            return this;
        }

        @Override
        public Chicken model(ChickenVariantRegistryEntry.Model m) {
            model((Enum<?>) m);
            return this;
        }
    }

    static final class Cow extends Textured implements CowVariantRegistryEntry.Builder {
        @Override
        public CowVariantRegistryEntry.Model model() {
            return model(CowVariantRegistryEntry.Model.class);
        }

        @Override
        public Cow clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }

        @Override
        public Cow babyClientTextureAsset(ClientTextureAsset a) {
            baby(a);
            return this;
        }

        @Override
        public Cow model(CowVariantRegistryEntry.Model m) {
            model((Enum<?>) m);
            return this;
        }
    }

    static final class Pig extends Textured implements PigVariantRegistryEntry.Builder {
        @Override
        public PigVariantRegistryEntry.Model model() {
            return model(PigVariantRegistryEntry.Model.class);
        }

        @Override
        public Pig clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }

        @Override
        public Pig babyClientTextureAsset(ClientTextureAsset a) {
            baby(a);
            return this;
        }

        @Override
        public Pig model(PigVariantRegistryEntry.Model m) {
            model((Enum<?>) m);
            return this;
        }
    }

    static final class Frog extends Textured implements FrogVariantRegistryEntry.Builder {
        @Override
        public Frog clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }
    }

    static final class ZombieNautilus extends Textured implements ZombieNautilusVariantRegistryEntry.Builder {
        @Override
        public ZombieNautilusVariantRegistryEntry.Model model() {
            return model(ZombieNautilusVariantRegistryEntry.Model.class);
        }

        @Override
        public ZombieNautilus clientTextureAsset(ClientTextureAsset a) {
            adult(a);
            return this;
        }

        @Override
        public ZombieNautilus model(ZombieNautilusVariantRegistryEntry.Model m) {
            model((Enum<?>) m);
            return this;
        }
    }

    /** A wolf's textures ({@code assets} and {@code baby_assets}: {@code wild}, {@code tame}, {@code angry}). */
    static final class Wolf extends Json implements WolfVariantRegistryEntry.Builder {
        private JsonObject group(String name) {
            if (!(json.get(name) instanceof JsonObject o)) {
                JsonObject n = new JsonObject();
                json.add(name, n);
                return n;
            }
            return o;
        }

        private ClientTextureAsset get(String group, String which) {
            return json.get(group) instanceof JsonObject o ? asset(o, which) : null;
        }

        private Wolf set(String group, String which, ClientTextureAsset a) {
            asset(group(group), which, a);
            return this;
        }

        @Override
        public ClientTextureAsset angryClientTextureAsset() {
            return get("assets", "angry");
        }

        @Override
        public ClientTextureAsset wildClientTextureAsset() {
            return get("assets", "wild");
        }

        @Override
        public ClientTextureAsset tameClientTextureAsset() {
            return get("assets", "tame");
        }

        @Override
        public ClientTextureAsset babyAngryClientTextureAsset() {
            return get("baby_assets", "angry");
        }

        @Override
        public ClientTextureAsset babyWildClientTextureAsset() {
            return get("baby_assets", "wild");
        }

        @Override
        public ClientTextureAsset babyTameClientTextureAsset() {
            return get("baby_assets", "tame");
        }

        @Override
        public Wolf angryClientTextureAsset(ClientTextureAsset a) {
            return set("assets", "angry", a);
        }

        @Override
        public Wolf wildClientTextureAsset(ClientTextureAsset a) {
            return set("assets", "wild", a);
        }

        @Override
        public Wolf tameClientTextureAsset(ClientTextureAsset a) {
            return set("assets", "tame", a);
        }

        @Override
        public Wolf babyAngryClientTextureAsset(ClientTextureAsset a) {
            return set("baby_assets", "angry", a);
        }

        @Override
        public Wolf babyWildClientTextureAsset(ClientTextureAsset a) {
            return set("baby_assets", "wild", a);
        }

        @Override
        public Wolf babyTameClientTextureAsset(ClientTextureAsset a) {
            return set("baby_assets", "tame", a);
        }
    }

    /** A damage type ({@code message_id}, {@code scaling}, {@code exhaustion}, {@code effects}, {@code death_message_type}). */
    static final class Damage extends Json implements DamageTypeRegistryEntry.Builder {
        @Override
        public String messageId() {
            return string("message_id");
        }

        @Override
        public DamageScaling damageScaling() {
            String s = string("scaling");
            return s == null ? null : DamageScaling.valueOf(s.toUpperCase(Locale.ROOT));
        }

        @Override
        public float exhaustion() {
            return number("exhaustion");
        }

        @Override
        public DamageEffect damageEffect() {
            String s = string("effects");
            return VBridge.damageEffect(s == null ? "hurt" : s);
        }

        @Override
        public DeathMessageType deathMessageType() {
            String s = string("death_message_type");
            return s == null ? DeathMessageType.DEFAULT : DeathMessageType.valueOf(s.toUpperCase(Locale.ROOT));
        }

        @Override
        public Damage messageId(String id) {
            json.addProperty("message_id", id);
            return this;
        }

        @Override
        public Damage exhaustion(float exhaustion) {
            json.addProperty("exhaustion", exhaustion);
            return this;
        }

        @Override
        public Damage damageScaling(DamageScaling scaling) {
            json.addProperty("scaling", scaling.name().toLowerCase(Locale.ROOT));
            return this;
        }

        @Override
        public Damage damageEffect(DamageEffect effect) {
            if (!(effect instanceof VBridge.VDamageEffect e)) {
                throw new IllegalArgumentException("Unknown damage effect " + effect);
            }
            json.addProperty("effects", e.key());
            return this;
        }

        @Override
        public Damage deathMessageType(DeathMessageType type) {
            json.addProperty("death_message_type", type.name().toLowerCase(Locale.ROOT));
            return this;
        }
    }

    /** A goat horn's instrument ({@code sound_event}, {@code use_duration}, {@code range}, {@code description}, {@code durability_damage}). */
    static final class Instrument extends Json implements InstrumentRegistryEntry.Builder {
        @Override
        public RegistryHolder<Sound, SoundEventRegistryEntry> soundEvent() {
            return sound("sound_event");
        }

        @Override
        public float duration() {
            return number("use_duration");
        }

        @Override
        public float range() {
            return number("range");
        }

        @Override
        public Component description() {
            return text("description");
        }

        @Override
        public Instrument soundEvent(TypedKey<Sound> key) {
            sound("sound_event", key);
            return this;
        }

        @Override
        public Instrument soundEvent(
                Consumer<
                                io.papermc.paper.registry.RegistryBuilderFactory<
                                        Sound, ? extends SoundEventRegistryEntry.Builder>>
                        inline) {
            sound("sound_event", inline);
            return this;
        }

        @Override
        public Instrument soundEvent(RegistryHolder<Sound, SoundEventRegistryEntry> holder) {
            sound("sound_event", holder);
            return this;
        }

        @Override
        public Instrument duration(float seconds) {
            json.addProperty("use_duration", seconds);
            return this;
        }

        @Override
        public Instrument range(float range) {
            json.addProperty("range", range);
            return this;
        }

        @Override
        public Instrument description(Component description) {
            text("description", description);
            return this;
        }

        @Override
        public int durabilityDamage() {
            return (int) number("durability_damage");
        }

        @Override
        public Instrument durabilityDamage(int damage) {
            if (damage < 0) {
                throw new IllegalArgumentException("durabilityDamage must not be negative");
            }
            json.addProperty("durability_damage", damage);
            return this;
        }
    }

    /** A music disc's song ({@code sound_event}, {@code description}, {@code length_in_seconds}, {@code comparator_output}). */
    static final class JukeboxSong extends Json implements JukeboxSongRegistryEntry.Builder {
        @Override
        public RegistryHolder<Sound, SoundEventRegistryEntry> soundEvent() {
            return sound("sound_event");
        }

        @Override
        public Component description() {
            return text("description");
        }

        @Override
        public float lengthInSeconds() {
            return number("length_in_seconds");
        }

        @Override
        public int comparatorOutput() {
            return (int) number("comparator_output");
        }

        @Override
        public JukeboxSong soundEvent(TypedKey<Sound> key) {
            sound("sound_event", key);
            return this;
        }

        @Override
        public JukeboxSong soundEvent(
                Consumer<
                                io.papermc.paper.registry.RegistryBuilderFactory<
                                        Sound, ? extends SoundEventRegistryEntry.Builder>>
                        inline) {
            sound("sound_event", inline);
            return this;
        }

        @Override
        public JukeboxSong soundEvent(RegistryHolder<Sound, SoundEventRegistryEntry> holder) {
            sound("sound_event", holder);
            return this;
        }

        @Override
        public JukeboxSong description(Component description) {
            text("description", description);
            return this;
        }

        @Override
        public JukeboxSong lengthInSeconds(float seconds) {
            if (seconds <= 0) {
                throw new IllegalArgumentException("lengthInSeconds must be positive");
            }
            json.addProperty("length_in_seconds", seconds);
            return this;
        }

        @Override
        public JukeboxSong comparatorOutput(int output) {
            if (output < 0 || output > 15) {
                throw new IllegalArgumentException("comparatorOutput must be between 0 and 15");
            }
            json.addProperty("comparator_output", output);
            return this;
        }
    }

    /** A painting ({@code width}, {@code height}, {@code title}, {@code author}, {@code asset_id}). */
    static final class Painting extends Json implements PaintingVariantRegistryEntry.Builder {
        @Override
        public int width() {
            return (int) number("width");
        }

        @Override
        public int height() {
            return (int) number("height");
        }

        @Override
        public Component title() {
            return json.has("title") ? text("title") : null;
        }

        @Override
        public Component author() {
            return json.has("author") ? text("author") : null;
        }

        @Override
        public Key assetId() {
            return key("asset_id");
        }

        private static int size(int v, String name) {
            if (v < 1 || v > 16) {
                throw new IllegalArgumentException(name + " must be between 1 and 16");
            }
            return v;
        }

        @Override
        public Painting width(int width) {
            json.addProperty("width", size(width, "width"));
            return this;
        }

        @Override
        public Painting height(int height) {
            json.addProperty("height", size(height, "height"));
            return this;
        }

        @Override
        public Painting title(Component title) {
            if (title == null) {
                json.remove("title");
            } else {
                text("title", title);
            }
            return this;
        }

        @Override
        public Painting author(Component author) {
            if (author == null) {
                json.remove("author");
            } else {
                text("author", author);
            }
            return this;
        }

        @Override
        public Painting assetId(Key id) {
            key("asset_id", id);
            return this;
        }
    }

    /** An armor trim material ({@code palette_id}, {@code description}). */
    static final class TrimMaterial extends Json implements TrimMaterialRegistryEntry.Builder {
        @Override
        public Key paletteId() {
            return key("palette_id");
        }

        @Override
        public Component description() {
            return text("description");
        }

        @Override
        public TrimMaterial paletteId(Key id) {
            key("palette_id", id);
            return this;
        }

        @Override
        public TrimMaterial description(Component description) {
            text("description", description);
            return this;
        }
    }

    /** An armor trim pattern ({@code asset_id}, {@code description}, {@code decal}). */
    static final class TrimPattern extends Json implements TrimPatternRegistryEntry.Builder {
        @Override
        public Key assetId() {
            return key("asset_id");
        }

        @Override
        public Component description() {
            return text("description");
        }

        @Override
        public boolean decal() {
            return json.get("decal") instanceof JsonPrimitive p && p.getAsBoolean();
        }

        @Override
        public TrimPattern assetId(Key id) {
            key("asset_id", id);
            return this;
        }

        @Override
        public TrimPattern description(Component description) {
            text("description", description);
            return this;
        }

        @Override
        public TrimPattern decal(boolean decal) {
            json.addProperty("decal", decal);
            return this;
        }
    }

    /** A timeline ({@code clock}, {@code period_ticks}, {@code time_markers}; its tracks stay as copied). */
    static final class Timeline extends Json implements TimelineRegistryEntry.Builder {
        @Override
        public TypedKey<WorldClock> clock() {
            Key k = key("clock");
            return k == null ? null : TypedKey.create(RegistryKey.WORLD_CLOCK, k);
        }

        @Override
        public OptionalInt periodTicks() {
            return json.get("period_ticks") instanceof JsonPrimitive p
                    ? OptionalInt.of(p.getAsInt())
                    : OptionalInt.empty();
        }

        @Override
        public Map<Key, TimelineRegistryEntry.TimeMarker> timeMarkers() {
            Map<Key, TimelineRegistryEntry.TimeMarker> out = new LinkedHashMap<>();
            if (json.get("time_markers") instanceof JsonObject markers) {
                for (Map.Entry<String, JsonElement> e : markers.entrySet()) {
                    // A marker is its ticks, or {ticks, show_in_commands}.
                    if (e.getValue() instanceof JsonObject o) {
                        out.put(
                                Key.key(e.getKey()),
                                TimelineRegistryEntry.TimeMarker.of(
                                        o.get("ticks").getAsInt(),
                                        o.has("show_in_commands")
                                                && o.get("show_in_commands").getAsBoolean()));
                    } else {
                        out.put(
                                Key.key(e.getKey()),
                                TimelineRegistryEntry.TimeMarker.of(e.getValue().getAsInt(), false));
                    }
                }
            }
            return out;
        }

        @Override
        public Timeline clock(TypedKey<WorldClock> clock) {
            key("clock", clock.key());
            return this;
        }

        @Override
        public Timeline periodTicks(int ticks) {
            if (ticks <= 0) {
                throw new IllegalArgumentException("periodTicks must be positive");
            }
            json.addProperty("period_ticks", ticks);
            return this;
        }

        @Override
        public Timeline clearPeriodTicks() {
            json.remove("period_ticks");
            return this;
        }

        @Override
        public Timeline addTimeMarker(Key id, int ticks, boolean showInCommands) {
            JsonObject markers = json.get("time_markers") instanceof JsonObject o ? o : new JsonObject();
            json.add("time_markers", markers);
            if (showInCommands) {
                JsonObject marker = new JsonObject();
                marker.addProperty("show_in_commands", true);
                marker.addProperty("ticks", ticks);
                markers.add(id.asString(), marker);
            } else {
                markers.addProperty(id.asString(), ticks);
            }
            return this;
        }
    }
}
