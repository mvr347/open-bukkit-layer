// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Bukkit's scheduler on Soulshale's: synchronous tasks are host tasks of the exclusive owner (the
 * server thread between ticks, which may use every world: Bukkit's "main thread"), asynchronous
 * ones run on a JVM pool.
 */
public abstract class VScheduler extends org.bukkit.craftbukkit.scheduler.CraftScheduler {
    /** The world index that stands for the global owner in {@link #sync}. */
    static final int GLOBAL = -1;

    private static final MemorySegment RUN = Native.upcall(VScheduler.class, "run", SoulScheduler.Fn.TaskFn);
    private static final AtomicInteger IDS = new AtomicInteger();
    static final Map<Integer, Task> TASKS = new ConcurrentHashMap<>();
    private final ExecutorService async = Executors.newCachedThreadPool(AsyncThread::new);

    /** A thread of the layer's async tasks: it may wait for a world's owner ({@link #onWorldAndWait}). */
    static final class AsyncThread extends Thread {
        AsyncThread(Runnable r) {
            super(r, "Open Bukkit Layer async");
            setDaemon(true);
        }
    }

    /**
     * Runs {@code body} on a world's owner in its next tick and waits for its result: reads that
     * Paper allows from async tasks (an entity's persistent data). Only from an {@link AsyncThread}.
     */
    <T> T onWorldAndWait(int world, java.util.function.Supplier<T> body) {
        java.util.concurrent.CompletableFuture<T> result = new java.util.concurrent.CompletableFuture<>();
        var claimed = new java.util.concurrent.atomic.AtomicBoolean();
        onWorld(world, () -> {
            if (!claimed.compareAndSet(false, true)) return;
            try {
                result.complete(body.get());
            } catch (RuntimeException | Error e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            if (claimed.compareAndSet(false, true)) {
                throw new IllegalStateException("World call cancelled before execution", e);
            }
            // Once the owner has started, only its actual result can settle a write.
        } catch (java.util.concurrent.ExecutionException e) {
            throw Native.rethrow(e.getCause());
        }
        try {
            return result.join();
        } catch (java.util.concurrent.CompletionException e) {
            throw Native.rethrow(e.getCause());
        }
    }

    /** A scheduled task. */
    static final class Task implements BukkitTask {
        final int id;
        final Plugin plugin;
        final Runnable body;
        final boolean sync;
        final boolean repeating;
        long nativeId;
        volatile boolean cancelled;
        volatile boolean running;

        Task(Plugin plugin, Runnable body, boolean sync, boolean repeating) {
            this.id = IDS.incrementAndGet();
            this.plugin = plugin;
            this.body = body;
            this.sync = sync;
            this.repeating = repeating;
        }

        void invoke() {
            try {
                running = true;
                body.run();
            } catch (Throwable t) {
                CompatCheck.recordError(plugin == null ? "openbukkit" : plugin.getName(), "SyncTask#" + id, t);
                RepeatedErrors.log(
                        SoulCore.log_level.WARN,
                        "Task #" + id + " of " + (plugin == null ? "the layer" : plugin.getName()) + " threw",
                        t);
            } finally {
                running = false;
            }
        }

        @Override
        public int getTaskId() {
            return id;
        }

        @Override
        public Plugin getOwner() {
            return plugin;
        }

        @Override
        public boolean isSync() {
            return sync;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void cancel() {
            cancelled = true;
            TASKS.remove(id);
            if (sync) {
                SoulScheduler.cancel(Native.plugin, nativeId);
            }
        }
    }

    /**
     * Synchronous tasks of at least {@link #SLOW_MS} per plugin: the first is logged at once with
     * its class, the further ones within {@link #WINDOW_MS} as one line when that ends (#763).
     */
    static final class SlowTasks {
        static final long SLOW_MS = 500;
        static final long WINDOW_MS = 30_000;
        private static final Map<String, SlowTasks> SEEN = new java.util.HashMap<>();
        private final long since = System.currentTimeMillis();
        private int count;
        private long longest;
        private long total;
        private String longestTask = "";

        static void note(Task task, long took) {
            String plugin = task.plugin.getName();
            synchronized (SEEN) {
                if (!SEEN.isEmpty()) {
                    report(false);
                }
                if (took < SLOW_MS) {
                    return;
                }
                SlowTasks seen = SEEN.get(plugin);
                if (seen == null) {
                    SEEN.put(plugin, new SlowTasks());
                    Native.log(
                            SoulCore.log_level.WARN,
                            "Task of " + plugin + " (" + name(task) + ") ran " + took
                                    + " ms on the server thread; further slow ones within " + WINDOW_MS / 1000
                                    + " s are counted");
                    return;
                }
                seen.count++;
                seen.total += took;
                if (took > seen.longest) {
                    seen.longest = took;
                    seen.longestTask = name(task);
                }
            }
        }

        /** Logs the counted tasks of the plugins whose window ended ({@code all}: every one). */
        static void report(boolean all) {
            synchronized (SEEN) {
                long now = System.currentTimeMillis();
                SEEN.entrySet().removeIf(e -> {
                    SlowTasks seen = e.getValue();
                    boolean ended = all || now - seen.since >= WINDOW_MS;
                    if (ended && seen.count > 0) {
                        Native.log(
                                SoulCore.log_level.WARN,
                                seen.count + " more slow tasks of " + e.getKey() + " in "
                                        + (now - seen.since) / 1000 + " s: " + seen.total + " ms in total, the longest "
                                        + seen.longest + " ms (" + seen.longestTask + ")");
                    }
                    return ended;
                });
            }
        }

        /** The task's class without the JVM's lambda suffix. */
        private static String name(Task task) {
            String name = task.body.getClass().getName();
            int lambda = name.indexOf("$$Lambda");
            return lambda < 0 ? name : name.substring(0, lambda);
        }
    }

    private static int run(MemorySegment user, MemorySegment ctx) {
        Task task = TASKS.get((int) user.address());
        if (task == null || task.cancelled) {
            return SoulCore.status.OK;
        }
        MemorySegment previous = Ctx.current();
        Ctx.set(ctx);
        Native.epoch++;
        long start = System.nanoTime();
        try {
            task.invoke();
        } finally {
            long tookNs = System.nanoTime() - start;
            long took = tookNs / 1_000_000;
            String pluginName = task.plugin != null ? task.plugin.getName() : "openbukkit";
            String taskName = SlowTasks.name(task);
            PerfMonitor.recordExclusiveTask(pluginName, taskName, tookNs);
            PerfMonitor.recordTask(pluginName, taskName, took, true);
            // The server names only the layer: which plugin's task it was. The layer's own tasks
            // (commands, conversations, chunk callbacks) run what Paper runs inline, unannounced.
            if (task.plugin != null) {
                SlowTasks.note(task, took);
            } else if (took >= SlowTasks.SLOW_MS) {
                Native.log(
                        SoulCore.log_level.WARN,
                        "Slow layer task #" + task.id + " (" + SlowTasks.name(task) + ") took " + took + " ms");
            }
            Ctx.set(previous);
            Native.epoch++;
            if (!task.repeating) {
                TASKS.remove(task.id);
            }
        }
        return SoulCore.status.OK;
    }

    /** Cancels every task and ends the async threads (the layer is unloaded). */
    void shutdown() {
        SlowTasks.report(true);
        for (Task t : TASKS.values()) {
            t.cancel();
        }
        async.shutdownNow();
    }

    /** Runs {@code body} on the main thread (the global owner) at the start of the next tick. */
    public void onMain(Runnable body) {
        sync(null, body, 0, 0, GLOBAL);
    }

    /** Runs {@code body} in the next tick of a world, on its owner. */
    void onWorld(int world, Runnable body) {
        sync(null, body, 0, 0, world);
    }

    private Task sync(Plugin plugin, Runnable body, long delay, long period) {
        return sync(plugin, body, delay, period, GLOBAL);
    }

    Task sync(Plugin plugin, Runnable body, long delay, long period, int world) {
        Task task = new Task(plugin, body, true, period > 0);
        TASKS.put(task.id, task);
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulScheduler.TaskSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulScheduler.TaskSpec.size, (int) SoulScheduler.TaskSpec.SIZE);
        spec.set(
                JAVA_INT,
                SoulScheduler.TaskSpec.owner + SoulCore.Owner.kind,
                world == GLOBAL ? SoulCore.owner.EXCLUSIVE : SoulCore.owner.WORLD);
        if (world != GLOBAL) {
            long handle = Api.handle(world);
            spec.set(JAVA_INT, SoulScheduler.TaskSpec.owner + SoulCore.Owner.world + SoulCore.WorldHandle.index, (int)
                    handle);
            spec.set(
                    JAVA_INT,
                    SoulScheduler.TaskSpec.owner + SoulCore.Owner.world + SoulCore.WorldHandle.generation,
                    (int) (handle >>> 32));
        }
        spec.set(JAVA_LONG, SoulScheduler.TaskSpec.delay_ticks, Math.max(delay, 0));
        spec.set(JAVA_LONG, SoulScheduler.TaskSpec.period_ticks, Math.max(period, 0));
        spec.set(ADDRESS, SoulScheduler.TaskSpec.run, RUN);
        spec.set(ADDRESS, SoulScheduler.TaskSpec.user, MemorySegment.ofAddress(task.id));
        MemorySegment out = s.alloc(8);
        Ctx.check(SoulScheduler.schedule(Native.plugin, spec, out), "schedule");
        task.nativeId = out.get(JAVA_LONG, 0);
        return task;
    }

    Task async(Plugin plugin, Runnable body, long delay, long period) {
        Task task = new Task(plugin, body, false, period > 0);
        TASKS.put(task.id, task);
        async.execute(() -> {
            try {
                Thread.sleep(delay * 50);
                do {
                    if (task.cancelled) {
                        return;
                    }
                    Worker worker = new Worker(task.id, task.plugin, Thread.currentThread());
                    WORKERS.add(worker);
                    long asyncStart = System.nanoTime();
                    try {
                        task.invoke();
                    } catch (Throwable t) {
                        CompatCheck.recordError(plugin == null ? "openbukkit" : plugin.getName(), "AsyncTask#" + task.id, t);
                        RepeatedErrors.log(
                                SoulCore.log_level.WARN,
                                "Async task #" + task.id + " of " + (plugin == null ? "the layer" : plugin.getName()) + " threw",
                                t);
                    } finally {
                        long asyncTook = (System.nanoTime() - asyncStart) / 1_000_000;
                        PerfMonitor.recordTask(plugin == null ? "openbukkit" : plugin.getName(), SlowTasks.name(task), asyncTook, false);
                        WORKERS.remove(worker);
                    }
                    if (period > 0) {
                        Thread.sleep(period * 50);
                    }
                } while (period > 0);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (period <= 0) {
                    TASKS.remove(task.id);
                }
            }
        });
        return task;
    }

    @Override
    public BukkitTask runTask(Plugin plugin, Runnable task) {
        return sync(plugin, task, 0, 0);
    }

    @Override
    public BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) {
        return sync(plugin, task, delay, 0);
    }

    @Override
    public BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period) {
        return sync(plugin, task, delay, period);
    }

