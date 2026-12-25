// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * The inventory of a human entity in Bukkit's slot order (0–8 hotbar, 9–35 main, 36–39 boots to
 * helmet, 40 off hand, 41 body, 42 saddle: Vanilla's {@code Inventory.EQUIPMENT_SLOT_MAPPING}),
 * which is its equipment too, as in CraftBukkit. The kinds say where each slot is kept.
 */
public abstract class VHumanInventory extends VInventory
        implements PlayerInventory, org.bukkit.inventory.EntityEquipment {
    /** The slot number of the selected hotbar slot ({@code weapon.mainhand}) for mirrors. */
    static final int MAIN_HAND = -1;
    /** The {@code /item} names of slots 36 to 42. */
    static final String[] EQUIPMENT = {
        "armor.feet", "armor.legs", "armor.chest", "armor.head", "weapon.offhand", "armor.body", "saddle"
    };

    protected VHumanInventory() {}

    @Override
    int storageSize() {
        return 36;
    }

    @Override
    public int getSize() {
        return 43;
    }

    @Override
    public InventoryType getType() {
        return InventoryType.PLAYER;
    }

    private ItemStack orAir(VItemStack v) {
        return v == null ? VItemStack.empty() : v;
    }

    @Override
    public ItemStack[] getArmorContents() {
        return new ItemStack[] {getItem(36), getItem(37), getItem(38), getItem(39)};
    }

    @Override
    public void setArmorContents(ItemStack[] items) {
        putAll(36, copies(items, 4));
    }

    @Override
    public ItemStack[] getExtraContents() {
        return new ItemStack[] {getItem(40), getItem(41), getItem(42)};
    }

    @Override
    public void setExtraContents(ItemStack[] items) {
        putAll(40, copies(items, 3));
    }

    @Override
    public ItemStack getHelmet() {
        return orAir(slot(39));
    }

    @Override
    public ItemStack getChestplate() {
        return orAir(slot(38));
    }

    @Override
    public ItemStack getLeggings() {
        return orAir(slot(37));
    }

    @Override
    public ItemStack getBoots() {
        return orAir(slot(36));
    }

    @Override
    public void setHelmet(ItemStack item) {
        setItem(39, item);
    }

    @Override
    public void setChestplate(ItemStack item) {
        setItem(38, item);
    }

    @Override
    public void setLeggings(ItemStack item) {
        setItem(37, item);
    }

    @Override
    public void setBoots(ItemStack item) {
        setItem(36, item);
    }

    static int index(EquipmentSlot slot) {
        return switch (slot) {
            case FEET -> 36;
            case LEGS -> 37;
            case CHEST -> 38;
            case HEAD -> 39;
            case OFF_HAND -> 40;
            case BODY -> 41;
            case SADDLE -> 42;
            default -> -1;
        };
    }

    @Override
    public void setItem(EquipmentSlot slot, ItemStack item) {
        if (slot == EquipmentSlot.HAND) {
            setItemInMainHand(item);
        } else if (index(slot) >= 0) {
            setItem(index(slot), item);
        } else {
            throw new IllegalArgumentException("Not a player slot: " + slot);
        }
    }

    // ----- EntityEquipment (as CraftBukkit, a player's equipment is its inventory)

    @Override
    public void setItem(EquipmentSlot slot, ItemStack item, boolean silent) {
        setItem(slot, item);
    }

    @Override
    public void setItemInMainHand(ItemStack item, boolean silent) {
        setItemInMainHand(item);
    }

    @Override
    public void setItemInOffHand(ItemStack item, boolean silent) {
        setItemInOffHand(item);
    }

    @Override
    public void setHelmet(ItemStack item, boolean silent) {
        setHelmet(item);
    }

    @Override
    public void setChestplate(ItemStack item, boolean silent) {
        setChestplate(item);
    }

    @Override
    public void setLeggings(ItemStack item, boolean silent) {
        setLeggings(item);
    }

    @Override
    public void setBoots(ItemStack item, boolean silent) {
        setBoots(item);
    }

    /** A player always drops its items. */
    @Override
    public float getDropChance(EquipmentSlot slot) {
        return 1.0f;
    }

    @Override
    public void setDropChance(EquipmentSlot slot, float chance) {
        throw new IllegalArgumentException("Cannot set drop chance for non-Mob entity");
    }

    @Override
    public float getItemInHandDropChance() {
        return 1.0f;
    }

    @Override
    public void setItemInHandDropChance(float chance) {
        setDropChance(EquipmentSlot.HAND, chance);
    }

    @Override
    public float getItemInMainHandDropChance() {
        return 1.0f;
    }

    @Override
    public void setItemInMainHandDropChance(float chance) {
        setDropChance(EquipmentSlot.HAND, chance);
    }

    @Override
    public float getItemInOffHandDropChance() {
        return 1.0f;
    }

    @Override
    public void setItemInOffHandDropChance(float chance) {
        setDropChance(EquipmentSlot.OFF_HAND, chance);
    }

    @Override
    public float getHelmetDropChance() {
        return 1.0f;
    }

    @Override
    public void setHelmetDropChance(float chance) {
        setDropChance(EquipmentSlot.HEAD, chance);
    }

    @Override
    public float getChestplateDropChance() {
        return 1.0f;
    }

    @Override
    public void setChestplateDropChance(float chance) {
        setDropChance(EquipmentSlot.CHEST, chance);
    }

    @Override
    public float getLeggingsDropChance() {
        return 1.0f;
    }

    @Override
    public void setLeggingsDropChance(float chance) {
        setDropChance(EquipmentSlot.LEGS, chance);
    }

    @Override
    public float getBootsDropChance() {
        return 1.0f;
    }

    @Override
    public void setBootsDropChance(float chance) {
        setDropChance(EquipmentSlot.FEET, chance);
    }

    @Override
    public ItemStack getItem(EquipmentSlot slot) {
        if (slot == EquipmentSlot.HAND) {
            return getItemInMainHand();
        }
        if (index(slot) < 0) {
            throw new IllegalArgumentException("Not a player slot: " + slot);
        }
        return orAir(slot(index(slot)));
    }

    @Override
    public ItemStack getItemInMainHand() {
        return orAir(slot(MAIN_HAND));
    }

    @Override
    public void setItemInMainHand(ItemStack item) {
        put(MAIN_HAND, item == null || item.isEmpty() ? null : VItemStack.of(item));
    }

    @Override
    public ItemStack getItemInOffHand() {
        return orAir(slot(40));
    }

    @Override
    public void setItemInOffHand(ItemStack item) {
        setItem(40, item);
    }

    @Override
    @SuppressWarnings("deprecation")
    public ItemStack getItemInHand() {
        return getItemInMainHand();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setItemInHand(ItemStack stack) {
        setItemInMainHand(stack);
    }
}
