// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.DecoratedPotPatternRegistryEntry;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry.AttributeEntry;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry.ContactDamage;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry.ExplosionSettings;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry.KnockbackModifiers;
import io.papermc.paper.registry.data.SulfurCubeArchetypeRegistryEntry.SoundSettings;
import io.papermc.paper.registry.data.WorldClockRegistryEntry;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.set.RegistryValueSetBuilder;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.key.Key;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.ItemType;

/**
 * Builders of the data-driven registries {@link RegistryBuilders} has none for: decorated pot
 * patterns, sulfur cube archetypes, world clocks and dialogs (Vanilla 26.3 loads all of them
 * from data packs, so a plugin's entries are files of its generated pack like the others).
 */
final class RegistryBuilders2 {
    private RegistryBuilders2() {}

    /** The builder of a registry's entries; null for one without a builder here. */
    static RegistryEntries.Builder of(RegistryKey<?> registry) {
        if (registry == RegistryKey.DECORATED_POT_PATTERN) {
            return new PotPattern();
        }
        if (registry == RegistryKey.SULFUR_CUBE_ARCHETYPE) {
            return new SulfurArchetype();
        }
        if (registry == RegistryKey.WORLD_CLOCK) {
            return new WorldClock();
        }
        if (registry == RegistryKey.DIALOG) {
            return new Dialog();
        }
        return null;
    }

    static final class PotPattern extends RegistryBuilders.Json implements DecoratedPotPatternRegistryEntry.Builder {
        @Override
        public Key assetId() {
            return key("asset_id");
        }

        @Override
        public PotPattern assetId(Key id) {
            key("asset_id", id);
            return this;
        }
    }

    /** A world clock has no fields (`{}`). */
    static final class WorldClock extends RegistryBuilders.Json implements WorldClockRegistryEntry.Builder {}

    /**
     * A dialog: Vanilla's definition of its base and type (as {@code show_dialog} takes it). A
     * dialog is written whole; one read from JSON (copyFrom, changing an entry) cannot be shown
     * as the API's objects.
     */
    static final class Dialog implements RegistryEntries.Builder, DialogRegistryEntry.Builder {
        private final VDialogs.EntryBuilder entry = new VDialogs.EntryBuilder();
        private JsonObject loaded;

        @Override
        public void load(JsonObject json) {
            loaded = json.deepCopy();
        }

        @Override
        public JsonObject json() {
            if (entry.base() == null || entry.type() == null) {
                if (loaded != null) {
                    return loaded;
                }
                throw new IllegalStateException("A dialog needs a base and a type");
            }
            return new Gson()
                    .toJsonTree(VDialogs.definition(entry.base(), entry.type()))
                    .getAsJsonObject();
        }

