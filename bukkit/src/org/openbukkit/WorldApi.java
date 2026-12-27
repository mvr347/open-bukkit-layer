// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Helpers around the plugin ABI calls of worlds, blocks and chunks. */
final class WorldApi {
    private WorldApi() {}

    /** What the server tells about a world ({@code SoulWorlds.WorldInfo}). */
    record Info(
            int environment,
            int flags,
            long seed,
            String dimension,
            String folder,
            int minY,
            int height,
            String dimensionType,
            String dimensionDir) {}

    /** A loaded world's current info, or that of the world {@code createWorld} is opening. */
    static Info info(int world) {
        long handle = Api.handle(world);
        Info info = infoOf(handle);
        if ((info.flags() & SoulWorlds.WORLD_FLAG_LOADED) == 0 && !opening(world, handle)) {
            throw new IllegalStateException("World " + world + " is not loaded");
        }
        return info;
    }

    /**
     * Whether the server still prepares the world of this handle while the layer already lists
     * it: as on Paper, a world being created is a world (its generator looks it up) before the
     * server has generated its first chunks.
     */
    private static boolean opening(int world, long handle) {
        VWorld listed = Layer.server == null ? null : Layer.server.world(world);
        return listed != null && listed.handle == handle;
    }

    /** Whether the world of this handle is loaded; false once the server has unloaded it. */
    static boolean loaded(long handle) {
        var s = Native.scratch();
        boolean[] loaded = {false};
        int status = Native.forEach(
                sink -> SoulWorlds.info(Native.plugin, s.world(handle), sink),
                item -> loaded[0] =
                        (item.get(JAVA_INT, SoulWorlds.WorldInfo.flags) & SoulWorlds.WORLD_FLAG_LOADED) != 0);
        return status == SoulCore.STATUS_OK ? loaded[0] : status != SoulCore.STATUS_NOT_FOUND;
    }

    /** Whether the server no longer knows a handle: its world was unloaded. */
    static boolean gone(long handle) {
        var s = Native.scratch();
        return Native.forEach(sink -> SoulWorlds.info(Native.plugin, s.world(handle), sink), item -> {})
                == SoulCore.STATUS_NOT_FOUND;
    }

