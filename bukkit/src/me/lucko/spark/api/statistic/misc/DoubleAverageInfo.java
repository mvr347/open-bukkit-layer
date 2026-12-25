// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.statistic.misc;

/** Mean, extremes and percentiles of the values in a window. */
public interface DoubleAverageInfo {
    double mean();

    double max();

    double min();

    default double median() {
        return percentile(0.5);
    }

    default double percentile95th() {
        return percentile(0.95);
    }

    /** The value at {@code percentile} (0 to 1). */
    double percentile(double percentile);
}
