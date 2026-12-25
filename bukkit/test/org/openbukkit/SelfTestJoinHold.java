// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An async timer's run does not start while a player's join event runs (on Paper they start at
 * the tick's start, the joins come later in the tick): GrimAC's async tick would read the
 * player's permissions before the join listeners gave them. A task asked for now starts at once.
 */
final class SelfTestJoinHold {
    private SelfTestJoinHold() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    static void run() throws InterruptedException {
        UUID player = new UUID(0x501, 0x1);
        AtomicInteger timer = new AtomicInteger();
        AtomicInteger now = new AtomicInteger();
        VScheduler.joinBegins(player);
        VScheduler.Task task;
        try {
            task = Layer.server.scheduler.async(null, timer::incrementAndGet, 1, 1);
            Layer.server.scheduler.async(null, now::incrementAndGet, 0, 0);
            Thread.sleep(400);
            check(timer.get() == 0, "an async timer waits while a join event runs");
            check(now.get() == 1, "an async task asked for now runs during a join event");
        } finally {
            VScheduler.joinEnded(player);
        }
        long until = System.nanoTime() + 2_000_000_000L;
        while (timer.get() == 0 && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        task.cancel();
        check(timer.get() > 0, "the async timer runs once the join event ended");
    }
}
