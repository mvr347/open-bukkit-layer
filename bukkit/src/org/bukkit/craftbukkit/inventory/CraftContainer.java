// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.openbukkit.NmsMode;
import org.openbukkit.VInventoryView;

/**
 * Compatibility name of CraftBukkit's menu of a Bukkit inventory (NMS mode): plugins open a
 * Bukkit inventory as one of Mojang's menus under a title of their own (Bookshelf, TPort: {@code new
 * CraftContainer(inventory, player, id)}, the open screen packet, {@code containerMenu}). The menu
 * shows the inventory and the player's inventory; its view is the inventory's, so the plugin's
 * click and close listeners see their own inventory. An inventory of Mojang's own is used as it is.
 * Any other has a copy here that is kept equal to it: before and after every click, every tick
 * (the plugin menu's {@code broadcastChanges}) and at the close. A slot a click changed is written
 * to the inventory, a slot the inventory changed meanwhile is read from it; a click comes first.
 */
public final class CraftContainer extends AbstractContainerMenu {
    private final Inventory inventory;
    private final net.minecraft.world.entity.player.Player owner;
    private final net.minecraft.world.Container top;
    /** Null for an inventory of Mojang's own; else per slot the copy's stack at the last sync. */
    private final ItemStack[] mojangSeen;
    /** Per slot the inventory's stack at the last sync (null: empty). */
    private final org.bukkit.inventory.ItemStack[] bukkitSeen;

    private InventoryView view;

    public CraftContainer(Inventory inventory, net.minecraft.world.entity.player.Player player, int id) {
        super(getNotchInventoryType(inventory), id);
        this.inventory = inventory;
        this.owner = player;
        int size = inventory.getSize();
        if (inventory instanceof CraftInventory own) {
            top = own.getInventory();
            mojangSeen = null;
            bukkitSeen = null;
        } else {
            top = new SimpleContainer(size);
            mojangSeen = new ItemStack[size];
            java.util.Arrays.fill(mojangSeen, ItemStack.EMPTY);
            bukkitSeen = new org.bukkit.inventory.ItemStack[size];
            sync();
        }
        for (int i = 0; i < size; i++) {
            addSlot(new Slot(top, i, 0, 0, Slot.Section.CONTAINER));
        }
        addStandardInventorySlots(player.getInventory(), 8, 84);
    }

    /**
     * Mojang's menu type that the client shows for {@code inventory} as the top of a view, the
     * one the layer opens it with; {@code generic_9x3} for an inventory without a menu of its own
     * (the player's inventory), as on Paper.
     */
    public static net.minecraft.world.inventory.MenuType<?> getNotchInventoryType(Inventory inventory) {
        NmsMode.require("CraftContainer.getNotchInventoryType");
        org.bukkit.inventory.MenuType type = VInventoryView.menuTypeOf(inventory);
        NamespacedKey key = type != null ? type.getKey() : NamespacedKey.minecraft("generic_9x3");
        Object menu = NmsMode.registryValue("menu", key);
        if (menu == null) {
            throw new IllegalStateException("CraftContainer.getNotchInventoryType: no menu type " + key);
        }
        return (net.minecraft.world.inventory.MenuType<?>) menu;
    }

    /** Writes the slots this menu changed to the inventory, then reads the slots the inventory changed. */
    private void sync() {
        if (mojangSeen == null) {
            return;
        }
        for (int i = 0; i < mojangSeen.length; i++) {
            ItemStack now = top.getItem(i);
            if (!ItemStack.matches(now, mojangSeen[i])) {
                org.bukkit.inventory.ItemStack out = now.isEmpty() ? null : NmsMode.toBukkit(now, false);
                inventory.setItem(i, out);
                bukkitSeen[i] = empty(inventory.getItem(i));
                mojangSeen[i] = now.copy();
                continue;
            }
            org.bukkit.inventory.ItemStack in = empty(inventory.getItem(i));
            if (!java.util.Objects.equals(in, bukkitSeen[i])) {
                ItemStack stack = in == null ? ItemStack.EMPTY : (ItemStack) NmsMode.toMojang(in);
                top.setItem(i, stack);
                mojangSeen[i] = stack.copy();
                bukkitSeen[i] = in;
            }
        }
    }

    private static org.bukkit.inventory.ItemStack empty(org.bukkit.inventory.ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : stack;
    }

    @Override
    public void clicked(int slot, int button, ContainerInput input, net.minecraft.world.entity.player.Player player) {
        sync();
        try {
            super.clicked(slot, button, input, player);
        } finally {
            sync();
        }
    }

    @Override
    public void broadcastChanges() {
        sync();
        super.broadcastChanges();
    }

    @Override
    public void removed(net.minecraft.world.entity.player.Player player) {
        super.removed(player);
        sync();
    }

    /** Shift-click: between the inventory and the player's inventory, as a chest. */
    @Override
    public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player player, int index) {
        Slot slot = index >= 0 && index < slots.size() ? slots.get(index) : null;
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        int size = top.getContainerSize();
        ItemStack stack = slot.getItem();
        ItemStack before = stack.copy();
        boolean moved = index < size
                ? moveItemStackTo(stack, size, slots.size(), true)
                : moveItemStackTo(stack, 0, size, false);
        if (!moved) {
            return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return before;
    }

    @Override
    public boolean stillValid(net.minecraft.world.entity.player.Player player) {
        return true;
    }

    /** The view of the inventory and the player's (Paper's {@code AbstractContainerMenu.getBukkitView()}). */
    public InventoryView getBukkitView() {
        if (view == null) {
            // The inventory's title, or its type's for an inventory without one of its own, as on Paper.
            view = new CraftInventoryView(
                    (org.openbukkit.VPlayer) org.bukkit.Bukkit.getPlayer(owner.getUUID()),
                    inventory instanceof org.openbukkit.VInventory v ? v : CraftInventoryView.top(this),
                    inventory instanceof org.openbukkit.VCustomInventory custom
                            ? custom.currentTitle()
                            : inventory.getType().defaultTitle(),
                    this);
        }
        return view;
    }
}
