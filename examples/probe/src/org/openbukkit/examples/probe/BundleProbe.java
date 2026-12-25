// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BundleMeta;

/**
 * Bundle contents written by a plugin and changed by slot commands: the entries of the bundle in
 * container.9 before and after one case, with their item total. Stones of coprime max stack sizes
 * make weights whose fractions overflow Vanilla's 32-bit arithmetic. A command dispatched inside the
 * probe command runs after it (Vanilla queues nested commands), so {@link #result} reads the bundle in
 * a later probe step.
 */
final class BundleProbe {
    private static final int SLOT = 9;
    private static final String CONTENTS = "{type:\"minecraft:contents\",component:\"minecraft:bundle_contents\","
            + "slot_source:{type:\"minecraft:slot_range\",slots:\"container.9\"}}";
    private static final String EMPTY_SLOTS =
            "{type:\"minecraft:filtered\",item_filter:{items:\"minecraft:air\"}," + "slot_source:" + CONTENTS + "}";
    private static final int[] COPRIME = {61, 59, 53, 47, 43, 41, 37, 31, 29, 23, 19, 17, 13, 11};

    private static List<String> before;

    private BundleProbe() {}

    static Object run(Player player, String which) {
        PlayerInventory inv = player.getInventory();
        String replace = "item replace entity " + player.getName() + " ";
        return switch (which) {
            // Two dirt for the one would overfill the bundle: refused, the 63 stones stay.
            case "refused" ->
                command(
                        inv,
                        bundle(stack(Material.DIRT, 1, 64), stack(Material.STONE, 63, 64)),
                        replace + CONTENTS + " with dirt 2");
            // A stone for the dirt fits: the stones merge into one entry.
            case "fits" ->
                command(
                        inv,
                        bundle(stack(Material.DIRT, 1, 64), stack(Material.STONE, 63, 64)),
                        replace + CONTENTS + " with stone 1");
            // A stone of 41 for the first one overflows the weight: unchanged.
            case "replace_overflow" ->
                command(inv, withDirt(stones(5), 61), replace + CONTENTS + " with stone[max_stack_size=41]");
            // A stone of 41 appended to five coprime stones overflows: unchanged.
            case "append_overflow" ->
                command(inv, bundle(stones(5)), replace + EMPTY_SLOTS + " with stone[max_stack_size=41]");
            // Appending what fits keeps the stored entries.
            case "append" -> command(inv, bundle(stones(4)), replace + EMPTY_SLOTS + " with stone[max_stack_size=43]");
            // Loot contents of six coprime stones overflow: unchanged.
            case "loot_overflow" ->
                command(
                        inv,
                        bundle(stones(5)),
                        "item modify entity " + player.getName() + " container.9 " + setContents(6));
            // A plugin stores fourteen coprime stones whole; a slot command leaves them alone.
            case "invalid_weight" -> command(inv, bundle(stones(COPRIME.length)), replace + CONTENTS + " with dirt 1");
            // A plugin write to a slot the inventory has not fails and changes nothing.
            case "invalid_slot" -> invalidSlot(inv);
            default -> throw new IllegalArgumentException("unknown case " + which);
        };
    }

    private static String command(PlayerInventory inv, ItemStack bundle, String command) {
        inv.setItem(SLOT, bundle);
        before = entries(inv.getItem(SLOT));
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        return "started";
    }

    /** The bundle after the last case's command, with the item totals before and after. */
    static Object result(Player player) {
        PlayerInventory inv = player.getInventory();
        List<String> after = entries(inv.getItem(SLOT));
        inv.setItem(SLOT, null);
        return Map.of("before", before, "after", after, "total", List.of(total(before), total(after)));
    }

    private static Map<String, Object> invalidSlot(PlayerInventory inv) {
        ItemStack bundle = bundle(stones(3));
        inv.setItem(SLOT, bundle);
        String outcome;
        try {
            inv.setItem(inv.getSize() + 10, bundle(stones(1)));
            outcome = "accepted";
        } catch (RuntimeException e) {
            outcome = "refused";
        }
        List<String> after = entries(inv.getItem(SLOT));
        int bundles = 0;
        for (ItemStack s : inv.getContents()) {
            bundles += s != null && s.getType() == Material.BUNDLE ? s.getAmount() : 0;
        }
        inv.setItem(SLOT, null);
        return Map.of("outcome", outcome, "after", after, "bundles", bundles);
    }

    private static ItemStack stack(Material type, int amount, int max) {
        ItemStack s = new ItemStack(type, amount);
        var meta = s.getItemMeta();
        if (max != type.getMaxStackSize()) {
            meta.setMaxStackSize(max);
        }
        s.setItemMeta(meta);
        return s;
    }

    private static List<ItemStack> stones(int n) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(stack(Material.STONE, 1, COPRIME[i]));
        }
        return out;
    }

    private static ItemStack withDirt(List<ItemStack> items, int max) {
        List<ItemStack> all = new ArrayList<>(items);
        all.add(stack(Material.DIRT, 1, max));
        return bundle(all);
    }

    private static ItemStack bundle(ItemStack... items) {
        return bundle(List.of(items));
    }

    private static ItemStack bundle(List<ItemStack> items) {
        ItemStack b = new ItemStack(Material.BUNDLE);
        BundleMeta meta = (BundleMeta) b.getItemMeta();
        meta.setItems(items);
        b.setItemMeta(meta);
        return b;
    }

    private static String setContents(int n) {
        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < n; i++) {
            entries.append(i == 0 ? "" : ",")
                    .append(
                            "{type:\"minecraft:item\",name:\"minecraft:stone\",modifier:[{type:\"minecraft:set_components\",")
                    .append("components:{\"minecraft:max_stack_size\":")
                    .append(COPRIME[i])
                    .append("}}]}");
        }
        return "{type:\"minecraft:set_contents\",component:\"minecraft:bundle_contents\",entries:[" + entries + "]}";
    }

    private static List<String> entries(ItemStack bundle) {
        List<String> out = new ArrayList<>();
        if (bundle != null && bundle.getItemMeta() instanceof BundleMeta meta) {
            for (ItemStack s : meta.getItems()) {
                out.add(s.getType() + ":" + s.getAmount() + "/" + s.getMaxStackSize());
            }
        }
        return out;
    }

    private static int total(List<String> entries) {
        int n = 0;
        for (String e : entries) {
            n += Integer.parseInt(e.substring(e.indexOf(':') + 1, e.indexOf('/')));
        }
        return n;
    }
}
