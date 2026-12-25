// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The item of a durability event while its handlers run. On Paper it is the stack object of the
 * slot: a change of it (of the event's item or of the slot's stack in place) stays in the slot and
 * wears with the item, while a stack a handler writes over the slot stays as it is and the old one
 * wears in no slot. Here the handlers have copies: this notes which of the two happened to the slot
 * and gives it what is left at the end.
 */
final class WornItem implements VItemStack.Slots {
    private static final EquipmentSlot[] SLOTS = {
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET,
        EquipmentSlot.BODY,
        EquipmentSlot.SADDLE,
        EquipmentSlot.HAND,
        EquipmentSlot.OFF_HAND
    };

    private final VEntity who;
    /** The stack the handlers get. */
    private final ItemStack handed;
    /** The item before the event ({@link VItemStack#rawSnbt}). */
    private final String item;
    /** The item of an event around this one (a handler that makes another item wear). */
    private final WornItem outer;
    /** Its slot, null while no handler wrote a slot it could be in ({@link #find}). */
    private EquipmentSlot slot;
    /** A handler wrote another stack over the slot. */
    private boolean replaced;
    /** What the handlers made of the item in its slot; null while it is unchanged. */
    private String changed;

    private WornItem(VEntity who, ItemStack item, EquipmentSlot slot) {
        this.who = who;
        this.handed = item;
        this.item = VItemStack.Slots.raw(VItemStack.view(item));
        this.slot = slot;
        this.outer = who.worn;
        who.worn = this;
    }

    /** The event of {@code item}, which {@code who} holds or wears ({@code slot} null: wherever), starts; null for what has no slots. */
    static WornItem begin(Object who, ItemStack item, EquipmentSlot slot) {
        if (!(who instanceof VEntity e) || !(who instanceof LivingEntity)) {
            return null;
        }
        WornItem worn = new WornItem(e, item, slot);
        VItemStack.view(item).mirror(worn, 0);
        return worn;
    }

    /** The event ended. */
    void end() {
        who.worn = outer;
    }

    private String read(EquipmentSlot s) {
        return VItemStack.Slots.raw(
                VItemStack.view(((LivingEntity) who).getEquipment().getItem(s)));
    }

    /** Looks for the slot of the item before the first write of one it could be in. */
    private void find() {
        if (slot != null || replaced) {
            return;
        }
        for (EquipmentSlot s : SLOTS) {
            if ((who instanceof Player && (s == EquipmentSlot.BODY || s == EquipmentSlot.SADDLE))
                    || !read(s).equals(item)) {
                continue;
            }
            slot = s;
            return;
        }
        replaced = true;
    }

    /** The slot of an entity's inventory index as {@link VPlayerInventory} counts them, null for one that nothing wears in. */
    private static EquipmentSlot slot(VPlayerInventory inventory, int index) {
        return switch (index) {
            case VHumanInventory.MAIN_HAND -> EquipmentSlot.HAND;
            case 36 -> EquipmentSlot.FEET;
            case 37 -> EquipmentSlot.LEGS;
            case 38 -> EquipmentSlot.CHEST;
            case 39 -> EquipmentSlot.HEAD;
            case 40 -> EquipmentSlot.OFF_HAND;
            default -> index < 9 && index == inventory.getHeldItemSlot() ? EquipmentSlot.HAND : null;
        };
    }

    /** A handler writes a stack into a slot of the player: another stack takes the item's place. */
    static void replace(VEntity who, VPlayerInventory inventory, int index) {
        if (who.worn != null) {
            replace(who, slot(inventory, index));
        }
    }

    static void replace(VEntity who, EquipmentSlot at) {
        for (WornItem w = who.worn; w != null && at != null; w = w.outer) {
            w.find();
            if (w.slot == at) {
                w.replaced = true;
            }
        }
    }

    /** A handler changes a slot's stack in place with {@code write}, which answers what the slot holds then. */
    static String change(
            VEntity who, VPlayerInventory inventory, int index, java.util.function.Supplier<String> write) {
        return who.worn == null ? write.get() : change(who, slot(inventory, index), write);
    }

    static String change(VEntity who, EquipmentSlot at, java.util.function.Supplier<String> write) {
        WornItem w = who.worn;
        if (w == null || at == null) {
            return write.get();
        }
        w.find();
        boolean live = w.slot == at && !w.replaced;
        String now = write.get();
        if (live) {
            w.replaced = false;
            w.changed = now;
        }
        return now;
    }

    /** The event's item changed: so does the stack in its slot, unless another one is there. */
    @Override
    public String writeBack(int index, VItemStack stack, String before) {
        find();
        if (replaced || !(VEquipment.live((LivingEntity) who, slot) instanceof ItemStack now)) {
            return null;
        }
        VItemStack live = VItemStack.view(now);
        return live.owner() == null ? null : live.owner().writeBack(live.ownerSlot(), stack, before);
    }

    /** Whether this is the event of {@code stack}. */
    boolean wears(ItemStack stack) {
        return stack == handed;
    }

    /** The stack that wears: {@code stack}, or what the handlers made of it in its slot. */
    ItemStack live(ItemStack stack) {
        return changed == null ? stack : VItemStack.fromSnbt(changed);
    }

    /** Whether the slot still holds the item, as the handlers left it. */
    boolean stays() {
        return !replaced && read(slot).equals(changed == null ? item : changed);
    }

    private static int most(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.isUnbreakable()) {
            return 0;
        }
        return meta instanceof Damageable d && d.hasMaxDamage()
                ? d.getMaxDamage()
                : stack.getType().getMaxDurability();
    }

    private static int lost(ItemStack stack) {
        return stack.getItemMeta() instanceof Damageable d ? d.getDamage() : 0;
    }

    /** {@code stack} with this damage. */
    static ItemStack damaged(ItemStack stack, int damage) {
        if (stack.getItemMeta() instanceof Damageable meta) {
            meta.setDamage(damage);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** A broken item as Paper's break event has it: at its most damage. */
    static ItemStack broken(ItemStack stack) {
        return damaged(stack.clone(), most(stack));
    }

    /**
     * Ends the event of an item the server wears by {@code damage}: gives the slot the item the
     * handlers changed as it is after that. Returns the damage with which the server's item, the
     * one before the event, ends the same way.
     */
    int settle(int damage, boolean cancelled) {
        try {
            return left(damage, cancelled);
        } finally {
            end();
        }
    }

    private int left(int damage, boolean cancelled) {
        who.breaking = null;
        if (cancelled || changed == null || !stays()) {
            return damage;
        }
        VItemStack stack = VItemStack.fromSnbt(changed);
        int most = stack.isEmpty() ? 0 : most(stack);
        if (most <= 0) {
            return 0;
        }
        ItemStack old = VItemStack.fromSnbt(item);
        long now = Math.max(0, (long) lost(stack) + damage);
        var equipment = ((LivingEntity) who).getEquipment();
        if (now >= most) {
            equipment.setItem(slot, null);
            who.breaking = VItemStack.view(damaged(stack, most));
            return most(old) - lost(old);
        }
        equipment.setItem(slot, damaged(stack, (int) now));
        return (int) Math.min(now, most(old) - 1L) - lost(old);
    }
}
