// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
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

    /** The data of an entity the server does not have, removed or not added yet; null for one it has. */
    private Map<String, Object> data() {
        if (entity.removedData != null) return entity.removedData;
        var state = entity.draft;
        return state != null && state.handle() == 0 ? state.nbt : null;
    }

    private int read(EquipmentSlot slot, String[] snbt) {
        if (data() != null) return kept(slot, snbt);
        var state = entity.draft;
        if (state == null) {
            int status = EntityApi.slot(entity.getUniqueId(), names(slot)[0], snbt);
            return status != SoulCore.STATUS_OK && entity.removedNow() ? kept(slot, snbt) : status;
        }
        var out = Native.scratch().alloc(Long.BYTES);
        int status = SoulEntities.prepared_slot(Native.plugin, state.prepared, index(slot), out);
        if (status == SoulCore.STATUS_OK) {
            String text = Api.takeInventory(out.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0));
            snbt[0] = text.isEmpty() ? "{}" : text;
        }
        return status;
    }

    /**
     * A slot of an entity the server does not have, from its data: Paper's removed entity keeps its
     * equipment, and one not added yet spawns with it.
     * Never the server's (an entity loaded again under the same UUID is another one).
     */
    private int kept(EquipmentSlot slot, String[] snbt) {
        Map<String, Object> data = data();
        synchronized (data) {
            Object item = data.get("equipment") instanceof Map<?, ?> m ? m.get(names(slot)[1]) : null;
            snbt[0] = item instanceof Map<?, ?> i && !i.isEmpty() ? Snbt.write(item) : "{}";
        }
        return SoulCore.STATUS_OK;
    }

    /** Sets a slot of an entity the server does not have in its data only: nothing reaches a world by it. */
    @SuppressWarnings("unchecked")
    private int keep(EquipmentSlot slot, String snbt) {
        Map<String, Object> data = data();
        synchronized (data) {
            Map<String, Object> equipment = data.get("equipment") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m
                    : new java.util.LinkedHashMap<>();
            data.put("equipment", equipment);
            Map<String, Object> item = Snbt.compound(snbt);
            if (item.isEmpty()) {
                equipment.remove(names(slot)[1]);
            } else {
                equipment.put(names(slot)[1], item);
            }
        }
        return SoulCore.STATUS_OK;
    }

    private int write(EquipmentSlot slot, ItemStack item) {
        String snbt = VItemStack.snbt(item);
        UnloadedEntities.change(entity, live -> live.getEquipment().setItem(slot, item));
        if (data() != null) return keep(slot, snbt);
        long stack = Api.inventoryStack(snbt);
        try {
            return write(slot, item, stack);
        } finally {
            Api.release(stack);
        }
    }

    /** Writes {@code stack}, the handle of {@code item}, into a slot of an entity that is there. */
    private int write(EquipmentSlot slot, ItemStack item, long stack) {
        var state = entity.draft;
        if (state == null) {
            int status = EntityApi.setSlot(entity.getUniqueId(), names(slot)[0], stack);
            return status != SoulCore.STATUS_OK && entity.removedNow() ? keep(slot, VItemStack.snbt(item)) : status;
        }
        return SoulEntities.set_prepared_slot(Native.plugin, state.prepared, index(slot), stack);
    }

    /** A copy of the slot's stack, as Paper's: changes of it stay out of the slot ({@link #live}). */
    @Override
    public ItemStack getItem(EquipmentSlot slot) {
        return stack(slot);
    }

    private VItemStack stack(EquipmentSlot slot) {
        String[] snbt = new String[1];
        Ctx.check(read(slot, snbt), "EntityEquipment.getItem");
        return VItemStack.fromSnbt(snbt[0]);
    }

    /**
     * The stack in a slot of {@code who} whose changes write through, where Paper hands out the
     * entity's own stack (a player's always is).
     */
    static ItemStack live(LivingEntity who, EquipmentSlot slot) {
        EntityEquipment equipment = who.getEquipment();
        if (!(equipment instanceof VEquipment e)) return equipment.getItem(slot);
        VItemStack v = e.stack(slot);
        return v.isEmpty() ? v : v.mirror(e, slot.ordinal());
    }

    private String raw(EquipmentSlot slot) {
        String[] snbt = new String[1];
        return read(slot, snbt) == SoulCore.STATUS_OK ? VItemStack.Slots.raw(VItemStack.fromSnbt(snbt[0])) : null;
    }

    @Override
    public String writeBack(int slot, VItemStack stack, String before) {
        EquipmentSlot equipment = EquipmentSlot.values()[slot];
        String now = raw(equipment);
        if (now == null || !now.equals(before)) return null;
        return WornItem.change(
                entity, equipment, () -> write(equipment, stack) == SoulCore.STATUS_OK ? raw(equipment) : null);
    }

    @Override
    public void setItem(EquipmentSlot slot, ItemStack item) {
        WornItem.replace(entity, slot);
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
        VItemStack[] stacks = VInventory.copies(items, slots.length);
        if (entity.removedData != null) {
            for (int i = 0; i < slots.length; i++) setItem(slots[i], stacks[i]);
            return;
        }
        VInventory.withHandles(
                stacks, (i, handle) -> Ctx.check(write(slots[i], stacks[i], handle), "EntityEquipment.setItem"));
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
        UnloadedEntities.change(entity, live -> live.getEquipment().setDropChance(slot, chance));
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
