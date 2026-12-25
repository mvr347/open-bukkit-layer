// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.destroystokyo.paper.entity.villager.ReputationType;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;

/**
 * The entity kinds of mobs: breeding, taming, sitting, collars, leashes and buckets, then each
 * mob type's own data (variants, villager data, conversions, bee and fox data, ...), all
 * as Vanilla saves it.
 */
final class VEntityMobs {
    private VEntityMobs() {}

    static void register() {
        VEntityKinds.register(Breedable.class, KBreedable.class);
        VEntityKinds.register(Squid.class, KAgeableMob.class);
        VEntityKinds.register(Dolphin.class, KAgeableMob.class);
        VEntityKinds.register(Animals.class, KAnimals.class);
        VEntityKinds.register(Tameable.class, KTameable.class);
        VEntityKinds.register(
                Sittable.class, KSittable.class, EntityType.PANDA, EntityType.CAMEL, EntityType.CAMEL_HUSK);
        VEntityKinds.register(io.papermc.paper.entity.CollarColorable.class, KCollarColorable.class);
        VEntityKinds.register(io.papermc.paper.entity.Leashable.class, KLeashable.class);
        VEntityKinds.register(io.papermc.paper.entity.Bucketable.class, KBucketable.class);
        VEntityKinds.register(Mob.class, KMob.class);
        VEntityKinds.register(Wolf.class, KWolf.class);
        VEntityKinds.register(Cat.class, KCat.class);
        VEntityKinds.register(Chicken.class, KChicken.class);
        VEntityKinds.register(Cow.class, KCow.class);
        VEntityKinds.register(Pig.class, KPig.class);
        VEntityKinds.register(Frog.class, KFrog.class);
        VEntityKinds.register(ZombieNautilus.class, KZombieNautilus.class);
        VEntityKinds.register(Salmon.class, KSalmon.class);
        VEntityKinds.register(AbstractHorse.class, KAbstractHorse.class);
        VEntityKinds.register(Horse.class, KHorse.class);
        VEntityKinds.register(ChestedHorse.class, KChestedHorse.class);
        VEntityKinds.register(Llama.class, KLlama.class);
        VEntityKinds.register(SkeletonHorse.class, KSkeletonHorse.class);
        VEntityKinds.register(Villager.class, KVillager.class);
        VEntityKinds.register(WanderingTrader.class, KWanderingTrader.class);
        VEntityKinds.register(Zombie.class, KZombie.class);
        VEntityKinds.register(ZombieVillager.class, KZombieVillager.class);
        VEntityKinds.register(PigZombie.class, KPigZombie.class);
        VEntityKinds.register(AbstractSkeleton.class, KAbstractSkeleton.class);
        VEntityKinds.register(Skeleton.class, KSkeleton.class);
        VEntityKinds.register(Sheep.class, KSheep.class);
        VEntityKinds.register(Bogged.class, KBogged.class);
        VEntityKinds.register(Fox.class, VEntityAnimals.KFox.class);
        VEntityKinds.register(Bee.class, VEntityAnimals.KBee.class);
        VEntityKinds.register(Panda.class, VEntityAnimals.KPanda.class);
        VEntityKinds.register(Rabbit.class, VEntityAnimals.KRabbit.class);
        VEntityKinds.register(Parrot.class, VEntityAnimals.KParrot.class);
        VEntityKinds.register(Axolotl.class, VEntityAnimals.KAxolotl.class);
        VEntityKinds.register(Goat.class, VEntityAnimals.KGoat.class);
        VEntityKinds.register(Turtle.class, VEntityAnimals.KTurtle.class);
        VEntityKinds.register(Dolphin.class, VEntityAnimals.KDolphin.class);
        VEntityKinds.register(PufferFish.class, VEntityAnimals.KPufferFish.class);
        VEntityKinds.register(TropicalFish.class, VEntityAnimals.KTropicalFish.class);
        VEntityKinds.register(MushroomCow.class, VEntityAnimals.KMushroomCow.class);
        VEntityKinds.register(IronGolem.class, VEntityMonsters.KIronGolem.class);
        VEntityKinds.register(Snowman.class, VEntityMonsters.KSnowman.class);
        VEntityKinds.register(Enderman.class, VEntityMonsters.KEnderman.class);
        VEntityKinds.register(Endermite.class, VEntityMonsters.KEndermite.class);
        VEntityKinds.register(Phantom.class, VEntityMonsters.KPhantom.class);
        VEntityKinds.register(PiglinAbstract.class, VEntityMonsters.KPiglinAbstract.class);
        VEntityKinds.register(org.bukkit.entity.Camel.class, KCamelSitting.class);
        VEntityKinds.register(Zoglin.class, VEntityMonsters.KZoglin.class);
        VEntityKinds.register(Piglin.class, VEntityMonsters.KPiglin.class);
        VEntityKinds.register(Piglin.class, VEntityMonsters.KCarrier.class);
        VEntityKinds.register(Pillager.class, VEntityMonsters.KCarrier.class);
        VEntityKinds.register(Hoglin.class, VEntityMonsters.KHoglin.class);
        VEntityKinds.register(Raider.class, VEntityMonsters.KRaider.class);
        VEntityKinds.register(Vindicator.class, VEntityMonsters.KVindicator.class);
        VEntityKinds.register(Ravager.class, VEntityMonsters.KRavager.class);
        VEntityKinds.register(Shulker.class, VEntityMonsters.KShulker.class);
        VEntityKinds.register(Vex.class, VEntityMonsters.KVex.class);
        VEntityKinds.register(GlowSquid.class, VEntityMonsters.KGlowSquid.class);
        VEntityKinds.register(Bat.class, VEntityMonsters.KBat.class);
        VEntityKinds.register(Wither.class, VEntityMonsters.KWither.class);
        VEntityKinds.register(Ghast.class, VEntityMonsters.KGhast.class);
        VEntityKinds.register(Allay.class, VEntityMonsters.KAllay.class);
        VEntityKinds.register(Armadillo.class, VEntityMonsters.KArmadillo.class);
        VEntityKinds.register(Creaking.class, VEntityMonsters.KCreaking.class);
        VEntityKinds.register(Ocelot.class, VEntityMonsters.KOcelot.class);
    }

