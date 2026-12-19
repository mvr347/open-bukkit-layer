// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import java.lang.reflect.Field;
import java.util.EnumMap;
import java.util.Map;

/**
 * The reflective fields {@code StructureModifier.getField} returns: Soulshale's packets have no
 * Java fields, so each kind of packet field has one here with the type the generic modifier
 * reads (plugins that pick a packet's text field by its type, as InteractiveChat).
 */
@SuppressWarnings("unused")
public final class FieldTypes {
    private FieldTypes() {}

    private Byte b;
    private Boolean bool;
    private Short s;
    private Integer i;
    private Long l;
    private Float f;
    private Double d;
    private String string;
    private java.util.UUID uuid;
    private net.kyori.adventure.text.Component component;
    private com.comphenix.protocol.wrappers.BlockPosition blockPos;
    private com.comphenix.protocol.wrappers.WrappedBlockData blockData;
    private org.bukkit.entity.EntityType entityType;
    private org.bukkit.util.Vector vector;
    private java.util.List<?> list;
    private org.bukkit.Sound sound;
    private com.comphenix.protocol.wrappers.EnumWrappers.SoundCategory soundCategory;
    private java.util.Set<?> set;
    private java.time.Instant instant;
    private com.comphenix.protocol.wrappers.EnumWrappers.Hand hand;
    private com.comphenix.protocol.wrappers.MovingObjectPositionBlock movingBlock;
    private com.comphenix.protocol.wrappers.ChunkCoordIntPair chunkCoord;
    private PlayerCommand playerCommand;
    private short[] shortArray;
    private com.comphenix.protocol.wrappers.WrappedBlockData[] blockDataArray;
    private com.comphenix.protocol.wrappers.EnumWrappers.EntityUseAction useAction;
    private com.comphenix.protocol.wrappers.EnumWrappers.PlayerDigType playerDigType;
    private com.comphenix.protocol.wrappers.EnumWrappers.Direction direction;

    private static final Map<Kind, Field> FIELDS = new EnumMap<>(Kind.class);

    static {
        for (Kind kind : Kind.values()) {
            for (Field field : FieldTypes.class.getDeclaredFields()) {
                if (field.getType() == generic(kind)) {
                    FIELDS.put(kind, field);
                    break;
                }
            }
        }
    }

    /** The field of a kind. */
    public static Field of(Kind kind) {
        return FIELDS.get(kind);
    }

    /** The type the generic modifier ({@code getModifier()}) reads for a kind. */
    public static Class<?> generic(Kind kind) {
        // Paper's text is Adventure's: the generic modifier reads and writes it.
        return kind == Kind.COMPONENT ? net.kyori.adventure.text.Component.class : kind.type;
    }
}
