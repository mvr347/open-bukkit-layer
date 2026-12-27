// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * What an entity outside the world ({@code createEntity}, {@link VWorldGaps.Unspawned}) has that
 * its spawn data does not say. On Paper it is a whole entity: its fields have what the type's
 * constructor gives them, and what a plugin sets stays when it is added. Here those values are
 * known by type, and what is set is kept and given to the server once the entity is in the world.
 */
final class DraftProps {
    private DraftProps() {}

    /** The spawn data that says what a new entity of the type at {@code at} has, where its API reads that from there. */
    static Map<String, Object> data(EntityType type, org.bukkit.Location at) {
        Map<String, Object> data = new LinkedHashMap<>();
        switch (type) {
            case CHICKEN, COW, PIG -> {
                data.put("variant", "minecraft:temperate");
                data.put("sound_variant", "minecraft:classic");
            }
            case FROG, ZOMBIE_NAUTILUS -> data.put("variant", "minecraft:temperate");
            case DOLPHIN -> {
                data.put("CanPickUpLoot", (byte) 1);
                data.put("Air", (short) 4800);
            }
            case FOX, PANDA, PIGLIN, PIGLIN_BRUTE, SULFUR_CUBE, VILLAGER -> data.put("CanPickUpLoot", (byte) 1);
            case ENDER_DRAGON -> data.put("DragonPhase", org.bukkit.entity.EnderDragon.Phase.HOVER.ordinal());
            case ARROW, SPECTRAL_ARROW, TRIDENT ->
                data.put("item", item(type.getKey().toString()));
            case EGG, ENDER_PEARL, EXPERIENCE_BOTTLE, ICE_BALL, LINGERING_POTION, SNOWBALL, SPLASH_POTION ->
                data.put("Item", item(type.getKey().toString()));
            case ITEM -> {
                data.put("Item", item("minecraft:stone"));
                data.put("PickupDelay", (short) 10);
            }
            case FALLING_BLOCK -> data.put("BlockState", new LinkedHashMap<>(Map.of("Name", "minecraft:air")));
            case ITEM_FRAME, GLOW_ITEM_FRAME -> {
                data.put("Facing", (byte) 1);
                data.put("Rotation", List.of(0f, -90f));
            }
            case AREA_EFFECT_CLOUD -> data.put("Duration", -1);
            case AXOLOTL -> data.put("Air", (short) 6000);
            case COPPER_GOLEM, ELDER_GUARDIAN -> data.put("PersistenceRequired", (byte) 1);
            case CREEPER -> {
                data.put("ExplosionRadius", (byte) 3);
                data.put("Fuse", (short) 30);
            }
            case PHANTOM -> data.put("size", 0);
            case BREEZE_WIND_CHARGE, DRAGON_FIREBALL, FIREBALL, SMALL_FIREBALL, WIND_CHARGE, WITHER_SKULL -> {
                Vector to = at.getDirection();
                data.put("Motion", List.of(to.getX(), to.getY(), to.getZ()));
            }
            default -> {}
        }
        Double health = EntityDefaults.base(type, "minecraft:max_health");
        if (health == null) return data;
        // Raising the maximum does not heal it, so its health is said from the start.
        data.put("Health", health.floatValue());
        if (type == EntityType.SLIME || type == EntityType.MAGMA_CUBE || type == EntityType.SULFUR_CUBE) {
            // Its size sets the maximum health when the server reads it; Paper's was never given one.
            Map<String, Object> base = new LinkedHashMap<>();
            base.put("id", "minecraft:max_health");
            base.put("base", health);
            data.put("attributes", List.of(base));
        }
        return data;
    }

    private static Map<String, Object> item(String id) {
        return new LinkedHashMap<>(Map.of("id", id, "count", 1));
    }

