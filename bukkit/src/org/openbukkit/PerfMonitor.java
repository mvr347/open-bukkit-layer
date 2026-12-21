// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.openbukkit.abi.SoulServer;

/**
 * Automatic low-overhead performance and memory-leak logger writing anomalies and periodic
 * baselines to {@code logs/openbukkit-perf.log}.
 */
final class PerfMonitor {
    private PerfMonitor() {}

    static final long SLOW_SYNC_TASK_MS = 50L;
    static final long SLOW_ASYNC_TASK_MS = 500L;
    static final long SLOW_EVENT_MS = 30L;
    private static final long SAMPLE_INTERVAL_MS = 15_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 300_000L;
    private static final long FFI_LOG_INTERVAL_MS = 60_000L;
    private static final long THROTTLE_WINDOW_MS = 10_000L;
    private static final long MAX_LOG_BYTES = 10L * 1024L * 1024L;
    private static final double LAG_TPS_THRESHOLD = 18.5;
    private static final double LAG_MSPT_THRESHOLD = 45.0;
    private static final long GC_PAUSE_WARN_MS = 300L;
    private static final double HEAP_WARN_RATIO = 0.80;
    private static final long DIRECT_WARN_BYTES = 512L * 1024L * 1024L;
    private static final int TASKS_WARN_COUNT = 500;
    private static final int THREADS_WARN_COUNT = 250;
    private static final long LEAK_GROWTH_BYTES = 150L * 1024L * 1024L;
    private static final int LEAK_CONSECUTIVE_STREAK = 4;

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ConcurrentLinkedQueue<String> QUEUE = new ConcurrentLinkedQueue<>();
    private static final Map<String, Throttle> THROTTLES = new ConcurrentHashMap<>();
    private static final Map<String, PluginStats> SESSION_PLUGINS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> WRONG_OWNER_DEFERS = new ConcurrentHashMap<>();
    static volatile boolean ffiCounters;
    private static volatile long ffiStartAtMs;
    private static final LongAdder FFI_SLOT = new LongAdder();
    private static final LongAdder FFI_PROP = new LongAdder();
    private static final LongAdder FFI_PDC_LOAD = new LongAdder();
    private static final LongAdder FFI_BLOCK_STATE = new LongAdder();
    private static final LongAdder FFI_NEARBY = new LongAdder();
    private static final LongAdder FFI_MENU_SLOT = new LongAdder();

    private static volatile boolean running;
    private static Thread worker;
    private static Path logPath;
    private static Path rotatedPath;

    private static final class Throttle {
        long windowStart = System.currentTimeMillis();
        int suppressed;
        long maxMs;
    }

    private static final class PluginStats {
        final AtomicInteger slowTasks = new AtomicInteger();
        final AtomicInteger slowEvents = new AtomicInteger();
        final AtomicLong totalSlowMs = new AtomicLong();
        final AtomicLong totalExclusiveNs = new AtomicLong();
        final AtomicInteger exclusiveCount = new AtomicInteger();
        volatile long maxMs;
        volatile String worstSource = "";
        volatile long maxExclusiveMs;
        volatile String worstExclusiveSource = "";

        void record(boolean event, String detail, long ms) {
            if (event) slowEvents.incrementAndGet();
            else slowTasks.incrementAndGet();
            totalSlowMs.addAndGet(ms);
            if (ms > maxMs) {
                maxMs = ms;
                worstSource = detail;
            }
        }

        void recordExclusive(String detail, long tookNs) {
            totalExclusiveNs.addAndGet(tookNs);
            exclusiveCount.incrementAndGet();
            long ms = tookNs / 1_000_000L;
            if (ms > maxExclusiveMs) {
                maxExclusiveMs = ms;
                worstExclusiveSource = detail;
            }
        }
    }

    /** Starts the background sampler and writer, logging an initial baseline to {@code logs/openbukkit-perf.log}. */
    static synchronized void start() {
        if (running) return;
        Path logsDir = resolveLogsDir();
        logPath = logsDir.resolve("openbukkit-perf.log");
        rotatedPath = logsDir.resolve("openbukkit-perf.1.log");
        QUEUE.clear();
        THROTTLES.clear();
        SESSION_PLUGINS.clear();
        FFI_SLOT.reset();
        FFI_PROP.reset();
        FFI_PDC_LOAD.reset();
        FFI_BLOCK_STATE.reset();
        FFI_NEARBY.reset();
        FFI_MENU_SLOT.reset();
        ffiStartAtMs = System.currentTimeMillis();
        running = true;

        Snapshot initial = sample(0L, 0L);
        enqueue("START", formatSnapshot(initial));
        worker = new Thread(PerfMonitor::runLoop, "openbukkit-perf-log");
        worker.setDaemon(true);
        worker.start();
    }