    // ----- Shared helpers

    static DyeColor dye(Object v, DyeColor fallback) {
        if (v instanceof Number n && n.intValue() >= 0 && n.intValue() < DyeColor.values().length) {
            return DyeColor.values()[n.intValue()];
        }
        return fallback;
    }

    static <E extends Enum<E>> E byId(E[] all, Object v, E fallback) {
        return v instanceof Number n && n.intValue() >= 0 && n.intValue() < all.length ? all[n.intValue()] : fallback;
    }

    /** A registry value stored under a key (Vanilla's {@code variant}, {@code sound_variant}). */
    static <T extends Keyed> T variant(Entity e, String key, RegistryKey<T> registry) {
        return VEntityKinds.registry(registry, nbt(e).get(key));
    }

    /**
     * {@link #variant(Entity, String, RegistryKey)}, or the entry Vanilla gives the entity without
     * one in its data ({@code fallback}): the API promises a variant.
     */
    static <T extends Keyed> T variant(Entity e, String key, RegistryKey<T> registry, String fallback) {
        T v = variant(e, key, registry);
        return v != null ? v : VEntityKinds.registry(registry, fallback);
    }

    /** The sound variants' entries as the server loaded them, by registry and entry. */
    private static final Map<String, com.google.gson.JsonObject> SOUND_SETS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A sound of the sound variant of a pig, cow, chicken, cat or wolf ({@code field}, e.g.
     * {@code death_sound}): from the adult or baby set of its registry entry (a cow's entry is
     * one set); null for other entities or without the data.
     */
    static Sound variantSound(Entity e, String field) {
        RegistryKey<?> registry = switch (e) {
            case Pig ignored -> RegistryKey.PIG_SOUND_VARIANT;
            case Cow ignored -> RegistryKey.COW_SOUND_VARIANT;
            case Chicken ignored -> RegistryKey.CHICKEN_SOUND_VARIANT;
            case Cat ignored -> RegistryKey.CAT_SOUND_VARIANT;
            case Wolf ignored -> RegistryKey.WOLF_SOUND_VARIANT;
            default -> null;
        };
        if (registry == null || !(nbt(e).get("sound_variant") instanceof String entry)) {
            return null;
        }
        String name = registry.key().asString();
        com.google.gson.JsonObject set =
                SOUND_SETS.computeIfAbsent(name + " " + entry, k -> VWorld.registryEntry(name, entry));
        boolean baby = e instanceof Ageable a && !a.isAdult();
        com.google.gson.JsonObject sounds =
                set.get(baby ? "baby_sounds" : "adult_sounds") instanceof com.google.gson.JsonObject o ? o : set;
        if (!(sounds.get(field) instanceof com.google.gson.JsonPrimitive p)) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(p.getAsString());
        return key == null
                ? null
                : io.papermc.paper.registry.RegistryAccess.registryAccess()
                        .getRegistry(RegistryKey.SOUND_EVENT)
                        .get(key);
    }

    static void putVariant(Entity e, String key, Keyed value) {
        merge(e, key, VEntityKinds.key(VEntityKinds.notNull(value, "Variant")));
    }

