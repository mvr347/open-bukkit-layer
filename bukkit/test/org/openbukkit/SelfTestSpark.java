// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Arrays;
import me.lucko.spark.api.Spark;
import me.lucko.spark.api.SparkProvider;
import me.lucko.spark.api.statistic.StatisticWindow.CpuUsage;
import me.lucko.spark.api.statistic.StatisticWindow.MillisPerTick;
import me.lucko.spark.api.statistic.StatisticWindow.TicksPerSecond;

/**
 * The spark API Paper bundles (#1958): provided once the plugins are enabled with the server's
 * figures, windows and names as spark's, an installed spark plugin's instance stays.
 */
final class SelfTestSpark {
    private SelfTestSpark() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    static void run() {
        SparkStats.disable();
        check(SelfTest.refuses(SparkProvider::get, IllegalStateException.class), "spark: none before it is enabled");
        SparkStats.enableAfterPlugins(Layer.server.getPluginManager());
        Spark spark = SparkProvider.get();
        check(spark instanceof SparkStats, "spark: provided once the plugins are enabled without the spark plugin");
        check(
                Arrays.equals(spark.tps().getWindows(), TicksPerSecond.values())
                        && TicksPerSecond.MINUTES_15.length().equals(Duration.ofMinutes(15))
                        && SparkStats.ticks(TicksPerSecond.SECONDS_5) == 100
                        && SparkStats.ticks(MillisPerTick.MINUTES_1) == 1200
                        && spark.mspt().getWindows().length == 3
                        && spark.tps().name().equals("Ticks Per Second")
                        && spark.mspt().name().equals("Milliseconds Per Tick")
                        && spark.cpuProcess().name().equals("CPU Process Usage"),
                "spark: windows and names as spark's");
        var info = spark.mspt().poll(MillisPerTick.SECONDS_10);
        check(
                SelfTest.refuses(() -> info.percentile(1.5), IllegalArgumentException.class)
                        && SelfTest.refuses(() -> info.percentile(Double.NaN), IllegalArgumentException.class),
                "spark: a percentile outside 0 to 1 is refused");
        double[] cpu = spark.cpuProcess().poll();
        double system = spark.cpuSystem().poll(CpuUsage.MINUTES_15);
        check(
                cpu.length == 3 && Arrays.stream(cpu).allMatch(v -> v >= 0 && v <= 1) && system >= 0 && system <= 1,
                "spark: CPU use between 0 and 1 for every window");
        System.gc();
        var gc = spark.gc();
        check(
                gc.keySet()
                                .equals(new java.util.HashSet<>(ManagementFactory.getGarbageCollectorMXBeans().stream()
                                        .map(b -> b.getName())
                                        .toList()))
                        && gc.values().stream()
                                .allMatch(g -> g.totalCollections() >= 0
                                        && (g.totalCollections() == 0
                                                ? g.avgTime() == 0
                                                : g.avgTime() == (double) g.totalTime() / g.totalCollections()))
                        && gc.values().stream().anyMatch(g -> g.totalCollections() > 0),
                "spark: garbage collectors counted from when spark was provided");
        var placeholders = spark.placeholders();
        check(
                placeholders.resolveLegacyFormatting("nothing") == null
                        && placeholders.resolveComponentJson("nothing") == null
                        && placeholders
                                .resolveLegacyFormatting("cpu_process_1m")
                                .matches("§[ace][0-9.]+%")
                        && placeholders.resolveLegacyFormatting("cpu_system").split(", ").length == 3
                        && placeholders.resolveComponentJson("cpu_process").startsWith("{")
                        && SparkStats.formatTps(20.4).equals("§a*20.00")
                        && SparkStats.formatTps(15).equals("§c15.00"),
                "spark: placeholders");
        Spark plugin = (Spark) java.lang.reflect.Proxy.newProxyInstance(
                Spark.class.getClassLoader(), new Class<?>[] {Spark.class}, (p, m, a) -> null);
        SparkStats.set(plugin);
        SparkStats.disable();
        check(SparkProvider.get() == plugin, "spark: the spark plugin's instance stays when the server's ends");
        SparkStats.set(null);
    }
}