    /** The handle of the world of a dimension key. */
    static long find(String dimension) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.WorldHandle.SIZE);
        Ctx.check(SoulWorlds.find(Native.plugin, s.str(dimension), out), "World lookup");
        return Native.handle(out, 0);
    }

    static Info infoOf(long handle) {
        var s = Native.scratch();
        Info[] found = {null};
        int status = Native.forEach(
                sink -> SoulWorlds.info(Native.plugin, s.world(handle), sink),
                item -> found[0] = new Info(
                        item.get(JAVA_INT, SoulWorlds.WorldInfo.environment),
                        item.get(JAVA_INT, SoulWorlds.WorldInfo.flags),
                        item.get(JAVA_LONG, SoulWorlds.WorldInfo.seed),
                        Native.string(item.asSlice(SoulWorlds.WorldInfo.dimension, SoulCore.Str.SIZE)),
                        Native.string(item.asSlice(SoulWorlds.WorldInfo.folder, SoulCore.Str.SIZE)),
                        item.get(JAVA_INT, SoulWorlds.WorldInfo.min_y),
                        item.get(JAVA_INT, SoulWorlds.WorldInfo.height),
                        dimensionType(item),
                        dimensionDir(item)));
        Ctx.check(status, "World info");
        if (found[0] == null
                || found[0].dimension() == null
                || found[0].dimension().isBlank()
                || found[0].height() <= 0
                || found[0].dimensionType() == null
                || found[0].dimensionType().isBlank()) {
            throw new IllegalStateException("Incomplete world info");
        }
        return found[0];
    }

    /** The dimension type of a {@code WorldInfo} (since worlds 1.7); its environment's from older servers. */
    private static String dimensionType(MemorySegment item) {
        if (item.get(JAVA_INT, SoulWorlds.WorldInfo.size) >= SoulWorlds.WorldInfo.dimension_type + SoulCore.Str.SIZE) {
            String type = Native.string(item.asSlice(SoulWorlds.WorldInfo.dimension_type, SoulCore.Str.SIZE));
            return type;
        }
        return switch (item.get(JAVA_INT, SoulWorlds.WorldInfo.environment)) {
            case SoulWorlds.ENVIRONMENT_NETHER -> "minecraft:the_nether";
            case SoulWorlds.ENVIRONMENT_THE_END -> "minecraft:the_end";
            case SoulWorlds.ENVIRONMENT_NORMAL -> "minecraft:overworld";
            default -> null;
        };
    }

    /** The dimension folder of a {@code WorldInfo} (since worlds 1.16); empty from older servers. */
    private static String dimensionDir(MemorySegment item) {
        if (item.get(JAVA_INT, SoulWorlds.WorldInfo.size) < SoulWorlds.WorldInfo.dimension_dir + SoulCore.Str.SIZE) {
            return "";
        }
        String dir = Native.string(item.asSlice(SoulWorlds.WorldInfo.dimension_dir, SoulCore.Str.SIZE));
        return dir == null ? "" : dir;
    }

    /**
     * The UUID of the world of {@code handle} (since worlds 1.20): the one Paper keeps in its
     * folder; from older servers the one they derive from its key.
     */
    static UUID uid(long handle, String key) {
        if (SoulWorlds.hostMinor() < 20) {
            return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        }
        var s = Native.scratch();
        UUID[] found = {null};
        int status = Native.forEach(
                sink -> SoulWorlds.info(Native.plugin, s.world(handle), sink),
                item -> found[0] =
                        uid(item, item.get(JAVA_INT, SoulWorlds.WorldInfo.size), SoulWorlds.WorldInfo.uid, key));
        Ctx.check(status, "World.getUID");
        return found[0];
    }

    /** The world UUID at {@code offset} of a record of {@code size} bytes; that of the key without one. */
    static UUID uid(MemorySegment record, int size, long offset, String key) {
        UUID uid = size < offset + SoulCore.Uuid.SIZE ? null : Native.uuid(record.asSlice(offset, SoulCore.Uuid.SIZE));
        return uid == null || (uid.getMostSignificantBits() == 0 && uid.getLeastSignificantBits() == 0)
                ? UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8))
                : uid;
    }

    /** An {@code Aabb} record in the thread's scratch. */
    static MemorySegment aabb(double x0, double y0, double z0, double x1, double y1, double z1) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Aabb.SIZE);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.x, x0);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.y, y0);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.z, z0);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.x, x1);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.y, y1);
        rec.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.z, z1);
        return rec;
    }

    /** A {@code BlockBox} record (both corners inclusive) in the thread's scratch. */
    static MemorySegment box(int x0, int y0, int z0, int x1, int y1, int z1) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.BlockBox.SIZE);
        rec.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.x, x0);
        rec.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.y, y0);
        rec.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.z, z0);
        rec.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.x, x1);
        rec.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.y, y1);
        rec.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.z, z1);
        return rec;
    }

    /** A {@code Location} record of a Bukkit location in this world, in the thread's scratch. */
    static MemorySegment location(int world, org.bukkit.Location l) {
        return Native.scratchKept().location(Api.handle(world), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
    }

    // ----- Chunk batches

    /** Sets an {@code Items} field: {@code len} elements at {@code data}; empty for a null segment. */
    static void items(MemorySegment rec, long offset, MemorySegment data, long len) {
        boolean none = data == null || data.equals(MemorySegment.NULL);
        rec.set(ADDRESS, offset + SoulCore.Items.ptr, none ? MemorySegment.NULL : data);
        rec.set(JAVA_LONG, offset + SoulCore.Items.len, none ? 0 : len);
    }

    /**
     * Fills a {@code ChunkSection} record: room for 4096 palette entries and 4096 indices, and
     * 64 biomes; a null segment leaves that part out.
     */
    static void section(MemorySegment sec, int y, MemorySegment palette, MemorySegment indices, MemorySegment biomes) {
        sec.set(JAVA_INT, SoulChunks.ChunkSection.size, (int) SoulChunks.ChunkSection.SIZE);
        sec.set(JAVA_INT, SoulChunks.ChunkSection.y, y);
        items(sec, SoulChunks.ChunkSection.palette, palette, 4096);
        sec.set(JAVA_INT, SoulChunks.ChunkSection.palette_len, 0);
        items(sec, SoulChunks.ChunkSection.indices, indices, 4096);
        items(sec, SoulChunks.ChunkSection.biomes, biomes, 64);
    }

    /** Fills a {@code ChunkData} record for a chunk, without sections and block entities. */
    static void chunkData(MemorySegment req, int x, int z, int flags) {
        req.fill((byte) 0);
        req.set(JAVA_INT, SoulChunks.ChunkData.size, (int) SoulChunks.ChunkData.SIZE);
        req.set(JAVA_INT, SoulChunks.ChunkData.x, x);
        req.set(JAVA_INT, SoulChunks.ChunkData.z, z);
        req.set(JAVA_INT, SoulChunks.ChunkData.flags, flags);
    }

    /**
     * Reads sections of a chunk: at once in a callback that owns the world, queued to the
     * world's owner from a thread that runs no callback.
     */
    static int read(int world, MemorySegment data) {
        MemorySegment ctx = Ctx.callback();
        MemorySegment handle = Api.world(world);
        return ctx.equals(MemorySegment.NULL)
                ? SoulChunks.read_queued(Native.plugin, handle, data)
                : SoulChunks.read(ctx, handle, data);
    }

    /** Writes sections of a chunk, from the same threads as {@link #read}. */
    static int write(int world, MemorySegment data) {
        MemorySegment ctx = Ctx.callback();
        MemorySegment handle = Api.world(world);
        return ctx.equals(MemorySegment.NULL)
                ? SoulChunks.write_queued(Native.plugin, handle, data)
                : SoulChunks.write(ctx, handle, data);
    }
}
