// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

/** An event another plugin published ({@link PluginApis#on}). */
public final class PluginEvent {
    private final String name;
    private final Data data;
    private boolean cancelled;

    PluginEvent(String name, Data data, boolean cancelled) {
        this.name = name;
        this.data = data;
        this.cancelled = cancelled;
    }

    /** Its name, such as {@code shop:sold}. */
    public String name() {
        return name;
    }

    /** What it says. */
    public Data data() {
        return data;
    }

    /** Whether a listener cancelled it. */
    public boolean isCancelled() {
        return cancelled;
    }

    /** Cancels it, or takes that back. The plugin that published it learns that and decides what it means. */
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }
}
