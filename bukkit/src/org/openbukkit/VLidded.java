// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.abi.SoulBlocks;

/**
 * Paper's {@code Lidded} for chests, ender chests, barrels and shulker boxes (blocks 1.6): a plugin
 * holds the lid open like one more viewer until it closes it; {@code isOpen} is whether a plugin
 * holds it open.
 */
public interface VLidded extends org.bukkit.block.Lidded, org.bukkit.block.BlockState {
    private void hold(boolean open, String what) {
        if (!isPlaced()) {
            throw new IllegalStateException("The blockState must be placed to call this method");
        }
        NativeProps.setBlock(this, SoulBlocks.BLOCK_PROP_LID_OPEN, () -> NativeProps.flag(open), what);
    }

    @Override
    default void open() {
        hold(true, "Lidded.open");
    }

    @Override
    default void close() {
        hold(false, "Lidded.close");
    }

    @Override
    default boolean isOpen() {
        return isPlaced() && NativeProps.blockNumber(this, SoulBlocks.BLOCK_PROP_LID_OPEN, "Lidded.isOpen") != 0;
    }
}
