// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * {@code copies <way>}: items with data written into an inventory, then the plugin's own stacks,
 * stacks read from it and values taken from both changed: what every slot holds afterwards.
 */
final class ItemCopies {
    private static final NamespacedKey ID = new NamespacedKey("behave", "id");
    private static final NamespacedKey BYTES = new NamespacedKey("behave", "bytes");
    private static final NamespacedKey INNER = new NamespacedKey("behave", "inner");

    private ItemCopies() {}

    private static ItemStack item(int id, int amount) {
        ItemStack item = new ItemStack(Material.STICK, amount);
        item.editMeta(m -> {
            m.displayName(Component.text("item " + id));
            m.lore(List.of(Component.text("one"), Component.text("two")));
            m.addEnchant(Enchantment.SHARPNESS, 3, true);
            m.getPersistentDataContainer().set(ID, PersistentDataType.INTEGER, id);
        });
        return item;
    }

    private static String describe(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return "-";
        }
        var m = item.getItemMeta();
        var data = m.getPersistentDataContainer();
        String name =
                m.hasDisplayName() ? PlainTextComponentSerializer.plainText().serialize(m.displayName()) : "unnamed";
        return item.getType() + "x" + item.getAmount() + " " + name + " lore "
                + (m.hasLore() ? m.lore().size() : 0)
                + " sharpness " + item.getEnchantmentLevel(Enchantment.SHARPNESS) + " id "
                + data.get(ID, PersistentDataType.INTEGER) + data(data);
    }

    private static String data(PersistentDataContainer data) {
        byte[] bytes = data.get(BYTES, PersistentDataType.BYTE_ARRAY);
        PersistentDataContainer inner = data.get(INNER, PersistentDataType.TAG_CONTAINER);
        return (bytes == null ? "" : " bytes " + bytes[0])
                + (inner == null ? "" : " inner " + inner.get(ID, PersistentDataType.INTEGER));
    }

    private static void change(ItemStack item) {
        item.setAmount(9);
        item.removeEnchantment(Enchantment.SHARPNESS);
        item.editMeta(m -> {
            m.displayName(Component.text("changed"));
            m.lore(null);
            m.getPersistentDataContainer().set(ID, PersistentDataType.INTEGER, -1);
        });
    }

    private static List<String> inventory(Inventory inv) {
        List<String> out = new ArrayList<>();
        ItemStack mine = item(1, 2);
        inv.setItem(0, mine);
        inv.setItem(1, mine);
        change(mine);
        out.add("own changed: " + describe(inv.getItem(0)) + ", " + describe(inv.getItem(1)));
        inv.setItem(1, mine);
        out.add("own again: " + describe(inv.getItem(0)) + ", " + describe(inv.getItem(1)));

        ItemStack both = item(2, 5);
        ItemStack[] row = new ItemStack[inv.getStorageContents().length];
        row[0] = both;
        row[1] = both;
        row[2] = both.clone();
        inv.setStorageContents(row);
        change(both);
        inv.getItem(0).removeEnchantments();
        inv.getItem(1).setAmount(7);
        out.add("read changed: " + describe(inv.getItem(0)) + ", " + describe(inv.getItem(1)) + ", "
                + describe(inv.getItem(2)) + ", " + describe(row[2]));

        ItemStack read = inv.getItem(2);
        inv.setItem(3, read);
        ItemStack copy = read.clone();
        copy.removeEnchantment(Enchantment.SHARPNESS);
        change(read);
        out.add("moved: " + describe(inv.getItem(2)) + ", " + describe(inv.getItem(3)) + ", " + describe(copy));

        // Built anew with the same content: a server may keep them as one, the slots stay apart.
        for (int i = 0; i < 4; i++) {
            inv.setItem(i, item(3, 4));
        }
        change(inv.getItem(0));
        inv.getItem(1).setAmount(1);
        inv.setItem(2, null);
        inv.setItem(4, item(3, 4));
        out.add("equal: " + describe(inv.getItem(0)) + ", " + describe(inv.getItem(1)) + ", " + describe(inv.getItem(2))
                + ", " + describe(inv.getItem(3)) + ", " + describe(inv.getItem(4)));

        // More different stacks than a server may remember, each with two amounts, twice.
        int wrong = 0;
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 300; i++) {
                ItemStack item = item(i, 1);
                inv.setItem(4, item);
                item.setAmount(3);
                inv.setItem(5, item);
                if (!describe(inv.getItem(4)).equals(describe(item(i, 1)))
                        || !describe(inv.getItem(5)).equals(describe(item(i, 3)))) {
                    wrong++;
                }
            }
        }
        out.add("many: " + wrong + " wrong");
        inv.clear();
        out.add("cleared: " + inv.isEmpty());
        return out;
    }

    /** Arrays and containers of an item's data, changed by the plugin that stored or read them. */
    private static List<String> values(Inventory inv) {
        List<String> out = new ArrayList<>();
        byte[] bytes = {1, 2, 3};
        ItemStack mine = item(1, 1);
        PersistentDataContainer[] kept = new PersistentDataContainer[2];
        mine.editPersistentDataContainer(data -> {
            PersistentDataContainer inner = data.getAdapterContext().newPersistentDataContainer();
            inner.set(ID, PersistentDataType.INTEGER, 1);
            data.set(BYTES, PersistentDataType.BYTE_ARRAY, bytes);
            data.set(INNER, PersistentDataType.TAG_CONTAINER, inner);
            kept[0] = data;
            kept[1] = inner;
        });
        inv.setItem(0, mine);
        bytes[0] = 50;
        kept[1].set(ID, PersistentDataType.INTEGER, 50);
        kept[0].set(ID, PersistentDataType.INTEGER, 50);
        out.add("stored: " + describe(mine) + ", " + describe(inv.getItem(0)));
        var read = inv.getItem(0).getItemMeta().getPersistentDataContainer();
        read.get(BYTES, PersistentDataType.BYTE_ARRAY)[0] = 60;
        read.get(INNER, PersistentDataType.TAG_CONTAINER).set(ID, PersistentDataType.INTEGER, 60);
        out.add("read: " + describe(inv.getItem(0)) + data(read));
        inv.setItem(1, mine);
        out.add("again: " + describe(inv.getItem(1)));
        inv.clear();
        return out;
    }

    static Object run(String way, Player player, World world) {
        return switch (way) {
            case "player" -> inventory(player.getInventory());
            case "custom" -> inventory(Bukkit.createInventory(null, 27));
            case "values" -> values(Bukkit.createInventory(null, 27));
            case "open" -> {
                Inventory menu = Bukkit.createInventory(null, 27);
                player.openInventory(menu);
                List<String> out = inventory(menu);
                out.addAll(values(menu));
                player.closeInventory();
                yield out;
            }
            case "chest" -> {
                Block block = new Location(world, -3.5, Fixture.Y, -3.5).getBlock();
                block.setType(Material.CHEST);
                Inventory chest = ((Chest) block.getState()).getInventory();
                List<String> out = inventory(chest);
                out.addAll(values(chest));
                block.setType(Material.AIR);
                yield out;
            }
            default -> throw new IllegalArgumentException("unknown way " + way);
        };
    }
}
