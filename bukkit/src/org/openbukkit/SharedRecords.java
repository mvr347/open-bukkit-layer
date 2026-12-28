// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * A player's statistics and advancements for threads that do not hold its world. Each read of theirs
 * stops the world's tick for a handover, and a plugin that keeps a player's data somewhere else reads
 * thousands of them one after another, for every player at once in the save of a world. After {@link
 * #SINGLE} reads in a row one copy of all of them ({@link PlayerRecords#take}) answers the next ones
 * for the length of a tick, unless they change meanwhile in a way a plugin knows of.
 */
final class SharedRecords {
    /** The reads in a row that ask the world itself: a plugin that wants a few values gets them so. */
    static final int SINGLE = 8;

    /** How long a copy answers: a tick, in nanoseconds. */
    static final long KEPT = 50_000_000;

    /** Reads further apart than this are none in a row. A single one can wait for a slow tick. */
    private static final long IN_A_ROW = 1_000_000_000;

    /** The changes a command may have made to any player. */
    private static final AtomicInteger ALL = new AtomicInteger();

    private final AtomicInteger own = new AtomicInteger();
    private int reads;
    private long lastRead;
    private PlayerRecords copy;
    private long taken;
    private long version;

    /** A plugin changed a value of the player, or is told of a change: the next read sees it. */
    void changed() {
        own.incrementAndGet();
    }

    /** A plugin ran a command, which can change every player's. */
    static void allChanged() {
        ALL.incrementAndGet();
    }

    private long version() {
        return (long) ALL.get() << 32 | own.get() & 0xffff_ffffL;
    }

    /**
     * What a read of this thread, which does not hold the world, takes its answer from; null when it
     * asks the world itself, also when {@code take} gets no copy: that read then says why.
     */
    PlayerRecords read(Supplier<PlayerRecords> take, LongSupplier clock) {
        long now = clock.getAsLong();
        // Before the copy is taken: a change made while it is taken makes it an old one.
        long version = version();
        synchronized (this) {
            reads = reads > 0 && now - lastRead > IN_A_ROW ? 1 : Math.min(reads + 1, SINGLE + 1);
            lastRead = now;
            if (reads <= SINGLE) {
                copy = null;
                return null;
            }
            if (copy != null && this.version == version && now - taken < KEPT) {
                return copy;
            }
            copy = null;
        }
        // Without the lock: it waits for the world, whose thread may wait for a plugin that reads here.
        PlayerRecords fresh = take.get();
        synchronized (this) {
            copy = fresh;
            this.version = version;
            // From its end: the wait for a slow world is not the copy's age.
            taken = clock.getAsLong();
        }
        return fresh;
    }
}