    /** Stops the background sampler and flushes remaining buffered entries cleanly on shutdown. */
    static synchronized void stop() {
        if (!running) return;
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Snapshot finalSnap = sample(0L, 0L);
        enqueue("STOP", formatSnapshot(finalSnap));
        enqueue("SUMMARY", String.join(" | ", topOffenders(5)));
        flushQueue();
    }

    static void recordTask(String plugin, String taskName, long tookMs, boolean sync) {
        long threshold = sync ? SLOW_SYNC_TASK_MS : SLOW_ASYNC_TASK_MS;
        if (!running || tookMs < threshold) return;
        String safePlugin = plugin == null ? "unknown" : plugin;
        String label = (sync ? "sync:" : "async:") + taskName;
        SESSION_PLUGINS.computeIfAbsent(safePlugin, k -> new PluginStats()).record(false, label, tookMs);
        recordThrottled(
                "task|" + safePlugin + "|" + label,
                "SLOW_TASK",
                "plugin=" + safePlugin + " kind=" + (sync ? "sync" : "async")
                        + " took=" + tookMs + "ms thread=" + Thread.currentThread().getName()
                        + " task=" + taskName,
                tookMs);
    }

    static void recordEvent(String plugin, String eventName, String listenerClass, long tookMs) {
        if (!running || tookMs < SLOW_EVENT_MS) return;
        String safePlugin = plugin == null ? "unknown" : plugin;
        String label = eventName + "@" + listenerClass;
        SESSION_PLUGINS.computeIfAbsent(safePlugin, k -> new PluginStats()).record(true, label, tookMs);
        recordThrottled(
                "event|" + safePlugin + "|" + eventName,
                "SLOW_EVENT",
                "plugin=" + safePlugin + " event=" + eventName
                        + " took=" + tookMs + "ms thread=" + Thread.currentThread().getName()
                        + " listener=" + listenerClass,
                tookMs);
    }

    /** Returns live diagnostics lines and logs an explicit snapshot to {@code openbukkit-perf.log}. */
    static List<String> diagnosticsSnapshot() {
        Snapshot snap = sample(0L, 0L);
        if (running) {
            enqueue("MANUAL_CHECK", formatSnapshot(snap));
            flushQueue();
        }
        List<String> lines = new ArrayList<>();
        lines.add("perf-log: " + (logPath != null ? logPath : resolveLogsDir().resolve("openbukkit-perf.log")));
        lines.add(formatSnapshot(snap));
        lines.add("active-tasks by plugin: " + topActiveTasks(5));
        for (String offender : topOffenders(5)) {
            lines.add("  " + offender);
        }
        return lines;
    }

    /** Records every sync/exclusive task duration (sub-50ms included) for cumulative lag attribution. */
    static void recordExclusiveTask(String plugin, String taskName, long tookNs) {
        if (!running || tookNs <= 0L) return;
        String safePlugin = plugin == null ? "unknown" : plugin;
        SESSION_PLUGINS.computeIfAbsent(safePlugin, k -> new PluginStats()).recordExclusive(taskName, tookNs);
    }

    /** Enables or disables hot-path FFI counters from {@code metrics.ffi-counters} in {@code config.toml}. */
    static void setFfiCounters(boolean enabled) {
        ffiCounters = enabled;
    }

    static void countSlot() {
        if (ffiCounters) FFI_SLOT.increment();
    }

    static void countProp() {
        if (ffiCounters) FFI_PROP.increment();
    }

    static void countPdcLoad() {
        if (ffiCounters) FFI_PDC_LOAD.increment();
    }

    static void countBlockState() {
        if (ffiCounters) FFI_BLOCK_STATE.increment();
    }

    static void countNearby() {
        if (ffiCounters) FFI_NEARBY.increment();
    }

    static void countMenuSlot() {
        if (ffiCounters) FFI_MENU_SLOT.increment();
    }

