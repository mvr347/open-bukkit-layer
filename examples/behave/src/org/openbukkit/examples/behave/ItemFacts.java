// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** {@code itemfacts}: how long each item is used, and which materials repair each item that wears out. */
final class ItemFacts {
    private static final List<Material> REPAIRS = List.of(
            Material.OAK_PLANKS,
            Material.COBBLESTONE,
            Material.LEATHER,
            Material.COPPER_INGOT,
            Material.IRON_INGOT,
            Material.GOLD_INGOT,
            Material.DIAMOND,
            Material.NETHERITE_INGOT,
            Material.TURTLE_SCUTE,
            Material.ARMADILLO_SCUTE,
            Material.PHANTOM_MEMBRANE,
            Material.BREEZE_ROD,
            Material.STICK);

    private ItemFacts() {}

    static List<String> run() {
        List<String> out = new ArrayList<>();
        for (Material type : Material.values()) {
            if (type.isLegacy() || !type.isItem() || type.isAir()) {
                continue;
            }
            ItemStack item = new ItemStack(type);
            int ticks = item.getMaxItemUseDuration(null);
            if (ticks != 0) {
                out.add(type + " used " + ticks);
            }
            if (type.getMaxDurability() > 0) {
                List<Material> by = REPAIRS.stream()
                        .filter(m -> item.isRepairableBy(new ItemStack(m)))
                        .toList();
                out.add(type + " repaired by " + by);
            }
        }
        out.add("empty " + ItemStack.empty().getMaxItemUseDuration(null)
                + ItemStack.empty().isRepairableBy(new ItemStack(Material.STICK))
                + new ItemStack(Material.IRON_SWORD).isRepairableBy(ItemStack.empty()));
        return out;
    }
}
