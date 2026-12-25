// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.datafixers.DSL;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.util.datafix.DataFixers;

/**
 * Mojang's data fixer only while plugins use it (#359). {@code DataFixers} (rewritten by the
 * {@code MojangLoader}) calls {@link #acquire} before it hands the fixer out, holding the lock
 * of {@code DataFixers.class}: the first call builds the fixer (its schemas for every version:
 * about 150 MiB, plus the rewrite rules it caches per upgraded type, which NBT-API's self-test
 * makes another 100 MiB). After {@link #keep} seconds without a call the fixer is released, and
 * the layer's idle collection hands the heap back. A plugin that upgrades old data later builds
 * it again (a few seconds).
 */
public final class DataFixerLease {
    private DataFixerLease() {}

    private static final MethodHandle BUILD;

    static {
        try {
            BUILD = MethodHandles.publicLookup()
                    .findStatic(DataFixers.class, "openbukkit$clinit", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** DataFixerUpper's classes with static caches. */
    private static final String[] CACHES = {
        "com.mojang.datafixers.types.Type",
        "com.mojang.datafixers.functions.Fold",
        "com.mojang.datafixers.DSL$Instances"
    };

    /** Guarded by {@code DataFixers.class}. */
    private static long keepNanos = TimeUnit.SECONDS.toNanos(60);

    private static long lastUse;
    private static boolean built;
    private static boolean watched;

    /** Seconds the fixer stays after its last use; 0: for good. Before plugins load. */
    public static void keep(long seconds) {
        synchronized (DataFixers.class) {
            keepNanos = TimeUnit.SECONDS.toNanos(Math.max(0, seconds));
        }
    }

    /** Builds the fixer if it is not there and notes the use. Holding {@code DataFixers.class}. */
    public static void acquire() {
        if (!built) {
            long start = System.nanoTime();
            try {
                BUILD.invokeExact();
            } catch (Throwable t) {
                throw new IllegalStateException("Mojang's data fixer could not be built", t);
            }
            built = true;
            log(
                    NmsHost.DEBUG,
                    "built Mojang's data fixer in " + (System.nanoTime() - start) / 1_000_000
                            + " ms (a plugin upgrades old data)");
        }
        lastUse = System.nanoTime();
        if (!watched && keepNanos > 0) {
            watched = true;
            Thread thread = new Thread(DataFixerLease::watch, "Open Bukkit Layer NMS data fixer release");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }
    }

    /** Releases the fixer once it was not used for {@code keepNanos}. */
    private static void watch() {
        boolean released;
        while (true) {
            long wait;
            synchronized (DataFixers.class) {
                long idle = System.nanoTime() - lastUse;
                if (keepNanos == 0) {
                    watched = false;
                    return;
                }
                if (idle >= keepNanos) {
                    released = release();
                    watched = false;
                    break;
                }
                wait = keepNanos - idle;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(wait);
            } catch (InterruptedException e) {
                return;
            }
        }
        NmsHost host = Nms.host();
        if (released && host != null) {
            host.heapReleased();
        }
    }

    /** Drops the fixer and DataFixerUpper's caches that hold on to it. */
    private static boolean release() {
        try {
            DataFixers.class.getField("DATA_FIXER").set(null, null);
            DataFixers.class.getField("FILE_FIXER").set(null, null);
        } catch (ReflectiveOperationException e) {
            log(NmsHost.INFO, "Mojang's data fixer stays: " + e);
            return false;
        }
        built = false;
        // DataFixerUpper's static caches (rewrite results, folds, tagged choice types) hold on
        // to the rules and schemas of the fixer; they only save work, so they start empty again.
        for (String name : CACHES) {
            try {
                Class<?> owner = Class.forName(name, false, DSL.class.getClassLoader());
                for (java.lang.reflect.Field f : owner.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                            && Map.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        ((Map<?, ?>) f.get(null)).clear();
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                log(NmsHost.INFO, "a cache of the data fixer stays (" + name + "): " + e);
            }
        }
        log(
                NmsHost.DEBUG,
                "released Mojang's data fixer (unused for " + TimeUnit.NANOSECONDS.toSeconds(keepNanos) + " s)");
        return true;
    }

    private static void log(int level, String message) {
        NmsHost host = Nms.host();
        if (host != null) {
            host.log(level, "NMS mode: " + message);
        }
    }
}
