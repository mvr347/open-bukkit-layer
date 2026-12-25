// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.gc;

/** One garbage collector's figures since the server started. */
public interface GarbageCollector {
    /** The collector's name. */
    String name();

    /** Collections since the server started. */
    long totalCollections();

    /** Milliseconds spent collecting since the server started. */
    long totalTime();

    /** Mean milliseconds per collection. */
    double avgTime();

    /** Mean milliseconds between two collections. */
    long avgFrequency();
}
