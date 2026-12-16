// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.block;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.bukkit.block.Furnace;
import org.bukkit.craftbukkit.CraftWorld;

/** Compatibility name of furnace block entity states (NMS mode). */
public abstract class CraftFurnace extends CraftBlockEntityState<AbstractFurnaceBlockEntity> implements Furnace {
    protected CraftFurnace() {}

    public BlockPos getPosition() {
        return new BlockPos(getX(), getY(), getZ());
    }

    public LevelAccessor getWorldHandle() {
        return ((CraftWorld) getWorld()).getHandle();
    }
}
