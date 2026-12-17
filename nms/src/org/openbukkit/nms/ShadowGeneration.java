// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.StructureCheck;

/**
 * The chunk generator of a shadow level, as Mojang's chunk map holds it ({@code WorldGenContext},
 * random state, structure placement state): the dimension's generator of the default world
 * preset, or the plugin generator's wrapper that the host gives ({@link NmsHost#chunkGenerator}).
 * Soulshale generates the chunks itself; plugins read the generator (biome source, structure
 * placements, heights) and some replace it with their own (Iris), whose biome source the
 * layer then uses.
 */
final class ShadowGeneration {
    private ShadowGeneration() {}

    static void install(ShadowLevel level, String type) {
        RegistryAccess registries = Nms.registries();
        long seed = Nms.host().seed(level.dimensionName());
        ChunkGenerator vanilla = vanilla(registries, type);
        // as Mojang's chunk map: the noise settings' state, a flat stone one for other generators
        RandomState random = vanilla instanceof NoiseBasedChunkGenerator noise
                ? RandomState.create(
                        registries.lookupOrThrow(Registries.NOISE),
                        seed,
                        noise.generatorSettings().value())
                : RandomState.create(
                        registries.lookupOrThrow(Registries.NOISE),
                        seed,
                        false,
                        net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(),
                        63,
                        net.minecraft.world.level.levelgen.NoiseRouterData.none());
        ChunkGenerator generator = Nms.host().chunkGenerator(level.dimensionName(), level, vanilla);
        ServerChunkCache cache = level.getChunkSource();
        ChunkMap map = cache.chunkMap;
        Fields.set(map, ChunkMap.class, "randomState", random);
        ChunkGeneratorStructureState state =
                generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed);
        // as Mojang's chunk map, before any thread reads it: the placements are built lazily into
        // maps that are not thread safe, and plugins read them from many generation threads (Iris)
        state.ensureStructuresGenerated();
        Fields.set(map, ChunkMap.class, "chunkGeneratorState", state);
        Fields.set(
                map,
                ChunkMap.class,
                "worldGenContext",
                new WorldGenContext(
                        level,
                        generator,
                        Nms.structureTemplates(),
                        cache.getLightEngine(),
                        task -> Nms.host().runOnServer(task),
                        chunk -> {}));
        // Where structures start and whether the world has them (plugins keep their objects out of
        // structures, Iris); saved structure data stays Soulshale's, the check reads none.
        StructureCheck check = new StructureCheck(
                (pos, visitor) -> java.util.concurrent.CompletableFuture.completedFuture(null),
                registries,
                Nms.structureTemplates(),
                level.dimension(),
                generator,
                random,
                level,
                generator.getBiomeSource(),
                seed,
                ShadowTemplates.LAZY_FIXER);
        Fields.set(level, ServerLevel.class, "structureCheck", check);
        Fields.set(
                level,
                ServerLevel.class,
                "structureManager",
                new StructureManager(level, new WorldOptions(seed, true, false), check));
    }

    /** The generator of the default world preset's dimension of this type (the overworld's for others). */
    private static ChunkGenerator vanilla(RegistryAccess registries, String type) {
        var dimensions = registries
                .lookupOrThrow(Registries.WORLD_PRESET)
                .getOrThrow(WorldPresets.NORMAL)
                .value()
                .createWorldDimensions();
        Identifier id = Identifier.parse(type);
        for (LevelStem stem : dimensions.dimensions().values()) {
            if (stem.type().is(id)) {
                return stem.generator();
            }
        }
        return dimensions.overworld();
    }
}
