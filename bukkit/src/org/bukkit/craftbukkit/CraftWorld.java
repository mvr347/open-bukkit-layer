// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit;

import dev.soulshale.bukkit.NmsMode;
import org.bukkit.World;

/** Compatibility name of worlds: {@link #getHandle()} is the world's shadow {@code ServerLevel} (NMS mode). */
public abstract class CraftWorld implements World {
    protected CraftWorld() {}

    /** Declared again by the world's class (Orebfuscator looks it up there only, not in superclasses). */
    @dev.soulshale.bukkit.Impl.Mirrored
    public net.minecraft.server.level.ServerLevel getHandle() {
        NmsMode.require("CraftWorld.getHandle");
        return (net.minecraft.server.level.ServerLevel) NmsMode.level(this);
    }

    /** Generates a tree into the given {@link net.minecraft.world.level.WorldGenLevel} (used by plugins like ItemsAdder). */
    @dev.soulshale.bukkit.Impl.Mirrored
    public boolean generateTree(
            net.minecraft.world.level.WorldGenLevel access,
            net.minecraft.world.level.chunk.ChunkGenerator chunkGenerator,
            net.minecraft.core.BlockPos pos,
            net.minecraft.util.RandomSource random,
            org.bukkit.TreeType type) {
        org.bukkit.Location loc = new org.bukkit.Location(this, pos.getX(), pos.getY(), pos.getZ());
        return generateTree(loc, type, new org.bukkit.BlockChangeDelegate() {
            @Override
            public boolean setBlockData(int x, int y, int z, org.bukkit.block.data.BlockData blockData) {
                access.setBlock(
                        new net.minecraft.core.BlockPos(x, y, z),
                        (net.minecraft.world.level.block.state.BlockState) NmsMode.blockState(NmsMode.stateId(blockData)),
                        19);
                return true;
            }

            @Override
            public org.bukkit.block.data.BlockData getBlockData(int x, int y, int z) {
                return getBlockAt(x, y, z).getBlockData();
            }

            @Override
            public int getHeight() {
                return getMaxHeight();
            }

            @Override
            public boolean isEmpty(int x, int y, int z) {
                return access.getBlockState(new net.minecraft.core.BlockPos(x, y, z)).isAir();
            }
        });
    }
}
