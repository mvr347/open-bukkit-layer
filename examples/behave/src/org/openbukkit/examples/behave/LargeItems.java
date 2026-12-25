// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;

/**
 * {@code large <way>}: a shulker box full of full books (over 8 MiB) written and read back on one
 * way items take, within one tick. The answer says for every slot what came back.
 */
final class LargeItems {
    private static final int BOOKS = 27;
    private static final int PAGES = 100;
    private static final NamespacedKey KEY = new NamespacedKey("behave", "large");

    private LargeItems() {}

    private static ItemStack large() {
        return full("\u4e00");
    }

    /** A shulker box with 27 books of 100 whole pages. */
    static ItemStack full(String letter) {
        ItemStack box = new ItemStack(Material.SHULKER_BOX);
        BlockStateMeta meta = (BlockStateMeta) box.getItemMeta();
        ShulkerBox state = (ShulkerBox) meta.getBlockState();
        for (int i = 0; i < BOOKS; i++) {
            ItemStack book = new ItemStack(Material.WRITABLE_BOOK);
            BookMeta pages = (BookMeta) book.getItemMeta();
            String[] text = new String[PAGES];
            for (int p = 0; p < PAGES; p++) {
                text[p] = String.format("%02d %03d ", i, p) + letter.repeat(1000);
            }
            pages.setPages(Arrays.asList(text));
            book.setItemMeta(pages);
            state.getInventory().setItem(i, book);
        }
        meta.setBlockState(state);
        box.setItemMeta(meta);
        return box;
    }

    /** A shulker box with one stack of one item and one of several. */
    private static ItemStack small() {
        ItemStack box = new ItemStack(Material.SHULKER_BOX);
        BlockStateMeta meta = (BlockStateMeta) box.getItemMeta();
        ShulkerBox state = (ShulkerBox) meta.getBlockState();
        state.getInventory().addItem(new ItemStack(Material.STICK), new ItemStack(Material.STONE, 3));
        meta.setBlockState(state);
        box.setItemMeta(meta);
        return box;
    }

