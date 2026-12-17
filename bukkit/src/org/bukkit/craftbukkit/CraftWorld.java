// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit;

import org.bukkit.World;
import org.openbukkit.NmsMode;

/** Compatibility name of worlds: {@link #getHandle()} is the world's shadow {@code ServerLevel} (NMS mode). */
public abstract class CraftWorld implements World {
    protected CraftWorld() {}

    /** Declared again by the world's class (Orebfuscator looks it up there only, not in superclasses). */
    @org.openbukkit.Impl.Mirrored
    public net.minecraft.server.level.ServerLevel getHandle() {
        NmsMode.require("CraftWorld.getHandle");
        return (net.minecraft.server.level.ServerLevel) NmsMode.level(this);
    }

    /**
     * A new Mojang entity of a Bukkit entity class at {@code location}, not added to the world
     * (plugins send it to players as a packet-only entity); {@code randomizeData}: a mob gets its
     * spawn data as Vanilla gives it (NMS mode).
     */
    public net.minecraft.world.entity.Entity createEntity(
            org.bukkit.Location location, Class<? extends org.bukkit.entity.Entity> type, boolean randomizeData) {
        NmsMode.require("CraftWorld.createEntity");
        return (net.minecraft.world.entity.Entity) NmsMode.createEntity(this, location, type, randomizeData);
    }

    /** Mojang's entities of the world: the mirror of each of its entities (NMS mode). */
    public Iterable<net.minecraft.world.entity.Entity> getNMSEntities() {
        NmsMode.require("CraftWorld.getNMSEntities");
        return getEntities().stream()
                .map(e -> (net.minecraft.world.entity.Entity) NmsMode.handle(e))
                .toList();
    }

    /** Generates a tree into the given {@link net.minecraft.world.level.WorldGenLevel} (used by plugins like ItemsAdder). */
    @org.openbukkit.Impl.Mirrored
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
                        (net.minecraft.world.level.block.state.BlockState) NmsMode.blockState(
                                ((org.openbukkit.VBlockData) blockData).stateId()),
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
