// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.openbukkit.abi.SoulCore;

/**
 * Wait cycles between Java locks and the worlds' owners, made visible in test runs ({@link
 * Native#CHECKS}). A host call on a world, entity or block ({@code [read]}, {@code [write]}) and
 * the host's own blocking calls ({@code [host]}) may wait for a world's owner. A thread that
 * holds a Java lock meanwhile closes a cycle when that owner, or a thread the owner waits for (a
 * generator thread of a synchronous chunk load), waits for the same lock: the owner then never
 * reaches a point where it hands the world over, and the server hangs.
 *
 * <ul>
 *   <li>{@link #lock}: a lock the layer takes on threads a world's owner may wait for, or on the
 *       owner itself. Such a call under it is logged as an error at once, whether or not the
 *       other thread is there at that moment.
 *   <li>Any other lock: a call that has waited {@link #STUCK_NANOS} while its thread holds a lock
 *       another thread is blocked on is logged as an error that names both threads. A lock the
 *       thread took inside the call, in a callback the host makes (a generator, a listener), is
 *       no such lock: the callback gives it back whatever the call waits for.
 * </ul>
 *
 * Every generated binding of such a call enters and leaves the guard; outside test runs it is
 * never called.
 */
public final class WaitGuard {
    private WaitGuard() {}

    /** How long a call waits before the watch looks at the locks its thread holds. */
    static final long STUCK_NANOS = 2_000_000_000L;

    private static final long WATCH_MILLIS = 1_000L;

    /** The registered locks ({@link #lock}). */
    private static volatile Object[] locks = new Object[0];

    /** What was reported already, so every cycle is logged once. */
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** How many cycles and risks were reported (tests). */
    private static final java.util.concurrent.atomic.AtomicInteger REPORTS =
            new java.util.concurrent.atomic.AtomicInteger();

    /** The calls in progress, by thread. */
    private static final Map<Thread, Calls> CALLS = new ConcurrentHashMap<>();

    private static final ThreadLocal<Calls> MINE = ThreadLocal.withInitial(() -> {
        Calls calls = new Calls();
        CALLS.put(Thread.currentThread(), calls);
        watch();
        return calls;
    });

    /** One thread's host calls that may wait, nested (a callback inside a call makes its own). */
    private static final class Calls {
        final String[] names = new String[64];
        final long[] since = new long[64];
        volatile int depth;
    }

    /**
     * Registers a lock that no thread may hold while it makes a call that may wait for a world's
     * owner: it is taken by threads such an owner waits for (generator threads, callbacks of
     * other worlds) or by the owner.
     */
    public static synchronized void lock(Object lock) {
        Object[] now = locks;
        for (Object o : now) {
            if (o == lock) {
                return;
            }
        }
        Object[] next = java.util.Arrays.copyOf(now, now.length + 1);
        next[now.length] = lock;
        locks = next;
    }

    /** How many wait cycles and risks were reported so far. */
    public static int reports() {
        return REPORTS.get();
    }

    /** Before the host call {@code call} (interface and function) that may wait for a world's owner. */
    public static void enter(String call) {
        for (Object lock : locks) {
            if (Thread.holdsLock(lock)) {
                held(call, lock);
            }
        }
        Calls calls = MINE.get();
        int depth = calls.depth;
        if (depth < calls.names.length) {
            calls.names[depth] = call;
            calls.since[depth] = System.nanoTime();
        }
        calls.depth = depth + 1;
    }

    /** After the host call of the last {@link #enter}. */
    public static void leave() {
        Calls calls = MINE.get();
        calls.depth = Math.max(0, calls.depth - 1);
    }

    private static void held(String call, Object lock) {
        String what = lock instanceof Class<?> c ? "the lock of class " + c.getName() : "the lock " + lock;
        if (!REPORTED.add(call + "\0" + what)) {
            return;
        }
        REPORTS.incrementAndGet();
        Native.log(
                SoulCore.LOG_LEVEL_ERROR,
                "Wait cycle risk: thread '" + Thread.currentThread().getName() + "' makes host call " + call
                        + ", which may wait for a world's owner, while it holds " + what
                        + ", which threads that owner may wait for take as well\n"
                        + Native.trace(new Throwable("here")));
    }

    private static boolean watching;

    private static synchronized void watch() {
        if (watching) {
            return;
        }
        watching = true;
        Thread t = new Thread(WaitGuard::run, "OpenBukkit wait guard");
        t.setDaemon(true);
        t.start();
    }

