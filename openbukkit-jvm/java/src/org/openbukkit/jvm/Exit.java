// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import java.util.Map;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCore;

/**
 * Java code that ends the JVM ({@code System.exit}) while the server runs: the JVM's shutdown
 * hook asks the server to stop and waits, so that worlds and players are saved before the process
 * ends. The server ends the process itself when it is done.
 */
final class Exit {
    private Exit() {}

    /** The longest wait for the server's stop. */
    private static final long WAIT_MILLIS = 5 * 60 * 1000;

    /** The server thread, which loads the plugins and stops the server. */
    private static Thread server;
    /** The server stops (or loads the Java plugin anew). */
    static volatile boolean stopping;

    /** Watches for the end of the JVM; called on the server thread. */
    static void install() {
        server = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(Exit::stop, "openbukkit-exit"));
    }

    private static void stop() {
        for (Map.Entry<Thread, StackTraceElement[]> thread :
                Thread.getAllStackTraces().entrySet()) {
            if (!exits(thread.getValue())) {
                continue;
            }
            if (thread.getKey() == server || Native.owns(thread.getKey())) {
                // The stop needs this thread, which is held in System.exit for good.
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "openbukkit-jvm: Java code ends the process on the server's own thread: what changed"
                                + " since the last save is lost");
                return;
            }
        }
        if (!stopping) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "openbukkit-jvm: Java code ends the process (System.exit): the server saves and stops first");
            String stop = ServerCommands.line("stop");
            int status = SoulCommands.run_console(
                    Native.plugin, Native.scratch().reset().str(stop));
            if (status != SoulCore.STATUS_OK) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "openbukkit-jvm: the server took no stop (" + status + ")");
                return;
            }
        }
        try {
            Thread.sleep(WAIT_MILLIS);
        } catch (InterruptedException e) {
            // the process ends now
        }
    }

    /** Whether a thread with this stack is in {@code System.exit}. */
    private static boolean exits(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (frame.getClassName().equals("java.lang.Shutdown")) {
                return true;
            }
        }
        return false;
    }
}
