// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import org.bukkit.World;
import org.spigotmc.SpigotWorldConfig;

/**
 * The {@link SpigotWorldConfig}s of the shadow levels (NMS mode, #846). Plugins write their
 * fields by reflection, which nothing sees; so a task compares {@code maxTntTicksPerTick} once a
 * tick and hands a change to the server as the world's TNT limit (worlds 1.13).
 */
final class SpigotWorldConfigs {
    private SpigotWorldConfigs() {}

    /** {@code world_prop.MAX_TNT_PER_TICK} of worlds 1.13: 0 is no limit. */
    private static final int MAX_TNT_PER_TICK = 10;

    private static final String WHAT = "spigotConfig.maxTntTicksPerTick";

    /** One world's settings and the TNT limit the server has. */
    private static final class Entry {
        final String dimension;
        final SpigotWorldConfig config;
        /** The server's limit as the field shows it; valid once {@link #known}. */
        int sent;

        boolean known;

        Entry(String dimension, SpigotWorldConfig config) {
            this.dimension = dimension;
            this.config = config;
        }
    }

    private static final List<Entry> ENTRIES = new CopyOnWriteArrayList<>();
    private static boolean started;

    /** The settings of a dimension's shadow level, filled from the world. */
    static SpigotWorldConfig create(String dimension) {
        VWorld world = world(dimension);
        SpigotWorldConfig config = new SpigotWorldConfig(world != null ? world.getName() : dimension);
        Entry entry = new Entry(dimension, config);
        if (world != null) {
            try {
                config.viewDistance = world.getViewDistance();
                config.simulationDistance = world.getSimulationDistance();
            } catch (RuntimeException e) {
                // spigot.yml's defaults
            }
            // The TNT limit comes with the next tick: the shadow level is created under the NMS
            // lock, often by a generator thread, and a read that waits for the world there can
            // wait for a thread that waits for that lock (a new world's spawn search); in the
            // server's permission check the world's own thread cannot answer it either.
        }
        ENTRIES.add(entry);
        start();
        return config;
    }

    private static synchronized void start() {
        if (!started) {
            started = true;
            Layer.server.scheduler.sync(null, SpigotWorldConfigs::tick, 1, 1, VScheduler.GLOBAL);
        }
    }

    private static void tick() {
        for (Entry e : ENTRIES) {
            VWorld world = null;
            if (!e.known) {
                world = world(e.dimension);
                if (world == null || !read(e, world)) {
                    continue;
                }
            }
            int limit = e.config.maxTntTicksPerTick;
            if (limit == e.sent) {
                continue;
            }
            world = world != null ? world : world(e.dimension);
            if (world == null) {
                continue;
            }
            long value = limit == Integer.MAX_VALUE ? 0 : Math.max(1, limit);
            try {
                NativeProps.setWorld(world, MAX_TNT_PER_TICK, () -> Api.floatValue(value), WHAT);
                e.sent = limit;
            } catch (RuntimeException ex) {
                Layer.server
                        .getLogger()
                        .log(
                                Level.WARNING,
                                "Open Bukkit Layer: " + WHAT + " of " + world.getName() + " not taken over: "
                                        + ex.getMessage());
            }
        }
    }

    /**
     * Takes the server's TNT limit into the field (unless a plugin changed it already, which the
     * next comparison hands over); false when the server cannot tell it now.
     */
    private static boolean read(Entry e, VWorld world) {
        if (!NativeProps.hasTntLimit()) {
            e.sent = e.config.maxTntTicksPerTick;
            e.known = true;
            return true;
        }
        long limit;
        try {
            limit = (long) NativeProps.worldNumber(world, MAX_TNT_PER_TICK, WHAT);
        } catch (RuntimeException ex) {
            return false;
        }
        int shown = limit <= 0 || limit >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) limit;
        if (!e.known && e.config.maxTntTicksPerTick == 100) {
            e.config.maxTntTicksPerTick = shown;
        }
        e.sent = shown;
        e.known = true;
        return true;
    }

    private static VWorld world(String dimension) {
        for (World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                return (VWorld) w;
            }
        }
        return null;
    }
}