    @Override
    public BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) {
        return async(plugin, task, 0, 0);
    }

    @Override
    public BukkitTask runTaskLaterAsynchronously(Plugin plugin, Runnable task, long delay) {
        return async(plugin, task, delay, 0);
    }

    @Override
    public BukkitTask runTaskTimerAsynchronously(Plugin plugin, Runnable task, long delay, long period) {
        return async(plugin, task, delay, period);
    }

    @Override
    public int scheduleSyncDelayedTask(Plugin plugin, Runnable task) {
        return sync(plugin, task, 0, 0).id;
    }

    @Override
    public int scheduleSyncDelayedTask(Plugin plugin, Runnable task, long delay) {
        return sync(plugin, task, delay, 0).id;
    }

    @Override
    public int scheduleSyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period) {
        return sync(plugin, task, delay, period).id;
    }

    // ----- The deprecated BukkitRunnable overloads: refused as on Paper, the runnable schedules itself

    private static UnsupportedOperationException useRunnable(String call) {
        return new UnsupportedOperationException("Use BukkitRunnable#" + call);
    }

    @Override
    public BukkitTask runTask(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task) {
        throw useRunnable("runTask(Plugin)");
    }

    @Override
    public BukkitTask runTaskAsynchronously(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task) {
        throw useRunnable("runTaskAsynchronously(Plugin)");
    }

    @Override
    public BukkitTask runTaskLater(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay) {
        throw useRunnable("runTaskLater(Plugin, long)");
    }

    @Override
    public BukkitTask runTaskLaterAsynchronously(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay) {
        throw useRunnable("runTaskLaterAsynchronously(Plugin, long)");
    }

    @Override
    public BukkitTask runTaskTimer(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay, long period) {
        throw useRunnable("runTaskTimer(Plugin, long, long)");
    }

    @Override
    public BukkitTask runTaskTimerAsynchronously(
            Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay, long period) {
        throw useRunnable("runTaskTimerAsynchronously(Plugin, long, long)");
    }

    @Override
    public int scheduleSyncDelayedTask(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task) {
        throw useRunnable("runTask(Plugin)");
    }

    @Override
    public int scheduleSyncDelayedTask(Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay) {
        throw useRunnable("runTaskLater(Plugin, long)");
    }

    @Override
    public int scheduleSyncRepeatingTask(
            Plugin plugin, org.bukkit.scheduler.BukkitRunnable task, long delay, long period) {
        throw useRunnable("runTaskTimer(Plugin, long, long)");
    }

    @Override
    public void cancelTask(int id) {
        Task t = TASKS.get(id);
        if (t != null) {
            t.cancel();
        }
    }

    @Override
    public void cancelTasks(Plugin plugin) {
        for (Task t : TASKS.values()) {
            if (t.plugin == plugin) {
                t.cancel();
            }
        }
    }

    @Override
    public boolean isQueued(int id) {
        return TASKS.containsKey(id);
    }

    @Override
    public boolean isCurrentlyRunning(int id) {
        Task task = TASKS.get(id);
        return task != null && task.running;
    }

    // ----- Consumer forms, futures and executors

    private static Runnable consume(Task[] self, java.util.function.Consumer<? super BukkitTask> body) {
        return () -> body.accept(self[0]);
    }

    @Override
    public void runTask(Plugin plugin, java.util.function.Consumer<? super BukkitTask> task) {
        Task[] self = new Task[1];
        self[0] = sync(plugin, consume(self, task), 0, 0);
    }

    @Override
    public void runTaskLater(Plugin plugin, java.util.function.Consumer<? super BukkitTask> task, long delay) {
        Task[] self = new Task[1];
        self[0] = sync(plugin, consume(self, task), delay, 0);
    }

    @Override
    public void runTaskTimer(
            Plugin plugin, java.util.function.Consumer<? super BukkitTask> task, long delay, long period) {
        Task[] self = new Task[1];
        self[0] = sync(plugin, consume(self, task), delay, period);
    }

    @Override
    public void runTaskAsynchronously(Plugin plugin, java.util.function.Consumer<? super BukkitTask> task) {
        Task[] self = new Task[1];
        self[0] = asyncHeld(plugin, self, task, 0, 0);
    }

    @Override
    public void runTaskLaterAsynchronously(
            Plugin plugin, java.util.function.Consumer<? super BukkitTask> task, long delay) {
        Task[] self = new Task[1];
        self[0] = asyncHeld(plugin, self, task, delay, 0);
    }

    @Override
    public void runTaskTimerAsynchronously(
            Plugin plugin, java.util.function.Consumer<? super BukkitTask> task, long delay, long period) {
        Task[] self = new Task[1];
        self[0] = asyncHeld(plugin, self, task, delay, period);
    }

    /** An asynchronous task whose body gets the task; the body waits until the task is known. */
    private Task asyncHeld(
            Plugin plugin, Task[] self, java.util.function.Consumer<? super BukkitTask> body, long delay, long period) {
        java.util.concurrent.CountDownLatch known = new java.util.concurrent.CountDownLatch(1);
        Task t = async(
                plugin,
                () -> {
                    try {
                        known.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    body.accept(self[0]);
                },
                delay,
                period);
        self[0] = t;
        known.countDown();
        return t;
    }

    @Override
    public int scheduleAsyncDelayedTask(Plugin plugin, Runnable task, long delay) {
        return async(plugin, task, delay, 0).id;
    }

    @Override
    public int scheduleAsyncDelayedTask(Plugin plugin, Runnable task) {
        return async(plugin, task, 0, 0).id;
    }

    @Override
    public int scheduleAsyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period) {
        return async(plugin, task, delay, period).id;
    }

    @Override
    public <T> java.util.concurrent.Future<T> callSyncMethod(Plugin plugin, java.util.concurrent.Callable<T> task) {
        java.util.concurrent.CompletableFuture<T> future = new java.util.concurrent.CompletableFuture<>();
        sync(
                plugin,
                () -> {
                    if (future.isCancelled()) {
                        return;
                    }
                    try {
                        future.complete(task.call());
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    }
                },
                0,
                0);
        return future;
    }

    @Override
    public java.util.concurrent.Executor getMainThreadExecutor(Plugin plugin) {
        return command -> sync(plugin, command, 0, 0);
    }

    @Override
    public java.util.List<BukkitTask> getPendingTasks() {
        return java.util.List.copyOf(TASKS.values());
    }

    @Override
    public java.util.List<org.bukkit.scheduler.BukkitWorker> getActiveWorkers() {
        return java.util.List.copyOf(WORKERS);
    }

    /** The asynchronous tasks running now, with their threads. */
    private static final java.util.Set<Worker> WORKERS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** An asynchronous task while it runs. */
    private record Worker(int getTaskId, Plugin getOwner, Thread getThread)
            implements org.bukkit.scheduler.BukkitWorker {}
}
