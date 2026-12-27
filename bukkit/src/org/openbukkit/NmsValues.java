// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.openbukkit.nms.Nms;

/** The part of {@link MojangValues} that names Mojang's classes. */
final class NmsValues {
    private NmsValues() {}

    static boolean ready() {
        return Nms.registries() != null;
    }

    static MojangValues.Kind kind(Object value) {
        return switch (value) {
            case Component c -> MojangValues.Kind.COMPONENT;
            case BlockState s -> MojangValues.Kind.BLOCK_STATE;
            case GameProfile p -> MojangValues.Kind.PROFILE;
            case Property p -> MojangValues.Kind.PROPERTY;
            case EntityDataSerializer<?> s -> MojangValues.Kind.SERIALIZER;
            case EntityDataAccessor<?> a -> MojangValues.Kind.ACCESSOR;
            case SynchedEntityData.DataValue<?> v -> MojangValues.Kind.DATA_VALUE;
            default -> null;
        };
    }

    static Class<?> type(MojangValues.Kind kind) {
        return switch (kind) {
            case COMPONENT -> Component.class;
            case BLOCK_STATE -> BlockState.class;
            case PROFILE -> GameProfile.class;
            case PROPERTY -> Property.class;
            case SERIALIZER -> EntityDataSerializer.class;
            case ACCESSOR -> EntityDataAccessor.class;
            case DATA_VALUE -> SynchedEntityData.DataValue.class;
        };
    }

    /** Null for bytes that do not decode. */
    private static <T> T read(byte[] wire, Function<RegistryFriendlyByteBuf, T> codec) {
        try {
            return codec.apply(new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(wire), Nms.registries()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static byte[] write(Consumer<RegistryFriendlyByteBuf> codec) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Nms.registries());
        codec.accept(buf);
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }

    static Object component(byte[] nbt) {
        return read(nbt, ComponentSerialization.TRUSTED_STREAM_CODEC::decode);
    }

    static byte[] componentNbt(Object component) {
        return write(buf -> ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, (Component) component));
    }

    static Object blockState(int id) {
        return NmsBridge.blockState(id);
    }

    static int blockStateId(Object state) {
        return Block.getId((BlockState) state);
    }

    static Object profile(MojangValues.Profile profile) {
        ImmutableMultimap.Builder<String, Property> properties = ImmutableMultimap.builder();
        for (MojangValues.Property p : profile.properties()) {
            properties.put(p.name(), property(p));
        }
        return new GameProfile(profile.id(), profile.name(), new PropertyMap(properties.build()));
    }

    static MojangValues.Profile readProfile(Object profile) {
        GameProfile p = (GameProfile) profile;
        List<MojangValues.Property> properties = new ArrayList<>();
        p.properties().values().forEach(v -> properties.add(readProperty(v)));
        return new MojangValues.Profile(p.id(), p.name(), properties);
    }

    static Property property(MojangValues.Property property) {
        return new Property(property.name(), property.value(), property.signature());
    }

    static MojangValues.Property readProperty(Object property) {
        Property p = (Property) property;
        return new MojangValues.Property(p.name(), p.value(), p.signature());
    }

    static Object serializer(int id) {
        return EntityDataSerializers.getSerializer(id);
    }

    static int serializerId(Object serializer) {
        return EntityDataSerializers.getSerializedId((EntityDataSerializer<?>) serializer);
    }

    static Object accessor(int index, int serializer) {
        EntityDataSerializer<?> s = EntityDataSerializers.getSerializer(serializer);
        return s == null ? null : new EntityDataAccessor<>(index, s);
    }

    static int[] readAccessor(Object accessor) {
        EntityDataAccessor<?> a = (EntityDataAccessor<?>) accessor;
        return new int[] {a.id(), serializerId(a.serializer())};
    }

    static Object dataValue(byte[] wire) {
        return read(wire, buf -> SynchedEntityData.DataValue.read(buf, buf.readUnsignedByte()));
    }

    static byte[] dataValueBytes(Object value) {
        return write(((SynchedEntityData.DataValue<?>) value)::write);
    }
}
