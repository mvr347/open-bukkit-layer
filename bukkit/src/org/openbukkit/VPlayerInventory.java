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

    static {
        for (int i = 0; i < 36; i++) {
            SLOTS[i] = "container." + i;
        }
        System.arraycopy(EQUIPMENT, 0, SLOTS, 36, EQUIPMENT.length);
    }

    private final VPlayer player;
    private final java.util.concurrent.atomic.AtomicReferenceArray<String> cachedSlots =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(SLOTS.length + 1);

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

    private static boolean packetOrEventThread() {
        return Events.depth > 0 || Thread.currentThread().getName().startsWith("soulshale-net");
    }

    private static int cacheIndex(int index) {
        return index == MAIN_HAND ? SLOTS.length : (index >= 0 && index < SLOTS.length ? index : -1);
    }

    /** The stack in a slot as a mirror of it ({@link #MAIN_HAND}: the selected one), null when empty. */
    private VItemStack read(int index) {
        if (Ctx.asyncTask()) return player.live(() -> read(index));
        player.requireSession();
        String slot = name(index);
        String[] snbt = new String[1];
        int status = EntityApi.slot(player.getUniqueId(), slot, snbt);
        int ci = cacheIndex(index);
        if (status == org.openbukkit.abi.SoulCore.status.WRONG_OWNER && (packetOrEventThread() || !Ctx.mine())
                || status == org.openbukkit.abi.SoulCore.status.INVALID_ARGUMENT) {
            PerfMonitor.recordWrongOwnerDefer("VPlayerInventory.read");
            String cachedSnbt = ci >= 0 ? cachedSlots.get(ci) : null;
            if (cachedSnbt != null) {
                VItemStack cached = VItemStack.fromSnbt(cachedSnbt);
                return cached.isEmpty() ? null : cached;
            }
            return null;
        }
        MenuStates.checkInventory(status, "PlayerInventory.getItem");
        if (ci >= 0) {
            cachedSlots.set(ci, snbt[0]);
        }
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        return v.isEmpty() ? null : v.mirror(this, index);
    }

    @Override
    VItemStack slot(int index) {
        // as Vanilla's inventory: a slot past its end is empty
        return index >= SLOTS.length && index != MAIN_HAND ? null : read(index);
    }

    @Override
    public ItemStack[] getContents() {
        return Ctx.asyncTask() ? player.live(super::getContents) : super.getContents();
    }

    @Override
    void put(int index, VItemStack stack) {
        if (index >= SLOTS.length && index != MAIN_HAND) {
            // as Paper: reading past the end is empty, writing fails
            throw new ArrayIndexOutOfBoundsException(index);
        }
        player.requireSession();
        String slot = name(index);
        String snbt = VItemStack.snbt(stack);
        int ci = cacheIndex(index);
        if (ci >= 0) {
            cachedSlots.set(ci, snbt);
        }
        int status = EntityApi.setSlot(player.getUniqueId(), slot, snbt);
        if (status == org.openbukkit.abi.SoulCore.status.WRONG_OWNER && packetOrEventThread()) {
            int worldId = player.worldId();
            Layer.server.scheduler.onWorld(worldId, () -> {
                if (player.isOnline()) {
                    EntityApi.setSlot(player.getUniqueId(), slot, snbt);
                }
            });
            return;
        }
        MenuStates.checkInventory(status, "PlayerInventory.setItem");
    }

    @Override
    public Player getHolder() {
        return player;
    }

    @Override
    public org.bukkit.inventory.InventoryHolder getHolder(boolean useSnapshot) {
        return player;
    }

    @Override
    public List<HumanEntity> getViewers() {
        List<HumanEntity> viewers = new java.util.ArrayList<>();
        viewers.add(player);
        for (VPlayer p : Layer.server.players.values())
            if (p != player && p.openView != null && p.openView.top == this) viewers.add(p);
        return viewers;
    }

    @Override
    public int getHeldItemSlot() {
        if (Ctx.asyncTask()) return player.live(this::getHeldItemSlot);
        player.requireSession();
        Native.scratch();
        int[] status = new int[1];
        double slot = Api.prop(player.getUniqueId(), SoulEntities.prop.PLAYER_SELECTED_SLOT, status);
        if (status[0] == org.openbukkit.abi.SoulCore.status.OK) {
            int s = (int) slot;
            player.heldSlot = s;
            return s;
        }
        if (status[0] == org.openbukkit.abi.SoulCore.status.NOT_FOUND) {
            ItemStack hand = slot(MAIN_HAND);
            int cached = player.heldSlot;
            if (cached >= 0 && cached <= 8 && java.util.Objects.equals(hand, slot(cached))) {
                return cached;
            }
            for (int i = 0; i < 9; i++) {
                if (java.util.Objects.equals(hand, slot(i))) {
                    player.heldSlot = i;
                    return i;
                }
            }
            if (cached >= 0 && cached <= 8) return cached;
            return 0;
        }
        if (status[0] == org.openbukkit.abi.SoulCore.status.WRONG_OWNER && packetOrEventThread()) {
            int cached = player.heldSlot;
            return cached >= 0 && cached <= 8 ? cached : 0;
        }
        MenuStates.checkInventory(status[0], "PlayerInventory.getHeldItemSlot");
        return (int) slot;
    }

    @Override
    public void setHeldItemSlot(int slot) {
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("Slot is not between 0 and 8 inclusive");
        }
        player.requireSession();
        Native.scratch();
        int status = Api.setProp(player.getUniqueId(), SoulEntities.prop.PLAYER_SELECTED_SLOT, slot);
        if (status == org.openbukkit.abi.SoulCore.status.WRONG_OWNER && packetOrEventThread()) {
            int worldId = player.worldId();
            Layer.server.scheduler.onWorld(worldId, () -> {
                if (player.isOnline()) {
                    Api.setProp(player.getUniqueId(), SoulEntities.prop.PLAYER_SELECTED_SLOT, slot);
                }
            });
            player.heldSlot = slot;
            return;
        }
        MenuStates.checkInventory(status, "PlayerInventory.setHeldItemSlot");
        player.heldSlot = slot;
    }
}
