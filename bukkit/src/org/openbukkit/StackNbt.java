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

    /**
     * A string too long to be saved goes empty, as Paper saves it: the server refuses the stack
     * with it, or drops the whole component it is in.
     */
    static StackNbt of(Map<String, Object> nbt) {
        byte[] binary = BinaryNbt.writeOrNull(nbt);
        return binary != null && binary.length <= LONGEST
                ? new StackNbt(binary, null)
                : new StackNbt(null, Snbt.write(BinaryNbt.saved(nbt)));
    }

    /** A stack's SNBT with the strings too long to be saved empty ({@link #of}). */
    static String saved(String snbt) {
        return hasLong(snbt) ? Snbt.write(BinaryNbt.saved(Snbt.parse(snbt))) : snbt;
    }

    /** Whether a quoted string of the text may be too long to be saved: three bytes a character at most. */
    private static boolean hasLong(String snbt) {
        if (snbt.length() <= BinaryNbt.ALWAYS_FITS) return false;
        int start = -1;
        for (int i = 0; i < snbt.length(); i++) {
            char c = snbt.charAt(i);
            if (start < 0) {
                if (c == '"' || c == '\'') start = i;
            } else if (c == '\\') {
                i++;
            } else if (c == snbt.charAt(start)) {
                if (i - start > BinaryNbt.ALWAYS_FITS) return true;
                start = -1;
            }
        }
        return false;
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
