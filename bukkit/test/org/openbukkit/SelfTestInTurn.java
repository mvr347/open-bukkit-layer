// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;

/**
 * Paper calls the pickup events of a player one after the other: each through all its
 * priorities before the next, the next only while the one before went through.
 */
final class SelfTestInTurn {
    private SelfTestInTurn() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final class First extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancel) {
            cancelled = cancel;
        }
    }

    static final class Second extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancel) {
            cancelled = cancel;
        }
    }

    static void run() {
        SelfTestEventStacks.run();
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestInTurn.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        List<String> calls = new ArrayList<>();
        boolean[] cancelFirst = {false};
        First.getHandlerList()
                .register(new RegisteredListener(
                        new org.bukkit.event.Listener() {},
                        (l, e) -> {
                            calls.add("first:normal");
                            ((First) e).setCancelled(cancelFirst[0]);
                        },
                        EventPriority.NORMAL,
                        plugin,
                        false));
        First.getHandlerList()
                .register(new RegisteredListener(
                        new org.bukkit.event.Listener() {},
                        (l, e) -> calls.add("first:monitor"),
                        EventPriority.MONITOR,
                        plugin,
                        false));
        Second.getHandlerList()
                .register(new RegisteredListener(
                        new org.bukkit.event.Listener() {},
                        (l, e) -> calls.add("second:lowest"),
                        EventPriority.LOWEST,
                        plugin,
                        false));
        var header = java.lang.foreign.Arena.ofAuto().allocate(org.openbukkit.abi.SoulCore.EventHeader.SIZE);
        new EventStates.Fire(header, List.of(new First(), new Second()), null)
                .chain()
                .inTurn()
                .allStages();
        check(
                calls.equals(List.of("first:normal", "first:monitor", "second:lowest")),
                "each event through all its priorities before the next: " + calls);
        calls.clear();
        cancelFirst[0] = true;
        new EventStates.Fire(header, List.of(new First(), new Second()), null)
                .chain()
                .inTurn()
                .allStages();
        check(calls.equals(List.of("first:normal", "first:monitor")), "none after a cancelled one: " + calls);
        for (RegisteredListener l : First.getHandlerList().getRegisteredListeners())
            First.getHandlerList().unregister(l);
        for (RegisteredListener l : Second.getHandlerList().getRegisteredListeners())
            Second.getHandlerList().unregister(l);
    }
}
