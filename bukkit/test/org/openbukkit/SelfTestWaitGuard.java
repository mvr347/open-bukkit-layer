// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.management.MonitorInfo;
import org.openbukkit.jvm.Native;
import org.openbukkit.jvm.WaitGuard;

/**
 * The wait guard of test runs ({@link WaitGuard}): a call that may wait for a world's owner made
 * while the thread holds a registered lock is reported once, on the main thread and on a
 * plugin's own thread; the same call without the lock, and a call that never waits under it,
 * are not.
 */
final class SelfTestWaitGuard {
    private SelfTestWaitGuard() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** Makes a call whose answer does not matter here: the test host may lack the function. */
    private static void call(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            // the guard looked before the host was asked
        }
    }

    static void run(VWorld world) throws InterruptedException {
        check(Native.CHECKS, "self test runs with the ABI checks (the wait guard is on)");
        Object lock = new Object();
        WaitGuard.lock(lock);
        int before = WaitGuard.reports();
        call(world::getSpawnLocation);
        check(WaitGuard.reports() == before, "a call on a world without a registered lock is not reported");
        synchronized (lock) {
            call(world::getViewDistance);
        }
        check(WaitGuard.reports() == before, "a global call under a registered lock is not reported");
        synchronized (lock) {
            call(world::getSpawnLocation);
            call(world::getSpawnLocation);
        }
        check(WaitGuard.reports() == before + 1, "a call on a world under a registered lock is reported once");
        Object other = new Object();
        WaitGuard.lock(other);
        SelfTestRefusals.offMain(() -> {
            synchronized (other) {
                call(world::getSpawnLocation);
            }
            return null;
        });
        check(
                WaitGuard.reports() == before + 2,
                "the same call under another registered lock on a plugin's thread is reported");
        StackTraceElement[] stack = {
            new StackTraceElement("Cache", "get", null, 0),
            new StackTraceElement("org.openbukkit.abi.SoulWorlds", "open", null, 0),
            new StackTraceElement("Plugin", "createWorld", null, 0)
        };
        check(
                !WaitGuard.heldAcross("worlds.open", stack, monitor(stack, 0), 7),
                "a lock taken in a callback inside the call is not held across it");
        check(
                WaitGuard.heldAcross("worlds.open", stack, monitor(stack, 2), 7),
                "a lock taken before the call is held across it");
    }

    private static MonitorInfo[] monitor(StackTraceElement[] stack, int depth) {
        return new MonitorInfo[] {new MonitorInfo("Lock", 7, depth, stack[depth])};
    }
}
