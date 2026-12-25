// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import com.comphenix.protocol.reflect.FieldAccessException;
import com.comphenix.protocol.wrappers.EnumWrappers;
import java.util.Map;

/**
 * A constant of a Vanilla enum in a packet field: the enum's class name ({@code type}, as the
 * field's type), the constant's name and its index on the wire. Accessors give it as the enum
 * they read (ProtocolLib's {@link EnumWrappers} or a plugin's own), by name.
 */
public record Constant(String type, String name, int id) {
    /** ProtocolLib's enum of each Vanilla enum it wraps. */
    private static final Map<String, Class<? extends Enum<?>>> WRAPPERS = Map.ofEntries(
            Map.entry("InteractionHand", EnumWrappers.Hand.class),
            Map.entry("Direction", EnumWrappers.Direction.class),
            Map.entry("SoundSource", EnumWrappers.SoundCategory.class),
            Map.entry("GameType", EnumWrappers.NativeGameMode.class),
            Map.entry("Difficulty", EnumWrappers.Difficulty.class),
            Map.entry("ServerboundClientCommandPacket$Action", EnumWrappers.ClientCommand.class),
            Map.entry("ServerboundPlayerActionPacket$Action", EnumWrappers.PlayerDigType.class),
            Map.entry("ServerboundPlayerCommandPacket$Action", EnumWrappers.PlayerAction.class),
            Map.entry("ServerboundResourcePackPacket$Action", EnumWrappers.ResourcePackStatus.class),
            Map.entry("ObjectiveCriteria$RenderType", EnumWrappers.RenderType.class),
            Map.entry("DisplaySlot", EnumWrappers.DisplaySlot.class),
            Map.entry("EquipmentSlot", EnumWrappers.ItemSlot.class));

    /** ProtocolLib's enum of a Vanilla enum, null when it has none. */
    public static Class<? extends Enum<?>> wrapper(String type) {
        return WRAPPERS.get(type);
    }

    /** The constant as ProtocolLib's enum of its type, or itself when there is none. */
    public Object wrapped() {
        Class<? extends Enum<?>> w = WRAPPERS.get(type);
        Object c = w == null ? null : find(w);
        return c == null ? this : c;
    }

    /**
     * The constant of {@code type} with the same name. Like ProtocolLib's enum converters, throws
     * when {@code type} has no constant of that name.
     */
    @SuppressWarnings("unchecked")
    public <E> E as(Class<E> type) {
        if (type == null || type == Object.class || type == Constant.class) {
            return (E) this;
        }
        if (!type.isEnum()) {
            throw new FieldAccessException("Open Bukkit Layer: " + this.type + "." + name + " is no " + type.getName());
        }
        Object c = find(type);
        if (c == null) {
            throw new IllegalArgumentException("No enum constant " + type.getCanonicalName() + "." + name);
        }
        return (E) c;
    }

    @SuppressWarnings("rawtypes")
    private Object find(Class<?> type) {
        for (Object c : type.getEnumConstants()) {
            if (((Enum) c).name().equals(name)) {
                return c;
            }
        }
        return null;
    }

    /** The constant of {@code names} (a Vanilla enum's constants in wire order) that {@code value} names. */
    public static Constant of(String type, String[] names, Object value) {
        String name =
                value instanceof Constant c ? c.name() : value instanceof Enum<?> e ? e.name() : String.valueOf(value);
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                return new Constant(type, name, i);
            }
        }
        throw new FieldAccessException("Open Bukkit Layer: " + type + " has no constant " + name);
    }

    @Override
    public String toString() {
        return name;
    }
}
