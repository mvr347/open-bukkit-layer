// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import io.papermc.paper.event.player.PlayerFailMoveEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * The failed moves of the scenario probe ({@code fail_move} starts it, {@code fail_moves} answers
 * and forgets them): the reason of a {@code PlayerFailMoveEvent}, what a listener reads of the
 * player and its world in it and what the other plugins decided. Each different one once: how many
 * moves a client sends before it learns of its setback is timing.
 */
final class FailMoveProbe implements Listener {
    private static final Set<List<Object>> SEEN = new LinkedHashSet<>();

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFailMove(PlayerFailMoveEvent event) {
        Player player = event.getPlayer();
        Location from = event.getFrom();
        Location to = event.getTo();
        SEEN.add(List.of(
                player.getName(),
                event.getFailReason().name(),
                "allowed " + event.isAllowed(),
                "warning " + event.getLogWarning(),
                "flying " + player.isFlying(),
                "chunk loaded " + player.getWorld().isChunkLoaded(to.getBlockX() >> 4, to.getBlockZ() >> 4),
                "block " + to.getBlock().getType(),
                "rotation " + from.getYaw() + "/" + from.getPitch() + " " + to.getYaw() + "/" + to.getPitch()));
    }

    static Object take() {
        List<Object> seen = new ArrayList<>(SEEN);
        SEEN.clear();
        return seen;
    }
}
