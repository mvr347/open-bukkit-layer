// SPDX-License-Identifier: GPL-3.0-only
package xyz.jpenilla.squaremap.paper.chunksnapshot;

import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.BelowZeroRetrogen;
import org.bukkit.Server;
import org.bukkit.plugin.java.JavaPlugin;
import xyz.jpenilla.squaremap.common.chunksnapshot.ChunkSnapshot;
import xyz.jpenilla.squaremap.common.chunksnapshot.ChunkSnapshotEligibility;
import xyz.jpenilla.squaremap.common.chunksnapshot.ChunkSnapshotFactory;
import xyz.jpenilla.squaremap.common.chunksnapshot.ChunkSnapshotProvider;
import xyz.jpenilla.squaremap.common.chunksnapshot.SectionDecoder;

/**
 * Soulshale's replacement of squaremap's snapshot provider for Paper, which reads chunks through
 * Paper's own chunk system: here a chunk's data comes through Mojang's {@code ChunkMap.read},
 * which NMS mode answers with Soulshale's chunk (in memory as it is now, else as saved) in
 * Vanilla's chunk format. Same name and constructor as squaremap's, which it takes the place of.
 */
record PaperChunkSnapshotProvider(ServerLevel level, Server server, JavaPlugin plugin, SectionDecoder sectionDecoder)
        implements ChunkSnapshotProvider {
    @Override
    public CompletableFuture<ChunkSnapshot> asyncSnapshot(int x, int z) {
        LevelHeightAccessor height = LevelHeightAccessor.create(level.getMinY(), level.getHeight());
        var type = level.dimensionType();
        return level.getChunkSource().chunkMap.read(new ChunkPos(x, z)).thenApply(data -> {
            if (data.isEmpty()) {
                return null;
            }
            CompoundTag tag = data.get();
            ChunkStatus status = tag.read("Status", ChunkStatus.CODEC).orElse(ChunkStatus.EMPTY);
            BelowZeroRetrogen retrogen =
                    tag.read("below_zero_retrogen", BelowZeroRetrogen.CODEC).orElse(null);
            if (ChunkSnapshotEligibility.get(status, retrogen) != ChunkSnapshotEligibility.ELIGIBLE) {
                return null;
            }
            return ChunkSnapshotFactory.snapshotFromChunkData(height, type, sectionDecoder, tag);
        });
    }
}
