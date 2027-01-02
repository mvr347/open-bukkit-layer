// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;

/**
 * The chunk map of a shadow level: an empty shell without Mojang's chunk system, there only for
 * its entity trackers ({@link ShadowTracking}) and the chunks actually sent to players.
 */
public final class ShadowChunkMap extends ChunkMap {
    private ShadowChunkMap() {
        super(null, null, null, null, null, null, null, null, null, null, 0, false);
        throw new AssertionError("allocated, never constructed");
    }

    /** The keys of the chunks a player's client has of this world: none while the player is in another one. */
    private static Set<Long> sentChunks(ShadowLevel level, ServerPlayer player) {
        if (player.level() != level) {
            return Set.of();
        }
        NmsHost host = Nms.host();
        String dimension = level.dimensionName();
        return host.readWorld(
                dimension,
                () -> host.bukkitEntity(player) instanceof Player viewer
                                && viewer.getWorld() == host.bukkitWorld(dimension)
                        ? viewer.getSentChunkKeys()
                        : Set.of());
    }

    @Override
    public boolean isChunkTracked(ServerPlayer player, int chunkX, int chunkZ) {
        ShadowLevel level = (ShadowLevel) Fields.get(this, ChunkMap.class, "level");
        return sentChunks(level, player).contains(Chunk.getChunkKey(chunkX, chunkZ));
    }

    /**
     * The players whose client has a chunk; {@code borderOnly} leaves out those whose client has
     * the whole square of chunks around it too. Each player's chunks are read once.
     */
    @Override
    public List<ServerPlayer> getPlayers(ChunkPos pos, boolean borderOnly) {
        ShadowLevel level = (ShadowLevel) Fields.get(this, ChunkMap.class, "level");
        Long wanted = Chunk.getChunkKey(pos.x(), pos.z());
        List<Long> square = borderOnly ? square(pos) : List.of();
        List<ServerPlayer> viewers = new ArrayList<>(level.playerList());
        viewers.removeIf(player -> {
            Set<Long> sent = sentChunks(level, player);
            return !sent.contains(wanted) || borderOnly && sent.containsAll(square);
        });
        return viewers;
    }

    /** Whether a player who is no spectator is within 128 blocks of the chunk's middle (monsters may spawn there). */
    @Override
    public boolean anyPlayerCloseEnoughForSpawning(ChunkPos pos) {
        Vec3 middle = new Vec3(pos.getMiddleBlockX(), 0, pos.getMiddleBlockZ());
        return anyPlayer(at -> at.multiply(1, 0, 1).closerThan(middle, 128));
    }

    @Override
    public boolean anyPlayerCloseEnoughTo(BlockPos pos, int maxDistance) {
        Vec3 target = new Vec3(pos);
        return anyPlayer(at -> at.closerThan(target, maxDistance));
    }

    private boolean anyPlayer(Predicate<Vec3> near) {
        ShadowLevel level = (ShadowLevel) Fields.get(this, ChunkMap.class, "level");
        return level.playerList().stream().anyMatch(p -> !p.isSpectator() && near.test(p.position()));
    }

    /** The keys of the three by three chunks with {@code middle} in their middle. */
    private static List<Long> square(ChunkPos middle) {
        return IntStream.range(0, 9)
                .mapToObj(i -> Chunk.getChunkKey(middle.x() + i % 3 - 1, middle.z() + i / 3 - 1))
                .toList();
    }

    /**
     * A chunk's data as Mojang reads it from its region file (map renderers such as Dynmap
     * read chunks this way): Soulshale's chunk in memory as it is now, else as last saved, in
     * Vanilla's chunk format whatever format the world is stored in.
     */
    @Override
    public java.util.concurrent.CompletableFuture<java.util.Optional<net.minecraft.nbt.CompoundTag>> read(
            ChunkPos pos) {
        ShadowLevel level = (ShadowLevel) Fields.get(this, ChunkMap.class, "level");
        return Nms.host().chunkNbt(level.dimensionName(), pos.x(), pos.z()).thenApply(bytes -> {
            if (bytes == null) {
                return java.util.Optional.empty();
            }
            try {
                net.minecraft.nbt.CompoundTag tag = net.minecraft.nbt.NbtIo.read(
                        new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes)));
                if (tag.getBooleanOr("isLightOn", false)) {
                    // Complete light, marked as Paper marks it (BetterView sends only lit chunks).
                    tag.putInt(
                            LIGHT_VERSION, ca.spottedleaf.moonrise.patches.starlight.util.SaveUtil.getLightVersion());
                }
                return java.util.Optional.of(tag);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static final String LIGHT_VERSION = "starlight.light_version";

    /**
     * Mojang's upgrade of chunk data to this version: {@link #read} gives it in this version
     * already. Older data (a plugin's own) goes through the data fixer.
     */
    public net.minecraft.nbt.CompoundTag upgradeChunkTag(net.minecraft.nbt.CompoundTag tag) {
        int version = net.minecraft.nbt.NbtUtils.getDataVersion(tag, -1);
        int current =
                net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version();
        if (version >= current) {
            return tag;
        }
        ShadowLevel level = (ShadowLevel) Fields.get(this, ChunkMap.class, "level");
        net.minecraft.world.level.chunk.storage.SimpleRegionStorage.injectDatafixingContext(
                tag, getChunkDataFixContextTag(level.dimension(), java.util.Optional.empty()));
        net.minecraft.nbt.CompoundTag out = net.minecraft.util.datafix.DataFixTypes.CHUNK.update(
                net.minecraft.util.datafix.DataFixers.getDataFixer(), tag, version, current);
        out.remove("__context");
        net.minecraft.nbt.NbtUtils.addDataVersion(out, current);
        return out;
    }

    /**
     * The chunk holder of a chunk: none, Soulshale keeps no Mojang chunk holders (as Paper's
     * {@code ChunkHolderManager} here); plugins read chunks with {@link #read} then.
     */
    @Override
    public net.minecraft.server.level.ChunkHolder getVisibleChunkIfPresent(long key) {
        return null;
    }
}
