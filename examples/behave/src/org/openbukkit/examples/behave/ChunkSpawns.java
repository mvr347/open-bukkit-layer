// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The mobs new chunks start with: {@code chunkspawns <seed> <radius>} generates chunks of a new
 * Vanilla world, {@code chunkspawns place <structure>} places a structure with mobs in a flat world
 * by command, which is no generation. {@code chunkspawns said}, some ticks later, answers which
 * spawn events there were, by reason, that there are mobs, and the spawn reasons they give.
 */
final class ChunkSpawns implements Listener {
    private static ChunkSpawns active;

    private final World world;
    private final String what;
    private final int radius;
    private final Map<String, Integer> events = new TreeMap<>();

    private ChunkSpawns(World world, String what, int radius) {
        this.world = world;
        this.what = what;
        this.radius = radius;
    }

    static Object run(String[] a) {
        if (a[0].equals("said")) {
            ChunkSpawns last = active;
            active = null;
            return last.said();
        }
        boolean place = a[0].equals("place");
        String what = String.join(" ", a);
        WorldCreator creator =
                new WorldCreator("bh_spawns_" + what.replace(' ', '_').replace(':', '_'));
        World world = Bukkit.createWorld(
                place
                        ? creator.seed(1).type(WorldType.FLAT).generateStructures(false)
                        : creator.seed(Long.parseLong(a[0])));
        active = new ChunkSpawns(world, what, place ? 4 : Integer.parseInt(a[1]));
        Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
        for (int x = -active.radius; x < active.radius; x++) {
            for (int z = -active.radius; z < active.radius; z++) {
                world.addPluginChunkTicket(x, z, JavaPlugin.getPlugin(BehavePlugin.class));
                world.getChunkAt(x, z);
            }
        }
        if (place) {
            Bukkit.dispatchCommand(
                    Bukkit.getConsoleSender(),
                    "execute in " + world.getKey() + " run place structure " + a[1] + " 0 "
                            + (world.getHighestBlockYAt(0, 0) + 1) + " 0");
        }
        return "ok";
    }

    private Object said() {
        TreeSet<String> reasons = new TreeSet<>();
        int mobs = 0;
        for (int x = -radius; x < radius; x++) {
            for (int z = -radius; z < radius; z++) {
                for (Entity e : world.getChunkAt(x, z).getEntities()) {
                    if (e instanceof LivingEntity) {
                        mobs++;
                        reasons.add(e.getType() + " " + e.getEntitySpawnReason());
                    }
                }
            }
        }
        HandlerList.unregisterAll(this);
        Map<String, Object> out = new TreeMap<>();
        out.put("events", new TreeMap<>(events));
        out.put("mobs", mobs > 0);
        out.put("reasons", reasons);
        BehavePlugin.INSTANCE.getLogger().info("chunkspawns " + what + ": " + mobs + " mobs");
        world.removePluginChunkTickets(JavaPlugin.getPlugin(BehavePlugin.class));
        Bukkit.unloadWorld(world, false);
        BehavePlugin.INSTANCE.recorder.take();
        return Map.of("call", "chunkspawns " + what, "args", java.util.List.of(), "r", out);
    }

    @EventHandler
    void on(CreatureSpawnEvent e) {
        if (e.getEntity().getWorld() == world) {
            events.merge(e.getEntityType() + " " + e.getSpawnReason(), 1, Integer::sum);
        }
    }
}