    static void setPos(Entity e, String key, Location at) {
        if (at == null) {
            VEntityKinds.clear(e, key);
            return;
        }
        VEntityKinds.sameWorld(e, at);
        merge(e, key, VEntityKinds.posNbt(at));
    }

    static Map<?, ?> villagerData(Entity e) {
        return nbt(e).get("VillagerData") instanceof Map<?, ?> m ? m : Map.of();
    }

    static void setVillagerData(Entity e, String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        merge(e, "VillagerData", m);
    }

    static Villager.Profession profession(Entity e) {
        Villager.Profession p = VEntityKinds.registry(
                RegistryKey.VILLAGER_PROFESSION, villagerData(e).get("profession"));
        return p == null ? VEntityKinds.registry(RegistryKey.VILLAGER_PROFESSION, "minecraft:none") : p;
    }

    static Villager.Type villagerType(Entity e) {
        Villager.Type t =
                VEntityKinds.registry(RegistryKey.VILLAGER_TYPE, villagerData(e).get("type"));
        return t == null ? VEntityKinds.registry(RegistryKey.VILLAGER_TYPE, "minecraft:plains") : t;
    }

    static AttributeInstance attribute(LivingEntity e, Attribute a) {
        AttributeInstance i = VEntity.attributeQuiet(e, a);
        if (i == null) {
            throw new UnsupportedOperationException("The entity has no attribute " + a.getKey());
        }
        return i;
    }

    // ----- Breeding, taming, sitting, collars, leashes, buckets

    public interface KBreedable extends Breedable, KAgeableMob {
        @Override
        default boolean getAgeLock() {
            return KAgeableMob.super.getAgeLock();
        }

        @Override
        default void setAgeLock(boolean lock) {
            KAgeableMob.super.setAgeLock(lock);
        }

        @Override
        default boolean canBreed() {
            return KAgeableMob.super.canBreed();
        }

        @Override
        default void setBreed(boolean breed) {
            KAgeableMob.super.setBreed(breed);
        }
    }

    /**
     * Vanilla's {@code AgeableMob} as Paper's {@code CraftAgeable} serves it: the lock is its {@code AgeLocked},
     * breeding needs an age of 0 (animals, squids, dolphins).
     */
    public interface KAgeableMob extends Ageable {
        @Override
        default boolean getAgeLock() {
            return bool(this, "AgeLocked");
        }

        @Override
        default void setAgeLock(boolean lock) {
            merge(this, "AgeLocked", b(lock));
        }

        @Override
        default boolean canBreed() {
            return getAge() == 0;
        }

        @Override
        default void setBreed(boolean breed) {
            if (breed) {
                merge(this, "Age", 0);
            } else if (isAdult()) {
                merge(this, "Age", 6000);
            }
        }
    }

    public interface KAnimals extends Animals {
        @Override
        default UUID getBreedCause() {
            return VEntityKinds.uuid(nbt(this).get("LoveCause"));
        }

        @Override
        default void setBreedCause(UUID cause) {
            if (cause == null) {
                VEntityKinds.clear(this, "LoveCause");
                return;
            }
            merge(this, "LoveCause", VEntityKinds.uuidNbt(cause));
        }

        @Override
        default boolean isLoveMode() {
            return getLoveModeTicks() > 0;
        }

        @Override
        default int getLoveModeTicks() {
            return integer(this, "InLove", 0);
        }

