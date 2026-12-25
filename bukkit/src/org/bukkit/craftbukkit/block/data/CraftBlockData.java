// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.block.data;

import org.bukkit.block.data.BlockData;
import org.openbukkit.NmsMode;

/** Compatibility name of block data: {@link #getState()} as Mojang's block state (NMS mode). */
public abstract class CraftBlockData implements BlockData {
    protected CraftBlockData() {}

    @Override
    public abstract BlockData clone();

    /** A field by field copy of this block data ({@code Object.clone}). */
    protected final Object fieldCopy() throws CloneNotSupportedException {
        return super.clone();
    }

    /** The block state id (the same ids on both sides: NMS mode checks them at start). */
    protected abstract int stateId();

    public net.minecraft.world.level.block.state.BlockState getState() {
        NmsMode.require("CraftBlockData.getState");
        return (net.minecraft.world.level.block.state.BlockState) NmsMode.blockState(stateId());
    }

    public static CraftBlockData fromData(net.minecraft.world.level.block.state.BlockState state) {
        NmsMode.require("CraftBlockData.fromData");
        return (CraftBlockData) org.openbukkit.VBlockData.of(net.minecraft.world.level.block.Block.getId(state));
    }

    /** Paper's name of {@link #fromData}. */
    public static CraftBlockData createData(net.minecraft.world.level.block.state.BlockState state) {
        return fromData(state);
    }
}
