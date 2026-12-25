// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulItems;
import org.openbukkit.jvm.Native;

/**
 * A stack's NBT on its way to the server: binary, which both sides handle fastest, or SNBT text
 * for what has no binary form and for large stacks.
 */
record StackNbt(byte[] binary, String text) {
    /**
     * The longest binary form sent. The server reads stacks of more than 65535 characters whole or
     * refuses them, so that a full container never arrives emptied; a value takes at most five times
     * its binary length as text ({@code -128b,} for one byte), so every larger one goes as text.
     */
    private static final int LONGEST = 13_000;

    static StackNbt of(Map<String, Object> nbt) {
        byte[] binary = BinaryNbt.writeOrNull(nbt);
        return binary != null && binary.length <= LONGEST
                ? new StackNbt(binary, null)
                : new StackNbt(null, Snbt.write(nbt));
    }

    int length() {
        return binary != null ? binary.length : text.length();
    }

    /** Makes the server's stack; its handle goes to {@code out}. Uses the thread's scratch memory. */
    int send(MemorySegment out) {
        var s = Native.scratchKept();
        if (binary == null) {
            return SoulItems.from_snbt(Native.plugin, s.str(text), out);
        }
        MemorySegment data = s.alloc(binary.length);
        MemorySegment.copy(binary, 0, data, JAVA_BYTE, 0, binary.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, binary.length);
        return SoulItems.from_nbt(Native.plugin, bytes, out);
    }
}
