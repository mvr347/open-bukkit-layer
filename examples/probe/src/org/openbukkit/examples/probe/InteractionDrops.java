// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Arm one main-hand click, then read the inventory and the actual drops on a later tick. */
final class InteractionDrops implements Listener {
    /** What the test itself drops: others, as of blocks that break elsewhere in the world, do not count. */
    private static final Set<Material> EXPECTED = Set.of(Material.GOLD_INGOT, Material.DIAMOND, Material.EMERALD);

    private String action;
    private boolean cancel;
    private Boolean result;
    private int playerDrops;
    private int spawns;

    Object query(String[] args) {
        if (!args[0].equals("check")) {
            action = args[0];
            cancel = args[1].equals("cancel");
            result = null;
            playerDrops = spawns = 0;
            return action;
        }
        if (result == null) throw new IllegalStateException("Missing interaction drop result");
        var player = Bukkit.getPlayerExact(args[1]);
        var ground = player.getWorld().getNearbyEntities(player.getLocation(), 16, 8, 16).stream()
                .filter(Item.class::isInstance)
                .map(e -> ((Item) e).getItemStack());
        var stacks = args.length > 2 && args[2].equals("total")
                ? Stream.concat(ground, Arrays.stream(player.getInventory().getContents()))
                : ground;
        var items = stacks.filter(i -> i != null && !i.getType().isAir())
                .map(i -> i.getType().name() + " x" + i.getAmount())
                .sorted()
                .toList();
        return Map.of(
                "success", result,
                "hand", player.getInventory().getItemInMainHand().getAmount(),
                "items", items,
                "playerDrops", playerDrops,
                "spawns", spawns);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void replaceDrop(BlockBreakEvent event) {
        if (!"break".equals(action)) return;
        event.setDropItems(false);
        var block = event.getBlock();
        result = block.getWorld()
                .dropItemNaturally(block.getLocation(), new ItemStack(Material.GOLD_INGOT))
                .isValid();
        action = null;
    }

    @EventHandler
    public void interact(PlayerInteractEvent event) {
        if (action == null || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        event.setCancelled(true);
        var player = event.getPlayer();
        result = action.equals("player")
                ? player.dropItem(false)
                : player.getWorld()
                        .dropItem(
                                event.getClickedBlock().getLocation().add(2, 2, 0), new ItemStack(Material.DIAMOND, 2))
                        .isValid();
        action = null;
    }

    @EventHandler
    public void drop(PlayerDropItemEvent event) {
        if ("player".equals(action)) {
            playerDrops++;
            if (cancel) event.setCancelled(true);
        }
    }

    @EventHandler
    public void spawn(ItemSpawnEvent event) {
        if (action != null && EXPECTED.contains(event.getEntity().getItemStack().getType())) {
            spawns++;
            if (cancel && action.equals("world")) event.setCancelled(true);
        }
    }
}
