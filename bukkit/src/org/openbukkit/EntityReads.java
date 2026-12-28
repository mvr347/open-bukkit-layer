// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Getters plugins call often, answered by one property of the entity instead of its whole saved
 * data. An entity the server does not have (removed, not added yet) answers from its data.
 */
final class EntityReads {
    private EntityReads() {}

    /** The property {@code prop} as the server has it; null where the entity's data answers. */
    private static MemorySegment value(Entity entity, int prop) {
        if (!(entity instanceof VEntity e)
                || e.removedData != null
                || e.shadow != null
                || VEntityKinds.detached(e) != null
                || e instanceof VPlayerProps p && p.answersKept()) return null;
        e.checkReadable();
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        return SoulEntities.get(Ctx.current(), s.uuid(e.uuid), prop, out) == SoulCore.STATUS_OK ? out : null;
    }

    /** Vanilla's {@code isSleeping} of a player: in a bed, not only in the pose a plugin gave it. */
    static boolean sleeping(VPlayer player) {
        MemorySegment pose = value(player, SoulEntities.PROP_POSE);
        if (pose != null && (int) Api.number(pose) != org.bukkit.entity.Pose.SLEEPING.ordinal()) {
            MemorySegment fixed = value(player, SoulEntities.PROP_POSE_FIXED);
            if (fixed != null && Api.number(fixed) == 0) return false;
        }
        return VEntityKinds.nbt(player).containsKey("sleeping_pos");
    }

    /** Whether a lead holds the entity (a mob or boat; no other entity takes one). */
    static boolean leashed(Entity e) {
        if (!(e instanceof io.papermc.paper.entity.Leashable)) return false;
        MemorySegment holder = holder(e);
        return holder != null
                ? !Native.uuid(holder.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE))
                        .equals(NOBODY)
                : VEntityKinds.nbt(e).get("leash") != null;
    }

    /** What holds the lead: an entity or a knot; null until it is loaded. Throws Paper's exception without a lead. */
    static Entity leashHolder(Entity e) {
        MemorySegment holder = e instanceof io.papermc.paper.entity.Leashable ? holder(e) : null;
        if (holder != null) {
            UUID uuid = Native.uuid(holder.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
            if (uuid.equals(NOBODY)) throw VEntityBase.answer("Entity not leashed");
            return VEntityKinds.entity(uuid);
        }
        // Vanilla saves the holder's UUID or the knot's position
        Object leash = VEntityKinds.nbt(e).get("leash");
        if (leash == null) throw VEntityBase.answer("Entity not leashed");
        if (leash instanceof java.util.Map<?, ?> m) return VEntityKinds.entity(VEntityBase.uuidOf(m.get("UUID")));
        if (!(leash instanceof int[] a && a.length == 3)) return null;
        var box = new org.bukkit.util.BoundingBox(a[0], a[1], a[2], a[0] + 1, a[1] + 1, a[2] + 1);
        return ((VWorld) e.getWorld())
                .entitiesIn(box, k -> k.getType() == EntityType.LEASH_KNOT).stream()
                        .findFirst()
                        .orElse(null);
    }

    private static final UUID NOBODY = new UUID(0, 0);

    private static MemorySegment holder(Entity e) {
        return SoulEntities.hostMinor() < 34 ? null : value(e, SoulEntities.PROP_LEASH_HOLDER);
    }
}
