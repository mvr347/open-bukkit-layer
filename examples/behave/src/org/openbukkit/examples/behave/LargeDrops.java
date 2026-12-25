// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * A shulker box full of full books (2.7 MiB, players can still receive it) as a drop that a plugin
 * changes in the event of the drop: {@code large <event>=<how>} sets what the listener does,
 * {@code large count} says every box in the world and on the player.
 */
final class LargeDrops implements Listener {
    private static final String LETTER = "x";
    private static LargeDrops active;

    private final String event;
    private final String how;

    private LargeDrops(String event, String how) {
        this.event = event;
        this.how = how;
    }

    static List<String> run(String way, Player player, World world) {
        Block block = world.getBlockAt(1, Fixture.Y, 1);
        switch (way) {
            case "place" -> {
                block.setType(Material.SHULKER_BOX);
                ShulkerBox held = (ShulkerBox) ((org.bukkit.inventory.meta.BlockStateMeta)
                                LargeItems.full(LETTER).getItemMeta())
                        .getBlockState();
                ShulkerBox box = (ShulkerBox) block.getState();
                box.getInventory().setContents(held.getInventory().getContents());
            }
            case "chest-place" -> {
                block.setType(Material.CHEST);
                ((Chest) block.getState()).getInventory().setItem(4, LargeItems.full(LETTER));
            }
            case "hold" -> player.getInventory().setItemInMainHand(LargeItems.full(LETTER));
            case "lay" ->
                world.dropItem(player.getLocation(), LargeItems.full(LETTER)).setPickupDelay(5);
            case "clear" -> {
                listen(null);
                block.setType(Material.AIR);
                player.getInventory().clear();
                items(player, world).forEach(Item::remove);
            }
            case "count" -> {
                return count(player, world, block);
            }
            default -> {
                String[] parts = way.split("=");
                listen(new LargeDrops(parts[0], parts[1]));
            }
        }
        return List.of("done");
    }

    private static void listen(LargeDrops next) {
        if (active != null) {
            HandlerList.unregisterAll(active);
        }
        active = next;
        if (next != null) {
            Bukkit.getPluginManager().registerEvents(next, JavaPlugin.getPlugin(BehavePlugin.class));
        }
    }

    private static Collection<Item> items(Player player, World world) {
        return world.getNearbyEntitiesByType(Item.class, new Location(world, 0.5, Fixture.Y, 0.5), 30);
    }

    private static String describe(ItemStack stack) {
        String name = stack.hasItemMeta() && stack.getItemMeta().hasDisplayName() ? " named" : "";
        return LargeItems.describe(stack) + name;
    }

    private static List<String> count(Player player, World world, Block block) {
        // Who holds it when is timing (the pickup delay): what there is.
        List<String> out = new ArrayList<>();
        items(player, world).forEach(item -> out.add("item " + describe(item.getItemStack())));
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && !stack.isEmpty()) {
                out.add("item " + describe(stack));
            }
        }
        out.sort(null);
        BlockState state = block.getState();
        long books = state instanceof ShulkerBox box
                ? Stream.of(box.getInventory().getContents())
                        .filter(s -> s != null)
                        .count()
                : 0;
        out.add("block " + block.getType() + " " + books);
        return out;
    }

    private boolean on(Event e) {
        if (!e.getEventName().equals(event)) {
            return false;
        }
        if (how.equals("cancel") && e instanceof Cancellable c) {
            c.setCancelled(true);
            return false;
        }
        return true;
    }

    private ItemStack changed(ItemStack stack) {
        stack.editMeta(m -> m.displayName(Component.text("changed")));
        return stack;
    }

    private void change(Item item) {
        for (int i = how.equals("twice") ? 2 : 1; i > 0; i--) {
            item.setItemStack(changed(item.getItemStack()));
        }
    }

    @EventHandler
    void broken(BlockDropItemEvent e) {
        if (on(e)) {
            e.getItems().forEach(this::change);
        }
    }

    @EventHandler
    void spawned(ItemSpawnEvent e) {
        if (on(e)) {
            change(e.getEntity());
        }
    }

    @EventHandler
    void dropped(PlayerDropItemEvent e) {
        if (on(e)) {
            change(e.getItemDrop());
        }
    }

    @EventHandler
    void pickedUp(EntityPickupItemEvent e) {
        if (on(e)) {
            change(e.getItem());
        }
    }

    @EventHandler
    void died(PlayerDeathEvent e) {
        if (on(e)) {
            e.getDrops().replaceAll(this::changed);
        }
    }
}
