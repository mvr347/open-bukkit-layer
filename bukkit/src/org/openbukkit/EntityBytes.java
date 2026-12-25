// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/** Whole entity data as binary NBT. Refers to no class of nms.jar, which only NMS mode loads. */
final class EntityBytes {
    private EntityBytes() {}

    static boolean available() {
        return SoulEntities.hostMinor() >= 25;
    }

    /** The entity's whole data, read at once; null when no loaded world has it. */
    static byte[] read(UUID entity) {
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        return Ctx.found(SoulEntities.nbt_bytes(Ctx.current(), s.uuid(entity), sink), "Entity.saveWithoutId")
                ? Native.sunkBytes()
                : null;
    }
}
