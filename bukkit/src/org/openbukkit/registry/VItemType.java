// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.meta.ItemMeta;
import org.openbukkit.Impl;
import org.openbukkit.ItemDefaults;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** An item type with its Vanilla facts, read once from the server ({@code data.item_type}). */
public abstract class VItemType implements ItemType.Typed<ItemMeta>, KeyedElement<ItemType> {
    private static final MethodHandle NEW = Impl.constructor(VItemType.class, NamespacedKey.class, Info.class);

    private final NamespacedKey key;
    private volatile Info info;

    /** An item's Vanilla facts. */
    record Info(int maxStack, int maxDamage, int blockState, int flags, int rarity) {}

    /** Facts not read yet: the server does not answer them while plugins load. */
    private static final Info LATER = new Info(0, 0, -1, 0, 0);

    protected VItemType(NamespacedKey key, Info info) {
        this.key = key;
        this.info = info;
    }

    /**
     * The item type {@code key}, null for an item the server does not know. While plugins load
     * (Bukkit's {@code onLoad}, before the server runs) its facts are read on first use, so the
     * API's memoised {@code Material.asItemType()} does not keep a null for a real item.
     */
    static ItemType create(NamespacedKey key) {
        Info info = read(key);
        if (info == null) {
            return null;
        }
        try {
            return (VItemType) NEW.invokeExact(key, info);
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
        MemorySegment info = s.alloc(SoulData.ItemTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.ItemTypeInfo.size, (int) SoulData.ItemTypeInfo.SIZE);
        int status = SoulData.item_type(Native.plugin, kind, info);
        if (status == SoulCore.STATUS_WRONG_PHASE) {
            return LATER;
        }
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        return new Info(
                info.get(JAVA_INT, SoulData.ItemTypeInfo.max_stack_size),
                info.get(JAVA_INT, SoulData.ItemTypeInfo.max_damage),
                info.get(JAVA_INT, SoulData.ItemTypeInfo.block_state),
                info.get(JAVA_INT, SoulData.ItemTypeInfo.flags),
                info.get(JAVA_INT, SoulData.ItemTypeInfo.rarity));
    }

    private Info info() {
        Info i = info;
        if (i == LATER) {
            i = read(key);
            if (i == null || i == LATER) {
                throw new IllegalStateException(
                        "Open Bukkit Layer: the facts of item " + key + " are not available yet");
            }
            info = i;
        }
        return i;
    }

    @Override
    public com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>
            getDefaultAttributeModifiers() {
        return org.openbukkit.VItemMeta.defaultModifiers(key, null);
    }

    @Override
    public com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>
            getDefaultAttributeModifiers(org.bukkit.inventory.EquipmentSlot slot) {
        return org.openbukkit.VItemMeta.defaultModifiers(key, slot);
    }

    @Override
    public org.bukkit.inventory.ItemStack createItemStack() {
        return createItemStack(1);
    }

    @Override
    public org.bukkit.inventory.ItemStack createItemStack(int amount) {
        return org.openbukkit.VItemStack.of(asMaterial(), amount);
    }

    @Override
    public org.bukkit.inventory.ItemStack createItemStack(
            java.util.function.Consumer<? super ItemMeta> metaConfigurator) {
        return createItemStack(1, metaConfigurator);
    }

    @Override
    public org.bukkit.inventory.ItemStack createItemStack(
            int amount, java.util.function.Consumer<? super ItemMeta> metaConfigurator) {
        org.bukkit.inventory.ItemStack stack = createItemStack(amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            metaConfigurator.accept(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @Override
    public Class<ItemMeta> getItemMetaClass() {
        @SuppressWarnings("unchecked")
        Class<ItemMeta> c = (Class<ItemMeta>) ItemDefaults.metaClass(asMaterial());
        return c;
    }

    @Override
    public boolean isFuel() {
        return getBurnDuration() > 0;
    }

    @Override
    public int getBurnDuration() {
        return ItemDefaults.fuelTicks(key);
    }

    @Override
    public float getCompostChance() {
        return ItemDefaults.compostChance(key);
    }

    /** Creative tabs live in the client only; Paper answers this deprecated call the same for every item. */
    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public org.bukkit.inventory.CreativeCategory getCreativeCategory() {
        return org.bukkit.inventory.CreativeCategory.BUILDING_BLOCKS;
    }

    @Override
    public <T> T getDefaultData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> type) {
        return ItemDefaults.data(key, type);
    }

    @Override
    public boolean hasDefaultData(io.papermc.paper.datacomponent.DataComponentType type) {
        return ItemDefaults.has(key, type);
    }

    @Override
    public java.util.Set<io.papermc.paper.datacomponent.DataComponentType> getDefaultDataTypes() {
        return ItemDefaults.types(key);
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public Typed<ItemMeta> typed() {
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <M extends ItemMeta> Typed<M> typed(Class<M> metaType) {
        return (Typed<M>) this;
    }

    @Override
    public boolean hasBlockType() {
        return info().blockState() != -1;
    }

    @Override
    public BlockType getBlockType() {
        if (!hasBlockType()) {
            throw new IllegalStateException(key + " has no corresponding BlockType");
        }
        Native.scratch();
        String name = Native.readString(buf -> SoulBlocks.state_text(Native.plugin, info().blockState(), buf));
        if (name == null) {
            throw new IllegalStateException(key + " has no corresponding BlockType");
        }
        int props = name.indexOf('[');
        return Registry.BLOCK.get(NamespacedKey.fromString(props < 0 ? name : name.substring(0, props)));
    }

    @Override
    public int getMaxStackSize() {
        return info().maxStack();
    }

    @Override
    public short getMaxDurability() {
        return (short) info().maxDamage();
    }

    @Override
    public boolean isEdible() {
        return (info().flags() & SoulData.ITEM_TYPE_FLAG_EDIBLE) != 0;
    }

    @Override
    public boolean isRecord() {
        return (info().flags() & SoulData.ITEM_TYPE_FLAG_RECORD) != 0;
    }

    @Override
    public boolean isCompostable() {
        return (info().flags() & SoulData.ITEM_TYPE_FLAG_COMPOSTABLE) != 0;
    }

    @Override
    public ItemRarity getItemRarity() {
        return switch (info().rarity()) {
            case 1 -> ItemRarity.UNCOMMON;
            case 2 -> ItemRarity.RARE;
            case 3 -> ItemRarity.EPIC;
            default -> ItemRarity.COMMON;
        };
    }

    @Override
    public boolean isEnabledByFeature(World world) {
        if (world == null) {
            throw new IllegalArgumentException("World cannot be null");
        }
        // No entry of this Minecraft version needs an experimental feature: enabled in every world.
        return true;
    }

    /** What crafting leaves of this item in the grid ({@code Item.getCraftingRemainder}), from the item's registry data (data 1.6). */
    @Override
    public ItemType getCraftingRemainingItem() {
        if (Native.table(SoulData.NAME, SoulData.MAJOR, 6).equals(MemorySegment.NULL)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: ItemType.getCraftingRemainingItem needs a newer server (data 1.6)");
        }
        var s = Native.scratch();
        if (SoulData.registry_entry(Native.plugin, s.str("minecraft:item"), s.str(key.toString()), Native.sink(s))
                        != SoulCore.STATUS_OK
                || !(com.google.gson.JsonParser.parseString(Native.sunk()) instanceof com.google.gson.JsonObject o)
                || !(o.get("crafting_remainder") instanceof com.google.gson.JsonPrimitive p)) {
            return null;
        }
        NamespacedKey remainder = NamespacedKey.fromString(p.getAsString());
        return remainder == null ? null : Registry.ITEM.get(remainder);
    }

    @Override
    @SuppressWarnings("deprecation")
    public Material asMaterial() {
        return Material.getMaterial(key.getKey().toUpperCase(Locale.ROOT));
    }

    @Override
    public String translationKey() {
        return KeyedStandIn.translationKey(hasBlockType() ? "block" : "item", key);
    }

    @Override
    public String getTranslationKey() {
        return translationKey();
    }

    @Override
    public String toString() {
        return "ItemType{" + key + "}";
    }
}
