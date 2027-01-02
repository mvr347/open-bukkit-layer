// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.gameevent.GameEventListenerRegistry;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

/**
 * A loaded chunk of a shadow level as Paper's {@code ServerLevel.getChunkIfLoaded} returns it. In a
 * callback it is one object per chunk that a plugin reads and writes as Paper's: the palettes of
 * its sections, its block entities and heightmaps ({@link ChunkEdits}). On other threads (and on a
 * server without whole sections) it is made for each call: its block entities ({@code
 * blockEntities}, copies of Soulshale's, see {@link ShadowLevel#getBlockEntity}) and its blocks read
 * from Soulshale. It has no ticks of its own.
 */
public final class ShadowChunk extends LevelChunk {
    private LevelChunkSection[] shadowSections;
    /** The level's edits when this is a kept view, else null. */
    private ChunkEdits edits;

    private ShadowBlockEntities entities;
    /** {@link ChunkEdits#blocks} when the heightmaps were read. */
    private int heightsRead = -1;

    private ShadowChunk() {
        super(null, null);
        throw new AssertionError("allocated, never constructed");
    }

    /** The chunk at {@code x, z}; null when Soulshale has not loaded it. */
    static ShadowChunk of(ShadowLevel level, int x, int z) {
        ChunkEdits edits = level.edits();
        if (edits != null && edits.owned()) {
            return edits.view(x, z);
        }
        return Nms.host().readWorld(level.dimensionName(), () -> read(level, x, z));
    }

