// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Arrays;
import org.bukkit.inventory.ItemStack;

/**
 * The result slot of a crafter's menu, as slot 9 of the inventory at the top of its view: the
 * menu's own slot while the view is open. Before that, the result a plugin's crafter got as its
 * menu was built ({@link MenuEvents#buildCrafter}). It only shows: no click takes it, and the
 * inventory behind the view does not have it.
 */
final class CrafterResult {
    /** The player whose menu this is. */
    final VPlayer player;

    /** The result until the server has the menu, and the grid it was made for. */
    private VItemStack staged;

    private ItemStack[] grid;
    /** The menu asked for its first results already. */
    boolean built;

    CrafterResult(VPlayer player) {
        this.player = player;
    }

    private boolean open(VInventory top) {
        return player.openView != null && player.openView.top == top;
    }

    VItemStack slot(VInventory top, int index) {
        VItemStack v = open(top) ? player.menuSlot(VInventoryView.CRAFTER_RESULT) : staged;
        return v == null || v.isEmpty() ? null : v.mirror(top, index);
    }

    void put(VInventory top, VItemStack stack) {
        if (open(top)) {
            player.sendMenuSlot(VInventoryView.CRAFTER_RESULT, stack);
        } else {
            staged = stack;
        }
    }

    /** The result of {@code top}'s grid as it is now. */
    void stage(VInventory top, ItemStack result) {
        staged = result == null || result.isEmpty()
                ? null
                : VItemStack.of(result).clone();
        grid = copy(top);
    }

    /** What the server's menu of {@code top} shows as it opens: {@code own}, its result, once the grid changed. */
    ItemStack opening(VInventory top, ItemStack own) {
        if (grid == null || !VItemStack.unchanged(Arrays.asList(grid), Arrays.asList(copy(top)))) return own;
        return staged == null ? VItemStack.empty() : staged;
    }

    private static ItemStack[] copy(VInventory top) {
        ItemStack[] out = top.getContents();
        for (int i = 0; i < out.length; i++) {
            if (out[i] != null) out[i] = out[i].clone();
        }
        return out;
    }
}
