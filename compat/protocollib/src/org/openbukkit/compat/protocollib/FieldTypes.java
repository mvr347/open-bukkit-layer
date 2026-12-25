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
    private java.util.Set<?> set;
    private java.time.Instant instant;
    private com.comphenix.protocol.wrappers.MovingObjectPositionBlock movingBlock;
    private com.comphenix.protocol.wrappers.ChunkCoordIntPair chunkCoord;
    private short[] shortArray;
    private com.comphenix.protocol.wrappers.WrappedBlockData[] blockDataArray;
    private byte[] byteArray;
    private int[] intArray;
    private long[] longArray;
    private org.bukkit.inventory.ItemStack item;
    private com.comphenix.protocol.wrappers.MinecraftKey key;
    private org.bukkit.potion.PotionEffectType effect;
    private org.bukkit.Material material;
    private com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData chatSession;
    private Enum<?> constant;
    private java.util.Optional<?> optional;
    private Object raw;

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
