// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Art;
import org.bukkit.JukeboxSong;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.map.MapCursor;
import org.openbukkit.LegacyEnums;
import org.openbukkit.abi.SoulData;
import org.openbukkit.jvm.Native;

/**
 * A registry entry of an interface type whose facts are the server's: its key, its protocol id
 * (its index in the server's registry) and, for data-driven registries, its definition as the
 * data packs give it ({@code data.registry_entry}), read once on first use.
 */
public abstract class VDataEntry {
    /** Entry names of the server's registries, in protocol id order. */
    private static final Map<String, List<String>> IDS = new ConcurrentHashMap<>();

    final NamespacedKey key;
    private final String registry;
    private volatile JsonObject definition;

    protected VDataEntry(NamespacedKey key, String registry) {
        this.key = key;
        this.registry = registry;
    }

    /** The factory of the entries of an interface type this class implements, else null. */
    static Function<NamespacedKey, Object> factory(Class<?> type, String registry) {
        if (type == org.bukkit.block.banner.PatternType.class) {
            return k -> new VPatternType(k, registry);
        }
        if (type == TrimMaterial.class) {
            return k -> new VTrimMaterial(k, registry);
        }
        if (type == TrimPattern.class) {
            return k -> new VTrimPattern(k, registry);
        }
        if (type == Art.class) {
            return k -> new VArt(k, registry);
        }
        if (type == Sound.class) {
            return k -> new VSound(k, registry);
        }
        if (type == JukeboxSong.class) {
            return k -> new VJukeboxSong(k, registry);
        }
        if (type == MapCursor.Type.class) {
            return k -> new VMapDecoration(k, registry);
        }
        if (type == org.bukkit.damage.DamageType.class) {
            return k -> new VDamageType(k, registry);
        }
        if (type == io.papermc.paper.world.Timeline.class) {
            return k -> new VTimeline(k, registry);
        }
        if (type == org.bukkit.attribute.Attribute.class) {
            return k -> new VAttributeType(k, registry);
        }
        if (type == io.papermc.paper.entity.poi.PoiType.class) {
            return k -> new VPoiType(k, registry);
        }
        if (type == io.papermc.paper.datacomponent.DataComponentType.class) {
            return k -> new VComponentType(k, registry);
        }
        if (type == org.bukkit.inventory.MenuType.class) {
            return org.openbukkit.VMenuTypes::create;
        }
        return null;
    }

    public NamespacedKey getKey() {
        return key;
    }

    /** The protocol id: the index among the server's entries, -1 when the server does not list it. */
    final int id() {
        List<String> ids = IDS.computeIfAbsent(registry, r -> {
            var s = Native.scratch();
            List<String> l = Native.strings(sink -> SoulData.registry_entries(Native.plugin, s.str(r), sink));
            return l == null ? List.of() : List.copyOf(l);
        });
        return ids.indexOf(key.toString());
    }

    /** The entry's definition from the data packs; empty for a built-in (static) registry. */
    final JsonObject definition() {
        JsonObject d = definition;
        if (d == null) {
            d = new JsonObject();
            var s = Native.scratch();
            String json = Native.readString(
                    buf -> SoulData.registry_entry(Native.plugin, s.str(registry), s.str(key.toString()), buf));
            if (json != null && JsonParser.parseString(json) instanceof JsonObject o) {
                d = o;
            }
            definition = d;
        }
        return d;
    }

    /** A text field of the definition, null when absent. */
    protected final Component text(String field) {
        JsonElement e = definition().get(field);
        return e == null || e.isJsonNull()
                ? null
                : GsonComponentSerializer.gson().deserializeFromTree(e);
    }

    /** The translation key of a text field ({@code {"translate": ...}}), else one made from the key. */
    protected final String translationKey(String field, String kind) {
        JsonElement e = definition().get(field);
        JsonElement t = e != null && e.isJsonObject() ? e.getAsJsonObject().get("translate") : null;
        if (t != null && t.isJsonPrimitive()) {
            return t.getAsString();
        }
        return KeyedStandIn.translationKey(kind, key);
    }

    final int integer(String field) {
        JsonElement e = definition().get(field);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : 0;
    }

    final Key keyField(String field) {
        JsonElement e = definition().get(field);
        return e != null && e.isJsonPrimitive() ? NamespacedKey.fromString(e.getAsString()) : null;
    }

    // ----- Former enums (OldEnum): name, ordinal and order as LegacyEnums counts them

