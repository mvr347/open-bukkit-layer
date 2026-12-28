// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import java.lang.invoke.MethodHandle;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.GameEvent;
import org.bukkit.GameRule;
import org.bukkit.MusicInstrument;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.generator.structure.Structure;
import org.bukkit.generator.structure.StructureType;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.Impl;
import org.openbukkit.jvm.Native;

/**
 * Registry entries of the abstract-class types (enchantments, effects, game rules, ...): a key and
 * a translation key; every other method throws naming itself (through {@link Impl}).
 */
final class KeyedClasses {
    private KeyedClasses() {}

    private static final Map<Class<?>, Class<?>> BASES = Map.of(
            Enchantment.class, Ench.class,
            PotionEffectType.class, Effect.class,
            GameRule.class, Rule.class,
            GameEvent.class, Event.class,
            Structure.class, Struct.class,
            StructureType.class, StructType.class,
            MusicInstrument.class, Instrument.class);
    private static final Map<Class<?>, MethodHandle> NEW = new ConcurrentHashMap<>();

    static Object create(Class<?> type, NamespacedKey key, String kind) {
        Class<?> base = BASES.get(type);
        if (base == null) {
            return null;
        }
        MethodHandle ctor = NEW.computeIfAbsent(base, b -> Impl.constructor(b, NamespacedKey.class, String.class));
        try {
            return ctor.invoke(key, KeyedStandIn.translationKey(translationKind(kind), key));
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** Vanilla keys whose old Bukkit constant name is not the key's path (Enchantment, PotionEffectType fields before 1.20.5). */
    private static final Map<String, String> ENCHANTMENT_NAMES = Map.ofEntries(
            Map.entry("protection", "PROTECTION_ENVIRONMENTAL"),
            Map.entry("fire_protection", "PROTECTION_FIRE"),
            Map.entry("feather_falling", "PROTECTION_FALL"),
            Map.entry("blast_protection", "PROTECTION_EXPLOSIONS"),
            Map.entry("projectile_protection", "PROTECTION_PROJECTILE"),
            Map.entry("respiration", "OXYGEN"),
            Map.entry("aqua_affinity", "WATER_WORKER"),
            Map.entry("sharpness", "DAMAGE_ALL"),
            Map.entry("smite", "DAMAGE_UNDEAD"),
            Map.entry("bane_of_arthropods", "DAMAGE_ARTHROPODS"),
            Map.entry("looting", "LOOT_BONUS_MOBS"),
            Map.entry("efficiency", "DIG_SPEED"),
            Map.entry("unbreaking", "DURABILITY"),
            Map.entry("fortune", "LOOT_BONUS_BLOCKS"),
            Map.entry("power", "ARROW_DAMAGE"),
            Map.entry("punch", "ARROW_KNOCKBACK"),
            Map.entry("flame", "ARROW_FIRE"),
            Map.entry("infinity", "ARROW_INFINITE"),
            Map.entry("luck_of_the_sea", "LUCK"),
            Map.entry("sweeping_edge", "SWEEPING_EDGE"));

    private static final Map<String, String> EFFECT_NAMES = Map.ofEntries(
            Map.entry("slowness", "SLOW"),
            Map.entry("haste", "FAST_DIGGING"),
            Map.entry("mining_fatigue", "SLOW_DIGGING"),
            Map.entry("strength", "INCREASE_DAMAGE"),
            Map.entry("instant_health", "HEAL"),
            Map.entry("instant_damage", "HARM"),
            Map.entry("jump_boost", "JUMP"),
            Map.entry("nausea", "CONFUSION"),
            Map.entry("resistance", "DAMAGE_RESISTANCE"));

    /** The definition of a data-driven registry entry from the data packs; empty when the server has none. */
    static com.google.gson.JsonObject definition(String registry, NamespacedKey key) {
        var s = Native.scratch();
        java.lang.foreign.MemorySegment r = s.str(registry);
        java.lang.foreign.MemorySegment entry = s.str(key.toString());
        try {
            String json =
                    Native.readString(buf -> org.openbukkit.abi.SoulData.registry_entry(Native.plugin, r, entry, buf));
            if (json != null && com.google.gson.JsonParser.parseString(json) instanceof com.google.gson.JsonObject o) {
                return o;
            }
        } catch (RuntimeException e) {
            // an older server or a broken entry: empty
        }
        return new com.google.gson.JsonObject();
    }

    /** Whether the server gives the facts of built-in registry entries (data 1.5, asked once). */
    private static final class Builtin {
        static final boolean ON = !Native.table(org.openbukkit.abi.SoulData.NAME, org.openbukkit.abi.SoulData.MAJOR, 5)
                .equals(java.lang.foreign.MemorySegment.NULL);
    }

    /**
     * The static facts of an entry of a built-in registry (game rules, effects, game events) as
     * the server gives them; empty for an entry it does not know (one a plugin registered).
     */
    static com.google.gson.JsonObject builtin(String registry, NamespacedKey key, String what) {
        if (!Builtin.ON) {
            throw new UnsupportedOperationException("Open Bukkit Layer: " + what + " needs a newer server (data 1.5)");
        }
        return definition(registry, key);
    }

    static String legacyName(NamespacedKey key, Map<String, String> names) {
        String name = key.getNamespace().equals(NamespacedKey.MINECRAFT) ? names.get(key.getKey()) : null;
        return name != null
                ? name
                : key.getKey()
                        .toUpperCase(java.util.Locale.ROOT)
                        .replace('/', '_')
                        .replace('.', '_');
    }

    public abstract static class Ench extends Enchantment implements KeyedElement<Enchantment> {
        private final NamespacedKey key;
        private final String tk;

        protected Ench(NamespacedKey key, String tk) {
            this.key = key;
            this.tk = tk;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String translationKey() {
            return tk;
        }

        @Override
        public String getTranslationKey() {
            return tk;
        }

        @Override
        public String toString() {
            return "Enchantment{" + key + "}";
        }

        /** The name of the old Bukkit constant for a Vanilla enchantment, else the key's path in upper case. */
        @Override
        @SuppressWarnings("deprecation")
        public String getName() {
            return KeyedClasses.legacyName(key, ENCHANTMENT_NAMES);
        }

        @Override
        public int getStartLevel() {
            return 1;
        }

        @Override
        public boolean isCursed() {
            return VTag.has("minecraft:enchantment", "minecraft:curse", key);
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean isTreasure() {
            return VTag.has("minecraft:enchantment", "minecraft:treasure", key);
        }

        @Override
        public boolean isTradeable() {
            return VTag.has("minecraft:enchantment", "minecraft:tradeable", key);
        }

        @Override
        public boolean isDiscoverable() {
            return VTag.has("minecraft:enchantment", "minecraft:on_random_loot", key);
        }

        // ----- The entry's definition from the data packs (registry_entry)

        private volatile com.google.gson.JsonObject definition;

        private com.google.gson.JsonObject definition() {
            com.google.gson.JsonObject d = definition;
            if (d == null) {
                d = new com.google.gson.JsonObject();
                var s = Native.scratch();
                java.lang.foreign.MemorySegment registry = s.str("minecraft:enchantment");
                java.lang.foreign.MemorySegment entry = s.str(key.toString());
                try {
                    String json = Native.readString(
                            buf -> org.openbukkit.abi.SoulData.registry_entry(Native.plugin, registry, entry, buf));
                    if (json != null
                            && com.google.gson.JsonParser.parseString(json) instanceof com.google.gson.JsonObject o) {
                        d = o;
                    }
                } catch (RuntimeException e) {
                    // an older server or a broken entry: the defaults below
                }
                definition = d;
            }
            return d;
        }

        private int integer(String field, int fallback) {
            com.google.gson.JsonElement e = definition().get(field);
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : fallback;
        }

        /** {@code Enchantment.Cost.calculate}: base plus the increase per level above the first. */
        private int cost(String field, int level) {
            com.google.gson.JsonElement e = definition().get(field);
            if (e == null || !e.isJsonObject()) {
                return 0;
            }
            com.google.gson.JsonObject o = e.getAsJsonObject();
            int base = o.has("base") ? o.get("base").getAsInt() : 0;
            int per = o.has("per_level_above_first")
                    ? o.get("per_level_above_first").getAsInt()
                    : 0;
            return base + per * (level - 1);
        }

        /** Whether a holder set field (an id, a list of ids or a {@code #tag}) of the definition holds an entry. */
        private boolean holds(String field, String registry, NamespacedKey entry) {
            com.google.gson.JsonElement e = definition().get(field);
            if (e == null) {
                return false;
            }
            if (e.isJsonArray()) {
                for (com.google.gson.JsonElement x : e.getAsJsonArray()) {
                    if (entry.toString().equals(NamespacedKey.fromString(x.getAsString()) + "")) {
                        return true;
                    }
                }
                return false;
            }
            String v = e.getAsString();
            return v.startsWith("#")
                    ? VTag.has(registry, v.substring(1), entry)
                    : entry.toString().equals(NamespacedKey.fromString(v) + "");
        }

        @Override
        public int getMaxLevel() {
            return integer("max_level", 1);
        }

        @Override
        public int getWeight() {
            return integer("weight", 1);
        }

        @Override
        public int getAnvilCost() {
            return integer("anvil_cost", 1);
        }

        @Override
        public int getMinModifiedCost(int level) {
            return cost("min_cost", level);
        }

        @Override
        public int getMaxModifiedCost(int level) {
            return cost("max_cost", level);
        }

        /** {@code Enchantment.areCompatible} negated: the same enchantment or one of the other's exclusive set. */
        @Override
        public boolean conflictsWith(Enchantment other) {
            if (other == null) {
                return false;
            }
            if (other.getKey().equals(key)) {
                return true;
            }
            return holds("exclusive_set", "minecraft:enchantment", other.getKey())
                    || other instanceof Ench o && o.holds("exclusive_set", "minecraft:enchantment", key);
        }

        @Override
        public boolean canEnchantItem(org.bukkit.inventory.ItemStack item) {
            return item != null
                    && holds("supported_items", "minecraft:item", item.getType().getKey());
        }

        @Override
        public java.util.Set<org.bukkit.inventory.EquipmentSlotGroup> getActiveSlotGroups() {
            java.util.Set<org.bukkit.inventory.EquipmentSlotGroup> out = new java.util.HashSet<>();
            com.google.gson.JsonElement e = definition().get("slots");
            if (e != null && e.isJsonArray()) {
                for (com.google.gson.JsonElement x : e.getAsJsonArray()) {
                    org.bukkit.inventory.EquipmentSlotGroup g =
                            org.bukkit.inventory.EquipmentSlotGroup.getByName(x.getAsString());
                    if (g != null) {
                        out.add(g);
                    }
                }
            }
            return out;
        }

        /** The enchantment's description from its definition (the translated name). */
        @Override
        public net.kyori.adventure.text.Component description() {
            com.google.gson.JsonElement e = definition().get("description");
            return e == null || e.isJsonNull()
                    ? net.kyori.adventure.text.Component.translatable(tk)
                    : net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserializeFromTree(e);
        }

        /**
         * Vanilla's {@code Enchantment.getFullname}: the description in red for a curse, else gray
         * (where it has no colour of its own), with the level unless both it and the maximum are 1.
         */
        @Override
        public net.kyori.adventure.text.Component displayName(int level) {
            net.kyori.adventure.text.Component name = description()
                    .colorIfAbsent(
                            isCursed()
                                    ? net.kyori.adventure.text.format.NamedTextColor.RED
                                    : net.kyori.adventure.text.format.NamedTextColor.GRAY);
            if (level != 1 || getMaxLevel() != 1) {
                name = name.append(net.kyori.adventure.text.Component.space())
                        .append(net.kyori.adventure.text.Component.translatable("enchantment.level." + level));
            }
            return name;
        }

        @Override
        public io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> getSupportedItems() {
            return VRegistry.holderSet(
                    io.papermc.paper.registry.RegistryKey.ITEM, definition().get("supported_items"));
        }

        /** The items it is primary for; null when the definition names none (then the supported items are). */
        @Override
        public io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> getPrimaryItems() {
            com.google.gson.JsonElement e = definition().get("primary_items");
            return e == null ? null : VRegistry.holderSet(io.papermc.paper.registry.RegistryKey.ITEM, e);
        }

        @Override
        public io.papermc.paper.registry.set.RegistryKeySet<Enchantment> getExclusiveWith() {
            return VRegistry.holderSet(
                    io.papermc.paper.registry.RegistryKey.ENCHANTMENT,
                    definition().get("exclusive_set"));
        }

        /** Enchantments name the items they apply to by tags now ({@link #getSupportedItems}); as on Paper. */
        @Override
        @SuppressWarnings("deprecation")
        public org.bukkit.enchantments.EnchantmentTarget getItemTarget() {
            throw new UnsupportedOperationException("Enchantments name their items by tags now: use getSupportedItems");
        }

        /** Enchantments have no rarity since 1.20.5 (their weight is {@link #getWeight}); as on Paper. */
        @Override
        @SuppressWarnings("deprecation")
        public io.papermc.paper.enchantments.EnchantmentRarity getRarity() {
            throw new UnsupportedOperationException("Enchantments have no rarity any more: use getWeight");
        }

        /** Damage bonuses depend on damage types and targets in the enchantment's effects now; as on Paper. */
        @Override
        @SuppressWarnings("deprecation")
        public float getDamageIncrease(int level, org.bukkit.entity.EntityCategory category) {
            throw new UnsupportedOperationException("Enchantment damage depends on the enchantment's effects now");
        }

        @Override
        @SuppressWarnings("deprecation")
        public float getDamageIncrease(int level, org.bukkit.entity.EntityType type) {
            throw new UnsupportedOperationException("Enchantment damage depends on the enchantment's effects now");
        }
    }

    public abstract static class Effect extends PotionEffectType implements KeyedElement<PotionEffectType> {
        private final NamespacedKey key;
        private final String tk;

        protected Effect(NamespacedKey key, String tk) {
            this.key = key;
            this.tk = tk;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String translationKey() {
            return tk;
        }

        @Override
        public String getTranslationKey() {
            return tk;
        }

        @Override
        public String toString() {
            return "PotionEffectType{" + key + "}";
        }

        /** The name of the old Bukkit constant for a Vanilla effect, else the key's path in upper case. */
        @Override
        @SuppressWarnings("deprecation")
        public String getName() {
            return KeyedClasses.legacyName(key, EFFECT_NAMES);
        }

        /** The legacy numeric id: the position in the effect registry, from 1. */
        @Override
        @SuppressWarnings("deprecation")
        public int getId() {
            int i = 1;
            for (PotionEffectType t : org.bukkit.Registry.EFFECT) {
                if (t.getKey().equals(key)) {
                    return i;
                }
                i++;
            }
            return -1;
        }

        /** Vanilla's harmful and neutral effects (MobEffectCategory, defined in Mojang's code); the others are beneficial. */
        private static final java.util.Set<String> HARMFUL = java.util.Set.of(
                "slowness",
                "mining_fatigue",
                "instant_damage",
                "nausea",
                "blindness",
                "hunger",
                "weakness",
                "poison",
                "wither",
                "levitation",
                "unluck",
                "darkness",
                "wind_charged",
                "weaving",
                "oozing",
                "infested");

        private static final java.util.Set<String> NEUTRAL =
                java.util.Set.of("glowing", "bad_omen", "trial_omen", "raid_omen");

        @Override
        public org.bukkit.potion.PotionEffectTypeCategory getCategory() {
            String path = key.getNamespace().equals(NamespacedKey.MINECRAFT) ? key.getKey() : "";
            return HARMFUL.contains(path)
                    ? org.bukkit.potion.PotionEffectTypeCategory.HARMFUL
                    : NEUTRAL.contains(path)
                            ? org.bukkit.potion.PotionEffectTypeCategory.NEUTRAL
                            : org.bukkit.potion.PotionEffectTypeCategory.BENEFICIAL;
        }

        @Override
        public Category getEffectCategory() {
            return Category.valueOf(getCategory().name());
        }

        @Override
        public boolean isInstant() {
            return key.getNamespace().equals(NamespacedKey.MINECRAFT)
                    && (key.getKey().equals("instant_health")
                            || key.getKey().equals("instant_damage")
                            || key.getKey().equals("saturation"));
        }

        /** A new effect of this type; instant effects last one tick. */
        @Override
        public org.bukkit.potion.PotionEffect createEffect(int duration, int amplifier) {
            return new org.bukkit.potion.PotionEffect(this, isInstant() ? 1 : duration, amplifier);
        }

        private com.google.gson.JsonObject facts(String what) {
            return builtin("minecraft:mob_effect", key, what);
        }

        /** The effect's colour (its particles and potions). */
        @Override
        public org.bukkit.Color getColor() {
            com.google.gson.JsonElement c = facts("PotionEffectType.getColor").get("color");
            return org.bukkit.Color.fromRGB(c == null ? 0 : c.getAsInt() & 0xFFFFFF);
        }

        /** The attribute modifiers the effect adds at amplifier 0 (Vanilla multiplies them by amplifier + 1). */
        @Override
        public java.util.Map<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>
                getEffectAttributes() {
            java.util.Map<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> out =
                    new java.util.LinkedHashMap<>();
            com.google.gson.JsonElement list =
                    facts("PotionEffectType.getEffectAttributes").get("attribute_modifiers");
            if (list == null || !list.isJsonArray()) {
                return java.util.Map.of();
            }
            for (com.google.gson.JsonElement e : list.getAsJsonArray()) {
                com.google.gson.JsonObject m = e.getAsJsonObject();
                org.bukkit.attribute.Attribute attribute =
                        org.bukkit.Registry.ATTRIBUTE.get(java.util.Objects.requireNonNull(
                                NamespacedKey.fromString(m.get("attribute").getAsString())));
                NamespacedKey id = NamespacedKey.fromString(m.get("id").getAsString());
                if (attribute == null || id == null) {
                    continue;
                }
                org.bukkit.attribute.AttributeModifier.Operation op = switch (m.get("operation")
                        .getAsString()) {
                    case "add_multiplied_base" -> org.bukkit.attribute.AttributeModifier.Operation.ADD_SCALAR;
                    case "add_multiplied_total" -> org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1;
                    default -> org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER;
                };
                out.put(
                        attribute,
                        new org.bukkit.attribute.AttributeModifier(
                                id, m.get("amount").getAsDouble(), op, org.bukkit.inventory.EquipmentSlotGroup.ANY));
            }
            return java.util.Collections.unmodifiableMap(out);
        }

        /** The amount the effect's modifier of the attribute has at the amplifier ({@code AttributeTemplate.create}). */
        @Override
        public double getAttributeModifierAmount(org.bukkit.attribute.Attribute attribute, int amplifier) {
            if (attribute == null) {
                throw new IllegalArgumentException("Attribute cannot be null");
            }
            if (amplifier < 0) {
                throw new IllegalArgumentException("Amplifier must be positive");
            }
            org.bukkit.attribute.AttributeModifier m = getEffectAttributes().get(attribute);
            if (m == null) {
                throw new IllegalArgumentException("Attribute " + attribute.getKey() + " is not modified by " + key);
            }
            return m.getAmount() * (amplifier + 1);
        }

        /** Durations are no longer scaled per effect type (Bukkit's legacy modifier, 1 for every type as on Paper). */
        @Override
        @SuppressWarnings("deprecation")
        public double getDurationModifier() {
            return 1.0;
        }
    }

    /** What Vanilla's translation keys of a registry's entries start with where it is not the registry's name. */
    private static String translationKind(String registry) {
        return switch (registry) {
            case "mob_effect" -> "effect";
            case "game_rule" -> "gamerule";
            default -> registry;
        };
    }

    public abstract static class Rule<T> extends GameRule<T> implements KeyedElement<GameRule<T>> {
        private final NamespacedKey key;
        private final String tk;

        protected Rule(NamespacedKey key, String tk) {
            this.key = key;
            this.tk = tk;
        }

        /** The full key ({@code minecraft:pvp}) as on Paper; {@code World.getGameRules} has the short names. */
        @Override
        public String getName() {
            return key.toString();
        }

        /** The rule's Vanilla default, a Boolean or an Integer. */
        @Override
        @SuppressWarnings("unchecked")
        public T getDefaultValue() {
            com.google.gson.JsonObject facts = builtin("minecraft:game_rule", key, "GameRule.getDefaultValue");
            com.google.gson.JsonElement d = facts.get("default");
            if (d == null) {
                throw new IllegalStateException("No default known for the game rule " + key);
            }
            Object value =
                    "bool".equals(facts.get("type").getAsString()) ? (Object) d.getAsBoolean() : (Object) d.getAsInt();
            return (T) value;
        }

        /** Boolean or Integer; known before the first world is there, when plugins of the start read it. */
        @Override
        @SuppressWarnings("unchecked")
        public Class<T> getType() {
            com.google.gson.JsonElement type = Builtin.ON
                    ? builtin("minecraft:game_rule", key, "GameRule.getType").get("type")
                    : null;
            if (type != null) {
                return (Class<T>) ("bool".equals(type.getAsString()) ? Boolean.class : Integer.class);
            }
            // A server that does not give the rule's facts: from its current value.
            java.util.List<org.bukkit.World> worlds = org.bukkit.Bukkit.getWorlds();
            String text = worlds.isEmpty() ? null : worlds.get(0).getGameRuleValue(key.getKey());
            String value = text == null ? "" : text.strip();
            return (Class<T>) (value.equals("true") || value.equals("false") ? Boolean.class : Integer.class);
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String translationKey() {
            return tk;
        }

        @Override
        public String toString() {
            return org.openbukkit.LegacyGameRule.text("CraftGameRule", key);
        }
    }

    public abstract static class Event extends GameEvent implements KeyedElement<GameEvent> {
        private final NamespacedKey key;

        protected Event(NamespacedKey key, String tk) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        /** How far the event reaches listeners such as sculk sensors ({@code notificationRadius}). */
        @Override
        public int getRange() {
            com.google.gson.JsonElement r =
                    builtin("minecraft:game_event", key, "GameEvent.getRange").get("notification_radius");
            return r == null ? 16 : r.getAsInt();
        }

        /** The redstone level a sculk sensor gives for it ({@code VibrationSystem.getGameEventFrequency}), 0 for none. */
        @Override
        public int getVibrationLevel() {
            com.google.gson.JsonElement f = builtin("minecraft:game_event", key, "GameEvent.getVibrationLevel")
                    .get("vibration_frequency");
            return f == null ? 0 : f.getAsInt();
        }
    }

    public abstract static class Struct extends Structure implements KeyedElement<Structure> {
        private final NamespacedKey key;

        protected Struct(NamespacedKey key, String tk) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        /** The structure's type from its definition ({@code worldgen/structure}: {@code "type"}). */
        @Override
        public StructureType getStructureType() {
            com.google.gson.JsonElement t =
                    definition("minecraft:worldgen/structure", key).get("type");
            NamespacedKey type = t != null && t.isJsonPrimitive() ? NamespacedKey.fromString(t.getAsString()) : null;
            StructureType out = type == null ? null : org.bukkit.Registry.STRUCTURE_TYPE.get(type);
            if (out == null) {
                throw new IllegalStateException("Open Bukkit Layer: the structure " + key + " has no known type");
            }
            return out;
        }
    }

    public abstract static class StructType extends StructureType implements KeyedElement<StructureType> {
        private final NamespacedKey key;

        protected StructType(NamespacedKey key, String tk) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }
    }

    public abstract static class Instrument extends MusicInstrument implements KeyedElement<MusicInstrument> {
        private final NamespacedKey key;
        private final String tk;

        protected Instrument(NamespacedKey key, String tk) {
            this.key = key;
            this.tk = tk;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String translationKey() {
            return tk;
        }

        private com.google.gson.JsonObject definition() {
            return KeyedClasses.definition("minecraft:instrument", key);
        }

        /** How long the horn sounds, in seconds ({@code use_duration}). */
        @Override
        public float getDuration() {
            com.google.gson.JsonElement e = definition().get("use_duration");
            return e != null && e.isJsonPrimitive() ? e.getAsFloat() : 0;
        }

        /** How far the sound is heard, in blocks ({@code range}). */
        @Override
        public float getRange() {
            com.google.gson.JsonElement e = definition().get("range");
            return e != null && e.isJsonPrimitive() ? e.getAsFloat() : 0;
        }

        @Override
        public net.kyori.adventure.text.Component description() {
            com.google.gson.JsonElement e = definition().get("description");
            return e == null || e.isJsonNull()
                    ? net.kyori.adventure.text.Component.translatable(tk)
                    : net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserializeFromTree(e);
        }

        /** The sound event: by id, or inline ({@code {"sound_id": ...}}). */
        @Override
        public org.bukkit.Sound getSound() {
            com.google.gson.JsonElement e = definition().get("sound_event");
            if (e != null && e.isJsonObject()) {
                e = e.getAsJsonObject().get("sound_id");
            }
            NamespacedKey k = e != null && e.isJsonPrimitive() ? NamespacedKey.fromString(e.getAsString()) : null;
            return k == null ? null : org.bukkit.Registry.SOUNDS.get(k);
        }
    }
}
