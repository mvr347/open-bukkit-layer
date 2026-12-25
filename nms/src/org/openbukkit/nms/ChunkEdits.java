// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The chunks of a {@link ShadowLevel} as a callback writes them, as on Paper through the palettes
 * of their sections ({@link EditedContainer}) and their block entities: what changed is kept until
 * the callback asks Soulshale for anything of a world again or ends, then goes there a chunk at a
 * time ({@link ChunkHost#defer}). So nothing reads a world without the edits, and a large paste
 * costs a few calls.
 *
 * <p>A view of a chunk ({@link ShadowChunk}) is one object per chunk within a callback. What it
 * read stays valid while the world's read key does; block entities, whose data has no key, only
 * while nothing else ran. On other threads nothing is kept: each write goes to Soulshale at once.
 */
final class ChunkEdits {
    private final ShadowLevel level;
    private final ChunkHost host;

    private final Long2ObjectOpenHashMap<ShadowChunk> views = new Long2ObjectOpenHashMap<>();
    /** The containers with unwritten changes, in the order they were first changed. */
    private List<EditedContainer<?>> changed = new ArrayList<>();

    private Map<BlockPos, BlockEntity> changedEntities = new LinkedHashMap<>();

    /** The read key of what the views hold, confirmed at {@link #confirmed}. */
    private final long[] key = new long[2];

    private long confirmed = -1;
    private int blocks;
    private int entities;
    private boolean ending;

    ChunkEdits(ShadowLevel level, ChunkHost host) {
        this.level = level;
        this.host = host;
    }

    /** The edits of a new level; null on a server without whole sections. */
    static ChunkEdits create(ShadowLevel level) {
        ChunkHost host = Nms.host().chunks();
        return host == null ? null : new ChunkEdits(level, host);
    }

    ChunkHost host() {
        return host;
    }

    /** Whether this thread's views are kept and its edits collected. */
    boolean owned() {
        return host.owned();
    }

    /** The version of the blocks the views read: another one means they changed. */
    int blocks() {
        return blocks;
    }

    /** As {@link #blocks}, of the block entities' data. */
    int entities() {
        return entities;
    }

    /** Whether this level has edits Soulshale does not have yet. */
    boolean pending() {
        return !changed.isEmpty() || !changedEntities.isEmpty();
    }

    // ----- Views

    /** The view of a loaded chunk, one per callback; null when it is not loaded. */
    ShadowChunk view(int x, int z) {
        long at = ChunkPos.pack(x, z);
        ShadowChunk view = views.get(at);
        if (view == null && Nms.host().chunkLoaded(level.dimensionName(), x, z)) {
            view = ShadowChunk.create(level, x, z);
            views.put(at, view);
            if (!ending) {
                ending = true;
                host.atEnd(this::end);
            }
        }
        return view;
    }

    private void end() {
        ending = false;
        views.clear();
        views.trim(16);
    }

    /** Makes {@link #blocks} and {@link #entities} current: new versions when something else ran since. */
    void confirm() {
        if (host.epoch() == confirmed) {
            return;
        }
        long[] now = new long[2];
        boolean known = host.key(level.dimensionName(), now);
        // The question wrote the pending edits first, which confirms what the views hold.
        if (known && host.epoch() == confirmed && Arrays.equals(now, key)) {
            return;
        }
        entities++;
        if (!known || !Arrays.equals(now, key)) {
            blocks++;
        }
        key[0] = now[0];
        key[1] = now[1];
        confirmed = known ? host.epoch() : -1;
    }

    // ----- Reads

    /**
     * What {@code read} reads of loaded chunks. The host counts it as a call that may change
     * something, which would make every read outdate the one before: it changes nothing, so what the
     * views hold stays confirmed.
     */
    private <T> T read(java.util.function.Supplier<T> read) {
        if (!owned()) {
            return read.get();
        }
        confirm();
        boolean known = confirmed == host.epoch();
        T out = read.get();
        if (known) {
            confirmed = host.epoch();
        }
        return out;
    }

    /** A section's blocks as they are now. */
    EditedContainer<BlockState> states(int chunkX, int sectionY, int chunkZ) {
        if (unwritten(chunkX, sectionY, chunkZ, true)) {
            flush();
        }
        ChunkHost.Blocks read = read(() -> host.blocks(level.dimensionName(), chunkX, chunkZ, sectionY));
        if (read == null) {
            throw new IllegalStateException("Chunk " + chunkX + "," + chunkZ + " is not loaded");
        }
        List<BlockState> palette = new ArrayList<>(read.palette().length);
        for (int id : read.palette()) {
            palette.add(Block.BLOCK_STATE_REGISTRY.byIdOrThrow(id));
        }
        return new EditedContainer<>(
                this,
                chunkX,
                sectionY,
                chunkZ,
                true,
                level.palettedContainerFactory().blockStatesStrategy(),
                palette,
                read.indices());
    }

    /** A section's biomes as they are now. */
    EditedContainer<Holder<Biome>> biomes(int chunkX, int sectionY, int chunkZ) {
        if (unwritten(chunkX, sectionY, chunkZ, false)) {
            flush();
        }
        String[] read = read(() -> host.biomes(level.dimensionName(), chunkX, chunkZ, sectionY));
        if (read == null) {
            throw new IllegalStateException("Chunk " + chunkX + "," + chunkZ + " is not loaded");
        }
        var registry = level.registryAccess().lookupOrThrow(Registries.BIOME);
        List<Holder<Biome>> palette = new ArrayList<>();
        Map<String, Integer> slots = new HashMap<>();
        short[] indices = new short[EditedContainer.SIZE];
        String last = null;
        int slot = 0;
        for (int i = 0; i < indices.length; i++) {
            if (read[i] != last) {
                last = read[i];
                slot = slots.computeIfAbsent(last, name -> {
                    palette.add(registry.get(Identifier.parse(name))
                            .map(h -> (Holder<Biome>) h)
                            .orElse(level.palettedContainerFactory().defaultBiome()));
                    return palette.size() - 1;
                });
            }
            indices[i] = (short) slot;
        }
        return new EditedContainer<>(
                this,
                chunkX,
                sectionY,
                chunkZ,
                false,
                level.palettedContainerFactory().biomeStrategy(),
                palette,
                indices);
    }

    private boolean unwritten(int chunkX, int sectionY, int chunkZ, boolean states) {
        if (!owned()) {
            return false;
        }
        for (EditedContainer<?> c : changed) {
            if (c.chunkX == chunkX && c.chunkZ == chunkZ && c.sectionY == sectionY && c.states == states) {
                return true;
            }
        }
        return false;
    }

    /**
     * A chunk's block entities as they were read: their data, and the blocks of the sections that
     * hold many of them.
     */
    record Entities(StoredEntities stored, BlockState[] states, Map<Integer, ChunkHost.Blocks> sections) {}

    /** From this many block entities per section on, their blocks are read a section at a time. */
    private static final int MANY = 64;

    /** A chunk's block entities as they are now. */
    Entities readEntities(int chunkX, int chunkZ) {
        // The blocks are part of the read: an edit after it does not change them.
        return read(() -> {
            StoredEntities stored = new StoredEntities(host.blockEntities(level.dimensionName(), chunkX, chunkZ));
            int[] ys = stored.sections();
            if (stored.size() < MANY * ys.length) {
                BlockState[] states = new BlockState[stored.size()];
                for (int i = 0; i < states.length; i++) {
                    states[i] = level.getBlockState(stored.pos(i));
                }
                return new Entities(stored, states, null);
            }
            Map<Integer, ChunkHost.Blocks> sections = new HashMap<>();
            for (int y : ys) {
                sections.put(y, host.blocks(level.dimensionName(), chunkX, chunkZ, y));
            }
            return new Entities(stored, null, sections);
        });
    }

    /** A copy of one of them. */
    BlockEntity entity(Entities read, int index) {
        BlockPos pos = read.stored().pos(index);
        BlockState state;
        if (read.states() != null) {
            state = read.states()[index];
        } else {
            ChunkHost.Blocks blocks = read.sections().get(pos.getY() >> 4);
            int at = ((pos.getY() & 15) << 4 | pos.getZ() & 15) << 4 | pos.getX() & 15;
            int slot = blocks.indices() == null ? 0 : blocks.indices()[at] & 0xffff;
            state = Block.BLOCK_STATE_REGISTRY.byIdOrThrow(blocks.palette()[slot]);
        }
        return level.readBlockEntity(pos, state, read.stored().tag(index));
    }

    /**
     * The chunk part of a loaded chunk's packet as Soulshale writes it, with the pending edits; null
     * from a server that does not give it.
     */
    byte[] packetData(int chunkX, int chunkZ) {
        flush();
        return read(() -> host.packetData(level.dimensionName(), chunkX, chunkZ));
    }

    // ----- Writes

    /** A container has its first unwritten change. */
    void changed(EditedContainer<?> container) {
        if (!owned()) {
            write(List.of(container), List.of());
            return;
        }
        defer();
        changed.add(container);
    }

    /** A plugin gave a block entity its data: it replaces Soulshale's at the position. */
    void changed(BlockEntity entity) {
        if (!owned()) {
            write(List.of(), List.of(entity));
            return;
        }
        defer();
        changedEntities.put(entity.getBlockPos().immutable(), entity);
        ShadowChunk view = views.get(ChunkPos.pack(entity.getBlockPos()));
        if (view != null && !view.holds(entity)) {
            // The view's copy does not have the data.
            entities++;
        }
    }

    /** A plugin took a block entity away: what it wrote into it goes nowhere. */
    void removed(BlockPos pos) {
        if (owned()) {
            changedEntities.remove(pos);
        }
    }

    /** Whether the block at a position has an unwritten change; its write shows it to the players. */
    boolean unwritten(BlockPos pos) {
        return owned() && unwritten(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4, true);
    }

    private void defer() {
        if (pending()) {
            return;
        }
        boolean current = host.epoch() == confirmed;
        host.defer(this::flush);
        if (current) {
            confirmed = host.epoch();
        }
    }

    /** Writes what is pending; a failure is logged, as it belongs to no call of the plugin. */
    void flush() {
        if (!pending()) {
            return;
        }
        List<EditedContainer<?>> containers = changed;
        Map<BlockPos, BlockEntity> data = changedEntities;
        changed = new ArrayList<>();
        changedEntities = new LinkedHashMap<>();
        confirm();
        write(containers, data.values());
        if (host.key(level.dimensionName(), key)) {
            confirmed = host.epoch();
        } else {
            confirmed = -1;
        }
    }

    private static final class Write {
        final Map<Integer, ChunkHost.Section> sections = new TreeMap<>();
        final ListTag entities = new ListTag();
    }

    private void write(List<EditedContainer<?>> containers, Iterable<BlockEntity> data) {
        Map<Long, Write> chunks = new LinkedHashMap<>();
        for (EditedContainer<?> c : containers) {
            long[] bits = c.takeChanged();
            if (bits == null) {
                continue;
            }
            Write write = chunks.computeIfAbsent(ChunkPos.pack(c.chunkX, c.chunkZ), k -> new Write());
            ChunkHost.Section old = write.sections.get(c.sectionY);
            int[] states = old == null ? null : old.states();
            String[] biomes = old == null ? null : old.biomes();
            if (c.states) {
                states = collectStates(c, bits, states);
            } else {
                biomes = collectBiomes(c, bits, biomes);
            }
            write.sections.put(c.sectionY, new ChunkHost.Section(c.sectionY, states, biomes));
        }
        for (BlockEntity entity : data) {
            if (entity.isRemoved()) {
                continue;
            }
            BlockPos pos = entity.getBlockPos();
            CompoundTag tag = entity.saveWithoutMetadata(level.registryAccess());
            tag.putInt("x", pos.getX());
            tag.putInt("y", pos.getY());
            tag.putInt("z", pos.getZ());
            chunks.computeIfAbsent(ChunkPos.pack(pos), k -> new Write())
                    .entities
                    .add(tag);
        }
        chunks.forEach((at, write) -> {
            int x = ChunkPos.getX(at);
            int z = ChunkPos.getZ(at);
            try {
                host.write(
                        level.dimensionName(), x, z, new ArrayList<>(write.sections.values()), bytes(write.entities));
            } catch (RuntimeException e) {
                java.io.StringWriter trace = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(trace));
                Nms.host()
                        .log(
                                NmsHost.ERROR,
                                "Could not write a plugin's changes of chunk " + x + "," + z + " in "
                                        + level.dimensionName() + ": " + trace);
            }
        });
    }

    private static byte[] bytes(ListTag entities) {
        if (entities.isEmpty()) {
            return null;
        }
        CompoundTag root = new CompoundTag();
        root.put(StoredEntities.LIST, entities);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            NbtIo.write(root, new DataOutputStream(out));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static int[] collectStates(EditedContainer<?> c, long[] bits, int[] into) {
        if (into == null) {
            into = new int[EditedContainer.SIZE];
            Arrays.fill(into, -1);
        }
        Object last = null;
        int id = -1;
        for (int word = 0; word < bits.length; word++) {
            for (long left = bits[word]; left != 0; left &= left - 1) {
                int i = word << 6 | Long.numberOfTrailingZeros(left);
                Object state = c.get(i & 15, i >> 8, i >> 4 & 15);
                if (state != last) {
                    last = state;
                    id = Block.BLOCK_STATE_REGISTRY.getIdOrThrow((BlockState) state);
                }
                into[i] = id;
            }
        }
        return into;
    }

    @SuppressWarnings("unchecked")
    private static String[] collectBiomes(EditedContainer<?> c, long[] bits, String[] into) {
        if (into == null) {
            into = new String[EditedContainer.SIZE];
        }
        Object last = null;
        String name = null;
        for (int word = 0; word < bits.length; word++) {
            for (long left = bits[word]; left != 0; left &= left - 1) {
                int i = word << 6 | Long.numberOfTrailingZeros(left);
                Object biome = c.get(i & 15, i >> 8, i >> 4 & 15);
                if (biome != last) {
                    last = biome;
                    name = ((Holder<Biome>) biome)
                            .unwrapKey()
                            .orElseThrow()
                            .identifier()
                            .toString();
                }
                into[i] = name;
            }
        }
        return into;
    }
}