    /** What a stack is: its type and amount, for a shulker box the whole pages in it. */
    static String describe(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "-";
        }
        String out = stack.getType() + "x" + stack.getAmount();
        if (stack.getItemMeta() instanceof BlockStateMeta meta && meta.getBlockState() instanceof ShulkerBox box) {
            int whole = 0;
            ItemStack[] books = box.getInventory().getContents();
            for (int i = 0; i < books.length; i++) {
                ItemStack book = books[i];
                if (book != null && book.getItemMeta() instanceof BookMeta pages) {
                    for (int p = 1; p <= pages.getPageCount(); p++) {
                        String text = pages.getPage(p);
                        if (text.length() == 1007 && text.startsWith(String.format("%02d %03d ", i, p - 1))) {
                            whole++;
                        }
                    }
                }
            }
            out += "(" + whole + " pages)";
        }
        return out;
    }

    private static String describe(ItemStack[] stacks) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < stacks.length; i++) {
            if (stacks[i] != null && !stacks[i].isEmpty()) {
                out.add(i + "=" + describe(stacks[i]));
            }
        }
        return out.toString();
    }

    private static ItemStack[] row(int size) {
        ItemStack[] out = new ItemStack[size];
        out[0] = new ItemStack(Material.STONE, 5);
        out[1] = large();
        out[2] = new ItemStack(Material.DIRT, 3);
        out[size - 1] = large();
        return out;
    }

    /** Contents written whole, saved and restored as plugins do, then one slot; ends empty. */
    private static List<String> inventory(Inventory inv) {
        List<String> out = new ArrayList<>();
        inv.setContents(row(inv.getSize()));
        ItemStack[] saved = inv.getContents();
        out.add("contents " + describe(saved));
        inv.clear();
        out.add("cleared " + describe(inv.getContents()));
        inv.setContents(saved);
        out.add("restored " + describe(inv.getContents()));
        inv.setStorageContents(inv.getStorageContents());
        out.add("storage " + describe(inv.getStorageContents()));
        ItemStack moved = inv.getItem(1);
        inv.setItem(1, null);
        inv.setItem(3, moved);
        out.add("moved " + describe(inv.getContents()));
        inv.clear();
        return out;
    }

    private static String slot(Consumer<ItemStack> set, Supplier<ItemStack> get) {
        set.accept(large());
        // What was read is written back once more.
        set.accept(get.get());
        String out = describe(get.get());
        set.accept(null);
        return out + " then " + describe(get.get());
    }

    private static String data(PersistentDataHolder holder) {
        var data = holder.getPersistentDataContainer();
        data.set(KEY, PersistentDataType.BYTE_ARRAY, large().serializeAsBytes());
        String out = describe(ItemStack.deserializeBytes(data.get(KEY, PersistentDataType.BYTE_ARRAY)));
        data.remove(KEY);
        return out;
    }

    /** The player reads every line too: the comparison of the servers covers the chat. */
    static Object run(String way, Player player, World world) {
        List<String> lines = lines(way, player, world);
        lines.forEach(line -> player.sendMessage(way + " " + line));
        return lines;
    }

    private static List<String> lines(String way, Player player, World world) {
        Location at = new Location(world, -3.5, Fixture.Y, -3.5);
        Block block = at.getBlock();
        return switch (way) {
            case "player" -> inventory(player.getInventory());
            case "enderchest" -> inventory(player.getEnderChest());
            case "custom" -> inventory(Bukkit.createInventory(null, 27));
            case "chest" -> {
                block.setType(Material.CHEST);
                List<String> out = inventory(((Chest) block.getState()).getInventory());
                block.setType(Material.AIR);
                yield out;
            }
            case "blockstate" -> {
                block.setType(Material.CHEST);
                Chest chest = (Chest) block.getState();
                chest.getSnapshotInventory().setContents(row(27));
                List<String> out = new ArrayList<>();
                out.add("update " + chest.update());
                Chest now = (Chest) block.getState();
                out.add(describe(now.getInventory().getContents()));
                now.getSnapshotInventory().setContents(new ItemStack[] {small(), null, small()});
                out.add("small " + now.update());
                out.add(describe(((Chest) block.getState()).getInventory().getContents()));
                out.add("data " + data(now));
                now.getInventory().clear();
                block.setType(Material.AIR);
                yield out;
            }
            case "equipment" -> {
                List<String> out = new ArrayList<>();
                var armour = player.getInventory();
                out.add("offhand " + slot(armour::setItemInOffHand, armour::getItemInOffHand));
                out.add("helmet " + slot(armour::setHelmet, armour::getHelmet));
                out.add("cursor " + slot(player::setItemOnCursor, player::getItemOnCursor));
                ArmorStand stand = world.spawn(at, ArmorStand.class);
                var worn = stand.getEquipment();
                out.add("stand " + slot(s -> worn.setItem(EquipmentSlot.HEAD, s), worn::getHelmet));
                worn.setArmorContents(new ItemStack[] {null, null, null, large()});
                out.add("armour " + describe(worn.getArmorContents()));
                out.add("data " + data(stand));
                stand.remove();
                yield out;
            }
            case "entities" -> {
                List<String> out = new ArrayList<>();
                Item item = world.dropItem(at, large());
                out.add("drop " + describe(item.getItemStack()));
                item.setItemStack(item.getItemStack());
                out.add("again " + describe(item.getItemStack()));
                item.remove();
                ItemFrame frame = world.getNearbyEntitiesByType(ItemFrame.class, at, 3)
                        .iterator()
                        .next();
                out.add("frame " + slot(s -> frame.setItem(s, false), frame::getItem));
                ItemStack named = new ItemStack(Material.STICK);
                named.editMeta(m -> m.setCustomModelData(7));
                frame.setItem(named, false);
                frame.setItem(new ItemStack(Material.STICK), false);
                out.add("plain " + frame.getItem().equals(new ItemStack(Material.STICK)));
                frame.remove();
                world.getBlockAt(-4, Fixture.Y + 2, -4).setType(Material.AIR);
                yield out;
            }
            case "bytes" -> {
                List<String> out = new ArrayList<>();
                ItemStack large = large();
                out.add(describe(ItemStack.deserializeBytes(large.serializeAsBytes())));
                YamlConfiguration config = new YamlConfiguration();
                config.set("item", large);
                config.set(
                        "base64",
                        java.util.Base64.getEncoder()
                                .encodeToString(ItemStack.serializeItemsAsBytes(new ItemStack[] {large, null, large})));
                YamlConfiguration read = new YamlConfiguration();
                read.options().codePointLimit(Integer.MAX_VALUE);
                try {
                    read.loadFromString(config.saveToString());
                } catch (InvalidConfigurationException e) {
                    yield List.of("config " + e);
                }
                out.add("config " + describe(read.getItemStack("item")));
                out.add("base64 "
                        + describe(ItemStack.deserializeItemsFromBytes(
                                java.util.Base64.getDecoder().decode(read.getString("base64")))));
                yield out;
            }
            default -> LargeDrops.run(way, player, world);
        };
    }
}
