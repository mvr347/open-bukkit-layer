// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.ChunkHost;

/** Whole chunk sections for the shadow levels, through {@code soulshale.chunks} 1.5 and {@code soulshale.blocks} 1.15. */
final class NmsChunks extends NmsEdits implements ChunkHost {
    private static final int VOLUME = 4096;
    /** Keeps the biome that is there ({@code u32::MAX}). */
    private static final int KEEP = -1;

    /** Whether the server reads and writes a biome per block, replaces block entities and takes update flags. */
    static boolean available() {
        return SoulChunks.hostMinor() >= 5 && SoulBlocks.hostMinor() >= 15;
    }

    /** Links the calls of an edit and runs the Java side of its write, without calling the server; any thread. */
    static void warmUp() throws ClassNotFoundException {
        List<String> calls = List.of(
                "SoulBlocks$H_read_key",
                "SoulBlocks$H_heights",
                "SoulBlocks$H_get_box",
                "SoulChunks$H_read",
                "SoulChunks$H_write");
        for (String call : calls) {
            Class.forName("org.openbukkit.abi." + call, true, NmsChunks.class.getClassLoader());
        }
        if (SoulChunks.hostMinor() >= 6) {
            Class.forName("org.openbukkit.abi.SoulChunks$H_packet_data", true, NmsChunks.class.getClassLoader());
        }
        int[] states = new int[VOLUME];
        for (int round = 0; round < 30; round++) {
            for (int i = 0; i < VOLUME; i++) {
                states[i] = (i >> 4) % (round + 1);
            }
            try (Arena arena = Arena.ofConfined()) {
                fill(arena, arena.allocate(SoulChunks.ChunkSection.SIZE, 8), new Section(0, states, null));
            }
        }
    }

    /** Only the callback's thread asks for a key. */
    private final MemorySegment key = Arena.ofAuto().allocate(SoulBlocks.ReadKey.SIZE, 8);

    @Override
    public boolean key(String dimension, long[] out) {
        MemorySegment ctx = Ctx.current();
        if (SoulBlocks.read_key(ctx, handle(dimension), key) != SoulCore.STATUS_OK) {
            return false;
        }
        out[0] = key.get(JAVA_LONG, SoulBlocks.ReadKey.table);
        out[1] = key.get(JAVA_LONG, SoulBlocks.ReadKey.epoch);
        return true;
    }

    private static MemorySegment handle(String dimension) {
        return Api.world(NmsWorldHost.world(dimension).id);
    }

    /** One section read of a chunk; false when it is not loaded. */
    private static boolean read(
            Arena arena, String dimension, int x, int z, int sectionY, MemorySegment section, MemorySegment biomes) {
        MemorySegment req = arena.allocate(SoulChunks.ChunkData.SIZE, 8);
        section.set(JAVA_INT, SoulChunks.ChunkSection.size, (int) SoulChunks.ChunkSection.SIZE);
        section.set(JAVA_INT, SoulChunks.ChunkSection.y, sectionY);
        WorldApi.items(section, SoulChunks.ChunkSection.palette, arena.allocate(4L * VOLUME, 4), VOLUME);
        WorldApi.items(section, SoulChunks.ChunkSection.indices, arena.allocate(2L * VOLUME, 2), VOLUME);
        WorldApi.items(section, SoulChunks.ChunkSection.biomes, biomes, VOLUME);
        WorldApi.chunkData(req, x, z, 0);
        WorldApi.items(req, SoulChunks.ChunkData.sections, section, 1);
        MemorySegment ctx = Ctx.ahead();
        int status = ctx.equals(MemorySegment.NULL)
                ? SoulChunks.read_queued(Native.plugin, handle(dimension), req)
                : SoulChunks.read(ctx, handle(dimension), req);
        return loaded(status, "chunks.read");
    }

    private static boolean loaded(int status, String what) {
        if (status == SoulCore.STATUS_NOT_LOADED || status == SoulCore.STATUS_NOT_FOUND) {
            return false;
        }
        Ctx.check(status, what);
        return true;
    }

    private static MemorySegment data(MemorySegment section, long items, long bytes) {
        return section.get(ADDRESS, items + SoulCore.Items.ptr).reinterpret(bytes);
    }

