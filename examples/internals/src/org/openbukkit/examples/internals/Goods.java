// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.internals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * A Mojang chest menu a plugin runs itself, with ten stones in it ({@code goods}, with what the next
 * drag's listener does), what its listeners saw and where the stones are ({@code goods_after}), and a
 * player's inventory changed through Mojang's and Bukkit's classes in turn ({@code own_inventory}).
 */
final class Goods implements Listener {
    private final Logger log;
    private final List<String> events = new ArrayList<>();
    private SimpleContainer goods;
    private String next = "";

    Goods(Logger log) {
        this.log = log;
    }

    void open(Player player, ServerPlayer who, String next) {
        this.next = next;
        player.getInventory().clear();
        player.getWorld().getEntitiesByClass(Item.class).forEach(Item::remove);
        events.clear();
        goods = new SimpleContainer(27);
        goods.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 10));
        who.openMenu(new SimpleMenuProvider(
                (id, own, p) -> ChestMenu.threeRows(id, own, goods), Component.literal("Goods")));
    }

    /** Puts one stack in slot 0 of the open menu and one on the cursor, for a click whose action is compared. */
    void clicked(ServerPlayer who, String inside, String held) {
        who.containerMenu.getSlot(0).set(item(inside));
        who.containerMenu.setCarried(item(held));
        who.getInventory().setItem(3, item("stone:4"));
        who.getInventory().setItem(4, item("air:1"));
    }

    /** {@code dirt:5}, {@code bundle:40} (a bundle with that many stones in it). */
    private static net.minecraft.world.item.ItemStack item(String text) {
        String[] parts = text.split(":");
        int count = Integer.parseInt(parts[1]);
        var type = net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(
                net.minecraft.resources.Identifier.withDefaultNamespace(parts[0]));
        if (!parts[0].equals("bundle")) {
            return new net.minecraft.world.item.ItemStack(type, count);
        }
        var bundle = new net.minecraft.world.item.ItemStack(type);
        if (count > 0) {
            var contents = new net.minecraft.world.item.component.BundleContents.Mutable();
            contents.tryInsert(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, count));
            bundle.set(net.minecraft.core.component.DataComponents.BUNDLE_CONTENTS, contents.toImmutable());
        }
        return bundle;
    }

    @EventHandler
    public void click(InventoryClickEvent e) {
        if (goods != null && e.getView().getTopInventory().getSize() == 27) {
            events.add(
                    "click " + e.getRawSlot() + " " + e.getClick() + " " + e.getAction() + " " + stack(e.getCursor()));
        }
    }

    @EventHandler
    public void drag(InventoryDragEvent e) {
        if (goods == null || e.getView().getTopInventory().getSize() != 27) {
            return;
        }
        var items = new TreeMap<Integer, String>();
        e.getNewItems().forEach((slot, item) -> items.put(slot, stack(item)));
        events.add("drag " + e.getType() + " " + items + " old " + stack(e.getOldCursor()) + " cursor "
                + stack(e.getCursor()));
        switch (next) {
            case "cursor" -> e.setCursor(new ItemStack(Material.GOLD_INGOT, 2));
            case "cancel" -> e.setCancelled(true);
            case "close" -> e.getWhoClicked().closeInventory();
            default -> {}
        }
        next = "";
    }

    @EventHandler
    public void close(InventoryCloseEvent e) {
        if (goods != null && e.getView().getTopInventory().getSize() == 27) {
            events.add("close " + e.getReason());
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        if (goods != null) {
            events.add("quit");
        }
    }

    void after(Player player) {
        List<ItemStack> all =
                new ArrayList<>(Arrays.asList(player.getInventory().getContents()));
        all.add(player.getItemOnCursor());
        player.getWorld().getEntitiesByClass(Item.class).forEach(i -> all.add(i.getItemStack()));
        int inside = goods.getItems().stream()
                .mapToInt(net.minecraft.world.item.ItemStack::getCount)
                .sum();
        log.info("goods after: menu " + inside + ", with the player's " + (inside + count(all, Material.STONE))
                + " stones, gold " + count(all, Material.GOLD_INGOT) + ", events " + events);
        goods = null;
    }

    private static int count(List<ItemStack> all, Material type) {
        return all.stream()
                .filter(i -> i != null && i.getType() == type)
                .mapToInt(ItemStack::getAmount)
                .sum();
    }

    /** Each side sees at once what the other wrote, and nothing written is lost. */
    void ownInventory(Player player, ServerPlayer who) {
        var own = who.getInventory();
        var bukkit = player.getInventory();
        bukkit.clear();
        List<Object> seen = new ArrayList<>();
        bukkit.setItem(0, new ItemStack(Material.STONE, 5));
        seen.add(own.getItem(0).getCount());
        own.getItem(0).shrink(2);
        seen.add(stack(bukkit.getItem(0)));
        bukkit.addItem(new ItemStack(Material.STONE, 4));
        seen.add(own.getItem(0).getCount());
        own.setItem(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 2));
        bukkit.setItem(2, new ItemStack(Material.OAK_LOG));
        own.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
        own.getItem(0).grow(1);
        bukkit.setItem(0, null);
        seen.add(own.getItem(0).isEmpty());
        seen.add(Stream.of(bukkit.getStorageContents())
                .map(Goods::stack)
                .limit(5)
                .toList());
        seen.add(own.getNonEquipmentItems().stream()
                .limit(5)
                .map(net.minecraft.world.item.ItemStack::getCount)
                .toList());
        log.info("own inventory: " + seen);
    }

    private static String stack(ItemStack item) {
        return item == null || item.isEmpty() ? "none" : item.getType() + "x" + item.getAmount();
    }
}
