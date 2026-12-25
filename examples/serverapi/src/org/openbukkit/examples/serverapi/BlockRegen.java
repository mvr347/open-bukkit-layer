// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.Plugin;

/**
 * A one-block plugin's block: a player breaks it and the plugin sets it again one tick later
 * ({@code runTaskLater(…, 1)} from the BlockBreakEvent). On Paper the task runs before the world
 * ticks after the break's packet (at the same game time), so the client gets the new block with
 * the break's acknowledgement and the player keeps standing on it. The task also sees the day
 * time of the break: the scheduler runs before the clocks advance.
 */
final class BlockRegen implements Listener {
    private final Plugin plugin;
    private boolean armed;
    private String result = "not broken";

    BlockRegen(Plugin plugin) {
        this.plugin = plugin;
    }

    void arm() {
        armed = true;
        result = "not broken";
    }

    @EventHandler
    public void broken(BlockBreakEvent e) {
        if (!armed) return;
        armed = false;
        var block = e.getBlock();
        long broke = block.getWorld().getGameTime();
        long day = block.getWorld().getFullTime();
        result = "not set";
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            block.setType(Material.STONE);
                            result = "set at the break's game time "
                                    + (block.getWorld().getGameTime() == broke)
                                    + " day time "
                                    + (block.getWorld().getFullTime() == day);
                        },
                        1);
    }

    String result() {
        return result;
    }
}
