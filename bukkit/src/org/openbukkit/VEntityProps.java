// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Bee;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Spellcaster;
import org.bukkit.entity.Strider;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Vex;
import org.bukkit.entity.Wolf;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * The entity properties and calls of entities 1.3 and 2.4 (#550): damage with a source, tame,
 * playing dead, spells, shivering, charging and the anger of neutral mobs.
 */
final class VEntityProps {
    private VEntityProps() {}

    /** Vanilla's {@code PERSISTENT_ANGER_TIME} of wolves: 20 to 39 seconds. */
    private static final int ANGER_MIN = 400;

    private static final int ANGER_MAX = 780;

    /** Paper's {@code PigZombie.setAngry(true)}: 400 ticks of anger. */
    private static final int PIG_ZOMBIE_ANGER = 400;

    static void register() {
        VEntityKinds.register(Tameable.class, KTamed.class);
        VEntityKinds.register(Axolotl.class, KPlayingDead.class);
        VEntityKinds.register(Spellcaster.class, KSpellcaster.class);
        VEntityKinds.register(Strider.class, KShivering.class);
        VEntityKinds.register(Vex.class, KVexCharging.class);
        VEntityKinds.register(Ghast.class, KGhastCharging.class);
        VEntityKinds.register(Bee.class, KBeeAnger.class);
        VEntityKinds.register(PigZombie.class, KPigZombieAnger.class);
        VEntityKinds.register(Wolf.class, KWolfAnger.class);
    }

    /** A property of the entity, {@code fallback} when the server has none for it. */
    static double get(Entity e, int prop, double fallback) {
        if (e instanceof VEntity v) return v.prop(prop, fallback);
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(e.getUniqueId(), prop, status);
        Ctx.check(status[0], "Entity property " + prop);
        return value;
    }

    static boolean flag(Entity e, int prop) {
        return get(e, prop, 0) != 0;
    }

    static void set(Entity e, int prop, double value, String what) {
        if (e instanceof VEntity v) {
            v.setProp(prop, value, what);
            return;
        }
        Native.scratch();
        Ctx.check(Api.setProp(e.getUniqueId(), prop, value), what);
    }

    /** The ticks left of a neutral mob's anger ({@code getRemainingPersistentAngerTime}). */
    static int anger(Entity e) {
        double end = get(e, SoulEntities.prop.ANGER_END, -1);
        if (end < 0) {
            return 0;
        }
        long left = (long) end - e.getWorld().getGameTime();
        return Math.clamp(left, 0, Integer.MAX_VALUE);
    }

    /** {@code setRemainingPersistentAngerTime}: angry for {@code ticks} from now, not angry for 0 or less. */
    static void setAnger(Entity e, int ticks, String what) {
        double end = ticks > 0 ? (double) (e.getWorld().getGameTime() + ticks) : -1;
        set(e, SoulEntities.prop.ANGER_END, end, what);
    }

    /**
     * Paper's {@code damage(amount, source)}: a player hits with {@code player_attack}, another
     * living entity with {@code mob_attack}, anything else is {@code generic} damage.
     */
    static void damage(LivingEntity target, double amount, Entity source) {
        if (source instanceof HumanEntity) {
            damage(target, amount, "minecraft:player_attack", source, source, null);
        } else if (source instanceof LivingEntity) {
            damage(target, amount, "minecraft:mob_attack", source, source, null);
        } else {
            damage(target, amount, "minecraft:generic", null, null, null);
        }
    }

    static void damage(LivingEntity target, double amount, DamageSource source) {
        if (source == null) {
            throw new IllegalArgumentException("DamageSource cannot be null");
        }
        Entity direct = source.getDirectEntity();
        damage(
                target,
                amount,
                source.getDamageType().getKey().toString(),
                source.getCausingEntity(),
                direct != null ? direct : source.getCausingEntity(),
                source.getDamageLocation());
    }

    /** {@code hurtServer} on the entity's world. */
    private static void damage(
            LivingEntity target, double amount, String type, Entity causing, Entity direct, Location pos) {
        VEntityBase.checkLiveHandle(target);
        VEntityBase.checkLiveHandle(causing);
        VEntityBase.checkLiveHandle(direct);
        if (Ctx.asyncTask() && target.getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorldAndWait(w.id, () -> {
                damage(target, amount, type, causing, direct, pos);
                return null;
            });
            return;
        }
        UUID uuid = target.getUniqueId();
        UUID cause = causing != null ? causing.getUniqueId() : null;
        UUID hit = direct != null ? direct.getUniqueId() : null;
        double[] at = pos != null ? new double[] {pos.getX(), pos.getY(), pos.getZ()} : null;
        // an armor stand a hit breaks at once keeps its data, as Paper's detached entity its fields
        Object[] before =
                target instanceof org.bukkit.entity.ArmorStand && target instanceof VEntity v ? v.dataNow() : null;
        int status = hurt(uuid, (float) amount, type, cause, hit, at);
        if (before != null && status == SoulCore.status.OK) {
            ((VEntity) target).keepIfGone(before);
        }
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && target.getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorld(w.id, () -> {
                if (target.isValid()) {
                    hurt(uuid, (float) amount, type, cause, hit, at);
                }
            });
            return;
        }
        if (status == SoulCore.status.INVALID_ARGUMENT) {
            throw new IllegalArgumentException("Damageable.damage: the amount or the location is not finite");
        }
        Ctx.check(status, "Damageable.damage");
    }

    private static int hurt(UUID entity, float amount, String type, UUID causing, UUID direct, double[] pos) {
        int key = Api.key(type);
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulEntities.DamageSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEntities.DamageSpec.size, (int) SoulEntities.DamageSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.DamageSpec.kind, key);
        if (causing != null) {
            MemorySegment.copy(s.uuid(causing), 0, spec, SoulEntities.DamageSpec.causing, SoulCore.Uuid.SIZE);
        }
        if (direct != null) {
            MemorySegment.copy(s.uuid(direct), 0, spec, SoulEntities.DamageSpec.direct, SoulCore.Uuid.SIZE);
        }
        if (pos != null) {
            spec.set(JAVA_INT, SoulEntities.DamageSpec.has_pos, 1);
            spec.set(JAVA_DOUBLE, SoulEntities.DamageSpec.pos + SoulCore.Vec3.x, pos[0]);
            spec.set(JAVA_DOUBLE, SoulEntities.DamageSpec.pos + SoulCore.Vec3.y, pos[1]);
            spec.set(JAVA_DOUBLE, SoulEntities.DamageSpec.pos + SoulCore.Vec3.z, pos[2]);
        }
        MemorySegment out = s.alloc(8);
        return SoulEntities.damage(Ctx.current(), s.uuid(entity), amount, spec, out);
    }

    public interface KTamed extends Tameable {
        /** Tame or wild: a wild animal loses its owner, a wolf gets its tame or wild health. */
        @Override
        default void setTamed(boolean tame) {
            set(this, SoulEntities.prop.TAMED, tame ? 1 : 0, "Tameable.setTamed");
        }
    }

    public interface KPlayingDead extends Axolotl {
        @Override
        default boolean isPlayingDead() {
            return flag(this, SoulEntities.prop.PLAYING_DEAD);
        }

        @Override
        default void setPlayingDead(boolean dead) {
            set(this, SoulEntities.prop.PLAYING_DEAD, dead ? 1 : 0, "Axolotl.setPlayingDead");
        }
    }

    public interface KSpellcaster extends Spellcaster {
        /** Bukkit's spells are Vanilla's {@code IllagerSpell} ids in order. */
        @Override
        default Spellcaster.Spell getSpell() {
            Spellcaster.Spell[] spells = Spellcaster.Spell.values();
            int id = (int) VEntityProps.get(this, SoulEntities.prop.SPELL, 0);
            return id >= 0 && id < spells.length ? spells[id] : Spellcaster.Spell.NONE;
        }

        @Override
        default void setSpell(Spellcaster.Spell spell) {
            set(
                    this,
                    SoulEntities.prop.SPELL,
                    VEntityKinds.notNull(spell, "Spell").ordinal(),
                    "Spellcaster.setSpell");
        }
    }

    public interface KShivering extends Strider {
        @Override
        default boolean isShivering() {
            return flag(this, SoulEntities.prop.SHIVERING);
        }

        @Override
        default void setShivering(boolean shivering) {
            set(this, SoulEntities.prop.SHIVERING, shivering ? 1 : 0, "Strider.setShivering");
        }
    }

    public interface KVexCharging extends Vex {
        @Override
        default boolean isCharging() {
            return flag(this, SoulEntities.prop.CHARGING);
        }

        @Override
        default void setCharging(boolean charging) {
            set(this, SoulEntities.prop.CHARGING, charging ? 1 : 0, "Vex.setCharging");
        }
    }

    public interface KGhastCharging extends Ghast {
        @Override
        default boolean isCharging() {
            return flag(this, SoulEntities.prop.CHARGING);
        }

        @Override
        default void setCharging(boolean charging) {
            set(this, SoulEntities.prop.CHARGING, charging ? 1 : 0, "Ghast.setCharging");
        }
    }

    public interface KBeeAnger extends Bee {
        @Override
        default int getAnger() {
            return anger(this);
        }

        @Override
        default void setAnger(int ticks) {
            VEntityProps.setAnger(this, ticks, "Bee.setAnger");
        }
    }

    public interface KPigZombieAnger extends PigZombie {
        @Override
        default int getAnger() {
            return anger(this);
        }

        @Override
        default void setAnger(int ticks) {
            VEntityProps.setAnger(this, ticks, "PigZombie.setAnger");
        }

        @Override
        default boolean isAngry() {
            return anger(this) > 0;
        }

        @Override
        default void setAngry(boolean angry) {
            VEntityProps.setAnger(this, angry ? PIG_ZOMBIE_ANGER : 0, "PigZombie.setAngry");
        }
    }

    public interface KWolfAnger extends Wolf {
        @Override
        default boolean isAngry() {
            return anger(this) > 0;
        }

        /** {@code startPersistentAngerTimer} (20 to 39 seconds) or {@code stopBeingAngry}. */
        @Override
        default void setAngry(boolean angry) {
            int ticks = angry ? ThreadLocalRandom.current().nextInt(ANGER_MIN, ANGER_MAX + 1) : 0;
            VEntityProps.setAnger(this, ticks, "Wolf.setAngry");
        }
    }
}
