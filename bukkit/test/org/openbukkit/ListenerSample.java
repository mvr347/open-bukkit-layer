// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;

/** A plugin class that adds its listener to a handler list itself (the self test rewrites it). */
public final class ListenerSample {
    private ListenerSample() {}

    public static void add(HandlerList handlers, RegisteredListener listener) {
        handlers.register(listener);
    }
}