    /** The value of a property nothing was set for; {@code fallback} is what the asking method takes for a new entity. */
    static double fresh(Entity e, int prop, double fallback) {
        return switch (prop) {
            case SoulEntities.PROP_HEALTH, SoulEntities.PROP_MAX_HEALTH ->
                e instanceof LivingEntity ? attribute(e, Attribute.MAX_HEALTH, fallback) : fallback;
            case SoulEntities.PROP_WIDTH -> size(e, 2);
            case SoulEntities.PROP_HEIGHT -> size(e, 0);
            case VEntityTraits.DEFAULT_GRAVITY -> gravity(e);
            case VEntityTraits.HEAD_ROT_SPEED ->
                switch (e.getType()) {
                    case BREEZE -> 25;
                    case FROG -> 35;
                    default -> 10;
                };
            case VEntityTraits.MAX_HEAD_PITCH ->
                switch (e.getType()) {
                    case GUARDIAN, ELDER_GUARDIAN, SHULKER -> 180;
                    case SLIME, MAGMA_CUBE, SULFUR_CUBE -> 0;
                    case AXOLOTL, DOLPHIN -> 1;
                    default -> 40;
                };
            case VEntityTraits.NO_PHYSICS ->
                switch (e.getType()) {
                    case AREA_EFFECT_CLOUD,
                            BLOCK_DISPLAY,
                            ENDER_DRAGON,
                            INTERACTION,
                            ITEM_DISPLAY,
                            MARKER,
                            OMINOUS_ITEM_SPAWNER,
                            SHULKER_BULLET,
                            TEXT_DISPLAY -> 1;
                    default -> 0;
                };
            case VEntityBody.AIR_DRAG -> airDrag(e);
            case SoulEntities.PROP_FRICTION_STATE,
                    SoulEntities.PROP_BOAT_STATUS,
                    VEntityBody.DESPAWN_IN_PEACEFUL,
                    VEntityRound3.BEE_ROLLING_OVERRIDE,
                    VEntityRound3.SULFUR_CUBE_FUSE -> -1; // not set
            case SoulEntities.PROP_TAMED -> e instanceof org.bukkit.entity.Camel ? 1 : fallback;
            case VEntityMobState.FISH_MAX_SCHOOL_SIZE -> e.getType() == EntityType.SALMON ? 5 : 8;
            case VEntityMobState.LIGHTNING_LIFE -> 2;
            case VEntityBody.DESPAWNS_IN_PEACEFUL ->
                e instanceof org.bukkit.entity.Enemy
                                && !(e instanceof org.bukkit.entity.Piglin
                                        || e instanceof org.bukkit.entity.Shulker
                                        || e instanceof org.bukkit.entity.EnderDragon)
                        ? 1
                        : 0;
            case VEntityBody.BURNS_IN_DAY -> e.getType() == EntityType.HUSK ? 0 : 1;
            case VEntityRound3.CUBE_WANDER,
                    VEntityRound3.FALLING_BLOCK_AUTO_EXPIRE,
                    VEntityRound3.TRADER_DRINKS_MILK,
                    VEntityRound3.TRADER_DRINKS_POTION,
                    VEntityMobState.FISH_SCHOOL_SIZE,
                    VEntityMobState.LIGHTNING_FLASHES -> 1;
            default -> fallback;
        };
    }

    private static double attribute(Entity e, Attribute attribute, double fallback) {
        return EntityDefaults.base(e.getType(), attribute.getKey().toString()) == null
                ? fallback
                : ((VEntity) e).attribute(attribute)[1];
    }

    /** The type's height (0) or width (2), of a cube mob times its size, of a baby half. */
    private static double size(Entity e, int which) {
        float[] type = VEntityCore.dimensions(e.getType());
        if (type == null) return 0;
        if (e instanceof org.bukkit.entity.AbstractCubeMob cube) return type[which] * cube.getSize();
        if (e instanceof org.bukkit.entity.PufferFish fish) {
            return type[which] * (fish.getPuffState() == 0 ? 0.5 : fish.getPuffState() == 1 ? 0.7 : 1);
        }
        return e instanceof org.bukkit.entity.Ageable a && !a.isAdult() ? type[which] / 2 : type[which];
    }

    private static double gravity(Entity e) {
        if (e instanceof LivingEntity) return attribute(e, Attribute.GRAVITY, 0.08);
        if (e instanceof org.bukkit.entity.Vehicle) return 0.04;
        return switch (e.getType()) {
            case ITEM, FALLING_BLOCK, TNT, SHULKER_BULLET -> 0.04;
            case ARROW, SPECTRAL_ARROW, TRIDENT, SPLASH_POTION, LINGERING_POTION -> 0.05;
            case EGG, ENDER_PEARL, ICE_BALL, SNOWBALL, EXPERIENCE_ORB, FISHING_BOBBER -> 0.03;
            case EXPERIENCE_BOTTLE -> 0.07;
            case LLAMA_SPIT -> 0.06;
            default -> 0;
        };
    }

    private static double airDrag(Entity e) {
        if (e instanceof org.bukkit.entity.Boat) return 1;
        if (e instanceof org.bukkit.entity.Minecart) return 0.95F;
        return switch (e.getType()) {
            case ARROW,
                    SPECTRAL_ARROW,
                    TRIDENT,
                    SPLASH_POTION,
                    LINGERING_POTION,
                    EGG,
                    ENDER_PEARL,
                    ICE_BALL,
                    SNOWBALL,
                    EXPERIENCE_BOTTLE,
                    LLAMA_SPIT -> 0.99F;
            case BEE, PARROT -> 0.91F;
            default -> 0.98F;
        };
    }