        @Override
        default void setLoveModeTicks(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("Love mode ticks must not be negative");
            }
            merge(this, "InLove", ticks);
        }
    }

    public interface KTameable extends Tameable {
        @Override
        default void setOwner(AnimalTamer owner) {
            // A horse is tame by a flag of its own, the others by their owner.
            boolean horse = this instanceof AbstractHorse;
            if (owner == null) {
                VEntityKinds.clear(this, "Owner");
                if (horse) {
                    merge(this, "Tame", b(false));
                }
                return;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("Owner", VEntityKinds.uuidNbt(owner.getUniqueId()));
            if (horse) {
                m.put("Tame", b(true));
            }
            merge(this, m);
        }
    }

    public interface KSittable extends Sittable {
        @Override
        default boolean isSitting() {
            return VEntityTraits.sitting(this, () -> bool(this, "Sitting"));
        }

        @Override
        default void setSitting(boolean sitting) {
            VEntityTraits.setSitting(this, sitting, () -> merge(this, "Sitting", b(sitting)));
        }
    }

    /** Camels save their sitting as the sign of the tick they last sat down or stood up. */
    public interface KCamelSitting extends org.bukkit.entity.Camel {
        @Override
        default boolean isSitting() {
            return VEntityTraits.sitting(this, () -> VEntityKinds.longOf(this, "LastPoseTick", 0) < 0);
        }

        @Override
        default void setSitting(boolean sitting) {
            VEntityTraits.setSitting(this, sitting, () -> {
                if (sitting == isSitting()) {
                    return;
                }
                long now = VEntityKinds.detached(this) != null
                        ? 1
                        : Math.max(1, getWorld().getGameTime());
                merge(this, "LastPoseTick", sitting ? -now : now);
            });
        }
    }

    public interface KCollarColorable extends io.papermc.paper.entity.CollarColorable {
        @Override
        default DyeColor getCollarColor() {
            return dye(nbt(this).get("CollarColor"), DyeColor.RED);
        }

        @Override
        default void setCollarColor(DyeColor color) {
            merge(this, "CollarColor", (byte)
                    VEntityKinds.notNull(color, "Color").ordinal());
        }
    }

    public interface KLeashable extends io.papermc.paper.entity.Leashable {
        @Override
        default boolean setLeashHolder(Entity holder) {
            return VEntity.leash(this, holder);
        }

        @Override
        default boolean isLeashed() {
            return nbt(this).get("leash") != null;
        }

        @Override
        default Entity getLeashHolder() {
            Object leash = nbt(this).get("leash");
            if (leash == null) {
                throw VEntity.answer("Entity not leashed");
            }
            if (VEntityKinds.uuid(leash) != null) {
                return VEntityKinds.entity(VEntityKinds.uuid(leash));
            }
            Location knot = VEntityKinds.pos(this, leash);
            if (knot != null) {
                var box = org.bukkit.util.BoundingBox.of(knot.add(0.5, 0.5, 0.5), 0.5, 0.5, 0.5);
                for (Entity e : ((VWorld) getWorld()).entitiesIn(box, null)) {
                    if (e.getType() == EntityType.LEASH_KNOT) {
                        return e;
                    }
                }
            }
            return null;
        }
    }

    public interface KBucketable extends io.papermc.paper.entity.Bucketable {
        @Override
        default boolean isFromBucket() {
            return bool(this, "FromBucket");
        }

        @Override
        default void setFromBucket(boolean fromBucket) {
            merge(this, "FromBucket", b(fromBucket));
        }

        @Override
        default ItemStack getBaseBucketItem() {
            Material m = Material.matchMaterial(getType().getKey().getKey() + "_bucket");
            return m == null ? ItemStack.empty() : ItemStack.of(m);
        }
    }

    public interface KMob extends Mob {
        @Override
        default boolean isLeftHanded() {
            return bool(this, "LeftHanded");
        }

        @Override
        default void setLeftHanded(boolean left) {
            merge(this, "LeftHanded", b(left));
        }

        @Override
        default com.destroystokyo.paper.entity.Pathfinder getPathfinder() {
            return new VPathfinder(this);
        }

        @Override
        default void lookAt(org.bukkit.Location at) {
            lookAt(at.getX(), at.getY(), at.getZ());
        }

        @Override
        default void lookAt(org.bukkit.Location at, float yawSpeed, float pitchMax) {
            lookAt(at.getX(), at.getY(), at.getZ(), yawSpeed, pitchMax);
        }

        @Override
        default void lookAt(org.bukkit.entity.Entity at) {
            lookAt(at, -1, -1);
        }

        @Override
        default void lookAt(org.bukkit.entity.Entity at, float yawSpeed, float pitchMax) {
            org.bukkit.Location l =
                    at instanceof org.bukkit.entity.LivingEntity e ? e.getEyeLocation() : at.getLocation();
            lookAt(l.getX(), l.getY(), l.getZ(), yawSpeed, pitchMax);
        }

        @Override
        default void lookAt(double x, double y, double z) {
            lookAt(x, y, z, -1, -1);
        }

        @Override
        default void lookAt(double x, double y, double z, float yawSpeed, float pitchMax) {
            VPathfinder.lookAt(this, x, y, z, yawSpeed, pitchMax);
        }
    }

    // ----- Variants

    public interface KWolf extends Wolf {
        @Override
        default Wolf.Variant getVariant() {
            return variant(this, "variant", RegistryKey.WOLF_VARIANT, "minecraft:pale");
        }

        @Override
        default void setVariant(Wolf.Variant v) {
            putVariant(this, "variant", v);
        }

        @Override
        default Wolf.SoundVariant getSoundVariant() {
            return variant(this, "sound_variant", RegistryKey.WOLF_SOUND_VARIANT, "minecraft:classic");
        }

        @Override
        default void setSoundVariant(Wolf.SoundVariant v) {
            putVariant(this, "sound_variant", v);
        }
    }

    public interface KCat extends Cat {
        @Override
        default Cat.Type getCatType() {
            return variant(this, "variant", RegistryKey.CAT_VARIANT, "minecraft:black");
        }

        @Override
        default void setCatType(Cat.Type v) {
            putVariant(this, "variant", v);
        }

        @Override
        default Cat.SoundVariant getSoundVariant() {
            return variant(this, "sound_variant", RegistryKey.CAT_SOUND_VARIANT, "minecraft:classic");
        }

        @Override
        default void setSoundVariant(Cat.SoundVariant v) {
            putVariant(this, "sound_variant", v);
        }
    }

    public interface KChicken extends Chicken {
        @Override
        default Chicken.Variant getVariant() {
            return variant(this, "variant", RegistryKey.CHICKEN_VARIANT);
        }

        @Override
        default void setVariant(Chicken.Variant v) {
            putVariant(this, "variant", v);
        }

        @Override
        default Chicken.SoundVariant getSoundVariant() {
            return variant(this, "sound_variant", RegistryKey.CHICKEN_SOUND_VARIANT);
        }

        @Override
        default void setSoundVariant(Chicken.SoundVariant v) {
            putVariant(this, "sound_variant", v);
        }

        @Override
        default boolean isChickenJockey() {
            return bool(this, "IsChickenJockey");
        }

        @Override
        default void setIsChickenJockey(boolean jockey) {
            merge(this, "IsChickenJockey", b(jockey));
        }

        @Override
        default int getEggLayTime() {
            return integer(this, "EggLayTime", 0);
        }

        @Override
        default void setEggLayTime(int ticks) {
            merge(this, "EggLayTime", ticks);
        }
    }

    public interface KCow extends Cow {
        @Override
        default Cow.Variant getVariant() {
            return variant(this, "variant", RegistryKey.COW_VARIANT);
        }

        @Override
        default void setVariant(Cow.Variant v) {
            putVariant(this, "variant", v);
        }

        @Override
        default Cow.SoundVariant getSoundVariant() {
            return variant(this, "sound_variant", RegistryKey.COW_SOUND_VARIANT);
        }

        @Override
        default void setSoundVariant(Cow.SoundVariant v) {
            putVariant(this, "sound_variant", v);
        }
    }

    public interface KPig extends Pig {
        @Override
        default Pig.Variant getVariant() {
            return variant(this, "variant", RegistryKey.PIG_VARIANT);
        }

        @Override
        default void setVariant(Pig.Variant v) {
            putVariant(this, "variant", v);
        }

        @Override
        default Pig.SoundVariant getSoundVariant() {
            return variant(this, "sound_variant", RegistryKey.PIG_SOUND_VARIANT);
        }

        @Override
        default void setSoundVariant(Pig.SoundVariant v) {
            putVariant(this, "sound_variant", v);
        }
    }

    public interface KFrog extends Frog {
        @Override
        default Frog.Variant getVariant() {
            return variant(this, "variant", RegistryKey.FROG_VARIANT, "minecraft:temperate");
        }

        @Override
        default void setVariant(Frog.Variant v) {
            putVariant(this, "variant", v);
        }
    }

    public interface KZombieNautilus extends ZombieNautilus {
        @Override
        default ZombieNautilus.Variant getVariant() {
            return variant(this, "variant", RegistryKey.ZOMBIE_NAUTILUS_VARIANT);
        }

        @Override
        default void setVariant(ZombieNautilus.Variant v) {
            putVariant(this, "variant", v);
        }
    }

    public interface KSalmon extends Salmon {
        @Override
        default Salmon.Variant getVariant() {
            Salmon.Variant v =
                    VEntityKinds.named(Salmon.Variant.class, nbt(this).get("type"));
            return v == null ? Salmon.Variant.MEDIUM : v;
        }

        @Override
        default void setVariant(Salmon.Variant v) {
            merge(this, "type", VEntityKinds.name(VEntityKinds.notNull(v, "Variant")));
        }
    }

    // ----- Horses

    public interface KAbstractHorse extends AbstractHorse {
        @Override
        default Horse.Variant getVariant() {
            return switch (getType()) {
                case DONKEY -> Horse.Variant.DONKEY;
                case MULE -> Horse.Variant.MULE;
                case ZOMBIE_HORSE -> Horse.Variant.UNDEAD_HORSE;
                case SKELETON_HORSE -> Horse.Variant.SKELETON_HORSE;
                case LLAMA, TRADER_LLAMA -> Horse.Variant.LLAMA;
                case CAMEL, CAMEL_HUSK -> Horse.Variant.CAMEL;
                default -> Horse.Variant.HORSE;
            };
        }

        @Override
        default int getDomestication() {
            return integer(this, "Temper", 0);
        }

        @Override
        default void setDomestication(int temper) {
            if (temper < 0 || temper > getMaxDomestication()) {
                throw new IllegalArgumentException("Domestication must be between 0 and " + getMaxDomestication());
            }
            merge(this, "Temper", temper);
        }

        @Override
        default double getJumpStrength() {
            return attribute(this, Attribute.JUMP_STRENGTH).getBaseValue();
        }

        @Override
        default void setJumpStrength(double strength) {
            if (strength < 0) {
                throw new IllegalArgumentException("Jump strength must not be negative");
            }
            attribute(this, Attribute.JUMP_STRENGTH).setBaseValue(strength);
        }

        @Override
        default boolean isEatingHaystack() {
            return bool(this, "EatingHaystack");
        }

        @Override
        default void setEatingHaystack(boolean eating) {
            merge(this, "EatingHaystack", b(eating));
        }
    }

    public interface KHorse extends Horse {
        @Override
        default Horse.Color getColor() {
            return byId(Horse.Color.values(), integer(this, "Variant", 0) & 0xff, Horse.Color.WHITE);
        }

        @Override
        default void setColor(Horse.Color color) {
            int v = integer(this, "Variant", 0);
            merge(
                    this,
                    "Variant",
                    v & ~0xff | VEntityKinds.notNull(color, "Color").ordinal());
        }

        @Override
        default Horse.Style getStyle() {
            return byId(Horse.Style.values(), integer(this, "Variant", 0) >> 8 & 0xff, Horse.Style.NONE);
        }

        @Override
        default void setStyle(Horse.Style style) {
            int v = integer(this, "Variant", 0);
            merge(
                    this,
                    "Variant",
                    v & 0xff | VEntityKinds.notNull(style, "Style").ordinal() << 8);
        }

        /** A horse never carries a chest (Paper: false). */
        @Override
        default boolean isCarryingChest() {
            return false;
        }

        /** As on Paper: only donkeys, mules and llamas carry chests. */
        @Override
        default void setCarryingChest(boolean chest) {
            throw new UnsupportedOperationException("Not supported.");
        }
    }

    public interface KChestedHorse extends ChestedHorse {
        @Override
        default boolean isCarryingChest() {
            return bool(this, "ChestedHorse");
        }

        @Override
        default void setCarryingChest(boolean chest) {
            merge(this, "ChestedHorse", b(chest));
        }
    }

    public interface KLlama extends Llama {
        @Override
        default Llama.Color getColor() {
            return byId(Llama.Color.values(), nbt(this).get("Variant"), Llama.Color.CREAMY);
        }

        @Override
        default void setColor(Llama.Color color) {
            merge(this, "Variant", VEntityKinds.notNull(color, "Color").ordinal());
        }

        @Override
        default int getStrength() {
            return integer(this, "Strength", 1);
        }

        @Override
        default void setStrength(int strength) {
            if (strength < 1 || strength > 5) {
                throw new IllegalArgumentException("Strength must be between 1 and 5");
            }
            merge(this, "Strength", strength);
        }
    }

    public interface KSkeletonHorse extends SkeletonHorse {
        @Override
        default boolean isTrapped() {
            return bool(this, "SkeletonTrap");
        }

        @Override
        default void setTrapped(boolean trapped) {
            merge(this, "SkeletonTrap", b(trapped));
        }

        @Override
        default int getTrapTime() {
            return integer(this, "SkeletonTrapTime", 0);
        }

        @Override
        default void setTrapTime(int ticks) {
            merge(this, "SkeletonTrapTime", ticks);
        }
    }

    // ----- Villagers and wandering traders

    /** Vanilla's gossip type names, by Paper's reputation type. */
    static String gossip(ReputationType type) {
        return type.name().toLowerCase(Locale.ROOT);
    }

    static Map<UUID, Reputation> reputations(Entity e) {
        Map<UUID, Map<ReputationType, Integer>> by = new LinkedHashMap<>();
        if (nbt(e).get("Gossips") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> g
                        && VEntityKinds.uuid(g.get("Target")) != null
                        && g.get("Value") instanceof Number v) {
                    ReputationType t = VEntityKinds.named(ReputationType.class, g.get("Type"));
                    if (t != null) {
                        by.computeIfAbsent(VEntityKinds.uuid(g.get("Target")), k -> new EnumMap<>(ReputationType.class))
                                .merge(t, v.intValue(), Integer::sum);
                    }
                }
            }
        }
        Map<UUID, Reputation> out = new LinkedHashMap<>();
        by.forEach((id, values) -> out.put(id, new Reputation(values)));
        return out;
    }

    static void setReputations(Entity e, Map<UUID, Reputation> reputations) {
        List<Object> gossips = new ArrayList<>();
        reputations.forEach((id, rep) -> {
            for (ReputationType t : ReputationType.values()) {
                if (rep.hasReputationSet(t) && rep.getReputation(t) != 0) {
                    Map<String, Object> g = new LinkedHashMap<>();
                    g.put("Type", gossip(t));
                    g.put("Target", VEntityKinds.uuidNbt(id));
                    g.put("Value", rep.getReputation(t));
                    gossips.add(g);
                }
            }
        });
        merge(e, "Gossips", gossips);
    }

    public interface KVillager extends Villager {
        @Override
        default Villager.Profession getProfession() {
            return profession(this);
        }

        @Override
        default void setProfession(Villager.Profession profession) {
            setVillagerData(this, "profession", VEntityKinds.key(VEntityKinds.notNull(profession, "Profession")));
        }

        @Override
        default Villager.Type getVillagerType() {
            return villagerType(this);
        }

        @Override
        default void setVillagerType(Villager.Type type) {
            setVillagerData(this, "type", VEntityKinds.key(VEntityKinds.notNull(type, "Type")));
        }

        @Override
        default int getVillagerLevel() {
            return villagerData(this).get("level") instanceof Number n ? n.intValue() : 1;
        }

        @Override
        default void setVillagerLevel(int level) {
            if (level < 1 || level > 5) {
                throw new IllegalArgumentException("Level must be between 1 and 5");
            }
            setVillagerData(this, "level", level);
        }

        @Override
        default int getVillagerExperience() {
            return integer(this, "Xp", 0);
        }

        @Override
        default void setVillagerExperience(int xp) {
            if (xp < 0) {
                throw new IllegalArgumentException("Experience must not be negative");
            }
            merge(this, "Xp", xp);
        }

        @Override
        default int getRestocksToday() {
            return integer(this, "RestocksToday", 0);
        }

        @Override
        default void setRestocksToday(int restocks) {
            merge(this, "RestocksToday", restocks);
        }

        @Override
        default Reputation getReputation(UUID id) {
            Reputation r = reputations(this).get(VEntityKinds.notNull(id, "UUID"));
            return r == null ? new Reputation() : r;
        }

        @Override
        default Map<UUID, Reputation> getReputations() {
            return reputations(this);
        }

        @Override
        default void setReputation(UUID id, Reputation reputation) {
            Map<UUID, Reputation> all = reputations(this);
            all.put(VEntityKinds.notNull(id, "UUID"), VEntityKinds.notNull(reputation, "Reputation"));
            VEntityMobs.setReputations(this, all);
        }

        @Override
        default void setReputations(Map<UUID, Reputation> reputations) {
            Map<UUID, Reputation> all = reputations(this);
            all.putAll(reputations);
            VEntityMobs.setReputations(this, all);
        }

        @Override
        default void clearReputations() {
            merge(this, "Gossips", List.of());
        }
    }

    public interface KWanderingTrader extends WanderingTrader {
        @Override
        default int getDespawnDelay() {
            return integer(this, "DespawnDelay", 0);
        }

        @Override
        default void setDespawnDelay(int ticks) {
            merge(this, "DespawnDelay", ticks);
        }

        @Override
        default Location getWanderingTowards() {
            return VEntityKinds.pos(this, nbt(this).get("wander_target"));
        }

        @Override
        default void setWanderingTowards(Location at) {
            setPos(this, "wander_target", at);
        }
    }

    // ----- Zombies and skeletons

    public interface KZombie extends Zombie {
        @Override
        default boolean canBreakDoors() {
            return bool(this, "CanBreakDoors");
        }

        @Override
        default void setCanBreakDoors(boolean flag) {
            merge(this, "CanBreakDoors", b(flag));
        }

        @Override
        default boolean isConverting() {
            return integer(this, "DrownedConversionTime", -1) > -1;
        }

        @Override
        default int getConversionTime() {
            if (!isConverting()) {
                throw VEntity.answer("The entity is not converting");
            }
            return integer(this, "DrownedConversionTime", -1);
        }

        @Override
        default void setConversionTime(int ticks) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("DrownedConversionTime", ticks < 0 ? -1 : ticks);
            if (ticks < 0) {
                m.put("InWaterTime", 0);
            }
            merge(this, m);
        }

        @Override
        default boolean isDrowning() {
            return isConverting();
        }

        @Override
        default void startDrowning(int ticks) {
            setConversionTime(ticks);
        }

        @Override
        default void stopDrowning() {
            setConversionTime(-1);
        }
    }

    public interface KZombieVillager extends ZombieVillager, KZombie {
        @Override
        default Villager.Profession getVillagerProfession() {
            return profession(this);
        }

        @Override
        default void setVillagerProfession(Villager.Profession profession) {
            setVillagerData(this, "profession", VEntityKinds.key(VEntityKinds.notNull(profession, "Profession")));
        }

        @Override
        default Villager.Type getVillagerType() {
            return villagerType(this);
        }

        @Override
        default void setVillagerType(Villager.Type type) {
            setVillagerData(this, "type", VEntityKinds.key(VEntityKinds.notNull(type, "Type")));
        }

        @Override
        default boolean isConverting() {
            return integer(this, "ConversionTime", -1) > -1;
        }

        @Override
        default int getConversionTime() {
            if (!isConverting()) {
                throw VEntity.answer("The entity is not converting");
            }
            return integer(this, "ConversionTime", -1);
        }

        @Override
        default void setConversionTime(int ticks) {
            setConversionTime(ticks, true);
        }

        /** Starts the cure as a golden apple does, by no player; below 0 it stops. */
        @Override
        default void setConversionTime(int ticks, boolean broadcastEntityEffect) {
            boolean live = VEntityKinds.live(this, VEntityMobState.DETAILS);
            if (live && (broadcastEntityEffect || ticks < 0)) {
                VEntityMobState.set(
                        this, VEntityMobState.VILLAGER_CURE_TICKS, ticks, "ZombieVillager.setConversionTime");
                return;
            }
            if (live && getConversionPlayer() != null) {
                VEntityKinds.clear(this, "ConversionPlayer");
            }
            // the data merge starts it too, without the entity effect
            merge(this, "ConversionTime", ticks < 0 ? -1 : ticks);
        }

        @Override
        default OfflinePlayer getConversionPlayer() {
            UUID id = VEntityKinds.uuid(nbt(this).get("ConversionPlayer"));
            return id == null ? null : Bukkit.getOfflinePlayer(id);
        }

        @Override
        default void setConversionPlayer(OfflinePlayer player) {
            if (!isConverting()) {
                return;
            }
            if (player == null) {
                VEntityKinds.clear(this, "ConversionPlayer");
                return;
            }
            merge(this, "ConversionPlayer", VEntityKinds.uuidNbt(player.getUniqueId()));
        }
    }

    /** Zombified piglins do not convert (as on Paper, the conversion time is not supported). */
    public interface KPigZombie extends PigZombie, KZombie {
        @Override
        default boolean isConverting() {
            return false;
        }

        @Override
        default int getConversionTime() {
            throw new UnsupportedOperationException("Not supported by this entity.");
        }

        @Override
        default void setConversionTime(int ticks) {
            throw new UnsupportedOperationException("Not supported by this entity.");
        }
    }

    public interface KAbstractSkeleton extends AbstractSkeleton {
        @Override
        default Skeleton.SkeletonType getSkeletonType() {
            return switch (getType()) {
                case WITHER_SKELETON -> Skeleton.SkeletonType.WITHER;
                case STRAY -> Skeleton.SkeletonType.STRAY;
                case BOGGED -> Skeleton.SkeletonType.BOGGED;
                case PARCHED -> Skeleton.SkeletonType.PARCHED;
                default -> Skeleton.SkeletonType.NORMAL;
            };
        }
    }

    public interface KSkeleton extends Skeleton {
        @Override
        default boolean isConverting() {
            return integer(this, "StrayConversionTime", -1) > -1;
        }

        @Override
        default int getConversionTime() {
            if (!isConverting()) {
                throw VEntity.answer("The entity is not converting");
            }
            return integer(this, "StrayConversionTime", -1);
        }

        @Override
        default void setConversionTime(int ticks) {
            merge(this, "StrayConversionTime", ticks < 0 ? -1 : ticks);
        }
    }

    public interface KSheep extends Sheep {
        @Override
        default DyeColor getColor() {
            return dye(nbt(this).get("Color"), DyeColor.WHITE);
        }

        @Override
        default void setColor(DyeColor color) {
            merge(this, "Color", (byte) VEntityKinds.notNull(color, "Color").ordinal());
        }

        @Override
        default boolean isSheared() {
            return bool(this, "Sheared");
        }

        @Override
        default void setSheared(boolean sheared) {
            merge(this, "Sheared", b(sheared));
        }
    }

    public interface KBogged extends Bogged {
        @Override
        default boolean isSheared() {
            return bool(this, "sheared");
        }

        @Override
        default void setSheared(boolean sheared) {
            merge(this, "sheared", b(sheared));
        }
    }
}
