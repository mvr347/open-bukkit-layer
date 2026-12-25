// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.BundleContents;
import org.apache.commons.lang3.math.Fraction;
import org.bukkit.craftbukkit.inventory.CraftItemType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.InventoryView;

/**
 * NMS mode: what Paper calls a click on a menu a plugin runs with Mojang's classes, told before the
 * click runs. It asks the menu's own slots, whose rules a plugin may have changed. Only NMS mode
 * loads it.
 */
final class NmsClicks {
    private NmsClicks() {}

    /** The action of a click as the slots and the cursor are now. */
    static InventoryAction action(
            Player player, AbstractContainerMenu menu, InventoryView view, int index, int button, int input) {
        ItemStack cursor = menu.getCarried();
        Slot slot = index >= 0 && index < menu.slots.size() ? menu.getSlot(index) : null;
        boolean takes = slot != null && slot.hasItem() && slot.mayPickup(player);
        return switch (ContainerInput.values()[input]) {
            case PICKUP -> {
                if (button != 0 && button != 1) yield InventoryAction.UNKNOWN;
                if (index == AbstractContainerMenu.SLOT_CLICKED_OUTSIDE && !cursor.isEmpty()) {
                    yield button == 0 ? InventoryAction.DROP_ALL_CURSOR : InventoryAction.DROP_ONE_CURSOR;
                }
                yield slot == null ? InventoryAction.NOTHING : pickup(player, slot, cursor, button == 0);
            }
            case QUICK_MOVE ->
                button != 0 && button != 1
                        ? InventoryAction.UNKNOWN
                        : when(takes, InventoryAction.MOVE_TO_OTHER_INVENTORY);
            case SWAP -> {
                if ((button < 0 || button > 8) && button != 40) yield InventoryAction.UNKNOWN;
                if (slot == null || !slot.mayPickup(player)) yield InventoryAction.NOTHING;
                ItemStack held = player.getInventory().getItem(button);
                yield when(held.isEmpty() ? slot.hasItem() : slot.mayPlace(held), InventoryAction.HOTBAR_SWAP);
            }
            case CLONE ->
                button != 0 && button != 2
                        ? InventoryAction.UNKNOWN
                        : when(
                                slot != null && slot.hasItem() && player.getAbilities().instabuild && cursor.isEmpty(),
                                InventoryAction.CLONE_STACK);
            case THROW ->
                index < 0
                        ? InventoryAction.NOTHING
                        : switch (button) {
                            case 0 -> when(takes, InventoryAction.DROP_ONE_SLOT);
                            case 1 -> when(takes, InventoryAction.DROP_ALL_SLOT);
                            default -> InventoryAction.UNKNOWN;
                        };
            case PICKUP_ALL ->
                when(index >= 0 && !cursor.isEmpty() && holds(view, cursor), InventoryAction.COLLECT_TO_CURSOR);
            case QUICK_CRAFT -> InventoryAction.UNKNOWN;
        };
    }

    private static InventoryAction when(boolean does, InventoryAction what) {
        return does ? what : InventoryAction.NOTHING;
    }

    private static boolean holds(InventoryView view, ItemStack stack) {
        var type = CraftItemType.minecraftToBukkit(stack.getItem());
        return view.getTopInventory().contains(type)
                || view.getBottomInventory().contains(type);
    }

    private static InventoryAction pickup(Player player, Slot slot, ItemStack cursor, boolean left) {
        ItemStack clicked = slot.getItem();
        if (clicked.isEmpty()) {
            if (cursor.isEmpty()) return InventoryAction.NOTHING;
            BundleContents out = left ? null : bundle(cursor);
            if (out != null) return when(!out.isEmpty(), InventoryAction.PLACE_FROM_BUNDLE);
            return left ? InventoryAction.PLACE_ALL : InventoryAction.PLACE_ONE;
        }
        if (!slot.mayPickup(player)) return InventoryAction.NOTHING;
        if (cursor.isEmpty()) {
            BundleContents out = left ? null : bundle(clicked);
            if (out != null) return when(!out.isEmpty(), InventoryAction.PICKUP_FROM_BUNDLE);
            return left ? InventoryAction.PICKUP_ALL : InventoryAction.PICKUP_HALF;
        }
        boolean same = ItemStack.isSameItemSameComponents(clicked, cursor);
        if (!slot.mayPlace(cursor)) {
            // A result slot adds its stack to the one on the cursor.
            return when(
                    same && clicked.getCount() + cursor.getCount() <= cursor.getMaxStackSize(),
                    InventoryAction.PICKUP_ALL);
        }
        if (same) return placed(slot, clicked, left ? cursor.getCount() : 1, cursor.getCount());
        if (cursor.getCount() > slot.getMaxStackSize()) return InventoryAction.NOTHING;
        BundleContents into = left ? bundle(cursor) : null;
        if (into != null) {
            return into(into, clicked, InventoryAction.PICKUP_ALL_INTO_BUNDLE, InventoryAction.PICKUP_SOME_INTO_BUNDLE);
        }
        into = left ? bundle(clicked) : null;
        if (into != null) {
            return into(into, cursor, InventoryAction.PLACE_ALL_INTO_BUNDLE, InventoryAction.PLACE_SOME_INTO_BUNDLE);
        }
        return InventoryAction.SWAP_WITH_CURSOR;
    }

    /** Up to {@code wanted} of the {@code held} items on the cursor onto the same ones in the slot. */
    private static InventoryAction placed(Slot slot, ItemStack clicked, int wanted, int held) {
        int most = Math.min(clicked.getMaxStackSize(), slot.container.getMaxStackSize());
        int fits = Math.min(wanted, most - clicked.getCount());
        if (fits == 1) return InventoryAction.PLACE_ONE;
        if (fits == held) return InventoryAction.PLACE_ALL;
        if (fits == 0) return InventoryAction.NOTHING;
        // The slot holds more than it takes.
        if (fits < 0) return fits == -1 ? InventoryAction.PICKUP_ONE : InventoryAction.PICKUP_SOME;
        return InventoryAction.PLACE_SOME;
    }

    private static BundleContents bundle(ItemStack stack) {
        return stack.getItem() instanceof BundleItem ? stack.get(DataComponents.BUNDLE_CONTENTS) : null;
    }

    /** How many of a stack fit by weight alone: also of one no bundle takes, as a shulker box. */
    private static int room(BundleContents bundle, ItemStack stack) {
        var one = new BundleContents(List.of(ItemStackTemplate.fromNonEmptyStack(stack, 1))).weight();
        var filled = bundle.weight();
        if (one.isError() || filled.isError()) return 0;
        var left = Fraction.ONE.subtract(filled.getOrThrow());
        return Math.max(left.divideBy(one.getOrThrow()).intValue(), 0);
    }

    private static InventoryAction into(
            BundleContents bundle, ItemStack stack, InventoryAction all, InventoryAction some) {
        int fits = room(bundle, stack);
        return fits >= stack.getCount() ? all : fits == 0 ? InventoryAction.NOTHING : some;
    }
}
