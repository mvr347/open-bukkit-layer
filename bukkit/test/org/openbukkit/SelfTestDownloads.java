// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.openbukkit.boot.LibraryDownload;
import org.openbukkit.boot.LibraryDownload.Library;
import org.openbukkit.boot.LibraryDownload.Limits;

/** The downloads of the layer's libraries ({@link LibraryDownload}) against a server that misbehaves. */
final class SelfTestDownloads {
    private SelfTestDownloads() {}

    private static final byte[] JAR = "a library ".repeat(5000).getBytes(StandardCharsets.UTF_8);
    private static final Limits QUICK = new Limits(
            Duration.ofSeconds(2),
            Duration.ofMillis(300),
            Duration.ofSeconds(5),
            Duration.ofSeconds(20),
            3,
            Duration.ofMillis(10));

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    static void run() throws Exception {
        Path dir = Files.createTempDirectory("openbukkit-downloads");
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        var threads = Executors.newCachedThreadPool();
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger asked = new AtomicInteger();
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            try (exchange) {
                switch (exchange.getRequestURI().getPath()) {
                    case "/busy-then-damaged.jar" -> {
                        int n = asked.get();
                        exchange.sendResponseHeaders(n == 1 ? 503 : 200, n == 1 ? -1 : JAR.length);
                        if (n > 1) {
                            byte[] body = JAR.clone();
                            body[7] ^= (byte) (n == 2 ? 1 : 0);
                            exchange.getResponseBody().write(body);
                        }
                    }
                    case "/damaged.jar" -> {
                        exchange.sendResponseHeaders(200, 3);
                        exchange.getResponseBody().write(new byte[3]);
                    }
                    case "/stalls.jar" -> {
                        exchange.sendResponseHeaders(200, JAR.length);
                        exchange.getResponseBody().write(JAR, 0, 1000);
                        exchange.getResponseBody().flush();
                        done.await();
                    }
                    case "/good.jar" -> {
                        exchange.sendResponseHeaders(200, JAR.length);
                        exchange.getResponseBody().write(JAR);
                    }
                    default -> exchange.sendResponseHeaders(404, -1);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            Path file = dir.resolve("a/b.jar");
            var result = LibraryDownload.fetch(List.of(library(file, base + "/busy-then-damaged.jar")), QUICK);
            check(
                    result.downloaded() == 1 && asked.get() == 3 && right(file) && alone(file),
                    "downloads: an error and a damaged file are tried again");

            asked.set(0);
            Files.write(file, new byte[10]);
            result = LibraryDownload.fetch(List.of(library(file, base + "/stalls.jar", base + "/good.jar")), QUICK);
            check(
                    result.downloaded() == 1 && asked.get() == 2 && right(file) && alone(file),
                    "downloads: a stalled download ends and the next address replaces a damaged file");

            Path other = dir.resolve("c/d.jar");
            result = LibraryDownload.fetch(
                    List.of(library(file, base + "/damaged.jar"), library(other, base + "/damaged.jar")), QUICK);
            check(
                    result.missing().size() == 1
                            && result.missing().getFirst().library().file().equals(other)
                            && result.missing().getFirst().reason().contains("SHA-256")
                            && !Files.exists(other)
                            && alone(other),
                    "downloads: a damaged file never stays, one that is there is not asked for");
        } finally {
            done.countDown();
            server.stop(0);
            threads.shutdownNow();
        }

        // Nobody listens on the port any more.
        Path file = dir.resolve("a/b.jar");
        var result = LibraryDownload.fetch(List.of(library(file, base + "/good.jar")), QUICK);
        check(result.downloaded() == 0 && result.missing().isEmpty(), "downloads: a full cache needs no server");
        List<Library> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(library(dir.resolve("e/" + i + ".jar"), base + "/good.jar"));
        }
        long start = System.nanoTime();
        result = LibraryDownload.fetch(many, QUICK);
        check(
                result.missing().size() == 40 && System.nanoTime() - start < 10_000_000_000L,
                "downloads: without a server the start is not held up and every missing file is named");
        try (var files = Files.walk(dir)) {
            for (Path left : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(left);
            }
        }
    }

    private static Library library(Path file, String... urls) throws Exception {
        return new Library(
                file,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JAR)),
                List.of(urls));
    }

    private static boolean right(Path file) throws Exception {
        return java.util.Arrays.equals(Files.readAllBytes(file), JAR);
    }

    /** Whether no partial file lies beside this one. */
    private static boolean alone(Path file) {
        return !Files.exists(file.resolveSibling(file.getFileName() + ".part"));
    }
}
