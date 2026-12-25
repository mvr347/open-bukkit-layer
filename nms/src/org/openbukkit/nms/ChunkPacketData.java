// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.levelgen.Heightmap;

/** The fields of Mojang's {@link ClientboundLevelChunkPacketData}, read from the server's own encoding of it. */
record ChunkPacketData(Map<Heightmap.Types, long[]> heightmaps, byte[] sections, List<Object> blockEntities) {
    private static final StreamCodec<ByteBuf, Map<Heightmap.Types, long[]>> HEIGHTMAPS =
            codec(ClientboundLevelChunkPacketData.class, "HEIGHTMAPS_STREAM_CODEC");

    static ChunkPacketData read(byte[] data, RegistryAccess registries) {
        ByteBuf buffer = Unpooled.wrappedBuffer(data);
        Map<Heightmap.Types, long[]> heightmaps = HEIGHTMAPS.decode(buffer);
        byte[] sections = ByteBufCodecs.BYTE_ARRAY.decode(buffer);
        return new ChunkPacketData(heightmaps, sections, new Later(buffer, registries));
    }

    @SuppressWarnings("unchecked")
    private static <B, T> StreamCodec<B, T> codec(Class<?> owner, String name) {
        return (StreamCodec<B, T>) Fields.get(null, owner, name);
    }

    /**
     * The block entities, decoded when the packet is written or somebody looks into it: a chunk
     * may hold thousands, and the tick that made the packet needs none of them.
     */
    private static final class Later extends AbstractList<Object> {
        /** Reads the list Mojang's constructor would make. */
        private static final class Codec {
            static final StreamCodec<RegistryFriendlyByteBuf, List<Object>> LIST = list();

            private static StreamCodec<RegistryFriendlyByteBuf, List<Object>> list() {
                try {
                    Class<?> info = Class.forName(ClientboundLevelChunkPacketData.class.getName() + "$BlockEntityInfo");
                    return ChunkPacketData.<RegistryFriendlyByteBuf, Object>codec(info, "STREAM_CODEC")
                            .apply(ByteBufCodecs.list());
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        private ByteBuf buffer;
        private final RegistryAccess registries;
        private volatile List<Object> all;

        Later(ByteBuf buffer, RegistryAccess registries) {
            this.buffer = buffer;
            this.registries = registries;
        }

        private List<Object> all() {
            List<Object> all = this.all;
            if (all == null) {
                synchronized (this) {
                    all = this.all;
                    if (all == null) {
                        all = Codec.LIST.decode(new RegistryFriendlyByteBuf(buffer, registries));
                        buffer = null;
                        this.all = all;
                    }
                }
            }
            return all;
        }

        @Override
        public Object get(int index) {
            return all().get(index);
        }

        @Override
        public int size() {
            return all().size();
        }

        @Override
        public Object set(int index, Object value) {
            return all().set(index, value);
        }

        @Override
        public void add(int index, Object value) {
            all().add(index, value);
        }

        @Override
        public Object remove(int index) {
            return all().remove(index);
        }
    }
}
