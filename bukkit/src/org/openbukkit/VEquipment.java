// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The equipment of a living entity that is not a player (players' equipment is their inventory):
 * its slots as {@code /item} names them, the drop chances from its NBT {@code drop_chances}.
 */
public abstract class VEquipment implements EntityEquipment, VItemStack.Slots {
    /** Vanilla's drop chance of a slot without its own ({@code DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE}). */
    private static final float DEFAULT_CHANCE = 0.085f;

    private VEntity entity;

    protected VEquipment() {}

    static VEquipment of(VEntity entity) {
        VEquipment e = Impl.create(VEquipment.class);
        e.entity = entity;
        return e;
    }

    /** The slot's {@code /item} name and its {@code drop_chances} key. */
    private static String[] names(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> new String[] {"weapon.mainhand", "mainhand"};
            case OFF_HAND -> new String[] {"weapon.offhand", "offhand"};
            case HEAD -> new String[] {"armor.head", "head"};
            case CHEST -> new String[] {"armor.chest", "chest"};
            case LEGS -> new String[] {"armor.legs", "legs"};
            case FEET -> new String[] {"armor.feet", "feet"};
            case BODY -> new String[] {"armor.body", "body"};
            case SADDLE -> new String[] {"saddle", "saddle"};
        };
    }

    private static int index(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> 0;
            case OFF_HAND -> 1;
            case FEET -> 2;
            case LEGS -> 3;
            case CHEST -> 4;
            case HEAD -> 5;
            case BODY -> 6;
            case SADDLE -> 7;
        };
    }

    private int read(EquipmentSlot slot, String[] snbt) {
        var state = entity.draft;
        if (state == null) return EntityApi.slot(entity.getUniqueId(), names(slot)[0], snbt);
        if (state.handle() == 0) {
            ItemStack item = state.deferredEquipment.get(slot);
            snbt[0] = item == null || item.isEmpty() ? "{}" : VItemStack.snbt(item);
            return SoulCore.status.OK;
        }
        var out = Native.scratch().alloc(Long.BYTES);
        int status = SoulEntities.prepared_slot(Native.plugin, state.prepared, index(slot), out);
        if (status == SoulCore.status.OK) {
            String text = Api.takeInventory(out.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0));
            snbt[0] = text.isEmpty() ? "{}" : text;
        }
        return status;
    }

    private int write(EquipmentSlot slot, ItemStack item) {
        var state = entity.draft;
        if (state != null && state.handle() == 0) {
            state.deferredEquipment.put(slot, item == null || item.isEmpty() ? null : item.clone());
            return SoulCore.status.OK;
        }
        String snbt = VItemStack.snbt(item);
        if (state == null) return EntityApi.setSlot(entity.getUniqueId(), names(slot)[0], snbt);
        long stack = Api.inventoryStack(snbt);
        try {
            return SoulEntities.set_prepared_slot(Native.plugin, state.prepared, index(slot), stack);
        } finally {
            Api.release(stack);
        }
    }

    @Override
    public ItemStack getItem(EquipmentSlot slot) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(entity.worldId(), () -> getItem(slot));
        }
        String[] snbt = new String[1];
        Ctx.check(read(slot, snbt), "EntityEquipment.getItem");
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        // A mirror of the slot, as Paper's: its changes write through.
        return v.isEmpty() ? v : v.mirror(this, slot.ordinal());
    }

    private String raw(EquipmentSlot slot) {
        String[] snbt = new String[1];
        return read(slot, snbt) == SoulCore.status.OK ? VItemStack.Slots.raw(VItemStack.fromSnbt(snbt[0])) : null;
    }

    @Override
    public String writeBack(int slot, VItemStack stack, String before) {
        EquipmentSlot equipment = EquipmentSlot.values()[slot];
        String now = raw(equipment);
        if (now == null || !now.equals(before) || write(equipment, stack) != SoulCore.status.OK) return null;
        return raw(equipment);
    }

    @Override
    public void setItem(EquipmentSlot slot, ItemStack item) {
        Ctx.check(write(slot, item), "EntityEquipment.setItem");
    }

    @Override
    public void setItem(EquipmentSlot slot, ItemStack item, boolean silent) {
        setItem(slot, item);
    }

    @Override
    public ItemStack getItemInMainHand() {
        return getItem(EquipmentSlot.HAND);
    }

    @Override
    public void setItemInMainHand(ItemStack item) {
        setItem(EquipmentSlot.HAND, item);
    }

    @Override
    public void setItemInMainHand(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.HAND, item);
    }

    @Override
    public ItemStack getItemInOffHand() {
        return getItem(EquipmentSlot.OFF_HAND);
    }

    @Override
    public void setItemInOffHand(ItemStack item) {
        setItem(EquipmentSlot.OFF_HAND, item);
    }

    @Override
    public void setItemInOffHand(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.OFF_HAND, item);
    }

    @Override
    @SuppressWarnings("deprecation")
    public ItemStack getItemInHand() {
        return getItem(EquipmentSlot.HAND);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setItemInHand(ItemStack item) {
        setItem(EquipmentSlot.HAND, item);
    }

    @Override
    public ItemStack getHelmet() {
        return getItem(EquipmentSlot.HEAD);
    }

    @Override
    public void setHelmet(ItemStack item) {
        setItem(EquipmentSlot.HEAD, item);
    }

    @Override
    public void setHelmet(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.HEAD, item);
    }

    @Override
    public ItemStack getChestplate() {
        return getItem(EquipmentSlot.CHEST);
    }

    @Override
    public void setChestplate(ItemStack item) {
        setItem(EquipmentSlot.CHEST, item);
    }

    @Override
    public void setChestplate(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.CHEST, item);
    }

    @Override
    public ItemStack getLeggings() {
        return getItem(EquipmentSlot.LEGS);
    }

    @Override
    public void setLeggings(ItemStack item) {
        setItem(EquipmentSlot.LEGS, item);
    }

    @Override
    public void setLeggings(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.LEGS, item);
    }

    @Override
    public ItemStack getBoots() {
        return getItem(EquipmentSlot.FEET);
    }

    @Override
    public void setBoots(ItemStack item) {
        setItem(EquipmentSlot.FEET, item);
    }

    @Override
    public void setBoots(ItemStack item, boolean silent) {
        setItem(EquipmentSlot.FEET, item);
    }

    @Override
    public ItemStack[] getArmorContents() {
        return new ItemStack[] {getBoots(), getLeggings(), getChestplate(), getHelmet()};
    }

    @Override
    public void setArmorContents(ItemStack[] items) {
        EquipmentSlot[] slots = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};
        for (int i = 0; i < slots.length; i++) {
            setItem(slots[i], items != null && i < items.length ? items[i] : null);
        }
    }

    @Override
    public void clear() {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            setItem(slot, null);
        }
    }

    @Override
    public float getDropChance(EquipmentSlot slot) {
        Map<String, Object> nbt = VEntityKinds.nbt(entity);
        if (nbt.get("drop_chances") instanceof Map<?, ?> m && m.get(names(slot)[1]) instanceof Number n) {
            return n.floatValue();
        }
        return DEFAULT_CHANCE;
    }

    @Override
    public void setDropChance(EquipmentSlot slot, float chance) {
        VEntityKinds.merge(entity, Map.of("drop_chances", Map.of(names(slot)[1], chance)));
    }

    @Override
    @SuppressWarnings("deprecation")
    public float getItemInHandDropChance() {
        return getDropChance(EquipmentSlot.HAND);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setItemInHandDropChance(float chance) {
        setDropChance(EquipmentSlot.HAND, chance);
    }

    @Override
    public float getItemInMainHandDropChance() {
        return getDropChance(EquipmentSlot.HAND);
    }

    @Override
    public void setItemInMainHandDropChance(float chance) {
        setDropChance(EquipmentSlot.HAND, chance);
    }

    @Override
    public float getItemInOffHandDropChance() {
        return getDropChance(EquipmentSlot.OFF_HAND);
    }

    @Override
    public void setItemInOffHandDropChance(float chance) {
        setDropChance(EquipmentSlot.OFF_HAND, chance);
    }

    @Override
    public float getHelmetDropChance() {
        return getDropChance(EquipmentSlot.HEAD);
    }

    @Override
    public void setHelmetDropChance(float chance) {
        setDropChance(EquipmentSlot.HEAD, chance);
    }

    @Override
    public float getChestplateDropChance() {
        return getDropChance(EquipmentSlot.CHEST);
    }

    @Override
    public void setChestplateDropChance(float chance) {
        setDropChance(EquipmentSlot.CHEST, chance);
    }

    @Override
    public float getLeggingsDropChance() {
        return getDropChance(EquipmentSlot.LEGS);
    }

    @Override
    public void setLeggingsDropChance(float chance) {
        setDropChance(EquipmentSlot.LEGS, chance);
    }

    @Override
    public float getBootsDropChance() {
        return getDropChance(EquipmentSlot.FEET);
    }

    @Override
    public void setBootsDropChance(float chance) {
        setDropChance(EquipmentSlot.FEET, chance);
    }

    @Override
    public Entity getHolder() {
        return entity;
    }
}
