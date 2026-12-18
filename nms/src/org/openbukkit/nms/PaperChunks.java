// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.ticks.LevelChunkTicks;

/**
 * Paper's chunk members that plugins writing chunk packets themselves use (BetterView,
 * FartherViewDistance): a chunk's light as Starlight keeps it, its biome setter, the full chunk
 * of a holder, and chunks loaded for them ({@code PlatformHooks.scheduleChunkLoad}). A chunk
 * they get this way is a copy of Soulshale's, made from its chunk data: what they change in it
 * stays in the copy (they only encode it for a client).
 */
public final class PaperChunks {
    private PaperChunks() {}

    private static final VarHandle BLOCK_NIBBLES;
    private static final VarHandle SKY_NIBBLES;

    static {
        try {
            var lookup = MethodHandles.publicLookup();
            BLOCK_NIBBLES = lookup.findVarHandle(ChunkAccess.class, "starlight$blockNibbles", SWMRNibbleArray[].class);
            SKY_NIBBLES = lookup.findVarHandle(ChunkAccess.class, "starlight$skyNibbles", SWMRNibbleArray[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** How long a thread that may wait waits for the light of a loaded chunk. */
    private static final long LIGHT_WAIT_SECONDS = 5;

    /**
     * {@code ChunkAccess.starlight$getBlockNibbles()} / {@code getSkyNibbles()}: one entry per
     * light section (one below and above the block sections). A chunk made from chunk data has
     * that data's light; Soulshale's loaded chunk ({@link ShadowChunk}) its light as it is now;
     * any other chunk (a plugin's {@code EmptyLevelChunk}) none.
     */
    static SWMRNibbleArray[] nibbles(ChunkAccess chunk, boolean sky) {
        VarHandle field = sky ? SKY_NIBBLES : BLOCK_NIBBLES;
        SWMRNibbleArray[] nibbles = (SWMRNibbleArray[]) field.getAcquire(chunk);
        if (nibbles == null) {
            SWMRNibbleArray[][] light = chunk instanceof ShadowChunk shadow ? loadedLight(shadow) : null;
            if (light == null) {
                light = new SWMRNibbleArray[][] {empty(chunk), empty(chunk)};
            }
            BLOCK_NIBBLES.compareAndSet(chunk, null, light[0]);
            SKY_NIBBLES.compareAndSet(chunk, null, light[1]);
            nibbles = (SWMRNibbleArray[]) field.getAcquire(chunk);
        }
        return nibbles;
    }

    private static SWMRNibbleArray[] empty(net.minecraft.world.level.LevelHeightAccessor level) {
        SWMRNibbleArray[] out = new SWMRNibbleArray[WorldUtil.getTotalLightSections(level)];
        for (int i = 0; i < out.length; i++) {
            out[i] = new SWMRNibbleArray();
        }
        return out;
    }

    /**
     * The light of Soulshale's loaded chunk, {@code {block, sky}}; null when it cannot be read from
     * this thread now (a network loop, a world thread whose capture has to wait for another tick).
     */
    private static SWMRNibbleArray[][] loadedLight(ShadowChunk chunk) {
        if (!(chunk.getLevel() instanceof ShadowLevel level) || ShadowLevel.networkThread()) {
            return null;
        }
        ChunkPos pos = chunk.getPos();
        CompletableFuture<byte[]> nbt = Nms.host().chunkNbt(level.dimensionName(), pos.x(), pos.z());
        try {
            byte[] bytes =
                    nbt.isDone() || !Nms.host().isServerThread() ? nbt.get(LIGHT_WAIT_SECONDS, TimeUnit.SECONDS) : null;
            SerializableChunkData data = bytes == null ? null : parse(level, read(bytes));
            return data == null ? null : light(level, data);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static CompoundTag read(byte[] bytes) {
        try {
            return net.minecraft.nbt.NbtIo.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes)));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static SerializableChunkData parse(ServerLevel level, CompoundTag tag) {
        return SerializableChunkData.parse(level, level.palettedContainerFactory(), tag);
    }

    /** The light of chunk data, {@code {block, sky}}, by light section. */
    private static SWMRNibbleArray[][] light(ServerLevel level, SerializableChunkData data) {
        SWMRNibbleArray[] block = empty(level);
        SWMRNibbleArray[] sky = empty(level);
        int min = WorldUtil.getMinLightSection(level);
        for (SerializableChunkData.SectionData section : data.sectionData()) {
            int i = section.y() - min;
            if (i >= 0 && i < block.length) {
                block[i] = nibble(section.blockLight());
                sky[i] = nibble(section.skyLight());
            }
        }
        return new SWMRNibbleArray[][] {block, sky};
    }

    private static SWMRNibbleArray nibble(DataLayer layer) {
        return layer == null
                ? new SWMRNibbleArray()
                : new SWMRNibbleArray(layer.getData().clone());
    }

    /**
     * A copy of a chunk from its chunk data (as {@code ChunkMap.read} gives it): its sections,
     * heightmaps and light; no block entities, entities or ticks. Null for data of a chunk that
     * is not full.
     */
    static LevelChunk copy(ServerLevel level, CompoundTag tag) {
        SerializableChunkData data = parse(level, tag);
        if (data == null || !data.chunkStatus().isOrAfter(ChunkStatus.FULL)) {
            return null;
        }
        LevelChunkSection[] sections = new LevelChunkSection[level.getSectionsCount()];
        for (SerializableChunkData.SectionData section : data.sectionData()) {
            int i = level.getSectionIndexFromSectionY(section.y());
            if (section.chunkSection() != null && i >= 0 && i < sections.length) {
                sections[i] = section.chunkSection();
            }
        }
        LevelChunk chunk = new LevelChunk(
                level,
                data.chunkPos(),
                data.upgradeData(),
                new LevelChunkTicks<>(),
                new LevelChunkTicks<>(),
                data.inhabitedTime(),
                sections,
                null,
                null);
        data.heightmaps().forEach(chunk::setHeightmap);
        chunk.setLightCorrect(data.lightCorrect());
        SWMRNibbleArray[][] light = light(level, data);
        BLOCK_NIBBLES.setRelease(chunk, light[0]);
        SKY_NIBBLES.setRelease(chunk, light[1]);
        return chunk;
    }

    /**
     * Paper's {@code PlatformHooks.scheduleChunkLoad}: the chunk loaded (generated when {@code gen})
     * by Soulshale, then {@code onComplete} on the server thread with a copy of it ({@link #copy});
     * null when it does not exist and is not generated.
     */
    public static void load(ServerLevel level, int x, int z, boolean gen, Consumer<ChunkAccess> onComplete) {
        org.bukkit.World world = (org.bukkit.World) Nms.host().bukkitWorld(((ShadowLevel) level).dimensionName());
        world.getChunkAtAsync(x, z, gen)
                .thenCompose(c -> c == null
                        ? CompletableFuture.completedFuture(java.util.Optional.<CompoundTag>empty())
                        : level.getChunkSource().chunkMap.read(new ChunkPos(x, z)))
                .handle((tag, error) -> error == null && tag.isPresent() ? copy(level, tag.get()) : null)
                .thenAccept(chunk -> Nms.host().runOnServer(() -> onComplete.accept(chunk)));
    }

    /**
     * {@code ChunkAccess.setNoiseBiome}: the biome of a 4x4x4 cell. Soulshale's loaded chunk
     * changes through its world; a plugin's chunk (a copy) in memory.
     */
    @SuppressWarnings("unchecked")
    static void setNoiseBiome(ChunkAccess chunk, int quartX, int quartY, int quartZ, Holder<Biome> biome) {
        int minY = QuartPos.fromBlock(chunk.getMinY());
        int y = Mth.clamp(quartY, minY, minY + QuartPos.fromBlock(chunk.getHeight()) - 1);
        if (chunk instanceof ShadowChunk shadow && shadow.getLevel() instanceof ShadowLevel level) {
            org.bukkit.block.Biome bukkit = org.bukkit.Registry.BIOME.getOrThrow(org.bukkit.NamespacedKey.fromString(
                    biome.unwrapKey().orElseThrow().identifier().toString()));
            ChunkPos pos = chunk.getPos();
            ((org.bukkit.World) Nms.host().bukkitWorld(level.dimensionName()))
                    .setBiome(
                            pos.getMinBlockX() + QuartPos.toBlock(quartX & 3),
                            QuartPos.toBlock(y),
                            pos.getMinBlockZ() + QuartPos.toBlock(quartZ & 3),
                            bukkit);
            return;
        }
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(QuartPos.toBlock(y)));
        PalettedContainerRO<Holder<Biome>> biomes = section.getBiomes();
        PalettedContainer<Holder<Biome>> writable =
                biomes instanceof PalettedContainer<Holder<Biome>> own ? own : biomes.recreate();
        writable.getAndSetUnchecked(quartX & 3, y & 3, quartZ & 3, biome);
        if (writable != biomes) {
            Fields.set(section, LevelChunkSection.class, "biomes", writable);
        }
    }

    /** {@code ChunkHolder.getFullChunkNow()}: the holder's chunk once it is full, else null. */
    static LevelChunk fullChunkNow(net.minecraft.server.level.ChunkHolder holder) {
        return holder.getChunkIfPresent(ChunkStatus.FULL) instanceof LevelChunk chunk ? chunk : null;
    }

    /** Paper's {@code PalettedContainerFactory.biomeContainerRWCodec()}: biome palettes read writable. */
    static com.mojang.serialization.Codec<PalettedContainer<Holder<Biome>>> biomeContainerRWCodec(
            PalettedContainerFactory factory) {
        return PalettedContainer.codecRW(
                Nms.registries().lookupOrThrow(Registries.BIOME).holderByNameCodec(),
                factory.biomeStrategy(),
                factory.defaultBiome());
    }
}