    /** Vanilla's {@code getBaseExperienceReward} of a new mob: an animal's is drawn with every call. */
    static int experience(Entity e) {
        return switch (e.getType()) {
            case WITHER -> 50;
            case PIGLIN_BRUTE, RAVAGER -> 20;
            case BLAZE, BREEZE, ELDER_GUARDIAN, EVOKER, GUARDIAN -> 10;
            case ENDERMITE, VEX -> 3;
            case SLIME, MAGMA_CUBE, CREAKING, ENDER_DRAGON -> 0;
            case SULFUR_CUBE, SQUID, GLOW_SQUID ->
                1 + ThreadLocalRandom.current().nextInt(3);
            default -> {
                if (e instanceof org.bukkit.entity.Animals
                        || e instanceof org.bukkit.entity.WaterMob
                        || e instanceof org.bukkit.entity.Fish) {
                    yield 1 + ThreadLocalRandom.current().nextInt(3);
                }
                yield e instanceof org.bukkit.entity.Enemy ? 5 : 0;
            }
        };
    }

    // ----- Values that are no numbers, and the records they travel in

    /** A property as the server would report it: what was set, else what a new entity has. */
    static MemorySegment value(Entity e, VWorldGaps.Unspawned.State state, int prop) {
        Object set = state.afterSpawn.get(prop);
        if (set == null && prop == VEntityTraits.DRAGON_PODIUM) set = new Vector();
        return set == null || set instanceof Double ? Api.floatValue(state.property(e, prop, 0)) : record(set);
    }

    /** Keeps the value of a record a method built to set a property. */
    static void set(VWorldGaps.Unspawned.State state, int prop, MemorySegment value) {
        switch (value.get(JAVA_INT, SoulCore.Value.tag)) {
            case SoulCore.VALUE_TAG_NONE -> state.afterSpawn.put(prop, NONE);
            case SoulCore.VALUE_TAG_UUID ->
                state.afterSpawn.put(prop, Native.uuid(value.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE)));
            case SoulCore.VALUE_TAG_VEC3 ->
                state.afterSpawn.put(
                        prop,
                        new Vector(
                                value.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                                value.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y),
                                value.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z)));
            default -> state.setProperty(prop, Api.number(value));
        }
    }

    /** The value a plugin took away ({@code VALUE_TAG_NONE}). */
    private static final Object NONE = new Object();

    private static MemorySegment record(Object value) {
        if (value instanceof Vector v) {
            return VEntityGameActs.vec(v.toLocation(null));
        }
        if (value instanceof UUID id) {
            MemorySegment rec = VEntityGameActs.record(SoulCore.VALUE_TAG_UUID);
            MemorySegment.copy(Native.scratchKept().uuid(id), 0, rec, SoulCore.Value.uuid, SoulCore.Uuid.SIZE);
            return rec;
        }
        return VEntityGameActs.record(SoulCore.VALUE_TAG_NONE);
    }

    /** Gives the server what was set before {@code v} was added, before any player tracks it. */
    static void replay(VEntity v, VWorldGaps.Unspawned.State state, Map<String, Object> data) {
        int[] status = new int[1];
        if (v instanceof org.bukkit.entity.Wolf
                && Api.prop(v.getUniqueId(), SoulEntities.PROP_MAX_HEALTH, status) >= 0
                && status[0] == SoulCore.STATUS_OK) {
            // A wolf read from data gets the maximum health of a wild one, whatever it says.
            if (VEntity.savedAttribute(data, "minecraft:max_health") instanceof Map<?, ?> saved
                    && saved.get("base") instanceof Number max
                    && max.doubleValue() != v.getMaxHealth()) {
                v.setMaxHealth(max.doubleValue());
            }
        }
        // the Health of an item is no living entity's
        if (v instanceof LivingEntity
                && data.get("Health") instanceof Number health
                && health.floatValue() > v.getHealth()) {
            // read before its transient modifiers raised the maximum
            v.setProp(SoulEntities.PROP_HEALTH, Math.min(health.floatValue(), v.getMaxHealth()), "Entity health");
        }
        state.afterSpawn.forEach((prop, value) -> {
            if (value instanceof Double number) v.setProp(prop, number, "Entity property " + prop);
            else VEntityGameActs.set(v, prop, record(value), "Entity property " + prop);
        });
        LivingEntity target = target(state);
        if (target != null) v.setTarget(target);
    }

    // ----- The target of a mob

    /** The target set before the spawn, as Vanilla's {@code getTarget} gives it: none it cannot attack. */
    static LivingEntity target(VWorldGaps.Unspawned.State state) {
        LivingEntity target = state.target;
        if (target == null || !target.isValid()) return null;
        if (target instanceof HumanEntity h
                && (h.getGameMode() == GameMode.CREATIVE || h.getGameMode() == GameMode.SPECTATOR)) {
            return null;
        }
        return target;
    }
}
