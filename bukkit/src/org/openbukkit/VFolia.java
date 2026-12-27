// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Paper's region schedulers (the Folia API that Paper also offers) on the layer's scheduler: as on
 * a Paper server without regions, the global and region schedulers run on the world's owner (the
 * layer's main thread), an entity's scheduler on the owner of its world while the entity is
 * valid, the asynchronous scheduler on a JVM pool. Plugins that use them on Paper and Folia
 * (PlaceholderAPI, AuthMe, LibsDisguises, ...) run unchanged.
 */
public final class VFolia {
    private VFolia() {}

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Open Bukkit Layer async scheduler");
        t.setDaemon(true);
        return t;
    });

    /**
     * Paper's {@code MinecraftServer.currentTick} while NMS mode runs (set at each tick start): the
     * tick the task lists of Paper's names ({@code FoliaGlobalRegionScheduler}, {@code
     * EntityScheduler}) count deadlines in. They are kept only then: the plugins reading them use
     * Minecraft's internals.
     */
    static volatile int tick;

    /** Paper's {@code MinecraftServer.entitySchedulerTickList}: the entities' task lists with tasks. */
    static final io.papermc.paper.threadedregions.EntityScheduler.EntitySchedulerTickList ENTITY_SCHEDULERS =
            new io.papermc.paper.threadedregions.EntityScheduler.EntitySchedulerTickList();

    /** Ends the timer thread (the layer is unloaded). */
    static void shutdown() {
        TIMER.shutdownNow();
    }

    /**
     * A task of one of the schedulers: its state and what cancels it. As on Paper it is also a
     * {@code Consumer} that runs one execution (the {@code run} of Paper's entity task lists).
     */
    public static final class FTask implements ScheduledTask, Consumer<Object> {
        private final Plugin plugin;
        private final boolean repeating;
        private volatile ExecutionState state = ExecutionState.IDLE;
        private volatile Runnable cancel = () -> {};
        private volatile Consumer<ScheduledTask> body = t -> {};

        FTask(Plugin plugin, boolean repeating) {
            this.plugin = plugin;
            this.repeating = repeating;
        }

        /** Runs one execution; false if the task is cancelled. */
        boolean runOnce(Consumer<ScheduledTask> body) {
            synchronized (this) {
                if (state == ExecutionState.CANCELLED || state == ExecutionState.FINISHED) {
                    return false;
                }
                state = ExecutionState.RUNNING;
            }
            try {
                body.accept(this);
            } finally {
                synchronized (this) {
                    if (state == ExecutionState.CANCELLED_RUNNING) {
                        state = ExecutionState.CANCELLED;
                    } else if (state == ExecutionState.RUNNING) {
                        state = repeating ? ExecutionState.IDLE : ExecutionState.FINISHED;
                    }
                }
            }
            return true;
        }

        @Override
        public void accept(Object ignored) {
            runOnce(body);
        }

        /** Marks the task finished without running (an entity's task after it was removed). */
        synchronized void retire() {
            state = ExecutionState.CANCELLED;
            cancel.run();
        }

        @Override
        public Plugin getOwningPlugin() {
            return plugin;
        }

        @Override
        public boolean isRepeatingTask() {
            return repeating;
        }

        @Override
        public synchronized CancelledState cancel() {
            switch (state) {
                case IDLE -> {
                    state = ExecutionState.CANCELLED;
                    cancel.run();
                    return CancelledState.CANCELLED_BY_CALLER;
                }
                case RUNNING -> {
                    cancel.run();
                    if (!repeating) {
                        return CancelledState.RUNNING;
                    }
                    state = ExecutionState.CANCELLED_RUNNING;
                    return CancelledState.NEXT_RUNS_CANCELLED;
                }
                case CANCELLED -> {
                    return CancelledState.CANCELLED_ALREADY;
                }
                case CANCELLED_RUNNING -> {
                    return CancelledState.NEXT_RUNS_CANCELLED_ALREADY;
                }
                default -> {
                    return CancelledState.ALREADY_EXECUTED;
                }
            }
        }

        @Override
        public ExecutionState getExecutionState() {
            return state;
        }
    }

    private static void enabled(Plugin plugin) {
        if (plugin == null) {
            throw new IllegalStateException("Plugin null is not enabled");
        }
        if (!plugin.isEnabled()) {
            // Paper's schedulers: a disabled plugin's onDisable cannot schedule
            throw new org.bukkit.plugin.IllegalPluginAccessException(
                    "Plugin attempted to register task while disabled");
        }
    }

    /** Location and entity callbacks can synchronously open menus in another loaded world.
     * Enter the callback only after the host has lent all of them. */
    static int callbackOwner(int world, boolean sharedMenus) {
        return sharedMenus ? VScheduler.GLOBAL : world;
    }

    /** A task on the owner of a world ({@link VScheduler#GLOBAL}: the main thread). */
    static FTask onWorld(Plugin plugin, int world, Consumer<ScheduledTask> body, long delay, long period) {
        return onWorld(new FTask(plugin, period > 0), world, body, delay, period);
    }

    /** {@code task} on the owner of a world. */
    static FTask onWorld(FTask task, int world, Consumer<ScheduledTask> body, long delay, long period) {
        enabled(task.plugin);
        task.body = body;
        VScheduler.Task host = Layer.server.scheduler.sync(
                task.plugin,
                () -> task.runOnce(body),
                delay,
                period,
                callbackOwner(world, org.openbukkit.abi.SoulMenuTargets.available()));
        task.cancel = host::cancel;
        return task;
    }

    /**
     * As on Paper, a cancelled task stays listed until its tick: {@code unlist} runs then, on the
     * global owner. On the owner of its entity's world it would keep that world from unloading.
     */
    private static void untilDeadline(long deadline, Runnable unlist) {
        Layer.server.scheduler.sync(null, unlist, Math.max(deadline - tick, 0), 0, VScheduler.GLOBAL);
    }

    /** Whether {@code task} runs again after this execution (repeating and not cancelled). */
    private static boolean again(FTask task) {
        return task.repeating && task.state == ScheduledTask.ExecutionState.RUNNING;
    }

    private static int worldId(World world) {
        return world instanceof VWorld w ? w.id() : 0;
    }

    /** The global region scheduler: tasks on the main thread. */
    static final GlobalRegionScheduler GLOBAL = new Global();

    /**
     * Public so that plugins may call its methods by reflection (MinerTrack); a {@code
     * FoliaGlobalRegionScheduler}, whose list of waiting tasks plugins read (MagicSpells).
     */
    public static final class Global extends io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler {
        private final Map<Plugin, java.util.Set<FTask>> tasks = new ConcurrentHashMap<>();

        private FTask track(FTask task) {
            tasks.computeIfAbsent(task.getOwningPlugin(), p -> ConcurrentHashMap.newKeySet())
                    .add(task);
            return task;
        }

        private FTask schedule(Plugin plugin, Consumer<ScheduledTask> body, long delay, long period) {
            FTask task = new FTask(plugin, period > 0);
            if (!NmsMode.running()) {
                return track(onWorld(task, VScheduler.GLOBAL, body, delay, period));
            }
            long[] deadline = {tick + Math.max(delay, 1)};
            waiting(task, deadline[0]);
            Consumer<ScheduledTask> listed = t -> {
                notWaiting(t, deadline[0]);
                try {
                    body.accept(t);
                } finally {
                    if (again(task)) {
                        deadline[0] = tick + period;
                        waiting(t, deadline[0]);
                    }
                }
            };
            try {
                onWorld(task, VScheduler.GLOBAL, listed, delay, period);
            } catch (RuntimeException e) {
                notWaiting(task, deadline[0]);
                throw e;
            }
            Runnable host = task.cancel;
            task.cancel = () -> {
                host.run();
                untilDeadline(deadline[0], () -> notWaiting(task, deadline[0]));
            };
            return track(task);
        }

        @Override
        public void execute(Plugin plugin, Runnable run) {
            run(plugin, t -> run.run());
        }

        @Override
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) {
            return schedule(plugin, task, 0, 0);
        }

        @Override
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delayTicks) {
            checkDelay(delayTicks);
            return schedule(plugin, task, delayTicks, 0);
        }

        @Override
        public ScheduledTask runAtFixedRate(
                Plugin plugin, Consumer<ScheduledTask> task, long initialDelayTicks, long periodTicks) {
            checkDelay(initialDelayTicks);
            checkDelay(periodTicks);
            return schedule(plugin, task, initialDelayTicks, periodTicks);
        }

        @Override
        public void cancelTasks(Plugin plugin) {
            java.util.Set<FTask> own = tasks.remove(plugin);
            if (own != null) {
                own.forEach(FTask::cancel);
            }
        }
    }

    /** The region scheduler: tasks on the owner of the location's world. */
    static final RegionScheduler REGION = new Regions();

    /** Public so that plugins may call its methods by reflection (MinerTrack). */
    public static final class Regions implements RegionScheduler {
        @Override
        public void execute(Plugin plugin, World world, int chunkX, int chunkZ, Runnable run) {
            run(plugin, world, chunkX, chunkZ, t -> run.run());
        }

        @Override
        public ScheduledTask run(Plugin plugin, World world, int chunkX, int chunkZ, Consumer<ScheduledTask> task) {
            return onWorld(plugin, worldId(world), task, 0, 0);
        }

        @Override
        public ScheduledTask runDelayed(
                Plugin plugin, World world, int chunkX, int chunkZ, Consumer<ScheduledTask> task, long delayTicks) {
            checkDelay(delayTicks);
            return onWorld(plugin, worldId(world), task, delayTicks, 0);
        }

        @Override
        public ScheduledTask runAtFixedRate(
                Plugin plugin,
                World world,
                int chunkX,
                int chunkZ,
                Consumer<ScheduledTask> task,
                long initialDelayTicks,
                long periodTicks) {
            checkDelay(initialDelayTicks);
            checkDelay(periodTicks);
            return onWorld(plugin, worldId(world), task, initialDelayTicks, periodTicks);
        }
    }

    /** The asynchronous scheduler: tasks on a JVM pool, delays in wall-clock time. */
    static final AsyncScheduler ASYNC = new Async();

    /** Public so that plugins may call its methods by reflection (MinerTrack). */
    public static final class Async extends io.papermc.paper.threadedregions.scheduler.FoliaAsyncScheduler {
        private final Map<Plugin, java.util.Set<FTask>> tasks = new ConcurrentHashMap<>();

        private FTask schedule(Plugin plugin, Consumer<ScheduledTask> body, long delay, long period, TimeUnit unit) {
            enabled(plugin);
            FTask task = new FTask(plugin, period > 0);
            java.util.Set<FTask> own = tasks.computeIfAbsent(plugin, p -> ConcurrentHashMap.newKeySet());
            own.add(task);
            Runnable once = () -> Layer.server.scheduler.async(
                    plugin,
                    () -> {
                        try {
                            task.runOnce(body);
                        } finally {
                            if (period <= 0) {
                                own.remove(task);
                            }
                        }
                    },
                    0,
                    0);
            ScheduledFuture<?> future = period > 0
                    ? TIMER.scheduleAtFixedRate(once, delay, period, unit)
                    : TIMER.schedule(once, delay, unit);
            task.cancel = () -> {
                future.cancel(false);
                own.remove(task);
            };
            return task;
        }

        @Override
        public ScheduledTask runNow(Plugin plugin, Consumer<ScheduledTask> task) {
            return schedule(plugin, task, 0, 0, TimeUnit.MILLISECONDS);
        }

        @Override
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay, TimeUnit unit) {
            return schedule(plugin, task, Math.max(delay, 0), 0, unit);
        }

        @Override
        public ScheduledTask runAtFixedRate(
                Plugin plugin, Consumer<ScheduledTask> task, long initialDelay, long period, TimeUnit unit) {
            if (period <= 0) {
                throw new IllegalArgumentException("Period must be > 0");
            }
            return schedule(plugin, task, Math.max(initialDelay, 0), period, unit);
        }

        @Override
        public void cancelTasks(Plugin plugin) {
            java.util.Set<FTask> own = tasks.remove(plugin);
            if (own != null) {
                own.forEach(FTask::cancel);
            }
        }
    }

    /** An entity's scheduler: tasks on its world's owner while it is valid, else the retired callback. */
    static EntityScheduler entity(Entity entity) {
        return new Entities(entity);
    }

    /** An entity's scheduler; public so that plugins may call its methods by reflection. */
    public static final class Entities implements EntityScheduler {
        private final Entity entity;
        /** Paper's task list of the entity (while NMS mode runs), made with the first task. */
        private io.papermc.paper.threadedregions.EntityScheduler book;

        Entities(Entity entity) {
            this.entity = entity;
        }

        /** Paper retires the scheduler of a removed entity, not of one that is not in a world yet. */
        private boolean gone() {
            return entity instanceof VEntity e && !(e instanceof VPlayer) ? e.removed() : !VEntityBase.there(entity);
        }

        @Override
        public boolean execute(Plugin plugin, Runnable run, Runnable retired, long delay) {
            if (gone()) {
                return false;
            }
            runDelayed(plugin, t -> run.run(), retired, Math.max(delay, 1));
            return true;
        }

        @Override
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task, Runnable retired) {
            return schedule(plugin, task, retired, 0, 0);
        }

        @Override
        public ScheduledTask runDelayed(
                Plugin plugin, Consumer<ScheduledTask> task, Runnable retired, long delayTicks) {
            checkDelay(delayTicks);
            return schedule(plugin, task, retired, delayTicks, 0);
        }

        @Override
        public ScheduledTask runAtFixedRate(
                Plugin plugin,
                Consumer<ScheduledTask> task,
                Runnable retired,
                long initialDelayTicks,
                long periodTicks) {
            checkDelay(initialDelayTicks);
            checkDelay(periodTicks);
            return schedule(plugin, task, retired, initialDelayTicks, periodTicks);
        }

        private synchronized io.papermc.paper.threadedregions.EntityScheduler book() {
            if (book == null) {
                book = new io.papermc.paper.threadedregions.EntityScheduler(ENTITY_SCHEDULERS);
            }
            return book;
        }

        private ScheduledTask schedule(
                Plugin plugin, Consumer<ScheduledTask> body, Runnable retired, long delay, long period) {
            if (gone()) {
                return null;
            }
            FTask task = new FTask(plugin, period > 0);
            var listed =
                    NmsMode.running() ? new io.papermc.paper.threadedregions.EntityScheduler.ScheduledTask(task) : null;
            var list = listed != null ? book() : null;
            long[] deadline = {tick + Math.max(delay, 1)};
            if (list != null) {
                list.waiting(listed, deadline[0]);
            }
            int world = worldId(entity.getWorld());
            try {
                onWorld(
                        task,
                        world,
                        t -> {
                            if (list != null) {
                                list.running(listed);
                            }
                            try {
                                if (VWorldGaps.Unspawned.isUnspawned(entity)) {
                                    // as Paper: in no world it does not tick
                                    return;
                                }
                                if (!gone()) {
                                    body.accept(t);
                                } else {
                                    task.retire();
                                    if (retired != null) {
                                        retired.run();
                                    }
                                }
                            } finally {
                                if (list != null) {
                                    list.done(listed);
                                    if (again(task)) {
                                        deadline[0] = tick + period;
                                        list.waiting(listed, deadline[0]);
                                    }
                                }
                            }
                        },
                        delay,
                        period);
            } catch (RuntimeException e) {
                if (list != null) {
                    list.done(listed);
                }
                throw e;
            }
            if (list != null) {
                Runnable host = task.cancel;
                task.cancel = () -> {
                    host.run();
                    untilDeadline(deadline[0], () -> list.done(listed));
                };
            }
            return task;
        }
    }

    private static void checkDelay(long ticks) {
        if (ticks <= 0) {
            throw new IllegalArgumentException("Delay ticks may not be <= 0");
        }
    }
}
