// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * {@code LevelChunk.blockEntities} of a kept chunk view: copies of Soulshale's block entities. Their
 * data is read when the first one is asked for and again once something else ran ({@link
 * ChunkEdits#entities}); each copy is made of it when somebody asks for that one, as a plugin that
 * replaces thousands of chests needs none of them.
 */
public final class ShadowBlockEntities extends AbstractMap<BlockPos, BlockEntity> {
    private final ChunkEdits edits;
    private final int chunkX;
    private final int chunkZ;
    /** By position a {@link BlockEntity}, or as an {@link Integer} the index in {@link #data} of one nobody asked for. */
    private Map<BlockPos, Object> read;

    private ChunkEdits.Entities data;
    private int version;
    /** The caller of {@link #put} or {@link #remove} drops what they answer. */
    private boolean quiet;

    ShadowBlockEntities(ChunkEdits edits, int chunkX, int chunkZ) {
        this.edits = edits;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    private Map<BlockPos, Object> current() {
        if (!edits.owned()) {
            return read == null ? Map.of() : read;
        }
        edits.confirm();
        if (read == null || version != edits.entities()) {
            data = edits.readEntities(chunkX, chunkZ);
            int size = data.stored().size();
            var all = new Object2ObjectOpenHashMap<BlockPos, Object>(size);
            for (int i = 0; i < size; i++) {
                all.put(data.stored().pos(i), (Integer) i);
            }
            read = all;
            version = edits.entities();
        }
        return read;
    }

    /** Whether {@code entity} itself is what the map holds, without reading anything. */
    boolean holds(BlockEntity entity) {
        return read != null && version == edits.entities() && read.get(entity.getBlockPos()) == entity;
    }

    /** Whether nobody has a copy of this map's block entities, so that Soulshale's are what a plugin sees. */
    boolean untouched() {
        if (!edits.owned()) {
            return false;
        }
        edits.confirm();
        if (read == null || version != edits.entities()) {
            return true;
        }
        for (Object value : read.values()) {
            if (!(value instanceof Integer)) {
                return false;
            }
        }
        return read.size() == data.stored().size();
    }

    /**
     * Runs {@code change} of the chunk, which puts or removes without a use for the block entity that
     * was there: one nobody asked for is not made for it.
     */
    void quietly(Runnable change) {
        quiet = true;
        try {
            change.run();
        } finally {
            quiet = false;
        }
    }

    /** The block entity of a value of {@link #read}. */
    private BlockEntity made(Object value) {
        return value instanceof Integer index ? edits.entity(data, index) : (BlockEntity) value;
    }

    /** As {@link #made}, of a value that just left the map. */
    private BlockEntity left(Object value) {
        return quiet && value instanceof Integer ? null : made(value);
    }

    @Override
    public BlockEntity get(Object pos) {
        Map<BlockPos, Object> all = current();
        Object value = all.get(pos);
        if (value instanceof Integer) {
            BlockEntity entity = made(value);
            all.put(entity.getBlockPos(), entity);
            return entity;
        }
        return (BlockEntity) value;
    }

    @Override
    public boolean containsKey(Object pos) {
        return current().containsKey(pos);
    }

    @Override
    public int size() {
        return current().size();
    }

    @Override
    public BlockEntity put(BlockPos pos, BlockEntity entity) {
        return left(current().put(pos, entity));
    }

    @Override
    public BlockEntity remove(Object pos) {
        return left(current().remove(pos));
    }

    @Override
    public void clear() {
        current().clear();
    }

    @Override
    public Set<BlockPos> keySet() {
        return current().keySet();
    }

    @SuppressWarnings("unchecked")
    @Override
    public Set<Entry<BlockPos, BlockEntity>> entrySet() {
        Map<BlockPos, Object> all = current();
        all.replaceAll((pos, value) -> made(value));
        return ((Map<BlockPos, BlockEntity>) (Map<?, ?>) all).entrySet();
    }
}
