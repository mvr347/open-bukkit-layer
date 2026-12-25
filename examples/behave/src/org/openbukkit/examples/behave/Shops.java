// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;

/**
 * Menus a plugin sells the contents of: what the player put in is counted when the menu closes and
 * belongs to the plugin, which forgets the inventory then ({@code shop create|menu <type>} opens
 * one, with an item for its first slot after the type, {@code shop make} one like {@code create} and {@code shop show <type>} one whose contents do not count, {@code shop trade} opens a merchant, {@code shop sold} tells what was sold so far, {@code shop forget} collects forgotten
 * inventories).
 */
final class Shops implements Listener {
    private final BehavePlugin plugin;
    private final List<Inventory> open = new ArrayList<>();
    private final List<String> sold = new ArrayList<>();

    Shops(BehavePlugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    void closed(InventoryCloseEvent event) {
        if (!open.remove(event.getInventory())) {
            return;
        }
        for (ItemStack item : event.getInventory().getContents()) {
            if (item != null && !item.isEmpty()) {
                sold.add(event.getInventory().getType() + " " + item.getType() + " " + item.getAmount());
            }
        }
    }

    /** The answer as one recorded call, as the API calls are compared. */
    Object run(String[] a) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("call", "shop " + String.join(" ", a));
        try {
            rec.put("r", Norm.of(answer(a)));
        } catch (RuntimeException e) {
            rec.put("r", "!" + e);
        }
        return rec;
    }

    private Object answer(String[] a) {
        return switch (a[0]) {
            case "create", "menu", "make" ->
                open(a[0], a[1], a.length > 2 ? new ItemStack(Material.valueOf(a[2])) : null);
            case "show" -> {
                Player player = (Player) plugin.fixture.target("playerA");
                InventoryView view = kind(a[1]).create(player, null);
                player.openInventory(view);
                yield view.getType();
            }
            case "sold" -> {
                List<String> all = List.copyOf(sold);
                sold.clear();
                yield all;
            }
            case "trade" -> trade();
            case "forget" -> {
                System.gc();
                yield open.size();
            }
            default -> throw new IllegalArgumentException("unknown shop call " + a[0]);
        };
    }

    private static MenuType kind(String type) {
        return Registry.MENU.getOrThrow(NamespacedKey.minecraft(type));
    }

    /** A merchant of the plugin that sells two emeralds for a stone. */
    private Object trade() {
        Player player = (Player) plugin.fixture.target("playerA");
        MerchantRecipe recipe = new MerchantRecipe(new ItemStack(Material.EMERALD, 2), 5);
        recipe.addIngredient(new ItemStack(Material.STONE));
        Merchant merchant = Bukkit.createMerchant();
        merchant.setRecipes(List.of(recipe));
        InventoryView view = player.openMerchant(merchant, true);
        return view == null ? null : view.getType();
    }

    private Object open(String how, String type, ItemStack first) {
        Player player = (Player) plugin.fixture.target("playerA");
        InventoryView view;
        if (how.equals("menu")) {
            view = kind(type).create(player, null);
            open.add(view.getTopInventory());
            if (first != null) view.getTopInventory().setItem(0, first);
            player.openInventory(view);
        } else {
            Inventory inventory = Bukkit.createInventory(null, InventoryType.valueOf(type.toUpperCase(Locale.ROOT)));
            if (how.equals("create")) open.add(inventory);
            if (first != null) inventory.setItem(0, first);
            view = player.openInventory(inventory);
        }
        return view == null ? null : view.getType();
    }
}
