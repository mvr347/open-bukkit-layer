// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.jvm.Native;

/**
 * #844: the section cache of block reads against a test world. A section is read once and its
 * blocks come from the cache while no host call ran; after one the world's read key is asked
 * again and a new key drops everything. Other worlds, chunks that are not loaded and positions
 * outside the build height go to the server; fills that do not pay send reads to the server
 * for a while.
 */
final class SelfTest844 {
    private SelfTest844() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /** A world whose state at a position is a function of the position and a generation. */
    private static final class World implements BlockCache.Source {
        long epoch = 7;
        int generation;
        int keys;
        int sections;
        int maps;
        boolean loaded = true;

        int at(int x, int y, int z) {
            return (x * 31 + y * 17 + z * 7 + generation) & 0x7FFF;
        }

        @Override
        public boolean key(int world, long[] out) {
            keys++;
            out[0] = world == 1 ? 100 : 200;
            out[1] = epoch;
            return true;
        }

        @Override
        public boolean section(int world, int sx, int sy, int sz, short[] out) {
            sections++;
            Native.epoch += 2; // a host call
            if (!loaded) {
                return false;
            }
            for (int i = 0; i < 4096; i++) {
                out[i] = (short) at((sx << 4) | (i & 15), (sy << 4) | (i >> 8), (sz << 4) | ((i >> 4) & 15));
            }
            return true;
        }

        @Override
        public boolean heights(int world, int cx, int cz, int map, int[] out) {
            maps++;
            Native.epoch += 2; // a host call
            if (!loaded) {
                return false;
            }
            for (int i = 0; i < 256; i++) {
                out[i] = at((cx << 4) | (i & 15), map, (cz << 4) | (i >> 4));
            }
            return true;
        }
    }

    static void run() throws InterruptedException {
        long saved = Native.epoch;
        try {
            World w = new World();
            BlockCache cache = new BlockCache(w);
            boolean all = true;
            for (int y = 0; y < 16; y++) {
                for (int z = 16; z < 32; z++) {
                    for (int x = -16; x < 0; x++) {
                        all &= cache.read(1, x, y, z, -64, 320) == w.at(x, y, z);
                    }
                }
            }
            check(all && w.sections == 1, "a section is read once and its blocks come from the cache: " + w.sections);
            int keys = w.keys;
            check(
                    cache.read(1, -3, 4, 20, -64, 320) == w.at(-3, 4, 20) && w.keys == keys,
                    "without a host call the key is not asked again");
            Native.epoch++;
            check(
                    cache.read(1, -3, 4, 20, -64, 320) == w.at(-3, 4, 20) && w.keys == keys + 1 && w.sections == 1,
                    "after a host call the same key keeps the cache");
            w.generation++;
            w.epoch++;
            Native.epoch++;
            int changed = 0;
            for (int i = 0; i < 64; i++) {
                int s = cache.read(1, -3, 4, 20, -64, 320);
                check(s == -1 || s == w.at(-3, 4, 20), "a changed world is never read from the old cache: " + s);
                changed += s == -1 ? 1 : 0;
            }
            check(
                    changed == 16 && w.sections == 2,
                    "a new key drops the cache; it fills again after a few reads: " + changed + " " + w.sections);
            check(
                    cache.read(1, 0, 400, 0, -64, 320) == -1 && cache.read(1, 0, -65, 0, -64, 320) == -1,
                    "outside the build height the server answers");
            int sections = w.sections;
            check(cache.read(2, -3, 4, 20, -64, 320) == -1, "another world drops the cache");
            for (int i = 0; i < 16; i++) {
                cache.read(2, -3, 4, 20, -64, 320);
            }
            check(
                    cache.read(2, -3, 4, 20, -64, 320) == w.at(-3, 4, 20) && w.sections == sections + 1,
                    "the other world's section is read");
            w.loaded = false;
            check(cache.read(2, 500, 4, 20, -64, 320) == -1, "a chunk that is not loaded goes to the server");
            w.loaded = true;
            // Scattered reads: one read per section does not pay for the fills.
            BlockCache scattered = new BlockCache(w);
            int direct = 0;
            for (int i = 0; i < 64; i++) {
                direct += scattered.read(1, i * 16, 0, 0, -64, 320) == -1 ? 1 : 0;
            }
            check(direct == 64 - 16, "after 16 fills that did not pay, reads go to the server: " + direct);
            // Heightmaps: a chunk's map is read once while the key stays; a new key reads it again.
            BlockCache maps = new BlockCache(w);
            boolean same = true;
            for (int i = 0; i < 512; i++) {
                same &= maps.height(1, -16 + (i & 15), 16 + ((i >> 4) & 15), i >> 8)
                        == w.at(-16 + (i & 15), i >> 8, 16 + ((i >> 4) & 15));
            }
            check(same && w.maps == 2, "two maps of a chunk are read once each: " + w.maps);
            w.generation++;
            w.epoch++;
            Native.epoch++;
            check(maps.height(1, -3, 20, 0) == w.at(-3, 0, 20) && w.maps == 3, "a new key reads the map again");
            w.loaded = false;
            check(maps.height(1, 500, 20, 0) == Integer.MIN_VALUE, "a chunk that is not loaded goes to the server");
            w.loaded = true;
            handedOver(w);
            identityOnlyReads();
        } finally {
            Native.epoch = saved;
        }
    }

