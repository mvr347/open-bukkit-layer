// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.boot;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.UnresolvedAddressException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Makes sure jars are there with the SHA-256 they must have. Files that are there and right are used
 * without any network access; the others are downloaded beside their place, checked and only then
 * renamed. Every wait has a limit, so a dead or stalled server cannot hold up the start for good.
 */
public final class LibraryDownload {
    /** A file: its place, its SHA-256 and the addresses that have it, tried in this order. */
    public record Library(Path file, String sha256, List<String> urls) {}

    /** A file that is still not there, and why its last download failed. */
    public record Missing(Library library, String reason) {}

    /** How many files were downloaded, and the ones that are still missing. */
    public record Result(int downloaded, List<Missing> missing) {}

    /**
     * The limits: connecting, no further data, one download, all of them together; then how often
     * the addresses of a file are gone through and the pause before the second time (longer each time).
     */
    public record Limits(Duration connect, Duration silence, Duration file, Duration all, int rounds, Duration pause) {}

    public static final Limits LIMITS = new Limits(
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            Duration.ofMinutes(5),
            Duration.ofMinutes(10),
            3,
            Duration.ofSeconds(2));

    /** Downloads at a time. */
    private static final int PARALLEL = 8;

    private final Limits limits;
    private final HttpClient http;
    private final long start = System.nanoTime();
    /** No server could be reached for a file: the files not begun yet are not tried. */
    private volatile boolean unreachable;

    private final AtomicBoolean warned = new AtomicBoolean();

    private LibraryDownload(Limits limits) {
        this.limits = limits;
        http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(limits.connect)
                .build();
    }

    /** Checks the files side by side and downloads the ones that are missing or damaged. */
    public static Result fetch(List<Library> libraries, Limits limits) {
        List<Library> wanted =
                libraries.parallelStream().filter(l -> !present(l)).toList();
        if (wanted.isEmpty()) {
            return new Result(0, List.of());
        }
        LibraryDownload download = new LibraryDownload(limits);
        List<Missing> missing = new ArrayList<>();
        ExecutorService threads = Executors.newFixedThreadPool(
                Math.min(PARALLEL, wanted.size()),
                Thread.ofPlatform().daemon().name("openbukkit-download-", 0).factory());
        try {
            List<Future<String>> results = new ArrayList<>();
            for (Library library : wanted) {
                results.add(threads.submit(() -> download.get(library)));
            }
            for (int i = 0; i < wanted.size(); i++) {
                String reason;
                try {
                    reason = results.get(i).get();
                } catch (ExecutionException e) {
                    reason = String.valueOf(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    reason = "interrupted";
                }
                if (reason != null) {
                    missing.add(new Missing(wanted.get(i), reason));
                }
            }
        } finally {
            threads.shutdownNow();
            download.http.shutdownNow();
        }
        return new Result(wanted.size() - missing.size(), missing);
    }

    private static boolean present(Library library) {
        try {
            return Files.isRegularFile(library.file) && sha256(library.file).equals(library.sha256);
        } catch (IOException e) {
            return false;
        }
    }

    /** Downloads one file; null once it is there, else why not. */
    private String get(Library library) throws InterruptedException {
        String reason = "not tried after another file failed";
        boolean answered = false;
        Path part = library.file.resolveSibling(library.file.getFileName() + ".part");
        for (int round = 0; round < limits.rounds; round++) {
            for (String url : library.urls) {
                if (unreachable) {
                    return reason;
                }
                if (System.nanoTime() - start >= limits.all.toNanos()) {
                    return "the downloads took longer than " + text(limits.all) + " (" + reason + ")";
                }
                try {
                    Files.createDirectories(library.file.getParent());
                    int status = download(url, part);
                    answered = true;
                    if (status != 200) {
                        throw new IOException("HTTP status " + status);
                    }
                    if (!sha256(part).equals(library.sha256)) {
                        throw new IOException("the file is damaged or another one (wrong SHA-256)");
                    }
                    Files.move(part, library.file, StandardCopyOption.REPLACE_EXISTING);
                    return null;
                } catch (IOException e) {
                    reason = URI.create(url).getHost() + ": " + why(e);
                    if (warned.compareAndSet(false, true)) {
                        Native.log(
                                SoulCore.LOG_LEVEL_WARN,
                                "Downloading " + url + " failed (" + why(e) + "); trying again for a while");
                    }
                } finally {
                    delete(part);
                }
            }
            if (round + 1 < limits.rounds) {
                Thread.sleep(limits.pause.multipliedBy(round + 1L));
            }
        }
        if (!answered) {
            unreachable = true;
        }
        return reason;
    }

    /**
     * Downloads into {@code to} and returns the HTTP status. A request's own timeout ends with the
     * answer's headers on some Java releases, so the body is watched here.
     */
    private int download(String url, Path to) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<Path>> answer = http.sendAsync(
                HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofFile(
                        to, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
        long begun = System.nanoTime();
        long moved = begun;
        long size = -1;
        long tick = Math.clamp(limits.silence.toMillis() / 10, 10, 500);
        try {
            while (true) {
                try {
                    return answer.get(tick, TimeUnit.MILLISECONDS).statusCode();
                } catch (TimeoutException e) {
                    long now = System.nanoTime();
                    long length = to.toFile().length();
                    if (length != size) {
                        size = length;
                        moved = now;
                    }
                    if (now - moved >= limits.silence.toNanos()) {
                        throw new IOException("no data for " + text(limits.silence));
                    }
                    if (now - begun >= limits.file.toNanos()) {
                        throw new IOException("not complete after " + text(limits.file));
                    }
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
                }
            }
        } finally {
            answer.cancel(true);
        }
    }

    private static void delete(Path part) {
        try {
            Files.deleteIfExists(part);
        } catch (IOException e) {
            // overwritten by the next download, never used as it is
        }
    }

    private static String text(Duration limit) {
        return limit.toMinutes() > 1 ? limit.toMinutes() + " minutes" : limit.toSeconds() + " seconds";
    }

    /** The reason of a failure for the console: Java's connection errors often have no message. */
    private static String why(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof UnresolvedAddressException) {
                return "the host name was not found";
            }
        }
        if (e instanceof ConnectException && e.getMessage() == null) {
            return "no connection";
        }
        return e.getMessage() == null || e instanceof java.nio.file.FileSystemException ? e.toString() : e.getMessage();
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
