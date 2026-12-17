// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.generator;

import com.mojang.serialization.MapCodec;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * Compatibility name of the Mojang chunk generator of a world that a Bukkit plugin generates
 * (NMS mode): the shadow level's generator, wrapping the dimension's Vanilla generator. Soulshale
 * generates the world's chunks itself (the plugin's {@link org.bukkit.generator.ChunkGenerator}
 * through the API); plugins that replace or wrap this generator (Iris) find it here, and the
 * layer reads the biome source they install. Mojang's steps go to the wrapped generator.
 */
public class CustomChunkGenerator extends ChunkGenerator {
    private final ServerLevel world;
    private final ChunkGenerator delegate;
    private final org.bukkit.generator.ChunkGenerator generator;

    public CustomChunkGenerator(
            ServerLevel world, ChunkGenerator delegate, org.bukkit.generator.ChunkGenerator generator) {
        super(delegate.getBiomeSource(), delegate::getBiomeGenerationSettings);
        this.world = world;
        this.delegate = delegate;
        this.generator = generator;
    }

    /** The wrapped Vanilla generator. */
    public ChunkGenerator getDelegate() {
        return delegate;
    }

    /** The plugin's generator. */
    public org.bukkit.generator.ChunkGenerator getBukkitGenerator() {
        return generator;
    }

    /** The world. */
    public ServerLevel getLevel() {
        return world;
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return MapCodec.unit(this);
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion region) {
        delegate.spawnOriginalMobs(region);
    }

    @Override
    public int getGenDepth() {
        return delegate.getGenDepth();
    }

    @Override
    public CompletableFuture<ChunkAccess> buildTerrain(
            ChunkAccess chunk,
            Blender blender,
            RandomState random,
            StructureManager structures,
            BiomeManager biomes,
            WorldGenRegion region,
            Set<Holder<Biome>> used) {
        return delegate.buildTerrain(chunk, blender, random, structures, biomes, region, used);
    }

    @Override
    public int getSeaLevel() {
        return delegate.getSeaLevel();
    }

    @Override
    public int getMinY() {
        return delegate.getMinY();
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
        return delegate.getBaseHeight(x, z, type, level, random);
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
        return delegate.getBaseColumn(x, z, level, random);
    }

    @Override
    public void addDebugScreenInfo(List<String> lines, RandomState random, BlockPos pos, SamplerContext context) {
        delegate.addDebugScreenInfo(lines, random, pos, context);
    }
}