    private static ShadowChunk read(ShadowLevel level, int x, int z) {
        int[] positions = Nms.host().blockEntities(level.dimensionName(), x, z);
        if (positions == null) {
            return null;
        }
        ShadowChunk chunk = allocate(level, x, z);
        Map<BlockPos, BlockEntity> entities = new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>();
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            BlockEntity entity = level.getBlockEntity(pos);
            if (entity == null) {
                throw new IllegalStateException("Missing block entity at " + pos);
            }
            entities.put(pos, entity);
        }
        Fields.set(chunk, ChunkAccess.class, "blockEntities", entities);
        return chunk;
    }

    private static ShadowChunk allocate(ShadowLevel level, int x, int z) {
        ShadowChunk chunk = Fields.allocate(ShadowChunk.class);
        Fields.set(chunk, ChunkAccess.class, "chunkPos", new ChunkPos(x, z));
        // Paper's coordinates, set by the constructor this chunk skips
        Fields.setInt(chunk, ChunkAccess.class, "locX", x);
        Fields.setInt(chunk, ChunkAccess.class, "locZ", z);
        Fields.set(chunk, ChunkAccess.class, "levelHeightAccessor", level);
        Fields.set(chunk, LevelChunk.class, "level", level);
        Object data = Nms.host().newPersistentData();
        if (data != null) {
            // Paper's chunk container (plugins mark chunks in it, Iris its structure sections); per view, empty
            Fields.set(chunk, ChunkAccess.class, "persistentDataContainer", data);
        }
        return chunk;
    }

    /** The view of a loaded chunk that {@code level}'s edits keep: what it holds is read when asked for. */
    static ShadowChunk create(ShadowLevel level, int x, int z) {
        ShadowChunk chunk = allocate(level, x, z);
        chunk.edits = level.edits();
        chunk.entities = new ShadowBlockEntities(chunk.edits, x, z);
        Fields.set(chunk, ChunkAccess.class, "blockEntities", chunk.entities);
        Fields.set(chunk, ChunkAccess.class, "pendingBlockEntities", new HashMap<>());
        // Placed block entities are in the level; their tickers go nowhere (ShadowLevel#addBlockEntityTicker).
        Fields.set(chunk, LevelChunk.class, "loaded", true);
        Fields.set(chunk, LevelChunk.class, "tickersInLevel", new HashMap<>());
        java.util.function.Supplier<FullChunkStatus> status = () -> FullChunkStatus.ENTITY_TICKING;
        Fields.set(chunk, LevelChunk.class, "fullStatus", status);
        return chunk;
    }

    /**
     * The chunk at {@code x, z} with its blocks read at once, as they are now ({@code
     * ServerChunkCache.getChunkNow}: Orebfuscator reads whole sections of it from its own
     * threads); null when Soulshale has not loaded it.
     */
    static ShadowChunk withBlocks(ShadowLevel level, int x, int z) {
        return Nms.host().readWorld(level.dimensionName(), () -> readWithBlocks(level, x, z));
    }

    private static ShadowChunk readWithBlocks(ShadowLevel level, int x, int z) {
        NmsHost.ChunkBlocks blocks = Nms.host().chunkBlocks(level.dimensionName(), x, z);
        if (blocks == null) {
            return null;
        }
        ShadowChunk chunk = read(level, x, z);
        if (chunk == null) {
            return null;
        }
        if (level.getSectionsCount() != blocks.palettes().length) {
            throw new IllegalStateException("Incomplete chunk " + x + "," + z);
        }
        LevelChunkSection[] sections = new LevelChunkSection[level.getSectionsCount()];
        for (int i = 0; i < sections.length; i++) {
            sections[i] = BlocksSection.of(blocks.palettes()[i], blocks.indices()[i]);
        }
        chunk.shadowSections = sections;
        return chunk;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        LevelChunkSection[] sections = shadowSections;
        if (sections != null && sections.length > 0 && sections[0] instanceof BlocksSection) {
            int index = getSectionIndex(pos.getY());
            return index < 0 || index >= sections.length
                    ? net.minecraft.world.level.block.Blocks.VOID_AIR.defaultBlockState()
                    : sections[index].getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        }
        if (edits != null && edits.pending()) {
            // The section, not the world: asking that would write what is pending for each block.
            int index = getSectionIndex(pos.getY());
            if (index >= 0 && index < getSectionsCount()) {
                return getSection(index).getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
            }
        }
        return getLevel().getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public FluidState getFluidState(int x, int y, int z) {
        return getFluidState(new BlockPos(x, y, z));
    }

    /** The block goes to Soulshale as {@code LevelChunk} sets it: no neighbour hears of it. */
    @Override
    public BlockState setBlockState(BlockPos pos, BlockState state, int flags) {
        BlockState old = getBlockState(pos);
        int alone = flags & ~Block.UPDATE_NEIGHBORS | Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        return old != state && getLevel().setBlock(pos, state, alone, 0) ? old : null;
    }

    /** Soulshale saves its own chunk. */
    @Override
    public void markUnsaved() {}

    /** Sculk listeners of placed block entities listen in Soulshale. */
    @Override
    public GameEventListenerRegistry getListenerRegistry(int section) {
        return GameEventListenerRegistry.NOOP;
    }

    // ----- Heightmaps

    private static final List<Heightmap.Types> HEIGHTMAPS = List.of(
            Heightmap.Types.WORLD_SURFACE,
            Heightmap.Types.OCEAN_FLOOR,
            Heightmap.Types.MOTION_BLOCKING,
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);

    /** Reads the heightmaps of a loaded chunk when they are not those of the blocks as they are now. */
    @SuppressWarnings("unchecked")
    private void readHeightmaps() {
        ShadowLevel level = (ShadowLevel) getLevel();
        ChunkHost host = edits != null ? edits.host() : Nms.host().chunks();
        if (host == null) {
            return;
        }
        if (edits != null && edits.owned()) {
            edits.confirm();
            if (heightsRead == edits.blocks()) {
                return;
            }
        } else if (heightsRead >= 0) {
            return;
        }
        Map<Heightmap.Types, Heightmap> maps =
                (Map<Heightmap.Types, Heightmap>) Fields.get(this, ChunkAccess.class, "heightmaps");
        if (maps == null) {
            maps = new EnumMap<>(Heightmap.Types.class);
            Fields.set(this, ChunkAccess.class, "heightmaps", maps);
        }
        for (Heightmap.Types type : HEIGHTMAPS) {
            int[] heights = host.heights(level.dimensionName(), getPos().x(), getPos().z(), type.name());
            if (heights == null) {
                return;
            }
            SimpleBitStorage data =
                    new SimpleBitStorage(net.minecraft.util.Mth.ceillog2(getHeight() + 1), heights.length);
            for (int i = 0; i < heights.length; i++) {
                data.set(i, heights[i] - getMinY());
            }
            maps.computeIfAbsent(type, t -> new ShadowHeightmap(this, t)).setRawData(this, type, data.getRaw());
        }
        heightsRead = edits != null ? edits.blocks() : 0;
    }

    /** Whether the running callback keeps this view, so that its sections are read once. */
    boolean kept() {
        return edits != null && edits.owned();
    }

    /** The highest Y from {@code y} down of a column whose block matches; below the world without one. */
    int highest(java.util.function.Predicate<BlockState> matches, int x, int y, int z) {
        int at = y;
        while (at >= getMinY()) {
            LevelChunkSection section = getSection(getSectionIndex(at));
            int bottom = at & ~15;
            if (section.maybeHas(matches)) {
                for (; at >= bottom; at--) {
                    if (matches.test(section.getBlockState(x, at & 15, z))) {
                        return at;
                    }
                }
            }
            at = bottom - 1;
        }
        return getMinY() - 1;
    }

    @Override
    public Collection<Map.Entry<Heightmap.Types, Heightmap>> getHeightmaps() {
        readHeightmaps();
        return super.getHeightmaps();
    }

    @Override
    public Heightmap getOrCreateHeightmapUnprimed(Heightmap.Types type) {
        readHeightmaps();
        return super.getOrCreateHeightmapUnprimed(type);
    }

    @Override
    public Heightmap getHeightmap(Heightmap.Types type) {
        readHeightmaps();
        return super.getHeightmap(type);
    }

    @Override
    public boolean hasPrimedHeightmap(Heightmap.Types type) {
        readHeightmaps();
        return super.hasPrimedHeightmap(type);
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        readHeightmaps();
        return super.getHeight(type, x, z);
    }

    // ----- Sections

    /** Sections that read their blocks from Soulshale (Geyser reads blocks through them). */
    @Override
    public LevelChunkSection[] getSections() {
        LevelChunkSection[] sections = shadowSections;
        if (sections == null) {
            Level level = getLevel();
            ChunkPos pos = getPos();
            sections = new LevelChunkSection[level.getSectionsCount()];
            for (int i = 0; i < sections.length; i++) {
                sections[i] = ShadowSection.of((ShadowLevel) level, pos.x(), level.getMinSectionY() + i, pos.z());
            }
            shadowSections = sections;
        }
        return sections;
    }

    @Override
    public LevelChunkSection getSection(int index) {
        return getSections()[index];
    }

    /** A section of a {@link #withBlocks} chunk: the blocks read with it, by palette. */
    public static final class BlocksSection extends LevelChunkSection {
        private int[] palette;
        private short[] indices;

        private BlocksSection() {
            super(null, null);
            throw new AssertionError("allocated, never constructed");
        }

        static BlocksSection of(int[] palette, short[] indices) {
            BlocksSection section = Fields.allocate(BlocksSection.class);
            section.palette = palette;
            section.indices = indices;
            return section;
        }

        @Override
        public BlockState getBlockState(int x, int y, int z) {
            int i = indices == null ? 0 : indices[((y & 15) * 16 + (z & 15)) * 16 + (x & 15)] & 0xffff;
            return net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.byIdOrThrow(palette[i]);
        }

        @Override
        public FluidState getFluidState(int x, int y, int z) {
            return getBlockState(x, y, z).getFluidState();
        }

        @Override
        public boolean hasOnlyAir() {
            for (int id : palette) {
                if (!net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY
                        .byIdOrThrow(id)
                        .isAir()) {
                    return false;
                }
            }
            return true;
        }
    }

    // ----- Block entities

    @Override
    public BlockEntity getBlockEntity(BlockPos pos, LevelChunk.EntityCreationType creationType) {
        return edits != null
                ? super.getBlockEntity(pos, creationType)
                : getBlockEntities().get(pos);
    }

    /** What the block entity holds when the edits are written goes to Soulshale. */
    @Override
    public void setBlockEntity(BlockEntity entity) {
        if (edits == null) {
            super.setBlockEntity(entity);
            return;
        }
        entities.quietly(() -> super.setBlockEntity(entity));
        if (entities.get(entity.getBlockPos()) == entity) {
            edits.changed(entity);
        }
    }

    @Override
    public void removeBlockEntity(BlockPos pos) {
        if (edits == null) {
            super.removeBlockEntity(pos);
            return;
        }
        entities.quietly(() -> super.removeBlockEntity(pos));
        edits.removed(pos);
    }

    /**
     * What Mojang's {@code ClientboundLevelChunkPacketData(chunk)} reads of the chunk (heightmaps,
     * section data, block entities), as Soulshale writes it for its own packets; null where the
     * chunk itself has to be read: off the callback's thread, from a server without it, or while a
     * plugin holds block entities of this view, which may hold more than Soulshale knows.
     */
    ChunkPacketData packetData() {
        if (edits == null || !entities.untouched()) {
            return null;
        }
        byte[] data = edits.packetData(getPos().x(), getPos().z());
        return data == null ? null : ChunkPacketData.read(data, getLevel().registryAccess());
    }

    /** Whether this view holds the block entity itself, not another copy of it. */
    boolean holds(BlockEntity entity) {
        return entities != null && entities.holds(entity);
    }
}
