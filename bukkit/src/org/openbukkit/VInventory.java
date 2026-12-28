// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.ListIterator;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * What every inventory of the layer shares: the Bukkit operations (add, remove, find, contents)
 * on top of the two slot accessors {@link #slot} and {@link #put} of a kind of inventory.
 */
public abstract class VInventory implements Inventory, VItemStack.Slots {
    private int maxStack = 99;

    protected VInventory() {}

    /** The stack in a slot, null when empty. */
    abstract VItemStack slot(int index);

    /** Puts a stack (null or empty: nothing) into a slot. */
    abstract void put(int index, VItemStack stack);

    /**
     * Puts stacks into the slots from {@code first} on. The kinds whose slots the server keeps
     * make every stack's handle before the first write ({@link #withHandles}): a stack the
     * server refuses then leaves the inventory as it was.
     */
    void putAll(int first, VItemStack[] stacks) {
        for (int i = 0; i < stacks.length; i++) {
            put(first + i, stacks[i]);
        }
    }

    /** What is done with the handle of each stack. */
    interface HandleWriter {
        void write(int i, long handle);
    }

    /** Makes the server's handles of all stacks, then calls {@code writer} for each in order. */
    static void withHandles(VItemStack[] stacks, HandleWriter writer) {
        try (StackHandles made = new StackHandles(stacks.length, Api::inventoryStack)) {
            long[] handles = new long[stacks.length];
            for (int i = 0; i < stacks.length; i++) {
                handles[i] = made.of(stacks[i]);
            }
            for (int i = 0; i < stacks.length; i++) {
                writer.write(i, handles[i]);
            }
        }
    }

    /** {@code items} as {@code count} own copies, null for empty and missing ones. */
    static VItemStack[] copies(ItemStack[] items, int count) {
        VItemStack[] out = new VItemStack[count];
        for (int i = 0; items != null && i < count && i < items.length; i++) {
            ItemStack item = items[i];
            out[i] = item == null || item.isEmpty()
                    ? null
                    : VItemStack.view(item).clone();
        }
        return out;
    }

    /**
     * A mirror's change: written when the slot still holds what the mirror held before, then read
     * back (the server may normalise the stack); the kinds whose {@link #slot} gives mirrors call
     * {@link VItemStack#mirror}.
     */
    @Override
    public String writeBack(int index, VItemStack stack, String before) {
        if (!VItemStack.Slots.raw(slot(index)).equals(before)) {
            return null;
        }
        change(index, stack.isEmpty() ? null : stack);
        return VItemStack.Slots.raw(slot(index));
    }

    /** {@link #put} of the stack that lies in the slot, only changed. */
    void change(int index, VItemStack stack) {
        put(index, stack);
    }

    /** The result slot of a crafter's menu this inventory is the top of, else null. */
    CrafterResult crafterResult() {
        return null;
    }

    /** The slots of {@link #getContents} and of what searches it: all but the result of a crafter, an anvil, a loom, ... */
    int contentsSize() {
        return getSize();
    }

    /**
     * Whether an empty slot counts as free ({@link #firstEmpty}, {@link #addItem}): not in Paper's
     * crafting inventories, whose contents have air there.
     */
    boolean hasFreeSlots() {
        return true;
    }

    /** Slots that {@link #addItem} and {@link #getStorageContents} use. */
    int storageSize() {
        return contentsSize();
    }

    @Override
    public ItemStack getItem(int index) {
        VItemStack v = slot(index);
        return v == null || v.isEmpty() ? null : v;
    }

    @Override
    public void setItem(int index, ItemStack item) {
        put(index, item == null || item.isEmpty() ? null : VItemStack.view(item).clone());
    }

    @Override
    public int getMaxStackSize() {
        return maxStack;
    }

    @Override
    public void setMaxStackSize(int size) {
        if (size < 0) {
            throw new IllegalArgumentException("Max stack size cannot be negative");
        }
        maxStack = size;
    }

    @Override
    public ItemStack[] getContents() {
        ItemStack[] out = new ItemStack[contentsSize()];
        VItemStack[] together = together();
        int known = together == null ? 0 : Math.min(together.length, out.length);
        for (int i = 0; i < out.length; i++) {
            out[i] = i >= known ? getItem(i) : together[i] == null ? null : together[i].mirror(this, i);
        }
        return out;
    }

    /**
     * The stacks of the first slots (null for an empty one) in one call, for a thread that does not hold
     * the world: it waits for the world once, not once a slot, and no item moves between two of its
     * reads. Null when every slot is read by itself.
     */
    VItemStack[] together() {
        return null;
    }

    /** As Paper: every slot is written, also a result that {@link #getContents} leaves out. */
    @Override
    public void setContents(ItemStack[] items) {
        int size = getSize();
        if (items.length > size) {
            throw new IllegalArgumentException(
                    "Invalid inventory size (" + items.length + "); expected " + size + " or less");
        }
        VItemStack[] stacks = copies(items, size);
        putAll(0, Arrays.copyOf(stacks, contentsSize()));
        for (int i = contentsSize(); i < size; i++) {
            put(i, stacks[i]);
        }
    }

    @Override
    public ItemStack[] getStorageContents() {
        return Arrays.copyOf(getContents(), storageSize());
    }

    @Override
    public void setStorageContents(ItemStack[] items) {
        if (storageSize() == contentsSize()) {
            setContents(items);
            return;
        }
        if (items.length > storageSize()) {
            throw new IllegalArgumentException(
                    "Invalid inventory size (" + items.length + "); expected " + storageSize() + " or less");
        }
        putAll(0, copies(items, storageSize()));
    }

    private int limit(ItemStack item) {
        return Math.max(0, Math.min(getMaxStackSize(), item.getMaxStackSize()));
    }

    @Override
    public HashMap<Integer, ItemStack> addItem(ItemStack... items) {
        if (items == null) {
            throw new IllegalArgumentException("items cannot be null");
        }
        HashMap<Integer, ItemStack> left = new HashMap<>();
        int size = storageSize();
        for (int n = 0; n < items.length; n++) {
            ItemStack item = items[n];
            if (item == null) {
                throw new IllegalArgumentException("Item cannot be null");
            }
            int amount = item.getAmount();
            int max = limit(item);
            for (int i = 0; i < size && amount > 0; i++) {
                VItemStack s = slot(i);
                if (s != null && !s.isEmpty() && s.getAmount() < max && s.isSimilar(item)) {
                    int add = Math.min(max - s.getAmount(), amount);
                    VItemStack c = s.copyToFill(item);
                    c.setAmount(s.getAmount() + add);
                    put(i, c);
                    amount -= add;
                }
            }
            for (int i = 0; i < size && hasFreeSlots() && amount > 0; i++) {
                VItemStack s = slot(i);
                if ((s == null || s.isEmpty()) && max > 0) {
                    int add = Math.min(max, amount);
                    VItemStack c = VItemStack.view(item).clone();
                    c.setAmount(add);
                    put(i, c);
                    amount -= add;
                }
            }
            if (amount > 0) {
                ItemStack rest = item.clone();
                rest.setAmount(amount);
                left.put(n, rest);
            }
        }
        return left;
    }

    @Override
    public HashMap<Integer, ItemStack> removeItem(ItemStack... items) {
        return removeItem(storageSize(), items);
    }

    /** Takes items from the first {@code slots} slots: a player's armour and off hand only when they are asked for. */
    private HashMap<Integer, ItemStack> removeItem(int slots, ItemStack... items) {
        HashMap<Integer, ItemStack> left = new HashMap<>();
        for (int n = 0; n < items.length; n++) {
            ItemStack item = items[n];
            int amount = item.getAmount();
            for (int i = 0; i < slots && amount > 0; i++) {
                VItemStack s = slot(i);
                if (s != null && !s.isEmpty() && s.isSimilar(item)) {
                    int take = Math.min(s.getAmount(), amount);
                    amount -= take;
                    if (take == s.getAmount()) {
                        put(i, null);
                    } else {
                        VItemStack c = s.clone();
                        c.setAmount(s.getAmount() - take);
                        put(i, c);
                    }
                }
            }
            if (amount > 0) {
                ItemStack rest = item.clone();
                rest.setAmount(amount);
                left.put(n, rest);
            }
        }
        return left;
    }

    @Override
    public HashMap<Integer, ItemStack> removeItemAnySlot(ItemStack... items) {
        return removeItem(contentsSize(), items);
    }

    @Override
    public boolean contains(Material material) {
        return first(material) >= 0;
    }

    @Override
    public boolean contains(ItemStack item) {
        return item != null && first(item) >= 0;
    }

    @Override
    public boolean contains(Material material, int amount) {
        if (material == null) {
            throw new IllegalArgumentException("Material cannot be null");
        }
        int found = 0;
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.getType() == material) {
                found += s.getAmount();
            }
        }
        return found >= amount;
    }

    @Override
    public boolean contains(ItemStack item, int amount) {
        if (item == null) {
            return false;
        }
        int found = 0;
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.equals(item)) {
                found++;
            }
        }
        return found >= amount;
    }

    @Override
    public boolean containsAtLeast(ItemStack item, int amount) {
        if (item == null) {
            return false;
        }
        int found = 0;
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.isSimilar(item)) {
                found += s.getAmount();
            }
        }
        return found >= amount;
    }

    @Override
    public HashMap<Integer, ? extends ItemStack> all(Material material) {
        if (material == null) {
            throw new IllegalArgumentException("Material cannot be null");
        }
        HashMap<Integer, ItemStack> out = new HashMap<>();
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.getType() == material) {
                out.put(i, s);
            }
        }
        return out;
    }

    @Override
    public HashMap<Integer, ? extends ItemStack> all(ItemStack item) {
        HashMap<Integer, ItemStack> out = new HashMap<>();
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.equals(item)) {
                out.put(i, s);
            }
        }
        return out;
    }

    @Override
    public int first(Material material) {
        if (material == null) {
            throw new IllegalArgumentException("Material cannot be null");
        }
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.getType() == material && !s.isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int first(ItemStack item) {
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.equals(item)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int firstEmpty() {
        if (!hasFreeSlots()) return -1;
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s == null || s.isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public boolean isEmpty() {
        for (int i = 0; i < contentsSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && !s.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void remove(Material material) {
        if (material == null) {
            throw new IllegalArgumentException("Material cannot be null");
        }
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.getType() == material) {
                put(i, null);
            }
        }
    }

    @Override
    public void remove(ItemStack item) {
        for (int i = 0; i < storageSize(); i++) {
            VItemStack s = slot(i);
            if (s != null && s.equals(item)) {
                put(i, null);
            }
        }
    }

    @Override
    public void clear(int index) {
        put(index, null);
    }

    @Override
    public void clear() {
        for (int i = 0; i < getSize(); i++) {
            put(i, null);
        }
    }

    @Override
    public int close() {
        List<HumanEntity> viewers = new ArrayList<>(getViewers());
        viewers.forEach(HumanEntity::closeInventory);
        return viewers.size();
    }

    @Override
    public InventoryHolder getHolder(boolean useSnapshot) {
        return getHolder();
    }

    @Override
    public ListIterator<ItemStack> iterator() {
        return iterator(0);
    }

    /** A cursor over the slots; one past the end (or further) has no next, as Paper's. */
    @Override
    public ListIterator<ItemStack> iterator(int index) {
        int start = index < 0 ? getSize() + index + 1 : index;
        return new ListIterator<>() {
            private int cursor = start;
            private int last = -1;

            @Override
            public boolean hasNext() {
                return cursor < getSize();
            }

            @Override
            public ItemStack next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                last = cursor;
                return getItem(cursor++);
            }

            @Override
            public boolean hasPrevious() {
                return cursor > 0;
            }

            @Override
            public ItemStack previous() {
                if (!hasPrevious()) {
                    throw new java.util.NoSuchElementException();
                }
                last = --cursor;
                return getItem(cursor);
            }

            @Override
            public int nextIndex() {
                return cursor;
            }

            @Override
            public int previousIndex() {
                return cursor - 1;
            }

            @Override
            public void remove() {
                throw new UnsupportedOperationException("Cannot remove from an inventory");
            }

            @Override
            public void set(ItemStack item) {
                if (last < 0) {
                    throw new IllegalStateException("No current item!");
                }
                setItem(last, item);
            }

            @Override
            public void add(ItemStack item) {
                throw new UnsupportedOperationException("Cannot add to an inventory");
            }
        };
    }

    @Override
    public Location getLocation() {
        return getHolder() instanceof org.bukkit.block.BlockState b
                ? b.getLocation()
                : getHolder() instanceof org.bukkit.entity.Entity e ? e.getLocation() : null;
    }
}
