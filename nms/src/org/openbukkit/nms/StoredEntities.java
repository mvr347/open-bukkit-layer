// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.Tag;

/**
 * The block entities of a chunk as the host wrote them ({@link ChunkHost#blockEntities}): where the
 * data of each one is, without making objects of it. A chunk of thousands of chests that a plugin
 * replaces needs only their positions.
 */
final class StoredEntities {
    static final String LIST = "block_entities";

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);

    private final byte[] nbt;
    private int at;
    /** Where each one's data starts in {@link #nbt}, then its x, y and z. */
    private int[] found = new int[64];

    private int count;

    StoredEntities(byte[] nbt) {
        this.nbt = nbt == null ? new byte[0] : nbt;
        if (this.nbt.length == 0) {
            return;
        }
        if (this.nbt[at++] != Tag.TAG_COMPOUND) {
            throw new IllegalStateException("The block entities are no compound");
        }
        at += 2 + length();
        for (int type; (type = this.nbt[at++]) != Tag.TAG_END; ) {
            int name = at + 2;
            int nameEnd = at += 2 + length();
            if (type == Tag.TAG_LIST
                    && new String(this.nbt, name, nameEnd - name, StandardCharsets.UTF_8).equals(LIST)
                    && this.nbt[at] == Tag.TAG_COMPOUND) {
                int size = (int) INT.get(this.nbt, at + 1);
                at += 5;
                found = new int[size * 4];
                for (int i = 0; i < size; i++) {
                    entity();
                }
            } else {
                skip(type);
            }
        }
    }

    /** The unsigned short at the cursor: the length of a string. */
    private int length() {
        return (short) SHORT.get(nbt, at) & 0xffff;
    }

    private void entity() {
        int base = count++ * 4;
        found[base] = at;
        for (int type; (type = nbt[at++]) != Tag.TAG_END; ) {
            int name = length();
            at += 2 + name;
            if (type == Tag.TAG_INT) {
                int axis = name == 1 ? nbt[at - 1] - 'x' : -1;
                if (axis >= 0 && axis < 3) {
                    found[base + 1 + axis] = (int) INT.get(nbt, at);
                }
                at += 4;
            } else {
                skip(type);
            }
        }
    }

    /** Moves past the value of a tag. */
    private void skip(int type) {
        switch (type) {
            case Tag.TAG_BYTE -> at += 1;
            case Tag.TAG_SHORT -> at += 2;
            case Tag.TAG_INT, Tag.TAG_FLOAT -> at += 4;
            case Tag.TAG_LONG, Tag.TAG_DOUBLE -> at += 8;
            case Tag.TAG_BYTE_ARRAY -> at += 4 + (int) INT.get(nbt, at);
            case Tag.TAG_INT_ARRAY -> at += 4 + 4 * (int) INT.get(nbt, at);
            case Tag.TAG_LONG_ARRAY -> at += 4 + 8 * (int) INT.get(nbt, at);
            case Tag.TAG_STRING -> at += 2 + length();
            case Tag.TAG_LIST -> {
                int element = nbt[at];
                int size = (int) INT.get(nbt, at + 1);
                at += 5;
                for (int i = 0; i < size; i++) {
                    skip(element);
                }
            }
            case Tag.TAG_COMPOUND -> {
                for (int inner; (inner = nbt[at++]) != Tag.TAG_END; ) {
                    at += 2 + length();
                    skip(inner);
                }
            }
            case Tag.TAG_END -> {}
            default -> throw new IllegalStateException("Unknown tag " + type + " in the block entities");
        }
    }

    int size() {
        return count;
    }

    BlockPos pos(int index) {
        return new BlockPos(found[index * 4 + 1], found[index * 4 + 2], found[index * 4 + 3]);
    }

    /** The data of one of them. */
    CompoundTag tag(int index) {
        int from = found[index * 4];
        try {
            return CompoundTag.TYPE.load(
                    new DataInputStream(new ByteArrayInputStream(nbt, from, nbt.length - from)),
                    NbtAccounter.unlimitedHeap());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The section Ys that hold one, each once. */
    int[] sections() {
        int[] ys = new int[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            int y = found[i * 4 + 2] >> 4;
            // In order of height as the host lists them: the last one, mostly.
            if (n == 0 || ys[n - 1] != y) {
                ys[n++] = y;
            }
        }
        return Arrays.stream(ys, 0, n).distinct().toArray();
    }
}
