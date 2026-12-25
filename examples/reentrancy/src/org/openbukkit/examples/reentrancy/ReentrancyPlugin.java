// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.reentrancy;

import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Biome;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * World creation with a generator that calls back into the server the way plot plugins do: its
 * chunk steps run in parallel on the generation threads and each asks for its world
 * ({@code Bukkit.getWorld}) and sets it up once in a synchronized method, which
 * {@code getDefaultPopulators} and the {@link WorldInitEvent} listener call as well (PlotSquared's
 * {@code checkLoaded}). {@code reentrancy create <world>} creates the world from a command,
 * {@code reentrancy check <world>} prints what the generator saw and what the world holds. Expected:
 * no deadlock, no crash, the world loads with the generator's blocks and the settings made.
 *
 * <p>{@code reentrancy settings <world> [plugin]} creates a world, with a plugin generator or the
 * server's, whose {@code WorldInitEvent} reads and sets every setting ({@link InitSettings}).
 *
 * <p>{@code reentrancy stress <prefix> <count>} creates {@code count} worlds with structures while
 * a Java thread starts threads and collects garbage without pause: the stronghold search of each
 * world asks the generator's biome provider from server threads that end right after, while the
 * JVM keeps reaching safepoints with threads that were just created. Expected: every world loads
 * ({@code reentrancy stress <prefix>: done <count>}), no hang.
 */
public final class ReentrancyPlugin extends JavaPlugin implements Listener {
    /** Surface height of the generated land: stone below, three dirt, grass on top. */
    static final int SURFACE = 64;

    private Generator generator;
    private volatile boolean initSeen;
    /** The world whose init sets every setting, and what it saw. */
    private String settingsWorld;