    private static void run() {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        while (true) {
            try {
                Thread.sleep(WATCH_MILLIS);
                check(mx);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // a thread that ended meanwhile: the next round looks again
            }
        }
    }

    /** Reports the calls waiting longer than {@link #STUCK_NANOS} whose thread holds a lock another thread waits for. */
    private static void check(ThreadMXBean mx) {
        long now = System.nanoTime();
        Map<Long, String> stuck = new HashMap<>();
        Map<Long, Long> since = new HashMap<>();
        for (Map.Entry<Thread, Calls> e : CALLS.entrySet()) {
            Thread thread = e.getKey();
            if (!thread.isAlive()) {
                CALLS.remove(thread);
                continue;
            }
            Calls calls = e.getValue();
            int depth = Math.min(calls.depth, calls.names.length);
            if (depth > 0 && now - calls.since[depth - 1] > STUCK_NANOS) {
                stuck.put(thread.threadId(), calls.names[depth - 1]);
                since.put(thread.threadId(), calls.since[depth - 1]);
            }
        }
        if (stuck.isEmpty()) {
            return;
        }
        ThreadInfo[] all = mx.dumpAllThreads(true, true);
        Map<Long, ThreadInfo> byId = new HashMap<>();
        for (ThreadInfo info : all) {
            if (info != null) {
                byId.put(info.getThreadId(), info);
            }
        }
        for (ThreadInfo blocked : all) {
            if (blocked == null || blocked.getLockInfo() == null) {
                continue;
            }
            long holder = blocked.getLockOwnerId();
            String call = stuck.get(holder);
            ThreadInfo waiting = byId.get(holder);
            if (call != null
                    && waiting != null
                    && holder != blocked.getThreadId()
                    && heldAcross(
                            call,
                            waiting.getStackTrace(),
                            waiting.getLockedMonitors(),
                            blocked.getLockInfo().getIdentityHashCode())) {
                report(waiting, call, since.get(holder), blocked, now);
            }
        }
    }

    /**
     * Whether a thread with this stack and these monitors took the lock before it made {@code
     * call}, not in a callback inside it. A lock without a place in the stack counts as held.
     */
    public static boolean heldAcross(String call, StackTraceElement[] stack, MonitorInfo[] monitors, int lock) {
        String function = call.substring(call.indexOf('.') + 1);
        String area =
                "org.openbukkit.abi.Soul" + call.substring(0, call.indexOf('.')).replace("_", "");
        int made = 0;
        while (made < stack.length
                && !(stack[made].getMethodName().equals(function)
                        && stack[made].getClassName().equalsIgnoreCase(area))) {
            made++;
        }
        boolean inside = false;
        for (MonitorInfo m : monitors) {
            if (m.getIdentityHashCode() == lock && m.getLockedStackDepth() >= 0) {
                if (made == stack.length || m.getLockedStackDepth() > made) {
                    return true;
                }
                inside = true;
            }
        }
        return !inside;
    }

    private static void report(ThreadInfo waiting, String call, long since, ThreadInfo blocked, long now) {
        LockInfo lock = blocked.getLockInfo();
        String key = waiting.getThreadId() + "\0" + call + "\0" + lock.getIdentityHashCode();
        if (!REPORTED.add(key)) {
            return;
        }
        REPORTS.incrementAndGet();
        String taken = "";
        for (MonitorInfo m : waiting.getLockedMonitors()) {
            if (m.getIdentityHashCode() == lock.getIdentityHashCode() && m.getLockedStackFrame() != null) {
                taken = " (taken at " + m.getLockedStackFrame() + ")";
            }
        }
        StringBuilder text = new StringBuilder()
                .append("Wait cycle: thread '")
                .append(waiting.getThreadName())
                .append("' waits ")
                .append((now - since) / 1_000_000)
                .append(" ms in host call ")
                .append(call)
                .append(" while it holds ")
                .append(lock)
                .append(taken)
                .append("; thread '")
                .append(blocked.getThreadName())
                .append("' waits for that lock. When that thread owns the world the call waits for, or that")
                .append(" world's owner waits for it, neither goes on.\n")
                .append(frames(waiting))
                .append(frames(blocked));
        Native.log(SoulCore.LOG_LEVEL_ERROR, text.toString());
    }

    private static String frames(ThreadInfo info) {
        StringBuilder out =
                new StringBuilder("  '").append(info.getThreadName()).append("':\n");
        StackTraceElement[] stack = info.getStackTrace();
        for (int i = 0; i < Math.min(stack.length, 24); i++) {
            out.append("    at ").append(stack[i]).append('\n');
        }
        return out.toString();
    }
}
