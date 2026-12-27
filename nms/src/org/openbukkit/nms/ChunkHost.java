// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;

/**
 * Soulshale's chunks as the writable chunk views of a shadow level read and write them ({@link
 * ChunkEdits}). Implemented by the API layer on the plugin ABI, for servers whose ABI has whole
 * sections with a biome per block.
 */
public interface ChunkHost extends EditHost {
    /**
     * The world's read key (two numbers) into {@code out}: the same key means the same blocks
     * and loaded chunks; false when it cannot be read.
     */
    boolean key(String dimension, long[] out);

    /**
     * The blocks of a section ({@code (y * 16 + z) * 16 + x}): block state ids and each block's
     * index into them, {@code indices} null for a section of one state.
     */
    record Blocks(int[] palette, short[] indices) {}

    /** A section's blocks, without running a {@linkplain #defer deferred} write first; null when not loaded. */
    Blocks blocks(String dimension, int chunkX, int chunkZ, int sectionY);

    /** A section's biome per block, by name; as {@link #blocks}. */
    String[] biomes(String dimension, int chunkX, int chunkZ, int sectionY);

    /**
     * A loaded chunk's block entities as binary NBT (a root compound with the list {@code
     * block_entities}); null when not loaded. Only on the thread that runs the callback.
     */
    byte[] blockEntities(String dimension, int chunkX, int chunkZ);

    /**
     * The chunk part of a loaded chunk's {@code level_chunk_with_light} packet ({@code
     * ClientboundLevelChunkPacketData}) as the server writes it; null when it is not loaded or from
     * a server without it. Only on the thread that runs the callback.
     */
    byte[] packetData(String dimension, int chunkX, int chunkZ);

    /** The first Y above the highest matching block of each column ({@code x + z * 16}) for a heightmap; null when not loaded. */
    int[] heights(String dimension, int chunkX, int chunkZ, String heightmap);

    /** Sky and block light of a loaded chunk, 2048 bytes per section from the lowest; null when unknown. */
    byte[][][] light(String dimension, int chunkX, int chunkZ);

    /** The sky or block light at a position, 0 to 15. */
    int lightAt(String dimension, int x, int y, int z, boolean sky);

    /**
     * What changes in a section: the block state id and the biome of each block, -1 and null
     * where it stays; {@code states} or {@code biomes} null for no change at all.
     */
    record Section(int y, int[] states, String[] biomes) {}

    /**
     * Writes sections as they are (no neighbour updates, no drops) and then block entities, each
     * compound the whole data of its block entity ({@link #blockEntities} form, null for none).
     */
    void write(String dimension, int chunkX, int chunkZ, List<Section> sections, byte[] blockEntities);

    /** {@code Level.setBlock} with Vanilla's update flags; whether the block changed. */
    boolean setBlock(String dimension, int x, int y, int z, int state, int flags);

    /**
     * Neighbour updates of the six blocks around a position from the block of the state {@code
     * source}, without the one towards {@code skip} (a direction's 3D data value, -1 for none).
     */
    void updateNeighbors(String dimension, int x, int y, int z, int source, int skip);

    /**
     * A neighbour update of one block from the block of the state {@code source}: told to {@code
     * state}, or for -1 to the block that is there then; {@code moved} when a piston moved the source.
     */
    void neighborChanged(String dimension, int x, int y, int z, int source, int state, boolean moved);

    /** Runs the scheduled tick of a block (or its fluid) in {@code delay} ticks, when {@code still} holds then. */
    void tickLater(
            String dimension, int x, int y, int z, boolean fluid, long delay, java.util.function.BooleanSupplier still);
}
