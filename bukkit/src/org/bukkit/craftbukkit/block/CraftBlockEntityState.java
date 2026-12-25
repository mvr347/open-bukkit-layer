// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.block;

import org.openbukkit.NmsMode;

/**
 * Compatibility name of the snapshots of blocks with a block entity (chests, signs, spawners):
 * plugins tell such blocks by it ({@link CraftBlockStates#getBlockStateType}) and read the block
 * entity as Mojang's (NMS mode): {@link #getTileEntity()} is the block's block entity as the
 * world has it now, {@link #getSnapshot()} one made from the snapshot's data. In NMS mode each
 * kind's class has CraftBukkit's name ({@code CraftChest}, {@code CraftSign}, ...).
 */
public abstract class CraftBlockEntityState<T extends net.minecraft.world.level.block.entity.BlockEntity>
        extends org.openbukkit.VBlockState {
    private T tileEntity;
    private T snapshot;

    protected CraftBlockEntityState(org.openbukkit.VWorld world, int x, int y, int z, int state) {
        super(world, x, y, z, state);
    }

    /** The snapshot's block entity data as SNBT, with its {@code id}. */
    protected abstract String snapshotSnbt();

    /** Loads block entity data (SNBT, without the {@code id}) into the snapshot; {@link #update} writes it. */
    protected abstract void loadSnbt(String snbt);

    /**
     * Paper's loading of block entity data into the snapshot (the CommandAPI's block state
     * arguments with data, {@code chest{CustomName:"Box"}}): its keys replace the snapshot's.
     */
    public void loadData(net.minecraft.nbt.CompoundTag tag) {
        NmsMode.require("CraftBlockEntityState.loadData");
        loadSnbt(NmsMode.snbt(tag));
    }

    /** The block's block entity in the world's shadow level (its data written back when it loads new data). */
    @SuppressWarnings("unchecked")
    public T getTileEntity() {
        NmsMode.require("CraftBlockEntityState.getTileEntity");
        tileEntity = (T) getWorldHandle().getBlockEntity(getPosition());
        return tileEntity;
    }

    /** A block entity made from the snapshot's data, not placed in the world. */
    @SuppressWarnings("unchecked")
    public T getSnapshot() {
        NmsMode.require("CraftBlockEntityState.getSnapshot");
        net.minecraft.nbt.CompoundTag tag = getSnapshotNBT();
        snapshot = (T) net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
                getPosition(), getHandle(), tag, (net.minecraft.core.HolderGetter.Provider) NmsMode.registries());
        return snapshot;
    }

    /** The snapshot's data as Mojang's tag, with its {@code id}. */
    public net.minecraft.nbt.CompoundTag getSnapshotNBT() {
        NmsMode.require("CraftBlockEntityState.getSnapshotNBT");
        return (net.minecraft.nbt.CompoundTag) NmsMode.tag(snapshotSnbt());
    }

    /** The snapshot's data without the block entity's {@code id}. */
    public net.minecraft.nbt.CompoundTag getSnapshotCustomNbtOnly() {
        net.minecraft.nbt.CompoundTag tag = getSnapshotNBT();
        tag.remove("id");
        return tag;
    }
}
