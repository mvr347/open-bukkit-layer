// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import io.papermc.paper.world.WorldClock;
import org.bukkit.NamespacedKey;

/** A world clock known by its key alone (a world's own clock, one the registry does not list). */
public record KeyedClock(NamespacedKey key) implements WorldClock, KeyedElement<WorldClock> {
    @Override
    public NamespacedKey getKey() {
        return key;
    }
}
