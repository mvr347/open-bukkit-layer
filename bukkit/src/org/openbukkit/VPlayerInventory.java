// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.List;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * A player's inventory in Bukkit's slot order (0–8 hotbar, 9–35 main, 36–39 boots to helmet, 40
 * off hand, 41 body, 42 saddle: Vanilla's {@code Inventory.EQUIPMENT_SLOT_MAPPING}); every slot
 * is read from and written to the server ({@code /item} slot names).
 */
public abstract class VPlayerInventory extends VHumanInventory {
    private static final MethodHandle NEW = Impl.constructor(VPlayerInventory.class, VPlayer.class);
    private static final String[] SLOTS = new String[43];
    /** The hotbar and main slots, which a menu of the inventory shows. */
    static final int STORAGE = 36;

    static {
        for (int i = 0; i < 36; i++) {
            SLOTS[i] = "container." + i;
        }
        System.arraycopy(EQUIPMENT, 0, SLOTS, 36, EQUIPMENT.length);
    }

    private final VPlayer player;

    protected VPlayerInventory(VPlayer player) {
        this.player = player;
    }

    static PlayerInventory create(VPlayer player) {
        try {
            return (VPlayerInventory) NEW.invokeExact(player);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private static String name(int index) {
        return index == MAIN_HAND ? "weapon.mainhand" : SLOTS[index];
    }

    /**
     * {@link #name}; while an item wears, the selected slot by its number under both names: a read
     * of one finds the write to the other that waits for the end of the step.
     */
    private String slotName(int index) {
        return index == MAIN_HAND && ((VEntity) player).worn != null ? SLOTS[getHeldItemSlot()] : name(index);
    }

    /** The stack in a slot as a mirror of it ({@link #MAIN_HAND}: the selected one), null when empty. */
    private VItemStack read(int index) {
        String slot = slotName(index);
        String last = player.finalSlot(slot);
        if (last != null) {
            // the contents when the session ended, as Paper's player object after the quit keeps them
            return VPlayerInventory.kept(last);
        }
        String[] snbt = new String[1];
        int status = player.there() ? EntityApi.slot(player.getUniqueId(), slot, snbt) : SoulCore.STATUS_NOT_FOUND;
        if (status == SoulCore.STATUS_NOT_FOUND) {
            // the read waited for the world while the player quit
            last = player.finalSlot(slot);
            if (last != null) return VPlayerInventory.kept(last);
            player.requireSession();
        }
        MenuStates.checkInventory(status, "PlayerInventory.getItem");
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        return v.isEmpty() ? null : v.mirror(this, index);
    }

    /** A stack of a kept state: no change of it reaches a player. */
    static VItemStack kept(String snbt) {
        VItemStack v = VItemStack.fromSnbt(snbt);
        return v.isEmpty() ? null : v;
    }

    /** The slots the server keeps for a player: its inventory, the selected hand and its ender chest. */
    static List<String> slotNames() {
        List<String> names = new java.util.ArrayList<>(java.util.Arrays.asList(SLOTS));
        names.add(name(MAIN_HAND));
        for (int i = 0; i < VEnderChest.SIZE; i++) {
            names.add(VEnderChest.slotName(i));
        }
        return names;
    }

    @Override
    VItemStack slot(int index) {
        // as Vanilla's inventory: a slot past its end is empty
        return index >= SLOTS.length && index != MAIN_HAND ? null : read(index);
    }

    /** The slots the server has in the order of {@link #SLOTS}: storage, armor and off hand. */
    private static final int TOGETHER = 41;

    @Override
    VItemStack[] together() {
        return Ctx.mine() || player.answersKept() || !player.there()
                ? null
                : NativeBatch.stacks(NativeBatch.Holder.entity(player.getUniqueId()), 0, TOGETHER);
    }

    @Override
    public ItemStack[] getContents() {
        return super.getContents();
    }

    /** As Paper: a negative slot fails. */
    @Override
    public ItemStack getItem(int index) {
        if (index < 0) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        return super.getItem(index);
    }

    /** As Paper: a negative slot fails. */
    @Override
    public void setItem(int index, ItemStack item) {
        if (index < 0) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        super.setItem(index, item);
    }

    /** As Paper: no array empties the storage slots, as for the armor and extra slots. */
    @Override
    public void setStorageContents(ItemStack[] items) {
        super.setStorageContents(items == null ? new ItemStack[0] : items);
    }

    @Override
    void put(int index, VItemStack stack) {
        put(index, stack, false);
    }

    /** As Paper: the player goes on eating or shooting with the changed stack. */
    @Override
    void change(int index, VItemStack stack) {
        put(index, stack, true);
    }

    private void put(int index, VItemStack stack, boolean kept) {
        if (index >= SLOTS.length && index != MAIN_HAND) {
            // as Paper: reading past the end is empty, writing fails
            throw new ArrayIndexOutOfBoundsException(index);
        }
        if (player.keepLoginSlot(name(index), VItemStack.snbt(stack))) return;
        player.requireSession();
        WornItem.replace(player, this, index);
        MenuStates.checkInventory(
                EntityApi.setSlot(player.getUniqueId(), slotName(index), VItemStack.snbt(stack), kept),
                "PlayerInventory.setItem");
    }

    @Override
    public String writeBack(int index, VItemStack stack, String before) {
        return WornItem.change(player, this, index, () -> super.writeBack(index, stack, before));
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (player.loggingIn()) {
            for (int i = 0; i < stacks.length; i++) put(first + i, stacks[i]);
            return;
        }
        player.requireSession();
        for (int i = 0; i < stacks.length; i++) WornItem.replace(player, this, first + i);
        withHandles(
                stacks,
                (i, handle) -> MenuStates.checkInventory(
                        EntityApi.setSlot(player.getUniqueId(), name(first + i), handle), "PlayerInventory.setItem"));
    }

    @Override
    public Player getHolder() {
        return player;
    }

    @Override
    public org.bukkit.inventory.InventoryHolder getHolder(boolean useSnapshot) {
        return player;
    }

    /** As Paper: the player always looks into it, and once more with a menu of it. */
    @Override
    public List<HumanEntity> getViewers() {
        List<HumanEntity> viewers = new java.util.ArrayList<>();
        viewers.add(player);
        for (VPlayer p : Layer.server.players.values()) {
            VInventoryView view = p.openView;
            if (p.eventTop != this && (view == null || view.top != this)) continue;
            viewers.add(view != null && view.ownerLeft ? viewers.lastIndexOf(player) : viewers.size(), p);
        }
        return viewers;
    }

    /**
     * As Paper when the player leaves its world or the server: closes its own inventory view (an open
     * menu closes in the core and fires its own close), then the menus others have open of this
     * inventory. Its own view opened again before that, so it comes after them.
     */
    void closeViews() {
        var why = org.bukkit.event.inventory.InventoryCloseEvent.Reason.UNLOADED;
        if (player.openView == null && Events.listens(org.bukkit.event.inventory.InventoryCloseEvent.class)) {
            Layer.server.pluginManager.fire(
                    new org.bukkit.event.inventory.InventoryCloseEvent(player.getOpenInventory(), why));
        }
        for (VPlayer p : Layer.server.players.values()) {
            VInventoryView view = p.openView;
            if (p == player || view == null || view.top != this) continue;
            view.ownerLeft = true;
            p.closeInventory(why);
        }
    }

    @Override
    public int getHeldItemSlot() {
        if (player.answersKept()) return (int) player.get(SoulEntities.PROP_PLAYER_SELECTED_SLOT);
        player.requireSession();
        Native.scratch();
        int[] status = new int[1];
        double slot = Api.prop(player.getUniqueId(), SoulEntities.PROP_PLAYER_SELECTED_SLOT, status);
        MenuStates.checkInventory(status[0], "PlayerInventory.getHeldItemSlot");
        return (int) slot;
    }

    @Override
    public void setHeldItemSlot(int slot) {
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("Slot is not between 0 and 8 inclusive");
        }
        if (player.loggingIn()) {
            player.keepFinal(SoulEntities.PROP_PLAYER_SELECTED_SLOT, slot);
            // as Paper: the slot is set, then telling the client fails without a connection
            throw new NullPointerException("The player has no connection yet");
        }
        player.requireSession();
        Native.scratch();
        MenuStates.checkInventory(
                Api.setProp(player.getUniqueId(), SoulEntities.PROP_PLAYER_SELECTED_SLOT, slot),
                "PlayerInventory.setHeldItemSlot");
    }
}
