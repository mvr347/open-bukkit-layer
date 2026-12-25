// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.persistence;

import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.openbukkit.NmsMode;

/**
 * Compatibility name of persistent data containers, the base of the layer's: in NMS mode its
 * values as Mojang's NBT ({@link #toTagCompound}, {@link #getRaw}, {@link #putAll}), as NBT-API and
 * WorldEdit adapters use them. As on Paper, plugins may also create one themselves ({@link
 * #CraftPersistentDataContainer(CraftPersistentDataTypeRegistry)}, eco): it keeps its values in a
 * container of the layer's own.
 */
public class CraftPersistentDataContainer implements PersistentDataContainer {
    /** Paper's field of the type registry, which plugins read by reflection (eco). */
    private static final CraftPersistentDataTypeRegistry registry = CraftPersistentDataTypeRegistry.SHARED;

    /**
     * Paper's field of the values as Mojang's tags by key, which plugins read by reflection and
     * change (eco): in NMS mode a live view ({@link #getRaw}), else null.
     */
    private final Map<String, net.minecraft.nbt.Tag> customDataTags;

    /** The values of a container a plugin created itself; null in the layer's own containers. */
    private final org.openbukkit.VPersistentData own;

    // The view only reads this container when used, after construction.
    @SuppressWarnings("this-escape")
    protected CraftPersistentDataContainer() {
        own = null;
        customDataTags = NmsMode.attached() ? rawView() : null;
    }

    /** An empty container, as plugins create them on Paper. */
    @SuppressWarnings("this-escape")
    public CraftPersistentDataContainer(CraftPersistentDataTypeRegistry registry) {
        own = new org.openbukkit.VPersistentData();
        customDataTags = NmsMode.attached() ? rawView() : null;
    }

    /** A container with these values (Mojang's tags by key), as plugins create them on Paper. */
    @SuppressWarnings("this-escape")
    public CraftPersistentDataContainer(
            Map<String, net.minecraft.nbt.Tag> customTags, CraftPersistentDataTypeRegistry registry) {
        this(registry);
        putAll(customTags);
    }

    private org.openbukkit.VPersistentData own(String what) {
        if (own == null) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: CraftPersistentDataContainer." + what + " is not implemented yet");
        }
        return own;
    }

    /** This container's values as an SNBT compound. */
    protected String nbtText() {
        return ((CraftPersistentDataContainer) own("nbtText")).nbtText();
    }

    /** Adds the values of an SNBT compound, replacing values with the same key. */
    protected void putNbtText(String snbt) {
        ((CraftPersistentDataContainer) own("putNbtText")).putNbtText(snbt);
    }

    /** Removes the value of a key ({@code namespace:key}). */
    protected void removeRaw(String key) {
        ((CraftPersistentDataContainer) own("removeRaw")).removeRaw(key);
    }

    /** Removes every value. */
    protected void clearRaw() {
        ((CraftPersistentDataContainer) own("clearRaw")).clearRaw();
    }

    /** Paper's: sets the value of a key ({@code namespace:key}) as Mojang's tag. */
    public void put(String key, net.minecraft.nbt.Tag value) {
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.put(key, value);
        putAll(tag);
    }

    @Override
    public <P, C> void set(NamespacedKey key, PersistentDataType<P, C> type, C value) {
        own("set").set(key, type, value);
    }

    @Override
    public void remove(NamespacedKey key) {
        own("remove").remove(key);
    }

    @Override
    public void readFromBytes(byte[] bytes, boolean clear) throws java.io.IOException {
        own("readFromBytes").readFromBytes(bytes, clear);
    }

    @Override
    public <P, C> boolean has(NamespacedKey key, PersistentDataType<P, C> type) {
        return own("has").has(key, type);
    }

    @Override
    public boolean has(NamespacedKey key) {
        return own("has").has(key);
    }

    @Override
    public <P, C> C get(NamespacedKey key, PersistentDataType<P, C> type) {
        return own("get").get(key, type);
    }

    @Override
    public <P, C> C getOrDefault(NamespacedKey key, PersistentDataType<P, C> type, C defaultValue) {
        return own("getOrDefault").getOrDefault(key, type, defaultValue);
    }

    @Override
    public PersistentDataType<?, ?> getPrimitiveStorageType(net.kyori.adventure.key.Key key) {
        return own("getPrimitiveStorageType").getPrimitiveStorageType(key);
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return own("getKeys").getKeys();
    }

    @Override
    public boolean isEmpty() {
        return own("isEmpty").isEmpty();
    }

    @Override
    public void copyTo(PersistentDataContainer other, boolean replace) {
        own("copyTo").copyTo(other, replace);
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        return own("getAdapterContext").getAdapterContext();
    }

    @Override
    public byte[] serializeToBytes() throws java.io.IOException {
        return own("serializeToBytes").serializeToBytes();
    }

    @Override
    public int getSize() {
        return own("getSize").getSize();
    }

    public net.minecraft.nbt.CompoundTag toTagCompound() {
        NmsMode.require("CraftPersistentDataContainer.toTagCompound");
        return (net.minecraft.nbt.CompoundTag) NmsMode.tag(nbtText());
    }

    public void putAll(net.minecraft.nbt.CompoundTag tag) {
        NmsMode.require("CraftPersistentDataContainer.putAll");
        putNbtText(NmsMode.snbt(tag));
    }

    public void putAll(Map<String, net.minecraft.nbt.Tag> values) {
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        values.forEach(tag::put);
        putAll(tag);
    }

    /** The values as Mojang's tags by key; changes through the map change this container. */
    public Map<String, net.minecraft.nbt.Tag> getRaw() {
        NmsMode.require("CraftPersistentDataContainer.getRaw");
        return rawView();
    }

    /** {@link #getRaw}, also before NMS mode runs (plugins read item metas in {@code onLoad}): only its use needs Mojang's NBT. */
    private Map<String, net.minecraft.nbt.Tag> rawView() {
        return new AbstractMap<>() {
            @Override
            public Set<Map.Entry<String, net.minecraft.nbt.Tag>> entrySet() {
                return toTagCompound().entrySet();
            }

            @Override
            public net.minecraft.nbt.Tag get(Object key) {
                return key instanceof String k ? toTagCompound().get(k) : null;
            }

            @Override
            public net.minecraft.nbt.Tag put(String key, net.minecraft.nbt.Tag value) {
                net.minecraft.nbt.Tag old = get(key);
                net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
                tag.put(key, value);
                CraftPersistentDataContainer.this.putAll(tag);
                return old;
            }

            @Override
            public net.minecraft.nbt.Tag remove(Object key) {
                net.minecraft.nbt.Tag old = get(key);
                if (key instanceof String k) {
                    removeRaw(k);
                }
                return old;
            }

            @Override
            public void clear() {
                clearRaw();
            }
        };
    }
}
