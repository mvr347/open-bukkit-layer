// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Block states read ahead by section for the thread that runs the current callback (#844): bulk
 * reads ({@code World.getBlockAt(..).getType()} over whole areas) come from Java memory instead
 * of one host call each. A section is read with one {@code blocks.get_box} and kept while the
 * world's read key ({@code blocks.read_key}) stays the same: the server gives a new key with
 * every change of a block or of the loaded chunks, whoever makes it (ticks, players, other
 * plugins, world generation, other threads). While {@link Native#epoch} stands still no host
 * call and no callback ran in between, so the key is only asked again after one; every write
 * of the layer is such a call, so it drops what was read before. Threads that do not run the
 * current callback (async tasks) read as before.
 */
final class BlockCache {
    /** Where the states come from: the server, or a test's world. */
    interface Source {
        /** The world's read key (table, epoch) into {@code out}; false when it cannot be read now. */
        boolean key(int world, long[] out);

        /**
         * The 4096 states of a section in section order ({@code (y * 16 + z) * 16 + x}) into
         * {@code out}; false when its chunk is not loaded.
         */
        boolean section(int world, int sx, int sy, int sz, short[] out);

        /**
         * The 256 heights of heightmap {@code map} of a chunk ({@code blocks.heights}, index
         * {@code x + z * 16}) into {@code out}; false when its chunk is not loaded.
         */
        boolean heights(int world, int cx, int cz, int map, int[] out);
    }

    /** Cached sections: two ways per set, at most 8 KiB each (4 MiB per thread). */
    private static final int SLOTS = 512;

    private static final long EMPTY = Long.MIN_VALUE;
    /** No section has this Y ({@code y >> 4} of an int never is). */
    private static final int NO_SECTION = Integer.MIN_VALUE;
    /** Reads straight from the server after the cache was dropped, before it fills again. */
    private static final int WARM_UP = 16;
    /** Fills judged at once: fewer than {@link #MIN_HITS} reads per fill do not pay for them. */
    private static final int JUDGED = 16;

    private static final int MIN_HITS = 32;
    /** Hits beyond this many change no judgement: counting stops there, so repeated reads store nothing. */
    private static final int ENOUGH_HITS = JUDGED * MIN_HITS;
    /** Reads straight from the server after fills did not pay. */
    private static final int BACK_OFF = 4096;

    private static final ThreadLocal<BlockCache> CACHES = ThreadLocal.withInitial(() -> new BlockCache(new Server()));
    /** The cache last used, to skip the thread-local lookup while one thread reads. */
    private static BlockCache last;

    private final Thread thread = Thread.currentThread();
    private final Source source;
    private final long[] keys = new long[SLOTS];
    private final short[][] states = new short[SLOTS][];
    /** Per set: the way read last (the other one is replaced first). */
    private final boolean[] recent = new boolean[SLOTS / 2];

    /** Cached chunk heightmaps: direct mapped by chunk and map, 1 KiB each. */
    private static final int HEIGHT_SLOTS = 64;

    private final long[] heightKeys = new long[HEIGHT_SLOTS];
    private final int[][] heights = new int[HEIGHT_SLOTS][];

    /**
     * The section read last (its section coordinates, {@link #NO_SECTION} for none) and its
     * states: consecutive reads of one section skip the lookup.
     */
    private int lastSx;

    private int lastSy = NO_SECTION;
    private int lastSz;

    private short[] lastStates;

    private final long[] key = new long[2];
    private int world = -1;
    private long table;
    private long epoch;
    /** {@link Native#epoch} when the key was last confirmed; the cache is current while it is unchanged. */
    private long confirmed = -1;

    private long checked = -1;
    private int allocated;
    private boolean valid;
    /** Misses read straight from the server before the next fill. */
    private int direct;

    /** Whether a section was cached since the cache was dropped last. */
    private boolean filled;

    private int fills;
    private int hits;

    /** Only the owner may retire its cache. Each callback advances the epoch before any read. */
    static void trimIdle() {
        BlockCache c = last;
        if (c == null || c.thread != Thread.currentThread()) {
            return;
        }
        if (c.allocated >= SLOTS / 4 && c.checked == c.confirmed) {
            CACHES.remove();
            last = null;
        } else {
            c.checked = c.confirmed;
        }
    }

    /**
     * The block an event is about and the state the server handed out with it: reads of it need no
     * host call while none was made since ({@link Native#epoch}). Only the thread that runs the
     * callback writes and reads it.
     */
    private static long shownThread;

    private static long shownEpoch = -1;
    private static int shownWorld;
    private static int shownX;
    private static int shownY;
    private static int shownZ;
    private static int shownState;

    /** The current callback is about the block at a position, which has {@code state} now. */
    static void shown(VWorld w, int x, int y, int z, int state) {
        shownThread = Thread.currentThread().threadId();
        shownWorld = w.id;
        shownX = x;
        shownY = y;
        shownZ = z;
        shownState = state;
        shownEpoch = Native.epoch;
    }

    /** The state {@link #shown} gave for a position, or -1. */
    static int shown(VWorld w, int x, int y, int z) {
        return shownEpoch == Native.epoch
                        && shownX == x
                        && shownY == y
                        && shownZ == z
                        && shownWorld == w.id
                        && shownThread == Thread.currentThread().threadId()
                ? shownState
                : -1;
    }

    BlockCache(Source source) {
        this.source = source;
        Arrays.fill(keys, EMPTY);
        Arrays.fill(heightKeys, EMPTY);
    }

    /**
     * The state at a position of a loaded chunk inside the build height as the cache has it, or
     * -1: the caller reads it from the server (another thread, a chunk that is not loaded, a
     * world it cannot read now, or reads that do not pay for a cache).
     */
    static int state(VWorld w, int x, int y, int z) {
        if (!Ctx.mine()) {
            return -1;
        }
        BlockCache c = last;
        if (c == null || c.thread != Thread.currentThread()) {
            c = CACHES.get();
            last = c;
        }
        return c.read(w.id, x, y, z, w.getMinHeight(), w.getMaxHeight());
    }

    /**
     * Another read of the section read last while nothing called the host since: its state
     * without a lookup, or -1. That section lies inside the world, so any position may be asked.
     * The cache was confirmed by this thread while it ran the callback; as every change of the
     * callback's owner advances the epoch ({@link Ctx#set}), the same epoch means it still does.
     */
    static int again(VWorld w, int x, int y, int z) {
        BlockCache c = last;
        return c != null && c.thread == Thread.currentThread() ? c.again(w.id, x, y, z) : -1;
    }

    /** {@link #again(VWorld, int, int, int)} on this thread's cache. */
    int again(int w, int x, int y, int z) {
        if (confirmed == Native.epoch && world == w && lastSy == y >> 4 && lastSx == x >> 4 && lastSz == z >> 4) {
            if (hits < ENOUGH_HITS) {
                hits++;
            }
            return lastStates[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] & 0xFFFF;
        }
        return -1;
    }

    /**
     * Vanilla's {@code getHeight} of heightmap {@code map} ({@code blocks.heights}) at a column of
     * a loaded chunk as the cache has it, or {@link Integer#MIN_VALUE}: the caller asks the server.
     * A chunk's map is read whole with one call, which answers this read too, so filling always pays.
     */
    static int height(VWorld w, int x, int z, int map) {
        if (!Ctx.mine()) {
            return Integer.MIN_VALUE;
        }
        BlockCache c = last;
        if (c == null || c.thread != Thread.currentThread()) {
            c = CACHES.get();
            last = c;
        }
        return c.height(w.id, x, z, map);
    }

    int height(int w, int x, int z, int map) {
        if (map < 0 || map > 7 || !current(w)) {
            return Integer.MIN_VALUE;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        long k = ((long) (cx & 0x3FFFFFFF) << 33) | ((long) (cz & 0x3FFFFFFF) << 3) | map;
        int slot = (int) ((k * 0x9E3779B97F4A7C15L) >>> 58);
        int[] into = heights[slot];
        if (heightKeys[slot] != k) {
            if (into == null) {
                into = new int[256];
                heights[slot] = into;
            }
            heightKeys[slot] = EMPTY;
            if (!source.heights(w, cx, cz, map, into)) {
                return Integer.MIN_VALUE;
            }
            // The read is a host call: confirm that the key is still the one the map belongs to.
            long t = table;
            long e = epoch;
            if (!current(w) || table != t || epoch != e) {
                return Integer.MIN_VALUE;
            }
            heightKeys[slot] = k;
        }
        return into[(x & 15) | ((z & 15) << 4)];
    }

    int read(int w, int x, int y, int z, int minY, int maxY) {
        if (y < minY || y >= maxY) {
            return -1;
        }
        if (direct > 0 && !filled) {
            // Nothing to confirm: the server answers this read anyway.
            direct--;
            return -1;
        }
        if (!current(w)) {
            return -1;
        }
        int sx = x >> 4;
        int sy = y >> 4;
        int sz = z >> 4;
        if (sy == lastSy && sx == lastSx && sz == lastSz) {
            if (hits < ENOUGH_HITS) {
                hits++;
            }
            return lastStates[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] & 0xFFFF;
        }
        long k = pack(sx, sy, sz);
        int slot = slot(k);
        if (keys[slot] != k) {
            slot ^= 1;
            if (keys[slot] != k) {
                return miss(w, sx, sy, sz, k, x, y, z);
            }
        }
        recent[slot >> 1] = (slot & 1) != 0;
        if (hits < ENOUGH_HITS) {
            hits++;
        }
        lastSx = sx;
        lastSy = sy;
        lastSz = sz;
        lastStates = states[slot];
        return lastStates[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] & 0xFFFF;
    }

    /** Whether the cache holds world {@code w} as the server has it now; asks the key after any host call. */
    private boolean current(int w) {
        if (valid && world == w && confirmed == Native.epoch) {
            return true;
        }
        if (!source.key(w, key)) {
            drop();
            return false;
        }
        if (!valid || world != w || key[0] != table || key[1] != epoch) {
            drop();
            world = w;
            table = key[0];
            epoch = key[1];
            valid = true;
        }
        confirmed = Native.epoch;
        return true;
    }

    private int miss(int w, int sx, int sy, int sz, long k, int x, int y, int z) {
        lastSy = NO_SECTION;
        if (direct > 0) {
            direct--;
            return -1;
        }
        int slot = slot(k);
        if (keys[slot] != EMPTY && (keys[slot ^ 1] == EMPTY || !recent[slot >> 1])) {
            slot ^= 1;
        }
        short[] into = states[slot];
        if (into == null) {
            into = new short[4096];
            states[slot] = into;
            allocated++;
        }
        keys[slot] = EMPTY;
        if (!source.section(w, sx, sy, sz, into)) {
            // Not loaded: the server's read loads it (or answers for an unloaded chunk).
            direct = WARM_UP;
            return -1;
        }
        // The read is a host call: confirm that the key is still the one the section belongs to.
        long t = table;
        long e = epoch;
        if (!current(w) || table != t || epoch != e) {
            return -1;
        }
        keys[slot] = k;
        filled = true;
        recent[slot >> 1] = (slot & 1) != 0;
        if (++fills == JUDGED) {
            if (hits < ENOUGH_HITS) {
                direct = BACK_OFF;
            }
            fills = 0;
            hits = 0;
        }
        return into[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] & 0xFFFF;
    }

    /** Forgets every section (the world changed or another world is read). */
    private void drop() {
        if (valid) {
            Arrays.fill(keys, EMPTY);
            Arrays.fill(heightKeys, EMPTY);
            filled = false;
            lastSy = NO_SECTION;
            valid = false;
            direct = WARM_UP;
        }
    }

    private static long pack(int sx, int sy, int sz) {
        return ((long) (sx & 0x3FFFFF) << 42) | ((long) (sz & 0x3FFFFF) << 20) | (sy & 0xFFFFF);
    }

    /** The first way of the key's set (an even slot). */
    private static int slot(long k) {
        long h = k * 0x9E3779B97F4A7C15L;
        return (int) (h >>> (64 - Integer.numberOfTrailingZeros(SLOTS))) & (SLOTS - 2);
    }

    /** The server's blocks of the world (owner thread of the running callback). */
    private static final class Server implements Source {
        private final MemorySegment keyOut = Arena.ofAuto().allocate(SoulBlocks.ReadKey.SIZE, 8);
        private final MemorySegment buffer = Arena.ofAuto().allocate(4096L * 4, 4);

        @Override
        public boolean key(int world, long[] out) {
            var s = Native.scratch();
            if (SoulBlocks.read_key(Ctx.current(), s.world(Api.handle(world)), keyOut) != SoulCore.STATUS_OK) {
                return false;
            }
            out[0] = keyOut.get(JAVA_LONG, SoulBlocks.ReadKey.table);
            out[1] = keyOut.get(JAVA_LONG, SoulBlocks.ReadKey.epoch);
            return true;
        }

        @Override
        public boolean section(int world, int sx, int sy, int sz, short[] out) {
            var s = Native.scratch();
            MemorySegment area = s.alloc(SoulCore.BlockBox.SIZE);
            MemorySegment.copy(
                    s.pos(sx << 4, sy << 4, sz << 4), 0, area, SoulCore.BlockBox.min, SoulCore.BlockPos.SIZE);
            MemorySegment.copy(
                    s.pos((sx << 4) + 15, (sy << 4) + 15, (sz << 4) + 15),
                    0,
                    area,
                    SoulCore.BlockBox.max,
                    SoulCore.BlockPos.SIZE);
            int status = SoulBlocks.get_box(Ctx.current(), s.world(Api.handle(world)), area, s.items(buffer, 4096));
            if (status != SoulCore.STATUS_OK || buffer.get(JAVA_INT, 0) == SoulCore.BLOCK_STATE_NONE) {
                return false;
            }
            for (int i = 0; i < 4096; i++) {
                out[i] = (short) buffer.getAtIndex(JAVA_INT, i);
            }
            return true;
        }

        @Override
        public boolean heights(int world, int cx, int cz, int map, int[] out) {
            var s = Native.scratch();
            int status =
                    SoulBlocks.heights(Ctx.current(), s.world(Api.handle(world)), cx, cz, map, s.items(buffer, 256));
            if (status != SoulCore.STATUS_OK) {
                return false;
            }
            MemorySegment.copy(buffer, JAVA_INT, 0, out, 0, 256);
            return true;
        }
    }
}
