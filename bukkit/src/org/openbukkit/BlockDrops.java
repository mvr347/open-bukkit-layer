// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * {@code BlockDropItemEvent} and the drops of the server's {@code BLOCK_DROP}, which other plugins
 * of the server change between the priorities: both name the same items.
 *
 * <p>The server made an item entity of each drop, which joins the world after the event unless its
 * {@code add} byte is cleared. What anybody adds to them has none at the server: it follows them in
 * the server's list, and here it is an item in no world yet, a plugin's own or one made for another
 * plugin's stack. {@link #done}, after every handler, takes those left out of the server's list and
 * adds the items to the world, as Paper does, so each drops once and as the listeners know it.
 */
final class BlockDrops extends Events.State {
    /** Whether a handler reads in the server's list what the ones before it left (servers of events 1.83). */
    private static final boolean CURRENT = SoulEvents.hostMinor() >= 83;

    /** The most stacks the server takes. */
    private static final int MOST = 256;

    private final BlockDropItemEvent event;
    private final List<Item> made;
    /** The drops this event took out ({@link Followed#keep}). */
    private final boolean[] taken;

    /** The items added to {@link #made} that the server's list names, in its order. */
    private List<Item> added = List.of();
    /** Their stacks there. */
    private List<ItemStack> known = List.of();
    /** Those of them that stand for another plugin's stacks. */
    private final Set<Item> theirs = new HashSet<>();

    /** The server's list as last read: another one after each handler. */
    private long seen;

    private int count = -1;

    BlockDrops(MemorySegment e, BlockDropItemEvent event) {
        super(e);
        this.event = event;
        made = List.copyOf(event.getItems());
        taken = new boolean[made.size()];
        event.setCancelled(cancelled());
    }

    @Override
    void adopt(boolean cancelled) {
        event.setCancelled(cancelled);
    }

    @Override
    void stage(EventPriority priority) {
        MemorySegment add = add();
        read(add);
        Layer.server.pluginManager.call(event, priority);
        // A cancelled list leaves the native event's experience; only taking a cancel back goes there.
        if (!event.isCancelled()) cancel(false);
        for (int i = 0; i < made.size(); i++) {
            boolean kept = !event.isCancelled() && event.getItems().contains(made.get(i));
            Followed.keep(add, i, kept, taken);
        }
        if (CURRENT) write(add);
    }

    private MemorySegment add() {
        return WorldEvents.items(header, SoulEvents.BlockDropEvent.add, 1);
    }

    /**
     * What other plugins of the server did since the last stage. Drops they took out are not in the
     * event's list, so no listener gives them to somebody a second time. One they give back or add
     * is in it; of a list a listener cancelled only those drop.
     */
    private void read(MemorySegment add) {
        List<Item> items = event.getItems();
        boolean back = false;
        for (int i = 0; i < made.size(); i++) back |= Followed.restored(add, i, taken);
        List<ItemStack> now = CURRENT ? others(add) : known;
        boolean changed = !VItemStack.unchanged(now, known);
        if (event.isCancelled() && !cancelled() && (back || changed && !now.isEmpty())) {
            event.setCancelled(false);
            items.clear();
        }
        for (int i = 0; i < made.size(); i++) {
            Item item = made.get(i);
            if (!Followed.on(add, 1, i)) {
                if (!taken[i]) items.remove(item);
            } else if (!items.contains(item)) {
                items.add(item);
            }
        }
        if (changed) replace(items, now);
    }

    /** The items added so far take the stacks {@code now} in order, as those the server made do. */
    private void replace(List<Item> items, List<ItemStack> now) {
        List<Item> next = new ArrayList<>(now.size());
        for (int i = 0; i < now.size(); i++) {
            ItemStack stack = now.get(i);
            Item item;
            if (i < added.size()) {
                item = added.get(i);
                if (!VItemStack.unchanged(stack, known.get(i))) item.setItemStack(stack);
            } else {
                item = popped(event.getBlock(), stack);
                theirs.add(item);
            }
            if (!items.contains(item)) items.add(item);
            next.add(item);
        }
        for (int i = now.size(); i < added.size(); i++) items.remove(added.get(i));
        added = next;
        known = WorldEvents.copies(now);
    }

