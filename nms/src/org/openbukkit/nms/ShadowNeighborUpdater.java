// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import net.minecraft.world.level.redstone.NeighborUpdater;
import net.minecraft.world.level.redstone.Orientation;

/**
 * The neighbour updates of a shadow level ({@code updateNeighborsAt}, {@code neighborChanged},
 * {@code updateNeighbourForOutputSignal}): Soulshale runs them on the blocks of its world, in its
 * own order with the updates that run already.
 */
public final class ShadowNeighborUpdater extends CollectingNeighborUpdater {
    private final ShadowLevel level;

    ShadowNeighborUpdater(ShadowLevel level) {
        super(level, 0);
        this.level = level;
    }

    @Override
    public void updateNeighborsAtExceptFromFacing(BlockPos pos, Block source, Direction skip, Orientation orientation) {
        ChunkEdits edits = level.edits();
        if (edits != null) {
            edits.host()
                    .updateNeighbors(
                            level.dimensionName(),
                            pos.getX(),
                            pos.getY(),
                            pos.getZ(),
                            id(source.defaultBlockState()),
                            skip == null ? -1 : skip.get3DDataValue());
        }
    }

    @Override
    public void neighborChanged(BlockPos pos, Block source, Orientation orientation) {
        neighborChanged(pos, source, -1, false);
    }

    @Override
    public void neighborChanged(
            BlockState state, BlockPos pos, Block source, Orientation orientation, boolean movedByPiston) {
        neighborChanged(pos, source, id(state), movedByPiston);
    }

    private void neighborChanged(BlockPos pos, Block source, int state, boolean moved) {
        ChunkEdits edits = level.edits();
        if (edits != null) {
            edits.host()
                    .neighborChanged(
                            level.dimensionName(),
                            pos.getX(),
                            pos.getY(),
                            pos.getZ(),
                            id(source.defaultBlockState()),
                            state,
                            moved);
        }
    }

    /** Mojang's own step: the block takes its new shape through {@link ShadowLevel#setBlock}. */
    @Override
    public void shapeUpdate(
            Direction direction, BlockState neighbour, BlockPos pos, BlockPos neighbourPos, int flags, int limit) {
        NeighborUpdater.executeShapeUpdate(level, direction, pos, neighbourPos, neighbour, flags, limit);
    }

    private static int id(BlockState state) {
        return Block.BLOCK_STATE_REGISTRY.getIdOrThrow(state);
    }
}
