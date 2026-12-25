// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.ToDoubleFunction;
import me.lucko.spark.api.Spark;
import me.lucko.spark.api.SparkProvider;
import me.lucko.spark.api.gc.GarbageCollector;
import me.lucko.spark.api.placeholder.PlaceholderResolver;
import me.lucko.spark.api.statistic.StatisticWindow;
import me.lucko.spark.api.statistic.StatisticWindow.CpuUsage;
import me.lucko.spark.api.statistic.StatisticWindow.MillisPerTick;
import me.lucko.spark.api.statistic.StatisticWindow.TicksPerSecond;
import me.lucko.spark.api.statistic.misc.DoubleAverageInfo;
import me.lucko.spark.api.statistic.types.DoubleStatistic;
import me.lucko.spark.api.statistic.types.GenericStatistic;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The spark API Paper bundles (#1958): {@link SparkProvider} answers with the server's own
 * figures. Ticks per second and milliseconds per tick are the windows of the server's tick
 * history ({@code tps}, {@code mspt}; read when asked, nothing is added to a tick), CPU use is
 * sampled once a second from the first CPU read on, garbage collection counts from when spark
 * was provided. As on Paper (config/paper-global.yml {@code spark.enabled},
 * {@code spark.enable-immediately}) it is provided once the plugins are enabled, or before they
 * load. An installed spark plugin takes over (Paper with {@code paper.preferSparkPlugin}): the
 * layer only has the API, not the profiler, so the plugin's {@code /spark} stays.
 */
final class SparkStats implements Spark {
    /** The spark plugin's name. */
    static final String PLUGIN = "spark";

    /** The provided instance; null while none is. */
    private static SparkStats provided;

    private final long since = System.currentTimeMillis();
    /** The collectors' counts and times when spark was provided: figures count from there. */
    private final Map<String, long[]> gcStart = new HashMap<>();

    private final Cpu cpu = new Cpu();

    private SparkStats() {
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcStart.put(
                    bean.getName(),
                    new long[] {Math.max(bean.getCollectionCount(), 0), Math.max(bean.getCollectionTime(), 0)});
        }
    }

    /** Before the plugins load with {@code spark.enable-immediately}, unless a spark plugin will load. */
    static void enableEarlyIfRequested(boolean pluginInstalled) {
        var config = ConfigFiles.load(new java.io.File("config/paper-global.yml"));
        if (!pluginInstalled && config.getBoolean("spark.enable-immediately", false)) {
            provide();
        }
    }

    /** Once the plugins are enabled, unless the spark plugin is. */
    static void enableAfterPlugins(org.bukkit.plugin.PluginManager plugins) {
        if (!plugins.isPluginEnabled(PLUGIN)) {
            provide();
        }
    }

    private static synchronized void provide() {
        if (provided != null) {
            return;
        }
        var config = ConfigFiles.load(new java.io.File("config/paper-global.yml"));
        if (!config.getBoolean("spark.enabled", true)) {
            return;
        }
        provided = new SparkStats();
        set(provided);
    }

    /** The server stops: the CPU sampler ends, the instance is gone. */
    static synchronized void disable() {
        if (provided != null) {
            provided.cpu.stop();
            if (current() == provided) {
                set(null);
            }
            provided = null;
        }
    }

    /** {@link SparkProvider}'s instance, null without one. */
    static Spark current() {
        try {
            return SparkProvider.get();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    /** {@code SparkProvider.set} is the provider's own (the spark plugin calls it by reflection too). */
    static void set(Spark spark) {
        try {
            var method = SparkProvider.class.getDeclaredMethod("set", Spark.class);
            method.setAccessible(true);
            method.invoke(null, spark);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- ticks ---------------------------------------------------------------------------------

    /** Ticks of a window at 20 ticks per second, as the server's {@code tps} and {@code mspt}. */
    static int ticks(StatisticWindow window) {
        return (int) Math.min(window.length().toSeconds() * 20, Integer.MAX_VALUE);
    }

    /** Figures of the last ticks: ticks per second, mean, min, max and the value at the asked percentile. */
    record Ticks(double tps, double mean, double min, double max, double at) {}

    /** The server's figures of its last {@code ticks} ticks (5 minutes at most, as it keeps). */
    static Ticks ticks(int ticks, double percentile) {
        if (SoulServer.hostMinor() < 10) {
            return olderServer(percentile);
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulServer.TickWindowStats.SIZE);
        out.set(JAVA_INT, SoulServer.TickWindowStats.size, (int) SoulServer.TickWindowStats.SIZE);
        Ctx.check(SoulServer.tick_window(Native.plugin, ticks, percentile, out), "spark tick statistics");
        return new Ticks(
                out.get(JAVA_DOUBLE, SoulServer.TickWindowStats.tps),
                out.get(JAVA_DOUBLE, SoulServer.TickWindowStats.mean),
                out.get(JAVA_DOUBLE, SoulServer.TickWindowStats.min),
                out.get(JAVA_DOUBLE, SoulServer.TickWindowStats.max),
                out.get(JAVA_DOUBLE, SoulServer.TickWindowStats.percentile));
    }

    /** A server without tick windows keeps the last 100 ticks: every window is those. */
    private static Ticks olderServer(double percentile) {
        long[] nanos = Arrays.stream(Layer.server.getTickTimes())
                .filter(n -> n > 0)
                .sorted()
                .toArray();
        double tps = Layer.server.getTPS()[0];
        if (nanos.length == 0) {
            return new Ticks(tps, 0, 0, 0, 0);
        }
        double sum = 0;
        for (long n : nanos) {
            sum += n;
        }
        int at = (int) Math.round((nanos.length - 1) * percentile);
        return new Ticks(tps, sum / nanos.length / 1e6, nanos[0] / 1e6, nanos[nanos.length - 1] / 1e6, nanos[at] / 1e6);
    }

    static void checkPercentile(double percentile) {
        if (!(percentile >= 0 && percentile <= 1)) {
            throw new IllegalArgumentException("Invalid percentile " + percentile);
        }
    }

    /** The milliseconds per tick of a window, read when asked (as spark's rolling averages, a live view). */
    private record TickDurations(int ticks) implements DoubleAverageInfo {
        @Override
        public double mean() {
            return SparkStats.ticks(ticks, 0.5).mean();
        }

        @Override
        public double max() {
            return SparkStats.ticks(ticks, 0.5).max();
        }

        @Override
        public double min() {
            return SparkStats.ticks(ticks, 0.5).min();
        }

        @Override
        public double percentile(double percentile) {
            checkPercentile(percentile);
            return SparkStats.ticks(ticks, percentile).at();
        }
    }

    // --- CPU -----------------------------------------------------------------------------------

    /** CPU use sampled once a second on a daemon thread, from the first read until the server stops. */
    static final class Cpu {
        /** Seconds kept: the longest window. */
        private static final int KEPT = 15 * 60;

        private final double[] process = new double[KEPT];
        private final double[] system = new double[KEPT];
        private int next;
        private int count;
        private ScheduledExecutorService sampler;

        /** The mean of the last {@code seconds} samples of the process ({@code system} false) or the machine. */
        synchronized double average(boolean machine, long seconds) {
            if (sampler == null) {
                sample();
                sampler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "Open Bukkit Layer spark CPU monitor");
                    t.setDaemon(true);
                    return t;
                });
                sampler.scheduleAtFixedRate(this::sample, 1, 1, TimeUnit.SECONDS);
            }
            double[] values = machine ? system : process;
            int n = (int) Math.min(seconds, count);
            double sum = 0;
            for (int i = 1; i <= n; i++) {
                sum += values[Math.floorMod(next - i, KEPT)];
            }
            return n == 0 ? 0 : sum / n;
        }

        private synchronized void sample() {
            var os = ManagementFactory.getOperatingSystemMXBean();
            double p = 0;
            double s = 0;
            if (os instanceof com.sun.management.OperatingSystemMXBean bean) {
                p = Math.max(bean.getProcessCpuLoad(), 0);
                s = Math.max(bean.getCpuLoad(), 0);
            }
            process[next] = p;
            system[next] = s;
            next = (next + 1) % KEPT;
            count = Math.min(count + 1, KEPT);
        }

        synchronized void stop() {
            if (sampler != null) {
                sampler.shutdownNow();
            }
        }
    }

    // --- the API -------------------------------------------------------------------------------

    /** A statistic with a number per window. */
    private record Doubles<W extends Enum<W> & StatisticWindow>(String name, Class<W> type, ToDoubleFunction<W> value)
            implements DoubleStatistic<W> {
        @Override
        public W[] getWindows() {
            return type.getEnumConstants();
        }

        @Override
        public double poll(W window) {
            return value.applyAsDouble(java.util.Objects.requireNonNull(window, "window"));
        }

        @Override
        public double[] poll() {
            W[] windows = getWindows();
            double[] out = new double[windows.length];
            for (int i = 0; i < windows.length; i++) {
                out[i] = poll(windows[i]);
            }
            return out;
        }
    }

    private static final GenericStatistic<DoubleAverageInfo, MillisPerTick> MSPT = new GenericStatistic<>() {
        @Override
        public String name() {
            return "Milliseconds Per Tick";
        }

        @Override
        public MillisPerTick[] getWindows() {
            return MillisPerTick.values();
        }

        @Override
        public DoubleAverageInfo poll(MillisPerTick window) {
            return new TickDurations(ticks(java.util.Objects.requireNonNull(window, "window")));
        }

        @Override
        public DoubleAverageInfo[] poll() {
            MillisPerTick[] windows = getWindows();
            DoubleAverageInfo[] out = new DoubleAverageInfo[windows.length];
            for (int i = 0; i < windows.length; i++) {
                out[i] = poll(windows[i]);
            }
            return out;
        }
    };

    @Override
    public DoubleStatistic<CpuUsage> cpuProcess() {
        return new Doubles<>(
                "CPU Process Usage",
                CpuUsage.class,
                w -> cpu.average(false, w.length().toSeconds()));
    }

    @Override
    public DoubleStatistic<CpuUsage> cpuSystem() {
        return new Doubles<>(
                "CPU System Usage",
                CpuUsage.class,
                w -> cpu.average(true, w.length().toSeconds()));
    }

    @Override
    public DoubleStatistic<TicksPerSecond> tps() {
        return new Doubles<>(
                "Ticks Per Second",
                TicksPerSecond.class,
                w -> ticks(ticks(w), 0.5).tps());
    }

    @Override
    public GenericStatistic<DoubleAverageInfo, MillisPerTick> mspt() {
        return MSPT;
    }

    /** A collector's figures since spark was provided. */
    private record Collector(String name, long totalCollections, long totalTime, double avgTime, long avgFrequency)
            implements GarbageCollector {}

    @Override
    public Map<String, GarbageCollector> gc() {
        long elapsed = System.currentTimeMillis() - since;
        Map<String, GarbageCollector> out = new HashMap<>();
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long[] start = gcStart.getOrDefault(bean.getName(), new long[2]);
            long count = Math.max(bean.getCollectionCount() - start[0], 0);
            long time = Math.max(bean.getCollectionTime() - start[1], 0);
            out.put(
                    bean.getName(),
                    new Collector(
                            bean.getName(),
                            count,
                            time,
                            count == 0 ? 0 : (double) time / count,
                            count == 0 ? 0 : elapsed / count));
        }
        return out;
    }

    @Override
    public PlaceholderResolver placeholders() {
        return PLACEHOLDERS;
    }

    // --- placeholders --------------------------------------------------------------------------

    private static final PlaceholderResolver PLACEHOLDERS = new PlaceholderResolver() {
        @Override
        public String resolveLegacyFormatting(String placeholder) {
            return placeholder == null || provided == null ? null : provided.legacy(placeholder);
        }

        @Override
        public String resolveComponentJson(String placeholder) {
            String legacy = resolveLegacyFormatting(placeholder);
            return legacy == null
                    ? null
                    : GsonComponentSerializer.gson()
                            .serialize(LegacyComponentSerializer.legacySection().deserialize(legacy));
        }
    };

    private static final Map<String, TicksPerSecond> TPS_SUFFIX = Map.of(
            "5s",
            TicksPerSecond.SECONDS_5,
            "10s",
            TicksPerSecond.SECONDS_10,
            "1m",
            TicksPerSecond.MINUTES_1,
            "5m",
            TicksPerSecond.MINUTES_5,
            "15m",
            TicksPerSecond.MINUTES_15);
    private static final Map<String, MillisPerTick> MSPT_SUFFIX =
            Map.of("10s", MillisPerTick.SECONDS_10, "1m", MillisPerTick.MINUTES_1);
    private static final Map<String, CpuUsage> CPU_SUFFIX =
            Map.of("10s", CpuUsage.SECONDS_10, "1m", CpuUsage.MINUTES_1, "15m", CpuUsage.MINUTES_15);

    /**
     * spark's placeholders ({@code tps[_<window>]}, {@code tickduration[_10s|_1m]},
     * {@code cpu_system[_<window>]}, {@code cpu_process[_<window>]}) with legacy colours.
     */
    String legacy(String placeholder) {
        String name = placeholder.toLowerCase(Locale.ROOT);
        if (name.equals("tps")) {
            return join(TicksPerSecond.values(), w -> formatTps(tps().poll(w)), "§7, ");
        }
        if (name.equals("tickduration")) {
            return join(
                    new MillisPerTick[] {MillisPerTick.SECONDS_10, MillisPerTick.MINUTES_1},
                    this::formatDurations,
                    "§7;  ");
        }
        for (String cpuName : new String[] {"cpu_system", "cpu_process"}) {
            DoubleStatistic<CpuUsage> stat = cpuName.equals("cpu_system") ? cpuSystem() : cpuProcess();
            if (name.equals(cpuName)) {
                return join(CpuUsage.values(), w -> formatCpu(stat.poll(w)), "§7, ");
            }
            if (name.startsWith(cpuName + "_") && CPU_SUFFIX.containsKey(name.substring(cpuName.length() + 1))) {
                return formatCpu(stat.poll(CPU_SUFFIX.get(name.substring(cpuName.length() + 1))));
            }
        }
        if (name.startsWith("tps_") && TPS_SUFFIX.containsKey(name.substring(4))) {
            return formatTps(tps().poll(TPS_SUFFIX.get(name.substring(4))));
        }
        if (name.startsWith("tickduration_") && MSPT_SUFFIX.containsKey(name.substring(13))) {
            return formatDurations(MSPT_SUFFIX.get(name.substring(13)));
        }
        return null;
    }

    private static <W> String join(W[] windows, java.util.function.Function<W, String> format, String separator) {
        StringBuilder out = new StringBuilder();
        for (W w : windows) {
            if (!out.isEmpty()) {
                out.append(separator);
            }
            out.append(format.apply(w));
        }
        return out.toString();
    }

    /** Green from 18, yellow from 16, red below; a star above 20, as Paper's {@code tps}. */
    static String formatTps(double tps) {
        String colour = tps >= 18 ? "§a" : tps >= 16 ? "§e" : "§c";
        return colour + (tps > 20 ? "*" : "") + String.format(Locale.ROOT, "%.2f", Math.min(tps, 20));
    }

    /** min/median/95th percentile/max milliseconds per tick, rated by the 50 ms tick budget. */
    private String formatDurations(MillisPerTick window) {
        DoubleAverageInfo info = mspt().poll(window);
        return join(
                new Double[] {info.min(), info.median(), info.percentile95th(), info.max()},
                ms -> (ms < 30 ? "§a" : ms <= 50 ? "§e" : "§c") + String.format(Locale.ROOT, "%.1f", ms),
                "§7/");
    }

    /** Percent, green up to 70, yellow up to 90, red above. */
    static String formatCpu(double share) {
        double percent = share * 100;
        return (percent <= 70 ? "§a" : percent <= 90 ? "§e" : "§c") + String.format(Locale.ROOT, "%.2f%%", percent);
    }
}
