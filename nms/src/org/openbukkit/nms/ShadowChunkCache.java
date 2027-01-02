// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * The chunk source of a shadow level: a shell without Mojang's chunk system ({@link
 * ShadowTracking} fills in its chunk map). Its chunk lookups answer with Soulshale's loaded
 * chunks, their blocks read at once ({@link ShadowChunk#withBlocks}), from any thread but a
 * Netty event loop (which never waits for a world): anti-xray plugins (Orebfuscator) read the
 * chunks around a chunk packet and around players from their own threads. In a callback they are the
 * writable views of {@link ChunkEdits}. A changed block goes to the players near it as it is now.
 */
public final class ShadowChunkCache extends ServerChunkCache {
    private ShadowChunkCache() {
        super(null, null, null, null, null, null, 0, 0, false, null);
        throw new AssertionError("allocated, never constructed");
    }

    private ShadowLevel shadow() {
        return (ShadowLevel) Fields.get(this, ServerChunkCache.class, "level");
    }

    private PluginDataStorage dataStorage;

    /** Saved data of plugins' own types in the {@code data} folder of the world's dimension. */
    @Override
    public synchronized SavedDataStorage getDataStorage() {
        if (dataStorage == null) {
            Path folder = Nms.host().dimensionFolder(shadow().dimensionName()).resolve(LevelResource.DATA.id());
            if (folder.toAbsolutePath()
                    .normalize()
                    .equals(Nms.dataDir().toAbsolutePath().normalize())) {
                // one writer for a folder
                return Nms.server().getDataStorage();
            }
            dataStorage = new PluginDataStorage(folder, shadow().registryAccess());
        }
        return dataStorage;
    }

    /** {@link #getDataStorage} when a plugin used it, else null; {@code forget}: the next use reads the files anew. */
    synchronized PluginDataStorage openedDataStorage(boolean forget) {
        PluginDataStorage opened = dataStorage;
        if (forget) {
            dataStorage = null;
        }
        return opened;
    }

    /** Soulshale follows the players itself and sends them their chunks (bot plugins call this for their players). */
    @Override
    public void move(ServerPlayer player) {}

    /** Soulshale's chunk when it is loaded, else (and on a Netty event loop) null. */
    @Override
    public LevelChunk getChunkNow(int x, int z) {
        if (ShadowLevel.networkThread()) {
            return null;
        }
        ShadowLevel level = shadow();
        ChunkEdits edits = level.edits();
        return edits != null && edits.owned() ? edits.view(x, z) : ShadowChunk.withBlocks(level, x, z);
    }

    /** Only loaded chunks: Soulshale loads and generates its chunks itself. */
    @Override
    public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
        return getChunkNow(x, z);
    }

    @Override
    public CompletableFuture<ChunkResult<ChunkAccess>> getChunkFuture(int x, int z, ChunkStatus status, boolean load) {
        if (ShadowLevel.networkThread()) {
            return CompletableFuture.completedFuture(ChunkResult.error("Cannot read a chunk on the network thread"));
        }
        try {
            ChunkAccess chunk = getChunkNow(x, z);
            return CompletableFuture.completedFuture(
                    chunk != null ? ChunkResult.of(chunk) : ChunkResult.error("Chunk not loaded"));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Loads the chunks at once. Mojang's search for a spawn place asks for them, as does a plugin that
     * loads an offline player whose world is gone (OpenInv).
     */
    @Override
    public CompletableFuture<?> addTicketAndLoadWithRadius(TicketType type, ChunkPos pos, int radius) {
        try {
            for (int x = pos.x() - radius; x <= pos.x() + radius; x++) {
                for (int z = pos.z() - radius; z <= pos.z() + radius; z++) {
                    if (!Nms.host().loadChunk(shadow().dimensionName(), x, z)) {
                        throw new IllegalStateException("Cannot load chunk " + x + ", " + z);
                    }
                }
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Also Paper's {@code isChunkLoaded} (the loader adds it as this). */
    @Override
    public boolean hasChunk(int x, int z) {
        return Nms.host().chunkLoaded(shadow().dimensionName(), x, z);
    }

    /** Soulshale's own chunks keep their lists of filled sections. */
    @Override
    public void onSectionEmptinessChanged(int x, int y, int z, boolean empty) {}

    /** Sends the block as it is now to the players who see its chunk. */
    @Override
    public void blockChanged(BlockPos pos) {
        ChunkEdits edits = shadow().edits();
        if (edits != null && edits.unwritten(pos)) {
            // Soulshale shows the players the block it gets.
            return;
        }
        Nms.host().resendBlock(shadow().dimensionName(), pos.getX(), pos.getY(), pos.getZ());
    }
}
