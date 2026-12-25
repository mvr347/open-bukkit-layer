// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api;

import java.util.Map;
import me.lucko.spark.api.gc.GarbageCollector;
import me.lucko.spark.api.placeholder.PlaceholderResolver;
import me.lucko.spark.api.statistic.StatisticWindow;
import me.lucko.spark.api.statistic.misc.DoubleAverageInfo;
import me.lucko.spark.api.statistic.types.DoubleStatistic;
import me.lucko.spark.api.statistic.types.GenericStatistic;

/**
 * spark's API as the server provides it (the Open Bukkit Layer's own implementation of the
 * public interface, as Paper bundles it): the server's performance figures.
 */
public interface Spark {
    /** CPU use of the server process, 0 to 1. */
    DoubleStatistic<StatisticWindow.CpuUsage> cpuProcess();

    /** CPU use of the whole machine, 0 to 1. */
    DoubleStatistic<StatisticWindow.CpuUsage> cpuSystem();

    /** Ticks per second; null where the platform has no ticks. */
    DoubleStatistic<StatisticWindow.TicksPerSecond> tps();

    /** Milliseconds per tick; null where the platform does not time its ticks. */
    GenericStatistic<DoubleAverageInfo, StatisticWindow.MillisPerTick> mspt();

    /** The garbage collectors by name. */
    Map<String, GarbageCollector> gc();

    /** Resolves spark's placeholders. */
    PlaceholderResolver placeholders();
}
