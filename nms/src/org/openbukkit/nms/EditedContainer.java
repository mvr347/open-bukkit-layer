// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;

/**
 * The blocks or biomes of a section of Soulshale's world as Mojang's palette, 16 entries per axis:
 * a plugin writes into it as into Paper's section, what it changed goes to Soulshale
 * ({@link ChunkEdits}).
 */
public final class EditedContainer<T> extends PalettedContainer<T> {
    static final int SIZE = 4096;

    private final ChunkEdits edits;
    final int chunkX;
    final int sectionY;
    final int chunkZ;
    /** Whether it holds block states, else biomes. */
    final boolean states;
    /** The changed entries, null while there are none. */
    private long[] changed;

    /** {@code indices} into {@code entries}, null when all are the first one. */
    EditedContainer(
            ChunkEdits edits,
            int chunkX,
            int sectionY,
            int chunkZ,
            boolean states,
            Strategy<T> strategy,
            List<T> entries,
            short[] indices) {
        super(entries.getFirst(), strategy);
        this.edits = edits;
        this.chunkX = chunkX;
        this.sectionY = sectionY;
        this.chunkZ = chunkZ;
        this.states = states;
        if (indices != null && entries.size() > 1) {
            fill(strategy, entries, indices);
        }
    }

    private void fill(Strategy<T> strategy, List<T> entries, short[] indices) {
        int[] values = new int[SIZE];
        for (int i = 0; i < SIZE; i++) {
            values[i] = indices[i] & 0xffff;
        }
        // As Mojang stores a palette of this size
        int bits = Math.max(states ? 4 : 1, Mth.ceillog2(entries.size()));
        long[] packed = new SimpleBitStorage(bits, SIZE, values).getRaw();
        PalettedContainer<T> unpacked = PalettedContainer.unpack(
                        strategy, new PalettedContainerRO.PackedData<>(entries, Optional.of(Arrays.stream(packed))))
                .getOrThrow();
        Fields.set(this, PalettedContainer.class, "data", Fields.get(unpacked, PalettedContainer.class, "data"));
    }

    private static int index(int x, int y, int z) {
        return (y << 4 | z) << 4 | x;
    }

    /** The entries changed since the last call, null for none. */
    long[] takeChanged() {
        long[] taken = changed;
        changed = null;
        return taken;
    }

    private void changed(int index) {
        if (changed == null) {
            changed = new long[SIZE / 64];
            changed[index >> 6] |= 1L << index;
            edits.changed(this);
        } else {
            changed[index >> 6] |= 1L << index;
        }
    }

    /** As {@link #changed(int)} for a bit per entry, told to the edits at once. */
    private void changed(long[] entries) {
        if (changed == null) {
            changed = entries;
            edits.changed(this);
            return;
        }
        for (int i = 0; i < entries.length; i++) {
            changed[i] |= entries[i];
        }
    }

    @Override
    public T getAndSet(int x, int y, int z, T value) {
        T old = super.getAndSet(x, y, z, value);
        if (old != value) {
            changed(index(x, y, z));
        }
        return old;
    }

    @Override
    public T getAndSetUnchecked(int x, int y, int z, T value) {
        T old = super.getAndSetUnchecked(x, y, z, value);
        if (old != value) {
            changed(index(x, y, z));
        }
        return old;
    }

    @Override
    public void set(int x, int y, int z, T value) {
        getAndSet(x, y, z, value);
    }

    @Override
    public void setUnchecked(int x, int y, int z, T value) {
        getAndSetUnchecked(x, y, z, value);
    }

    /** The entries of the box that hold another value are the changed ones: noted before the palette's own fill. */
    @Override
    public void fillUnchecked(int fromX, int fromY, int fromZ, int toX, int toY, int toZ, T value) {
        long[] differing = new long[SIZE / 64];
        boolean any = false;
        int lastRow = index(0, toY, toZ);
        for (int row = index(0, fromY, fromZ); row <= lastRow; row += 16) {
            int z = row >> 4 & 15;
            if (z < fromZ || z > toZ) {
                continue;
            }
            for (int entry = row + fromX; entry <= row + toX; entry++) {
                if (get(entry) != value) {
                    differing[entry >> 6] |= 1L << entry;
                    any = true;
                }
            }
        }
        if (any) {
            super.fillUnchecked(fromX, fromY, fromZ, toX, toY, toZ, value);
            changed(differing);
        }
    }

    @Override
    public void read(FriendlyByteBuf buffer) {
        super.read(buffer);
        for (int i = 0; i < SIZE; i++) {
            changed(i);
        }
    }
}
