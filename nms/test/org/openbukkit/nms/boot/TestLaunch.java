// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs {@code org.openbukkit.nms.SelfTest} inside a {@link MojangLoader}, with the layer's classes
 * in a loader of their own beside it, as NMS mode does:
 * {@code java -cp <only the boot packages of the nms and test classes>:<libraries>
 * org.openbukkit.nms.boot.TestLaunch <layer classes:its services:API jar> <nms classes:test classes:Mojang jars>}.
 */
public final class TestLaunch {
    private TestLaunch() {}

    /** The layer's loader: what Mojang's loader owns comes from there, also what only it has. */
    private static final class Layer extends URLClassLoader {
        private MojangLoader mojang;

        Layer(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        /** The layer's classes go before those of the API jar with the same name. */
        Class<?> own(String name) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) return loaded;
                if (findResource(name.replace('.', '/') + ".class") != null) return findClass(name);
            }
            return super.loadClass(name, false);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (MojangLoader.owns(name)) {
                return mojang.loadClass(name);
            }
            try {
                return own(name);
            } catch (ClassNotFoundException e) {
                return mojang.loadClass(name);
            }
        }
    }

    private static URL[] urls(String classPath) throws MalformedURLException {
        List<URL> urls = new ArrayList<>();
        for (String p : classPath.split(File.pathSeparator)) {
            urls.add(new File(p).toURI().toURL());
        }
        return urls.toArray(URL[]::new);
    }

    @SuppressWarnings("resource") // the loaders live as long as the test
    public static void main(String[] args) throws Exception {
        ClassLoader app = TestLaunch.class.getClassLoader();
        Layer layer = new Layer(urls(args[0]), app);
        ClassLoader shared = new ClassLoader(app) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                return MojangLoader.owns(name) ? app.loadClass(name) : layer.own(name);
            }

            @Override
            public URL getResource(String name) {
                return layer.getResource(name);
            }

            @Override
            public java.util.Enumeration<URL> getResources(String name) throws java.io.IOException {
                return layer.getResources(name);
            }
        };
        layer.mojang = new MojangLoader(urls(args[1]), shared);
        Thread.currentThread().setContextClassLoader(layer.mojang);
        Class.forName("org.openbukkit.nms.SelfTest", true, layer.mojang)
                .getMethod("main", String[].class)
                .invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
    }
}
