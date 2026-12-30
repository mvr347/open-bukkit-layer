// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.AbstractWindCharge;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Camel;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Panda;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Player;
import org.bukkit.entity.SulfurCube;
import org.bukkit.entity.Warden;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Entity state and actions of {@code soulshale.entities} 1.8 (#588), newer than the generated
 * bindings: spawn reason and origin, physics, mob flags (pandas, endermen, camels, dancing
 * piglins, allays and parrots), fishing hook timing, the wind charge's and TNT minecart's
 * explosion, ranged attacks, hanging entities and more. The server runs the game's own code for
 * each; a server without them answers with an {@link UnsupportedOperationException}.
 */
final class VEntityTraits {
    private VEntityTraits() {}

    static final int SPAWN_REASON = 150;
    static final int ORIGIN = 151;
    static final int ORIGIN_WORLD = 152;
    static final int NO_PHYSICS = 153;
    static final int DEFAULT_GRAVITY = 154;
    static final int JUMPING = 155;
    static final int RIPTIDING = 156;
    static final int NO_ACTION_TICKS = 157;
    static final int AGGRESSIVE = 158;
    static final int KILLER = 159;
    static final int HEAD_ROT_SPEED = 160;
    static final int MAX_HEAD_PITCH = 161;
    static final int PANDA_EATING = 162;
    static final int PANDA_ON_BACK = 163;
    static final int PANDA_ROLLING = 164;
    static final int PANDA_SNEEZING = 165;
    static final int PANDA_SCARED = 166;
    static final int ENDERMAN_SCREAMING = 167;
    static final int ENDERMAN_STARED_AT = 168;
    static final int CAMEL_DASHING = 169;
    static final int DANCING = 170;
    static final int DANCE_TICKS = 171;
    static final int ALLAY_JUKEBOX = 172;
    static final int HOOK_MIN_WAIT = 173;
    static final int HOOK_MAX_WAIT = 174;
    static final int HOOK_MIN_LURE_ANGLE = 175;
    static final int HOOK_MAX_LURE_ANGLE = 176;
    static final int HOOK_APPLY_LURE = 177;
    static final int LIGHTNING_CAUSE = 178;
    static final int VEHICLE_DAMAGE = 179;
    static final int PLAYER_EXP_COOLDOWN = 180;
    static final int PLAYER_IDLE_MILLIS = 181;
    static final int PLAYER_TRANSFERRED = 182;
    static final int PLAYER_DEATH_SCORE = 183;
    static final int PLAYER_FLYING_FALL_DAMAGE = 184;
    static final int PLAYER_VIEW_DISTANCE = 185;
    static final int PLAYER_SIMULATION_DISTANCE = 186;
    static final int PLAYER_FISHING = 187;
    static final int DRAGON_PODIUM = 188;
    static final int TRADING_PLAYER = 189;
    static final int CAN_EXPLODE = 190;
    static final int POSE_FIXED = 191;
    static final int HOOK_MIN_LURE_TIME = 192;
    static final int HOOK_MAX_LURE_TIME = 193;

    static final int WARDEN_DISTURB = 40;
    static final int ENDERMAN_TELEPORT = 41;
    static final int ENDERMAN_TELEPORT_TOWARDS = 42;
    static final int EXPLODE = 43;
    static final int RANGED_ATTACK = 44;
    static final int SHOULDER = 45;
    static final int SET_SHOULDER = 46;
    static final int RELEASE_SHOULDER = 47;
    static final int BREAK_BLOCK = 48;
    static final int SET_LAST_DEATH = 49;
    static final int FIREWORK_ATTACH = 50;
    static final int ALLAY_DUPLICATE = 51;
    static final int HANGING_REFRESH = 52;
    static final int CAN_USE_SLOT = 53;

    /** Whether the server has entities 1.8 (asked once). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 8).equals(MemorySegment.NULL);
    }

    static boolean on() {
        return On.ON;
    }

    static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (entities 1.8)");
        }
    }

    static void register() {
        VEntityKinds.register(Mob.class, KMobTraits.class);
        VEntityKinds.register(com.destroystokyo.paper.entity.RangedEntity.class, KRanged.class);
        VEntityKinds.register(Panda.class, KPandaTraits.class);
        VEntityKinds.register(Parrot.class, KParrotDancing.class);
        VEntityKinds.register(Piglin.class, KPiglinDancing.class);
        VEntityKinds.register(Allay.class, KAllayDancing.class);
        VEntityKinds.register(Enderman.class, KEndermanTraits.class);
        VEntityKinds.register(Camel.class, KCamelDash.class);
        VEntityKinds.register(Warden.class, KWardenDisturbance.class);
        VEntityKinds.register(FishHook.class, KHookTiming.class);
        VEntityKinds.register(AbstractWindCharge.class, KWindChargeExplode.class);
        VEntityKinds.register(ExplosiveMinecart.class, KTntCartExplode.class);
        VEntityKinds.register(LightningStrike.class, KLightningCause.class);
        VEntityKinds.register(Minecart.class, KMinecartDamage.class);
        VEntityKinds.register(EnderDragon.class, KDragonPodium.class);
        VEntityKinds.register(SulfurCube.class, KSulfurCube.class);
        VEntityKinds.register(Hanging.class, KHangingFacing.class);
        VEntityKinds.register(Painting.class, KPaintingArt.class);
        VEntityKinds.register(org.bukkit.entity.AbstractVillager.class, KTrader.class);
    }

    // ----- Reading and setting

    static double number(Entity e, int prop, String what) {
        need(what);
        if (!(e instanceof VEntity v)) {
            return Api.number(VEntityGameActs.value(e, prop, what));
        }
        Double kept = VEntityBase.removedKept(e, prop);
        if (kept != null) {
            return kept;
        }
        if (v.draft != null) return Api.number(VEntityGameActs.value(e, prop, what));
        if (v.shadow != null) return v.prop(prop, 0);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        VEntityBase.checkLiveHandle(v);
        int status = SoulEntities.get(Ctx.current(), s.uuid(e.getUniqueId()), prop, out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT
                && v instanceof VPlayer
                && (prop == JUMPING || prop == NO_ACTION_TICKS)) {
            return v.kept(prop, 0);
        }
        if (status == SoulCore.STATUS_NOT_FOUND
                && v.leftDuringRead()
                && VEntityBase.removedKept(e, prop) instanceof Double last) {
            return last;
        }
        Ctx.check(status, what);
        return Api.number(out);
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

    /** {@code Sittable.isSitting}: the server's answer, or {@code saved} where it has none (see {@link #inWorld}). */
    static boolean sitting(Entity e, java.util.function.BooleanSupplier saved) {
        return inWorld(e) ? flag(e, SoulEntities.PROP_SITTING, "Sittable.isSitting") : saved.getAsBoolean();
    }

    /**
     * {@code Sittable.setSitting}: the game's setter with its {@code EntityToggleSitEvent} and sound; {@code save}
     * writes the entity's data where there is no such setter.
     */
    static void setSitting(Entity e, boolean on, Runnable save) {
        if (inWorld(e)) {
            set(e, SoulEntities.PROP_SITTING, on, "Sittable.setSitting");
        } else {
            save.run();
        }
    }

    /** Whether the server sits the mob: not before entities 1.27, before its spawn or after its removal. */
    private static boolean inWorld(Entity e) {
        return NativeProps.hasEntities27() && placed(e);
    }

    /** Whether the entity is in its world: not before its spawn or after its removal. */
    static boolean placed(Entity e) {
        return VEntityKinds.detached(e) == null && e instanceof VEntity v && v.removedData == null && v.shadow == null;
    }

    /** A UUID property, null for none (the nil UUID). */
    static UUID uuid(Entity e, int prop, String what) {
        need(what);
        MemorySegment v = VEntityGameActs.value(e, prop, what);
        if (v.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_UUID) {
            return null;
        }
        UUID id = Native.uuid(v.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
        return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0 ? null : id;
    }

    /** A vector property as a location in the entity's world, null for none. */
    static Location location(Entity e, int prop, String what) {
        need(what);
        MemorySegment v = VEntityGameActs.value(e, prop, what);
        return v.get(JAVA_INT, SoulCore.Value.tag) == SoulCore.VALUE_TAG_VEC3
                ? VEntityGameActs.location(e.getWorld(), v)
                : null;
    }

    /** Sets a vector property, or none for null. */
    static void setLocation(Entity e, int prop, Location at, String what) {
        need(what);
        MemorySegment rec = at == null ? VEntityGameActs.record(SoulCore.VALUE_TAG_NONE) : VEntityGameActs.vec(at);
        VEntityGameActs.set(e, prop, rec, what);
    }

    /** Runs an action; the {@code Value} it wrote. */
    static MemorySegment act(Entity e, int action, long arg, UUID target, Location pos, String what) {
        need(what);
        return VEntityActions.act(e, action, arg, target, pos, what);
    }

    static boolean actFlag(Entity e, int action, long arg, UUID target, Location pos, String what) {
        return act(e, action, arg, target, pos, what).get(JAVA_LONG, SoulCore.Value.i) != 0;
    }

    /** The UUID an action wrote, null for none. */
    static UUID actUuid(Entity e, int action, long arg, UUID target, Location pos, String what) {
        MemorySegment v = act(e, action, arg, target, pos, what);
        if (v.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_UUID) {
            return null;
        }
        UUID id = Native.uuid(v.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
        return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0 ? null : id;
    }

    // ----- Mobs

    public interface KMobTraits extends Mob {
        /** {@code Mob.getAmbientSound}: the type's ambient sound event ({@code entity.<type>.ambient}), null without one. */
        @Override
        default org.bukkit.Sound getAmbientSound() {
            org.bukkit.NamespacedKey type = getType().getKey();
            org.bukkit.NamespacedKey key =
                    new org.bukkit.NamespacedKey(type.getNamespace(), "entity." + type.getKey() + ".ambient");
            return org.bukkit.Registry.SOUNDS.get(key);
        }

        @Override
        default int getHeadRotationSpeed() {
            return (int) number(this, HEAD_ROT_SPEED, "Mob.getHeadRotationSpeed");
        }

        @Override
        default int getMaxHeadPitch() {
            return (int) number(this, MAX_HEAD_PITCH, "Mob.getMaxHeadPitch");
        }

        @Override
        default boolean isAggressive() {
            return flag(this, AGGRESSIVE, "Mob.isAggressive");
        }

        @Override
        default void setAggressive(boolean aggressive) {
            set(this, AGGRESSIVE, aggressive, "Mob.setAggressive");
        }
    }

    public interface KRanged extends com.destroystokyo.paper.entity.RangedEntity {
        /** {@code RangedAttackMob.performRangedAttack} at the target with the bow's charge. */
        @Override
        default void rangedAttack(LivingEntity target, float charge) {
            VEntityKinds.notNull(target, "Target");
            act(
                    this,
                    RANGED_ATTACK,
                    Math.round(charge * 1000.0),
                    target.getUniqueId(),
                    null,
                    "RangedEntity.rangedAttack");
        }

        /** Paper's: raising the hands is the mob's aggressive flag. */
        @Override
        default void setChargingAttack(boolean raiseHands) {
            set(this, AGGRESSIVE, raiseHands, "RangedEntity.setChargingAttack");
        }
    }

    public interface KPandaTraits extends Panda {
        @Override
        default boolean isEating() {
            return flag(this, PANDA_EATING, "Panda.isEating");
        }

        @Override
        default void setEating(boolean eating) {
            set(this, PANDA_EATING, eating, "Panda.setEating");
        }

        @Override
        default boolean isSitting() {
            // No save has it: a panda in no world only knows what was set there.
            return sitting(this, () -> {
                var state = VWorldGaps.Unspawned.state(this);
                Double kept = state != null
                        ? Double.valueOf(state.property(this, SoulEntities.PROP_SITTING, 0))
                        : VEntityBase.removedKept(this, SoulEntities.PROP_SITTING);
                return kept != null && kept != 0;
            });
        }

        @Override
        default void setSitting(boolean sitting) {
            if (!NativeProps.hasEntities27()) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: Panda.setSitting needs a newer server (entities 1.27)");
            }
            set(this, SoulEntities.PROP_SITTING, sitting, "Sittable.setSitting");
        }

        @Override
        default boolean isOnBack() {
            return flag(this, PANDA_ON_BACK, "Panda.isOnBack");
        }

        @Override
        default void setOnBack(boolean onBack) {
            set(this, PANDA_ON_BACK, onBack, "Panda.setOnBack");
        }

        @Override
        default boolean isRolling() {
            return flag(this, PANDA_ROLLING, "Panda.isRolling");
        }

        @Override
        default void setRolling(boolean rolling) {
            set(this, PANDA_ROLLING, rolling, "Panda.setRolling");
        }

        @Override
        default boolean isSneezing() {
            return flag(this, PANDA_SNEEZING, "Panda.isSneezing");
        }

        @Override
        default void setSneezing(boolean sneezing) {
            set(this, PANDA_SNEEZING, sneezing, "Panda.setSneezing");
        }

        @Override
        default boolean isScared() {
            return flag(this, PANDA_SCARED, "Panda.isScared");
        }
    }

    public interface KParrotDancing extends Parrot {
        @Override
        default boolean isDancing() {
            return flag(this, DANCING, "Parrot.isDancing");
        }
    }

    public interface KPiglinDancing extends Piglin {
        @Override
        default boolean isDancing() {
            return flag(this, DANCING, "Piglin.isDancing");
        }

        @Override
        default void setDancing(boolean dancing) {
            set(this, DANCING, dancing, "Piglin.setDancing");
        }

        @Override
        default void setDancing(long duration) {
            set(this, DANCE_TICKS, duration, "Piglin.setDancing");
        }
    }

    public interface KAllayDancing extends Allay {
        @Override
        default boolean isDancing() {
            return flag(this, DANCING, "Allay.isDancing");
        }

        /** Dances at the jukebox there (Paper: the block must be a jukebox). */
        @Override
        default void startDancing(Location location) {
            VEntityKinds.notNull(location, "Location");
            if (location.getBlock().getType() != org.bukkit.Material.JUKEBOX) {
                throw new IllegalArgumentException("The location must be a jukebox");
            }
            setLocation(this, ALLAY_JUKEBOX, location.getBlock().getLocation(), "Allay.startDancing");
        }

        /** Dances without a jukebox until {@link #stopDancing}. */
        @Override
        default void startDancing() {
            set(this, DANCING, true, "Allay.startDancing");
        }

        @Override
        default void stopDancing() {
            set(this, DANCING, false, "Allay.stopDancing");
            setLocation(this, ALLAY_JUKEBOX, null, "Allay.stopDancing");
        }

        @Override
        default Location getJukebox() {
            return location(this, ALLAY_JUKEBOX, "Allay.getJukebox");
        }

        @Override
        default Allay duplicateAllay() {
            UUID id = actUuid(this, ALLAY_DUPLICATE, 0, null, null, "Allay.duplicateAllay");
            return id != null && VEntityKinds.entity(id) instanceof Allay a ? a : null;
        }
    }

    public interface KEndermanTraits extends Enderman {
        @Override
        default boolean isScreaming() {
            return flag(this, ENDERMAN_SCREAMING, "Enderman.isScreaming");
        }

        @Override
        default void setScreaming(boolean screaming) {
            set(this, ENDERMAN_SCREAMING, screaming, "Enderman.setScreaming");
        }

        @Override
        default boolean hasBeenStaredAt() {
            return flag(this, ENDERMAN_STARED_AT, "Enderman.hasBeenStaredAt");
        }

        @Override
        default void setHasBeenStaredAt(boolean stared) {
            set(this, ENDERMAN_STARED_AT, stared, "Enderman.setHasBeenStaredAt");
        }

        @Override
        default boolean teleport() {
            return actFlag(this, ENDERMAN_TELEPORT, 0, null, null, "Enderman.teleport");
        }

        @Override
        default boolean teleportTowards(Entity entity) {
            VEntityKinds.notNull(entity, "Entity");
            return actFlag(this, ENDERMAN_TELEPORT_TOWARDS, 0, entity.getUniqueId(), null, "Enderman.teleportTowards");
        }
    }

    public interface KCamelDash extends Camel {
        @Override
        default boolean isDashing() {
            return flag(this, CAMEL_DASHING, "Camel.isDashing");
        }

        @Override
        default void setDashing(boolean dashing) {
            set(this, CAMEL_DASHING, dashing, "Camel.setDashing");
        }
    }

    public interface KWardenDisturbance extends Warden {
        @Override
        default void setDisturbanceLocation(Location location) {
            VEntityKinds.notNull(location, "Location");
            act(this, WARDEN_DISTURB, 0, null, location, "Warden.setDisturbanceLocation");
        }
    }

    /** Paper's fishing hook timing: the bounds of the wait and lure times and the fish's angle. */
    public interface KHookTiming extends FishHook {
        @Override
        default int getMinWaitTime() {
            return (int) number(this, HOOK_MIN_WAIT, "FishHook.getMinWaitTime");
        }

        @Override
        default void setMinWaitTime(int min) {
            if (min < 0 || min > getMaxWaitTime()) {
                throw new IllegalArgumentException(
                        "The minimum wait time should be higher than or equal to 0 and lower than the maximum wait"
                                + " time");
            }
            set(this, HOOK_MIN_WAIT, min, "FishHook.setMinWaitTime");
        }

        @Override
        default int getMaxWaitTime() {
            return (int) number(this, HOOK_MAX_WAIT, "FishHook.getMaxWaitTime");
        }

        @Override
        default void setMaxWaitTime(int max) {
            if (max < 0 || max < getMinWaitTime()) {
                throw new IllegalArgumentException(
                        "The maximum wait time should be higher than or equal to 0 and the minimum wait time");
            }
            set(this, HOOK_MAX_WAIT, max, "FishHook.setMaxWaitTime");
        }

        @Override
        default void setWaitTime(int min, int max) {
            if (min < 0 || max < 0 || min > max) {
                throw new IllegalArgumentException(
                        "The minimum/maximum wait time should be higher than or equal to 0 and the minimum wait time");
            }
            set(this, HOOK_MAX_WAIT, max, "FishHook.setWaitTime");
            set(this, HOOK_MIN_WAIT, min, "FishHook.setWaitTime");
        }

        @Override
        default int getMinLureTime() {
            return (int) number(this, HOOK_MIN_LURE_TIME, "FishHook.getMinLureTime");
        }

        @Override
        default void setMinLureTime(int min) {
            if (min < 0 || min > getMaxLureTime()) {
                throw new IllegalArgumentException(
                        "The minimum lure time should be higher than or equal to 0 and lower than the maximum lure"
                                + " time");
            }
            set(this, HOOK_MIN_LURE_TIME, min, "FishHook.setMinLureTime");
        }

        @Override
        default int getMaxLureTime() {
            return (int) number(this, HOOK_MAX_LURE_TIME, "FishHook.getMaxLureTime");
        }

        @Override
        default void setMaxLureTime(int max) {
            if (max < 0 || max < getMinLureTime()) {
                throw new IllegalArgumentException(
                        "The maximum lure time should be higher than or equal to 0 and the minimum lure time");
            }
            set(this, HOOK_MAX_LURE_TIME, max, "FishHook.setMaxLureTime");
        }

        @Override
        default void setLureTime(int min, int max) {
            if (min < 0 || max < 0 || min > max) {
                throw new IllegalArgumentException(
                        "The minimum/maximum lure time should be higher than or equal to 0 and the minimum lure time");
            }
            set(this, HOOK_MAX_LURE_TIME, max, "FishHook.setLureTime");
            set(this, HOOK_MIN_LURE_TIME, min, "FishHook.setLureTime");
        }

        @Override
        default float getMinLureAngle() {
            return (float) number(this, HOOK_MIN_LURE_ANGLE, "FishHook.getMinLureAngle");
        }

        @Override
        default void setMinLureAngle(float min) {
            if (min > getMaxLureAngle()) {
                throw new IllegalArgumentException(
                        "The minimum lure angle should be lower than the maximum lure angle");
            }
            set(this, HOOK_MIN_LURE_ANGLE, min, "FishHook.setMinLureAngle");
        }

        @Override
        default float getMaxLureAngle() {
            return (float) number(this, HOOK_MAX_LURE_ANGLE, "FishHook.getMaxLureAngle");
        }

        @Override
        default void setMaxLureAngle(float max) {
            if (max < getMinLureAngle()) {
                throw new IllegalArgumentException(
                        "The minimum lure angle should be lower than the maximum lure angle");
            }
            set(this, HOOK_MAX_LURE_ANGLE, max, "FishHook.setMaxLureAngle");
        }

        @Override
        default void setLureAngle(float min, float max) {
            if (min > max) {
                throw new IllegalArgumentException(
                        "The minimum lure angle should be lower than the maximum lure angle");
            }
            set(this, HOOK_MAX_LURE_ANGLE, max, "FishHook.setLureAngle");
            set(this, HOOK_MIN_LURE_ANGLE, min, "FishHook.setLureAngle");
        }

        @Override
        default boolean getApplyLure() {
            return flag(this, HOOK_APPLY_LURE, "FishHook.getApplyLure");
        }

        @Override
        default void setApplyLure(boolean apply) {
            set(this, HOOK_APPLY_LURE, apply, "FishHook.setApplyLure");
        }
    }

    // ----- Explosions, lightning, minecarts, the dragon, sulfur cubes

    public interface KWindChargeExplode extends AbstractWindCharge {
        @Override
        default void explode() {
            act(this, EXPLODE, 0, null, null, "AbstractWindCharge.explode");
        }
    }

    public interface KTntCartExplode extends ExplosiveMinecart {
        @Override
        default void explode() {
            act(this, EXPLODE, 0, null, null, "ExplosiveMinecart.explode");
        }
    }

    public interface KLightningCause extends LightningStrike {
        @Override
        default Entity getCausingEntity() {
            UUID id = uuid(this, LIGHTNING_CAUSE, "LightningStrike.getCausingEntity");
            return id == null ? null : VEntityKinds.entity(id);
        }

        @Override
        default LightningStrike.Spigot spigot() {
            return LightningSpigot.INSTANCE;
        }
    }

    /** A lightning strike's Spigot part: Vanilla strikes always thunder (there are no silent ones). */
    static final class LightningSpigot extends LightningStrike.Spigot {
        static final LightningSpigot INSTANCE = new LightningSpigot();

        @Override
        public boolean isSilent() {
            return false;
        }
    }

    public interface KMinecartDamage extends Minecart {
        @Override
        default double getDamage() {
            return number(this, VEHICLE_DAMAGE, "Minecart.getDamage");
        }

        @Override
        default void setDamage(double damage) {
            set(this, VEHICLE_DAMAGE, damage, "Minecart.setDamage");
        }
    }

    public interface KDragonPodium extends EnderDragon {
        /** Paper's podium override (where the dragon's phases fly to land); null: the world's exit portal. */
        @Override
        default void setPodium(Location location) {
            setLocation(
                    this,
                    DRAGON_PODIUM,
                    location == null ? null : location.getBlock().getLocation(),
                    "EnderDragon.setPodium");
        }
    }

    public interface KSulfurCube extends SulfurCube {
        @Override
        default boolean canExplode() {
            return flag(this, CAN_EXPLODE, "SulfurCube.canExplode");
        }
    }

    /** The player a villager or wandering trader trades with ({@code tradingPlayer}). */
    public interface KTrader extends org.bukkit.entity.AbstractVillager {
        @Override
        default org.bukkit.entity.HumanEntity getTrader() {
            return player(uuid(this, TRADING_PLAYER, "Merchant.getTrader"));
        }

        @Override
        default boolean isTrading() {
            return getTrader() != null;
        }
    }

    // ----- Hanging entities

    /** Item frames save their 3D facing ({@code Facing}), the others their horizontal one ({@code facing}). */
    static void face(Hanging h, BlockFace face) {
        if (h instanceof ItemFrame) {
            merge(h, "Facing", (byte)
                    switch (face) {
                        case DOWN -> 0;
                        case UP -> 1;
                        case NORTH -> 2;
                        case SOUTH -> 3;
                        case WEST -> 4;
                        default -> 5;
                    });
        } else {
            merge(h, "facing", (byte)
                    switch (face) {
                        case SOUTH -> 0;
                        case WEST -> 1;
                        case NORTH -> 2;
                        default -> 3;
                    });
        }
    }

    /**
     * {@code CraftHanging.update}: after a change of its data, the entity is sent to its viewers
     * anew; without {@code force} only where it survives, else its old data comes back.
     */
    static boolean refresh(Hanging h, java.util.Map<String, Object> old, boolean force, String what) {
        if (h instanceof VEntity v && v.draft != null) {
            // Not spawned yet (a spawn consumer): the data goes in with the spawn.
            return true;
        }
        if (actFlag(h, HANGING_REFRESH, force ? 0 : 1, null, null, what)) {
            return true;
        }
        merge(h, old);
        return false;
    }

    public interface KHangingFacing extends Hanging {
        @Override
        default void setFacingDirection(BlockFace face) {
            setFacingDirection(face, false);
        }

        @Override
        default BlockFace getAttachedFace() {
            if (this instanceof org.bukkit.entity.LeashHitch) return BlockFace.SELF;
            if (this instanceof ItemFrame) {
                return switch (VEntityKinds.integer(this, "Facing", 2)) {
                    case 0 -> BlockFace.UP;
                    case 1 -> BlockFace.DOWN;
                    case 3 -> BlockFace.NORTH;
                    case 4 -> BlockFace.EAST;
                    case 5 -> BlockFace.WEST;
                    default -> BlockFace.SOUTH;
                };
            }
            return switch (VEntityKinds.integer(this, "facing", 0)) {
                case 1 -> BlockFace.EAST;
                case 2 -> BlockFace.SOUTH;
                case 3 -> BlockFace.WEST;
                default -> BlockFace.NORTH;
            };
        }

        @Override
        default boolean setFacingDirection(BlockFace face, boolean force) {
            VEntityKinds.notNull(face, "Face");
            if (this instanceof org.bukkit.entity.LeashHitch) {
                // A leash knot faces nowhere (Paper's).
                return face == BlockFace.SELF;
            }
            boolean frame = this instanceof ItemFrame;
            if (!face.isCartesian() || !frame && (face == BlockFace.UP || face == BlockFace.DOWN)) {
                throw new IllegalArgumentException(face + " is not a valid facing direction");
            }
            need("Hanging.setFacingDirection");
            java.util.Map<String, Object> old = new java.util.LinkedHashMap<>();
            String key = frame ? "Facing" : "facing";
            Object was = nbt(this).get(key);
            if (was != null) {
                old.put(key, was);
            }
            face(this, face);
            return refresh(this, old, force, "Hanging.setFacingDirection");
        }
    }

    public interface KPaintingArt extends Painting {
        @Override
        default boolean setArt(org.bukkit.Art art) {
            return setArt(art, false);
        }

        @Override
        default boolean setArt(org.bukkit.Art art, boolean force) {
            VEntityKinds.notNull(art, "Art");
            need("Painting.setArt");
            java.util.Map<String, Object> old = new java.util.LinkedHashMap<>();
            Object was = nbt(this).get("variant");
            if (was != null) {
                old.put("variant", was);
            }
            merge(this, "variant", art.getKey().toString());
            return refresh(this, old, force, "Painting.setArt");
        }
    }

    // ----- Entity-wide reads (VEntity and VEntityLiving call these)

    static org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason spawnReason(Entity e) {
        int reason = (int) spawnReasonCode(e);
        // as Paper: a mob its chunk started with got no reason and reads NATURAL
        return reason == HUT_MOB
                ? org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CHUNK_GEN
                : WorldEvents.reason(
                        reason == SoulEvents.SPAWN_REASON_CHUNK_GENERATION ? SoulEvents.SPAWN_REASON_NATURAL : reason);
    }

    /** The server's reason, or {@link #HUT_MOB}; what a removed entity keeps. */
    static double spawnReasonCode(Entity e) {
        double reason = number(e, SPAWN_REASON, "Entity.getEntitySpawnReason");
        // once saved and loaded, the server knows a structure's mob only as 0, DEFAULT
        if (reason != SoulEvents.SPAWN_REASON_STRUCTURE && reason != 0
                || e.getType() != org.bukkit.entity.EntityType.WITCH
                        && e.getType() != org.bukkit.entity.EntityType.CAT) {
            return reason;
        }
        MemorySegment at = read(e.getUniqueId(), ORIGIN);
        return at != null
                        && at.get(JAVA_INT, SoulCore.Value.tag) == SoulCore.VALUE_TAG_VEC3
                        && hutMob(
                                e.getType(),
                                at.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                                at.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z))
                ? HUT_MOB
                : reason;
    }

    /** The reason of a swamp hut's mobs ({@link #hutMob}), which is none of the server's. */
    private static final int HUT_MOB = -1;

    /**
     * Whether a mob a structure placed at x and z is the witch or the cat of a swamp hut: Paper gives only
     * these two the reason CHUNK_GEN, all others DEFAULT. The hut puts them in the middle of a block, where
     * no cat of a village's templates is.
     */
    static boolean hutMob(org.bukkit.entity.EntityType type, double x, double z) {
        return (type == org.bukkit.entity.EntityType.WITCH || type == org.bukkit.entity.EntityType.CAT)
                && x - Math.floor(x) == 0.5
                && z - Math.floor(z) == 0.5;
    }

    /** Whether the server added this entity as one of the mobs a new chunk starts with. */
    static boolean ofNewChunk(UUID entity) {
        MemorySegment reason = read(entity, SPAWN_REASON);
        return reason != null && Api.number(reason) == SoulEvents.SPAWN_REASON_CHUNK_GENERATION;
    }

    /** A property's value in the scratch memory, null when the server does not answer. */
    private static MemorySegment read(UUID entity, int prop) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        return SoulEntities.get(Ctx.current(), s.uuid(entity), prop, out) == SoulCore.STATUS_OK ? out : null;
    }

    static Location origin(Entity e) {
        Location at = location(e, ORIGIN, "Entity.getOrigin");
        if (at == null) {
            return null;
        }
        UUID world = uuid(e, ORIGIN_WORLD, "Entity.getOrigin");
        World w = world == null ? null : org.bukkit.Bukkit.getWorld(world);
        at.setWorld(w != null ? w : e.getWorld());
        return at;
    }

    static Player player(UUID id) {
        return id == null ? null : org.bukkit.Bukkit.getPlayer(id);
    }
}
