// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.statistic;

/** A figure the server keeps over several windows of time. */
public interface Statistic<W extends Enum<W> & StatisticWindow> {
    /** Its readable name. */
    String name();

    /** Its windows. */
    W[] getWindows();
}