    /** The stacks of the server's list without an item entity of the server: behind those with one. */
    private List<ItemStack> others(MemorySegment add) {
        long at = header.get(JAVA_LONG, SoulEvents.BlockDropEvent.drops + SoulCore.Items.ptr);
        int n = WorldEvents.count(header, SoulEvents.BlockDropEvent.drops);
        if (at == seen && n == count) return known;
        seen = at;
        count = n;
        if (n == 0) return List.of();
        int own = own(add).size();
        if (n <= own) return List.of();
        List<ItemStack> all = WorldEvents.stacks(header, SoulEvents.BlockDropEvent.drops);
        return all.subList(Math.min(own, all.size()), all.size());
    }

    /**
     * The stacks of the server's item entities that drop. An emptied one is taken out, else the
     * server would give it the next stack of a new list.
     */
    private List<ItemStack> own(MemorySegment add) {
        List<ItemStack> stacks = new ArrayList<>(made.size());
        for (int i = 0; i < made.size(); i++) {
            Item item = made.get(i);
            if (!Followed.on(add, 1, i) || item.isDead()) continue;
            ItemStack stack = item.getItemStack();
            if (stack.isEmpty()) Followed.keep(add, i, false, taken);
            else stacks.add(stack);
        }
        return stacks;
    }

    /** After the listeners: the items they added, and what is left of the others', goes to the server's list. */
    private void write(MemorySegment add) {
        List<Item> items = event.isCancelled() ? List.of() : unspawned();
        if (items.isEmpty() && known.isEmpty()) {
            added = items;
            return;
        }
        List<ItemStack> own = own(add);
        // More than the server takes only it does not name.
        if (items.size() + own.size() > MOST) items = items.subList(0, Math.max(0, MOST - own.size()));
        List<ItemStack> now = new ArrayList<>(items.size());
        for (Item item : items) now.add(item.getItemStack().clone());
        if (!VItemStack.unchanged(now, known)) send(own, now);
        added = items;
        known = now;
    }

    private void send(List<ItemStack> own, List<ItemStack> others) {
        List<ItemStack> all = new ArrayList<>(own);
        all.addAll(others);
        WorldEvents.setStacks(header.get(ADDRESS, SoulEvents.BlockDropEvent.drops_out), all);
    }

    /** The items of the event's list that are in no world, each once. */
    private List<Item> unspawned() {
        List<Item> out = new ArrayList<>();
        for (Item item : event.getItems()) {
            VWorldGaps.Unspawned.State draft = VWorldGaps.Unspawned.state(item);
            if (draft != null
                    && !draft.removed
                    && !made.contains(item)
                    && !out.contains(item)
                    && !item.getItemStack().isEmpty()) {
                out.add(item);
            }
        }
        return out;
    }

    @Override
    void done() {
        MemorySegment add = add();
        read(add);
        // From here on the items below are this event's alone.
        if (!known.isEmpty()) send(own(add), List.of());
        for (int i = 0; i < made.size(); i++) {
            VEntity item = (VEntity) made.get(i);
            item.unadded(false);
            if (!Followed.on(add, 1, i)) item.neverAdded();
        }
        if (event.isCancelled() || cancelled()) return;
        RuntimeException failed = null;
        for (Item item : unspawned()) {
            // The server drops no stacks by itself where blocks drop none.
            if (theirs.contains(item)
                    && Boolean.FALSE.equals(item.getWorld().getGameRuleValue(org.bukkit.GameRules.BLOCK_DROPS))) {
                continue;
            }
            try {
                VWorldGaps.Unspawned.spawn(item, null, item.getWorld());
            } catch (RuntimeException ex) {
                failed = ex;
            }
        }
        if (failed != null) throw failed;
    }

    /** The item entity of {@code stack} as {@code Block.popResource} makes it, in no world yet. */
    private static Item popped(Block block, ItemStack stack) {
        var random = ThreadLocalRandom.current();
        Location at = new Location(
                block.getWorld(),
                block.getX() + 0.5 + random.nextDouble(-0.25, 0.25),
                block.getY() + 0.375 + random.nextDouble(-0.25, 0.25),
                block.getZ() + 0.5 + random.nextDouble(-0.25, 0.25),
                random.nextFloat() * 360,
                0);
        Map<String, Object> data = Map.of(
                "Item", VTileState.itemNbt(stack),
                "PickupDelay", (short) 10,
                "Motion", List.of(random.nextDouble(-0.1, 0.1), 0.2, random.nextDouble(-0.1, 0.1)));
        return (Item) VWorldGaps.Unspawned.create((VWorld) block.getWorld(), EntityType.ITEM, at, data);
    }
}
