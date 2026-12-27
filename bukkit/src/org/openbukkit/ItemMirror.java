// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

/**
 * The stack of an item entity as Paper's {@code Item.getItemStack} hands it out: a mirror, whose
 * changes the entity has at once. A change is written only while the entity still holds what the
 * mirror held before: after a merge, a partial pickup or {@code setItemStack} the mirror is
 * detached, so a stack from before never comes back.
 */
record ItemMirror(Item item) implements VItemStack.Slots {
    static ItemStack of(Item item) {
        VItemStack stack = read(item);
        return stack.isEmpty() ? stack : stack.mirror(new ItemMirror(item), 0);
    }

    /** What the entity holds, as plugins see it now. */
    private static VItemStack read(Item item) {
        VItemStack stack =
                VItemStack.view(VEntityKinds.item(VEntityKinds.nbt(item).get("Item")));
        Pickup pickup = Pickup.of(item);
        if (pickup != null && !stack.isEmpty()) stack.setAmount(pickup.shown);
        return stack;
    }

    @Override
    public String writeBack(int slot, VItemStack stack, String before) {
        String now = VItemStack.Slots.raw(stack);
        if (now.equals(before)) return before;
        if (!Ctx.mine() && ((VEntity) item).removedData == null && VEntityKinds.detached(item) == null) {
            // Comparing and writing are two calls, between which only the main thread lets no tick run.
            VItemStack changed = stack.clone();
            Layer.server.scheduler.onMain(() -> write(changed, before));
            return now;
        }
        return write(stack, before);
    }

    private String write(VItemStack stack, String before) {
        try {
            if (!VItemStack.Slots.raw(read(item)).equals(before)) return null;
            Pickup pickup = Pickup.of(item);
            if (pickup == null) {
                set(item, stack);
            } else {
                pickup.change(stack);
            }
            return VItemStack.Slots.raw(read(item));
        } catch (IllegalStateException e) {
            if (Ctx.wrongPhase(e) || VEntityBase.there(item)) throw e;
            return null; // the entity is gone: as on Paper, only the plugin's stack changes
        }
    }

    /** Gives the entity another stack ({@code ItemEntity.setItem}). */
    static void set(Item item, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            // Paper empties the item entity; it goes with its next tick.
            VEntityKinds.merge(item, Map.of("Item", new LinkedHashMap<String, Object>()));
            if (item instanceof VEntity v && v.queuedSpawn() instanceof Map<String, Object> spawn) {
                spawn.put("Item", Map.of());
            }
            return;
        }
        VEntityKinds.setItem(item, "Item", stack);
    }

    /**
     * The item in the pickup events of a player. After those that follow the attempt, Paper gives the
     * entity's own stack its amount back, whatever amount the listeners set; other changes of the
     * stack stay, and one a listener sets with {@code setItemStack} replaces it. Here the entity keeps
     * its amount and only the plugins see the other one. (Paper also shows only the part that fits
     * there: here it is the whole stack, so a listener that writes it back loses nothing.)
     */
    static final class Pickup {
        /** The pickup whose events run or ran last (main thread only). */
        private static Pickup current;

        private final Item item;
        private final int total;
        /** The callback its events run in. */
        private final long callback = Ctx.outermost;

        private boolean fixed;
        private boolean replaced;
        /** The amount plugins see once the entity's is fixed. */
        private int shown;

        Pickup(Item item, int total) {
            this.item = item;
            this.total = total;
        }

        /** The attempt starts, which shows the whole stack. */
        void attempt() {
            current = this;
        }

        /** An event after the attempt starts: the amount of the stack is fixed from here on. */
        void fix() {
            current = this;
            if (fixed || replaced) return;
            VItemStack held = read(item);
            fixed = true;
            shown = total;
            if (!held.isEmpty() && held.getAmount() != total) {
                held.setAmount(total); // an amount a listener of the attempt set
                set(item, held);
            }
        }

        void end() {
            if (current == this) current = null;
        }

        private static Pickup running(Entity item) {
            if (current == null || !Ctx.mine() || current.callback != Ctx.outermost) return null;
            return current.item.getUniqueId().equals(item.getUniqueId()) ? current : null;
        }

        /** The pickup that fixed the amount of {@code item}, null for none. */
        private static Pickup of(Entity item) {
            Pickup p = running(item);
            return p != null && p.fixed && !p.replaced ? p : null;
        }

        /** A plugin gives {@code item} another stack. */
        static void replaced(Entity item) {
            Pickup p = running(item);
            if (p != null) p.replaced = true;
        }

        private void change(VItemStack stack) {
            VItemStack whole = stack.clone();
            whole.setAmount(total);
            VItemStack held = read(item);
            held.setAmount(total);
            shown = stack.getAmount();
            if (!whole.isEmpty() && !VItemStack.Slots.raw(whole).equals(VItemStack.Slots.raw(held))) set(item, whole);
        }
    }
}
