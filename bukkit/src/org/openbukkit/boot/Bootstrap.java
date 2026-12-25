// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.boot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.foreign.MemorySegment;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.JvmPlugin;
import org.openbukkit.jvm.Native;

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

    /** Library downloads: connecting, and the whole download of one jar. */
    private static final java.time.Duration CONNECT_TIMEOUT = java.time.Duration.ofSeconds(10),
            DOWNLOAD_TIMEOUT = java.time.Duration.ofMinutes(2);

    /** Libraries downloaded at this start (not found or damaged in the libraries folder). */
    private static final java.util.concurrent.atomic.AtomicInteger DOWNLOADED =
            new java.util.concurrent.atomic.AtomicInteger();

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
            // Checked (SHA-256) or downloaded side by side: one after the other took a tenth of
            // a second of every start (#594). The order stays.
            long checking = System.nanoTime();
            for (Path library : lines("/libraries.txt").parallelStream()
                    .map(line -> {
                        try {
                            return library(dir, line);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    })
                    .toList()) {
                urls.add(library.toUri().toURL());
            }
            if (DOWNLOADED.get() > 0) {
                Native.log(
                        SoulCore.LOG_LEVEL_INFO,
                        "Downloaded " + DOWNLOADED.get() + " libraries of the layer into " + dir + " (once) in "
                                + (System.nanoTime() - checking) / 1_000_000 + " ms");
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

    /** {@code group:artifact:version sha256}: the jar, downloaded once into {@code dir}. */
    private static Path library(Path dir, String line) throws Exception {
        String[] parts = line.split("\\s+");
        String[] gav = parts[0].split(":");
        String path = gav[0].replace('.', '/') + "/" + gav[1] + "/" + gav[2] + "/" + gav[1] + "-" + gav[2] + ".jar";
        Path file = dir.resolve(path);
        if (Files.isRegularFile(file) && sha256(file).equals(parts[1])) {
            return file;
        }
        Files.createDirectories(file.getParent());
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        for (String repo : REPOSITORIES) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(repo + path))
                    .timeout(DOWNLOAD_TIMEOUT)
                    .build();
            Path tmp = file.resolveSibling(file.getFileName() + ".part");
            HttpResponse<Path> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofFile(tmp));
            } catch (IOException e) {
                // unreachable or too slow: the next repository
                Files.deleteIfExists(tmp);
                continue;
            }
            if (response.statusCode() == 200 && sha256(tmp).equals(parts[1])) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                DOWNLOADED.incrementAndGet();
                Native.log(SoulCore.LOG_LEVEL_DEBUG, "Downloaded " + parts[0] + " from " + repo);
                return file;
            }
            Files.deleteIfExists(tmp);
        }
        throw new IOException("cannot download " + parts[0] + " (checked SHA-256 " + parts[1] + ")");
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
