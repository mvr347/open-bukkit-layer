// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.generator.structure.GeneratedStructure;

/**
 * Worlds of plugin generators with the {@code shouldGenerate*} switches of common plugins
 * ({@code genworld <kind> <seed> <radius>}): the blocks of the chunks around 0/0 by material and the
 * structures whose starts touch them. Kinds: {@code plots} (a flat stone floor, Vanilla structures
 * on, decorations off: PlotSquared's switches; Paper places no structure pieces), {@code void}
 * (nothing at all, as void generators of world managers), {@code terrain} (Vanilla noise, surface
 * and caves, no decorations, structures or mobs), {@code flat} (Vanilla terrain and structures of
 * the flat world type), {@code desert} (Vanilla terrain and structures with a biome provider that
 * gives only deserts: the structures check its biomes), {@code nether} (the terrain of
 * {@code terrain} in a Nether world of the flat type). Without a plugin generator, counting only
 * the block no decoration places: {@code netherflat} and {@code endflat}, a Nether and an End world
 * of the flat type.
 */
final class GenWorlds {
    private GenWorlds() {}

    /** The answer as one recorded call ({@code call}, {@code r}), as the API calls are compared. */
    static Object run(String[] a) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("call", "genworld " + String.join(" ", a));
        try {
            rec.put("r", measure(a));
        } catch (RuntimeException e) {
            rec.put("r", "!" + e);
        }
        return rec;
    }

    private static Object measure(String[] a) {
        String kind = a[0];
        long seed = Long.parseLong(a[1]);
        int radius = Integer.parseInt(a[2]);
        Switches generator = switch (kind) {
            case "plots" -> new Switches(false, true, true);
            case "void" -> new Switches(false, false, false);
            case "netherflat", "endflat" -> null;
            case "terrain", "nether" -> new Switches(true, false, false);
            case "flat", "desert" -> new Switches(true, true, false);
            default -> throw new IllegalArgumentException("unknown generator kind " + kind);
        };
        String name = "bh_gen_" + kind + "_" + seed;
        WorldCreator creator = new WorldCreator(name).seed(seed).generator(generator);
        if (kind.equals("flat")) {
            creator.type(WorldType.FLAT);
        } else if (kind.equals("desert")) {
            creator.biomeProvider(new Deserts());
        } else if (kind.startsWith("nether")) {
            creator.environment(World.Environment.NETHER).type(WorldType.FLAT);
        } else if (kind.equals("endflat")) {
            creator.environment(World.Environment.THE_END).type(WorldType.FLAT);
        }
        World world = Bukkit.createWorld(creator);
        if (world == null) {
            return "!world " + name + " was not created";
        }
        Map<String, Integer> blocks = new TreeMap<>();
        TreeSet<String> structures = new TreeSet<>();
        int min = world.getMinHeight();
        int max = world.getMaxHeight();
        for (int cx = -radius; cx < radius; cx++) {
            for (int cz = -radius; cz < radius; cz++) {
                ChunkSnapshot chunk = world.getChunkAt(cx, cz).getChunkSnapshot();
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = min; y < max; y++) {
                            blocks.merge(chunk.getBlockType(x, y, z).getKey().getKey(), 1, Integer::sum);
                        }
                    }
                }
                for (GeneratedStructure s : world.getStructures(cx, cz)) {
                    structures.add(s.getStructure().getKey().toString());
                }
            }
        }
        if (generator == null) {
            // Decorations of neighbouring chunks come in another order from run to run.
            blocks.keySet().retainAll(List.of(kind.equals("endflat") ? "end_stone" : "bedrock"));
            structures.clear();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blocks", blocks);
        out.put("structures", structures);
        Bukkit.unloadWorld(world, false);
        // The events of the world (its creation, the chunks it loaded) are not compared: what
        // counts is what the generator's switches let into its blocks.
        BehavePlugin.INSTANCE.recorder.take();
        return out;
    }

    /** Deserts everywhere. */
    static final class Deserts extends BiomeProvider {
        @Override
        public Biome getBiome(WorldInfo info, int x, int y, int z) {
            return Biome.DESERT;
        }

        @Override
        public List<Biome> getBiomes(WorldInfo info) {
            return List.of(Biome.DESERT);
        }
    }

    /** A generator with fixed switches; {@code floor} fills stone up to y 63 over bedrock. */
    static final class Switches extends ChunkGenerator {
        private final boolean vanillaTerrain;
        private final boolean structures;
        private final boolean floor;

        Switches(boolean vanillaTerrain, boolean structures, boolean floor) {
            this.vanillaTerrain = vanillaTerrain;
            this.structures = structures;
            this.floor = floor;
        }

        @Override
        public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData data) {
            if (floor) {
                data.setRegion(0, info.getMinHeight(), 0, 16, info.getMinHeight() + 1, 16, Material.BEDROCK);
                data.setRegion(0, info.getMinHeight() + 1, 0, 16, 64, 16, Material.STONE);
            }
        }

        @Override
        public boolean shouldGenerateNoise() {
            return vanillaTerrain;
        }

        @Override
        public boolean shouldGenerateSurface() {
            return vanillaTerrain;
        }

        @Override
        public boolean shouldGenerateCaves() {
            return vanillaTerrain;
        }

        @Override
        public boolean shouldGenerateDecorations() {
            return false;
        }

        @Override
        public boolean shouldGenerateMobs() {
            return false;
        }

        @Override
        public boolean shouldGenerateStructures() {
            return structures;
        }

        @Override
        public boolean isParallelCapable() {
            return true;
        }
    }
}
