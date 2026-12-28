// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A chunk position of a world as a Bukkit {@link Chunk}; it holds no chunk data. */
public abstract class VChunk extends org.bukkit.craftbukkit.CraftChunk {
    private static final MethodHandle NEW = Impl.constructor(VChunk.class, VWorld.class, int.class, int.class);

    private final VWorld world;
    private final int x;
    private final int z;

    protected VChunk(VWorld world, int x, int z) {
        this.world = world;
        this.x = x;
        this.z = z;
    }

    static Chunk create(VWorld world, int x, int z) {
        try {
            return (VChunk) NEW.invokeExact(world, x, z);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The load state ({@code SoulChunks.chunk_state}) of a chunk of a world. */
    static int state(VWorld world, int x, int z) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulChunks.state(Ctx.current(), Api.world(world.id), x, z, out);
        // Paper answers "not loaded" for a chunk or world the server does not hold, it does not throw.
        int state = SoulChunks.CHUNK_STATE_UNLOADED;
        if (status != SoulCore.STATUS_NOT_LOADED && status != SoulCore.STATUS_NOT_FOUND) {
            Ctx.check(status, "Chunk state");
            state = out.get(JAVA_INT, 0);
        }
        // In its load event the chunk is in memory and readable even if no ticket holds it any more.
        return state == SoulChunks.CHUNK_STATE_UNLOADED && world.loadEventChunk == VWorld.packChunk(x, z)
                ? SoulChunks.CHUNK_STATE_FULL
                : state;
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public Block getBlock(int bx, int y, int bz) {
        if (bx < 0 || bx > 15 || bz < 0 || bz > 15) {
            throw new IllegalArgumentException("Chunk coordinates out of range: " + bx + ", " + bz);
        }
        return world.getBlockAt((x << 4) | (bx & 15), y, (z << 4) | (bz & 15));
    }

    @Override
    public boolean isLoaded() {
        return state(world, x, z) != SoulChunks.CHUNK_STATE_UNLOADED;
    }

    /** A plugin ticket keeps the chunk loaded and ticking; false when the plugin holds one already or the server refuses it. */
    @Override
    public boolean addPluginChunkTicket(org.bukkit.plugin.Plugin plugin) {
        return ChunkLoads.pluginTicket(world, x, z, plugin, true);
    }

    @Override
    public boolean removePluginChunkTicket(org.bukkit.plugin.Plugin plugin) {
        return ChunkLoads.pluginTicket(world, x, z, plugin, false);
    }

    @Override
    public java.util.Collection<org.bukkit.plugin.Plugin> getPluginChunkTickets() {
        return ChunkLoads.pluginTickets(world, x, z);
    }

    /** The chunk's persistent data, stored with the chunk by the server. */
    @Override
    public org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
        return VStoredData.chunk(world, x, z);
    }

    /** Whether the chunk's stored entities are in the world: with the chunk, or shortly after it. */
    @Override
    public boolean isEntitiesLoaded() {
        if (!isLoaded()) return false;
        if (SoulEntities.hostMinor() < 30) return true;
        // Only the answer counts: a list of one block's entities at most, refused while they load.
        var s = Native.scratch();
        int y = world.getMinHeight();
        MemorySegment area = WorldApi.aabb(x << 4, y, z << 4, (x << 4) + 1, y + 1, (z << 4) + 1);
        int status = SoulEntities.read_box(Ctx.current(), world.nativeWorld(), area, 1, Native.sink(s));
        return status != SoulCore.STATUS_NOT_LOADED;
    }

    @Override
    public org.bukkit.ChunkSnapshot getChunkSnapshot(
            boolean includeMaxBlockY, boolean includeBiome, boolean includeBiomeTempRain, boolean includeLightData) {
        return VChunkSnapshot.take(world, x, z);
    }

    @Override
    public boolean contains(org.bukkit.block.data.BlockData block) {
        return VChunkSnapshot.take(world, x, z).contains(block);
    }

    @Override
    public boolean contains(org.bukkit.block.Biome biome) {
        return VChunkSnapshot.take(world, x, z).contains(biome);
    }

    /** Loads the chunk now, generating it when it never was, and keeps it loaded for 30 seconds. */
    @Override
    public boolean load() {
        PaperRefusals.CHUNK_LOAD.check();
        if (!isLoaded() && !(NativeAccess.loadChunk(world.id, x, z) && isLoaded())) return false;
        ChunkLoads.keep(world, x, z);
        return true;
    }

    /** Loads the chunk now; without {@code generate} only a chunk that was generated in full. */
    @Override
    public boolean load(boolean generate) {
        PaperRefusals.CHUNK_LOAD.check();
        return (generate || isGenerated()) && load();
    }

    /** Whether the chunk was generated in full (it is loaded, or saved as a full chunk). */
    @Override
    public boolean isGenerated() {
        return ChunkLoads.generationStateNow(world, x, z)
                == io.papermc.paper.world.chunk.ChunkGenerationState.GENERATED;
    }

    /** Sets the ticks players spent in the loaded chunk (local difficulty grows with them); saved with it. */
    @Override
    public void setInhabitedTime(long ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks cannot be negative");
        }
        Ctx.check(
                org.openbukkit.abi.SoulChunks.set_inhabited_time(Ctx.current(), Api.world(world.id), x, z, ticks),
                "Chunk.setInhabitedTime");
    }

    @Override
    public java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures() {
        return world.getStructures(x, z);
    }

    @Override
    public java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(
            org.bukkit.generator.structure.Structure structure) {
        return world.getStructures(x, z, structure);
    }

    @Override
    public java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk() {
        return world.getPlayersSeeingChunk(x, z);
    }