    /** Returns totals, per-second rates, and per-tick estimates (20 TPS) for hot-path FFI calls. */
    static List<String> ffiReport() {
        List<String> lines = new ArrayList<>();
        if (!ffiCounters) {
            lines.add("ffi counters: disabled (set [metrics] ffi-counters = true in plugins/openbukkit/config.toml)");
            return lines;
        }
        long elapsedMs = Math.max(1L, System.currentTimeMillis() - ffiStartAtMs);
        double sec = elapsedMs / 1000.0;
        lines.add(String.format("ffi counters (elapsed %.1fs, est 20 TPS):", sec));
        lines.add(formatFfiLine("EntityApi.slot", FFI_SLOT.sum(), sec));
        lines.add(formatFfiLine("Api.prop", FFI_PROP.sum(), sec));
        lines.add(formatFfiLine("VStoredData.load", FFI_PDC_LOAD.sum(), sec));
        lines.add(formatFfiLine("NativeAccess.state", FFI_BLOCK_STATE.sum(), sec));
        lines.add(formatFfiLine("VWorld.inBox", FFI_NEARBY.sum(), sec));
        lines.add(formatFfiLine("VPlayerMenus.menuSlot", FFI_MENU_SLOT.sum(), sec));
        return lines;
    }

    private static String formatFfiLine(String name, long count, double sec) {
        double perSec = count / sec;
        return String.format("  %-24s total=%d  %.1f/s  %.2f/tick", name, count, perSec, perSec / 20.0);
    }

    /** Records a WRONG_OWNER fallback or deferral so hidden contention stays observable. */
    static void recordWrongOwnerDefer(String source) {
        if (!running) return;
        WRONG_OWNER_DEFERS.computeIfAbsent(source, k -> new AtomicInteger()).incrementAndGet();
    }

    /** Returns a compact summary of WRONG_OWNER deferrals/fallbacks since startup. */
    static String wrongOwnerSummary() {
        if (WRONG_OWNER_DEFERS.isEmpty()) {
            return "none";
        }
        Map<String, Integer> snapshot = new HashMap<>();
        WRONG_OWNER_DEFERS.forEach((k, v) -> snapshot.put(k, v.get()));
        return snapshot.toString();
    }

    /** Returns live TPS/MSPT, top plugins by cumulative EXCLUSIVE time, and WRONG_OWNER deferral counts. */
    static List<String> lagReport() {
        Snapshot snap = sample(0L, 0L);
        List<String> lines = new ArrayList<>();
        lines.add(formatSnapshot(snap));
        List<Map.Entry<String, PluginStats>> list = new ArrayList<>(SESSION_PLUGINS.entrySet());
        list.removeIf(e -> e.getValue().exclusiveCount.get() == 0);
        list.sort(Comparator.<Map.Entry<String, PluginStats>>comparingLong(e -> e.getValue().totalExclusiveNs.get())
                .reversed());
        if (list.isEmpty()) {
            lines.add("exclusive tasks: none recorded yet");
        } else {
            for (int i = 0; i < Math.min(10, list.size()); i++) {
                var e = list.get(i);
                PluginStats ps = e.getValue();
                int count = ps.exclusiveCount.get();
                double totalMs = ps.totalExclusiveNs.get() / 1_000_000.0;
                double avgMs = count == 0 ? 0.0 : totalMs / count;
                lines.add(String.format(
                        "  %s: exclTotal=%.1fms count=%d avg=%.2fms max=%dms worst=%s",
                        e.getKey(), totalMs, count, avgMs, ps.maxExclusiveMs, ps.worstExclusiveSource));
            }
        }
        if (WRONG_OWNER_DEFERS.isEmpty()) {
            lines.add("wrong-owner defers: none");
        } else {
            Map<String, Integer> snapshot = new HashMap<>();
            WRONG_OWNER_DEFERS.forEach((k, v) -> snapshot.put(k, v.get()));
            lines.add("wrong-owner defers: " + snapshot);
        }
        return lines;
    }

