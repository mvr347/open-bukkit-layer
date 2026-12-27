// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Entity inventories backed by the server's container slots or {@code mob.inventory.<n>}.
 */
public abstract class VMobInventory extends VInventory {
    private static final MethodHandle NEW = Impl.constructor(VMobInventory.class, Entity.class);
    private final NativeBatch.Holder container;

    private final Entity mob;

    protected VMobInventory(Entity mob) {
        this.mob = mob;
        container = mob instanceof org.bukkit.entity.ChestBoat || mob instanceof org.bukkit.entity.Minecart
                ? NativeBatch.Holder.entity(mob.getUniqueId())
                : null;
    }

    static VMobInventory create(Entity mob) {
        try {
            return (VMobInventory) NEW.invokeExact(mob);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    VItemStack slot(int index) {
        if (UnloadedEntities.left(mob) && container != null) return held(keptStacks(), index, index);
        if (container != null) return held(NativeBatch.stacks(container, index, 1), 0, index);
        String[] snbt = new String[1];
        if (!read(index, snbt)) {
            return null;
        }
        if ("{}".equals(snbt[0])) return null;
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        return v.isEmpty() ? null : v.mirror(this, index);
    }

    private VItemStack held(VItemStack[] read, int at, int index) {
        return read == null || read[at] == null || read[at].isEmpty() ? null : read[at].mirror(this, index);
    }

    /** The stacks a container entity had when it left with its chunk ({@code Items}) and what plugins put since. */
    private VItemStack[] keptStacks() {
        VItemStack[] out = new VItemStack[getSize()];
        for (Object o : keptItems()) {
            if (o instanceof java.util.Map<?, ?> item
                    && item.get("Slot") instanceof Number slot
                    && slot.intValue() >= 0
                    && slot.intValue() < out.length) {
                java.util.Map<Object, Object> stack = new LinkedHashMap<>(item);
                stack.remove("Slot");
                out[slot.intValue()] = VItemStack.fromSnbt(Snbt.write(stack));
            }
        }
        return out;
    }

    private List<Object> keptItems() {
        return VEntityKinds.nbt(mob).get("Items") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    private void keep(int index, VItemStack stack) {
        List<Object> items = keptItems();
        items.removeIf(
                o -> o instanceof java.util.Map<?, ?> m && m.get("Slot") instanceof Number n && n.intValue() == index);
        if (stack != null && !stack.isEmpty()) {
            java.util.Map<String, Object> item = new LinkedHashMap<>(Snbt.compound(stack.toSnbt()));
            item.put("Slot", (byte) index);
            items.add(item);
        }
        VEntityKinds.merge(mob, "Items", items);
    }

    /** A container entity rolls its loot table here ({@code ContainerEntity.getChestVehicleItem}), nowhere else. */
    @Override
    public org.bukkit.inventory.ItemStack getItem(int index) {
        if (container == null || UnloadedEntities.left(mob)) return super.getItem(index);
        return held(NativeBatch.rolledStacks(container, index, 1), 0, index);
    }

    @Override
    public org.bukkit.inventory.ItemStack[] getContents() {
        if (container == null) return super.getContents();
        org.bukkit.inventory.ItemStack[] out = new org.bukkit.inventory.ItemStack[contentsSize()];
        VItemStack[] read = UnloadedEntities.left(mob) ? keptStacks() : NativeBatch.stacks(container, 0, out.length);
        for (int i = 0; read != null && i < out.length; i++) {
            if (read[i] != null && !read[i].isEmpty()) out[i] = read[i].mirror(this, i);
        }
        return out;
    }

    @Override
    void put(int index, VItemStack stack) {
        UnloadedEntities.change(
                mob, live -> ((VMobInventory) ((InventoryHolder) live).getInventory()).put(index, stack));
        if (container != null && UnloadedEntities.left(mob)) {
            keep(index, stack);
            return;
        }
        if (container != null) {
            Ctx.check(
                    NativeBatch.setSlots(container, index, new org.bukkit.inventory.ItemStack[] {stack}),
                    "Inventory.setItem");
            return;
        }
        String snbt = stack == null ? "{}" : stack.toSnbt();
        if (!outside()) {
            int status = EntityApi.setSlot(mob.getUniqueId(), "mob.inventory." + index, snbt);
            if (status == SoulCore.STATUS_OK || !((VEntity) mob).removedNow()) {
                Ctx.check(status, "Inventory.setItem");
                return;
            }
        }
        List<Object> items = items();
        while (items.size() <= index) {
            items.add(new LinkedHashMap<String, Object>());
        }
        items.set(index, Snbt.compound(snbt));
        VEntityKinds.merge(mob, "Inventory", items);
    }

    /** Reads a slot as SNBT; false when the mob is not there to read. */
    private boolean read(int index, String[] snbt) {
        if (!outside()) {
            if (EntityApi.slot(mob.getUniqueId(), "mob.inventory." + index, snbt) == SoulCore.STATUS_OK) {
                return true;
            }
            if (!((VEntity) mob).removedNow()) {
                return false;
            }
        }
        List<Object> items = items();
        snbt[0] = index < items.size() ? Snbt.write(items.get(index)) : "{}";
        return true;
    }

    /**
     * Whether the mob is in no world: removed (its kept data answers, as Paper's removed entity
     * keeps its inventory) or not spawned yet. Then its data has the stacks.
     */
    private boolean outside() {
        return ((VEntity) mob).removedData != null || VEntityKinds.detached(mob) != null;
    }

    /** The stacks of the mob's data ({@code InventoryCarrier.writeInventoryToTag}). */
    private List<Object> items() {
        return VEntityKinds.nbt(mob).get("Inventory") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    /**
     * Puts the stacks of a mob's saved {@code Inventory}, which leaves out the empty slots, back in
     * their slots: {@code data} answers for the mob's inventory once the mob is gone.
     */
    static void keepSlots(Object mob, java.util.Map<String, Object> data) {
        if (!(mob instanceof InventoryHolder h)
                || !(data.get("Inventory") instanceof List<?> l)
                || l.isEmpty()
                || !(h.getInventory() instanceof VMobInventory inventory)
                || inventory.container != null) {
            return;
        }
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < inventory.getSize(); i++) {
            String[] snbt = new String[1];
            if (!inventory.read(i, snbt)) return;
            items.add(Snbt.compound(snbt[0]));
        }
        data.put("Inventory", items);
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (UnloadedEntities.left(mob)) {
            for (int i = 0; i < stacks.length; i++) put(first + i, stacks[i]);
            return;
        }
        if (container != null) {
            Ctx.check(NativeBatch.setSlots(container, first, stacks), "Inventory.setItem");
            return;
        }
        withHandles(
                stacks,
                (i, handle) -> Ctx.check(
                        EntityApi.setSlot(mob.getUniqueId(), "mob.inventory." + (first + i), handle),
                        "Inventory.setItem"));
    }

    /** A container entity (a chest or hopper minecart, a chest boat) with a menu of its own, else null. */
    Entity containerEntity() {
        return container != null ? mob : null;
    }

    @Override
    public int getSize() {
        if (mob instanceof org.bukkit.entity.Allay) return 1;
        if (mob instanceof org.bukkit.entity.Pillager) return 5;
        if (container == null) return 8;
        return mob instanceof org.bukkit.entity.minecart.HopperMinecart ? 5 : 27;
    }

    /** Paper gives only villagers' and container entities' inventories a holder (and so a location). */
    @Override
    public InventoryHolder getHolder() {
        if (container == null && !(mob instanceof org.bukkit.entity.AbstractVillager)) return null;
        return mob instanceof InventoryHolder h ? h : null;
    }

    @Override
    public InventoryHolder getHolder(boolean useSnapshot) {
        return getHolder();
    }

    @Override
    public List<HumanEntity> getViewers() {
        return VPlayerMenus.entityViewers(this);
    }

    @Override
    public InventoryType getType() {
        return mob instanceof org.bukkit.entity.minecart.HopperMinecart ? InventoryType.HOPPER : InventoryType.CHEST;
    }
}
