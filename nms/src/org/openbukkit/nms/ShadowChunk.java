// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

/**
 * A loaded chunk of a shadow level as Paper's {@code ServerLevel.getChunkIfLoaded} returns it,
 * made for each call: its block entities ({@code blockEntities}, copies of Soulshale's, see
 * {@link ShadowLevel#getBlockEntity}) and its blocks read from Soulshale, also through its
 * sections ({@link ShadowSection}). It has no palettes, heightmaps or ticks of its own.
 */
final class ShadowChunk extends LevelChunk {
    private LevelChunkSection[] shadowSections;

    private ShadowChunk() {
        super(null, null);
        throw new AssertionError("allocated, never constructed");
    }

    /** The chunk at {@code x, z}; null when Soulshale has not loaded it. */
    static ShadowChunk of(ShadowLevel level, int x, int z) {
        return Nms.host().readWorld(level.dimensionName(), () -> read(level, x, z));
    }

    private static ShadowChunk read(ShadowLevel level, int x, int z) {
        int[] positions = Nms.host().blockEntities(level.dimensionName(), x, z);
        if (positions == null) {
            return null;
        }
        ShadowChunk chunk = Fields.allocate(ShadowChunk.class);
        Fields.set(chunk, ChunkAccess.class, "chunkPos", new ChunkPos(x, z));
        // Paper's coordinates, set by the constructor this chunk skips
        Fields.setInt(chunk, ChunkAccess.class, "locX", x);
        Fields.setInt(chunk, ChunkAccess.class, "locZ", z);
        Fields.set(chunk, ChunkAccess.class, "levelHeightAccessor", level);
        Fields.set(chunk, LevelChunk.class, "level", level);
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
        Fields.set(chunk, ChunkAccess.class, "heightmaps",
                new java.util.EnumMap<>(net.minecraft.world.level.levelgen.Heightmap.Types.class));
        Fields.set(chunk, ChunkAccess.class, "pendingBlockEntities", new java.util.HashMap<>());
        Fields.set(chunk, ChunkAccess.class, "postProcessing",
                new it.unimi.dsi.fastutil.shorts.ShortList[level.getSectionsCount()]);
        Object data = Nms.host().newPersistentData();
        if (data != null) {
            // Paper's chunk container (plugins mark chunks in it, Iris its structure sections); per view, empty
            Fields.set(chunk, ChunkAccess.class, "persistentDataContainer", data);
        }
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
        return getLevel().getBlockState(pos);
    }

    @Override
    public BlockState setBlockState(BlockPos pos, BlockState state, int flags) {
        BlockState prev = getBlockState(pos);
        getLevel().setBlock(pos, state, flags);
        return prev;
    }

    /** Sections that read their blocks from Soulshale (Geyser reads blocks through them). */
    @Override
    public LevelChunkSection[] getSections() {
        LevelChunkSection[] sections = shadowSections;
        if (sections == null) {
            Level level = getLevel();
            ChunkPos pos = getPos();
            sections = new LevelChunkSection[level.getSectionsCount()];
            for (int i = 0; i < sections.length; i++) {
                sections[i] = ShadowSection.of(
                        level,
                        pos.getMinBlockX(),
                        SectionPos.sectionToBlockCoord(level.getMinSectionY() + i),
                        pos.getMinBlockZ());
            }
            shadowSections = sections;
        }
        return sections;
    }

    @Override
    public LevelChunkSection getSection(int index) {
        return getSections()[index];
    }

    /** A section of a {@link ShadowChunk}: its blocks read from Soulshale, no palette of its own. */
    static final class ShadowSection extends LevelChunkSection {
        private Level level;
        private int x;
        private int y;
        private int z;

        private ShadowSection() {
            super(null, null);
            throw new AssertionError("allocated, never constructed");
        }

        static ShadowSection of(Level level, int x, int y, int z) {
            ShadowSection section = Fields.allocate(ShadowSection.class);
            section.level = level;
            section.x = x;
            section.y = y;
            section.z = z;
            return section;
        }

        @Override
        public BlockState getBlockState(int x, int y, int z) {
            return level.getBlockState(new BlockPos(this.x + x, this.y + y, this.z + z));
        }

        @Override
        public FluidState getFluidState(int x, int y, int z) {
            return level.getFluidState(new BlockPos(this.x + x, this.y + y, this.z + z));
        }

        /** Unknown without reading every block: callers read the blocks. */
        @Override
        public boolean hasOnlyAir() {
            return false;
        }

        @Override
        public boolean maybeHas(java.util.function.Predicate<BlockState> predicate) {
            return false;
        }

        @Override
        public BlockState setBlockState(int x, int y, int z, BlockState state, boolean useLocks) {
            BlockState prev = getBlockState(x, y, z);
            level.setBlock(new BlockPos(this.x + x, this.y + y, this.z + z), state, 19);
            return prev;
        }
    }

    /** A section of a {@link #withBlocks} chunk: the blocks read with it, by palette. */
    static final class BlocksSection extends LevelChunkSection {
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

    @Override
    public BlockEntity getBlockEntity(BlockPos pos, LevelChunk.EntityCreationType creationType) {
        return getBlockEntities().get(pos);
    }
}
