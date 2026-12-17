// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.block;

import net.minecraft.core.Direction;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/** Compatibility name of blocks: provides {@link #blockFaceToNotch(BlockFace)} (NMS mode). */
public abstract class CraftBlock implements Block {
    protected CraftBlock() {}

    public static Direction blockFaceToNotch(BlockFace face) {
        if (face == null) {
            return null;
        }
        return switch (face) {
            case DOWN -> Direction.DOWN;
            case UP -> Direction.UP;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
            case WEST -> Direction.WEST;
            case EAST -> Direction.EAST;
            default -> null;
        };
    }
}
