// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import org.openbukkit.abi.SoulCore;

/**
 * Clears what an unloaded Java plugin left behind in the JVM, so that its classes can be
 * collected: its threads, thread-local values, JDBC drivers and shutdown hooks. Threads first:
 * plugins often start executors and timers that they never shut down (Paper's own reload leaks
 * them). A thread belongs to the old plugin when its context class loader, its class or its task
 * comes from one of the old plugin's class loaders. Executors and timers are shut down, other
 * threads are interrupted; threads the server attached (no task of their own) only get their
 * context class loader reset. Every thread's thread-local values of the old plugin are dropped
 * (the server's threads keep running and would keep them). JDK-wide state that captured an old
 * loader (handlers on the global java.util.logging loggers, AWT's main app context, executors
 * the JDK's cleaner keeps, MySQL's connection cleanup executor) is released too.
 */
public final class Leftovers {
    private Leftovers() {}

    /** {@code Thread.holder.task}, {@code ThreadPoolExecutor.Worker.this$0}: readable with the JVM's add-opens. */
    private static final Field HOLDER = field(Thread.class, "holder");

    private static final Field TASK = HOLDER == null ? null : field(HOLDER.getType(), "task");
    /** {@code Thread.threadLocals} and {@code inheritableThreadLocals}. */
    private static final Field[] LOCALS = {
        field(Thread.class, "threadLocals"), field(Thread.class, "inheritableThreadLocals")
    };

