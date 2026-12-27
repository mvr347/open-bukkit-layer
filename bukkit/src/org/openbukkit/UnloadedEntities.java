// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * Entities plugins hold that left the world with their chunk. As on Paper they are the same ones
 * while the chunk is in memory (entities 1.35): a removal counts, and once the chunk loads again
 * the object is valid again. After that an entity loaded again is another one.
 */
final class UnloadedEntities {
    private UnloadedEntities() {}

    /** {@code Entity.remove}: the entity does not come back with its chunk; when it is too late only the event is called. */
    static void remove(VEntityCommon e) {
        VEntityCommon last = kept(e);
        if (last == null) return;
        PaperRefusals.syncEvent("EntityRemoveEvent");
        last.removeAsked = true;
        ApiEvents.removedOutsideWorld(e);
        if (SoulEntities.hostMinor() >= 35 && !removeStored(last)) {
            // An event whose place does not let go of the world: once it is over.
            Layer.server.scheduler.onMain(() -> {
                if (last.goneNow() || !inMemory(last)) {
                    removeStored(last);
                } else {
                    // loaded again meanwhile
                    SoulEntities.remove(Ctx.current(), Native.scratch().uuid(last.uuid));
                }
            });
        }
    }

    /** Takes the entity out of its chunk's stored ones; false where this thread's callback may not. */
    private static boolean removeStored(VEntityCommon e) {
        var s = Native.scratch();
        int status = SoulEntities.remove_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid), s.alloc(4));
        return status != SoulCore.STATUS_WRONG_OWNER;
    }

    /** The facade that keeps the state of the entity, which left with its chunk and no plugin removed since; else null. */
    private static VEntityCommon kept(VEntityCommon e) {
        VEntityCommon last = e.life != 0 ? e : VEntityCommon.REMOVED.get(e.uuid);
        return last != null && last.removedData == e.removedData && last.life != 0 && !last.removeAsked ? last : null;
    }

    /** Whether the server has the entity as the same one, stored with its chunk or in the world again. */
    private static boolean inMemory(VEntityCommon e) {
        if (SoulEntities.hostMinor() < 35) return false;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SoulEntities.is_unloaded(Ctx.current(), e.world.nativeWorld(), s.uuid(e.uuid), out) == SoulCore.STATUS_OK
                && out.get(JAVA_INT, 0) != 0;
    }

    /** Whether the entity out of its world is not dead: Paper's is not while its chunk is only hidden. */
    static boolean alive(VEntityCommon e) {
        return kept(e) != null
                && !(e instanceof org.bukkit.entity.LivingEntity living && !(living.getHealth() > 0))
                && inMemory(e);
    }

    /** Whether the entity is in the world again before its chunk left memory; its facade is valid again from now on. */
    static boolean sameAgain(VEntityCommon e) {
        if (e.life == 0 || e.removeAsked || !Ctx.mine() || !inMemory(e) || e.goneNow()) return false;
        e.life = 0;
        e.removedGoals = null;
        e.removedRiders = null;
        e.lastEpoch = -1;
        VEntityCommon.REMOVED.remove(e.uuid, e);
        e.removedData = null;
        Facades.added((VEntity) e);
        return true;
    }

    /** The facade of the entity {@code uuid} from before its chunk was hidden, when it is that one again ({@link #sameAgain}). */
    static VEntity backAgain(VWorld world, UUID uuid) {
        return VEntityCommon.REMOVED.get(uuid) instanceof VEntity v
                        && v.world == world
                        && v.removedData != null
                        && sameAgain(v)
                ? v
                : null;
    }
}
