// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api;

/** Holds the {@link Spark} instance once spark (the server's or the spark plugin) is enabled. */
public final class SparkProvider {
    private static Spark instance;

    private SparkProvider() {
        throw new AssertionError();
    }

    /**
     * The instance.
     *
     * @throws IllegalStateException before spark is enabled
     */
    public static Spark get() {
        Spark spark = instance;
        if (spark == null) {
            throw new IllegalStateException("spark has not loaded yet!");
        }
        return spark;
    }

    /** Set by whoever provides spark (by reflection, as the spark plugin does). */
    static void set(Spark spark) {
        instance = spark;
    }
}