        @Override
        public DialogBase base() {
            if (loaded != null && entry.base() == null) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: a dialog read from a data pack cannot be shown "
                                + "as the API's objects; set its base and type anew");
            }
            return entry.base();
        }

        @Override
        public DialogType type() {
            if (loaded != null && entry.type() == null) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: a dialog read from a data pack cannot be shown "
                                + "as the API's objects; set its base and type anew");
            }
            return entry.type();
        }

        @Override
        public Dialog base(DialogBase base) {
            entry.base(base);
            return this;
        }

        @Override
        public Dialog type(DialogType type) {
            entry.type(type);
            return this;
        }

        @Override
        public RegistryValueSetBuilder<io.papermc.paper.dialog.Dialog, DialogRegistryEntry.Builder> registryValueSet() {
            return entry.registryValueSet();
        }
    }

    /** {@code minecraft:sulfur_cube_archetype}, Vanilla's {@code SulfurCubeArchetype} fields. */
    static final class SulfurArchetype extends RegistryBuilders.Json
            implements SulfurCubeArchetypeRegistryEntry.Builder {
        SulfurArchetype() {
            json.add("items", new JsonArray());
            json.add("knockback_modifiers", knockback(KnockbackModifiers.of(0.33F, 0.06F)));
            json.add(
                    "sound_settings",
                    sounds(SoundSettings.of(
                            soundKey("minecraft:entity.sulfur_cube.regular.hit"),
                            soundKey("minecraft:entity.sulfur_cube.regular.push"),
                            0.2F,
                            0.5F)));
        }

        private static io.papermc.paper.registry.holder.RegistryHolder<
                        org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry>
                soundKey(String id) {
            return sound(new JsonPrimitive(id));
        }

        private static io.papermc.paper.registry.holder.RegistryHolder<
                        org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry>
                sound(JsonElement e) {
            return org.openbukkit.registry.SoundHolders.holder(
                    e == null ? new JsonPrimitive("minecraft:intentionally_empty") : e);
        }

        private static float f(JsonObject o, String field) {
            return o != null && o.get(field) instanceof JsonPrimitive p && p.isNumber() ? p.getAsFloat() : 0.0F;
        }

        private static JsonObject knockback(KnockbackModifiers k) {
            JsonObject o = new JsonObject();
            o.addProperty("horizontal_power", k.horizontalPower());
            o.addProperty("vertical_power", k.verticalPower());
            return o;
        }

        private static JsonObject sounds(SoundSettings s) {
            JsonObject o = new JsonObject();
            o.add("hit_sound", org.openbukkit.registry.SoundHolders.json(s.hitSound()));
            o.add("push_sound", org.openbukkit.registry.SoundHolders.json(s.pushSound()));
            o.addProperty("push_sound_cooldown", s.pushSoundCooldown());
            o.addProperty("push_sound_impulse_threshold", s.pushSoundImpulseThreshold());
            return o;
        }

        private static String operation(AttributeModifier.Operation op) {
            return switch (op) {
                case ADD_NUMBER -> "add_value";
                case ADD_SCALAR -> "add_multiplied_base";
                case MULTIPLY_SCALAR_1 -> "add_multiplied_total";
            };
        }

        private static AttributeModifier.Operation operation(String op) {
            return switch (op) {
                case "add_multiplied_base" -> AttributeModifier.Operation.ADD_SCALAR;
                case "add_multiplied_total" -> AttributeModifier.Operation.MULTIPLY_SCALAR_1;
                default -> AttributeModifier.Operation.ADD_NUMBER;
            };
        }

        @Override
        public RegistryKeySet<ItemType> items() {
            return RegistryEntries.keySet(RegistryKey.ITEM, json.get("items"));
        }

        @Override
        public List<AttributeEntry> attributeModifiers() {
            List<AttributeEntry> out = new ArrayList<>();
            if (json.get("attribute_modifiers") instanceof JsonArray a) {
                for (JsonElement e : a) {
                    if (e instanceof JsonObject o) {
                        NamespacedKey id = NamespacedKey.fromString(o.get("id").getAsString());
                        var modifier = new AttributeModifier(
                                id,
                                o.get("amount").getAsDouble(),
                                operation(o.get("operation").getAsString()));
                        out.add(AttributeEntry.of(
                                TypedKey.create(
                                        RegistryKey.ATTRIBUTE,
                                        Key.key(o.get("attribute").getAsString())),
                                modifier));
                    }
                }
            }
            return out;
        }

        @Override
        public boolean buoyant() {
            return json.get("buoyant") instanceof JsonPrimitive p && p.getAsBoolean();
        }

        @Override
        public ExplosionSettings explosion() {
            if (json.get("explosion") instanceof JsonObject o) {
                return ExplosionSettings.of(
                        o.get("power").getAsInt(),
                        o.get("causes_fire").getAsBoolean(),
                        o.get("fuse").getAsInt());
            }
            return null;
        }

        @Override
        public ContactDamage contactDamage() {
            if (json.get("contact_damage") instanceof JsonObject o) {
                JsonElement amount = o.get("amount");
                float value = amount instanceof JsonPrimitive p
                        ? p.getAsFloat()
                        : amount instanceof JsonObject a && a.has("value")
                                ? a.get("value").getAsFloat()
                                : 0.0F;
                return ContactDamage.of(
                        TypedKey.create(
                                RegistryKey.DAMAGE_TYPE,
                                Key.key(o.get("damage_type").getAsString())),
                        value,
                        o.get("attribute_to_source").getAsBoolean());
            }
            return null;
        }

        @Override
        public KnockbackModifiers knockbackModifiers() {
            JsonObject o = json.get("knockback_modifiers") instanceof JsonObject k ? k : null;
            return KnockbackModifiers.of(f(o, "horizontal_power"), f(o, "vertical_power"));
        }

        @Override
        public SoundSettings soundSettings() {
            JsonObject o = json.get("sound_settings") instanceof JsonObject s ? s : new JsonObject();
            return SoundSettings.of(
                    sound(o.get("hit_sound")),
                    sound(o.get("push_sound")),
                    f(o, "push_sound_impulse_threshold"),
                    f(o, "push_sound_cooldown"));
        }

        @Override
        public SulfurArchetype items(RegistryKeySet<ItemType> items) {
            json.add("items", RegistryEntries.keySet(items));
            return this;
        }

        @Override
        public SulfurArchetype attributeModifiers(Iterable<AttributeEntry> modifiers) {
            JsonArray a = new JsonArray();
            for (AttributeEntry e : modifiers) {
                JsonObject o = new JsonObject();
                o.addProperty("amount", e.modifier().getAmount());
                o.addProperty("attribute", e.attribute().key().asString());
                o.addProperty("id", e.modifier().getKey().asString());
                o.addProperty("operation", operation(e.modifier().getOperation()));
                a.add(o);
            }
            json.add("attribute_modifiers", a);
            return this;
        }

        @Override
        public SulfurArchetype buoyant(boolean buoyant) {
            json.addProperty("buoyant", buoyant);
            return this;
        }

        @Override
        public SulfurArchetype explosion(ExplosionSettings explosion) {
            if (explosion == null) {
                json.remove("explosion");
                return this;
            }
            JsonObject o = new JsonObject();
            o.addProperty("causes_fire", explosion.incendiary());
            o.addProperty("fuse", explosion.fuseTicks());
            o.addProperty("power", explosion.power());
            json.add("explosion", o);
            return this;
        }

        @Override
        public SulfurArchetype contactDamage(ContactDamage damage) {
            if (damage == null) {
                json.remove("contact_damage");
                return this;
            }
            JsonObject o = new JsonObject();
            o.addProperty("amount", damage.amount());
            o.addProperty("attribute_to_source", damage.attributeToSource());
            o.addProperty("damage_type", damage.damageType().key().asString());
            json.add("contact_damage", o);
            return this;
        }

        @Override
        public SulfurArchetype knockbackModifiers(KnockbackModifiers modifiers) {
            json.add("knockback_modifiers", knockback(modifiers));
            return this;
        }

        @Override
        public SulfurArchetype soundSettings(SoundSettings settings) {
            json.add("sound_settings", sounds(settings));
            return this;
        }
    }
}
