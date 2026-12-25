// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.bukkit.craftbukkit.generator.CustomChunkGenerator;

/**
 * The biomes of a world whose plugin generator replaced the Mojang chunk generator of its
 * shadow level with its own (NMS mode; Iris does, and its Bukkit biome provider is a stand-in):
 * the generated chunks take their biomes from that generator's biome step, as on Paper (else
 * from its biome source, cell by cell). Only loaded in NMS mode.
 */
final class NmsBiomes {
    private NmsBiomes() {}

    /** Takes the biome key of cell {@code index} ({@code (y << 4) | (z << 2) | x} from the world's bottom). */
    interface Cells {
        void set(int index, String biome);
    }

    /** A world's plugin generator, its level and the biome resolver of its biome source. */
    record Source(
            ChunkGenerator generator, NoiseBiomeResolver biomes, ServerLevel level, Map<Holder<Biome>, String> keys) {
        /** The biome key of a 4×4×4 cell (quart coordinates). */
        String biome(int qx, int qy, int qz) {
            return key(biomes.getNoiseBiome(qx, qy, qz));
        }

        private String key(Holder<Biome> biome) {
            String key = keys.get(biome);
            if (key == null) {
                key = biome.unwrapKey().map(k -> k.identifier().toString()).orElse(null);
                if (key != null) {
                    keys.put(biome, key);
                }
            }
            return key;
        }

        /**
         * The biomes of a chunk from the generator's own noise biome step, as Paper's: its
         * {@code createNoiseBiomes} on a fresh chunk, whose noise biome fill hands each cell to
         * {@code cells}. One call per chunk instead of one biome source query per cell (Iris
         * resolves a chunk's biomes in one batch there). False when the generator filled no
         * biomes through the chunk; then nothing was set.
         */
        boolean fill(int chunkX, int chunkZ, Cells cells) {
            Capture chunk = new Capture(new ChunkPos(chunkX, chunkZ), level, this, cells);
            generator
                    .createNoiseBiomes(
                            level.getChunkSource().randomState(),
                            Blender.empty(),
                            chunk,
                            level.palettedContainerFactory())
                    .join();
            return chunk.filled;
        }
    }

    /** A fresh chunk whose biome fill goes to the layer's cells instead of its sections. */
    private static final class Capture extends ProtoChunk {
        private final Source source;
        private final Cells cells;
        private boolean filled;

        Capture(ChunkPos pos, ServerLevel level, Source source, Cells cells) {
            super(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
            this.source = source;
            this.cells = cells;
        }

        /** Vanilla's order: sections bottom up, in each x, then y, then z. */
        @Override
        public void fillNoiseBiomesFromNoise(PalettedContainerFactory factory, NoiseBiomeResolver resolver) {
            ChunkPos pos = getPos();
            int qx = pos.x() * 4;
            int qz = pos.z() * 4;
            int qy = getMinY() >> 2;
            int sections = getSections().length;
            for (int s = 0; s < sections; s++) {
                for (int x = 0; x < 4; x++) {
                    for (int y = 0; y < 4; y++) {
                        for (int z = 0; z < 4; z++) {
                            int cy = s * 4 + y;
                            cells.set(
                                    (cy << 4) | (z << 2) | x,
                                    source.key(resolver.getNoiseBiome(qx + x, qy + cy, qz + z)));
                        }
                    }
                }
            }
            filled = true;
        }
    }

    private static final Map<String, Source> SOURCES = new ConcurrentHashMap<>();

    /** The biome source a plugin installed in the world's generator; null while it has the layer's. */
    static Source of(String dimension) {
        ServerLevel level;
        try {
            level = (ServerLevel) org.openbukkit.nms.Nms.level(dimension);
        } catch (IllegalArgumentException e) {
            // not yet known to the plugins: its own provider's biomes
            return null;
        }
        ServerChunkCache chunks = level.getChunkSource();
        ChunkGenerator generator = chunks.getGenerator();
        if (generator == null
                || generator.getClass() == CustomChunkGenerator.class
                || !(generator instanceof CustomChunkGenerator)) {
            return null;
        }
        Source known = SOURCES.get(dimension);
        if (known != null && known.generator == generator) {
            return known;
        }
        Source created = new Source(
                generator,
                generator.getBiomeSource().createUncachedResolver(chunks.randomState()),
                level,
                new ConcurrentHashMap<>());
        SOURCES.put(dimension, created);
        return created;
    }
}
