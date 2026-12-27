// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.event.EventPriority;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** Where the stages of a Bukkit event run among the handlers of the server's other plugins. */
final class Stages {
    private Stages() {}

    /**
     * Whether {@link Events.State#done} of a kind runs in a stage of its own after the monitors of
     * every plugin: they still read and may change drops that go into the world there.
     */
    static boolean ends(int kind) {
        return kind == SoulEvents.EVENT_BLOCK_DROP;
    }

    /** The native priority of a kind's stage {@code p}. */
    static int priority(int kind, EventPriority p) {
        return switch (p) {
            case LOWEST -> SoulCore.PRIORITY_LOWEST;
            case LOW -> SoulCore.PRIORITY_LOW;
            case NORMAL -> SoulCore.PRIORITY_NORMAL;
            case HIGH -> SoulCore.PRIORITY_HIGH;
            // Here the layer runs a Java command or sends the lines of a chat message itself: after every
            // other plugin of the server that may still cancel it.
            case HIGHEST ->
                switch (kind) {
                    case SoulEvents.EVENT_PLAYER_CHAT,
                            SoulEvents.EVENT_PLAYER_COMMAND,
                            SoulEvents.EVENT_SERVER_COMMAND -> SoulCore.PRIORITY_MONITOR - 1;
                    default -> SoulCore.PRIORITY_HIGHEST;
                };
            // Block break listeners still replace drops here and death listeners cancel, which counts on
            // Paper. Finish before read-only native monitors.
            case MONITOR ->
                kind == SoulEvents.EVENT_BLOCK_BREAK
                                || kind == SoulEvents.EVENT_ENTITY_DYING
                                || kind == SoulEvents.EVENT_PLAYER_DEATH
                        ? SoulCore.PRIORITY_MONITOR - 1
                        : SoulCore.PRIORITY_MONITOR;
        };
    }
}
