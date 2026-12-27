// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import java.util.UUID;

/**
 * Mojang's value objects in NMS mode for code without Mojang's classes (the layer's ProtocolLib):
 * made from and read as wire bytes or plain values. Outside NMS mode there are none.
 */
public final class MojangValues {
    private MojangValues() {}

    /** The kinds of values {@link #kind} knows. */
    public enum Kind {
        COMPONENT,
        BLOCK_STATE,
        PROFILE,
        PROPERTY,
        SERIALIZER,
        ACCESSOR,
        DATA_VALUE
    }

    /** A game profile's property; {@code signature} is null without one. */
    public record Property(String name, String value, String signature) {}

    /** A game profile. */
    public record Profile(UUID id, String name, List<Property> properties) {}

    /** Whether Mojang's objects can be made: NMS mode with its registries loaded. */
    public static boolean ready() {
        return NmsMode.attached() && NmsValues.ready();
    }

    /** What {@code value} is of Mojang's; null for anything else. */
    public static Kind kind(Object value) {
        return ready() && value != null ? NmsValues.kind(value) : null;
    }

    /** Mojang's class of a kind; null outside NMS mode. */
    public static Class<?> type(Kind kind) {
        return ready() ? NmsValues.type(kind) : null;
    }

    /** The component of network NBT; null outside NMS mode and for NBT that is none. */
    public static Object component(byte[] nbt) {
        return ready() ? NmsValues.component(nbt) : null;
    }

    /** A Mojang component as network NBT. */
    public static byte[] componentNbt(Object component) {
        return NmsValues.componentNbt(component);
    }

    /** The block state of a state id; null outside NMS mode. */
    public static Object blockState(int id) {
        return ready() ? NmsValues.blockState(id) : null;
    }

    /** The state id of a Mojang block state. */
    public static int blockStateId(Object state) {
        return NmsValues.blockStateId(state);
    }

    /** The profile as Mojang's; null outside NMS mode and without an id or a name. */
    public static Object profile(Profile profile) {
        return ready() && profile.id() != null && profile.name() != null ? NmsValues.profile(profile) : null;
    }

    /** What a Mojang profile holds. */
    public static Profile readProfile(Object profile) {
        return NmsValues.readProfile(profile);
    }

    /** The property as Mojang's; null outside NMS mode. */
    public static Object property(Property property) {
        return ready() ? NmsValues.property(property) : null;
    }

    /** What a Mojang property holds. */
    public static Property readProperty(Object property) {
        return NmsValues.readProperty(property);
    }

    /** The entity data serializer of a network id; null outside NMS mode and for an unknown id. */
    public static Object serializer(int id) {
        return ready() ? NmsValues.serializer(id) : null;
    }

    /** The network id of a Mojang entity data serializer, -1 for one that is not registered. */
    public static int serializerId(Object serializer) {
        return NmsValues.serializerId(serializer);
    }

    /** The entity data accessor of an index and a serializer's id; null outside NMS mode. */
    public static Object accessor(int index, int serializer) {
        return ready() ? NmsValues.accessor(index, serializer) : null;
    }

    /** The index and the serializer's id of a Mojang entity data accessor. */
    public static int[] readAccessor(Object accessor) {
        return NmsValues.readAccessor(accessor);
    }

    /** One entity data value of its wire bytes (index, serializer, value); null outside NMS mode and for bad bytes. */
    public static Object dataValue(byte[] wire) {
        return ready() ? NmsValues.dataValue(wire) : null;
    }

    /** A Mojang entity data value as wire bytes. */
    public static byte[] dataValueBytes(Object value) {
        return NmsValues.dataValueBytes(value);
    }
}
