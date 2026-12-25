// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

/** When the edits a plugin makes on Mojang's objects go to Soulshale: together, before anything reads the world. */
public interface EditHost {
    /** Whether this thread runs the current callback: only it keeps views and pending edits. */
    boolean owned();

    /**
     * Counts what may change a world: while it stays the same nothing did since (on the thread
     * that runs the callback).
     */
    long epoch();

    /**
     * Runs {@code flush} once before the next host call that may read or change a world, at the
     * latest when the callback ends; advances {@link #epoch}.
     */
    void defer(Runnable flush);

    /** Runs {@code end} once when the outermost callback of this thread ends. */
    void atEnd(Runnable end);
}