    private static Field field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Stops the threads of the plugin loaded by {@code root} (its main jar's loader; every loader
     * made by a class or parent of it counts) and resets the context class loader to {@code own}.
     */
    static void clear(ClassLoader root, ClassLoader own) {
        Map<ClassLoader, Boolean> seen = new IdentityHashMap<>();
        dropDrivers(root, seen);
        takeShutdownHooks(hook -> old(hook, root, seen));
        resetAppContext(root, own, seen);
        dropLogHandlers(root, seen);
        releaseCleanerExecutors(root, seen);
        try {
            // Bean introspection caches (YAML libraries) hold classes.
            Class.forName("java.beans.Introspector").getMethod("flushCaches").invoke(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // no java.beans
        }
        List<String> left = new ArrayList<>();
        int stopped = 0;
        int locals = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            locals += dropLocals(t, root, seen);
            if (t == Thread.currentThread()) {
                continue;
            }
            Object task = task(t);
            boolean owned = old(t.getContextClassLoader(), root, seen)
                    || old(t.getClass().getClassLoader(), root, seen)
                    || (task != null && old(task.getClass().getClassLoader(), root, seen));
            ExecutorService executor = executor(task);
            if (!owned && executor instanceof java.util.concurrent.ThreadPoolExecutor pool) {
                owned = old(pool.getThreadFactory().getClass().getClassLoader(), root, seen);
            }
            if (!owned) {
                continue;
            }
            if (old(t.getContextClassLoader(), root, seen)) {
                t.setContextClassLoader(own);
            }
            if (executor instanceof java.util.concurrent.ThreadPoolExecutor pool) {
                release(pool);
            } else if (executor != null) {
                executor.shutdownNow();
            } else if (t instanceof ForkJoinWorkerThread fj) {
                if (fj.getPool() == ForkJoinPool.commonPool()) {
                    continue;
                }
                fj.getPool().shutdownNow();
            } else if (t.getClass().getName().equals("java.util.TimerThread")) {
                cancelTimer(t);
            } else if (task != null || t.getClass() != Thread.class) {
                t.interrupt();
            } else {
                continue;
            }
            stopped++;
            left.add(t.getName());
        }
        if (locals > 0) {
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "openbukkit-jvm: dropped " + locals + " thread-local value(s) of the old plugins");
        }
        if (stopped > 0) {
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "openbukkit-jvm: stopped " + stopped + " thread(s) the old plugins left running: "
                            + String.join(", ", left));
        }
    }

    /**
     * Drops the JDBC drivers the old plugin's loaders registered (DriverManager only lets a
     * caller deregister drivers its own loader sees).
     */
    private static void dropDrivers(ClassLoader root, Map<ClassLoader, Boolean> seen) {
        try {
            Field f = field(java.sql.DriverManager.class, "registeredDrivers");
            java.util.Collection<?> drivers = (java.util.Collection<?>) f.get(null);
            for (Object info : List.copyOf(drivers)) {
                Field d = field(info.getClass(), "driver");
                Object driver = d == null ? null : d.get(info);
                if (driver != null && old(driver.getClass().getClassLoader(), root, seen)) {
                    drivers.remove(info);
                    stopMysqlCleanup(driver.getClass().getClassLoader());
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // left registered
        }
    }

    /**
     * MySQL's driver starts a cleanup executor whose JDK cleaner keeps the driver's loader alive
     * until the driver's own shutdown call releases it.
     */
    private static void stopMysqlCleanup(ClassLoader loader) {
        try {
            Class.forName("com.mysql.cj.jdbc.AbandonedConnectionCleanupThread", false, loader)
                    .getMethod("uncheckedShutdown")
                    .invoke(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // not MySQL's driver
        }
    }

    /**
     * AWT's main app context keeps the context class loader of the thread that first used AWT
     * (image loading in a plugin) for the JVM's whole life.
     */
    private static void resetAppContext(ClassLoader root, ClassLoader own, Map<ClassLoader, Boolean> seen) {
        try {
            Class<?> ac = Class.forName("sun.awt.AppContext", false, ClassLoader.getPlatformClassLoader());
            Field main = field(ac, "mainAppContext");
            Field loader = field(ac, "contextClassLoader");
            Object context = main == null ? null : main.get(null);
            if (context == null) {
                return;
            }
            resetLoaders(context, root, own, seen);
            Field table = field(ac, "table");
            Map<?, ?> values = table == null ? null : (Map<?, ?>) table.get(context);
            if (values != null) {
                // The event queue keeps the loader of the thread that made it.
                synchronized (values) {
                    for (Object v : values.values()) {
                        if (v != null && v.getClass().getName().startsWith("java.awt.")) {
                            resetLoaders(v, root, own, seen);
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // no AWT
        }
    }

    /**
     * Shuts a pool of the old plugin down and gives it the JDK's thread factory and rejection
     * handler: an executor from {@code Executors} is kept by the JDK's cleaner until the
     * plugin's own reference to it is collected, which the old factory's class would prevent.
     */
    private static void release(java.util.concurrent.ThreadPoolExecutor pool) {
        pool.shutdownNow();
        pool.setThreadFactory(java.util.concurrent.Executors.defaultThreadFactory());
        pool.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Releases the pools of the old plugin that the JDK's common cleaner keeps (executors from
     * {@code Executors} register a shutdown action there), including pools without threads.
     */
    private static void releaseCleanerExecutors(ClassLoader root, Map<ClassLoader, Boolean> seen) {
        try {
            Field common = field(Class.forName("jdk.internal.ref.CleanerFactory"), "commonCleaner");
            Object cleaner = common.get(null);
            Object impl = field(cleaner.getClass(), "impl").get(cleaner);
            Object list = field(impl.getClass(), "activeList").get(impl);
            List<java.util.concurrent.ThreadPoolExecutor> pools = new ArrayList<>();
            synchronized (list) {
                Object node = field(list.getClass(), "head").get(list);
                while (node != null) {
                    Class<?> nc = node.getClass();
                    Object[] arr = (Object[]) field(nc, "arr").get(node);
                    int size = field(nc, "size").getInt(node);
                    for (int i = 0; i < size && i < arr.length; i++) {
                        Field action = arr[i] == null ? null : field(arr[i].getClass(), "action");
                        Object a = action == null ? null : action.get(arr[i]);
                        if (a == null) {
                            continue;
                        }
                        for (Field f : a.getClass().getDeclaredFields()) {
                            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                                continue;
                            }
                            f.setAccessible(true);
                            if (f.get(a) instanceof java.util.concurrent.ThreadPoolExecutor pool
                                    && (old(pool.getThreadFactory().getClass().getClassLoader(), root, seen)
                                            || old(
                                                    pool.getRejectedExecutionHandler()
                                                            .getClass()
                                                            .getClassLoader(),
                                                    root,
                                                    seen))) {
                                pools.add(pool);
                            }
                        }
                    }
                    node = field(nc, "next").get(node);
                }
            }
            pools.forEach(Leftovers::release);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // left to the cleaner
        }
    }

    /** Sets {@code ClassLoader} fields of {@code o} that hold an old loader to {@code own}. */
    private static void resetLoaders(Object o, ClassLoader root, ClassLoader own, Map<ClassLoader, Boolean> seen) {
        for (Field f : o.getClass().getDeclaredFields()) {
            if (f.getType() != ClassLoader.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                f.setAccessible(true);
                if (old((ClassLoader) f.get(o), root, seen)) {
                    f.set(o, own);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                // left as it is
            }
        }
    }

    /**
     * java.util.logging loggers are global: a plugin that adds a handler to a named logger keeps
     * its loader alive through it, and its next instance gets the same logger back.
     */
    private static void dropLogHandlers(ClassLoader root, Map<ClassLoader, Boolean> seen) {
        java.util.logging.LogManager manager = java.util.logging.LogManager.getLogManager();
        for (String name : java.util.Collections.list(manager.getLoggerNames())) {
            java.util.logging.Logger logger = manager.getLogger(name);
            if (logger == null) {
                continue;
            }
            for (java.util.logging.Handler h : logger.getHandlers()) {
                if (old(h.getClass().getClassLoader(), root, seen)) {
                    logger.removeHandler(h);
                }
            }
            java.util.logging.Filter filter = logger.getFilter();
            if (filter != null && old(filter.getClass().getClassLoader(), root, seen)) {
                logger.setFilter(null);
            }
        }
    }

    /** The longest wait for the shutdown hooks of the plugins. */
    private static final long HOOKS_MILLIS = 10_000;

    /**
     * Runs the shutdown hooks of the plugins, whose classes come from loaders below {@code host}
     * (their databases close and write what is left there), and waits for them: the server ends
     * the process without the JVM's own shutdown, which would run them.
     */
    public static void runShutdownHooks(ClassLoader host) {
        Map<ClassLoader, Boolean> seen = new IdentityHashMap<>();
        List<Thread> hooks = takeShutdownHooks(hook -> {
            Object task = task(hook);
            ClassLoader loader = (task != null ? task : hook).getClass().getClassLoader();
            return loader != host && old(loader, host, seen);
        });
        for (Thread hook : hooks) {
            try {
                hook.start();
            } catch (IllegalThreadStateException e) {
                // the plugin ran it itself
            }
        }
        long end = System.nanoTime() + HOOKS_MILLIS * 1_000_000;
        for (Thread hook : hooks) {
            try {
                hook.join(Math.max(1, (end - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (hook.isAlive()) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        "openbukkit-jvm: the shutdown hook " + hook.getName() + " ("
                                + hook.getClass().getName() + ") still runs, the stop goes on");
            }
        }
    }

    /**
     * Deletes the files of {@code File.deleteOnExit}, the last registered first, which the JVM's own
     * shutdown would do after the hooks. Files registered later wait for the next call.
     */
    public static void deleteExitFiles() {
        List<String> files;
        try {
            Class<?> hook = Class.forName("java.io.DeleteOnExitHook");
            Field f = field(hook, "files");
            synchronized (hook) {
                if (f == null || !(f.get(null) instanceof java.util.Collection<?> registered)) {
                    return;
                }
                files = new ArrayList<>();
                registered.forEach(file -> files.add((String) file));
                registered.clear();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return;
        }
        for (String file : files.reversed()) {
            new java.io.File(file).delete();
        }
    }

    /** Whether a shutdown hook is the old plugin's. */
    private static boolean old(Thread hook, ClassLoader root, Map<ClassLoader, Boolean> seen) {
        return old(hook.getContextClassLoader(), root, seen)
                || old(hook.getClass().getClassLoader(), root, seen)
                || (task(hook) != null && old(task(hook).getClass().getClassLoader(), root, seen));
    }

    /** Takes shutdown hooks (threads not started yet) out of the JVM. */
    private static List<Thread> takeShutdownHooks(java.util.function.Predicate<Thread> which) {
        List<Thread> taken = new ArrayList<>();
        try {
            Class<?> hooks = Class.forName("java.lang.ApplicationShutdownHooks");
            Field f = field(hooks, "hooks");
            synchronized (hooks) {
                Map<?, ?> map = (Map<?, ?>) f.get(null);
                if (map == null) {
                    return taken;
                }
                map.keySet().removeIf(k -> {
                    if (!(k instanceof Thread hook) || !which.test(hook)) {
                        return false;
                    }
                    taken.add(hook);
                    return true;
                });
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // left registered
        }
        return taken;
    }

    /** Drops a thread's thread-local values whose key or value comes from the old plugin; how many. */
    private static int dropLocals(Thread t, ClassLoader root, Map<ClassLoader, Boolean> seen) {
        int dropped = 0;
        for (Field f : LOCALS) {
            try {
                Object map = f == null ? null : f.get(t);
                Field table = map == null ? null : field(map.getClass(), "table");
                Object[] entries = table == null ? null : (Object[]) table.get(map);
                if (entries == null) {
                    continue;
                }
                for (Object e : entries) {
                    if (!(e instanceof java.lang.ref.Reference<?> ref)) {
                        continue;
                    }
                    Field value = field(e.getClass(), "value");
                    Object key = ref.get();
                    Object v = value == null ? null : value.get(e);
                    if ((key != null && old(key.getClass().getClassLoader(), root, seen))
                            || (v != null && old(v.getClass().getClassLoader(), root, seen))) {
                        value.set(e, null);
                        ref.clear();
                        dropped++;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                // left as it is
            }
        }
        return dropped;
    }

    /** Whether {@code loader} is {@code root} or was made by (or below) a loader of it. */
    private static boolean old(ClassLoader loader, ClassLoader root, Map<ClassLoader, Boolean> seen) {
        if (loader == null || root == null) {
            return false;
        }
        Boolean known = seen.get(loader);
        if (known != null) {
            return known;
        }
        seen.put(loader, false);
        boolean result = loader == root
                || old(loader.getClass().getClassLoader(), root, seen)
                || old(loader.getParent(), root, seen);
        seen.put(loader, result);
        return result;
    }

    private static Object task(Thread t) {
        try {
            return TASK == null ? null : TASK.get(HOLDER.get(t));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** The executor of a pool worker's task, or null. */
    private static ExecutorService executor(Object task) {
        if (task == null || !task.getClass().getName().equals("java.util.concurrent.ThreadPoolExecutor$Worker")) {
            return null;
        }
        Field outer = field(task.getClass(), "this$0");
        try {
            return outer == null ? null : (ExecutorService) outer.get(task);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** {@code Timer.cancel()} for a timer's thread. */
    private static void cancelTimer(Thread t) {
        Field queue = field(t.getClass(), "queue");
        Field more = field(t.getClass(), "newTasksMayBeScheduled");
        try {
            Object q = queue.get(t);
            Method clear = q.getClass().getDeclaredMethod("clear");
            clear.setAccessible(true);
            synchronized (q) {
                more.setBoolean(t, false);
                clear.invoke(q);
                q.notify();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            t.interrupt();
        }
    }
}
