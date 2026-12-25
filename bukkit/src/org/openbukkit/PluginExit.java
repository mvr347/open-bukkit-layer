// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * {@code System.exit} and {@code Runtime.exit} in plugin classes: on Paper they stop the server,
 * which saves its worlds and players first. Here the JVM is a guest in the server's process and
 * ending it would end the server at once, so the calls are rewritten when a class loads to ask
 * for a normal stop. As the real ones they never return: a thread of the server leaves the
 * plugin's code with an {@link Stopping} error, because the stop needs the thread; a thread of
 * the plugin's own waits for the end of the process. {@code Runtime.halt} stays as it is (it
 * saves nothing on Paper either). Calls from elsewhere (a library) end in the shutdown hook
 * of {@code openbukkit-jvm} ({@code org.openbukkit.jvm.Exit}).
 */
public final class PluginExit {
    private PluginExit() {}

    /** The method name as a constant pool entry: classes without it are not looked at. */
    private static final byte[] NAME = "\1\0\4exit".getBytes(StandardCharsets.ISO_8859_1);

    private static final ClassDesc SELF = ClassDesc.of("org.openbukkit.PluginExit");
    private static final MethodTypeDesc EXIT = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int);
    private static final CallRewrite.Target SYSTEM = new CallRewrite.Target(SELF, "exit", EXIT);
    private static final CallRewrite.Target RUNTIME =
            new CallRewrite.Target(SELF, "exit", EXIT.insertParameterTypes(0, ClassDesc.of("java.lang.Runtime")));

    private static final AtomicBoolean asked = new AtomicBoolean();

    /** Unwinds a server thread out of the plugin code that ended the server. */
    static final class Stopping extends Error {
        private static final long serialVersionUID = 1L;

        private Stopping(int code) {
            super("System.exit(" + code + "): the server saves and stops", null, false, false);
        }
    }

    // Called by rewritten plugin classes.

    /** {@code System.exit(code)}. */
    public static void exit(int code) {
        if (asked.compareAndSet(false, true) && !Layer.server.stopping) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "A plugin ends the server (System.exit(" + code + ")): the server saves and stops. Called"
                            + caller());
            Layer.server.shutdown();
        }
        if (Ctx.primary() || Native.hostThread()) {
            throw new Stopping(code);
        }
        while (true) {
            LockSupport.park();
        }
    }

    /** {@code runtime.exit(code)}. */
    public static void exit(Runtime runtime, int code) {
        exit(code);
    }

    /** Where the plugin called from. */
    private static String caller() {
        return StackWalker.getInstance()
                .walk(frames -> frames.filter(f -> !f.getClassName().equals(PluginExit.class.getName()))
                        .findFirst())
                .map(f -> " at " + f.toStackTraceElement())
                .orElse(" from an unknown place");
    }

    /** The class with its calls redirected. */
    static byte[] rewrite(byte[] bytes, VPluginClassLoader plugin) {
        return LegacyNames.indexOf(bytes, NAME) < 0
                ? bytes
                : CallRewrite.rewrite(bytes, plugin, PluginExit::redirected);
    }

    private static CallRewrite.Target redirected(InvokeInstruction ii) {
        if (!ii.name().equalsString("exit") || !ii.typeSymbol().equals(EXIT)) {
            return null;
        }
        String owner = ii.owner().asInternalName();
        if (ii.opcode() == Opcode.INVOKESTATIC && owner.equals("java/lang/System")) {
            return SYSTEM;
        }
        return ii.opcode() == Opcode.INVOKEVIRTUAL && owner.equals("java/lang/Runtime") ? RUNTIME : null;
    }
}
