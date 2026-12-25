// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.BlockType;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemType;
import org.openbukkit.Impl;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A block type with its Vanilla facts, read once from the server ({@code data.block_type}). */
public abstract class VBlockType implements BlockType.Typed<BlockData>, KeyedElement<BlockType> {
    private static final MethodHandle NEW = Impl.constructor(VBlockType.class, NamespacedKey.class, Info.class);

    private final NamespacedKey key;
    private volatile Info info;

    /** A block's Vanilla facts. */
    record Info(int defaultState, int flags, float hardness, float blastResistance, float friction, int stateCount) {}

    /** Facts not read yet: the server does not answer them while plugins load. */
    private static final Info LATER = new Info(0, 0, 0, 0, 0, 0);

    protected VBlockType(NamespacedKey key, Info info) {
        this.key = key;
        this.info = info;
    }

    /**
     * The block type {@code key}, null for a block the server does not know. While plugins load
     * (Bukkit's {@code onLoad}, before the server runs) its facts are read on first use, so the
     * API's memoised {@code Material.asBlockType()} does not keep a null for a real block.
     */
    static BlockType create(NamespacedKey key) {
        Info info = read(key);
        if (info == null) {
            return null;
        }
        try {
            return (VBlockType) NEW.invokeExact(key, info);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The facts of {@code key}: {@link #LATER} while the server does not answer, null for none. */
    private static Info read(NamespacedKey key) {
        int kind = org.openbukkit.Api.key(key.toString());
        if (kind == SoulCore.KEY_NONE) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.BlockTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.BlockTypeInfo.size, (int) SoulData.BlockTypeInfo.SIZE);
        int status = SoulData.block_type(Native.plugin, kind, info);
        if (status == SoulCore.STATUS_WRONG_PHASE) {
            return apiBlock(key) ? LATER : null;
        }
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        return new Info(
                info.get(JAVA_INT, SoulData.BlockTypeInfo.default_state),
                info.get(JAVA_INT, SoulData.BlockTypeInfo.flags),
                info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.hardness),
                info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.blast_resistance),
                info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.friction),
                info.get(JAVA_INT, SoulData.BlockTypeInfo.state_count));
    }

    /**
     * Whether the API names {@code key} as a block ({@code BlockType}'s constants): while the server
     * does not answer, an item such as {@code blaze_rod} is no block. Other namespaces may be blocks.
     */
    private static boolean apiBlock(NamespacedKey key) {
        if (!key.getNamespace().equals(NamespacedKey.MINECRAFT)) {
            return true;
        }
        try {
            return BlockType.class.getField(key.getKey().toUpperCase(Locale.ROOT)) != null;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private Info info() {
        Info i = info;
        if (i == LATER) {
            i = read(key);
            if (i == null || i == LATER) {
                throw new IllegalStateException(
                        "Open Bukkit Layer: the facts of block " + key + " are not available yet");
            }
            info = i;
        }
        return i;
    }

    private boolean has(int flag) {
        return (info().flags() & flag) != 0;
    }

    /** Whether the block has a block entity. */
    public boolean hasBlockEntity() {
        return has(SoulData.BLOCK_TYPE_FLAG_BLOCK_ENTITY);
    }

    /** The default block state id. */
    public int defaultState() {
        return info().defaultState();
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public Typed<BlockData> typed() {
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <B extends BlockData> Typed<B> typed(Class<B> blockDataType) {
        return (Typed<B>) this;
    }

    @Override
    public boolean hasItemType() {
        // a block whose item has another key (wall_torch: torch) has none here until the server names it
        return has(SoulData.BLOCK_TYPE_FLAG_ITEM) && Registry.ITEM.get(key) != null;
    }

    @Override
    public ItemType getItemType() {
        ItemType item = hasItemType() ? Registry.ITEM.get(key) : null;
        if (item == null) {
            throw new IllegalStateException(key + " has no corresponding ItemType");
        }
        return item;
    }

    /**
     * Vanilla's {@code hasCollision}: the server's {@code COLLISION} flag of data 1.2.
     */
    @Override
    public boolean hasCollision() {
        if (!CollisionFlag.KNOWN) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: BlockType.hasCollision needs a newer server (data 1.2)");
        }
        return has(CollisionFlag.BIT);
    }

    /** Whether the server reports the collision flag (data 1.2), read once. */
    private static final class CollisionFlag {
        static final int BIT = SoulData.BLOCK_TYPE_FLAG_COLLISION;
        static final boolean KNOWN =
                !Native.table(SoulData.NAME, SoulData.MAJOR, 2).equals(MemorySegment.NULL);
    }

    /**
     * Bukkit's {@code isInteractable} (using the block can do something): the server's
     * {@code INTERACTABLE} flag of data 1.4.
     */
    @Override
    public boolean isInteractable() {
        if (!InteractableFlag.KNOWN) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: BlockType.isInteractable needs a newer server (data 1.4)");
        }
        return has(InteractableFlag.BIT);
    }

    /** Whether the server reports the interactable flag (data 1.4), read once. */
    private static final class InteractableFlag {
        static final int BIT = SoulData.BLOCK_TYPE_FLAG_INTERACTABLE;
        static final boolean KNOWN =
                !Native.table(SoulData.NAME, SoulData.MAJOR, 4).equals(MemorySegment.NULL);
    }

    @Override
    public boolean isSolid() {
        return has(SoulData.BLOCK_TYPE_FLAG_SOLID);
    }

    @Override
    public boolean isFlammable() {
        return has(SoulData.BLOCK_TYPE_FLAG_FLAMMABLE);
    }

    @Override
    public boolean isBurnable() {
        // Paper's answer is the block's ignitedByLava (a chest is burnable, though no fire spreads to it)
        return has(SoulData.BLOCK_TYPE_FLAG_FLAMMABLE);
    }

    @Override
    public boolean isOccluding() {
        return has(SoulData.BLOCK_TYPE_FLAG_OCCLUDING);
    }

    @Override
    public boolean hasGravity() {
        return has(SoulData.BLOCK_TYPE_FLAG_GRAVITY);
    }

    @Override
    public float getHardness() {
        return info().hardness();
    }

    @Override
    public float getBlastResistance() {
        return info().blastResistance();
    }

    @Override
    public float getSlipperiness() {
        return info().friction();
    }

    @Override
    public boolean isAir() {
        Info i = info;
        if (i == LATER) {
            i = read(key);
            if (i == null || i == LATER) {
                // While plugins load (static fields such as `new ItemStack(Material.STONE)` ask):
                // the three air blocks are known without the server.
                return key.getNamespace().equals(NamespacedKey.MINECRAFT)
                        && switch (key.getKey()) {
                            case "air", "cave_air", "void_air" -> true;
                            default -> false;
                        };
            }
            info = i;
        }
        return (i.flags() & SoulData.BLOCK_TYPE_FLAG_AIR) != 0;
    }

    @Override
    public boolean isEnabledByFeature(World world) {
        java.util.Objects.requireNonNull(
                world, "World cannot be null"); // as Paper's block types: a NullPointerException
        // No entry of this Minecraft version needs an experimental feature: enabled in every world.
        return true;
    }

    /** The note block instrument of the block's default state (its {@code instrument} property). */
    @Override
    public org.bukkit.Instrument getInstrument() {
        if (Native.table(SoulData.NAME, SoulData.MAJOR, 6).equals(MemorySegment.NULL)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: BlockType.getInstrument needs a newer server (data 1.6)");
        }
        var s = Native.scratch();
        if (SoulData.registry_entry(Native.plugin, s.str("minecraft:block"), s.str(key.toString()), Native.sink(s))
                        != SoulCore.STATUS_OK
                || !(com.google.gson.JsonParser.parseString(Native.sunk()) instanceof com.google.gson.JsonObject o)
                || !(o.get("instrument") instanceof com.google.gson.JsonPrimitive p)) {
            throw new IllegalStateException("The server knows no instrument of " + key);
        }
        return org.openbukkit.Materials.instrument(p.getAsString());
    }

    @Override
    @SuppressWarnings("deprecation")
    public Material asMaterial() {
        return Material.getMaterial(key.getKey().toUpperCase(Locale.ROOT));
    }

    @Override
    public String translationKey() {
        return KeyedStandIn.translationKey("block", key);
    }

    @Override
    public String getTranslationKey() {
        return translationKey();
    }

    @Override
    public String toString() {
        return "BlockType{" + key + "}";
    }

    @Override
    public Class<BlockData> getBlockDataClass() {
        @SuppressWarnings("unchecked")
        Class<BlockData> c = (Class<BlockData>) org.openbukkit.VBlockData.dataClass(asMaterial());
        return c;
    }

    @Override
    public BlockData createBlockData() {
        return org.openbukkit.VBlockData.of(info().defaultState());
    }

    @Override
    public BlockData createBlockData(java.util.function.Consumer<? super BlockData> consumer) {
        BlockData data = createBlockData();
        if (consumer != null) {
            consumer.accept(data);
        }
        return data;
    }

    /** Every state of the block, in state id order (a block's ids are consecutive, as Vanilla numbers them). */
    @Override
    public java.util.Collection<BlockData> createBlockDataStates() {
        org.bukkit.Material material = asMaterial();
        int first = info().defaultState();
        while (first > 0 && org.openbukkit.VBlockData.of(first - 1).getMaterial() == material) {
            first--;
        }
        int count = Math.max(1, info().stateCount());
        java.util.List<BlockData> states = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            states.add(org.openbukkit.VBlockData.of(first + i));
        }
        return states;
    }

    @Override
    public BlockData createBlockData(String data) {
        return org.openbukkit.VBlockData.parse(
                data == null || data.isEmpty() ? key.toString() : data.startsWith("[") ? key + data : data);
    }
}
