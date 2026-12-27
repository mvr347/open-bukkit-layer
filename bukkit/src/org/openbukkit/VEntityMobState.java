// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Armadillo;
import org.bukkit.entity.Bat;
import org.bukkit.entity.Bee;
import org.bukkit.entity.Cat;
import org.bukkit.entity.CopperGolem;
import org.bukkit.entity.Creaking;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Dolphin;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Endermite;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Evoker;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Frog;
import org.bukkit.entity.Guardian;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Llama;
import org.bukkit.entity.Panda;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Player;
import org.bukkit.entity.PolarBear;
import org.bukkit.entity.Raider;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Sniffer;
import org.bukkit.entity.Spellcaster;
import org.bukkit.entity.Turtle;
import org.bukkit.entity.Witch;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * The states of single mob kinds of {@code soulshale.entities} 1.12 (#736): foxes, pandas, cats,
 * wolves, polar bears, llama caravans, witches, evokers, raiders, piglins, bees, dolphins,
 * turtles, bats, sniffers, frogs, creepers, guardians, withers, horses, copper golems, creakings
 * and armadillos. The server keeps each where Vanilla does and runs the game's own code for the
 * actions; a server without entities 1.12 answers them with an
 * {@link UnsupportedOperationException}.
 */
final class VEntityMobState {
    private VEntityMobState() {}

    static final int FOX_INTERESTED = 219;
    static final int FOX_LEAPING = 220;
    static final int FOX_FACEPLANTED = 221;
    static final int FOX_DEFENDING = 222;
    static final int PANDA_UNHAPPY_TICKS = 223;
    static final int PANDA_SNEEZE_TICKS = 224;
    static final int PANDA_EAT_TICKS = 225;
    static final int CAT_LYING = 226;
    static final int CAT_HEAD_UP = 227;
    static final int WOLF_INTERESTED = 228;
    static final int WOLF_WET = 229;
    static final int POLAR_BEAR_STANDING = 230;
    static final int LLAMA_CARAVAN_HEAD = 231;
    static final int LLAMA_CARAVAN_TAIL = 232;
    static final int WITCH_DRINKING = 233;
    static final int WITCH_POTION_TICKS = 234;
    static final int WOLOLO_TARGET = 235;
    static final int RAIDER_CELEBRATING = 236;
    static final int RAIDER_TICKS_OUTSIDE_RAID = 237;
    static final int CHARGING_CROSSBOW = 238;
    static final int BEE_ROLLING = 239;
    static final int BEE_TIME_SINCE_STING = 240;
    static final int DOLPHIN_TREASURE = 241;
    static final int TURTLE_GOING_HOME = 242;
    static final int TURTLE_LAYING_EGG = 243;
    static final int BAT_TARGET = 244;
    static final int SNIFFER_STATE = 245;
    static final int FROG_TONGUE_TARGET = 246;
    static final int CREEPER_SWELL = 247;
    static final int GUARDIAN_MOVING = 248;
    static final int GUARDIAN_BEAM_TARGET = 249;
    static final int WITHER_TARGET_CENTER = 250;
    static final int HORSE_EATING = 253;
    static final int HORSE_REARING = 254;
    static final int COPPER_GOLEM_STATE = 255;
    static final int CREAKING_ACTIVE = 256;
    static final int FISH_SCHOOL_LEADER = 257;
    static final int FISH_SCHOOL_SIZE = 258;
    static final int FISH_MAX_SCHOOL_SIZE = 259;
    static final int TRIDENT_LOYALTY = 260;
    static final int TRIDENT_GLINT = 261;
    static final int LIGHTNING_FLASHES = 262;
    static final int LIGHTNING_LIFE = 263;
    static final int LIGHTNING_VISUAL_ONLY = 264;
    static final int FIREWORK_ATTACHED = 265;
    static final int DRAGON_DEATH_TICKS = 266;
    static final int VEX_OWNER = 267;

    /** Since entities 1.29 ({@link VEntityKinds#live}). */
    static final int DETAILS = 29;

    static final int VEX_LIMITED_LIFE = 294;
    static final int VEX_LIFE_TICKS = 295;
    static final int VILLAGER_CURE_TICKS = 296;
    static final int BULLET_TARGET = 297;

    static final int ARMADILLO_ROLL_UP = 65;
    static final int ARMADILLO_ROLL_OUT = 66;
    static final int CREAKING_ACTIVATE = 67;
    static final int CREAKING_DEACTIVATE = 68;

    /** Whether the server has entities 1.12 (asked once). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 12).equals(MemorySegment.NULL);
    }

    static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (entities 1.12)");
        }
    }

    static void register() {
        VEntityKinds.register(Fox.class, KFox.class);
        VEntityKinds.register(Panda.class, KPanda.class);
        VEntityKinds.register(Cat.class, KCat.class);
        VEntityKinds.register(Wolf.class, KWolf.class);
        VEntityKinds.register(PolarBear.class, KPolarBear.class);
        VEntityKinds.register(Llama.class, KLlama.class);
        VEntityKinds.register(Witch.class, KWitch.class);
        VEntityKinds.register(Evoker.class, KEvoker.class);
        VEntityKinds.register(Raider.class, KRaider.class);
        VEntityKinds.register(Piglin.class, KPiglin.class);
        VEntityKinds.register(Bee.class, KBee.class);
        VEntityKinds.register(Dolphin.class, KDolphin.class);
        VEntityKinds.register(Turtle.class, KTurtle.class);
        VEntityKinds.register(Bat.class, KBat.class);
        VEntityKinds.register(Sniffer.class, KSniffer.class);
        VEntityKinds.register(Frog.class, KFrog.class);
        VEntityKinds.register(Creeper.class, KCreeper.class);
        VEntityKinds.register(Guardian.class, KGuardian.class);
        VEntityKinds.register(Wither.class, KWitherHeads.class);
        VEntityKinds.register(AbstractHorse.class, KHorse.class);
        VEntityKinds.register(CopperGolem.class, KCopperGolem.class);
        VEntityKinds.register(Creaking.class, KCreaking.class);
        VEntityKinds.register(Armadillo.class, KArmadillo.class);
        VEntityKinds.register(Enderman.class, KEnderman.class);
        VEntityKinds.register(Endermite.class, KEndermite.class);
        VEntityKinds.register(io.papermc.paper.entity.SchoolableFish.class, KSchoolableFish.class);
        VEntityKinds.register(org.bukkit.entity.Trident.class, KTrident.class);
        VEntityKinds.register(org.bukkit.entity.LightningStrike.class, KLightning.class);
        VEntityKinds.register(org.bukkit.entity.Firework.class, KFirework.class);
        VEntityKinds.register(org.bukkit.entity.EnderDragon.class, KDragon.class);
        VEntityKinds.register(org.bukkit.entity.Vex.class, KVexOwner.class);
        VEntityKinds.register(org.bukkit.entity.Tadpole.class, KTadpole.class);
        VEntityKinds.register(io.papermc.paper.entity.Bucketable.class, KBucketable.class);
        VEntityKinds.register(com.destroystokyo.paper.loottable.LootableEntityInventory.class, KLootableEntity.class);
        VEntityKinds.register(org.bukkit.entity.minecart.CommandMinecart.class, KCommandCart.class);
        VEntityKinds.register(org.bukkit.entity.AbstractSkeleton.class, KSkeletonType.class);
        VEntityKinds.register(AbstractHorse.class, KHorseVariant.class);
        VEntityKinds.register(org.bukkit.entity.AbstractArrow.class, KArrowShooter.class);
    }

    // ----- Reading and setting

    static int number(Entity e, int prop, String what) {
        need(what);
        return (int) Api.number(VEntityGameActs.value(e, prop, what));
    }

    static boolean flag(Entity e, int prop, String what) {
        return number(e, prop, what) != 0;
    }

    static void set(Entity e, int prop, double value, String what) {
        need(what);
        VEntityProps.set(e, prop, value, what);
    }

    static void set(Entity e, int prop, boolean value, String what) {
        set(e, prop, value ? 1 : 0, what);
    }

    static UUID uuid(Entity e, int prop, String what) {
        need(what);
        return VEntityTraits.uuid(e, prop, what);
    }

    static <T extends Entity> T entity(Entity e, int prop, Class<T> type, String what) {
        UUID id = uuid(e, prop, what);
        Entity found = id == null ? null : VEntityKinds.entity(id);
        return type.isInstance(found) ? type.cast(found) : null;
    }

    static void setEntity(Entity e, int prop, Entity target, String what) {
        need(what);
        if (target != null && !target.getWorld().equals(e.getWorld())) {
            throw new IllegalArgumentException(what + ": the entity must be in the same world");
        }
        UUID id = target == null ? null : target.getUniqueId();
        VEntityGameActs.set(e, prop, NativeProps.uuid(id), what);
    }

    static Location location(Entity e, int prop, String what) {
        need(what);
        return VEntityTraits.location(e, prop, what);
    }

    static void setLocation(Entity e, int prop, Location at, String what) {
        need(what);
        if (at != null) {
            VEntityGameActs.sameWorld(e, at, what + ": the location must be in the entity's world");
        }
        VEntityTraits.setLocation(e, prop, at == null ? null : at.getBlock().getLocation(), what);
    }

    static boolean act(Entity e, int action, UUID target, String what) {
        need(what);
        return VEntityTraits.actFlag(e, action, 0, target, null, what);
    }

    // ----- Kinds

    public interface KFox extends Fox {
        @Override
        default boolean isInterested() {
            return flag(this, FOX_INTERESTED, "Fox.isInterested");
        }

        @Override
        default void setInterested(boolean interested) {
            set(this, FOX_INTERESTED, interested, "Fox.setInterested");
        }

        @Override
        default boolean isLeaping() {
            return flag(this, FOX_LEAPING, "Fox.isLeaping");
        }

        @Override
        default void setLeaping(boolean leaping) {
            set(this, FOX_LEAPING, leaping, "Fox.setLeaping");
        }

        @Override
        default boolean isFaceplanted() {
            return flag(this, FOX_FACEPLANTED, "Fox.isFaceplanted");
        }

        @Override
        default void setFaceplanted(boolean faceplanted) {
            set(this, FOX_FACEPLANTED, faceplanted, "Fox.setFaceplanted");
        }

        @Override
        default boolean isDefending() {
            return flag(this, FOX_DEFENDING, "Fox.isDefending");
        }

        @Override
        default void setDefending(boolean defending) {
            set(this, FOX_DEFENDING, defending, "Fox.setDefending");
        }
    }

    public interface KPanda extends Panda {
        @Override
        default int getUnhappyTicks() {
            return number(this, PANDA_UNHAPPY_TICKS, "Panda.getUnhappyTicks");
        }

        @Override
        default void setUnhappyTicks(int ticks) {
            set(this, PANDA_UNHAPPY_TICKS, ticks, "Panda.setUnhappyTicks");
        }

        @Override
        default int getSneezeTicks() {
            return number(this, PANDA_SNEEZE_TICKS, "Panda.getSneezeTicks");
        }

        @Override
        default void setSneezeTicks(int ticks) {
            set(this, PANDA_SNEEZE_TICKS, ticks, "Panda.setSneezeTicks");
        }

        @Override
        default int getEatingTicks() {
            return number(this, PANDA_EAT_TICKS, "Panda.getEatingTicks");
        }

        @Override
        default void setEatingTicks(int ticks) {
            set(this, PANDA_EAT_TICKS, ticks, "Panda.setEatingTicks");
        }
    }

    public interface KCat extends Cat {
        @Override
        default boolean isLyingDown() {
            return flag(this, CAT_LYING, "Cat.isLyingDown");
        }

        @Override
        default void setLyingDown(boolean lying) {
            set(this, CAT_LYING, lying, "Cat.setLyingDown");
        }

        @Override
        default boolean isHeadUp() {
            return flag(this, CAT_HEAD_UP, "Cat.isHeadUp");
        }

        @Override
        default void setHeadUp(boolean up) {
            set(this, CAT_HEAD_UP, up, "Cat.setHeadUp");
        }
    }

    public interface KWolf extends Wolf {
        @Override
        default boolean isInterested() {
            return flag(this, WOLF_INTERESTED, "Wolf.isInterested");
        }

        @Override
        default void setInterested(boolean interested) {
            set(this, WOLF_INTERESTED, interested, "Wolf.setInterested");
        }

        @Override
        default boolean isWet() {
            return flag(this, WOLF_WET, "Wolf.isWet");
        }

        /** Vanilla's {@code getTailAngle}: raised when angry, lower with lost health when tame. */
        @Override
        default float getTailAngle() {
            if (isAngry()) {
                return 1.5393804F;
            }
            if (isTamed()) {
                float max = (float) getMaxHealth();
                float health = (float) getHealth();
                return (0.55F - (max - health) / max * 0.4F) * (float) Math.PI;
            }
            return (float) Math.PI / 5F;
        }
    }

    public interface KPolarBear extends PolarBear {
        @Override
        default boolean isStanding() {
            return flag(this, POLAR_BEAR_STANDING, "PolarBear.isStanding");
        }

        @Override
        default void setStanding(boolean standing) {
            set(this, POLAR_BEAR_STANDING, standing, "PolarBear.setStanding");
        }
    }

    public interface KLlama extends Llama {
        @Override
        default Llama getCaravanHead() {
            return entity(this, LLAMA_CARAVAN_HEAD, Llama.class, "Llama.getCaravanHead");
        }

        @Override
        default boolean inCaravan() {
            return getCaravanHead() != null;
        }

        @Override
        default Llama getCaravanTail() {
            return entity(this, LLAMA_CARAVAN_TAIL, Llama.class, "Llama.getCaravanTail");
        }

        @Override
        default boolean hasCaravanTail() {
            return getCaravanTail() != null;
        }

        @Override
        default void joinCaravan(Llama llama) {
            VEntityKinds.notNull(llama, "Llama");
            if (llama == this || llama.getUniqueId().equals(getUniqueId())) {
                throw new IllegalArgumentException("A llama cannot follow itself");
            }
            setEntity(this, LLAMA_CARAVAN_HEAD, llama, "Llama.joinCaravan");
        }

        @Override
        default void leaveCaravan() {
            setEntity(this, LLAMA_CARAVAN_HEAD, null, "Llama.leaveCaravan");
        }
    }

    public interface KWitch extends Witch {
        @Override
        default boolean isDrinkingPotion() {
            return flag(this, WITCH_DRINKING, "Witch.isDrinkingPotion");
        }

        @Override
        default int getPotionUseTimeLeft() {
            return number(this, WITCH_POTION_TICKS, "Witch.getPotionUseTimeLeft");
        }

        @Override
        default void setPotionUseTimeLeft(int ticks) {
            set(this, WITCH_POTION_TICKS, ticks, "Witch.setPotionUseTimeLeft");
        }

        /** The potion in its hand while it drinks; null otherwise. */
        @Override
        default ItemStack getDrinkingPotion() {
            if (!isDrinkingPotion()) {
                return null;
            }
            org.bukkit.inventory.EntityEquipment eq = getEquipment();
            return eq == null ? null : eq.getItemInMainHand();
        }
    }

    public interface KEvoker extends Evoker {
        /** The old spell enum has the order of {@link Spellcaster.Spell}. */
        @Override
        @SuppressWarnings("deprecation")
        default Evoker.Spell getCurrentSpell() {
            return Evoker.Spell.values()[getSpell().ordinal()];
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setCurrentSpell(Evoker.Spell spell) {
            setSpell(spell == null ? Spellcaster.Spell.NONE : Spellcaster.Spell.values()[spell.ordinal()]);
        }

        @Override
        default Sheep getWololoTarget() {
            return entity(this, WOLOLO_TARGET, Sheep.class, "Evoker.getWololoTarget");
        }

        @Override
        default void setWololoTarget(Sheep sheep) {
            setEntity(this, WOLOLO_TARGET, sheep, "Evoker.setWololoTarget");
        }
    }

    public interface KRaider extends Raider {
        @Override
        default boolean isCelebrating() {
            return flag(this, RAIDER_CELEBRATING, "Raider.isCelebrating");
        }

        @Override
        default void setCelebrating(boolean celebrating) {
            set(this, RAIDER_CELEBRATING, celebrating, "Raider.setCelebrating");
        }

        @Override
        default int getTicksOutsideRaid() {
            return number(this, RAIDER_TICKS_OUTSIDE_RAID, "Raider.getTicksOutsideRaid");
        }

        @Override
        default void setTicksOutsideRaid(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("ticks must be positive");
            }
            set(this, RAIDER_TICKS_OUTSIDE_RAID, ticks, "Raider.setTicksOutsideRaid");
        }

        /** The type's {@code entity.<type>.celebrate} sound; types without one (the illusioner) their ambient sound. */
        @Override
        default Sound getCelebrationSound() {
            String type = getType().getKey().getKey();
            Sound s = Registry.SOUNDS.get(NamespacedKey.minecraft("entity." + type + ".celebrate"));
            return s != null ? s : Registry.SOUNDS.get(NamespacedKey.minecraft("entity." + type + ".ambient"));
        }
    }

    public interface KPiglin extends Piglin {
        @Override
        default boolean isChargingCrossbow() {
            return flag(this, CHARGING_CROSSBOW, "Piglin.isChargingCrossbow");
        }

        @Override
        default void setChargingCrossbow(boolean charging) {
            set(this, CHARGING_CROSSBOW, charging, "Piglin.setChargingCrossbow");
        }
    }

    public interface KBee extends Bee {
        @Override
        default boolean isRolling() {
            return flag(this, BEE_ROLLING, "Bee.isRolling");
        }

        @Override
        default int getTimeSinceSting() {
            return number(this, BEE_TIME_SINCE_STING, "Bee.getTimeSinceSting");
        }

        @Override
        default void setTimeSinceSting(int ticks) {
            set(this, BEE_TIME_SINCE_STING, ticks, "Bee.setTimeSinceSting");
        }
    }

    public interface KDolphin extends Dolphin {
        @Override
        default Location getTreasureLocation() {
            return location(this, DOLPHIN_TREASURE, "Dolphin.getTreasureLocation");
        }

        @Override
        default void setTreasureLocation(Location location) {
            setLocation(this, DOLPHIN_TREASURE, location, "Dolphin.setTreasureLocation");
        }
    }

    public interface KTurtle extends Turtle {
        @Override
        default boolean isGoingHome() {
            return flag(this, TURTLE_GOING_HOME, "Turtle.isGoingHome");
        }

        @Override
        default boolean isLayingEgg() {
            return flag(this, TURTLE_LAYING_EGG, "Turtle.isLayingEgg");
        }
    }

    public interface KBat extends Bat {
        @Override
        default Location getTargetLocation() {
            return location(this, BAT_TARGET, "Bat.getTargetLocation");
        }

        @Override
        default void setTargetLocation(Location location) {
            setLocation(this, BAT_TARGET, location, "Bat.setTargetLocation");
        }
    }

    public interface KSniffer extends Sniffer {
        @Override
        default Sniffer.State getState() {
            Sniffer.State[] states = Sniffer.State.values();
            int id = number(this, SNIFFER_STATE, "Sniffer.getState");
            return id >= 0 && id < states.length ? states[id] : Sniffer.State.IDLING;
        }

        @Override
        default void setState(Sniffer.State state) {
            VEntityKinds.notNull(state, "State");
            set(this, SNIFFER_STATE, state.ordinal(), "Sniffer.setState");
        }
    }

    public interface KFrog extends Frog {
        @Override
        default Entity getTongueTarget() {
            return entity(this, FROG_TONGUE_TARGET, Entity.class, "Frog.getTongueTarget");
        }

        @Override
        default void setTongueTarget(Entity target) {
            setEntity(this, FROG_TONGUE_TARGET, target, "Frog.setTongueTarget");
        }
    }

    public interface KCreeper extends Creeper {
        @Override
        default int getFuseTicks() {
            return number(this, CREEPER_SWELL, "Creeper.getFuseTicks");
        }

        @Override
        default void setFuseTicks(int ticks) {
            need("Creeper.setFuseTicks");
            if (ticks < 0 || ticks > getMaxFuseTicks()) {
                throw new IllegalArgumentException(
                        "ticks must be between 0 and the max fuse ticks (" + getMaxFuseTicks() + ")");
            }
            set(this, CREEPER_SWELL, ticks, "Creeper.setFuseTicks");
        }
    }

    public interface KGuardian extends Guardian {
        @Override
        default boolean isMoving() {
            return flag(this, GUARDIAN_MOVING, "Guardian.isMoving");
        }

        @Override
        default boolean hasLaser() {
            return uuid(this, GUARDIAN_BEAM_TARGET, "Guardian.hasLaser") != null;
        }

        /** Aims the beam at its current target; false when it has none. */
        @Override
        default boolean setLaser(boolean activated) {
            need("Guardian.setLaser");
            LivingEntity target = activated ? getTarget() : null;
            if (activated && target == null) {
                return false;
            }
            setEntity(this, GUARDIAN_BEAM_TARGET, target, "Guardian.setLaser");
            return true;
        }

        /** Vanilla's {@code getAttackDuration}: 60 ticks for elders, 80 for guardians. */
        @Override
        default int getLaserDuration() {
            return isElder() ? 60 : 80;
        }

        @Override
        default boolean isElder() {
            return getType() == EntityType.ELDER_GUARDIAN;
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setElder(boolean elder) {
            throw new UnsupportedOperationException("Guardians cannot become elders: spawn an elder guardian instead");
        }
    }

    public interface KWitherHeads extends Wither {
        @Override
        default LivingEntity getTarget(Wither.Head head) {
            VEntityKinds.notNull(head, "Head");
            return entity(this, WITHER_TARGET_CENTER + head.ordinal(), LivingEntity.class, "Wither.getTarget");
        }

        @Override
        default void setTarget(Wither.Head head, LivingEntity target) {
            VEntityKinds.notNull(head, "Head");
            setEntity(this, WITHER_TARGET_CENTER + head.ordinal(), target, "Wither.setTarget");
        }

        /** Vanilla's {@code makeInvulnerable}: 220 invulnerable ticks at a third of its health. */
        @Override
        default void enterInvulnerabilityPhase() {
            setInvulnerabilityTicks(220);
            setHealth(getMaxHealth() / 3.0);
        }
    }

    public interface KHorse extends AbstractHorse {
        @Override
        default boolean isEatingGrass() {
            return flag(this, HORSE_EATING, "AbstractHorse.isEatingGrass");
        }

        @Override
        default void setEatingGrass(boolean eating) {
            set(this, HORSE_EATING, eating, "AbstractHorse.setEatingGrass");
        }

        @Override
        default boolean isRearing() {
            return flag(this, HORSE_REARING, "AbstractHorse.isRearing");
        }

        @Override
        default void setRearing(boolean rearing) {
            set(this, HORSE_REARING, rearing, "AbstractHorse.setRearing");
        }
    }

    public interface KCopperGolem extends CopperGolem {
        @Override
        default CopperGolem.State getGolemState() {
            CopperGolem.State[] states = CopperGolem.State.values();
            int id = number(this, COPPER_GOLEM_STATE, "CopperGolem.getGolemState");
            return id >= 0 && id < states.length ? states[id] : CopperGolem.State.IDLE;
        }

        @Override
        default void setGolemState(CopperGolem.State state) {
            VEntityKinds.notNull(state, "State");
            set(this, COPPER_GOLEM_STATE, state.ordinal(), "CopperGolem.setGolemState");
        }
    }

    public interface KCreaking extends Creaking {
        @Override
        default boolean isActive() {
            return flag(this, CREAKING_ACTIVE, "Creaking.isActive");
        }

        @Override
        default void activate(Player player) {
            VEntityKinds.notNull(player, "Player");
            act(this, CREAKING_ACTIVATE, player.getUniqueId(), "Creaking.activate");
        }

        @Override
        default void deactivate() {
            act(this, CREAKING_DEACTIVATE, null, "Creaking.deactivate");
        }
    }

    public interface KArmadillo extends Armadillo {
        @Override
        default void rollUp() {
            act(this, ARMADILLO_ROLL_UP, null, "Armadillo.rollUp");
        }

        @Override
        default void rollOut() {
            act(this, ARMADILLO_ROLL_OUT, null, "Armadillo.rollOut");
        }
    }

    public interface KEnderman extends Enderman {
        /** Paper's name for {@link Enderman#teleport()}. */
        @Override
        default boolean teleportRandomly() {
            return teleport();
        }
    }

    /** Endermites no longer know whether a player's pearl spawned them (as on Paper: false, setting it does nothing). */
    public interface KEndermite extends Endermite {
        @Override
        @SuppressWarnings("deprecation")
        default boolean isPlayerSpawned() {
            return false;
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setPlayerSpawned(boolean playerSpawned) {
            // Vanilla has no such state any more.
        }
    }

    public interface KSchoolableFish extends io.papermc.paper.entity.SchoolableFish {
        @Override
        default io.papermc.paper.entity.SchoolableFish getSchoolLeader() {
            return entity(
                    this,
                    FISH_SCHOOL_LEADER,
                    io.papermc.paper.entity.SchoolableFish.class,
                    "SchoolableFish.getSchoolLeader");
        }

        @Override
        default void startFollowing(io.papermc.paper.entity.SchoolableFish leader) {
            VEntityKinds.notNull(leader, "Leader");
            if (leader.getUniqueId().equals(getUniqueId())) {
                throw new IllegalArgumentException("A fish cannot follow itself");
            }
            setEntity(this, FISH_SCHOOL_LEADER, leader, "SchoolableFish.startFollowing");
        }

        @Override
        default void stopFollowing() {
            setEntity(this, FISH_SCHOOL_LEADER, null, "SchoolableFish.stopFollowing");
        }

        @Override
        default int getSchoolSize() {
            return number(this, FISH_SCHOOL_SIZE, "SchoolableFish.getSchoolSize");
        }

        @Override
        default int getMaxSchoolSize() {
            return number(this, FISH_MAX_SCHOOL_SIZE, "SchoolableFish.getMaxSchoolSize");
        }
    }

    public interface KTrident extends org.bukkit.entity.Trident {
        @Override
        default int getLoyaltyLevel() {
            return number(this, TRIDENT_LOYALTY, "Trident.getLoyaltyLevel");
        }

        @Override
        default void setLoyaltyLevel(int level) {
            if (level < 0 || level > 127) {
                throw new IllegalArgumentException("The loyalty level has to be between 0 and 127");
            }
            set(this, TRIDENT_LOYALTY, level, "Trident.setLoyaltyLevel");
        }

        @Override
        default boolean hasGlint() {
            return flag(this, TRIDENT_GLINT, "Trident.hasGlint");
        }

        @Override
        default void setGlint(boolean glint) {
            set(this, TRIDENT_GLINT, glint, "Trident.setGlint");
        }
    }

    public interface KLightning extends org.bukkit.entity.LightningStrike {
        @Override
        default boolean isEffect() {
            return flag(this, LIGHTNING_VISUAL_ONLY, "LightningStrike.isEffect");
        }

        @Override
        default int getFlashes() {
            return number(this, LIGHTNING_FLASHES, "LightningStrike.getFlashes");
        }

        @Override
        default void setFlashes(int flashes) {
            if (flashes < 0) {
                throw new IllegalArgumentException("Flashes has to be a positive number");
            }
            set(this, LIGHTNING_FLASHES, flashes, "LightningStrike.setFlashes");
        }

        @Override
        default int getFlashCount() {
            return getFlashes();
        }

        @Override
        default void setFlashCount(int flashes) {
            setFlashes(flashes);
        }

        @Override
        default int getLifeTicks() {
            return number(this, LIGHTNING_LIFE, "LightningStrike.getLifeTicks");
        }

        @Override
        default void setLifeTicks(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("Life ticks has to be a positive number");
            }
            set(this, LIGHTNING_LIFE, ticks, "LightningStrike.setLifeTicks");
        }

        @Override
        default Player getCausingPlayer() {
            return entity(this, VEntityTraits.LIGHTNING_CAUSE, Player.class, "LightningStrike.getCausingPlayer");
        }

        @Override
        default void setCausingPlayer(Player player) {
            setEntity(this, VEntityTraits.LIGHTNING_CAUSE, player, "LightningStrike.setCausingPlayer");
        }
    }

    public interface KFirework extends org.bukkit.entity.Firework {
        @Override
        default LivingEntity getAttachedTo() {
            return entity(this, FIREWORK_ATTACHED, LivingEntity.class, "Firework.getAttachedTo");
        }

        /** Attaches the rocket to the entity (it pushes a gliding one along), or detaches it for null; false once it exploded. */
        @Override
        default boolean setAttachedTo(LivingEntity entity) {
            need("Firework.setAttachedTo");
            if (isDetonated()) {
                return false;
            }
            setEntity(this, FIREWORK_ATTACHED, entity, "Firework.setAttachedTo");
            return true;
        }
    }

    public interface KDragon extends org.bukkit.entity.EnderDragon {
        /** Where the dragon lands: a plugin's podium or its fight's exit portal. */
        @Override
        default Location getPodium() {
            VEntityTraits.need("EnderDragon.getPodium");
            return VEntityTraits.location(this, VEntityTraits.DRAGON_PODIUM, "EnderDragon.getPodium");
        }

        @Override
        default int getDeathAnimationTicks() {
            return number(this, DRAGON_DEATH_TICKS, "EnderDragon.getDeathAnimationTicks");
        }

        /** The End's dragon fight; a dragon in another dimension has none. */
        @Override
        default org.bukkit.boss.DragonBattle getDragonBattle() {
            return getWorld().getEnvironment() == org.bukkit.World.Environment.THE_END
                    ? getWorld().getEnderDragonBattle()
                    : null;
        }
    }

    public interface KVexOwner extends org.bukkit.entity.Vex {
        @Override
        default LivingEntity getOwner() {
            return entity(this, VEX_OWNER, LivingEntity.class, "Vex.getOwner");
        }

        @Override
        default void setOwner(LivingEntity owner) {
            if (owner != null && !(owner instanceof org.bukkit.entity.Mob)) {
                throw new IllegalArgumentException("A vex serves only mobs");
            }
            setEntity(this, VEX_OWNER, owner, "Vex.setOwner");
        }
    }

    /** A tadpole's golden dandelion lock ({@code AgeLocked}): it no longer grows up. */
    public interface KTadpole extends org.bukkit.entity.Tadpole {
        @Override
        default boolean getAgeLock() {
            return VEntityKinds.bool(this, "AgeLocked");
        }

        @Override
        default void setAgeLock(boolean lock) {
            VEntityKinds.merge(this, "AgeLocked", lock ? (byte) 1 : (byte) 0);
        }
    }

    /** The sound of catching it in a bucket: its type's {@code item.bucket.fill_<type>}, else the fish one. */
    public interface KBucketable extends io.papermc.paper.entity.Bucketable {
        @Override
        default Sound getPickupSound() {
            Sound s = Registry.SOUNDS.get(NamespacedKey.minecraft(
                    "item.bucket.fill_" + getType().getKey().getKey()));
            return s != null ? s : Registry.SOUNDS.get(NamespacedKey.minecraft("item.bucket.fill_fish"));
        }
    }

    public interface KLootableEntity extends com.destroystokyo.paper.loottable.LootableEntityInventory, VLootRecords {
        @Override
        default Object lootTag(String key) {
            return VEntityKinds.nbt(getEntity()).get(key);
        }

        @Override
        default void lootTag(String key, Object value) {
            VEntityKinds.merge(getEntity(), key, value);
        }

        @Override
        default Entity getEntity() {
            return (Entity) this;
        }

        @Override
        default org.bukkit.loot.LootTable getLootTable() {
            return VTrialBlocks.lootTable(VEntityKinds.nbt(getEntity()).get("LootTable"));
        }

        @Override
        default void setLootTable(org.bukkit.loot.LootTable table) {
            VEntityKinds.merge(
                    getEntity(),
                    "LootTable",
                    table == null ? (byte) 0 : table.getKey().toString());
        }

        /** Whether the server has the entity (not before its spawn or after its removal) and keeps its loot. */
        private boolean serverKeeps() {
            return NativeProps.hasEntities28() && VEntityTraits.placed(getEntity());
        }

        @Override
        default Long kept(Kept value) {
            if (!serverKeeps()) {
                return null;
            }
            int prop = switch (value) {
                case SEED -> SoulEntities.PROP_LOOT_SEED;
                case LAST_FILLED -> SoulEntities.PROP_LOOT_LAST_FILLED;
                case NEXT_REFILL -> SoulEntities.PROP_LOOT_NEXT_REFILL;
            };
            return NativeProps.propLong(getEntity(), prop, value.what);
        }

        @Override
        default boolean keep(Kept value, long to) {
            if (!serverKeeps()) {
                return false;
            }
            int prop = value == Kept.SEED ? SoulEntities.PROP_LOOT_SEED : SoulEntities.PROP_LOOT_NEXT_REFILL;
            NativeProps.setProp(getEntity(), prop, to, value.what);
            return true;
        }
    }

    /**
     * The name the command block of the minecart runs its command as, not the minecart's own name; a
     * server before entities 1.28 changes both.
     */
    public interface KCommandCart extends org.bukkit.entity.minecart.CommandMinecart {
        @Override
        @SuppressWarnings("deprecation")
        default void setName(String name) {
            if (!NativeProps.hasEntities28() || !VEntityTraits.placed(this)) {
                setCustomName(name);
                return;
            }
            String json = name == null || name.isEmpty() ? null : Texts.json(Texts.fromString(name));
            NativeProps.act(
                    this, SoulEntities.ENTITY_ACTION_COMMAND_BLOCK_NAME, 0, null, json, "CommandMinecart.setName");
        }
    }

    /** The skeleton kinds are entity types of their own now (as on Paper). */
    public interface KSkeletonType extends org.bukkit.entity.AbstractSkeleton {
        @Override
        @SuppressWarnings("deprecation")
        default void setSkeletonType(org.bukkit.entity.Skeleton.SkeletonType type) {
            throw new UnsupportedOperationException(
                    "Skeleton kinds are entity types now: spawn a " + type + " skeleton instead");
        }
    }

    /** The horse kinds are entity types of their own now (as on Paper). */
    public interface KHorseVariant extends AbstractHorse {
        @Override
        @SuppressWarnings("deprecation")
        default void setVariant(org.bukkit.entity.Horse.Variant variant) {
            throw new UnsupportedOperationException("Horse kinds are entity types now: spawn the other kind instead");
        }
    }

    public interface KArrowShooter extends org.bukkit.entity.AbstractArrow {
        /**
         * Vanilla's {@code setOwner}: with {@code resetPickupStatus} an arrow nobody may pick up becomes one
         * its new player shooter may; without, the pickup status stays.
         */
        @Override
        default void setShooter(org.bukkit.projectiles.ProjectileSource source, boolean resetPickupStatus) {
            org.bukkit.entity.AbstractArrow.PickupStatus before = getPickupStatus();
            setShooter(source);
            org.bukkit.entity.AbstractArrow.PickupStatus after = resetPickupStatus
                            && source instanceof Player
                            && before == org.bukkit.entity.AbstractArrow.PickupStatus.DISALLOWED
                    ? org.bukkit.entity.AbstractArrow.PickupStatus.ALLOWED
                    : before;
            if (getPickupStatus() != after) {
                setPickupStatus(after);
            }
        }
    }
}
