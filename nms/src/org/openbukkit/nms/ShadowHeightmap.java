// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * A heightmap of a {@link ShadowChunk}. {@link #update} does what Mojang's does, but looks for the
 * next block below in the section's palettes: a large edit that removes the top of each column
 * looks through thousands of blocks.
 */
public final class ShadowHeightmap extends Heightmap {
    private final ShadowChunk chunk;
    private final Types type;
    private final BitStorage heights;

    ShadowHeightmap(ShadowChunk chunk, Types type) {
        super(chunk, type);
        this.chunk = chunk;
        this.type = type;
        heights = (BitStorage) Fields.get(this, Heightmap.class, "data");
    }

    @Override
    public boolean update(int x, int y, int z, BlockState state) {
        if (!chunk.kept()) {
            return super.update(x, y, z, state);
        }
        int first = getFirstAvailable(x, z);
        if (y <= first - 2) {
            return false;
        }
        int height;
        if (type.isOpaque().test(state)) {
            if (y < first) {
                return false;
            }
            height = y + 1;
        } else if (first - 1 == y) {
            height = chunk.highest(type.isOpaque(), x, y - 1, z) + 1;
        } else {
            return false;
        }
        heights.set(x + z * 16, height - chunk.getMinY());
        return true;
    }
}
