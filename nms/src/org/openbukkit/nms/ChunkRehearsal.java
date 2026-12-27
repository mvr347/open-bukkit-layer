// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * A large edit of a chunk that exists only here. On Paper the server's own world generation and
 * chunk loading have run Mojang's chunk code thousands of times before a plugin's first paste;
 * here nothing else runs it, so the first paste would load and interpret all of it within a tick.
 * It runs on any thread: the level is a copy of its own, its chunk lies in memory, and neither
 * Soulshale nor a plugin is asked for anything.
 */
final class ChunkRehearsal {
    /** Enough for the compiler to have seen the loops; ends earlier on a slow machine. */
    private static final int ROUNDS = 12;

    private static final long NANOS = 1_500_000_000L;

    private static final int SECTIONS = 3;

    private ChunkRehearsal() {}

    static void run(ShadowLevel of) {
        Memory host = new Memory(of.getMinSectionY());
        ShadowLevel level = copy(of);
        level.rehearse(host);
        BlockState[] blocks = {
            Blocks.STONE.defaultBlockState(),
            Blocks.OAK_PLANKS.defaultBlockState(),
            Blocks.CHEST.defaultBlockState(),
            Blocks.GLASS.defaultBlockState()
        };
        BlockState air = Blocks.AIR.defaultBlockState();
        long end = System.nanoTime() + NANOS;
        for (int round = 0; round < ROUNDS && System.nanoTime() < end; round++) {
            boolean clear = round % 3 == 2;
            for (int i = 0; i < SECTIONS; i++) {
                // Chests in each section in turn, now and then with items.
                fill(level, host, i, clear ? air : blocks[(round + i) % blocks.length], round % 2 == 0);
            }
            host.next();
            packet(level, host);
        }
    }

