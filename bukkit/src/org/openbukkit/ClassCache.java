// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Writes the class cache of {@code jvm.class-cache} (#580) after a start that recorded it
 * ({@code -Dopenbukkit.jvm.class-cache}, set by openbukkit-jvm): a CDS archive of the classes
 * loaded so far, which later starts map instead of loading them again. openbukkit-jvm records the
 * loaded classes ({@code jvm-classes.classlist}) next to the archive and hands over this JVM's
 * options ({@code -Dopenbukkit.jvm.class-cache.args}, never read back from a file); a separate
 * {@code java -Xshare:dump} process with these options writes it.
 * This JVM never dumps itself: HotSpot crashes at the next lambda it links after a
 * {@code VM.cds dynamic_dump} (#603). The dump takes a few seconds of a core, so it waits until
 * nobody is online and the server is idle (no world generation, #700). On success the pending key openbukkit-jvm wrote next to the archive becomes
 * the archive's key.
 *
 * <p>Small hosts (#618, #704): the dump process gets a small heap of its own and is the kernel's
 * first choice when memory runs out ({@code oom_score_adj}); it only starts when the memory limit
 * (cgroup, else the machine's available memory) leaves room for it. Its memory grows with the
 * number of classes, so when the limit leaves room for fewer than recorded, a later look writes
 * the classes loaded first (the start's own) instead of none. A failed write leaves its key in
 * {@code jvm-classes.failed}: openbukkit-jvm then does not record again for that key for a while,
 * so a host where it fails does not retry it at every start.
 */
final class ClassCache {
    private ClassCache() {}

    /** After the start: the plugins' first tasks load their classes too. */
    private static final long FIRST_MS = 20_000;

    private static final long RETRY_MS = 30_000;
    /** How long no plugin generator may have run before the dump starts. */
    private static final long GENERATION_QUIET_MS = 15_000;
    /** How long the process's CPU use is measured before the dump starts. */
    private static final long IDLE_SAMPLE_MS = 10_000;
    /** The most CPU the process may use meanwhile, in cores. */
    private static final double IDLE_CORES = 0.5;
    /** How long the dump waits for an idle server at most. */
    private static final long IDLE_WAIT_MAX_MS = 600_000;
    /** How often a write that waits for memory looks again. */
    private static final long MEMORY_RETRY_MS = 300_000;
    /** The longest the dump process may take. */
    private static final long DUMP_TIMEOUT_S = 300;
    /** The dump process's heap: it needs more than 40 MiB, a larger one saves nothing. */
    private static final int DUMP_HEAP_MIB = 64;
    /**
     * The dump process besides its heap: the JVM, and per recorded class its metadata, the dump's
     * tables and its part of the archive being built (measured #704: 902 MiB at the peak for
     * 19,600 classes, 775 MiB for 17,000), plus the archive file's pages until they reach the
     * disk.
     */
    private static final long DUMP_BASE_MIB = 40;

    private static final long DUMP_PER_CLASS_KIB = 44;
    /** What the server may grow meanwhile. */
    private static final long MARGIN_MIB = 64;
    /** Fewer classes than this are not worth a cache of their own. */
    private static final long MIN_CLASSES = 2_000;

    static void schedule(VServer server) {
        String archive = System.getProperty("openbukkit.jvm.class-cache");
        if (archive == null || archive.isEmpty()) {
            return;
        }
        Thread thread = new Thread(
                () -> {
                    boolean told = false;
                    int looks = 0;
                    try {
                        Thread.sleep(FIRST_MS);
                        long waitingSince = System.nanoTime();
                        while (!server.stopping) {
                            // nobody online, and the server idle: the dump takes a core and much memory
                            // for a while (it slowed a plugin's world creation down, #700); after a
                            // while it no longer waits for that
                            while ((!server.players.isEmpty() || !idle(waitingSince)) && !server.stopping) {
                                Thread.sleep(RETRY_MS);
                            }
                            if (server.stopping) {
                                return;
                            }
                            looks++;
                            // The heap the start grew to shrinks back first (nobody is online): what
                            // the plugins no longer use is free for the dump process.
                            System.gc();
                            Path path = Path.of(archive);
                            long classes = recordedClasses(path);
                            long free = freeMib();
                            // nothing tells the memory (no limit, unknown system): enough for all
                            long fit = free >= UNKNOWN_MIB
                                    ? Long.MAX_VALUE
                                    : (free - MARGIN_MIB - DUMP_HEAP_MIB - DUMP_BASE_MIB) * 1024 / DUMP_PER_CLASS_KIB;
                            if (fit >= classes) {
                                write(server, path, Long.MAX_VALUE, classes);
                                return;
                            }
                            // The memory may be busy for a while (a pregeneration): only a later look
                            // settles for the classes that fit.
                            if (looks > 1 && fit >= MIN_CLASSES) {
                                write(server, path, fit, classes);
                                return;
                            }
                            if (!told) {
                                told = true;
                                Native.log(
                                        SoulCore.LOG_LEVEL_INFO,
                                        "The JVM class cache waits for memory: writing all "
                                                + classes + " classes takes about " + needMib(classes) + " MiB, " + free
                                                + " MiB are free (" + (limited ? "memory limit" : "available memory")
                                                + "); in "
                                                + MEMORY_RETRY_MS / 60_000
                                                + " minutes it writes the ones that fit (jvm.class-cache = false turns"
                                                + " it off)");
                            }
                            Thread.sleep(MEMORY_RETRY_MS);
                        }
                    } catch (InterruptedException e) {
                        // the server stops
                    }
                },
                "Open Bukkit Layer class cache");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /**
     * Whether the server is idle enough for the dump: no plugin generator ran lately and the
     * process (server and plugins) used little CPU over the last seconds; true anyway once it
     * waited {@link #IDLE_WAIT_MAX_MS} since {@code since}.
     */
    private static boolean idle(long since) throws InterruptedException {
        if (System.nanoTime() - since > IDLE_WAIT_MAX_MS * 1_000_000L) {
            return true;
        }
        if (Generators.busy(GENERATION_QUIET_MS)) {
            return false;
        }
        var info = ProcessHandle.current().info();
        long before = info.totalCpuDuration().map(java.time.Duration::toNanos).orElse(-1L);
        Thread.sleep(IDLE_SAMPLE_MS);
        long after = ProcessHandle.current()
                .info()
                .totalCpuDuration()
                .map(java.time.Duration::toNanos)
                .orElse(-1L);
        return before < 0
                || after < 0
                || after - before <= IDLE_CORES * IDLE_SAMPLE_MS * 1_000_000L && !Generators.busy(GENERATION_QUIET_MS);
    }

    /** The number of classes recorded (not the lambda lines); 20,000 when unreadable. */
    private static long recordedClasses(Path archive) {
        try (var lines = Files.lines(archive.resolveSibling("jvm-classes.classlist"))) {
            return lines.filter(ClassCache::isClassLine).count();
        } catch (Exception e) {
            return 20_000;
        }
    }

    /** A line of the class list that names a class (not a comment, not {@code @lambda-...}). */
    private static boolean isClassLine(String line) {
        return !line.isEmpty() && line.charAt(0) != '#' && line.charAt(0) != '@';
    }

    /** What the dump process takes in MiB for a number of classes. */
    private static long needMib(long classes) {
        return DUMP_HEAP_MIB + DUMP_BASE_MIB + classes * DUMP_PER_CLASS_KIB / 1024;
    }

    /**
     * The memory in MiB a new process can take: the least of the machine's available memory and,
     * for this process's cgroup and each parent with a limit, the limit less what is used (the
     * file cache counts as free, the active half of it: the kernel drops it before it runs out;
     * jars and the runtime's modules the JVM still reads stay); without /proc/meminfo (Windows,
     * macOS) the system's free memory. {@code Long.MAX_VALUE / 2} when nothing tells.
     */
    static long freeMib() {
        long free = Long.MAX_VALUE;
        long available = meminfo("MemAvailable:");
        if (available < 0) {
            available = systemFree();
        }
        if (available >= 0) {
            free = available;
        }
        boolean byLimit = false;
        try {
            List<String> own = Files.readAllLines(Path.of("/proc/self/cgroup"));
            Path root;
            String path = null;
            String max;
            String current;
            String inactive;
            String active;
            if (Files.exists(Path.of("/sys/fs/cgroup/cgroup.controllers"))) {
                root = Path.of("/sys/fs/cgroup");
                max = "memory.max";
                current = "memory.current";
                inactive = "inactive_file";
                active = "active_file";
                for (String line : own) {
                    if (line.startsWith("0::")) {
                        path = line.substring(3);
                    }
                }
            } else {
                root = Path.of("/sys/fs/cgroup/memory");
                max = "memory.limit_in_bytes";
                current = "memory.usage_in_bytes";
                inactive = "total_inactive_file";
                active = "total_active_file";
                for (String line : own) {
                    String[] parts = line.split(":", 3);
                    if (parts.length == 3 && List.of(parts[1].split(",")).contains("memory")) {
                        path = parts[2];
                    }
                }
            }
            Path dir = root.resolve(path == null ? "" : path.replaceFirst("^/+", ""))
                    .normalize();
            while (dir != null && dir.startsWith(root)) {
                long limit = number(dir.resolve(max));
                long used = number(dir.resolve(current));
                if (limit > 0 && limit < 1L << 50 && used >= 0) {
                    Path stat = dir.resolve("memory.stat");
                    long cache = Math.max(0, stat(stat, inactive)) + Math.max(0, stat(stat, active)) / 2;
                    long left = limit - used + cache;
                    if (left < free) {
                        free = left;
                        byLimit = true;
                    }
                }
                dir = dir.getParent();
            }
        } catch (Exception e) {
            // no cgroup: the machine's memory tells
        }
        limited = byLimit;
        return free == Long.MAX_VALUE ? UNKNOWN_MIB : Math.max(0, free) >> 20;
    }

    /** What {@link #freeMib()} answers when nothing tells the memory. */
    private static final long UNKNOWN_MIB = Long.MAX_VALUE / 2;
    /** Whether the last {@link #freeMib()} came from a cgroup memory limit. */
    private static volatile boolean limited;

    /**
     * The system's free physical memory in bytes where there is no /proc/meminfo (Windows: the
     * available memory; macOS: the free pages), -1 when unknown.
     */
    private static long systemFree() {
        try {
            if (java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                    instanceof com.sun.management.OperatingSystemMXBean os) {
                long free = os.getFreeMemorySize();
                return free > 0 ? free : -1;
            }
        } catch (Throwable e) {
            // no such bean
        }
        return -1;
    }

    /** A field of /proc/meminfo in bytes, -1 when unknown. */
    private static long meminfo(String field) {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/meminfo"))) {
                if (line.startsWith(field)) {
                    return Long.parseLong(line.substring(field.length())
                                    .replace("kB", "")
                                    .trim())
                            << 10;
                }
            }
        } catch (Exception e) {
            // not Linux
        }
        return -1;
    }

    /** The number in a cgroup file, -1 when missing or not a number ("max"). */
    private static long number(Path file) {
        try {
            return Long.parseLong(Files.readString(file).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** A field of a cgroup's memory.stat, -1 when missing. */
    private static long stat(Path file, String field) {
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.startsWith(field + " ")) {
                    return Long.parseLong(line.substring(field.length() + 1).trim());
                }
            }
        } catch (Exception e) {
            // no such file
        }
        return -1;
    }

    /**
     * Writes the archive of the first {@code limit} recorded classes (of {@code classes}): the
     * list is in load order, so a class's super types and the lambdas a cut-off class makes are
     * never missing in front of it.
     */
    private static void write(VServer server, Path archive, long limit, long classes) {
        long start = System.nanoTime();
        Path list = archive.resolveSibling("jvm-classes.classlist");
        // A copy of the recorded list: this JVM goes on appending to it.
        Path snapshot = archive.resolveSibling("jvm-classes.classlist.dump");
        Path tmp = archive.resolveSibling("jvm-classes.jsa.tmp");
        Path log = archive.resolveSibling("jvm-classes.log");
        // Mojang's classes as NMS mode defines them: for the dump, and later starts that map
        // the archive read them from here (openbukkit-jvm passes it on with the archive).
        Path mojang = archive.resolveSibling("jvm-classes-mojang.jar");
        try {
            boolean windows = File.separatorChar == '\\';
            List<String> command = new ArrayList<>();
            command.add(Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java")
                    .toString());
            String args = System.getProperty("openbukkit.jvm.class-cache.args", "");
            for (String arg : args.split("\u001f")) {
                if (!arg.isEmpty()) {
                    command.add(arg);
                }
            }
            // After the server's options, so they win: a small heap of its own.
            command.add("-Xms8m");
            command.add("-Xmx" + DUMP_HEAP_MIB + "m");
            command.add("-Xshare:dump");
            command.add("-XX:SharedClassListFile=" + snapshot);
            command.add("-XX:SharedArchiveFile=" + tmp);
            byte[] recorded = Files.readAllBytes(list);
            int end = recorded.length;
            while (end > 0 && recorded[end - 1] != '\n') {
                end--; // a line this JVM is writing right now
            }
            if (limit < classes) {
                long kept = 0;
                for (int i = 0; i < end; ) {
                    if (recorded[i] != '#' && recorded[i] != '@' && recorded[i] != '\n' && ++kept > limit) {
                        end = i;
                        break;
                    }
                    while (i < end && recorded[i] != '\n') {
                        i++;
                    }
                    i++;
                }
            }
            String recordedList = loadable(new String(recorded, 0, end, java.nio.charset.StandardCharsets.UTF_8));
            try {
                recordedList = withDefinedClasses(recordedList, mojang);
            } catch (java.io.IOException e) {
                Files.deleteIfExists(mojang); // Mojang's classes as the jar holds them, as before
            }
            Files.write(snapshot, recordedList.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Files.deleteIfExists(tmp);
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile())
                    .start();
            try {
                // When memory runs out, the kernel kills the dump process, not the server.
                Files.writeString(Path.of("/proc", Long.toString(process.pid()), "oom_score_adj"), "1000");
            } catch (Exception e) {
                // not Linux
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DUMP_TIMEOUT_S);
            boolean done = false;
            while (!done && !server.stopping && System.nanoTime() < deadline) {
                done = process.waitFor(1, TimeUnit.SECONDS);
            }
            if (!done) {
                process.destroyForcibly();
            }
            Files.deleteIfExists(snapshot);
            if (!done && server.stopping) {
                Files.deleteIfExists(tmp);
                Files.deleteIfExists(mojang);
                return; // the next start records and writes again
            }
            if (!done || process.exitValue() != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0) {
                Files.deleteIfExists(tmp);
                Files.deleteIfExists(mojang);
                failed(
                        archive,
                        (done
                                        ? "exit code " + process.exitValue()
                                                + (process.exitValue() == 137
                                                        ? ": killed, as a rule for lack of memory"
                                                        : "")
                                        : "timed out")
                                + "), see " + log);
                return;
            }
            Files.move(tmp, archive, StandardCopyOption.REPLACE_EXISTING);
            Files.move(
                    archive.resolveSibling("jvm-classes.key.pending"),
                    archive.resolveSibling("jvm-classes.key"),
                    StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(log);
            Files.deleteIfExists(archive.resolveSibling("jvm-classes.failed"));
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "JVM class cache written (" + (Files.size(archive) >> 20) + " MiB in "
                            + (System.nanoTime() - start) / 1_000_000 + " ms"
                            + (limit < classes
                                    ? ", the first " + limit + " of " + classes
                                            + " classes: what the memory limit leaves room for"
                                    : "")
                            + "): the next starts load the Java classes faster");
        } catch (Throwable t) {
            try {
                Files.deleteIfExists(mojang);
            } catch (java.io.IOException e) {
                // the next write replaces it
            }
            failed(archive, t + ")");
        }
    }

    /**
     * The recorded class list without the classes the dump cannot load, and the classes that
     * extend or implement them: a class whose source jar has no entry of that name (a
     * multi-release jar's versioned class, one a plugin defined itself), on which the whole dump
     * fails ("Super class id ... is not yet loaded"; Iris' Byte Buddy).
     */
    static String loadable(String list) {
        java.util.Set<String> missing = new java.util.HashSet<>();
        java.util.Set<String> missingNames = new java.util.HashSet<>();
        java.util.Map<String, java.util.zip.ZipFile> jars = new java.util.HashMap<>();
        StringBuilder out = new StringBuilder(list.length());
        try {
            for (String line : list.split("\n", -1)) {
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith("@")) {
                    String[] parts = line.split(" ", 3);
                    if (parts.length < 2 || !missingNames.contains(parts[1])) {
                        out.append(line).append('\n');
                    }
                    continue;
                }
                int idAt = line.indexOf(" id: ");
                if (line.startsWith("#") || idAt < 0) {
                    out.append(line).append('\n');
                    continue;
                }
                String name = line.substring(0, idAt);
                String[] words = line.substring(idAt + 5).split(" ");
                String id = words[0];
                boolean drop = false;
                String source = null;
                for (int i = 1; i < words.length; i++) {
                    switch (words[i]) {
                        case "super:", "interfaces:" -> {}
                        case "source:" -> {
                            source = line.substring(line.indexOf(" source: ") + 9);
                            i = words.length;
                        }
                        default -> drop |= missing.contains(words[i]);
                    }
                }
                if (!drop && source != null && source.endsWith(".jar")) {
                    java.util.zip.ZipFile jar = jars.computeIfAbsent(source, path -> {
                        try {
                            return new java.util.zip.ZipFile(path);
                        } catch (java.io.IOException e) {
                            return null;
                        }
                    });
                    drop = jar == null || jar.getEntry(name + ".class") == null;
                }
                if (drop) {
                    missing.add(id);
                    missingNames.add(name);
                } else {
                    out.append(line).append('\n');
                }
            }
        } finally {
            for (java.util.zip.ZipFile jar : jars.values()) {
                try {
                    if (jar != null) {
                        jar.close();
                    }
                } catch (java.io.IOException e) {
                    // read only
                }
            }
        }
        return out.toString();
    }

    /**
     * The class list with the Mojang classes that NMS mode changed as it defined them (opened,
     * with Paper's members) read from {@code jar}, which gets these bytes: the dump then archives
     * the classes as this JVM defines them. The JVM shares a class of a plugin's or Mojang's
     * loader only when the bytes defined are exactly the archived ones; taken from Mojang's jar,
     * they never were; later starts that map the archive define them from the jar. The other
     * lines stay as they are; without such classes there is no jar.
     */
    static String withDefinedClasses(String list, Path jar) throws java.io.IOException {
        StringBuilder out = new StringBuilder(list.length());
        java.util.Set<String> written = new java.util.HashSet<>();
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            for (String line : list.split("\n", -1)) {
                if (line.isEmpty()) {
                    continue;
                }
                int idAt = line.indexOf(" id: ");
                int sourceAt = line.indexOf(" source: ");
                String name = idAt > 0 && sourceAt > idAt && isClassLine(line) ? line.substring(0, idAt) : null;
                byte[] bytes = name != null && !written.contains(name) ? NmsMode.definedClassFile(name) : null;
                if (bytes == null) {
                    out.append(line).append('\n');
                    continue;
                }
                // Stored: later starts read them without inflating.
                java.util.zip.ZipEntry entry = new java.util.zip.ZipEntry(name + ".class");
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(bytes);
                entry.setMethod(java.util.zip.ZipEntry.STORED);
                entry.setSize(bytes.length);
                entry.setCompressedSize(bytes.length);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(bytes);
                zip.closeEntry();
                written.add(name);
                out.append(line, 0, sourceAt + " source: ".length())
                        .append(jar.toAbsolutePath())
                        .append('\n');
            }
        }
        if (written.isEmpty()) {
            Files.deleteIfExists(jar);
        }
        Native.log(
                SoulCore.LOG_LEVEL_DEBUG,
                "JVM class cache: " + written.size() + " of Mojang's classes as NMS mode defines them");
        return out.toString();
    }

    /** Logs a failed write and keeps the next starts from trying the same again (openbukkit-jvm). */
    private static void failed(Path archive, String why) {
        try {
            Files.copy(
                    archive.resolveSibling("jvm-classes.key.pending"),
                    archive.resolveSibling("jvm-classes.failed"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            // then the next start tries again
        }
        Native.log(
                SoulCore.LOG_LEVEL_WARN,
                "The JVM class cache was not written (" + why
                        + "; tried again when the plugins, the layer or the JVM options change, or after 7 days");
    }
}
