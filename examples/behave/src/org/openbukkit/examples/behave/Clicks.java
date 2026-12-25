// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Right clicks whose block and item a listener refuses apart: {@code click set <block> <item>
 * <slot> <policy>} makes the clicked block at 1/200/1, the item in the hand and what the
 * {@code PlayerInteractEvent} handler does ({@link Recorder#policy}), {@code click look <slot>}
 * says what the click left and takes all of it away again.
 */
final class Clicks {
    private static final int X = 1;
    private static final int Y = 200;
    private static final int Z = 1;

    private Clicks() {}

    static Object run(String[] a, Player player, World world, Map<String, String> policy) {
        int slot = Integer.parseInt(a[a[0].equals("set") ? 3 : 1]);
        if (a[0].equals("set")) {
            place(world, a[1]);
            player.getInventory().setItem(slot, item(a[2]));
            policy.put("PlayerInteractEvent", a[4]);
            return "ok";
        }
        policy.remove("PlayerInteractEvent");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("item", String.valueOf(player.getInventory().getItem(slot)));
        out.put("using", player.isHandRaised());
        // What the click placed is at the block, above it or on the side the player sees.
        List<String> blocks = new ArrayList<>();
        for (int[] at : new int[][] {{X, Y, Z}, {X, Y + 1, Z}, {X - 1, Y, Z}, {X, Y, Z - 1}}) {
            String block = world.getBlockAt(at[0], at[1], at[2]).getBlockData().getAsString();
            // Whether the lava of a bucket has flowed on already is timing.
            blocks.add(block.startsWith("minecraft:lava") && !block.endsWith("[level=0]") ? "minecraft:air" : block);
        }
        out.put("blocks", blocks);
        out.put("open", player.getOpenInventory().getType().toString());
        player.clearActiveItem();
        player.closeInventory();
        player.getInventory().setItem(slot, null);
        player.setCooldown(Material.BREAD, 0);
        place(world, "air");
        return out;
    }

    private static void place(World world, String block) {
        for (int x = X - 1; x <= X; x++) {
            for (int y = Y + 1; y >= Y; y--) {
                world.getBlockAt(x, y, Z).setType(Material.AIR, false);
            }
        }
        world.getBlockAt(X, Y, Z - 1).setType(Material.AIR, false);
        // Before the lava of a bucket flows on: how far it comes is timing.
        for (int x = X - 5; x <= X + 5; x++) {
            for (int z = Z - 5; z <= Z + 5; z++) {
                for (int y = Y - 1; y <= Y + 2; y++) {
                    if (world.getBlockAt(x, y, z).getType() == Material.LAVA) {
                        world.getBlockAt(x, y, z).setType(Material.AIR, false);
                    }
                }
            }
        }
        if (block.endsWith("_door")) {
            world.getBlockAt(X, Y, Z)
                    .setBlockData(Bukkit.createBlockData("minecraft:" + block + "[half=lower]"), false);
            world.getBlockAt(X, Y + 1, Z)
                    .setBlockData(Bukkit.createBlockData("minecraft:" + block + "[half=upper]"), false);
        } else {
            world.getBlockAt(X, Y, Z).setBlockData(Bukkit.createBlockData("minecraft:" + block), false);
        }
    }

    private static ItemStack item(String name) {
        String[] parts = name.split("x(?=[0-9]+$)");
        Material kind = Material.valueOf(parts[0]);
        return kind == Material.AIR ? null : new ItemStack(kind, parts.length > 1 ? Integer.parseInt(parts[1]) : 1);
    }
}