    @Override
    public Blocks blocks(String dimension, int chunkX, int chunkZ, int sectionY) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment section = arena.allocate(SoulChunks.ChunkSection.SIZE, 8);
            if (!read(arena, dimension, chunkX, chunkZ, sectionY, section, MemorySegment.NULL)) {
                return null;
            }
            int len = section.get(JAVA_INT, SoulChunks.ChunkSection.palette_len);
            int[] palette =
                    data(section, SoulChunks.ChunkSection.palette, 4L * len).toArray(JAVA_INT);
            return new Blocks(
                    palette,
                    len == 1
                            ? null
                            : data(section, SoulChunks.ChunkSection.indices, 2L * VOLUME)
                                    .toArray(JAVA_SHORT));
        }
    }

    @Override
    public String[] biomes(String dimension, int chunkX, int chunkZ, int sectionY) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment section = arena.allocate(SoulChunks.ChunkSection.SIZE, 8);
            MemorySegment ids = arena.allocate(4L * VOLUME, 4);
            if (!read(arena, dimension, chunkX, chunkZ, sectionY, section, ids)) {
                return null;
            }
            GenBiomes known = VChunkSnapshot.biomeIds();
            String[] out = new String[VOLUME];
            for (int i = 0; i < VOLUME; i++) {
                out[i] = known.key(ids.getAtIndex(JAVA_INT, i));
            }
            return out;
        }
    }

    @Override
    public byte[] blockEntities(String dimension, int chunkX, int chunkZ) {
        MemorySegment ctx = Ctx.current();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment req = arena.allocate(SoulChunks.ChunkData.SIZE, 8);
            WorldApi.chunkData(req, chunkX, chunkZ, 0);
            req.set(ADDRESS, SoulChunks.ChunkData.block_entities_out, Native.sink(Native.scratch()));
            int status = SoulChunks.read(ctx, handle(dimension), req);
            return loaded(status, "chunks.read") ? Native.sunkBytes() : null;
        }
    }

    @Override
    public byte[] packetData(String dimension, int chunkX, int chunkZ) {
        if (SoulChunks.hostMinor() < 6) {
            return null;
        }
        MemorySegment ctx = Ctx.current();
        int status = SoulChunks.packet_data(ctx, handle(dimension), chunkX, chunkZ, Native.sink(Native.scratch()));
        // Another host may not know the packets of this Minecraft version.
        return status != SoulCore.STATUS_UNSUPPORTED && loaded(status, "chunks.packet_data")
                ? Native.sunkBytes()
                : null;
    }

    @Override
    public int[] heights(String dimension, int chunkX, int chunkZ, String heightmap) {
        int map = switch (heightmap) {
            case "WORLD_SURFACE" -> SoulBlocks.HEIGHTMAP_WORLD_SURFACE;
            case "OCEAN_FLOOR" -> SoulBlocks.HEIGHTMAP_OCEAN_FLOOR;
            case "MOTION_BLOCKING" -> SoulBlocks.HEIGHTMAP_MOTION_BLOCKING;
            case "MOTION_BLOCKING_NO_LEAVES" -> SoulBlocks.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES;
            default -> throw new IllegalArgumentException("Heightmap " + heightmap);
        };
        MemorySegment ctx = Ctx.current();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(4L * 256, 4);
            MemorySegment items = arena.allocate(SoulCore.Items.SIZE, 8);
            WorldApi.items(items, 0, out, 256);
            int status = SoulBlocks.heights(ctx, handle(dimension), chunkX, chunkZ, map, items);
            return loaded(status, "blocks.heights") ? out.toArray(JAVA_INT) : null;
        }
    }

    @Override
    public byte[][][] light(String dimension, int chunkX, int chunkZ) {
        VWorld w = NmsWorldHost.world(dimension);
        return VChunkSnapshot.light(w, chunkX, chunkZ, (w.getMaxHeight() - w.getMinHeight()) >> 4);
    }

    @Override
    public int lightAt(String dimension, int x, int y, int z, boolean sky) {
        org.bukkit.block.Block block = NmsWorldHost.world(dimension).getBlockAt(x, y, z);
        return sky ? block.getLightFromSky() : block.getLightFromBlocks();
    }

    @Override
    public void write(String dimension, int chunkX, int chunkZ, List<Section> sections, byte[] blockEntities) {
        try (Arena arena = Arena.ofConfined()) {
            int count = sections.size();
            MemorySegment records = arena.allocate(Math.max(1, SoulChunks.ChunkSection.SIZE * count), 8);
            for (int i = 0; i < count; i++) {
                fill(
                        arena,
                        records.asSlice(SoulChunks.ChunkSection.SIZE * i, SoulChunks.ChunkSection.SIZE),
                        sections.get(i));
            }
            MemorySegment req = arena.allocate(SoulChunks.ChunkData.SIZE, 8);
            WorldApi.chunkData(
                    req, chunkX, chunkZ, SoulChunks.BATCH_FLAG_LOAD | SoulChunks.BATCH_FLAG_REPLACE_BLOCK_ENTITIES);
            WorldApi.items(req, SoulChunks.ChunkData.sections, records, count);
            if (blockEntities != null) {
                MemorySegment bytes = arena.allocate(blockEntities.length);
                MemorySegment.copy(blockEntities, 0, bytes, JAVA_BYTE, 0, blockEntities.length);
                req.set(ADDRESS, SoulChunks.ChunkData.block_entities_in + SoulCore.Bytes.ptr, bytes);
                req.set(JAVA_LONG, SoulChunks.ChunkData.block_entities_in + SoulCore.Bytes.len, blockEntities.length);
            }
            Ctx.check(WorldApi.write(NmsWorldHost.world(dimension).id, req), "chunks.write");
        }
    }

    private static void fill(Arena arena, MemorySegment record, Section section) {
        record.set(JAVA_INT, SoulChunks.ChunkSection.size, (int) SoulChunks.ChunkSection.SIZE);
        record.set(JAVA_INT, SoulChunks.ChunkSection.y, section.y());
        int[] states = section.states();
        if (states != null) {
            // Slot of a state in the palette; the kept blocks have one too.
            Int2IntOpenHashMap slots = new Int2IntOpenHashMap();
            slots.defaultReturnValue(-1);
            MemorySegment indices = arena.allocate(2L * VOLUME, 2);
            int[] palette = new int[VOLUME];
            int last = states[0] + 1;
            int slot = 0;
            for (int i = 0; i < VOLUME; i++) {
                int state = states[i];
                if (state != last) {
                    last = state;
                    slot = slots.get(state);
                    if (slot < 0) {
                        slot = slots.size();
                        slots.put(state, slot);
                        palette[slot] = state;
                    }
                }
                indices.setAtIndex(JAVA_SHORT, i, (short) slot);
            }
            int len = slots.size();
            MemorySegment entries = arena.allocate(4L * len, 4);
            MemorySegment.copy(palette, 0, entries, JAVA_INT, 0, len);
            WorldApi.items(record, SoulChunks.ChunkSection.palette, entries, len);
            record.set(JAVA_INT, SoulChunks.ChunkSection.palette_len, len);
            WorldApi.items(record, SoulChunks.ChunkSection.indices, indices, VOLUME);
        }
        String[] biomes = section.biomes();
        if (biomes != null) {
            GenBiomes known = VChunkSnapshot.biomeIds();
            MemorySegment ids = arena.allocate(4L * VOLUME, 4);
            for (int i = 0; i < VOLUME; i++) {
                ids.setAtIndex(JAVA_INT, i, biomes[i] == null ? KEEP : known.id(biomes[i]));
            }
            WorldApi.items(record, SoulChunks.ChunkSection.biomes, ids, VOLUME);
        }
    }

    @Override
    public boolean setBlock(String dimension, int x, int y, int z, int state, int flags) {
        return NativeAccess.setBlock(NmsWorldHost.world(dimension), x, y, z, state, flags);
    }

    @Override
    public void updateNeighbors(String dimension, int x, int y, int z, int source, int skip) {
        NativeAccess.neighborUpdate(
                NmsWorldHost.world(dimension),
                x,
                y,
                z,
                (ctx, world, pos) -> SoulBlocks.update_neighbors(ctx, world, pos, source, skip));
    }

    @Override
    public void neighborChanged(String dimension, int x, int y, int z, int source, int state, boolean moved) {
        NativeAccess.neighborUpdate(
                NmsWorldHost.world(dimension),
                x,
                y,
                z,
                (ctx, world, pos) -> SoulBlocks.neighbor_changed(ctx, world, pos, source, state, moved ? 1 : 0));
    }

    @Override
    public void tickLater(String dimension, int x, int y, int z, boolean fluid, long delay, BooleanSupplier still) {
        VWorld w = NmsWorldHost.world(dimension);
        Layer.server.scheduler.sync(
                null,
                () -> {
                    if (w.isChunkLoaded(x >> 4, z >> 4) && still.getAsBoolean()) {
                        var block = (VBlock) w.getBlockAt(x, y, z);
                        if (fluid) block.fluidTick();
                        else block.tick();
                    }
                },
                Math.max(delay, 1),
                0,
                w.id);
    }
}
