// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import static java.lang.foreign.ValueLayout.ADDRESS;

import java.io.File;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import org.openbukkit.abi.SoulCore;

/** Entry point called by the native library once the JVM is up. */
public final class Boot {
    private Boot() {}

    private static volatile JvmPlugin plugin;
    /** The class loader of the main jar; a new one for each load. */
    private static URLClassLoader main;
    /** The slots of the native call table ({@code CALLS} in lib.rs). */
    private static final int CALL_ENABLE = 0;

    private static final int CALL_DISABLE = 1;
    private static final int CALL_NOOP = 2;
    private static final int CALL_UPCALL_LOOP = 3;
    private static final int CALL_MARK_THREAD = 4;
    private static final int CALL_RESIDENT = 5;
    private static final int CALLS = 6;
    /** What {@link #load} answers for a {@link StartRefused} ({@code START_REFUSED} in lib.rs). */
    private static final int START_REFUSED = 1000;
    /** Whether the native call table holds this class's enable and disable. */
    private static boolean linked;

    /**
     * Called through JNI by the native library: when the server starts the plugin, and again
     * when it loads it anew while it runs ({@code soulshale plugins reload}); then the old Java
     * plugin, already disabled, is unloaded first and a new one loads from the jar on disk.
     *
     * @param host the host's root table ({@code HostRoot})
     * @param id the plugin id
     * @param calls the native call table: enable and disable (written here), then two
     *     functions for measurements, the one {@link Native} calls on a thread's first upcall and
     *     {@link Native#resident}
     * @return a status of {@link SoulCore.status}, or {@link #START_REFUSED}
     */
    public static int load(long host, int id, long calls) {
        try {
            if (plugin != null) {
                unload();
            }
            Native.init(host, id, calls);
            Native.loads++;
            if (!linked) {
                // openbukkit-jvm's own CALLS array (lib.rs), not a record of the plugin ABI
                MemorySegment table = MemorySegment.ofAddress(calls).reinterpret(CALLS * ADDRESS.byteSize());
                var lookup = MethodHandles.lookup();
                var type = MethodType.methodType(int.class, MemorySegment.class);
                table.setAtIndex(
                        ADDRESS,
                        CALL_ENABLE,
                        Native.upcall(lookup.findStatic(Boot.class, "enable", type), SoulCore.Fn.LifecycleFn));
                table.setAtIndex(
                        ADDRESS,
                        CALL_DISABLE,
                        Native.upcall(lookup.findStatic(Boot.class, "disable", type), SoulCore.Fn.LifecycleFn));
                Native.noop = table.getAtIndex(ADDRESS, CALL_NOOP).address();
                Native.upcallLoop = table.getAtIndex(ADDRESS, CALL_UPCALL_LOOP).address();
                Native.linkMarkThread(table.getAtIndex(ADDRESS, CALL_MARK_THREAD));
                Native.resident = table.getAtIndex(ADDRESS, CALL_RESIDENT).address();
                Exit.install();
                linked = true;
            }
            // The expanded class path, e.g. for the training run of an AOT cache.
            java.nio.file.Files.writeString(
                    java.nio.file.Path.of(System.getProperty("openbukkit.jvm.dir"), "class-path.txt"),
                    System.getProperty("java.class.path"));
            String jar = System.getProperty("openbukkit.jvm.main-jar");
            String main = System.getProperty("openbukkit.jvm.main-class");
            URLClassLoader loader = new URLClassLoader(
                    "openbukkit-jvm-main", new URL[] {new File(jar).toURI().toURL()}, Boot.class.getClassLoader());
            Boot.main = loader;
            Thread.currentThread().setContextClassLoader(loader);
            JvmPlugin created = (JvmPlugin)
                    Class.forName(main, true, loader).getConstructor().newInstance();
            plugin = created;
            Exit.stopping = false;
            created.load();
            return SoulCore.STATUS_OK;
        } catch (StartRefused e) {
            e.getMessage().lines().forEach(line -> Native.log(SoulCore.LOG_LEVEL_ERROR, line));
            return START_REFUSED;
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "openbukkit-jvm: the Java plugin failed to load: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        } finally {
            // JNI load has no upcall guard to rewind its last arguments.
            Native.scratch();
        }
    }

    /** Drops the old Java plugin (already disabled) and everything that keeps its classes. */
    private static void unload() {
        JvmPlugin old = plugin;
        plugin = null;
        try {
            old.unload();
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "openbukkit-jvm: unloading the Java plugin failed: " + Native.trace(t));
        }
        Native.releaseUpcalls();
        Leftovers.clear(main, Boot.class.getClassLoader());
        try {
            main.close();
        } catch (java.io.IOException e) {
            // the jar stays open until the loader is collected
        }
        main = null;
    }

    private static int enable(MemorySegment ctx) {
        JvmPlugin plugin = Boot.plugin;
        if (plugin == null) {
            return SoulCore.STATUS_ERROR;
        }
        try {
            return plugin.enable(ctx);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "enable failed: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        }
    }

    private static int disable(MemorySegment ctx) {
        JvmPlugin plugin = Boot.plugin;
        if (plugin == null) {
            return SoulCore.STATUS_OK;
        }
        Exit.stopping = true;
        try {
            return plugin.disable(ctx);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "disable failed: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        }
    }
}
