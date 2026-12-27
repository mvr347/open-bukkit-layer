// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ComplexEntityPart;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EnderSignal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FishHook;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Entity API that runs the game's own code ({@code soulshale.entities} 1.6): fishing hooks,
 * eyes of ender, a boat's status and the parts of the ender dragon. Leads and sleep live with
 * the entities and players they belong to.
 */
final class VEntityGameActs {
    private VEntityGameActs() {}

    /** Vanilla's {@code EnderDragon.subEntities} count. */
    private static final int DRAGON_PARTS = 8;

    static void register() {
        VEntityKinds.register(FishHook.class, KFishHook.class);
        VEntityKinds.register(EnderSignal.class, KEnderSignalActs.class);
        VEntityKinds.register(org.bukkit.entity.Boat.class, KBoatStatus.class);
        VEntityKinds.register(EnderDragon.class, KDragonParts.class);
    }

    /** A property as the {@code Value} record the server wrote. Throws when the call fails. */
    static MemorySegment value(Entity e, int prop, String what) {
        var draft = VWorldGaps.Unspawned.state(e);
        if (draft != null) return DraftProps.value(e, draft, prop);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        Ctx.check(SoulEntities.get(Ctx.current(), s.uuid(e.getUniqueId()), prop, out), what);
        return out;
    }

    static int integer(Entity e, int prop, String what) {
        return (int) value(e, prop, what).get(JAVA_LONG, SoulCore.Value.i);
    }

    static void setNumber(Entity e, int prop, double v, String what) {
        var draft = VWorldGaps.Unspawned.state(e);
        if (draft != null) {
            draft.setProperty(prop, v);
            return;
        }
        Ctx.check(Api.setProp(e.getUniqueId(), prop, v), what);
    }

    /** Sets a property to a record built in the scratch memory just before. */
    static void set(Entity e, int prop, MemorySegment value, String what) {
        var draft = VWorldGaps.Unspawned.state(e);
        if (draft != null) {
            DraftProps.set(draft, prop, value);
            return;
        }
        var s = Native.scratchKept();
        Ctx.check(SoulEntities.set(Ctx.current(), s.uuid(e.getUniqueId()), prop, value), what);
    }

