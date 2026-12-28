// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** The handles of stacks listeners changed: released once each, and only when the event is over. */
final class SelfTestEventStacks {
    private SelfTestEventStacks() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /** A server's table of stacks, which refuses to release a handle twice. */
    private static final class Table implements EventStacks.Host {
        final Map<Long, ItemStack> live = new HashMap<>();
        final List<Runnable> tasks = new ArrayList<>();
        boolean refusesTasks;
        long made;

        @Override
        public long make(ItemStack stack) {
            live.put(++made, stack.clone());
            return made;
        }

        @Override
        public void release(long handle) {
            check(live.remove(handle) != null, "a handle is released twice: " + handle);
        }

        @Override
        public void nextTick(Runnable task) {
            if (refusesTasks) throw new IllegalStateException("stopping");
            tasks.add(task);
        }

        void tick() {
            List<Runnable> due = List.copyOf(tasks);
            tasks.clear();
            due.forEach(Runnable::run);
        }
    }

    /** A stack that is only its amount: any other needs a server. */
    private static final class Counted extends ItemStack {
        private int amount;
        /** Whether a clone is a stack of its own, which listeners change in place. */
        private final boolean copies;

        Counted(int amount) {
            this(amount, false);
        }

        Counted(int amount, boolean copies) {
            this.amount = amount;
            this.copies = copies;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public ItemStack clone() {
            return copies ? new Counted(amount, true) : this;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Counted counted && counted.amount == amount;
        }

        @Override
        public int hashCode() {
            return amount;
        }

        @Override
        public String toString() {
            return "stack of " + amount;
        }
    }

    static void run() {
        ownItems();
        EventStacks before = EventStacks.current;
        Listener listener = new Listener() {};
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestEventStacks.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "SelfTestEventStacks";
                    case "isEnabled" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == a[0];
                    default -> null;
                });
        // Two listeners that both change the item.
        Layer.server.pluginManager.registerEvent(
                InventoryMoveItemEvent.class,
                listener,
                EventPriority.LOW,
                (l, e) -> ((InventoryMoveItemEvent) e).setItem(new Counted(2)),
                plugin);
        Layer.server.pluginManager.registerEvent(
                InventoryMoveItemEvent.class,
                listener,
                EventPriority.HIGH,
                (l, e) -> {
                    ItemStack item = ((InventoryMoveItemEvent) e).getItem();
                    check(item.getAmount() == 2, "the second listener sees the first one's item");
                    ((InventoryMoveItemEvent) e).setItem(new Counted(item.getAmount() + 1));
                },
                plugin);
        try (Arena arena = Arena.ofConfined()) {
            Table table = new Table();
            EventStacks.current = new EventStacks(table);
            var e = arena.allocate(SoulEvents.ItemMoveEvent.SIZE, 8);
            for (int tick = 0; tick < 100; tick++) {
                for (int i = 0; i < 100; i++) move(table, e);
                check(table.tasks.size() == 1, "one release for all changes of a tick");
                table.tick();
                check(table.live.isEmpty(), "handles left after tick " + tick + ": " + table.live.size());
            }
            check(table.made == 20_000, "each change is a handle: " + table.made);

            table.refusesTasks = true;
            move(table, e);
            table.refusesTasks = false;
            move(table, e);
            table.tick();
            check(table.live.isEmpty(), "a refused task leaves the handles to the next change");
        } finally {
            EventStacks.current = before;
            HandlerList.unregisterAll(listener);
        }
    }

    /** A dropper gives its item for one changed in place, and keeps it when a listener set another, as on Paper. */
    private static void ownItems() {
        EventStacks before = EventStacks.current;
        try (Arena arena = Arena.ofConfined()) {
            Table table = new Table();
            EventStacks.current = new EventStacks(table);
            java.util.function.Consumer<InventoryMoveItemEvent> edit =
                    m -> m.getItem().setAmount(m.getItem().getAmount() + 1);
            java.util.function.Consumer<InventoryMoveItemEvent> set = m -> m.setItem(new Counted(7, true));
            check(own(arena, List.of(edit)) == 1, "changed in place: the dropper's own");
            check(own(arena, List.of(set)) == 0, "another one: the dropper keeps its item");
            check(own(arena, List.of(set, edit)) == 0, "another one, then changed in place");
            check(own(arena, List.of(edit, set)) == 0, "changed in place, then another one");
            check(own(arena, List.of(edit, edit)) == 1, "changed in place twice");
            table.tick();
            check(table.live.isEmpty(), "handles left: " + table.live.size());
        } finally {
            EventStacks.current = before;
        }
    }

    private static int own(Arena arena, List<java.util.function.Consumer<InventoryMoveItemEvent>> listeners) {
        var e = arena.allocate(SoulEvents.ItemMoveEvent.SIZE, 8);
        e.set(JAVA_INT, SoulCore.EventHeader.size, (int) SoulEvents.ItemMoveEvent.SIZE);
        var event = new InventoryMoveItemEvent(null, new Counted(1, true), null, true);
        var shared = ContainerEvents.movedStack(e, event);
        for (var listener : listeners) {
            listener.accept(event);
            shared.write();
            shared.keepNow();
        }
        return e.get(JAVA_INT, SoulEvents.ItemMoveEvent.takes_own);
    }

    /** One move; the first listener's handle, which another plugin may keep, lives as long as the last one's. */
    private static void move(Table table, java.lang.foreign.MemorySegment e) {
        long at = SoulEvents.ItemMoveEvent.item;
        e.fill((byte) 0);
        ItemStack item = new Counted(1);
        InventoryMoveItemEvent event = new InventoryMoveItemEvent(null, item, null, true);
        var fire = EventStates.Fire.of(e, event).shares(ContainerEvents.movedStack(e, event));
        long first = 0;
        for (EventPriority p : EventPriority.values()) {
            fire.run(p);
            if (p == EventPriority.LOW) first = e.get(JAVA_LONG, at);
        }
        // Here the server copies the stack.
        ItemStack kept = table.live.get(first);
        ItemStack moved = table.live.get(e.get(JAVA_LONG, at));
        check(kept != null && kept.getAmount() == 2, "the first change is there until the event is over");
        check(moved != null && moved.getAmount() == 3, "the server reads the last change: " + moved);
    }
}
