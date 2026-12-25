// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The context of the plugin code that runs: owner-bound host calls (blocks, entity positions) use
 * it. In a native callback it is the callback's; the layer runs with {@code threading =
 * "serialized"}, so one callback runs at a time and plain fields are enough. On any other thread
 * (async tasks, plugins' own threads, network threads) it is that thread's context of {@code
 * soulshale.scheduler} 1.2, whose calls the server hands to the subject's world.
 */
public final class Ctx {
    private Ctx() {}

    /**
     * The address of the running callback's context, or 0 outside a callback: every callback writes
     * it, and an object in a static field costs the collector's write barrier each time.
     */
    private static long current;

    /**
     * Counts the outermost callbacks: advanced when one starts (callbacks it causes keep it). A
     * value of it names the callback a plugin call ran in.
     */
    static long outermost;

    /** This thread's context outside every callback, asked of the host once per thread. */
    private static final ThreadLocal<MemorySegment> THREAD = ThreadLocal.withInitial(Ctx::threadContext);

    /**
     * The context of the callback this thread runs, else this thread's own context (another
     * thread's context is never handed out); {@link MemorySegment#NULL} from a host without
     * thread contexts.
     */
    public static MemorySegment current() {
        if (!mine()) {
            return THREAD.get();
        }
        if (deferred != null) {
            runDeferred();
        }
        return MemorySegment.ofAddress(current);
    }

    /** This thread's context outside every callback, also while it runs one. */
    static MemorySegment outside() {
        return THREAD.get();
    }

    /**
     * The context of the callback this thread runs, for a host call that does not depend on
     * {@linkplain #defer deferred} writes; {@link MemorySegment#NULL} outside a callback.
     */
    static MemorySegment ahead() {
        return MemorySegment.ofAddress(mine() ? current : 0);
    }

    /** Writes that wait for the next owner-bound host call ({@link #defer}); null for none. */
    private static java.util.List<Runnable> deferred;

    /** What runs when the outermost callback ends ({@link #atEnd}); null for nothing. */
    private static java.util.List<Runnable> atEnd;

    /**
     * Runs {@code write} once, before this callback's next owner-bound host call, a callback in
     * it, or its end, whichever comes first (only on the thread that runs the callback): a
     * plugin's many small writes become a few calls, and nothing reads the world without them.
     */
    static void defer(Runnable write) {
        if (deferred == null) {
            deferred = new java.util.ArrayList<>(2);
        }
        deferred.add(write);
        // Values read before are no longer what the world has once the write is made.
        Native.bump();
    }

    /** Runs {@code end} once when the outermost callback ends (only on the thread that runs it). */
    static void atEnd(Runnable end) {
        if (atEnd == null) {
            atEnd = new java.util.ArrayList<>(2);
        }
        atEnd.add(end);
    }

    private static void runDeferred() {
        java.util.List<Runnable> all = deferred;
        deferred = null;
        // The caller may have prepared its own call's arguments already.
        Native.nested(() -> {
            for (Runnable write : all) {
                write.run();
            }
        });
    }

    /** The context of the callback this thread runs, {@link MemorySegment#NULL} outside one. */
    public static MemorySegment callback() {
        return MemorySegment.ofAddress(callbackAddress());
    }

    /** The address of {@link #callback}, 0 outside one. */
    static long callbackAddress() {
        if (!mine()) {
            return 0;
        }
        if (deferred != null) {
            runDeferred();
        }
        return current;
    }

    private static MemorySegment threadContext() {
        if (SoulScheduler.hostMinor() < 2) return MemorySegment.NULL;
        // Not the scratch memory: the caller's arguments may live there.
        MemorySegment out = java.lang.foreign.Arena.ofAuto().allocate(java.lang.foreign.ValueLayout.ADDRESS);
        int status = SoulScheduler.thread_ctx(Native.plugin, out);
        return status == SoulCore.STATUS_OK ? out.get(java.lang.foreign.ValueLayout.ADDRESS, 0) : MemorySegment.NULL;
    }

    /**
     * Enters (or, with {@link MemorySegment#NULL}, leaves) a callback's context on this thread, and
     * advances {@link Native#epoch}: a value this thread read and confirmed at the current epoch
     * was read while it owned the callback, without a change of owner since ({@link
     * BlockCache#again} relies on it instead of asking whose callback runs).
     */
    public static void set(MemorySegment ctx) {
        set(ctx.address());
    }

    /** {@link #set(MemorySegment)} of the context at an address, 0 for none. */
    static void set(long ctx) {
        if (deferred != null && mine()) runDeferred();
        if (atEnd != null && ctx == 0 && mine()) {
            java.util.List<Runnable> all = atEnd;
            atEnd = null;
            for (Runnable end : all) end.run();
        }
        if (current == 0 && ctx != 0) outermost++;
        current = ctx;
        Native.own(ctx != 0);
        Native.epoch++;
    }

    /** The thread that loads the plugins (constructors, bootstrappers, {@code onLoad}); null otherwise. */
    private static volatile Thread loading;

    /** Marks this thread as the one loading the plugins, or with false, no thread. */
    static void loading(boolean on) {
        loading = on ? Thread.currentThread() : null;
    }

    /**
     * Whether this thread is the server's main thread as plugins see it ({@code Bukkit.isPrimaryThread}):
     * it runs a callback, or it loads the plugins, which Paper does on its main thread
     * (ProtocolLib registers the packet types it meets in {@code onLoad} at once there, and
     * schedules them otherwise), or it fires a created world's {@code WorldInitEvent} outside the
     * creating callback's context ({@link #initializing}), which Paper fires on its main thread.
     */
    public static boolean primary() {
        return mine() || loading == Thread.currentThread() || INITIALIZING.get();
    }

    /** Whether this thread fires a created world's {@code WorldInitEvent} ({@link VServerWorlds#initCreated}). */
    private static final ThreadLocal<Boolean> INITIALIZING = ThreadLocal.withInitial(() -> false);

    /**
     * Marks this thread as firing a created world's {@code WorldInitEvent} outside a callback's
     * context, or with false, no longer; it is the main thread as plugins see it, as the callback
     * that created the world.
     */
    static void initializing(boolean on) {
        INITIALIZING.set(on);
    }

    /** Whether this thread runs the current callback, so {@link #current} is its context. */
    public static boolean mine() {
        return Native.owns();
    }

    /**
     * Whether this code runs off Paper's main thread as plugins see it: outside a callback (an
     * async task, a plugin's own thread, a network thread) or in an asynchronous event's
     * listener. Paper refuses some calls there ({@link PaperRefusals}).
     */
    public static boolean offMain() {
        return !primary() || VPluginManager.inAsyncEvent();
    }

    static boolean found(int status, String what) {
        if (status == SoulCore.STATUS_NOT_FOUND) return false;
        check(status, what);
        return true;
    }

    static java.util.List<String> strings(java.util.function.Function<MemorySegment, Integer> call, String what) {
        Native.scratch();
        java.util.List<String> out = new java.util.ArrayList<>();
        check(Native.forEach(call, item -> out.add(Native.string(item))), what);
        return out;
    }

    /** Throws for a failed owner-bound call. */
    public static void check(int status, String what) {
        if (status == SoulCore.STATUS_OK) {
            return;
        }
        throw switch (status) {
            case SoulCore.STATUS_NOT_FOUND -> new IllegalStateException(what + ": not loaded or not found");
            case SoulCore.STATUS_UNSUPPORTED -> {
                String message = Native.lastError();
                yield new UnsupportedOperationException(what + " is not supported by this server"
                        + (message == null || message.isEmpty() ? "" : ": " + message));
            }
            case SoulCore.STATUS_WRONG_PHASE -> {
                String message = Native.lastError();
                yield new WrongPhase(what + " failed with status " + status
                        + (message == null || message.isEmpty() ? "" : ": " + message));
            }
            default -> {
                String message = Native.lastError();
                yield new IllegalStateException(what + " failed with status " + status
                        + (message == null || message.isEmpty() ? "" : ": " + message));
            }
        };
    }

    /**
     * A call the server cannot make in this phase: while plugins load, before the server's
     * services are up (Paper has them then), the plugin loads again once they are.
     */
    static final class WrongPhase extends IllegalStateException {
        WrongPhase(String message) {
            super(message);
        }
    }

    /** Whether {@code t} or one of its causes is a {@link WrongPhase}. */
    static boolean wrongPhase(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof WrongPhase) {
                return true;
            }
        }
        return false;
    }
}