    private static void recordThrottled(String key, String kind, String message, long tookMs) {
        long now = System.currentTimeMillis();
        Throttle t = THROTTLES.computeIfAbsent(key, k -> new Throttle());
        synchronized (t) {
            if (now - t.windowStart >= THROTTLE_WINDOW_MS) {
                if (t.suppressed > 0) {
                    enqueue(kind, message + " (+ " + t.suppressed + " more in last "
                            + ((now - t.windowStart) / 1000) + "s, max=" + t.maxMs + "ms)");
                } else {
                    enqueue(kind, message);
                }
                t.windowStart = now;
                t.suppressed = 0;
                t.maxMs = 0;
                return;
            }
            t.suppressed++;
            if (tookMs > t.maxMs) t.maxMs = tookMs;
            if (t.suppressed == 1 && tookMs >= SLOW_SYNC_TASK_MS * 4) {
                enqueue(kind, message);
            }
        }
    }

    private static void runLoop() {
        long lastSampleAt = System.currentTimeMillis();
        long lastHeartbeatAt = lastSampleAt;
        long lastFfiLogAt = lastSampleAt;
        long prevFfiSlot = 0L, prevFfiProp = 0L, prevFfiPdc = 0L, prevFfiBlock = 0L, prevFfiNearby = 0L, prevFfiMenu = 0L;
        long prevGcCount = gcCount();
        long prevGcTimeMs = gcTimeMs();
        long prevPostGcOld = -1L;
        long baselinePostGcOld = -1L;
        int monotonicOldGrowth = 0;
        int sampleIndex = 0;

        while (running) {
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException e) {
                if (!running) break;
            }
            flushQueue();

            long now = System.currentTimeMillis();
            if (now - lastSampleAt < SAMPLE_INTERVAL_MS) continue;
            lastSampleAt = now;
            sampleIndex++;

            long curGcCount = gcCount();
            long curGcTimeMs = gcTimeMs();
            long dGcCount = Math.max(0L, curGcCount - prevGcCount);
            long dGcTimeMs = Math.max(0L, curGcTimeMs - prevGcTimeMs);
            prevGcCount = curGcCount;
            prevGcTimeMs = curGcTimeMs;

            Snapshot snap = sample(dGcCount, dGcTimeMs);

            if (snap.tps < LAG_TPS_THRESHOLD || snap.mspt >= LAG_MSPT_THRESHOLD) {
                enqueue("LAG_SPIKE", formatSnapshot(snap));
            }
            if (ffiCounters && now - lastFfiLogAt >= FFI_LOG_INTERVAL_MS) {
                double winSec = Math.max(1.0, (now - lastFfiLogAt) / 1000.0);
                lastFfiLogAt = now;
                long s1 = FFI_SLOT.sum(), s2 = FFI_PROP.sum(), s3 = FFI_PDC_LOAD.sum();
                long s4 = FFI_BLOCK_STATE.sum(), s5 = FFI_NEARBY.sum(), s6 = FFI_MENU_SLOT.sum();
                enqueue("FFI", String.format(
                        "window=%.0fs slot=%.1f/s prop=%.1f/s pdc=%.1f/s block=%.1f/s nearby=%.1f/s menu=%.1f/s",
                        winSec,
                        (s1 - prevFfiSlot) / winSec,
                        (s2 - prevFfiProp) / winSec,
                        (s3 - prevFfiPdc) / winSec,
                        (s4 - prevFfiBlock) / winSec,
                        (s5 - prevFfiNearby) / winSec,
                        (s6 - prevFfiMenu) / winSec));
                prevFfiSlot = s1;
                prevFfiProp = s2;
                prevFfiPdc = s3;
                prevFfiBlock = s4;
                prevFfiNearby = s5;
                prevFfiMenu = s6;
            }
            if (dGcTimeMs >= GC_PAUSE_WARN_MS) {
                enqueue("GC_PAUSE", "gcCount+" + dGcCount + " gcTime+" + dGcTimeMs + "ms | " + formatSnapshot(snap));
            }

            if (snap.heapMax > 0 && ((double) snap.heapUsed / snap.heapMax) >= HEAP_WARN_RATIO) {
                enqueue("MEM_HIGH", "heapUsage=" + String.format("%.1f%%", 100.0 * snap.heapUsed / snap.heapMax)
                        + " | " + formatSnapshot(snap));
            }
            if (snap.directBytes >= DIRECT_WARN_BYTES) {
                enqueue("MEM_HIGH_DIRECT", "direct=" + mibStr(snap.directBytes) + " | " + formatSnapshot(snap));
            }
            if (snap.activeTasks >= TASKS_WARN_COUNT || snap.threads >= THREADS_WARN_COUNT) {
                enqueue("RESOURCE_GROWTH", "tasks=" + snap.activeTasks + " threads=" + snap.threads
                        + " topTasks=" + topActiveTasks(5));
            }

            // Detect genuine heap retention growth using post-GC OldGen usage rather than transient Eden spikes.
            if (snap.oldGenPostGcBytes >= 0 && dGcCount > 0) {
                if (sampleIndex >= 4 && baselinePostGcOld < 0) {
                    baselinePostGcOld = snap.oldGenPostGcBytes;
                }
                if (prevPostGcOld >= 0 && snap.oldGenPostGcBytes > prevPostGcOld + (4L * 1024L * 1024L)) {
                    monotonicOldGrowth++;
                } else if (prevPostGcOld >= 0 && snap.oldGenPostGcBytes < prevPostGcOld) {
                    monotonicOldGrowth = 0;
                }
                prevPostGcOld = snap.oldGenPostGcBytes;

                boolean steadyStreak = monotonicOldGrowth >= LEAK_CONSECUTIVE_STREAK;
                boolean bigDelta = baselinePostGcOld >= 0 && (snap.oldGenPostGcBytes - baselinePostGcOld) >= LEAK_GROWTH_BYTES;
                if (steadyStreak || bigDelta) {
                    enqueue("MEM_LEAK_SUSPECT",
                            "oldGenPostGc=" + mibStr(snap.oldGenPostGcBytes)
                                    + " baseline=" + (baselinePostGcOld >= 0 ? mibStr(baselinePostGcOld) : "n/a")
                                    + " streak=" + monotonicOldGrowth
                                    + " topTasks=" + topActiveTasks(5)
                                    + " | " + formatSnapshot(snap));
                    if (steadyStreak) monotonicOldGrowth = 0;
                    if (bigDelta) baselinePostGcOld = snap.oldGenPostGcBytes;
                }
            }

            if (now - lastHeartbeatAt >= HEARTBEAT_INTERVAL_MS) {
                lastHeartbeatAt = now;
                enqueue("SNAPSHOT", formatSnapshot(snap));
            }
        }
    }

    private record Snapshot(
            double tps,
            double mspt,
            int players,
            long heapUsed,
            long heapCommitted,
            long heapMax,
            long oldGenUsed,
            long oldGenPostGcBytes,
            long metaspaceUsed,
            long directBytes,
            long mappedBytes,
            int threads,
            int loadedClasses,
            int activeTasks,
            long gcCountDelta,
            long gcTimeDeltaMs) {}

    private static Snapshot sample(long gcCountDelta, long gcTimeDeltaMs) {
        double tps = 20.0;
        double mspt = 0.0;
        try {
            MemorySegment stats = VServerExtra.stats();
            tps = stats.get(JAVA_DOUBLE, SoulServer.ServerStats.tps);
            mspt = stats.get(JAVA_DOUBLE, SoulServer.ServerStats.mspt);
        } catch (Throwable ignored) {
        }
        int players = Layer.server != null ? Layer.server.players.size() : 0;

        Runtime rt = Runtime.getRuntime();
        long heapUsed = rt.totalMemory() - rt.freeMemory();
        long heapCommitted = rt.totalMemory();
        long heapMax = rt.maxMemory();

        long oldGenUsed = -1L;
        long oldGenPostGc = -1L;
        long metaspaceUsed = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            String name = pool.getName();
            if (pool.getType() == MemoryType.HEAP && (name.contains("Old") || name.contains("Tenured"))) {
                MemoryUsage u = pool.getUsage();
                if (u != null) oldGenUsed = Math.max(0L, u.getUsed());
                MemoryUsage cu = pool.getCollectionUsage();
                if (cu != null && cu.getUsed() > 0) oldGenPostGc = cu.getUsed();
            } else if (pool.getType() == MemoryType.NON_HEAP && name.contains("Metaspace")) {
                MemoryUsage u = pool.getUsage();
                if (u != null) metaspaceUsed = Math.max(0L, u.getUsed());
            }
        }

        long directBytes = 0L;
        long mappedBytes = 0L;
        for (BufferPoolMXBean bp : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            if ("direct".equalsIgnoreCase(bp.getName())) directBytes = Math.max(0L, bp.getMemoryUsed());
            else if ("mapped".equalsIgnoreCase(bp.getName())) mappedBytes = Math.max(0L, bp.getMemoryUsed());
        }

        int threads = ManagementFactory.getThreadMXBean().getThreadCount();
        int classes = ManagementFactory.getClassLoadingMXBean().getLoadedClassCount();
        int tasks = VScheduler.TASKS.size();
        return new Snapshot(
                tps,
                mspt,
                players,
                heapUsed,
                heapCommitted,
                heapMax,
                oldGenUsed,
                oldGenPostGc,
                metaspaceUsed,
                directBytes,
                mappedBytes,
                threads,
                classes,
                tasks,
                gcCountDelta,
                gcTimeDeltaMs);
    }

    private static String formatSnapshot(Snapshot s) {
        return String.format(
                "tps=%.2f mspt=%.2f players=%d heap=%s/%s(max=%s) old=%s postGcOld=%s meta=%s direct=%s mapped=%s threads=%d classes=%d tasks=%d gcDelta=%d(%dms)",
                s.tps,
                s.mspt,
                s.players,
                mibStr(s.heapUsed),
                mibStr(s.heapCommitted),
                mibStr(s.heapMax),
                s.oldGenUsed >= 0 ? mibStr(s.oldGenUsed) : "n/a",
                s.oldGenPostGcBytes >= 0 ? mibStr(s.oldGenPostGcBytes) : "n/a",
                mibStr(s.metaspaceUsed),
                mibStr(s.directBytes),
                mibStr(s.mappedBytes),
                s.threads,
                s.loadedClasses,
                s.activeTasks,
                s.gcCountDelta,
                s.gcTimeDeltaMs);
    }

    private static String topActiveTasks(int limit) {
        Map<String, Integer> counts = new HashMap<>();
        for (VScheduler.Task t : VScheduler.TASKS.values()) {
            String name = t.plugin == null ? "openbukkit" : t.plugin.getName();
            counts.merge(name, 1, Integer::sum);
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .map(e -> e.getKey() + "=" + e.getValue())
                .toList()
                .toString();
    }

    private static List<String> topOffenders(int limit) {
        List<Map.Entry<String, PluginStats>> list = new ArrayList<>(SESSION_PLUGINS.entrySet());
        list.sort(Comparator.<Map.Entry<String, PluginStats>>comparingLong(e -> e.getValue().totalSlowMs.get()).reversed());
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            var e = list.get(i);
            PluginStats ps = e.getValue();
            out.add(e.getKey() + ": slowTasks=" + ps.slowTasks.get()
                    + " slowEvents=" + ps.slowEvents.get()
                    + " totalMs=" + ps.totalSlowMs.get()
                    + " maxMs=" + ps.maxMs
                    + " worst=" + ps.worstSource);
        }
        if (out.isEmpty()) out.add("none");
        return out;
    }

    private static void enqueue(String kind, String line) {
        QUEUE.add("[" + LocalDateTime.now().format(TS) + "] [" + kind + "] " + line);
    }

    private static synchronized void flushQueue() {
        if (logPath == null || QUEUE.isEmpty()) return;
        try {
            Files.createDirectories(logPath.getParent());
            if (Files.exists(logPath) && Files.size(logPath) >= MAX_LOG_BYTES) {
                Files.move(logPath, rotatedPath, StandardCopyOption.REPLACE_EXISTING);
            }
            try (BufferedWriter writer = Files.newBufferedWriter(
                    logPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND)) {
                String line;
                while ((line = QUEUE.poll()) != null) {
                    writer.write(line);
                    writer.newLine();
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static Path resolveLogsDir() {
        String jvmDir = System.getProperty("openbukkit.jvm.dir");
        if (jvmDir != null && !jvmDir.isBlank()) {
            Path pluginsDir = Path.of(jvmDir).toAbsolutePath().normalize().getParent();
            if (pluginsDir != null && pluginsDir.getParent() != null) {
                return pluginsDir.getParent().resolve("logs");
            }
        }
        return Path.of("logs").toAbsolutePath().normalize();
    }

    private static String mibStr(long bytes) {
        return String.format("%.1fMiB", bytes / 1048576.0);
    }

    private static long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(GarbageCollectorMXBean::getCollectionCount)
                .sum();
    }

    private static long gcTimeMs() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(GarbageCollectorMXBean::getCollectionTime)
                .sum();
    }
}