    /** The ticks players spent in the chunk ({@code InhabitedTime} of its chunk record); 0 for a chunk never saved. */
    @Override
    public long getInhabitedTime() {
        return ChunkLoads.inhabitedTime(world, x, z);
    }

    /** Force-loads the chunk or ends it, as {@code /forceload} (saved with the world). */
    @Override
    public void setForceLoaded(boolean forced) {
        Native.scratch();
        int status = SoulChunks.set_force_loaded(Ctx.current(), Api.world(world.id), x, z, forced ? 1 : 0);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT && !forced) {
            // a chunk outside the world is not force-loaded: nothing to end, as on Paper
            return;
        }
        Ctx.check(status, "Chunk.setForceLoaded");
    }

    /** Whether the chunk is force-loaded ({@code /forceload}, {@link #setForceLoaded}). */
    @Override
    public boolean isForceLoaded() {
        return world.isChunkForceLoaded(x, z);
    }

    /** Unloads the chunk soon, saving it; false while players, a force-load or a plugin ticket keep it loaded. */
    @Override
    public boolean unload() {
        return world.unloadChunk(x, z, true);
    }

    @Override
    public boolean unload(boolean save) {
        return world.unloadChunk(x, z, save);
    }

    @Override
    public LoadLevel getLoadLevel() {
        return switch (state(world, x, z)) {
            case SoulChunks.CHUNK_STATE_FULL -> LoadLevel.BORDER;
            case SoulChunks.CHUNK_STATE_BLOCK_TICKING -> LoadLevel.TICKING;
            case SoulChunks.CHUNK_STATE_ENTITY_TICKING -> LoadLevel.ENTITY_TICKING;
            default -> LoadLevel.UNLOADED;
        };
    }

    /** The entities whose position is in the chunk. */
    @Override
    public org.bukkit.entity.Entity[] getEntities() {
        org.bukkit.util.BoundingBox box = new org.bukkit.util.BoundingBox(
                x << 4, world.getMinHeight(), z << 4, (x << 4) + 16, world.getMaxHeight(), (z << 4) + 16);
        java.util.List<org.bukkit.entity.Entity> out = new java.util.ArrayList<>();
        for (org.bukkit.entity.Entity e : world.entitiesIn(box, null)) {
            org.bukkit.Location at = e.getLocation();
            if (at.getBlockX() >> 4 == x && at.getBlockZ() >> 4 == z) {
                out.add(e);
            }
        }
        return out.toArray(org.bukkit.entity.Entity[]::new);
    }

    @Override
    public org.bukkit.block.BlockState[] getTileEntities(boolean useSnapshot) {
        return getTileEntities(b -> true, useSnapshot).toArray(org.bukkit.block.BlockState[]::new);
    }

    /** The block entities of the chunk (read with its blocks, as {@code SoulChunks.read} lists them). */
    @Override
    public java.util.Collection<org.bukkit.block.BlockState> getTileEntities(
            java.util.function.Predicate<? super Block> filter, boolean useSnapshot) {
        var s = Native.scratch();
        MemorySegment req = s.alloc(SoulChunks.ChunkData.SIZE);
        WorldApi.chunkData(req, x, z, SoulChunks.BATCH_FLAG_LOAD);
        req.set(java.lang.foreign.ValueLayout.ADDRESS, SoulChunks.ChunkData.block_entities_out, Native.sink(s));
        Ctx.check(WorldApi.read(world.id, req), "Chunk.getTileEntities");
        java.util.List<org.bukkit.block.BlockState> out = new java.util.ArrayList<>();
        if (!(BinaryNbt.read(Native.sunkBytes()).get("block_entities") instanceof java.util.List<?> list))
            throw new IllegalStateException("Missing block entities");
        VChunkSnapshot.Sections sections = null;
        for (Object o : list) {
            if (!(o instanceof java.util.Map<?, ?> m
                    && m.get("id") instanceof String
                    && m.get("x") instanceof Number bx
                    && m.get("y") instanceof Number by
                    && m.get("z") instanceof Number bz)) throw new IllegalStateException("Invalid block entity");
            int px = bx.intValue(), py = by.intValue(), pz = bz.intValue();
            int state;
            try {
                state = NativeAccess.state(world, px, py, pz);
            } catch (IllegalStateException unreadable) {
                // A chunk in its load event may refuse single block reads while its data still reads.
                if (sections == null) sections = VChunkSnapshot.sections(world, x, z, true);
                state = sections.state(world.getMinHeight(), px, py, pz);
            }
            // As on Paper the filter runs before a state is built: most callers look for one kind.
            BlockCache.shown(world, px, py, pz, state);
            if (!filter.test(world.getBlockAt(px, py, pz))) continue;
            @SuppressWarnings("unchecked")
            VTileState tile = VTileKinds.of(world, px, py, pz, state, (java.util.Map<String, Object>) m);
            if (!useSnapshot) tile.bind();
            out.add(tile);
        }
        return out;
    }

    /** Vanilla's slime chunks: chosen by the world seed and the chunk position. */
    @Override
    public boolean isSlimeChunk() {
        return slime(world.getSeed(), x, z);
    }

    static boolean slime(long seed, int x, int z) {
        return new java.util.Random(seed
                                        + (long) (x * x * 0x4c1906)
                                        + (long) (x * 0x5ac0db)
                                        + (long) (z * z) * 0x4307a7L
                                        + (long) (z * 0x5f24f)
                                ^ 0x3ad8025fL)
                        .nextInt(10)
                == 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VChunk c && c.world.equals(world) && c.x == x && c.z == z;
    }

    @Override
    public int hashCode() {
        return (world.id * 31 + x) * 31 + z;
    }

    @Override
    public String toString() {
        return "OpenBukkitChunk{world=" + world.getName() + ", x=" + x + ", z=" + z + "}";
    }
}
