// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Goat;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Villager;
import org.bukkit.entity.ZombieVillager;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Entity actions that no property or data merge gives ({@code soulshale.entities} 1.2
 * {@code act}): a creeper's explosion, shearing, a goat's ram and the villager actions.
 */
final class VEntityActions {
    private VEntityActions() {}

    static void register() {
        VEntityKinds.register(Creeper.class, KCreeperActs.class);
        VEntityKinds.register(io.papermc.paper.entity.Shearable.class, KShearable.class);
        VEntityKinds.register(Goat.class, KGoatActs.class);
        VEntityKinds.register(Villager.class, KVillagerActs.class);
    }

    /** Runs an action; the {@code Value} record it wrote. Throws when the call fails. */
    static MemorySegment act(Entity entity, int action, long arg, UUID target, Location pos, String what) {
        MemorySegment out = Native.scratch().alloc(SoulCore.Value.SIZE);
        int status = act(entity, action, arg, target, pos, out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException(what + ": not possible for this entity or argument");
        }
        Ctx.check(status, what);
        return out;
    }

    /** Runs an action writing its {@code Value} to {@code out}; the call's status. */
    static int act(Entity entity, int action, long arg, UUID target, Location pos, MemorySegment out) {
        VEntityBase.checkLiveHandle(entity);
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulEntities.ActionSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEntities.ActionSpec.size, (int) SoulEntities.ActionSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.ActionSpec.action, action);
        spec.set(JAVA_LONG, SoulEntities.ActionSpec.arg, arg);
        if (target != null) {
            MemorySegment.copy(s.uuid(target), 0, spec, SoulEntities.ActionSpec.target, SoulCore.Uuid.SIZE);
        }
        if (pos != null) {
            long p = SoulEntities.ActionSpec.pos;
            spec.set(JAVA_INT, p + SoulCore.BlockPos.x, pos.getBlockX());
            spec.set(JAVA_INT, p + SoulCore.BlockPos.y, pos.getBlockY());
            spec.set(JAVA_INT, p + SoulCore.BlockPos.z, pos.getBlockZ());
        }
        return SoulEntities.act(Ctx.current(), s.uuid(entity.getUniqueId()), spec, out);
    }

    static boolean flag(Entity entity, int action, long arg, Location pos, String what) {
        return act(entity, action, arg, null, pos, what).get(JAVA_LONG, SoulCore.Value.i) != 0;
    }

    public interface KCreeperActs extends Creeper {
        @Override
        default void explode() {
            flag(this, SoulEntities.ENTITY_ACTION_CREEPER_EXPLODE, 0, null, "Creeper.explode");
        }
    }

    public interface KShearable extends io.papermc.paper.entity.Shearable {
        @Override
        default void shear(Sound.Source source) {
            flag(
                    this,
                    SoulEntities.ENTITY_ACTION_SHEAR,
                    VEntityKinds.notNull(source, "Source").ordinal(),
                    null,
                    "Shearable.shear");
        }

        @Override
        default boolean readyToBeSheared() {
            return VEntityProps.flag(this, SoulEntities.PROP_READY_TO_SHEAR);
        }
    }

    public interface KGoatActs extends Goat {
        @Override
        default void ram(LivingEntity target) {
            act(
                    this,
                    SoulEntities.ENTITY_ACTION_GOAT_RAM,
                    0,
                    VEntityKinds.notNull(target, "Target").getUniqueId(),
                    null,
                    "Goat.ram");
        }
    }

    public interface KVillagerActs extends Villager {
        @Override
        default boolean increaseLevel(int amount) {
            if (amount < 1) {
                throw new IllegalArgumentException("Level earned must be positive");
            }
            if (getVillagerLevel() + amount > 5) {
                throw new IllegalArgumentException("Final level reached after the donation ("
                        + (getVillagerLevel() + amount) + ") must be between [1, 5]");
            }
            return flag(
                    this, SoulEntities.ENTITY_ACTION_VILLAGER_INCREASE_LEVEL, amount, null, "Villager.increaseLevel");
        }

        @Override
        default boolean addTrades(int amount) {
            if (amount < 1) {
                throw new IllegalArgumentException("Number of trades unlocked must be positive");
            }
            if (getProfession() == Villager.Profession.NONE || getProfession() == Villager.Profession.NITWIT) {
                // Vanilla's villager without a trading profession gets no offers
                return false;
            }
            return flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_ADD_TRADES, amount, null, "Villager.addTrades");
        }

        @Override
        default boolean sleep(Location location) {
            VEntityKinds.notNull(location, "Location");
            if (location.getWorld() != null && !location.getWorld().equals(getWorld())) {
                throw new IllegalArgumentException("Cannot sleep across worlds");
            }
            return flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_SLEEP, 0, location, "Villager.sleep");
        }

        @Override
        default void wakeup() {
            if (!isSleeping() || !flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_WAKE_UP, 0, null, "Villager.wakeup")) {
                throw VEntity.answer("Cannot wakeup if not sleeping");
            }
        }

        @Override
        default void shakeHead() {
            flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_SHAKE_HEAD, 0, null, "Villager.shakeHead");
        }

        @Override
        default ZombieVillager zombify() {
            MemorySegment out = Native.scratch().alloc(SoulCore.Value.SIZE);
            int status = act(this, SoulEntities.ENTITY_ACTION_VILLAGER_ZOMBIFY, 0, null, null, out);
            if (status == SoulCore.STATUS_ERROR) {
                return null; // a plugin cancelled the conversion
            }
            Ctx.check(status, "Villager.zombify");
            if (this instanceof VEntity v) {
                // as Paper: the converted villager is gone at once, no snapshot of it is made
                v.keep(VEntity.KEPT_CONVERTED, 1);
            }
            UUID id = Native.uuid(out.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
            return Bukkit.getEntity(id) instanceof ZombieVillager z ? z : null;
        }

        @Override
        default void updateDemand() {
            flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_UPDATE_DEMAND, 0, null, "Villager.updateDemand");
        }

        @Override
        default void restock() {
            flag(this, SoulEntities.ENTITY_ACTION_VILLAGER_RESTOCK, 0, null, "Villager.restock");
        }
    }
}
