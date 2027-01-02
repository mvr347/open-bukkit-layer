// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.material.FluidState;

/**
 * A section of a {@link ShadowChunk}. A single block is read from Soulshale's world; whoever asks
 * for the palettes, counts its blocks or writes gets Mojang's section with the blocks and biomes
 * as they are now, whose changes go to Soulshale ({@link EditedContainer}). In a callback it is kept
 * while the world stays the same, on other threads it is read for each call.
 */
public final class ShadowSection extends LevelChunkSection {
    private ShadowLevel level;
    private int chunkX;
    private int sectionY;
    private int chunkZ;

    /** Mojang's section with the blocks of version {@link #blocksRead}; its own biomes are a placeholder. */
    private LevelChunkSection read;

    private int blocksRead;
    private EditedContainer<Holder<Biome>> biomes;
    private int biomesRead;

    private ShadowSection() {
        super(null, null);
        throw new AssertionError("allocated, never constructed");
    }

    static ShadowSection of(ShadowLevel level, int chunkX, int sectionY, int chunkZ) {
        ShadowSection section = Fields.allocate(ShadowSection.class);
        section.level = level;
        section.chunkX = chunkX;
        section.sectionY = sectionY;
        section.chunkZ = chunkZ;
        return section;
    }

    private ChunkEdits edits() {
        ChunkEdits edits = level.edits();
        if (edits == null) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: chunk sections need a newer server (chunks 1.5)");
        }
        return edits;
    }

    private LevelChunkSection read() {
        ChunkEdits edits = edits();
        if (!edits.owned()) {
            return new LevelChunkSection(edits.states(chunkX, sectionY, chunkZ), noBiomes());
        }
        edits.confirm();
        if (read == null || blocksRead != edits.blocks()) {
            read = new LevelChunkSection(edits.states(chunkX, sectionY, chunkZ), noBiomes());
            blocksRead = edits.blocks();
        }
        return read;
    }

    private PalettedContainer<Holder<Biome>> noBiomes() {
        return level.palettedContainerFactory().createForBiomes();
    }

    private EditedContainer<Holder<Biome>> biomes() {
        ChunkEdits edits = edits();
        if (!edits.owned()) {
            return edits.biomes(chunkX, sectionY, chunkZ);
        }
        edits.confirm();
        if (biomes == null || biomesRead != edits.blocks()) {
            biomes = edits.biomes(chunkX, sectionY, chunkZ);
            biomesRead = edits.blocks();
        }
        return biomes;
    }

    /** The section with its biomes. */
    private LevelChunkSection whole() {
        LevelChunkSection section = read();
        Fields.set(section, LevelChunkSection.class, "biomes", biomes());
        return section;
    }

    @Override
    public BlockState getBlockState(int x, int y, int z) {
        ChunkEdits edits = level.edits();
        // With pending edits a question to the world would write them, for each block again.
        if (edits != null && edits.owned() && (edits.pending() || read != null)) {
            return read().getBlockState(x, y, z);
        }
        return level.getBlockState(new BlockPos((chunkX << 4) + x, (sectionY << 4) + y, (chunkZ << 4) + z));
    }

    @Override
    public FluidState getFluidState(int x, int y, int z) {
        return getBlockState(x, y, z).getFluidState();
    }

    @Override
    public BlockState setBlockState(int x, int y, int z, BlockState state, boolean checkThreading) {
        return read().setBlockState(x, y, z, state, checkThreading);
    }

    @Override
    public void acquire() {}

    @Override
    public void release() {}

    /** Unknown on other threads without reading every block: their callers read the blocks. */
    @Override
    public boolean hasOnlyAir() {
        ChunkEdits edits = level.edits();
        return edits != null && edits.owned() && read().hasOnlyAir();
    }

    @Override
    public boolean hasFluid() {
        return read().hasFluid();
    }

    @Override
    public boolean isRandomlyTickingBlocks() {
        return read().isRandomlyTickingBlocks();
    }

    @Override
    public boolean isRandomlyTickingFluids() {
        return read().isRandomlyTickingFluids();
    }

    @Override
    public void recalcBlockCounts() {
        if (read != null) {
            read.recalcBlockCounts();
        }
    }

    @Override
    public PalettedContainer<BlockState> getStates() {
        return read().getStates();
    }

    @Override
    public PalettedContainerRO<Holder<Biome>> getBiomes() {
        return biomes();
    }

    @Override
    public Holder<Biome> getBiome(int x, int y, int z) {
        return biomes().get(x, y, z);
    }

    @Override
    public void fillBiome(BiomeResolver resolver, int minX, int minY, int minZ) {
        EditedContainer<Holder<Biome>> into = biomes();
        PalettedContainerRO<Holder<Biome>> filled = resolver.fillSection(into, minX, minY, minZ);
        for (int i = 0; i < EditedContainer.SIZE; i++) {
            into.set(i & 15, i >> 8, i >> 4 & 15, filled.get(i & 15, i >> 8, i >> 4 & 15));
        }
    }

    @Override
    public void read(FriendlyByteBuf buffer) {
        LevelChunkSection section = read();
        buffer.readShort();
        buffer.readShort();
        section.getStates().read(buffer);
        section.recalcBlockCounts();
        readBiomes(buffer);
    }

    @Override
    public void readBiomes(FriendlyByteBuf buffer) {
        biomes().read(buffer);
    }

    @Override
    public void write(FriendlyByteBuf buffer) {
        whole().write(buffer);
    }

    @Override
    public int getSerializedSize() {
        return whole().getSerializedSize();
    }

    @Override
    public boolean maybeHas(Predicate<BlockState> predicate) {
        return read().maybeHas(predicate);
    }

    @Override
    public LevelChunkSection copy() {
        return whole().copy();
    }
}