    /**
     * #1842: the section read last is read again without asking whose callback runs. A thread
     * that gave the callback up (and another that ran one meanwhile, writing blocks) never reads
     * it from the cache again: every change of the callback's owner advances the epoch.
     */
    private static void handedOver(World w) throws InterruptedException {
        java.lang.foreign.MemorySegment before = Ctx.callback();
        java.lang.foreign.MemorySegment ctx = java.lang.foreign.MemorySegment.ofAddress(8);
        try {
            Ctx.set(ctx);
            BlockCache cache = new BlockCache(w);
            for (int i = 0; i < 32; i++) {
                cache.read(1, -3, 4, 20, -64, 320);
            }
            check(cache.again(1, -2, 4, 20) == w.at(-2, 4, 20), "the owner reads its last section again");
            Ctx.set(java.lang.foreign.MemorySegment.NULL);
            check(cache.again(1, -2, 4, 20) == -1, "after giving the callback up the section is not read again");
            Ctx.set(ctx);
            cache.read(1, -3, 4, 20, -64, 320);
            check(cache.again(1, -2, 4, 20) == w.at(-2, 4, 20), "confirmed again by the new owner");
            Ctx.set(java.lang.foreign.MemorySegment.NULL);
            Thread other = new Thread(() -> {
                Ctx.set(ctx);
                w.generation++;
                w.epoch++;
                Native.epoch += 2; // a write of the other thread's callback
                Ctx.set(java.lang.foreign.MemorySegment.NULL);
            });
            other.start();
            other.join();
            check(
                    cache.again(1, -2, 4, 20) == -1,
                    "a thread that handed the callback over never reads what another owner changed");
        } finally {
            Ctx.set(before);
        }
    }

    /**
     * Asking whether a container's block entity is still the same one, as every slot of a chest a
     * plugin opened does, keeps the read epoch: the slots read before stay valid.
     */
    private static void identityOnlyReads() {
        java.lang.foreign.MemorySegment before = Ctx.callback();
        try {
            Ctx.set(java.lang.foreign.MemorySegment.ofAddress(8));
            long epoch = Native.epoch;
            try {
                VMenuTarget.original(new VirtualStorage.Block(0, 1, 2, 3, 4));
            } catch (UnsupportedOperationException e) {
                // the self test runs without a server
            }
            check(Native.epoch == epoch, "the identity of a block entity is read without a new epoch");
        } finally {
            Ctx.set(before);
        }
    }
}