    /** A blank {@code Value} record with a tag, first in the reset scratch memory. */
    static MemorySegment record(int tag) {
        MemorySegment rec = Native.scratch().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, tag);
        return rec;
    }

    static MemorySegment vec(Location l) {
        MemorySegment rec = record(SoulCore.VALUE_TAG_VEC3);
        rec.set(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x, l.getX());
        rec.set(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y, l.getY());
        rec.set(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z, l.getZ());
        return rec;
    }

    static Location location(World world, MemorySegment v) {
        return new Location(
                world,
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y),
                v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z));
    }

    static void sameWorld(Entity e, Location l, String message) {
        VEntityKinds.notNull(l, "Location");
        if (l.getWorld() != null && !l.getWorld().equals(e.getWorld())) {
            throw new IllegalArgumentException(message);
        }
    }

    /** {@code FishingHook}: its state, the hooked entity and the times of the fish. */
    public interface KFishHook extends FishHook {
        @Override
        default FishHook.HookState getState() {
            return FishHook.HookState.values()[integer(this, SoulEntities.PROP_HOOK_STATE, "FishHook.getState")];
        }

        @Override
        default boolean isInOpenWater() {
            return integer(this, SoulEntities.PROP_HOOK_OPEN_WATER, "FishHook.isInOpenWater") != 0;
        }

        @Override
        default Entity getHookedEntity() {
            MemorySegment v = value(this, SoulEntities.PROP_HOOK_HOOKED, "FishHook.getHookedEntity");
            UUID id = Native.uuid(v.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
            return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0
                    ? null
                    : VEntityKinds.entity(id);
        }

        @Override
        default void setHookedEntity(Entity entity) {
            if (entity != null && !entity.getWorld().equals(getWorld())) {
                throw new IllegalArgumentException("Cannot hook an entity in another world");
            }
            MemorySegment rec = record(SoulCore.VALUE_TAG_UUID);
            if (entity != null) {
                MemorySegment.copy(
                        Native.scratchKept().uuid(entity.getUniqueId()),
                        0,
                        rec,
                        SoulCore.Value.uuid,
                        SoulCore.Uuid.SIZE);
            }
            set(this, SoulEntities.PROP_HOOK_HOOKED, rec, "FishHook.setHookedEntity");
        }

        @Override
        default boolean pullHookedEntity() {
            return VEntityActions.flag(
                    this, SoulEntities.ENTITY_ACTION_HOOK_PULL, 0, null, "FishHook.pullHookedEntity");
        }

        @Override
        default int getWaitTime() {
            return integer(this, SoulEntities.PROP_HOOK_LURE_TIME, "FishHook.getWaitTime");
        }

        @Override
        default void setWaitTime(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("Wait time must be positive");
            }
            setNumber(this, SoulEntities.PROP_HOOK_LURE_TIME, ticks, "FishHook.setWaitTime");
        }

        @Override
        default int getTimeUntilBite() {
            return integer(this, SoulEntities.PROP_HOOK_BITE_TIME, "FishHook.getTimeUntilBite");
        }

        @Override
        default void setTimeUntilBite(int ticks) {
            if (ticks <= 0) {
                throw new IllegalArgumentException("ticks must be positive");
            }
            setNumber(this, SoulEntities.PROP_HOOK_BITE_TIME, ticks, "FishHook.setTimeUntilBite");
        }
    }

    /** {@code EyeOfEnder}: its target, life and drop. */
    public interface KEnderSignalActs extends EnderSignal {
        @Override
        default Location getTargetLocation() {
            MemorySegment v = value(this, SoulEntities.PROP_EYE_TARGET, "EnderSignal.getTargetLocation");
            return v.get(JAVA_INT, SoulCore.Value.tag) == SoulCore.VALUE_TAG_VEC3 ? location(getWorld(), v) : null;
        }

        @Override
        default void setTargetLocation(Location location) {
            setTargetLocation(location, true);
        }

        /** {@code update}: as {@code signalTo} (at most 12 blocks on, new life and drop roll); else the target as it is. */
        @Override
        default void setTargetLocation(Location location, boolean update) {
            sameWorld(this, location, "Cannot target EnderSignal across worlds");
            int prop = update ? SoulEntities.PROP_EYE_SIGNAL_TO : SoulEntities.PROP_EYE_TARGET;
            set(this, prop, vec(location), "EnderSignal.setTargetLocation");
        }

        @Override
        default boolean getDropItem() {
            return integer(this, SoulEntities.PROP_EYE_DROP, "EnderSignal.getDropItem") != 0;
        }

        @Override
        default void setDropItem(boolean drop) {
            setNumber(this, SoulEntities.PROP_EYE_DROP, drop ? 1 : 0, "EnderSignal.setDropItem");
        }

        @Override
        default int getDespawnTimer() {
            return integer(this, SoulEntities.PROP_EYE_LIFE, "EnderSignal.getDespawnTimer");
        }

        @Override
        default void setDespawnTimer(int timer) {
            setNumber(this, SoulEntities.PROP_EYE_LIFE, timer, "EnderSignal.setDespawnTimer");
        }
    }

    /** {@code AbstractBoat.Status}: Bukkit's statuses are Vanilla's after {@code NOT_IN_WORLD}. */
    public interface KBoatStatus extends org.bukkit.entity.Boat {
        @Override
        default org.bukkit.entity.Boat.Status getStatus() {
            int status = integer(this, SoulEntities.PROP_BOAT_STATUS, "Boat.getStatus");
            org.bukkit.entity.Boat.Status[] all = org.bukkit.entity.Boat.Status.values();
            return status >= 0 && status + 1 < all.length
                    ? all[status + 1]
                    : org.bukkit.entity.Boat.Status.NOT_IN_WORLD;
        }
    }

    /** {@code EnderDragon.subEntities}: its eight parts. */
    public interface KDragonParts extends EnderDragon {
        @Override
        default Set<ComplexEntityPart> getParts() {
            Set<ComplexEntityPart> parts = new LinkedHashSet<>();
            for (int i = 0; i < DRAGON_PARTS; i++) {
                parts.add(VDragonPart.of(this, i));
            }
            return parts;
        }
    }

    /** A part of an ender dragon ({@code EnderDragonPart}): where it is, the rest is its dragon's. */
    public abstract static class VDragonPart implements org.bukkit.entity.EnderDragonPart {
        private static final MethodHandle NEW = Impl.constructor(VDragonPart.class, EnderDragon.class, int.class);

        private static final org.bukkit.entity.Entity.Spigot SPIGOT = new org.bukkit.entity.Entity.Spigot();

        private final EnderDragon parent;
        private final int index;

        protected VDragonPart(EnderDragon parent, int index) {
            this.parent = parent;
            this.index = index;
        }

        static VDragonPart of(EnderDragon parent, int index) {
            try {
                return (VDragonPart) NEW.invokeExact(parent, index);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public EnderDragon getParent() {
            return parent;
        }

        @Override
        public Location getLocation() {
            MemorySegment v = VEntityActions.act(
                    parent, SoulEntities.ENTITY_ACTION_DRAGON_PART, index, null, null, "EnderDragonPart.getLocation");
            return location(parent.getWorld(), v);
        }

        @Override
        public Location getLocation(Location loc) {
            if (loc == null) {
                return null;
            }
            Location at = getLocation();
            loc.setWorld(at.getWorld());
            loc.set(at.getX(), at.getY(), at.getZ());
            return loc;
        }

        @Override
        public World getWorld() {
            return parent.getWorld();
        }

        @Override
        public int getEntityId() {
            return parent.getEntityId() + 1 + index;
        }

        @Override
        public UUID getUniqueId() {
            return UUID.nameUUIDFromBytes(
                    (parent.getUniqueId() + "/" + index).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        @Override
        public EntityType getType() {
            return EntityType.UNKNOWN;
        }

        @Override
        public boolean isValid() {
            return parent.isValid();
        }

        @Override
        public boolean isDead() {
            return parent.isDead();
        }

        @Override
        public org.bukkit.Server getServer() {
            return parent.getServer();
        }

        @Override
        public org.bukkit.entity.Entity.Spigot spigot() {
            return SPIGOT;
        }

        @Override
        public double getHealth() {
            return parent.getHealth();
        }

        @Override
        public void setHealth(double health) {
            parent.setHealth(health);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VDragonPart p && p.parent.equals(parent) && p.index == index;
        }

        @Override
        public int hashCode() {
            return parent.hashCode() * 31 + index;
        }

        @Override
        public String toString() {
            return "VDragonPart{parent=" + parent + ",index=" + index + "}";
        }
    }
}
