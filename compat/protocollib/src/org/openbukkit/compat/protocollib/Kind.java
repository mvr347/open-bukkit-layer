// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.MinecraftKey;
import com.comphenix.protocol.wrappers.MovingObjectPositionBlock;
import com.comphenix.protocol.wrappers.WrappedBlockData;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** How the layer holds the value of a decoded packet field: the type plugins see. */
public enum Kind {
    BYTE(Byte.class),
    BOOLEAN(Boolean.class),
    SHORT(Short.class),
    INT(Integer.class),
    LONG(Long.class),
    FLOAT(Float.class),
    DOUBLE(Double.class),
    STRING(String.class),
    UUID(UUID.class),
    COMPONENT(WrappedChatComponent.class),
    BLOCK_POS(BlockPosition.class),
    BLOCK_DATA(WrappedBlockData.class),
    ENTITY_TYPE(EntityType.class),
    VECTOR(Vector.class),
    DATA_VALUES(List.class),
    INT_LIST(List.class),
    UUID_LIST(List.class),
    STRING_LIST(List.class),
    KEY_LIST(List.class),
    ITEM_LIST(List.class),
    SOUND(Sound.class),
    INFO_ACTIONS(Set.class),
    INFO_DATA(List.class),
    INSTANT(Instant.class),
    MOVING_BLOCK(MovingObjectPositionBlock.class),
    CHUNK_COORD(com.comphenix.protocol.wrappers.ChunkCoordIntPair.class),
    /** A section's position ({@code getSectionPositions}). */
    SECTION_POS(BlockPosition.class),
    SHORT_ARRAY(short[].class),
    BYTE_ARRAY(byte[].class),
    INT_ARRAY(int[].class),
    LONG_ARRAY(long[].class),
    BLOCK_DATA_ARRAY(WrappedBlockData[].class),
    ITEM(ItemStack.class),
    KEY(MinecraftKey.class),
    EFFECT(PotionEffectType.class),
    MATERIAL(Material.class),
    CHAT_SESSION(WrappedRemoteChatSessionData.class),
    /** A constant of a Vanilla enum ({@link Constant}); accessors give it as their enum. */
    ENUM(Enum.class),
    /** An optional value ({@code Optional} of one of the types above). */
    OPTIONAL(Optional.class),
    /** A field the layer keeps as its wire bytes ({@link Codecs.Raw}): no value to read or write. */
    RAW(Object.class);

    /** The type plugins see. */
    public final Class<?> type;

    Kind(Class<?> type) {
        this.type = type;
    }

    /** Whether a field of this kind matches a requested type ({@code withType}). */
    public boolean matches(Class<?> requested) {
        if (requested == null || requested == Object.class) {
            return true;
        }
        if (this == RAW) {
            return false;
        }
        Class<?> boxed = switch (requested.getName()) {
            case "byte" -> Byte.class;
            case "boolean" -> Boolean.class;
            case "short" -> Short.class;
            case "int" -> Integer.class;
            case "long" -> Long.class;
            case "float" -> Float.class;
            case "double" -> Double.class;
            default -> requested;
        };
        return boxed.isAssignableFrom(type) || type.isAssignableFrom(boxed);
    }
}
