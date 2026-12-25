// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * The named slots of the kinds of inventory (a furnace's fuel, a brewing stand's ingredient, ...)
 * over the slot numbers that every inventory of the layer has: the layer's block and menu
 * inventories of a kind take the kind's interface here.
 */
final class InventorySlots {
    private InventorySlots() {}

    /** The holder of an inventory of the layer as its kind's holder type, null when it has another. */
    static <T> T holder(Inventory inv, Class<T> type) {
        Object h = ((VInventory) inv).getHolder();
        return type.isInstance(h) ? type.cast(h) : null;
    }

    /** The recipe the result of the player's open crafting or smithing menu comes from, null for none. */
    static org.bukkit.inventory.Recipe menuRecipe(Inventory inv) {
        if (!(inv instanceof VMenuInventory m)) {
            return null;
        }
        java.lang.foreign.MemorySegment out =
                org.openbukkit.jvm.Native.scratch().alloc(4);
        int status = org.openbukkit.abi.SoulInventories.menu_recipe(
                Ctx.current(), org.openbukkit.jvm.Native.scratch().uuid(m.player.getUniqueId()), out);
        if (status != org.openbukkit.abi.SoulCore.STATUS_OK) {
            return null;
        }
        String key = Api.keyName(out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
        org.bukkit.NamespacedKey k = key == null ? null : org.bukkit.NamespacedKey.fromString(key);
        return k == null ? null : org.bukkit.Bukkit.getRecipe(k);
    }

    /** Smelting 0, fuel 1, result 2. */
    interface Furnace extends org.bukkit.inventory.FurnaceInventory {
        @Override
        default ItemStack getSmelting() {
            return getItem(0);
        }

        @Override
        default void setSmelting(ItemStack item) {
            setItem(0, item);
        }

        @Override
        default ItemStack getFuel() {
            return getItem(1);
        }

        @Override
        default void setFuel(ItemStack item) {
            setItem(1, item);
        }

        @Override
        default ItemStack getResult() {
            return getItem(2);
        }

        @Override
        default void setResult(ItemStack item) {
            setItem(2, item);
        }

        @Override
        default org.bukkit.block.Furnace getHolder() {
            return holder(this, org.bukkit.block.Furnace.class);
        }

        /** Whether the item burns in a furnace ({@code FuelValues}). */
        @Override
        default boolean isFuel(ItemStack item) {
            if (item == null || item.isEmpty()) {
                return false;
            }
            long stack = Api.stack(VItemStack.snbt(item));
            try {
                java.lang.foreign.MemorySegment out =
                        org.openbukkit.jvm.Native.scratch().alloc(4);
                Ctx.check(
                        org.openbukkit.abi.SoulItems.fuel_ticks(org.openbukkit.jvm.Native.plugin, stack, out),
                        "FurnaceInventory.isFuel");
                return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) > 0;
            } finally {
                Api.release(stack);
            }
        }

        /** Whether a recipe of this furnace's kind (smelting, blasting, smoking) takes the item. */
        @Override
        default boolean canSmelt(ItemStack item) {
            if (item == null || item.isEmpty()) {
                return false;
            }
            Class<? extends org.bukkit.inventory.CookingRecipe<?>> kind = switch (getType()) {
                case BLAST_FURNACE -> org.bukkit.inventory.BlastingRecipe.class;
                case SMOKER -> org.bukkit.inventory.SmokingRecipe.class;
                default -> org.bukkit.inventory.FurnaceRecipe.class;
            };
            for (java.util.Iterator<org.bukkit.inventory.Recipe> it = org.bukkit.Bukkit.recipeIterator();
                    it.hasNext(); ) {
                if (it.next() instanceof org.bukkit.inventory.CookingRecipe<?> r
                        && kind.isInstance(r)
                        && r.getInputChoice().test(item)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** A merchant menu: the merchant it trades with and the offer the player picked. */
    interface Merchant extends org.bukkit.inventory.MerchantInventory {
        /** The open merchant menu's state, null when the player has none open. */
        private java.lang.foreign.MemorySegment info() {
            VPlayer p = ((VMenuInventory) this).player;
            var s = org.openbukkit.jvm.Native.scratch();
            java.lang.foreign.MemorySegment out = s.alloc(org.openbukkit.abi.SoulInventories.MerchantMenuInfo.SIZE);
            out.set(
                    java.lang.foreign.ValueLayout.JAVA_INT,
                    org.openbukkit.abi.SoulInventories.MerchantMenuInfo.size,
                    (int) org.openbukkit.abi.SoulInventories.MerchantMenuInfo.SIZE);
            int status = org.openbukkit.abi.SoulInventories.merchant(Ctx.current(), s.uuid(p.getUniqueId()), out);
            if (status == org.openbukkit.abi.SoulCore.STATUS_NOT_FOUND) {
                return null;
            }
            Ctx.check(status, "MerchantInventory");
            return out;
        }

        @Override
        default org.bukkit.inventory.Merchant getMerchant() {
            VMenuInventory self = (VMenuInventory) this;
            if (self.trader != null) return self.trader;
            if (self.merchant != null) {
                return self.merchant;
            }
            if (self.player.openView instanceof VMenuViews.Merchants m && m.merchant != null) {
                return m.merchant;
            }
            java.lang.foreign.MemorySegment info = info();
            if (info == null) {
                return null;
            }
            java.util.UUID id = org.openbukkit.jvm.Native.uuid(info.asSlice(
                    org.openbukkit.abi.SoulInventories.MerchantMenuInfo.entity, org.openbukkit.abi.SoulCore.Uuid.SIZE));
            return VEntityKinds.entity(id) instanceof org.bukkit.inventory.Merchant m ? m : null;
        }

        @Override
        default int getSelectedRecipeIndex() {
            java.lang.foreign.MemorySegment info = info();
            return info == null
                    ? -1
                    : info.get(
                            java.lang.foreign.ValueLayout.JAVA_INT,
                            org.openbukkit.abi.SoulInventories.MerchantMenuInfo.selected);
        }

        @Override
        default org.bukkit.inventory.MerchantRecipe getSelectedRecipe() {
            int index = getSelectedRecipeIndex();
            org.bukkit.inventory.Merchant merchant = getMerchant();
            return index < 0 || merchant == null || index >= merchant.getRecipeCount()
                    ? null
                    : merchant.getRecipe(index);
        }
    }

    /** Bottles 0 to 2, ingredient 3, fuel 4. */
    interface Brewer extends org.bukkit.inventory.BrewerInventory {
        @Override
        default ItemStack getIngredient() {
            return getItem(3);
        }

        @Override
        default void setIngredient(ItemStack item) {
            setItem(3, item);
        }

        @Override
        default ItemStack getFuel() {
            return getItem(4);
        }

        @Override
        default void setFuel(ItemStack item) {
            setItem(4, item);
        }

        @Override
        default org.bukkit.block.BrewingStand getHolder() {
            return holder(this, org.bukkit.block.BrewingStand.class);
        }
    }

    /** The record, slot 0. */
    interface Jukebox extends org.bukkit.inventory.JukeboxInventory {
        @Override
        default ItemStack getRecord() {
            return getItem(0);
        }

        @Override
        default void setRecord(ItemStack item) {
            setItem(0, item);
        }

        @Override
        default org.bukkit.block.Jukebox getHolder() {
            return holder(this, org.bukkit.block.Jukebox.class);
        }
    }

    /** The book, slot 0. */
    interface Lectern extends org.bukkit.inventory.LecternInventory {
        @Override
        default org.bukkit.block.Lectern getHolder() {
            return holder(this, org.bukkit.block.Lectern.class);
        }
    }

    /** The stored item, slot 0. */
    interface DecoratedPot extends org.bukkit.inventory.DecoratedPotInventory {
        @Override
        default ItemStack getItem() {
            return getItem(0);
        }

        @Override
        default void setItem(ItemStack item) {
            setItem(0, item);
        }

        @Override
        default org.bukkit.block.DecoratedPot getHolder() {
            return holder(this, org.bukkit.block.DecoratedPot.class);
        }
    }

    /** Six books. */
    interface Shelf extends org.bukkit.inventory.ShelfInventory {
        @Override
        default org.bukkit.block.Shelf getHolder() {
            return holder(this, org.bukkit.block.Shelf.class);
        }
    }

    interface Bookshelf extends org.bukkit.inventory.ChiseledBookshelfInventory {
        @Override
        default org.bukkit.block.ChiseledBookshelf getHolder() {
            return holder(this, org.bukkit.block.ChiseledBookshelf.class);
        }
    }

    /** Result 0, then the grid (a crafting table's nine slots, the player's own four). */
    interface Crafting extends org.bukkit.inventory.CraftingInventory {
        @Override
        default org.bukkit.inventory.Recipe getRecipe() {
            org.bukkit.inventory.Recipe recipe = menuRecipe(this);
            ItemStack result = getResult();
            if (recipe != null || result == null || result.isEmpty() || !(this instanceof VMenuInventory m))
                return recipe;
            // The player's own grid, and a table while a click on it runs.
            ItemStack[] grid = getMatrix();
            if (grid.length == 4) {
                grid = new ItemStack[] {grid[0], grid[1], null, grid[2], grid[3], null, null, null, null};
            }
            return Layer.server.getCraftingRecipe(grid, m.player.getWorld());
        }

        @Override
        default ItemStack getResult() {
            return getItem(0);
        }

        @Override
        default void setResult(ItemStack item) {
            setItem(0, item);
        }

        @Override
        default ItemStack[] getMatrix() {
            ItemStack[] out = new ItemStack[getSize() - 1];
            for (int i = 0; i < out.length; i++) {
                out[i] = getItem(i + 1);
            }
            return out;
        }

        @Override
        default void setMatrix(ItemStack[] items) {
            if (items.length > getSize() - 1) {
                throw new IllegalArgumentException(
                        "Invalid inventory size (" + items.length + "); expected " + (getSize() - 1) + " or less");
            }
            for (int i = 0; i < getSize() - 1; i++) {
                setItem(i + 1, i < items.length ? items[i] : null);
            }
        }
    }

    /** The item 0, lapis 1. */
    interface Enchanting extends org.bukkit.inventory.EnchantingInventory {
        @Override
        default ItemStack getItem() {
            return getItem(0);
        }

        @Override
        default void setItem(ItemStack item) {
            setItem(0, item);
        }

        @Override
        default ItemStack getSecondary() {
            return getItem(1);
        }

        @Override
        default void setSecondary(ItemStack item) {
            setItem(1, item);
        }
    }

    /** The payment, slot 0. */
    interface Beacon extends org.bukkit.inventory.BeaconInventory {
        @Override
        default ItemStack getItem() {
            return getItem(0);
        }

        @Override
        default void setItem(ItemStack item) {
            setItem(0, item);
        }
    }

    /** Template 0, base 1, addition 2, result 3. */
    interface Smithing extends org.bukkit.inventory.SmithingInventory {
        @Override
        default org.bukkit.inventory.Recipe getRecipe() {
            return menuRecipe(this);
        }

        @Override
        default ItemStack getResult() {
            return getItem(3);
        }

        @Override
        default void setResult(ItemStack item) {
            setItem(3, item);
        }
    }
}
