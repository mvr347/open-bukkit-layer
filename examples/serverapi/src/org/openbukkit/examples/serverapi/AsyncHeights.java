// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.generator.structure.Structure;
import org.bukkit.plugin.Plugin;

/**
 * A random-teleport plugin's search: an async task reads {@code getHighestBlockYAt} of columns
 * in chunks that were never generated, one after another; or it locates a biome far out (Paper
 * refuses a structure search off its main thread: its event is synchronous). On Paper each
 * search runs off the main thread while the world keeps ticking; a world that stands for the
 * search runs not even a quarter of the ticks the time of the search allows.
 */
final class AsyncHeights {
    private static final int COLUMNS = 6;
    private static final long TICK_NANOS = 50_000_000L;
    private final Plugin plugin;
    private volatile String result = "not run";

    AsyncHeights(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Starts the heights or the locate search, or logs the result of the last one. */
    void command(String step, World world) {
        switch (step) {
            case "heights" -> measure(world, () -> heights(world));
            case "locate" -> measure(world, () -> locate(world));
            default -> plugin.getLogger().info("async " + result);
        }
    }

    private static String heights(World world) {
        int read = 0;
        for (int i = 0; i < COLUMNS; i++) {
            if (world.getHighestBlockYAt(4000 + 512 * i, -4000) > world.getMinHeight()) read++;
        }
        return "heights: " + read + " of " + COLUMNS + " columns";
    }

    private static String locate(World world) {
        Location far = new Location(world, -8000, 64, 8000);
        String structures;
        try {
            var mansion = world.locateNearestStructure(far, Structure.MANSION, 100, false);
            structures = "mansion " + (mansion != null);
        } catch (IllegalStateException e) {
            structures = "structures refused (" + e.getMessage() + ")";
        }
        var mushrooms = world.locateNearestBiome(far, 6400, 32, 64, Biome.MUSHROOM_FIELDS);
        return "locate: " + structures + ", mushroom fields " + (mushrooms != null);
    }

    private void measure(World world, Supplier<String> search) {
        result = "running";
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            long start = System.nanoTime();
            long time = world.getGameTime();
            String found = search.get();
            long ticks = world.getGameTime() - time;
            long allowed = Math.max(1, (System.nanoTime() - start) / TICK_NANOS);
            result = found + ", ticking on while loading: " + (ticks * 4 >= allowed) + " (" + ticks + " of " + allowed
                    + " ticks)";
        });
    }
}
