// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.List;
import net.minecraft.world.entity.player.Inventory;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.PlayerInventory;
import org.openbukkit.jvm.Native;

/**
 * NMS mode: the inventory of a {@link DetachedPlayer}, over the Mojang player's own (its slots have
 * Bukkit's numbers): a stack read is a mirror of the slot's, a stack written is in the slot at once.
 */
public abstract class DetachedInventory extends VHumanInventory {
    private static final MethodHandle NEW =
            Impl.constructor(DetachedInventory.class, DetachedPlayer.class, Inventory.class);

    private final DetachedPlayer player;
    private final Inventory slots;

    protected DetachedInventory(DetachedPlayer player, Inventory slots) {
        this.player = player;
        this.slots = slots;
    }

    static PlayerInventory create(DetachedPlayer player, Inventory slots) {
        try {
            return (DetachedInventory) NEW.invokeExact(player, slots);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private int index(int slot) {
        return slot == MAIN_HAND ? slots.getSelectedSlot() : slot;
    }

    @Override
    VItemStack slot(int index) {
        return NmsBridge.containerItem(slots, index(index));
    }

    @Override
    void put(int index, VItemStack stack) {
        NmsBridge.containerSet(slots, index(index), stack);
    }

    @Override
    public HumanEntity getHolder() {
        return player;
    }

    @Override
    public InventoryHolder getHolder(boolean useSnapshot) {
        return player;
    }

    @Override
    public List<HumanEntity> getViewers() {
        return NmsBridge.containerViewers(slots);
    }

    @Override
    public int getHeldItemSlot() {
        return slots.getSelectedSlot();
    }

    @Override
    public void setHeldItemSlot(int slot) {
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("Slot is not between 0 and 8 inclusive");
        }
        slots.setSelectedSlot(slot);
    }
}
