// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.SpawnCategory;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Entity facts from Vanilla's data (#550): spawn categories and attribute defaults, entity
 * snapshots from SNBT, the deprecated potion data and bounce of projectiles, and boat woods.
 */
final class VEntityCore {
    private VEntityCore() {}

    private static final Map<EntityType, SpawnCategory> CATEGORIES = new ConcurrentHashMap<>();
    private static final Map<String, Double> ATTRIBUTE_DEFAULTS = new ConcurrentHashMap<>();

    static void register() {
        VEntityKinds.register(Projectile.class, KBounce.class);
        VEntityKinds.register(AreaEffectCloud.class, KCloudPotionData.class);
        VEntityKinds.register(Arrow.class, KArrowPotionData.class);
        VEntityKinds.register(org.bukkit.entity.Boat.class, KBoatType.class);
    }

    private static final java.util.Map<EntityType, float[]> DIMENSIONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final float[] NO_DIMENSIONS = new float[0];

    /** The type's default height, eye height and width, null for a type the server does not know. */
    static float[] dimensions(EntityType type) {
        float[] dims = DIMENSIONS.computeIfAbsent(type, t -> {
            NamespacedKey key = t.getKey();
            int kind = key == null ? 0 : Api.key(key.toString());
            var s = Native.scratch();
            MemorySegment info = s.alloc(SoulData.EntityTypeInfo.SIZE);
            info.set(JAVA_INT, SoulData.EntityTypeInfo.size, (int) SoulData.EntityTypeInfo.SIZE);
            if (kind == 0 || SoulData.entity_type(Native.plugin, kind, info) != SoulCore.STATUS_OK) {
                return NO_DIMENSIONS;
            }
            return new float[] {
                info.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulData.EntityTypeInfo.height),
                info.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulData.EntityTypeInfo.eye_height),
                info.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulData.EntityTypeInfo.width)
            };
        });
        return dims.length == 0 ? null : dims;
    }

    /** The type's {@code MobCategory} as Paper names it; {@code MISC} for a type the server does not know. */
    static SpawnCategory spawnCategory(EntityType type) {
        return CATEGORIES.computeIfAbsent(type, t -> {
            NamespacedKey key = t.getKey();
            int kind = key == null ? 0 : Api.key(key.toString());
            if (kind == 0) {
                return SpawnCategory.MISC;
            }
            var s = Native.scratch();
            MemorySegment info = s.alloc(SoulData.EntityTypeInfo.SIZE);
            info.set(JAVA_INT, SoulData.EntityTypeInfo.size, (int) SoulData.EntityTypeInfo.SIZE);
            if (SoulData.entity_type(Native.plugin, kind, info) != SoulCore.STATUS_OK) {
                return SpawnCategory.MISC;
            }
            return switch (info.get(JAVA_INT, SoulData.EntityTypeInfo.category)) {
                case SoulData.MOB_CATEGORY_MONSTER -> SpawnCategory.MONSTER;
                case SoulData.MOB_CATEGORY_CREATURE -> SpawnCategory.ANIMAL;
                case SoulData.MOB_CATEGORY_AMBIENT -> SpawnCategory.AMBIENT;
                case SoulData.MOB_CATEGORY_AXOLOTLS -> SpawnCategory.AXOLOTL;
                case SoulData.MOB_CATEGORY_UNDERGROUND_WATER_CREATURE -> SpawnCategory.WATER_UNDERGROUND_CREATURE;
                case SoulData.MOB_CATEGORY_WATER_CREATURE -> SpawnCategory.WATER_ANIMAL;
                case SoulData.MOB_CATEGORY_WATER_AMBIENT -> SpawnCategory.WATER_AMBIENT;
                default -> SpawnCategory.MISC;
            };
        });
    }

    /** The attribute's own default ({@code Attribute.getDefaultValue}). */
    static double attributeDefault(org.bukkit.attribute.Attribute attribute) {
        String name = attribute.getKey().toString();
        Double cached = ATTRIBUTE_DEFAULTS.get(name);
        if (cached != null) {
            return cached;
        }
        double value = attributeInfo(name).get(JAVA_DOUBLE, SoulData.AttributeInfo.default_value);
        ATTRIBUTE_DEFAULTS.put(name, value);
        return value;
    }

    /** What the server says of an attribute, valid until the next native call. */
    private static MemorySegment attributeInfo(String name) {
        int key = Api.key(name);
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.AttributeInfo.SIZE);
        info.set(JAVA_INT, SoulData.AttributeInfo.size, (int) SoulData.AttributeInfo.SIZE);
        Ctx.check(
                key == 0 ? SoulCore.STATUS_NOT_FOUND : SoulData.attribute(Native.plugin, key, info),
                "Attribute " + name);
        return info;
    }

    /** The highest value of an attribute, as the server limits it now; NaN for an unknown one. */
    static double attributeMax(String name) {
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.AttributeInfo.SIZE);
        info.set(JAVA_INT, SoulData.AttributeInfo.size, (int) SoulData.AttributeInfo.SIZE);
        int key = Api.key(name);
        return key != 0 && SoulData.attribute(Native.plugin, key, info) == SoulCore.STATUS_OK
                ? info.get(JAVA_DOUBLE, SoulData.AttributeInfo.max)
                : Double.NaN;
    }

    /** Sets the highest value of an attribute for the whole server; false when it refuses the value. */
    static boolean setAttributeMax(String name, double max) {
        if (SoulData.hostMinor() < 13) {
            return false;
        }
        int key = Api.key(name);
        return key != 0 && SoulData.set_attribute_max(Native.plugin, key, max) == SoulCore.STATUS_OK;
    }

    /** The value of an attribute with this base and these modifiers ({@code AttributeInstance.calculateValue}). */
    static double attributeValue(String attribute, double base, java.util.List<VEntity.Modifier> modifiers) {
        double value = base;
        for (var m : modifiers) {
            if (m.operation() == SoulEntities.ATTRIBUTE_OP_ADD_VALUE) value += m.amount();
        }
        double sum = value;
        for (var m : modifiers) {
            if (m.operation() == SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_BASE) value += sum * m.amount();
        }
        for (var m : modifiers) {
            if (m.operation() == SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_TOTAL) value *= 1 + m.amount();
        }
        MemorySegment info = attributeInfo(attribute);
        return Math.clamp(
                value,
                info.get(JAVA_DOUBLE, SoulData.AttributeInfo.min),
                info.get(JAVA_DOUBLE, SoulData.AttributeInfo.max));
    }

    /** The server's {@code EntityFactory}. */
    static final class Factory implements org.bukkit.entity.EntityFactory {
        @Override
        public org.bukkit.entity.EntitySnapshot createEntitySnapshot(String input) {
            return snapshot(input);
        }
    }

    /** {@code EntityFactory.createEntitySnapshot}: entity SNBT with its {@code id}. */
    static org.bukkit.entity.EntitySnapshot snapshot(String input) {
        Map<String, Object> data;
        try {
            data = Snbt.compound(input);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Could not parse Entity: " + input, e);
        }
        NamespacedKey key = data != null && data.get("id") instanceof String id ? NamespacedKey.fromString(id) : null;
        EntityType type = key == null ? null : Registry.ENTITY_TYPE.get(key);
        if (type == null || type == EntityType.UNKNOWN) {
            throw new IllegalArgumentException("Could not parse Entity: " + input);
        }
        data.remove("Pos");
        return new VEntityMore.Snapshot(type, Snbt.write(data));
    }

    /** The deprecated potion data of a base potion: {@code long_} and {@code strong_} potions are extended and upgraded. */
    @SuppressWarnings("removal")
    static PotionData potionData(PotionType type) {
        if (type == null) {
            return null;
        }
        String name = type.name();
        if (name.startsWith("LONG_")) {
            return new PotionData(PotionType.valueOf(name.substring(5)), true, false);
        }
        if (name.startsWith("STRONG_")) {
            return new PotionData(PotionType.valueOf(name.substring(7)), false, true);
        }
        return new PotionData(type);
    }

    @SuppressWarnings("removal")
    static PotionType potionType(PotionData data) {
        if (data == null) {
            throw new IllegalArgumentException("PotionData cannot be null");
        }
        PotionType type = data.getType();
        String prefix = data.isExtended() ? "LONG_" : data.isUpgraded() ? "STRONG_" : "";
        return prefix.isEmpty() ? type : PotionType.valueOf(prefix + type.name());
    }

    public interface KBounce extends Projectile {
        /** As Paper: bouncing has no effect any more. */
        @Override
        @SuppressWarnings("removal")
        default boolean doesBounce() {
            return false;
        }

        @Override
        @SuppressWarnings("removal")
        default void setBounce(boolean bounce) {}
    }

    public interface KCloudPotionData extends AreaEffectCloud {
        @Override
        @SuppressWarnings("removal")
        default PotionData getBasePotionData() {
            return potionData(getBasePotionType());
        }

        @Override
        @SuppressWarnings("removal")
        default void setBasePotionData(PotionData data) {
            setBasePotionType(potionType(data));
        }
    }

    public interface KArrowPotionData extends Arrow {
        @Override
        @SuppressWarnings("removal")
        default PotionData getBasePotionData() {
            return potionData(getBasePotionType());
        }

        @Override
        @SuppressWarnings("removal")
        default void setBasePotionData(PotionData data) {
            setBasePotionType(potionType(data));
        }
    }

    /** A boat's wood from its entity type ({@code oak_boat}, {@code bamboo_chest_raft}, ...): changing it needs a new entity, as on Paper. */
    public interface KBoatType extends org.bukkit.entity.Boat {
        private String wood() {
            String n = getType().name();
            for (String suffix : new String[] {"_CHEST_BOAT", "_CHEST_RAFT", "_BOAT", "_RAFT"}) {
                if (n.endsWith(suffix)) {
                    return n.substring(0, n.length() - suffix.length());
                }
            }
            return n;
        }

        @Override
        @SuppressWarnings("removal")
        default org.bukkit.entity.Boat.Type getBoatType() {
            try {
                return org.bukkit.entity.Boat.Type.valueOf(wood());
            } catch (IllegalArgumentException e) {
                throw new EnumConstantNotPresentException(org.bukkit.entity.Boat.Type.class, wood());
            }
        }

        @Override
        @SuppressWarnings("removal")
        default void setBoatType(org.bukkit.entity.Boat.Type type) {
            throw new UnsupportedOperationException("Not supported - you must spawn a new entity to change boat type.");
        }

        @Override
        @SuppressWarnings({"removal", "deprecation"})
        default org.bukkit.TreeSpecies getWoodType() {
            return switch (wood()) {
                case "SPRUCE" -> org.bukkit.TreeSpecies.REDWOOD;
                case "BIRCH" -> org.bukkit.TreeSpecies.BIRCH;
                case "JUNGLE" -> org.bukkit.TreeSpecies.JUNGLE;
                case "ACACIA" -> org.bukkit.TreeSpecies.ACACIA;
                case "DARK_OAK" -> org.bukkit.TreeSpecies.DARK_OAK;
                default -> org.bukkit.TreeSpecies.GENERIC;
            };
        }

        @Override
        @SuppressWarnings({"removal", "deprecation"})
        default void setWoodType(org.bukkit.TreeSpecies species) {
            throw new UnsupportedOperationException("Not supported - you must spawn a new entity to change boat type.");
        }

        /** The item the boat drops: Vanilla names it as the entity type. */
        @Override
        default org.bukkit.Material getBoatMaterial() {
            NamespacedKey key = getType().getKey();
            org.bukkit.Material m = key == null ? null : org.bukkit.Material.matchMaterial(key.toString());
            return m != null ? m : org.bukkit.Material.OAK_BOAT;
        }
    }
}
