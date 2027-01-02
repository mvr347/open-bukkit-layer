// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.WritableLevelData;

/**
 * The level data of a shadow level: read from Soulshale (time, difficulty) when Mojang's code
 * asks, e.g. whether a monster may exist on this difficulty. Writes are ignored; Soulshale owns
 * the world's data.
 */
public final class ShadowLevelData implements WritableLevelData {
    private final String dimension;
    private final ResourceKey<Level> key;

    ShadowLevelData(String dimension, ResourceKey<Level> key) {
        this.dimension = dimension;
        this.key = key;
    }

    @Override
    public void setSpawn(LevelData.RespawnData respawnData) {}

    @Override
    public LevelData.RespawnData getRespawnData() {
        int[] spawn = Nms.host().spawn(dimension);
        return LevelData.RespawnData.of(
                key, spawn == null ? BlockPos.ZERO : new BlockPos(spawn[0], spawn[1], spawn[2]), 0, 0);
    }

    @Override
    public long getGameTime() {
        return Nms.host().time(dimension)[0];
    }

    @Override
    public boolean isHardcore() {
        return false;
    }

    @Override
    public Difficulty getDifficulty() {
        return Difficulty.byId(Nms.host().difficulty(dimension));
    }

    @Override
    public boolean isDifficultyLocked() {
        return false;
    }
}
