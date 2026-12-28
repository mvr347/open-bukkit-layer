// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;

/**
 * Kept chunk views without a server: the chunk packet from the server's data is the one Mojang's
 * constructor reads from the view, heightmaps follow edits as Mojang's, and block entities nobody
 * asked for keep their data without a copy being made.
 */
final class SelfTestChunkViews {
    private SelfTestChunkViews() {}

    private static final int CX = 0;
    private static final int CZ = 0;

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState CHEST = Blocks.CHEST.defaultBlockState();
    private static final BlockState SIGN = Blocks.OAK_SIGN.defaultBlockState();

    static void run(ShadowLevel level, Host host) {
        host.running = true;
        try {
            packets(level, host);
            shapeField();
            entities(level, host);
            heightmaps(level);
            boxes(level, host);
            rehearsal(level, host);
        } finally {
            host.running = false;
        }
    }

    private static BlockPos at(int x, int y, int z) {
        return new BlockPos(CX * 16 + x, y, CZ * 16 + z);
    }

    /** The encoded packet data of the chunk; the heightmaps in one order (Mojang's map has none). */
    private static byte[] packet(ShadowLevel level) {
        byte[] sent = encoded(level, new ClientboundLevelChunkPacketData(ShadowChunk.of(level, CX, CZ)));
        return encoded(
                level,
                ClientboundLevelChunkPacketData.STREAM_CODEC.decode(
                        new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(sent), level.registryAccess())));
    }

    private static byte[] encoded(ShadowLevel level, ClientboundLevelChunkPacketData data) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        ClientboundLevelChunkPacketData.STREAM_CODEC.encode(buffer, data);
        return ByteBufUtil.getBytes(buffer);
    }

    private static void packets(ShadowLevel level, Host host) {
        byte[] read = packet(level);
        host.packet = read;
        host.next();
        int asked = host.asked;
        check(
                Arrays.equals(packet(level), read) && host.asked == asked + 1,
                "a chunk packet from the server's data is the one read from the view");
        ShadowChunk.of(level, CX, CZ).getBlockEntity(at(5, 70, 5));
        check(
                Arrays.equals(packet(level), read) && host.asked == asked + 1,
                "a view with block entities a plugin holds is read itself");
        host.next();
    }

    /** Paper's {@code BlockStateBase.shapeExceedsCube} (CraftEngine reads it): whether the collision shape leaves the cube. */
    private static void shapeField() {
        try {
            var field = net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase.class.getField(
                    "shapeExceedsCube");
            check(
                    !field.getBoolean(STONE) && field.getBoolean(Blocks.OAK_FENCE.defaultBlockState()),
                    "shapeExceedsCube of a stone and a fence");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void entities(ShadowLevel level, Host host) {
        ShadowChunk view = ShadowChunk.of(level, CX, CZ);
        var chest = (ChestBlockEntity) view.getBlockEntity(at(5, 70, 5));
        check(
                chest.getItem(3).getCount() == 7
                        && chest.getItem(0).isEmpty()
                        && view.getBlockEntity(at(5, 70, 5)) == chest
                        && view.getBlockEntity(at(9, 71, 1)) instanceof SignBlockEntity
                        && view.getBlockEntity(at(9, 71, 2)) == null,
                "a chunk's block entities, each one object with its data");
        view.removeBlockEntity(at(5, 70, 6));
        check(
                view.getBlockEntities().size() == 2
                        && view.getBlockEntities().get(at(5, 70, 6)) == null
                        && !view.getBlockEntities().containsKey(at(5, 70, 6)),
                "a removed block entity is gone from the view");
        host.next();
        check(
                ShadowChunk.of(level, CX, CZ).getBlockEntities().remove(at(5, 70, 6)) instanceof ChestBlockEntity c
                        && c.getItem(3).getCount() == 9
                        && c.getBlockState().is(Blocks.CHEST),
                "the map answers the block entity it removes");
        host.next();
    }

    private static void heightmaps(ShadowLevel level) {
        ShadowChunk view = ShadowChunk.of(level, CX, CZ);
        List<Heightmap.Types> types = List.of(Heightmap.Types.WORLD_SURFACE, Heightmap.Types.MOTION_BLOCKING);
        List<Heightmap> mojang = new ArrayList<>();
        for (Heightmap.Types type : types) {
            Heightmap map = new Heightmap(view, type);
            map.setRawData(view, type, view.getOrCreateHeightmapUnprimed(type).getRawData());
            mojang.add(map);
        }
        Random random = new Random(5);
        BlockState[] states = {
            Blocks.AIR.defaultBlockState(),
            Blocks.AIR.defaultBlockState(),
            Blocks.STONE.defaultBlockState(),
            Blocks.SHORT_GRASS.defaultBlockState(),
            Blocks.WATER.defaultBlockState()
        };
        boolean same = true;
        for (int i = 0; i < 4000; i++) {
            int x = random.nextInt(2);
            int z = random.nextInt(2);
            int y = level.getMinY() + random.nextInt(level.getHeight());
            BlockState state = states[random.nextInt(states.length)];
            view.getSection(view.getSectionIndex(y)).setBlockState(x, y & 15, z, state, false);
            for (int t = 0; t < types.size(); t++) {
                Heightmap ours = view.getOrCreateHeightmapUnprimed(types.get(t));
                same &= ours instanceof ShadowHeightmap
                        && ours.update(x, y, z, state) == mojang.get(t).update(x, y, z, state)
                        && Arrays.equals(ours.getRawData(), mojang.get(t).getRawData());
            }
        }
        check(same, "heightmaps of a view follow edits as Mojang's");
    }

    /** A filled box holds the value and hands over exactly the entries that held another one. */
    private static void boxes(ShadowLevel level, Host host) {
        int[][] boxes = {
            {4, 5, 4, 6, 7, 9}, {0, 0, 0, 15, 15, 15}, {15, 3, 0, 15, 9, 2}, {5, 6, 5, 5, 6, 5}, {3, 4, 9, 7, 6, 8}
        };
        boolean same = true;
        for (int[] b : boxes) {
            for (BlockState state : List.of(AIR, STONE)) {
                EditedContainer<BlockState> section = level.edits().states(CX, 4, CZ);
                BlockState[] expected = new BlockState[EditedContainer.SIZE];
                long[] changes = new long[EditedContainer.SIZE / 64];
                for (int i = 0; i < expected.length; i++) {
                    int x = i & 15;
                    int y = i >> 8;
                    int z = i >> 4 & 15;
                    expected[i] = section.get(x, y, z);
                    boolean inside = b[0] <= x && x <= b[3] && b[1] <= y && y <= b[4] && b[2] <= z && z <= b[5];
                    if (inside && expected[i] != state) {
                        expected[i] = state;
                        changes[i / 64] |= 1L << i % 64;
                    }
                }
                section.fillUnchecked(b[0], b[1], b[2], b[3], b[4], b[5], state);
                for (int i = 0; i < expected.length; i++) {
                    same &= section.get(i & 15, i >> 8, i >> 4 & 15) == expected[i];
                }
                long[] taken = section.takeChanged();
                same &= Arrays.equals(taken == null ? new long[changes.length] : taken, changes);
                host.next();
            }
        }
        check(same, "a filled box of a section and its changes");
    }

    /** The players who have a chunk, and of them those at the border of what they have. */
    static void viewers(FakeHost host, ServerPlayer player) {
        var map = player.level().getChunkSource().chunkMap;
        Set<Long> sent = new HashSet<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                sent.add(Chunk.getChunkKey(x, z));
            }
        }
        host.viewer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> method.getName().equals("getSentChunkKeys") ? sent : null);
        try {
            boolean right = true;
            for (int x = -4; x <= 4; x++) {
                for (int z = -4; z <= 4; z++) {
                    var pos = new ChunkPos(x, z);
                    int ring = Math.max(Math.abs(x), Math.abs(z));
                    right &= map.isChunkTracked(player, x, z) == ring <= 2
                            && map.getPlayers(pos, false).contains(player) == ring <= 2
                            && map.getPlayers(pos, true).contains(player) == (ring == 2);
                }
            }
            sent.remove(Chunk.getChunkKey(1, -1));
            right &= map.getPlayers(new ChunkPos(0, 0), true).contains(player);
            check(right, "the players who have a chunk, all and those at the border of their chunks");
        } finally {
            host.viewer = null;
        }
    }

    private static void rehearsal(ShadowLevel level, Host host) {
        host.next();
        ChunkEdits edits = level.edits();
        long before = host.epoch();
        int asked = host.asked;
        ChunkRehearsal.run(level);
        check(
                host.epoch() == before && host.asked == asked && level.edits() == edits && !edits.pending(),
                "a rehearsed edit asks the server for nothing");
    }

    /** One chunk with two chests and a sign over a stone floor. */
    static final class Host implements ChunkHost {
        volatile boolean running;
        private long epoch;
        private Runnable deferred;
        private final List<Runnable> ends = new ArrayList<>();
        byte[] packet;
        int asked;

        /** Ends the callback and starts the next one. */
        void next() {
            ran();
            ends.forEach(Runnable::run);
            ends.clear();
            epoch++;
        }

        private void ran() {
            Runnable flush = deferred;
            deferred = null;
            if (flush != null) {
                flush.run();
            }
        }

        @Override
        public boolean owned() {
            return running;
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
        public void atEnd(Runnable end) {
            ends.add(end);
        }

        @Override
        public boolean key(String dimension, long[] out) {
            ran();
            out[0] = 1;
            out[1] = epoch;
            return true;
        }

        static BlockState block(int x, int y, int z) {
            if (y < -60) {
                return STONE;
            }
            if (x == 5 && y == 70 && (z == 5 || z == 6)) {
                return CHEST;
            }
            return x == 9 && y == 71 && z == 1 ? SIGN : AIR;
        }

        @Override
        public Blocks blocks(String dimension, int chunkX, int chunkZ, int sectionY) {
            List<Integer> palette = new ArrayList<>();
            short[] indices = new short[EditedContainer.SIZE];
            for (int i = 0; i < indices.length; i++) {
                int id = Block.getId(block(i & 15, sectionY * 16 + (i >> 8), i >> 4 & 15));
                if (!palette.contains(id)) {
                    palette.add(id);
                }
                indices[i] = (short) palette.indexOf(id);
            }
            return new Blocks(palette.stream().mapToInt(i -> i).toArray(), indices);
        }

        @Override
        public String[] biomes(String dimension, int chunkX, int chunkZ, int sectionY) {
            String[] all = new String[EditedContainer.SIZE];
            Arrays.fill(all, "minecraft:plains");
            return all;
        }

        private static CompoundTag entity(String id, int x, int y, int z, int count) {
            CompoundTag tag = new CompoundTag();
            tag.putString("id", id);
            if (count > 0) {
                CompoundTag item = new CompoundTag();
                item.putByte("Slot", (byte) 3);
                item.putString("id", "minecraft:diamond");
                item.putInt("count", count);
                ListTag items = new ListTag();
                items.add(item);
                tag.put("Items", items);
            }
            BlockPos pos = at(x, y, z);
            tag.putInt("x", pos.getX());
            tag.putInt("y", pos.getY());
            tag.putInt("z", pos.getZ());
            return tag;
        }

        @Override
        public byte[] blockEntities(String dimension, int chunkX, int chunkZ) {
            ListTag list = new ListTag();
            list.add(entity("minecraft:chest", 5, 70, 5, 7));
            list.add(entity("minecraft:chest", 5, 70, 6, 9));
            list.add(entity("minecraft:sign", 9, 71, 1, 0));
            CompoundTag root = new CompoundTag();
            root.put("block_entities", list);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                NbtIo.write(root, new DataOutputStream(out));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return out.toByteArray();
        }

        @Override
        public byte[] packetData(String dimension, int chunkX, int chunkZ) {
            if (packet != null) {
                asked++;
            }
            return packet;
        }

        @Override
        public int[] heights(String dimension, int chunkX, int chunkZ, String heightmap) {
            int[] all = new int[256];
            for (int i = 0; i < all.length; i++) {
                int y = 80;
                while (y > -64 && !Heightmap.Types.valueOf(heightmap).isOpaque().test(block(i & 15, y - 1, i >> 4))) {
                    y--;
                }
                all[i] = y;
            }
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
        public void write(String dimension, int chunkX, int chunkZ, List<Section> sections, byte[] blockEntities) {}

        @Override
        public boolean setBlock(String dimension, int x, int y, int z, int state, int flags) {
            return false;
        }

        /** The neighbour updates asked for, in order. */
        final java.util.List<String> updates = new java.util.ArrayList<>();

        @Override
        public void updateNeighbors(String dimension, int x, int y, int z, int source, int skip) {
            updates.add("around " + x + " " + y + " " + z + " " + name(source) + " " + skip);
        }

        @Override
        public void neighborChanged(String dimension, int x, int y, int z, int source, int state, boolean moved) {
            updates.add("at " + x + " " + y + " " + z + " " + name(source) + " " + (state < 0 ? "-" : name(state)) + " "
                    + moved);
        }

        private static String name(int state) {
            return net.minecraft.world.level.block.Block.stateById(state)
                    .getBlock()
                    .getDescriptionId()
                    .replace("block.minecraft.", "");
        }

        @Override
        public void tickLater(
                String dimension,
                int x,
                int y,
                int z,
                boolean fluid,
                long delay,
                java.util.function.BooleanSupplier still) {}
    }
}
