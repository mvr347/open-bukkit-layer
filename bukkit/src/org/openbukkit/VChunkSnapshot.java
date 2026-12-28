// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * A chunk's blocks and biomes as they were when it was taken ({@code Chunk.getChunkSnapshot}):
 * every section read at once from the server ({@code SoulChunks.read}), with its sky and block light
 * ({@code SoulChunks.light}), then readable from any thread. A light section of one value shares one
 * array, so mostly dark or fully lit sections cost nothing.
 */
public abstract class VChunkSnapshot implements ChunkSnapshot {
    private static final java.lang.invoke.MethodHandle NEW = Impl.constructor(VChunkSnapshot.class, Taken.class);

    /** What was read of the chunk. */
    record Taken(
            VWorld world,
            int x,
            int z,
            int minSection,
            int[][] palettes,
            short[][] indices,
            int[][] biomes,
            long fullTime,
            byte[][] sky,
            byte[][] block) {}

    private final String worldName;
    private final NamespacedKey worldKey;
    private final int x;
    private final int z;
    private final int minSection;
    private final long fullTime;
    /** Per section: the block state ids of its palette. */
    private final int[][] palettes;
    /** Per section: the palette index of each block, null for a section of one state. */
    private final short[][] indices;
    /** Per section: 64 numeric biome ids. */
    private final int[][] biomes;

    private final BlockData[][] data;
    /** Per section: 2048 bytes of sky / block light (two blocks a byte), null when the server gave none. */
    private final byte[][] sky;

    private final byte[][] block;

    protected VChunkSnapshot(Taken t) {
        this.sky = t.sky;
        this.block = t.block;
        this.worldName = t.world.getName();
        this.worldKey = t.world.getKey();
        this.x = t.x;
        this.z = t.z;
        this.minSection = t.minSection;
        this.palettes = t.palettes;
        this.indices = t.indices;
        this.biomes = t.biomes;
        this.fullTime = t.fullTime;
        this.data = new BlockData[t.palettes.length][];
    }

    /** The biome ids of the server (the line numbers of its biome registry). */
    private static volatile GenBiomes ids;

    static GenBiomes biomeIds() {
        GenBiomes b = ids;
        if (b == null) {
            ids = b = new GenBiomes(registryEntries("minecraft:worldgen/biome"));
        }
        return b;
    }

    /** The entries of a registry, in the server's order; none when the registry is unknown. */
    static String[] registryEntries(String registry) {
        MemorySegment name = Native.scratch().str(registry);
        java.util.List<String> entries = Native.strings(sink -> SoulData.registry_entries(Native.plugin, name, sink));
        return entries == null ? new String[0] : entries.toArray(String[]::new);
    }

    /** A chunk's sections as read: per section its palette, its blocks' indices (null for one state) and its biomes. */
    record Sections(int[][] palettes, short[][] indices, int[][] biomes) {
        /** The block state id at a block position inside the chunk. */
        int state(int minHeight, int x, int y, int z) {
            int s = (y - minHeight) >> 4;
            short[] idx = indices[s];
            return palettes[s][idx == null ? 0 : idx[((y & 15) * 16 + (z & 15)) * 16 + (x & 15)] & 0xffff];
        }
    }

