// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.List;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player's ender chest: 27 slots read from and written to the server ({@code enderchest.<n>}). */
public abstract class VEnderChest extends VInventory {
    private static final MethodHandle NEW = Impl.constructor(VEnderChest.class, VPlayer.class);

    private final VPlayer player;

    protected VEnderChest(VPlayer player) {
        this.player = player;
    }

    static VEnderChest create(VPlayer player) {
        try {
            return (VEnderChest) NEW.invokeExact(player);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    static final int SIZE = 27;

    static String slotName(int index) {
        return "enderchest." + index;
    }

    @Override
    VItemStack slot(int index) {
        if (index < 0 || index >= SIZE) {
            // as Paper: a slot past either end is empty
            return null;
        }
        String last = player.finalSlot(slotName(index));
        if (last != null) {
            // the contents when the session ended, as Paper's player object after the quit keeps them
            return VPlayerInventory.kept(last);
        }
        String[] snbt = new String[1];
        int status = player.there()
                ? EntityApi.slot(player.getUniqueId(), slotName(index), snbt)
                : SoulCore.STATUS_NOT_FOUND;
        if (status == SoulCore.STATUS_NOT_FOUND) {
            // the read waited for the world while the player quit
            last = player.finalSlot(slotName(index));
            if (last != null) return VPlayerInventory.kept(last);
            player.requireSession();
        }
        MenuStates.checkInventory(status, "EnderChest.getItem");
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        return v.isEmpty() ? null : v.mirror(this, index);
    }

    @Override
    VItemStack[] together() {
        return Ctx.mine() || player.answersKept() || !player.there()
                ? null
                : NativeBatch.enderChest(player.getUniqueId(), SIZE);
    }

    @Override
    void put(int index, VItemStack stack) {
        if (index < 0 || index >= SIZE) {
            // as Paper: writing past either end fails
            throw new ArrayIndexOutOfBoundsException(index);
        }
        if (player.keepLoginSlot(slotName(index), stack == null ? "{}" : stack.toSnbt())) return;
        player.requireSession();
        MenuStates.checkInventory(
                EntityApi.setSlot(player.getUniqueId(), slotName(index), stack == null ? "{}" : stack.toSnbt()),
                "Inventory.setItem");
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (player.loggingIn()) {
            for (int i = 0; i < stacks.length; i++) put(first + i, stacks[i]);
            return;
        }
        player.requireSession();
        withHandles(
                stacks,
                (i, handle) -> MenuStates.checkInventory(
                        EntityApi.setSlot(player.getUniqueId(), slotName(first + i), handle), "Inventory.setItem"));
    }

    @Override
    public int getSize() {
        return SIZE;
    }

    @Override
    public InventoryHolder getHolder() {
        return player;
    }

    @Override
    public InventoryHolder getHolder(boolean useSnapshot) {
        return player;
    }

    /**
     * As Paper: the ender chest inventory is no block's and no entity's; null unless the player
     * opened it at an ender chest block (whose location this layer does not know yet).
     */
    @Override
    public org.bukkit.Location getLocation() {
        return null;
    }

    @Override
    public List<HumanEntity> getViewers() {
        List<HumanEntity> viewers = new java.util.ArrayList<>();
        for (VPlayer p : Layer.server.players.values())
            if (p.eventTop == this || p.openView != null && p.openView.top == this) viewers.add(p);
        return viewers;
    }

    @Override
    public InventoryType getType() {
        return InventoryType.ENDER_CHEST;
    }
}
