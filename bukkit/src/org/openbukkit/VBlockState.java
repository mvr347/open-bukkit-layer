// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.jvm.Native;

/** A block's state at one moment (a snapshot of its state id), as Bukkit's {@link BlockState}. */
public abstract class VBlockState extends org.bukkit.craftbukkit.block.CraftBlockState {
    private static final MethodHandle NEW =
            Impl.constructor(VBlockState.class, VWorld.class, int.class, int.class, int.class, int.class);

    protected final VWorld world;
    protected final int x;
    protected final int y;
    protected final int z;
    protected int state;
    protected final int originalState;
    /** A copy ({@link #copy}): it has a location but is not placed, so it updates nothing. */
    protected boolean unplaced;

    protected VBlockState(VWorld world, int x, int y, int z, int state) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.state = state;
        this.originalState = state;
    }

    @Override
    protected int stateId() {
        return state;
    }

    /** The state of a block: a {@link VTileState} for a block with a block entity. */
    static BlockState create(VWorld world, int x, int y, int z, int state) {
        return create(world, x, y, z, state, false);
    }

    /** A state without the data of a block entity, also for a block that has one. */
    static VBlockState plain(VWorld world, int x, int y, int z, int state) {
        try {
            return (VBlockState) NEW.invokeExact(world, x, y, z, state);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    static BlockState create(VWorld world, int x, int y, int z, int state, boolean captured) {
        try {
            if (Materials.of(state).asBlockType() instanceof org.openbukkit.registry.VBlockType t
                    && t.hasBlockEntity()) {
                if (captured
                        || world != null && Materials.of(NativeAccess.state(world, x, y, z)) == Materials.of(state)) {
                    return VTileKinds.create(world, x, y, z, state);
                }
                var blank = new java.util.LinkedHashMap<String, Object>();
                blank.put("id", VTileKinds.blockEntityId(Materials.of(state), java.util.Map.of()));
                return VTileKinds.of(world, x, y, z, state, blank);
            }
            return plain(world, x, y, z, state);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public Material getType() {
        return Materials.of(state);
    }

    @Override
    public void setType(Material type) {
        VEntityKinds.notNull(type, "Material");
        state = Materials.state(type);
    }

    @Override
    public org.bukkit.block.data.BlockData getBlockData() {
        return VBlockData.of(state);
    }

    @Override
    public void setBlockData(org.bukkit.block.data.BlockData data) {
        VEntityKinds.notNull(data, "BlockData");
        state = ((VBlockData) data).state;
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.material.MaterialData getData() {
        return LegacyMaterials.data(getBlockData());
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setData(org.bukkit.material.MaterialData data) {
        org.bukkit.block.data.BlockData b = LegacyMaterials.blockData(data.getItemType(), data.getData());
        if (b == null) {
            throw new IllegalArgumentException("Material " + data.getItemType() + " is not a block");
        }
        setBlockData(b);
    }

    @Override
    @SuppressWarnings("deprecation")
    public byte getRawData() {
        return getData().getData();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setRawData(byte data) {
        setData(getData().getItemType().getNewData(data));
    }

    @Override
    public Block getBlock() {
        return world.getBlockAt(x, y, z);
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public byte getLightLevel() {
        return getBlock().getLightLevel();
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getY() {
        return y;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public Location getLocation() {
        return new Location(world, x, y, z);
    }

    @Override
    public Location getLocation(Location loc) {
        if (loc != null) {
            loc.setWorld(world);
            loc.set(x, y, z);
            loc.setYaw(0);
            loc.setPitch(0);
        }
        return loc;
    }

    @Override
    public boolean isPlaced() {
        return world != null && !unplaced;
    }

    @Override
    public org.bukkit.Chunk getChunk() {
        return world.getChunkAt(x >> 4, z >> 4);
    }

    /** Paper's: what breaking the block at the state's place drops ({@link Block#getDrops}). */
    @Override
    public java.util.Collection<org.bukkit.inventory.ItemStack> getDrops() {
        return getBlock().getDrops();
    }

    @Override
    public java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(org.bukkit.inventory.ItemStack tool) {
        return getBlock().getDrops(tool);
    }

    @Override
    public java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(
            org.bukkit.inventory.ItemStack tool, org.bukkit.entity.Entity entity) {
        return getBlock().getDrops(tool, entity);
    }

    /** Vanilla's {@code hasCollision} of the state's type. */
    @Override
    public boolean isCollidable() {
        return getType().asBlockType().hasCollision();
    }

    @Override
    public boolean isSuffocating() {
        return getBlock().isSuffocating();
    }

    // Paper keeps a block state's metadata with its block's.

    @Override
    public void setMetadata(String key, org.bukkit.metadata.MetadataValue value) {
        getBlock().setMetadata(key, value);
    }

    @Override
    public java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(String key) {
        return getBlock().getMetadata(key);
    }

    @Override
    public boolean hasMetadata(String key) {
        return getBlock().hasMetadata(key);
    }

    @Override
    public void removeMetadata(String key, org.bukkit.plugin.Plugin owner) {
        getBlock().removeMetadata(key, owner);
    }

    @Override
    public BlockState copy() {
        return copyTo(world, x, y, z);
    }

    @Override
    public BlockState copy(Location location) {
        if (location == null) return copy();
        return copyTo((VWorld) location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    /** An unplaced copy of this state at a position, with a copy of a block entity's data. */
    private BlockState copyTo(VWorld w, int bx, int by, int bz) {
        VBlockState copy;
        if (this instanceof VTileState t) {
            var fields = new java.util.LinkedHashMap<>(t.nbt());
            if (t.persistentDataChanged()) fields.put(VTileState.KEY, t.persistentData());
            copy = VTileKinds.of(w, bx, by, bz, state, Snbt.compound(Snbt.write(fields)));
        } else {
            copy = plain(w, bx, by, bz, state);
        }
        copy.unplaced = true;
        return copy;
    }

    @Override
    public boolean update() {
        return update(false, true);
    }

    @Override
    public boolean update(boolean force) {
        return update(force, true);
    }

    @Override
    public boolean update(boolean force, boolean applyPhysics) {
        if (!isPlaced()) return true;
        if (SoulBlocks.hostMinor() >= 12) {
            int set = setOtherType(force, applyPhysics);
            return set > 0
                    || set == 0
                            && NativeBatch.updateState(
                                    this, false, applyPhysics, null, java.util.Map.of(), java.util.Set.of());
        }
        int current = NativeAccess.state(world, x, y, z);
        if (current < 0 || !force && Materials.of(current) != getType()) return false;
        return current == state || NativeAccess.setState(world, x, y, z, state, applyPhysics);
    }

    /**
     * As CraftBukkit's {@code update}: a block of another type is set first, so that a block entity
     * there drops what it holds. 1 when it was set, 0 when the type is there already, -1 when the
     * block stays.
     */
    protected final int setOtherType(boolean force, boolean applyPhysics) {
        if (!Ctx.mine() || Layer.server.world(world.id) != world) return -1;
        int current = NativeAccess.state(world, x, y, z);
        if (current < 0) return -1;
        if (Materials.of(current) == getType()) return 0;
        return force && NativeAccess.setState(world, x, y, z, state, applyPhysics) ? 1 : -1;
    }
}
