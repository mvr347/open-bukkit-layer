// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.jvm.Leftovers;

/** A plugin that ends the JVM ({@link PluginExit}) and the shutdown hooks of plugins. */
final class SelfTestExit {
    private SelfTestExit() {}

    /** Calls a plugin may make; read as a class file and defined anew, rewritten. */
    public static final class Calls implements Runnable {
        static volatile boolean ran;

        @Override
        public void run() {
            ran = true;
            if (Boolean.getBoolean("openbukkit.test.never")) {
                System.exit(3);
                Runtime.getRuntime().exit(4);
            }
        }
    }

    private static final class Plugin extends ClassLoader {
        private Plugin(ClassLoader parent) {
            super(parent);
        }

        private Class<?> define(byte[] bytes) {
            return defineClass(Calls.class.getName(), bytes, 0, bytes.length);
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    static void run() throws Exception {
        byte[] bytes;
        try (var in = Calls.class.getResourceAsStream("SelfTestExit$Calls.class")) {
            bytes = in.readAllBytes();
        }
        byte[] rewritten = PluginExit.rewrite(bytes, null);
        long own = java.lang.classfile.ClassFile.of().parse(rewritten).methods().stream()
                .flatMap(m -> m.code().stream())
                .flatMap(c -> c.elementStream())
                .filter(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && ii.name().equalsString("exit")
                        && ii.owner().asInternalName().equals("org/openbukkit/PluginExit"))
                .count();
        check(own == 2, "exit: System.exit and Runtime.exit of a plugin class ask the server to stop");
        byte[] other =
                SelfTestExit.class.getResourceAsStream("SelfTestSpark.class").readAllBytes();
        check(PluginExit.rewrite(other, null) == other, "exit: other classes stay as they are");

        Class<?> plugin = new Plugin(Layer.class.getClassLoader()).define(rewritten);
        Thread hook = new Thread((Runnable) plugin.getConstructor().newInstance(), "plugin-hook");
        Thread layers = new Thread(new Calls(), "layer-hook");
        Runtime.getRuntime().addShutdownHook(hook);
        Runtime.getRuntime().addShutdownHook(layers);
        Leftovers.runShutdownHooks(Layer.class.getClassLoader());
        java.lang.reflect.Field ran = plugin.getDeclaredField("ran");
        ran.setAccessible(true);
        check(ran.getBoolean(null) && !hook.isAlive(), "exit: a plugin's shutdown hook runs at the stop");
        check(Runtime.getRuntime().removeShutdownHook(layers), "exit: other shutdown hooks stay registered");
        java.io.File folder = java.nio.file.Files.createTempDirectory("exit").toFile();
        java.io.File file = new java.io.File(folder, "pack.zip");
        folder.deleteOnExit();
        check(file.createNewFile(), "exit: a file for the stop");
        file.deleteOnExit();
        Leftovers.deleteExitFiles();
        check(!file.exists() && !folder.exists(), "exit: files of deleteOnExit are deleted at the stop");
        file.deleteOnExit();
    }
}
