// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * How much tick time each plugin's sync tasks and event listeners took since startup, for panels
 * that plot it (LoveWebAdmin reads {@link #totals()} by reflection). The numbers only grow, so a
 * reader takes the difference between two calls.
 *
 * <p>Time is self time: a listener run from inside a task or another listener is counted for its
 * own plugin and taken out of the outer one, so the plugins add up to the time actually spent.
 * Commands and other calls that are neither a task nor an event are not measured.
 */
public final class PluginTimings {
    private PluginTimings() {}

    private static final class Stats {
        final LongAdder taskNanos = new LongAdder();
        final LongAdder taskCalls = new LongAdder();
        final LongAdder eventNanos = new LongAdder();
        final LongAdder eventCalls = new LongAdder();
        final LongAccumulator maxNanos = new LongAccumulator(Math::max, 0L);
        volatile String worst = "";
    }

    private static final Map<String, Stats> PLUGINS = new ConcurrentHashMap<>();
    /** Time of the measured calls nested in the one running on this thread. */
    private static final ThreadLocal<long[]> NESTED = ThreadLocal.withInitial(() -> new long[1]);

    /** Opens a measured call; hand the result to {@link #leaveTask} or {@link #leaveEvent}. */
    static long enter() {
        long[] nested = NESTED.get();
        long outer = nested[0];
        nested[0] = 0L;
        return outer;
    }

    static void leaveTask(String plugin, String source, long outer, long tookNanos) {
        long self = leave(outer, tookNanos);
        Stats stats = PLUGINS.computeIfAbsent(plugin, k -> new Stats());
        stats.taskNanos.add(self);
        stats.taskCalls.increment();
        worst(stats, source, self);
    }

    static void leaveEvent(String plugin, String event, Class<?> listener, long outer, long tookNanos) {
        long self = leave(outer, tookNanos);
        Stats stats = PLUGINS.computeIfAbsent(plugin, k -> new Stats());
        stats.eventNanos.add(self);
        stats.eventCalls.increment();
        if (self > stats.maxNanos.get()) {
            // The name is built only for a new worst call: listeners run on hot paths.
            worst(stats, event + "@" + listener.getName(), self);
        }
    }

    private static long leave(long outer, long tookNanos) {
        long[] nested = NESTED.get();
        long self = Math.max(0L, tookNanos - nested[0]);
        nested[0] = outer + tookNanos;
        return self;
    }

    private static void worst(Stats stats, String source, long nanos) {
        if (nanos > stats.maxNanos.get()) {
            stats.maxNanos.accumulate(nanos);
            stats.worst = source;
        }
    }

    /**
     * One map per plugin: {@code plugin}, {@code taskNanos}, {@code taskCalls}, {@code eventNanos},
     * {@code eventCalls}, {@code maxNanos} (worst single call) and {@code worst} (where it was).
     * Only JDK types, so a plugin needs nothing of the layer on its class path.
     */
    public static List<Map<String, Object>> totals() {
        List<Map<String, Object>> out = new ArrayList<>(PLUGINS.size());
        PLUGINS.forEach((name, stats) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("plugin", name);
            row.put("taskNanos", stats.taskNanos.sum());
            row.put("taskCalls", stats.taskCalls.sum());
            row.put("eventNanos", stats.eventNanos.sum());
            row.put("eventCalls", stats.eventCalls.sum());
            row.put("maxNanos", stats.maxNanos.get());
            row.put("worst", stats.worst);
            out.add(row);
        });
        return out;
    }
}
