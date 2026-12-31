// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.function.Supplier;

/**
 * Data of Mojang's that only some plugins need. It loads when it is first asked for, and that
 * thread waits; {@link #prepare} loads it before, in a background thread. The lock is this value's
 * own, so a load in the background holds up nobody but who asks for the same data. What fails to
 * load in the background is loaded again by who asks, who then gets the error.
 */
final class OnDemand<T> {
    /** Null once the value was asked for. */
    private Supplier<T> load;
    /** What was asked for; stays. */
    private volatile T used;
    /** Loaded, but not asked for yet. */
    private T prepared;
    /** The data packs' {@link #reloads} it was loaded at. */
    private int preparedAt;

    private volatile int reloads;

    OnDemand(Supplier<T> load) {
        this.load = load;
    }

    T get() {
        T value = used;
        return value != null ? value : first();
    }

    private synchronized T first() {
        if (used == null) {
            used = prepared != null && preparedAt == reloads ? prepared : load.get();
            prepared = null;
            load = null;
        }
        return used;
    }

    /** Loads it in this thread unless it is there already. */
    synchronized T prepare() {
        if (used != null) {
            return used;
        }
        int now = reloads;
        if (prepared == null || preparedAt != now) {
            prepared = null;
            prepared = load.get();
            preparedAt = now;
        }
        return prepared;
    }

    /**
     * The data packs were reloaded (one thread, does not wait): what nobody asked for yet is
     * loaded anew, from the files as they are now.
     */
    @SuppressWarnings("NonAtomicVolatileUpdate")
    void reloaded() {
        reloads++;
    }
}
