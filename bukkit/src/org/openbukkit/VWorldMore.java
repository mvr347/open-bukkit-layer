// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * World methods around chunk tickets, chunk loads, weather durations and collision queries, on
 * top of {@link VWorld} (which implements this interface).
 */
interface VWorldMore extends VWorldGaps, VWorldPaper, VWorldRound3 {
    private VWorld self() {
        return (VWorld) this;
    }

    // ----- Plugin chunk tickets

    /** The plugin's ticket keeps the chunk loaded and ticking; false when it holds one already or the server refuses it. */
    @Override
    default boolean addPluginChunkTicket(int x, int z, Plugin plugin) {
        return ChunkLoads.pluginTicket(self(), x, z, plugin, true);
    }

    @Override
    default boolean removePluginChunkTicket(int x, int z, Plugin plugin) {
        return ChunkLoads.pluginTicket(self(), x, z, plugin, false);
    }

    @Override
    default void removePluginChunkTickets(Plugin plugin) {
        ChunkLoads.dropPlugin(self(), plugin);
    }

    @Override
    default Collection<Plugin> getPluginChunkTickets(int x, int z) {
        return ChunkLoads.pluginTickets(self(), x, z);
    }

    @Override
    default Map<Plugin, Collection<Chunk>> getPluginChunkTickets() {
        return ChunkLoads.pluginTickets(self());
    }

    // ----- Chunk loads

    /** Loads a chunk now; without {@code generate} only one that was generated in full. */
    @Override
    default boolean loadChunk(int x, int z, boolean generate) {
        PaperRefusals.CHUNK_LOAD.check();
        // Vanilla's worlds end at 30,000,000 blocks: no chunk is made beyond
        if (generate && (Math.abs((long) x) > 1_875_000 || Math.abs((long) z) > 1_875_000)) {
            throw new IllegalArgumentException("Chunk " + x + ", " + z + " is outside the world");
        }
        return VChunk.create(self(), x, z).load(generate);
    }

    /** The chunks a box touches (positions; nothing is loaded). */
    @Override
    default Collection<Chunk> getIntersectingChunks(BoundingBox box) {
        int minX = (int) Math.floor(box.getMinX()) >> 4;
        int minZ = (int) Math.floor(box.getMinZ()) >> 4;
        int maxX = (int) Math.floor(box.getMaxX()) >> 4;
        int maxZ = (int) Math.floor(box.getMaxZ()) >> 4;
        List<Chunk> out = new ArrayList<>((maxX - minX + 1) * (maxZ - minZ + 1));
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                out.add(VChunk.create(self(), x, z));
            }
        }
        return out;
    }

    /**
     * Loads (generating where needed) every chunk of an area in the server's chunk pipeline and
     * runs {@code callback} on the server thread once all are loaded.
     */
    @Override
    default void getChunksAtAsync(int minX, int minZ, int maxX, int maxZ, boolean urgent, Runnable callback) {
        if (minX > maxX || minZ > maxZ) {
            ((VServer) org.bukkit.Bukkit.getServer()).scheduler.onMain(callback);
            return;
        }
        int width = Math.addExact(Math.subtractExact(maxX, minX), 1);
        int height = Math.addExact(Math.subtractExact(maxZ, minZ), 1);
        AtomicInteger left = new AtomicInteger(Math.multiplyExact(width, height));
        java.util.function.Consumer<Chunk> one = chunk -> {
            if (left.decrementAndGet() == 0) callback.run();
        };
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < height; dz++) {
                ChunkLoads.callback(self(), minX + dx, minZ + dz, true, one);
            }
        }
    }

    // ----- Weather

    /**
     * Sets for how many ticks the current weather lasts (as {@code /weather} with it): after a
     * {@code setStorm} the rain's duration, while clear the time until it changes.
     */
    @Override
    default void setWeatherDuration(int duration) {
        currentWeatherFor(duration, "World.setWeatherDuration");
    }

    /** As {@link #setWeatherDuration}: after a {@code setThundering(true)} the thunder's duration. */
    @Override
    default void setThunderDuration(int duration) {
        currentWeatherFor(duration, "World.setThunderDuration");
    }

    private void currentWeatherFor(int duration, String what) {
        int weather = isThundering()
                ? SoulWorlds.WEATHER_THUNDER
                : hasStorm() ? SoulWorlds.WEATHER_RAIN : SoulWorlds.WEATHER_CLEAR;
        Native.scratch();
        Ctx.check(SoulWorlds.set_weather(Native.plugin, Api.world(self().id), weather, Math.max(duration, 0)), what);
    }

    /** {@code hardcore} of server.properties: every world of the server is hardcore or none. */
    @Override
    default boolean isHardcore() {
        if (VWorldRound3.On.ON) {
            return NativeProps.worldNumber(this, VWorldRound3.HARDCORE, "World.isHardcore") != 0;
        }
        return Layer.server.isHardcore();
    }

    // ----- Collision queries

    /**
     * Whether a block's collision shape, or an entity that blocks like a solid (a boat, a
     * living shulker), overlaps the box (Vanilla's {@code noCollision} without an entity).
     */
    @Override
    default boolean hasCollisionsIn(BoundingBox box) {
        var s = Native.scratch();
        var area = s.alloc(SoulCore.Aabb.SIZE);
        double[] v = {box.getMinX(), box.getMinY(), box.getMinZ(), box.getMaxX(), box.getMaxY(), box.getMaxZ()};
        for (int i = 0; i < 3; i++) {
            area.set(java.lang.foreign.ValueLayout.JAVA_DOUBLE, SoulCore.Aabb.min + 8L * i, v[i]);
            area.set(java.lang.foreign.ValueLayout.JAVA_DOUBLE, SoulCore.Aabb.max + 8L * i, v[i + 3]);
        }
        var out = s.alloc(4);
        Ctx.check(
                SoulWorlds.box_check(Ctx.current(), Api.world(self().id), area, 0, out),
                "RegionAccessor.hasCollisionsIn");
        if ((out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) & SoulWorlds.BOX_HIT_COLLISION) != 0) {
            return true;
        }
        for (Entity e : self().entitiesIn(box, null)) {
            boolean solid = e instanceof org.bukkit.entity.Boat
                    || e instanceof org.bukkit.entity.Shulker shulker && !shulker.isDead();
            if (solid && e.getBoundingBox().overlaps(box)) {
                return true;
            }
        }
        return false;
    }

    /** Whether no block's collision shape is between two points (fluids do not block). */
    @Override
    default boolean lineOfSightExists(Location from, Location to) {
        org.bukkit.util.Vector dir = to.toVector().subtract(from.toVector());
        double length = dir.length();
        if (length == 0) {
            return true;
        }
        return rayTraceBlocks(from, dir, length, org.bukkit.FluidCollisionMode.NEVER, true) == null;
    }
}
