// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

/** An event another plugin published ({@link PluginApis#on}). */
public final class PluginEvent {
    private final String name;
    private final byte[] bytes;
    /** What {@link #bytes} says, decoded when it is first asked for. */
    private Data data;

    private boolean cancelled;

    PluginEvent(String name, byte[] bytes, boolean cancelled) {
        this.name = name;
        this.bytes = bytes;
        this.cancelled = cancelled;
    }

    /** Its name, such as {@code shop:sold}. */
    public String name() {
        return name;
    }

    /**
     * What it says. Plugins may also publish something else than fields, such as plain text: read that
     * with {@link #bytes}.
     *
     * @throws PluginCallException {@link PluginCallException.Code#INVALID_ARGUMENT} when it has no fields
     */
    public Data data() {
        if (data == null) {
            data = Data.decode(bytes);
        }
        return data;
    }

    /** What the other plugin published, as it is: a copy, for events without fields. */
    public byte[] bytes() {
        return bytes.clone();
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
