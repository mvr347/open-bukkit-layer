// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;

/**
 * The stack handles the layer writes into the records of native events. The server only copies such
 * a stack, after the last handler of the dispatch, and other plugins' handlers may keep the handle
 * until then, so it stays the layer's to release and no stage of the event can do it. A task of the
 * next tick does: it runs between ticks with every world, when no dispatch that has one goes on.
 */
final class EventStacks {
    /** What makes and releases handles, and runs a task between ticks; the self test has its own. */
    interface Host {
        long make(ItemStack stack);

        void release(long handle);

        void nextTick(Runnable task);
    }

    private static final Host SERVER = new Host() {
        @Override
        public long make(ItemStack stack) {
            return Api.stack(VItemStack.snbt(stack));
        }

        @Override
        public void release(long handle) {
            Api.release(handle);
        }

        @Override
        public void nextTick(Runnable task) {
            Layer.server.scheduler.onMain(task);
        }
    };

    static EventStacks current = new EventStacks(SERVER);

    private final Host host;
    /** Lent since the last release. */
    private List<Long> lent = new ArrayList<>();

    private boolean scheduled;

    EventStacks(Host host) {
        this.host = host;
    }

    /** A handle of {@code stack} for the record of the running event. */
    long lend(ItemStack stack) {
        if (stack.isEmpty()) {
            return SoulCore.ITEM_STACK_EMPTY;
        }
        long handle = host.make(stack);
        lent.add(handle);
        if (!scheduled) {
            try {
                host.nextTick(this::release);
                scheduled = true;
            } catch (RuntimeException e) {
                // The server takes no task now: the event's change still counts, the next one asks again.
            }
        }
        return handle;
    }

    private void release() {
        scheduled = false;
        List<Long> all = lent;
        lent = new ArrayList<>();
        all.forEach(host::release);
    }
}