    /** Reads every section of a chunk at once, loading the chunk when {@code load} (else an unloaded one fails). */
    static Sections sections(VWorld world, int x, int z, boolean load) {
        int minSection = world.getMinHeight() >> 4;
        int count = (world.getMaxHeight() - world.getMinHeight()) >> 4;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sections = arena.allocate(SoulChunks.ChunkSection.SIZE * count, 8);
            MemorySegment[] palette = new MemorySegment[count];
            MemorySegment[] index = new MemorySegment[count];
            MemorySegment[] biome = new MemorySegment[count];
            for (int i = 0; i < count; i++) {
                MemorySegment sec = sections.asSlice(SoulChunks.ChunkSection.SIZE * i, SoulChunks.ChunkSection.SIZE);
                palette[i] = arena.allocate(4L * 4096, 4);
                index[i] = arena.allocate(2L * 4096, 2);
                biome[i] = arena.allocate(4L * 64, 4);
                WorldApi.section(sec, minSection + i, palette[i], index[i], biome[i]);
            }
            MemorySegment req = arena.allocate(SoulChunks.ChunkData.SIZE, 8);
            WorldApi.chunkData(req, x, z, load ? SoulChunks.BATCH_FLAG_LOAD : 0);
            WorldApi.items(req, SoulChunks.ChunkData.sections, sections, count);
            Native.scratch();
            Ctx.check(WorldApi.read(world.id, req), "Chunk.getChunkSnapshot");
            int[][] palettes = new int[count][];
            short[][] indices = new short[count][];
            int[][] biomes = new int[count][];
            for (int i = 0; i < count; i++) {
                int len =
                        sections.get(JAVA_INT, SoulChunks.ChunkSection.SIZE * i + SoulChunks.ChunkSection.palette_len);
                palettes[i] = palette[i].asSlice(0, 4L * len).toArray(JAVA_INT);
                indices[i] = len == 1 ? null : index[i].toArray(JAVA_SHORT);
                biomes[i] = biome[i].toArray(JAVA_INT);
            }
            return new Sections(palettes, indices, biomes);
        }
    }

    /** Takes a chunk with its blocks and biomes, loading it when needed. */
    static ChunkSnapshot take(VWorld world, int x, int z) {
        int count = (world.getMaxHeight() - world.getMinHeight()) >> 4;
        Sections s = sections(world, x, z, true);
        byte[][][] light = light(world, x, z, count);
        Taken t = new Taken(
                world,
                x,
                z,
                world.getMinHeight() >> 4,
                s.palettes(),
                s.indices(),
                s.biomes(),
                world.getFullTime(),
                light == null ? null : light[0],
                light == null ? null : light[1]);
        try {
            return (VChunkSnapshot) NEW.invokeExact(t);
        } catch (Throwable e) {
            throw Native.rethrow(e);
        }
    }

    /**
     * Paper's {@code getEmptyChunkSnapshot}: air in every section, full sky light and no block
     * light, the chunk's biomes when asked for (it is loaded for them), else none.
     */
    static ChunkSnapshot empty(VWorld world, int x, int z, boolean withBiomes) {
        int minSection = world.getMinHeight() >> 4;
        int count = (world.getMaxHeight() - world.getMinHeight()) >> 4;
        int air = NativeAccess.stateId("minecraft:air");
        int[][] palettes = new int[count][];
        short[][] indices = new short[count][];
        byte[][] sky = new byte[count][];
        byte[][] block = new byte[count][];
        byte[] lit = new byte[2048];
        java.util.Arrays.fill(lit, (byte) 0xFF);
        byte[] dark = new byte[2048];
        for (int i = 0; i < count; i++) {
            palettes[i] = new int[] {air};
            sky[i] = lit;
            block[i] = dark;
        }
        int[][] biomes = withBiomes ? ((VChunkSnapshot) take(world, x, z)).biomes : null;
        Taken t = new Taken(world, x, z, minSection, palettes, indices, biomes, world.getFullTime(), sky, block);
        try {
            return (VChunkSnapshot) NEW.invokeExact(t);
        } catch (Throwable e) {
            throw Native.rethrow(e);
        }
    }

    /** A light section of one value (all dark or all lit), shared. */
    private static final byte[][] UNIFORM = new byte[256][];

    /** The sky and block light of the loaded chunk, per section; null when the server gives none. */
    static byte[][][] light(VWorld world, int x, int z, int count) {
        MemorySegment sink = Native.sink(Native.scratch());
        int status;
        try {
            status = SoulChunks.light(Ctx.current(), Api.world(world.id), x, z, sink);
        } catch (UnsupportedOperationException e) {
            return null;
        }
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        byte[] all = Native.sunkBytes();
        if (all.length < 2 * 2048 * count) {
            return null;
        }
        byte[][][] out = new byte[2][count][];
        for (int kind = 0; kind < 2; kind++) {
            for (int i = 0; i < count; i++) {
                int from = (kind * count + i) * 2048;
                out[kind][i] = shared(java.util.Arrays.copyOfRange(all, from, from + 2048));
            }
        }
        return out;
    }

    private static byte[] shared(byte[] section) {
        byte first = section[0];
        for (byte b : section) {
            if (b != first) {
                return section;
            }
        }
        synchronized (UNIFORM) {
            byte[] u = UNIFORM[first & 0xff];
            if (u == null) {
                UNIFORM[first & 0xff] = u = section;
            }
            return u;
        }
    }

    private int light(byte[][] layer, int bx, int y, int bz) {
        checkXz(bx, bz);
        if (layer == null) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: the light of a chunk snapshot needs a newer server (chunks 1.3)");
        }
        int index = (y & 15) << 8 | bz << 4 | bx;
        int b = layer[section(y)][index >> 1];
        return (index & 1) == 0 ? b & 15 : b >> 4 & 15;
    }

    @Override
    public int getBlockSkyLight(int bx, int y, int bz) {
        return light(sky, bx, y, bz);
    }

    @Override
    public int getBlockEmittedLight(int bx, int y, int bz) {
        return light(block, bx, y, bz);
    }

    private int section(int y) {
        int s = (y >> 4) - minSection;
        if (s < 0 || s >= palettes.length) {
            throw new IllegalArgumentException("Y " + y + " is outside the world's height");
        }
        return s;
    }

    private static void checkXz(int bx, int bz) {
        if (bx < 0 || bx > 15 || bz < 0 || bz > 15) {
            throw new IllegalArgumentException("Block coordinates must be within 0 and 15 (" + bx + ", " + bz + ")");
        }
    }

    /** The palette index of a block. */
    private int paletteIndex(int s, int bx, int y, int bz) {
        short[] idx = indices[s];
        return idx == null ? 0 : idx[((y & 15) * 16 + bz) * 16 + bx] & 0xffff;
    }

    private int state(int bx, int y, int bz) {
        checkXz(bx, bz);
        int s = section(y);
        return palettes[s][paletteIndex(s, bx, y, bz)];
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public String getWorldName() {
        return worldName;
    }

    @Override
    public NamespacedKey getWorldKey() {
        return worldKey;
    }

    @Override
    public long getCaptureFullTime() {
        return fullTime;
    }

    @Override
    public BlockData getBlockData(int bx, int y, int bz) {
        checkXz(bx, bz);
        int s = section(y);
        int p = paletteIndex(s, bx, y, bz);
        BlockData[] cache = data[s];
        if (cache == null) {
            data[s] = cache = new BlockData[palettes[s].length];
        }
        BlockData d = cache[p];
        if (d == null) {
            cache[p] = d = VBlockData.of(palettes[s][p]);
        }
        return d.clone();
    }

    @Override
    public Material getBlockType(int bx, int y, int bz) {
        return getBlockData(bx, y, bz).getMaterial();
    }

    @Override
    public boolean isSectionEmpty(int sy) {
        int s = sy - minSection;
        if (s < 0 || s >= palettes.length) {
            throw new IllegalArgumentException("Section " + sy + " is outside the world's height");
        }
        for (int state : palettes[s]) {
            if (!VBlockData.of(state).getMaterial().isAir()) {
                return false;
            }
        }
        return true;
    }

    /** The highest block that is not air, as the {@code WORLD_SURFACE} heightmap (one below the world without any). */
    @Override
    public int getHighestBlockYAt(int bx, int bz) {
        checkXz(bx, bz);
        for (int s = palettes.length - 1; s >= 0; s--) {
            boolean anyBlock = false;
            for (int state : palettes[s]) {
                anyBlock |= !VBlockData.of(state).getMaterial().isAir();
            }
            if (!anyBlock) {
                continue;
            }
            int base = (s + minSection) << 4;
            for (int y = base + 15; y >= base; y--) {
                if (!VBlockData.of(palettes[s][paletteIndex(s, bx, y, bz)])
                        .getMaterial()
                        .isAir()) {
                    return y;
                }
            }
        }
        return (minSection << 4) - 1;
    }

    @Override
    public Biome getBiome(int bx, int y, int bz) {
        checkXz(bx, bz);
        if (biomes == null) {
            throw new IllegalStateException(
                    "ChunkSnapshot created without biome. Please call getSnapshot with includeBiome=true");
        }
        int s = section(y);
        return biomeIds().biome(biomes[s][(((y & 15) >> 2) * 4 + (bz >> 2)) * 4 + (bx >> 2)]);
    }

    @Override
    @SuppressWarnings("deprecation")
    public Biome getBiome(int bx, int bz) {
        return getBiome(bx, minSection << 4, bz);
    }

    /** The block's legacy (pre-1.13) data value. */
    @Override
    @SuppressWarnings("deprecation")
    public int getData(int bx, int y, int bz) {
        return LegacyMaterials.data(getBlockData(bx, y, bz)).getData();
    }

    /** Per block position: the temperature read so far (see {@link #getRawBiomeTemperature(int, int, int)}). */
    private final java.util.Map<Integer, Double> temperatures = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@code Biome.getTemperature(pos, seaLevel)} there: the biome's temperature with its modifier,
     * lowered above the sea level. Read from the world the first time it is asked for a block (the
     * temperature only changes with the biome), then kept with the snapshot.
     */
    @Override
    public double getRawBiomeTemperature(int bx, int y, int bz) {
        checkXz(bx, bz);
        if (biomes == null) {
            throw new IllegalStateException(
                    "ChunkSnapshot created without biome. Please call getSnapshot with includeBiome=true");
        }
        section(y);
        org.bukkit.World world = org.bukkit.Bukkit.getWorld(worldKey);
        if (world == null) {
            throw new IllegalStateException("The world " + worldName + " is not loaded");
        }
        int at = ((y - (minSection << 4)) << 8) | (bz << 4) | bx;
        Double known = temperatures.get(at);
        if (known != null) return known;
        // Not in computeIfAbsent: it holds a lock of the map while the world answers.
        double now = world.getBlockAt((x << 4) + bx, y, (z << 4) + bz).getTemperature();
        temperatures.put(at, now);
        return now;
    }

    @Override
    @SuppressWarnings("deprecation")
    public double getRawBiomeTemperature(int bx, int bz) {
        return getRawBiomeTemperature(bx, minSection << 4, bz);
    }

    @Override
    public boolean contains(BlockData block) {
        VEntityKinds.notNull(block, "Block");
        for (int[] palette : palettes) {
            for (int state : palette) {
                if (VBlockData.of(state).equals(block)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean contains(Biome biome) {
        VEntityKinds.notNull(biome, "Biome");
        int id = biomeIds().id(biome);
        if (biomes == null) {
            return false;
        }
        for (int[] section : biomes) {
            for (int b : section) {
                if (b == id) {
                    return true;
                }
            }
        }
        return false;
    }
}
