// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** The names Paper gives a menu click: its type and its action. */
final class MenuClicks {
    private MenuClicks() {}

    /** As Paper names a click: beside the menu too it is a left or right one, never a {@code WINDOW_BORDER} one. */
    static ClickType type(int click, int button, int slot) {
        return switch (click) {
            case SoulEvents.CLICK_QUICK_MOVE -> side(button, ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT);
            case SoulEvents.CLICK_SWAP ->
                slot < 0 || !swapKey(button)
                        ? ClickType.UNKNOWN
                        : button == 40 ? ClickType.SWAP_OFFHAND : ClickType.NUMBER_KEY;
            case SoulEvents.CLICK_CLONE -> button == 0 || button == 2 ? ClickType.MIDDLE : ClickType.UNKNOWN;
            case SoulEvents.CLICK_THROW ->
                slot < 0
                        ? (button == 1 ? ClickType.RIGHT : ClickType.LEFT)
                        : side(button, ClickType.DROP, ClickType.CONTROL_DROP);
            case SoulEvents.CLICK_PICKUP_ALL -> ClickType.DOUBLE_CLICK;
            default -> side(button, ClickType.LEFT, ClickType.RIGHT);
        };
    }

    private static ClickType side(int button, ClickType left, ClickType right) {
        return button == 0 ? left : button == 1 ? right : ClickType.UNKNOWN;
    }

    private static boolean swapKey(int button) {
        return button >= 0 && button < 9 || button == 40;
    }

    /** By the core's {@code click_action} numbers. */
    private static final InventoryAction[] ACTIONS = {
        InventoryAction.UNKNOWN,
        InventoryAction.NOTHING,
        InventoryAction.PICKUP_ALL,
        InventoryAction.PICKUP_SOME,
        InventoryAction.PICKUP_HALF,
        InventoryAction.PICKUP_ONE,
        InventoryAction.PLACE_ALL,
        InventoryAction.PLACE_SOME,
        InventoryAction.PLACE_ONE,
        InventoryAction.SWAP_WITH_CURSOR,
        InventoryAction.DROP_ALL_CURSOR,
        InventoryAction.DROP_ONE_CURSOR,
        InventoryAction.DROP_ALL_SLOT,
        InventoryAction.DROP_ONE_SLOT,
        InventoryAction.MOVE_TO_OTHER_INVENTORY,
        InventoryAction.HOTBAR_SWAP,
        InventoryAction.CLONE_STACK,
        InventoryAction.COLLECT_TO_CURSOR,
        InventoryAction.PICKUP_FROM_BUNDLE,
        InventoryAction.PICKUP_ALL_INTO_BUNDLE,
        InventoryAction.PICKUP_SOME_INTO_BUNDLE,
        InventoryAction.PLACE_FROM_BUNDLE,
        InventoryAction.PLACE_ALL_INTO_BUNDLE,
        InventoryAction.PLACE_SOME_INTO_BUNDLE,
    };

    /** The action the core tells in the field {@code at} of a click's record; null from one too old to tell it. */
    static InventoryAction told(MemorySegment e, long at) {
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) < at + JAVA_INT.byteSize()) return null;
        int action = e.get(JAVA_INT, at);
        return action >= 0 && action < ACTIONS.length ? ACTIONS[action] : InventoryAction.UNKNOWN;
    }

    /** The action of a click as far as its stacks tell; {@code current} is the stack of its slot. */
    static InventoryAction action(int click, int button, int slot, ItemStack current, ItemStack cursor) {
        ClickType type = type(click, button, slot);
        if (slot >= 0) return action(type, current, cursor);
        if (type == ClickType.UNKNOWN && !(click == SoulEvents.CLICK_SWAP && swapKey(button))) {
            return InventoryAction.UNKNOWN;
        }
        // Only a plain click outside the window drops the cursor's stack.
        if (click != SoulEvents.CLICK_PICKUP || slot != SoulEvents.SLOT_OUTSIDE || cursor == null || cursor.isEmpty()) {
            return InventoryAction.NOTHING;
        }
        return button == 1 ? InventoryAction.DROP_ONE_CURSOR : InventoryAction.DROP_ALL_CURSOR;
    }

    private static InventoryAction action(ClickType type, ItemStack current, ItemStack cursor) {
        boolean hasCurrent = current != null && !current.isEmpty();
        boolean hasCursor = cursor != null && !cursor.isEmpty();
        return switch (type) {
            case SHIFT_LEFT, SHIFT_RIGHT ->
                hasCurrent ? InventoryAction.MOVE_TO_OTHER_INVENTORY : InventoryAction.NOTHING;
            case NUMBER_KEY, SWAP_OFFHAND -> InventoryAction.HOTBAR_SWAP;
            case MIDDLE -> hasCurrent ? InventoryAction.CLONE_STACK : InventoryAction.NOTHING;
            case DROP -> hasCurrent ? InventoryAction.DROP_ONE_SLOT : InventoryAction.NOTHING;
            case CONTROL_DROP -> hasCurrent ? InventoryAction.DROP_ALL_SLOT : InventoryAction.NOTHING;
            case DOUBLE_CLICK -> InventoryAction.COLLECT_TO_CURSOR;
            case UNKNOWN -> InventoryAction.UNKNOWN;
            case RIGHT ->
                !hasCursor
                        ? (hasCurrent ? InventoryAction.PICKUP_HALF : InventoryAction.NOTHING)
                        : !hasCurrent || VItemStack.stacks(current, cursor)
                                ? InventoryAction.PLACE_ONE
                                : InventoryAction.SWAP_WITH_CURSOR;
            default ->
                !hasCursor
                        ? (hasCurrent ? InventoryAction.PICKUP_ALL : InventoryAction.NOTHING)
                        : !hasCurrent || VItemStack.stacks(current, cursor)
                                ? InventoryAction.PLACE_ALL
                                : InventoryAction.SWAP_WITH_CURSOR;
        };
    }
}