    /** The level with every field of its own, so that what a rehearsal changes is not the plugins'. */
    private static ShadowLevel copy(ShadowLevel of) {
        ShadowLevel level = Fields.allocate(ShadowLevel.class);
        for (Class<?> owner = ShadowLevel.class; owner != Object.class; owner = owner.getSuperclass()) {
            for (Field field : owner.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    try {
                        field.setAccessible(true);
                        field.set(level, field.get(of));
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
        Fields.set(level, Level.class, "random", RandomSource.create());
        return level;
    }

    /** One callback of a plugin that sets a whole section, as building plugins do. */
    private static void fill(ShadowLevel level, Memory host, int index, BlockState state, boolean items) {
        ShadowChunk chunk = ShadowChunk.create(level, 0, 0);
        LevelChunkSection section = chunk.getSection(index);
        section.hasOnlyAir();
        Heightmap[] heightmaps = {
            chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE),
            chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR),
            chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING),
            chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES)
        };
        CompoundTag data = items ? items() : null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < EditedContainer.SIZE; i++) {
            int x = i & 15;
            int z = i >> 4 & 15;
            int y = level.getMinY() + index * 16 + (i >> 8);
            BlockState old = section.setBlockState(x, y & 15, z, state, true);
            if (old == state) {
                continue;
            }
            pos.set(x, y, z);
            for (Heightmap heightmap : heightmaps) {
                heightmap.update(x, y, z, state);
            }
            if (old.hasBlockEntity()) {
                chunk.removeBlockEntity(pos);
            }
            if (state.getBlock() instanceof EntityBlock block) {
                BlockEntity entity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
                if (entity == null) {
                    entity = block.newBlockEntity(pos.immutable(), state);
                    chunk.addAndRegisterBlockEntity(entity);
                }
                if (data != null) {
                    entity.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(
                            net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), data));
                }
            }
        }
        host.next();
    }

    private static CompoundTag items() {
        CompoundTag item = new CompoundTag();
        item.putByte("Slot", (byte) 4);
        item.putString("id", "minecraft:stone");
        item.putInt("count", 3);
        ListTag items = new ListTag();
        items.add(item);
        CompoundTag data = new CompoundTag();
        data.put("Items", items);
        return data;
    }

    /** The chunk's packet, read by Mojang's constructor and then from the server's form of it. */
    private static void packet(ShadowLevel level, Memory host) {
        for (int i = 0; i < 2; i++) {
            var buffer = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
            var data = new ClientboundLevelChunkPacketData(ShadowChunk.create(level, 0, 0));
            ClientboundLevelChunkPacketData.STREAM_CODEC.encode(buffer, data);
            host.packet = i == 0 ? io.netty.buffer.ByteBufUtil.getBytes(buffer) : null;
            host.next();
        }
    }

    /** A world of one chunk in memory; each {@link #next} ends a callback. */
    private static final class Memory implements ChunkHost {
        private final int minSection;
        private final Map<Integer, int[]> sections = new TreeMap<>();
        private byte[] entities;
        byte[] packet;
        private long epoch;
        private Runnable deferred;

        Memory(int minSection) {
            this.minSection = minSection;
        }

        void next() {
            flush();
            epoch++;
        }

        private void flush() {
            Runnable flush = deferred;
            deferred = null;
            if (flush != null) {
                flush.run();
            }
        }

        @Override
        public boolean owned() {
            return true;
        }

        @Override
        public long epoch() {
            return epoch;
        }

        @Override
        public void defer(Runnable flush) {
            deferred = flush;
            epoch++;
        }

        @Override
        public void atEnd(Runnable end) {}

        @Override
        public boolean key(String dimension, long[] out) {
            flush();
            out[0] = 1;
            out[1] = epoch;
            return true;
        }

        @Override
        public Blocks blocks(String dimension, int chunkX, int chunkZ, int sectionY) {
            int[] states = sections.get(sectionY);
            List<Integer> palette = new ArrayList<>();
            short[] indices = new short[EditedContainer.SIZE];
            for (int i = 0; states != null && i < indices.length; i++) {
                int slot = palette.indexOf(states[i]);
                if (slot < 0) {
                    slot = palette.size();
                    palette.add(states[i]);
                }
                indices[i] = (short) slot;
            }
            return palette.isEmpty()
                    ? new Blocks(
                            new int[] {Block.getId(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState())},
                            null)
                    : new Blocks(palette.stream().mapToInt(id -> id).toArray(), palette.size() == 1 ? null : indices);
        }

        @Override
        public String[] biomes(String dimension, int chunkX, int chunkZ, int sectionY) {
            String[] all = new String[EditedContainer.SIZE];
            Arrays.fill(all, "minecraft:plains");
            return all;
        }

        @Override
        public byte[] blockEntities(String dimension, int chunkX, int chunkZ) {
            return entities;
        }

        @Override
        public byte[] packetData(String dimension, int chunkX, int chunkZ) {
            return packet;
        }

        @Override
        public int[] heights(String dimension, int chunkX, int chunkZ, String heightmap) {
            int[] all = new int[256];
            Arrays.fill(all, minSection * 16);
            return all;
        }

        @Override
        public byte[][][] light(String dimension, int chunkX, int chunkZ) {
            return null;
        }

        @Override
        public int lightAt(String dimension, int x, int y, int z, boolean sky) {
            return 0;
        }

        @Override
        public void write(String dimension, int chunkX, int chunkZ, List<Section> written, byte[] blockEntities) {
            for (Section section : written) {
                int[] into = sections.computeIfAbsent(section.y(), y -> new int[EditedContainer.SIZE]);
                for (int i = 0; section.states() != null && i < into.length; i++) {
                    into[i] = section.states()[i] < 0 ? into[i] : section.states()[i];
                }
            }
            entities = blockEntities == null ? null : named(blockEntities);
        }

        /** The written block entities with their type, which a server knows from their blocks. */
        private static byte[] named(byte[] written) {
            try {
                CompoundTag root = NbtIo.read(new DataInputStream(new ByteArrayInputStream(written)));
                for (Tag entity : root.getListOrEmpty(StoredEntities.LIST)) {
                    ((CompoundTag) entity).putString("id", "minecraft:chest");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                NbtIo.write(root, new DataOutputStream(out));
                return out.toByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public boolean setBlock(String dimension, int x, int y, int z, int state, int flags) {
            return false;
        }

        @Override
        public void updateNeighbors(String dimension, int x, int y, int z, int source, int skip) {}

        @Override
        public void neighborChanged(String dimension, int x, int y, int z, int source, int state, boolean moved) {}

        @Override
        public void tickLater(
                String dimension, int x, int y, int z, boolean fluid, long delay, BooleanSupplier still) {}
    }
}