    private InitSettings settings;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onWorldInit(WorldInitEvent event) {
        World world = event.getWorld();
        if (world.getName().equals(settingsWorld)) {
            settings = new InitSettings(world);
            settings.init();
        }
        if (generator == null || !world.getName().equals(generator.worldName)) {
            return;
        }
        initSeen = true;
        world.setAnimalSpawnLimit(3);
        world.setWaterAnimalSpawnLimit(2);
        generator.checkLoaded(world);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2) {
            return false;
        }
        String name = args[1];
        switch (args[0]) {
            case "create" -> {
                generator = new Generator(name);
                World world = Bukkit.createWorld(new WorldCreator(name)
                        .generator(generator)
                        .environment(World.Environment.NORMAL)
                        .seed(7));
                sender.sendMessage("reentrancy create " + name + ": " + (world != null ? "loaded" : "null"));
            }
            case "settings" -> {
                settingsWorld = name;
                WorldCreator creator = new WorldCreator(name).seed(7);
                if (args.length > 2) {
                    creator.generator(new Generator(name));
                }
                Bukkit.createWorld(creator);
                for (String line : settings == null ? List.of("no init event") : settings.report()) {
                    sender.sendMessage("reentrancy settings " + name + ": " + line);
                }
                settings = null;
            }
            case "check" -> check(sender, name);
            case "stress" -> {
                if (args.length != 3) {
                    return false;
                }
                stress(sender, name, Integer.parseInt(args[2]));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Creates {@code count} worlds with structures while {@link Churn} runs. */
    private void stress(CommandSender sender, String prefix, int count) {
        Churn churn = new Churn();
        churn.start();
        int loaded = 0;
        try {
            for (int i = 0; i < count; i++) {
                World world = Bukkit.createWorld(new WorldCreator(prefix + "x" + i)
                        .generator(new StructureGenerator(prefix + "x" + i))
                        .environment(World.Environment.NORMAL)
                        .seed(i));
                if (world != null) {
                    loaded++;
                }
            }
        } finally {
            churn.stop = true;
        }
        sender.sendMessage("reentrancy stress " + prefix + ": " + (loaded == count ? "done " : "loaded ") + loaded);
    }

    /** Starts short-lived threads and asks for a full collection, again and again. */
    static final class Churn extends Thread {
        volatile boolean stop;

        Churn() {
            super("Reentrancy churn");
            setDaemon(true);
        }

        @Override
        public void run() {
            while (!stop) {
                new Thread(() -> {}, "Reentrancy short-lived").start();
                System.gc();
            }
        }
    }

    /** {@link Generator} with Vanilla's structures: the world's stronghold search asks its biomes. */
    static final class StructureGenerator extends Generator {
        StructureGenerator(String worldName) {
            super(worldName);
        }

        @Override
        public boolean shouldGenerateStructures(WorldInfo info, Random random, int chunkX, int chunkZ) {
            return true;
        }
    }

    private void check(CommandSender sender, String name) {
        World world = Bukkit.getWorld(name);
        Generator g = generator;
        if (world == null || g == null) {
            sender.sendMessage("reentrancy check " + name + ": no such world");
            return;
        }
        int minY = world.getMinHeight();
        // The blocks first: reading them generates the chunks where nothing did yet.
        String[] lines = {
            "blocks: " + world.getBlockAt(0, SURFACE, 0).getType() + " "
                    + world.getBlockAt(0, SURFACE - 1, 0).getType()
                    + " " + world.getBlockAt(0, SURFACE - 10, 0).getType() + " "
                    + world.getBlockAt(0, minY, 0).getType()
                    + " cave " + world.getBlockAt(8, minY + 10, 8).getType(),
            "highest block: " + world.getHighestBlockYAt(0, 0),
            "biome: " + world.getBiome(0, SURFACE, 0).getKey(),
            "world init event: " + initSeen,
            "set up once: " + g.setups.get(),
            "steps: noise " + (g.noise.get() > 0) + ", surface " + (g.surface.get() > 0) + ", bedrock "
                    + (g.bedrock.get() > 0) + ", caves " + (g.caves.get() > 0),
            "world from the generation threads: " + (g.worldSeen.get() > 0),
            "biome provider asked: " + g.biomesAsked,
            "spawn flags: monsters " + world.getAllowMonsters() + ", animals " + world.getAllowAnimals(),
            "spawn limits: monsters " + world.getMonsterSpawnLimit() + ", animals " + world.getAnimalSpawnLimit()
                    + ", water animals " + world.getWaterAnimalSpawnLimit() + ", ambient "
                    + world.getAmbientSpawnLimit(),
        };
        for (String line : lines) {
            sender.sendMessage("reentrancy check " + name + ": " + line);
        }
    }

    /** The generator: flat land, every step its own, run in parallel. */
    static class Generator extends ChunkGenerator {
        final String worldName;
        final AtomicInteger noise = new AtomicInteger();
        final AtomicInteger surface = new AtomicInteger();
        final AtomicInteger bedrock = new AtomicInteger();
        final AtomicInteger caves = new AtomicInteger();
        final AtomicInteger worldSeen = new AtomicInteger();
        final AtomicInteger setups = new AtomicInteger();
        volatile boolean biomesAsked;
        private boolean loaded;

        Generator(String worldName) {
            this.worldName = worldName;
        }

        /**
         * Sets the world up once, under the generator's monitor: called from the generation
         * threads, from getDefaultPopulators and from WorldInitEvent, whichever comes first.
         */
        synchronized void checkLoaded(World world) {
            if (loaded || world == null) {
                return;
            }
            world.setSpawnFlags(false, true);
            world.setMonsterSpawnLimit(0);
            world.setAmbientSpawnLimit(1);
            world.getName();
            world.getEnvironment();
            setups.incrementAndGet();
            loaded = true;
        }

        /** What a generation thread does first: asks for its world and sets it up when it exists. */
        private void touch(WorldInfo info) {
            World world = Bukkit.getWorld(info.getName());
            if (world != null) {
                worldSeen.incrementAndGet();
                checkLoaded(world);
            }
        }

        @Override
        public boolean isParallelCapable() {
            return true;
        }

        @Override
        public void generateNoise(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData data) {
            noise.incrementAndGet();
            touch(info);
            data.setRegion(0, data.getMinHeight(), 0, 16, SURFACE - 3, 16, Material.STONE);
        }

        @Override
        public void generateSurface(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData data) {
            surface.incrementAndGet();
            touch(info);
            data.setRegion(0, SURFACE - 3, 0, 16, SURFACE, 16, Material.DIRT);
            data.setRegion(0, SURFACE, 0, 16, SURFACE + 1, 16, Material.GRASS_BLOCK);
        }

        @Override
        public void generateBedrock(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData data) {
            bedrock.incrementAndGet();
            touch(info);
            data.setRegion(0, data.getMinHeight(), 0, 16, data.getMinHeight() + 1, 16, Material.BEDROCK);
        }

        @Override
        public void generateCaves(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData data) {
            caves.incrementAndGet();
            touch(info);
            int y = data.getMinHeight() + 10;
            data.setRegion(8, y, 8, 9, y + 5, 9, Material.AIR);
        }

        @Override
        public BiomeProvider getDefaultBiomeProvider(WorldInfo info) {
            biomesAsked = true;
            return new BiomeProvider() {
                @Override
                public Biome getBiome(WorldInfo worldInfo, int x, int y, int z) {
                    return Biome.PLAINS;
                }

                @Override
                public List<Biome> getBiomes(WorldInfo worldInfo) {
                    return List.of(Biome.PLAINS);
                }
            };
        }

        @Override
        public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap heightMap) {
            return SURFACE + 1;
        }

        @Override
        public List<BlockPopulator> getDefaultPopulators(World world) {
            checkLoaded(world);
            world.getName();
            return List.of();
        }

        @Override
        public Location getFixedSpawnLocation(World world, Random random) {
            return new Location(world, 0.5, SURFACE + 1, 0.5);
        }
    }
}
