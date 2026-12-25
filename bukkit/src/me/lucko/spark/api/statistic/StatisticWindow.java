// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.statistic;

import java.time.Duration;

/** A window of time a {@link Statistic} is averaged over. */
public interface StatisticWindow {
    /** The window's length. */
    Duration length();

    /** Windows of the CPU figures. */
    enum CpuUsage implements StatisticWindow {
        SECONDS_10(Duration.ofSeconds(10)),
        MINUTES_1(Duration.ofMinutes(1)),
        MINUTES_15(Duration.ofMinutes(15));

        private final Duration length;

        CpuUsage(Duration length) {
            this.length = length;
        }

        @Override
        public Duration length() {
            return length;
        }
    }

    /** Windows of the ticks per second. */
    enum TicksPerSecond implements StatisticWindow {
        SECONDS_5(Duration.ofSeconds(5)),
        SECONDS_10(Duration.ofSeconds(10)),
        MINUTES_1(Duration.ofMinutes(1)),
        MINUTES_5(Duration.ofMinutes(5)),
        MINUTES_15(Duration.ofMinutes(15));

        private final Duration length;

        TicksPerSecond(Duration length) {
            this.length = length;
        }

        @Override
        public Duration length() {
            return length;
        }
    }

    /** Windows of the milliseconds per tick. */
    enum MillisPerTick implements StatisticWindow {
        SECONDS_10(Duration.ofSeconds(10)),
        MINUTES_1(Duration.ofMinutes(1)),
        MINUTES_5(Duration.ofMinutes(5));

        private final Duration length;

        MillisPerTick(Duration length) {
            this.length = length;
        }

        @Override
        public Duration length() {
            return length;
        }
    }
}
