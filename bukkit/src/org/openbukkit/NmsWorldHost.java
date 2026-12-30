// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import net.minecraft.server.level.FullChunkStatus;
import org.openbukkit.abi.SoulChunks;
import org.openbukkit.nms.ChunkHost;
import org.openbukkit.nms.EntityHost;

/** {@link NmsBridge}'s part for the chunks of a world and the data of its entities. */
abstract class NmsWorldHost extends NmsFakeHost {
    private final ChunkHost chunks = NmsChunks.available() ? new NmsChunks() : null;

    @Override
    public ChunkHost chunks() {
        return chunks;
    }

    private final EntityHost entityData = EntityBytes.available() ? new NmsEntityData() : null;

    @Override
    public EntityHost entityData() {
        return entityData;
    }

    static VWorld world(String dimension) {
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                return (VWorld) w;
            }
        }
        throw new IllegalArgumentException("no world " + dimension);
    }

    @Override
    public boolean chunkLoaded(String dimension, int chunkX, int chunkZ) {
        return readWorld(dimension, () -> world(dimension).isChunkLoaded(chunkX, chunkZ));
    }

    @Override
    public FullChunkStatus chunkStatus(String dimension, int chunkX, int chunkZ) {
        return readWorld(dimension, () -> switch (VChunk.state(world(dimension), chunkX, chunkZ)) {
            case SoulChunks.CHUNK_STATE_FULL -> FullChunkStatus.FULL;
            case SoulChunks.CHUNK_STATE_BLOCK_TICKING -> FullChunkStatus.BLOCK_TICKING;
            case SoulChunks.CHUNK_STATE_ENTITY_TICKING -> FullChunkStatus.ENTITY_TICKING;
            default -> FullChunkStatus.INACCESSIBLE;
        });
    }

    @Override
    public boolean entitiesLoaded(String dimension, int chunkX, int chunkZ) {
        return readWorld(
                dimension, () -> VChunk.create(world(dimension), chunkX, chunkZ).isEntitiesLoaded());
    }

    @Override
    public void resendBlock(String dimension, int x, int y, int z) {
        VWorld w = world(dimension);
        org.bukkit.block.data.BlockData data = w.getBlockAt(x, y, z).getBlockData();
        org.bukkit.Location at = new org.bukkit.Location(w, x, y, z);
        for (org.bukkit.entity.Player p : w.getPlayers()) {
            if (p.isChunkSent(org.bukkit.Chunk.getChunkKey(x >> 4, z >> 4))) {
                p.sendBlockChange(at, data);
            }
        }
    }

    @Override
    public ChunkBlocks chunkBlocks(String dimension, int chunkX, int chunkZ) {
        VWorld w = world(dimension);
        if (!w.isChunkLoaded(chunkX, chunkZ)) {
            return null;
        }
        VChunkSnapshot.Sections s = VChunkSnapshot.sections(w, chunkX, chunkZ, false);
        return new ChunkBlocks(s.palettes(), s.indices());
    }

    @Override
    public int[] blockEntities(String dimension, int chunkX, int chunkZ) {
        VWorld w = world(dimension);
        if (!w.isChunkLoaded(chunkX, chunkZ)) {
            return null;
        }
        org.bukkit.block.BlockState[] states = w.getChunkAt(chunkX, chunkZ).getTileEntities();
        int[] out = new int[states.length * 3];
        for (int i = 0; i < states.length; i++) {
            out[i * 3] = states[i].getX();
            out[i * 3 + 1] = states[i].getY();
            out[i * 3 + 2] = states[i].getZ();
        }
        return out;
    }

    @Override
    public java.util.concurrent.CompletableFuture<byte[]> chunkNbt(String dimension, int x, int z) {
        VWorld w = world(dimension);
        var result = new java.util.concurrent.CompletableFuture<byte[]>();
        Runnable capture = () -> ChunkLoads.read(w, x, z, java.util.function.Function.identity(), result);
        if (Ctx.mine()) capture.run();
        else Layer.server.scheduler.onWorld(w.id, capture);
        return result;
    }

    @Override
    public ProxySetup proxySetup() {
        var config = Layer.server.getServerConfig();
        return ProxySettings.setup(config.isProxyEnabled(), config.isProxyOnlineMode());
    }
}
