// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.boot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.JvmPlugin;
import org.openbukkit.jvm.Native;
import org.openbukkit.jvm.StartRefused;

/**
 * Starts the layer: makes sure the Paper API and its libraries are present (downloaded from
 * their Maven repositories at first start, checked by SHA-256, never shipped with the layer), then
 * loads {@code org.openbukkit.Layer} with them on its class path. This class must not refer
 * to any API class.
 */
public final class Bootstrap implements JvmPlugin {
    private static final String[] REPOSITORIES = {
        "https://repo.papermc.io/repository/maven-public/", "https://repo.maven.apache.org/maven2/",
    };

    private JvmPlugin layer;
    /** The layer's own class loader; null when the layer is on the JVM's class path. */
    private LayerLoader loader;

    @Override
    public void load() throws Exception {
        long start = System.nanoTime();
        ClassLoader own = Bootstrap.class.getClassLoader();
        ClassLoader loader;
        if (available(own, "org.bukkit.Bukkit")) {
            // Everything is on the JVM's class path already (e.g. for an AOT/CDS cache).
            loader = own;
        } else {
            Path dir = Path.of(System.getProperty("openbukkit.jvm.dir"), "libraries");
            List<URL> urls = new ArrayList<>();
            urls.add(Path.of(System.getProperty("openbukkit.jvm.main-jar"))
                    .toUri()
                    .toURL());
            for (Path library : libraries(dir)) {
                urls.add(library.toUri().toURL());
            }
            loader = new LayerLoader(urls.toArray(URL[]::new), ClassLoader.getSystemClassLoader());
            this.loader = (LayerLoader) loader;
        }
        Thread.currentThread().setContextClassLoader(loader);
        layer = (JvmPlugin) Class.forName("org.openbukkit.Layer", true, loader)
                .getConstructor()
                .newInstance();
        Native.log(
                SoulCore.LOG_LEVEL_DEBUG,
                "Open Bukkit Layer classes ready in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        layer.load();
    }

    @Override
    public int enable(MemorySegment ctx) {
        if (loader != null) {
            // As at the start, when the server thread loaded the layer.
            Thread.currentThread().setContextClassLoader(loader);
        }
        return layer.enable(ctx);
    }

    @Override
    public int disable(MemorySegment ctx) {
        return layer.disable(ctx);
    }

    @Override
    public void unload() {
        try {
            layer.unload();
        } finally {
            layer = null;
            if (loader != null) {
                try {
                    loader.close();
                } catch (IOException e) {
                    // the jars stay open until the loader is collected
                }
                loader = null;
            }
        }
    }

    private static boolean available(ClassLoader loader, String name) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static List<String> lines(String resource) throws IOException {
        try (InputStream in = Bootstrap.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("missing resource " + resource);
            }
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .lines()
                    .map(String::strip)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .toList();
        }
    }

    /**
     * The jars of {@code libraries.txt}, in its order. Checked or downloaded side by side: one after
     * the other took a tenth of a second of every start (#594).
     */
    private static List<Path> libraries(Path dir) throws Exception {
        long start = System.nanoTime();
        List<LibraryDownload.Library> libraries =
                lines("/libraries.txt").stream().map(line -> library(dir, line)).toList();
        LibraryDownload.Result result = LibraryDownload.fetch(libraries, LibraryDownload.LIMITS);
        if (result.downloaded() > 0) {
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "Downloaded " + result.downloaded() + " libraries of the layer into " + dir + " (once) in "
                            + (System.nanoTime() - start) / 1_000_000 + " ms");
        }
        if (!result.missing().isEmpty()) {
            boolean running = worldsExist();
            String message = missing(result.missing(), running);
            // As Paper, whose launcher ends the process when a file it needs cannot be downloaded:
            // a server without its plugins has no protection either. A running server goes on.
            throw running ? new IOException(message) : new StartRefused(message);
        }
        return libraries.stream().map(LibraryDownload.Library::file).toList();
    }

    /** A line of {@code libraries.txt}: {@code group:artifact:version sha256}. */
    private static LibraryDownload.Library library(Path dir, String line) {
        String[] parts = line.split("\\s+");
        String[] gav = parts[0].split(":");
        String path = gav[0].replace('.', '/') + "/" + gav[1] + "/" + gav[2] + "/" + gav[1] + "-" + gav[2] + ".jar";
        return new LibraryDownload.Library(
                dir.resolve(path),
                parts[1],
                Arrays.stream(REPOSITORIES).map(repo -> repo + path).toList());
    }

    /** What the console says about libraries that are not there: which, from where, why and what to do. */
    static String missing(List<LibraryDownload.Missing> missing, boolean running) {
        StringBuilder out = new StringBuilder(
                "Java plugins cannot run: " + missing.size() + " of the layer's libraries could not be downloaded:\n");
        for (LibraryDownload.Missing m : missing) {
            out.append("  ")
                    .append(m.library().file().toAbsolutePath().normalize())
                    .append(" from ")
                    .append(m.library().urls().getFirst())
                    .append(" (")
                    .append(m.reason())
                    .append(")\n");
        }
        return out.append("Check the server's internet connection (DNS, firewall, proxy) and ")
                .append(running ? "load the plugins again" : "start the server again")
                .append(", or download these files on another computer and place them at these paths.")
                .toString();
    }

    /** Whether the server runs already and loads the layer now: it has worlds to save. */
    private static boolean worldsExist() {
        boolean[] any = {false};
        Native.forEach(sink -> SoulWorlds.list(Native.plugin, sink), world -> any[0] = true);
        return any[0];
    }
}