    public String name() {
        return key.getKey().toUpperCase(Locale.ROOT).replace('/', '_').replace('.', '_');
    }

    public int ordinal() {
        return LegacyEnums.ordinal(this);
    }

    final int order(Object other) {
        return LegacyEnums.compareTo(this, other);
    }

    @Override
    public final boolean equals(Object o) {
        return this == o;
    }

    @Override
    public final int hashCode() {
        return key.hashCode();
    }

    @Override
    public String toString() {
        return getClass().getInterfaces()[0].getSimpleName() + "{" + key + "}";
    }

    /** An armor trim material ({@code minecraft:trim_material}). */
    static final class VTrimMaterial extends org.bukkit.craftbukkit.inventory.trim.CraftTrimMaterial
            implements TrimMaterial, KeyedElement<TrimMaterial> {
        VTrimMaterial(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public Component description() {
            Component c = text("description");
            return c != null ? c : Component.translatable(getTranslationKey());
        }

        @Override
        public String getTranslationKey() {
            return translationKey("description", "trim_material");
        }
    }

    /** An armor trim pattern ({@code minecraft:trim_pattern}). */
    static final class VTrimPattern extends VDataEntry implements TrimPattern, KeyedElement<TrimPattern> {
        VTrimPattern(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public Component description() {
            Component c = text("description");
            return c != null ? c : Component.translatable(getTranslationKey());
        }

        @Override
        public String getTranslationKey() {
            return translationKey("description", "trim_pattern");
        }
    }

    /** A painting variant ({@code minecraft:painting_variant}): its size in blocks, title, author and texture. */
    static final class VArt extends VDataEntry implements Art, KeyedElement<Art> {
        VArt(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public int getBlockWidth() {
            return integer("width");
        }

        @Override
        public int getBlockHeight() {
            return integer("height");
        }

        @Override
        public int getId() {
            return id();
        }

        @Override
        public Component title() {
            return text("title");
        }

        @Override
        public Component author() {
            return text("author");
        }

        @Override
        public Key assetId() {
            return keyField("asset_id");
        }

        @Override
        public int compareTo(Art other) {
            return order(other);
        }
    }

    /** A sound event ({@code minecraft:sound_event}). */
    static final class VSound extends VDataEntry implements Sound, KeyedElement<Sound> {
        VSound(NamespacedKey key, String registry) {
            super(key, registry);
        }

        /** A registered sound plays the sound of its own key. */
        @Override
        public Key location() {
            return key;
        }

        /** Vanilla registers its sound events without a fixed range. */
        @Override
        public Float getFixedRange() {
            return null;
        }

        @Override
        public int compareTo(Sound other) {
            return order(other);
        }
    }

    /** A damage type's definition ({@code message_id}, {@code scaling}, {@code exhaustion}, {@code effects}, {@code death_message_type}). */
    static final class VDamageType extends VDataEntry
            implements org.bukkit.damage.DamageType, KeyedElement<org.bukkit.damage.DamageType> {
        VDamageType(NamespacedKey key, String registry) {
            super(key, registry);
        }

        private String string(String field, String fallback) {
            JsonElement e = definition().get(field);
            return e != null && e.isJsonPrimitive() ? e.getAsString() : fallback;
        }

        /** As CraftBukkit: the message id, which death messages are translated by. */
        @Override
        public String getTranslationKey() {
            return string("message_id", key.getKey());
        }

        @Override
        public org.bukkit.damage.DamageScaling getDamageScaling() {
            return org.bukkit.damage.DamageScaling.valueOf(
                    string("scaling", "never").toUpperCase(Locale.ROOT));
        }

        @Override
        public org.bukkit.damage.DamageEffect getDamageEffect() {
            return org.openbukkit.VBridge.damageEffect(string("effects", "hurt"));
        }

        @Override
        public org.bukkit.damage.DeathMessageType getDeathMessageType() {
            return org.bukkit.damage.DeathMessageType.valueOf(
                    string("death_message_type", "default").toUpperCase(Locale.ROOT));
        }

        @Override
        public float getExhaustion() {
            JsonElement e = definition().get("exhaustion");
            return e != null && e.isJsonPrimitive() ? e.getAsFloat() : 0.0F;
        }
    }

    /** A jukebox song ({@code minecraft:jukebox_song}): its sound, description, length and comparator output. */
    static final class VJukeboxSong extends VDataEntry implements JukeboxSong, KeyedElement<JukeboxSong> {
        VJukeboxSong(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public String getTranslationKey() {
            return translationKey("description", "jukebox_song");
        }

        @Override
        public Sound getSound() {
            // A sound event by id, or inline ({"sound_id": ...}).
            JsonElement e = definition().get("sound_event");
            if (e != null && e.isJsonObject()) {
                e = e.getAsJsonObject().get("sound_id");
            }
            NamespacedKey k = e != null && e.isJsonPrimitive() ? NamespacedKey.fromString(e.getAsString()) : null;
            return k == null ? null : Registry.SOUNDS.get(k);
        }

        @Override
        public Component getDescription() {
            Component c = text("description");
            return c != null ? c : Component.translatable(getTranslationKey());
        }

        @Override
        public float getLengthInSeconds() {
            JsonElement e = definition().get("length_in_seconds");
            return e != null && e.isJsonPrimitive() ? e.getAsFloat() : 0;
        }

        @Override
        public int getComparatorOutput() {
            return integer("comparator_output");
        }
    }

    /** A timeline ({@code minecraft:timeline}): its world clock and period from its definition. */
    static final class VTimeline extends VDataEntry
            implements io.papermc.paper.world.Timeline, KeyedElement<io.papermc.paper.world.Timeline> {
        VTimeline(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public io.papermc.paper.world.WorldClock clock() {
            JsonElement e = definition().get("clock");
            NamespacedKey k = e != null && e.isJsonPrimitive() ? NamespacedKey.fromString(e.getAsString()) : null;
            return k == null
                    ? null
                    : io.papermc.paper.registry.RegistryAccess.registryAccess()
                            .getRegistry(io.papermc.paper.registry.RegistryKey.WORLD_CLOCK)
                            .get(k);
        }

        @Override
        public java.util.OptionalInt periodTicks() {
            JsonElement e = definition().get("period_ticks");
            return e != null && e.isJsonPrimitive()
                    ? java.util.OptionalInt.of(e.getAsInt())
                    : java.util.OptionalInt.empty();
        }
    }

    /** A map decoration type ({@code minecraft:map_decoration_type}); its value is its protocol id. */
    static final class VMapDecoration extends VDataEntry implements MapCursor.Type, KeyedElement<MapCursor.Type> {
        VMapDecoration(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public byte getValue() {
            return (byte) id();
        }

        @Override
        public int compareTo(MapCursor.Type other) {
            return order(other);
        }
    }

    /**
     * A banner pattern ({@code minecraft:banner_pattern}). Its identifier is the short code the
     * pattern had before it was a registry (banner NBT of old versions), else its key.
     */
    static final class VPatternType extends VDataEntry
            implements org.bukkit.block.banner.PatternType, KeyedElement<org.bukkit.block.banner.PatternType> {
        private static final Map<String, String> IDENTIFIERS = Map.ofEntries(
                Map.entry("base", "b"),
                Map.entry("square_bottom_left", "bl"),
                Map.entry("square_bottom_right", "br"),
                Map.entry("square_top_left", "tl"),
                Map.entry("square_top_right", "tr"),
                Map.entry("stripe_bottom", "bs"),
                Map.entry("stripe_top", "ts"),
                Map.entry("stripe_left", "ls"),
                Map.entry("stripe_right", "rs"),
                Map.entry("stripe_center", "cs"),
                Map.entry("stripe_middle", "ms"),
                Map.entry("stripe_downright", "drs"),
                Map.entry("stripe_downleft", "dls"),
                Map.entry("small_stripes", "ss"),
                Map.entry("cross", "cr"),
                Map.entry("straight_cross", "sc"),
                Map.entry("triangle_bottom", "bt"),
                Map.entry("triangle_top", "tt"),
                Map.entry("triangles_bottom", "bts"),
                Map.entry("triangles_top", "tts"),
                Map.entry("diagonal_left", "ld"),
                Map.entry("diagonal_up_right", "rd"),
                Map.entry("diagonal_up_left", "lud"),
                Map.entry("diagonal_right", "rud"),
                Map.entry("circle", "mc"),
                Map.entry("rhombus", "mr"),
                Map.entry("half_vertical", "vh"),
                Map.entry("half_horizontal", "hh"),
                Map.entry("half_vertical_right", "vhr"),
                Map.entry("half_horizontal_bottom", "hhb"),
                Map.entry("border", "bo"),
                Map.entry("curly_border", "cbo"),
                Map.entry("creeper", "cre"),
                Map.entry("gradient", "gra"),
                Map.entry("gradient_up", "gru"),
                Map.entry("bricks", "bri"),
                Map.entry("skull", "sku"),
                Map.entry("flower", "flo"),
                Map.entry("mojang", "moj"),
                Map.entry("globe", "glb"),
                Map.entry("piglin", "pig"),
                Map.entry("flow", "flw"),
                Map.entry("guster", "gus"));

        VPatternType(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public String getIdentifier() {
            String id = NamespacedKey.MINECRAFT.equals(key.getNamespace()) ? IDENTIFIERS.get(key.getKey()) : null;
            return id != null ? id : key.toString();
        }

        @Override
        public int compareTo(org.bukkit.block.banner.PatternType other) {
            return order(other);
        }
    }
    /** Facts of a built-in registry entry (data 1.6), asked of the server; the API says what {@code what} needs. */
    final JsonObject builtinFacts(String what) {
        if (Native.table(SoulData.NAME, SoulData.MAJOR, 6).equals(java.lang.foreign.MemorySegment.NULL)) {
            throw new UnsupportedOperationException("Open Bukkit Layer: " + what + " needs a newer server (data 1.6)");
        }
        return definition();
    }

    /** An attribute ({@code minecraft:attribute}): its default and sentiment as the game defines them. */
    static final class VAttributeType extends org.bukkit.craftbukkit.attribute.CraftAttribute
            implements KeyedElement<org.bukkit.attribute.Attribute> {
        VAttributeType(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public double getDefaultValue() {
            return org.openbukkit.VAttribute.defaultOf(this);
        }

        @Override
        public Sentiment getSentiment() {
            JsonElement e =
                    ((VDataEntry) this).builtinFacts("Attribute.getSentiment").get("sentiment");
            String name = e != null && e.isJsonPrimitive() ? e.getAsString() : "positive";
            return Sentiment.valueOf(name.toUpperCase(java.util.Locale.ROOT));
        }

        @Override
        @SuppressWarnings("deprecation")
        public String getTranslationKey() {
            return KeyedStandIn.translationKey("attribute", getKey());
        }

        @Override
        public String translationKey() {
            return getTranslationKey();
        }

        @Override
        public int compareTo(org.bukkit.attribute.Attribute other) {
            return org.openbukkit.LegacyEnums.compareTo(this, other);
        }

        @Override
        public String name() {
            return getKey().getKey()
                    .toUpperCase(java.util.Locale.ROOT)
                    .replace('/', '_')
                    .replace('.', '_');
        }

        @Override
        public int ordinal() {
            return org.openbukkit.LegacyEnums.ordinal(this);
        }

        @Override
        public String toString() {
            return "Attribute{" + getKey() + "}";
        }
    }

    /** A point of interest type: the block states it covers and whether it holds occupants. */
    static final class VPoiType extends VDataEntry
            implements io.papermc.paper.entity.poi.PoiType, KeyedElement<io.papermc.paper.entity.poi.PoiType> {
        VPoiType(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public boolean is(org.bukkit.block.data.BlockData data) {
            if (data == null) {
                return false;
            }
            JsonElement states = builtinFacts("PoiType.is").get("states");
            if (states == null || !states.isJsonArray()) {
                return false;
            }
            String text = data.getAsString();
            for (JsonElement e : states.getAsJsonArray()) {
                if (e.isJsonPrimitive() && e.getAsString().equals(text)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean hasOccupants() {
            JsonElement e = builtinFacts("PoiType.hasOccupants").get("max_tickets");
            return e != null && e.isJsonPrimitive() && e.getAsInt() > 0;
        }

        @Override
        public String toString() {
            return "PoiType{" + key + "}";
        }
    }

    /** A data component type: whether item stacks save it. */
    static final class VComponentType extends VDataEntry
            implements io.papermc.paper.datacomponent.DataComponentType.Valued<Object>,
                    io.papermc.paper.datacomponent.DataComponentType.NonValued,
                    KeyedElement<io.papermc.paper.datacomponent.DataComponentType> {
        VComponentType(NamespacedKey key, String registry) {
            super(key, registry);
        }

        @Override
        public boolean isPersistent() {
            JsonElement e = builtinFacts("DataComponentType.isPersistent").get("persistent");
            return e == null || !e.isJsonPrimitive() || e.getAsBoolean();
        }

        @Override
        public String toString() {
            return "DataComponentType{" + key + "}";
        }
    }
}
