// SPDX-License-Identifier: GPL-3.0-only
package net.minecraft.world.level.levelgen;

/**
 * Compile-time stand-in of Minecraft's {@code BelowZeroRetrogen} (gone since 26.4), which
 * squaremap's {@code ChunkSnapshotEligibility.get} still takes: the adapter passes null.
 */
public final class BelowZeroRetrogen {
    private BelowZeroRetrogen() {}
}
