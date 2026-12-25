// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.statistic.types;

import me.lucko.spark.api.statistic.Statistic;
import me.lucko.spark.api.statistic.StatisticWindow;

/** A statistic with a number per window. */
public interface DoubleStatistic<W extends Enum<W> & StatisticWindow> extends Statistic<W> {
    /** The value over {@code window}. */
    double poll(W window);

    /** The values of all windows, in the order of {@link #getWindows()}. */
    double[] poll();
}
