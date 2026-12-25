// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.TreeType;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Listeners of {@code StructureGrowEvent} and {@code BlockFertilizeEvent}. {@code growth hear <how>}
 * starts one that does {@code how} to the first growth and tells what the events said, without what is
 * random about a tree: {@code cancel} cancels the first event, {@code uncancel} and {@code refuse} the
 * second, {@code trunk} keeps only the block at the place, {@code clear} none, {@code glass} makes the leaves glass, {@code
 * swap} puts another state of the place into the list, {@code chest} one with items, {@code more} adds
 * the block five below, {@code late} takes the logs out in the second event. {@code growth apply <x>
 * <y> <z>} uses bone meal as a plugin until something grows, {@code growth tick} random ticks, {@code
 * growth tree <x> <y> <z> <type>} is {@code generateTree}, {@code growth left <x> <y> <z>} how much a
 * dispenser has, {@code growth told} what was heard and what is there.
 */
final class Growth implements Listener {
    private static Growth active;

    /** What only some huge fungi have. */
    private static final Set<Material> RANDOM =
            Set.of(Material.SHROOMLIGHT, Material.WEEPING_VINES, Material.WEEPING_VINES_PLANT);

    private final String how;
    private final Player player;
    private final List<String> told = new ArrayList<>();
    /** The list of the first event; it is the second's as well. */
    private List<BlockState> list;

    private boolean over;
    private Block place;

    private Growth(String how, Player player) {
        this.how = how;
        this.player = player;
    }

    /** The answer, which the player gets as chat too: that is compared. */
    static Object run(String[] a, Player player, World world) {
        Object said = answer(a, player, world);
        if (said instanceof List<?> lines) {
            lines.forEach(l -> player.sendMessage(l.toString()));
        } else {
            player.sendMessage(a[0] + " " + said);
        }
        return said;
    }

    private static Object answer(String[] a, Player player, World world) {
        switch (a[0]) {
            case "hear" -> {
                stop();
                active = new Growth(a[1], player);
                Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
                return "ok";
            }
            case "told" -> {
                List<String> out = active.told;
                stop();
                around(out, world);
                return out;
            }
            default -> {
                Block block = world.getBlockAt(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
                if (a[0].equals("left")) {
                    ItemStack left =
                            ((Container) block.getState()).getInventory().getItem(0);
                    return left == null ? 0 : left.getAmount();
                }
                if (a[0].equals("tree")) {
                    return block.getWorld().generateTree(block.getLocation(), TreeType.valueOf(a[4]));
                }
                for (int i = 0; i < 400 && !active.over; i++) {
                    if (a[0].equals("tick")) {
                        block.randomTick();
                        active.over |= active.list != null;
                    } else {
                        boolean used = block.applyBoneMeal(BlockFace.UP);
                        if (active.over) {
                            return used;
                        }
                    }
                }
                return active.over ? "asked" : "nothing";
            }
        }
    }

    private static void stop() {
        if (active != null) {
            HandlerList.unregisterAll(active);
            active = null;
        }
    }

    /** The kinds of blocks and items around the place, and how many items a chest there holds. */
    private static void around(List<String> out, World world) {
        TreeSet<String> kinds = new TreeSet<>();
        for (int x = 9; x <= 23; x++) {
            for (int y = 224; y <= 245; y++) {
                for (int z = -17; z <= -3; z++) {
                    Material kind = world.getBlockAt(x, y, z).getType();
                    if (!RANDOM.contains(kind)) {
                        kinds.add(kind.name());
                    }
                }
            }
        }
        out.add("there " + kinds);
        Block at = world.getBlockAt(16, 230, -10);
        out.add("place " + at.getBlockData().getAsString());
        if (at.getState() instanceof Chest chest) {
            out.add("chest " + chest.getBlockInventory().getItem(0));
        }
        Map<Material, Integer> items = new TreeMap<>();
        for (Item item : world.getNearbyEntitiesByType(Item.class, at.getLocation(), 15)) {
            items.merge(item.getItemStack().getType(), item.getItemStack().getAmount(), Integer::sum);
        }
        out.add("items " + items);
    }

    /** What the list holds: how many blocks (a tree's only as one or many), their kinds, and which stay as they are. */
    private void tell(String event, boolean cancelled, List<BlockState> blocks) {
        TreeSet<String> kinds = new TreeSet<>();
        TreeSet<String> same = new TreeSet<>();
        TreeSet<String> classes = new TreeSet<>();
        for (BlockState s : blocks) {
            if (RANDOM.contains(s.getType())) {
                continue;
            }
            kinds.add(s.getType().name());
            if (s.getBlockData().equals(s.getBlock().getBlockData())) {
                same.add(s.getType().name());
            }
            classes.add(s instanceof org.bukkit.block.TileState ? "tile" : "plain");
        }
        told.add(event + " cancelled " + cancelled + " blocks " + Math.min(blocks.size(), 5) + " " + kinds + " same "
                + same + " " + classes + " first "
                + (blocks.isEmpty() ? "none" : blocks.getFirst().getLocation().toVector()));
    }

    @EventHandler(priority = EventPriority.HIGH)
    void grow(BlockGrowEvent e) {
        if (!over) {
            told.add("grow " + e.getNewState().getBlockData().getAsString());
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    void structure(StructureGrowEvent e) {
        if (over) {
            e.setCancelled(true);
            return;
        }
        Location at = e.getLocation();
        list = e.getBlocks();
        place = at.getBlock();
        tell(
                "structure " + at.toVector() + " " + e.getSpecies() + " bonemeal " + e.isFromBonemeal() + " "
                        + (e.getPlayer() == null ? "nobody" : e.getPlayer().getName()),
                e.isCancelled(),
                list);
        change(true);
        if (how.equals("cancel") || how.equals("uncancel")) {
            e.setCancelled(true);
        }
        Bukkit.getScheduler().runTask(JavaPlugin.getPlugin(BehavePlugin.class), () -> over = true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void fertilize(BlockFertilizeEvent e) {
        if (over) {
            e.setCancelled(true);
            return;
        }
        boolean first = list == null;
        place = e.getBlock();
        tell(
                "fertilize " + place.getLocation().toVector() + " "
                        + (e.getPlayer() == null ? "nobody" : e.getPlayer().getName()) + " same list "
                        + (list == e.getBlocks()),
                e.isCancelled(),
                e.getBlocks());
        list = e.getBlocks();
        if (first) {
            change(true);
        }
        change(false);
        if (how.equals("refuse") || first && how.equals("cancel")) {
            e.setCancelled(true);
        } else if (how.equals("uncancel")) {
            e.setCancelled(false);
        }
        over = true;
        int before = meal();
        Bukkit.getScheduler()
                .runTaskLater(JavaPlugin.getPlugin(BehavePlugin.class), () -> told.add("used " + (before - meal())), 1);
    }

    private int meal() {
        int n = 0;
        for (ItemStack s : player.getInventory().getContents()) {
            if (s != null && s.getType() == Material.BONE_MEAL) {
                n += s.getAmount();
            }
        }
        return n;
    }

    private void change(boolean early) {
        switch (how) {
            case "trunk" -> list.removeIf(s -> early && !s.getLocation().equals(place.getLocation()));
            case "clear" -> list.clear();
            case "glass" ->
                list.stream()
                        .filter(s -> s.getType().name().endsWith("_LEAVES"))
                        .forEach(s -> s.setType(Material.GLASS));
            case "late" -> list.removeIf(s -> !early && s.getType().name().endsWith("_LOG"));
            case "swap", "chest" -> {
                if (!early) {
                    return;
                }
                BlockState other = place.getState();
                if (how.equals("chest")) {
                    // The state of a chest with items, which is gone again.
                    BlockData before = place.getBlockData();
                    place.setType(Material.CHEST, false);
                    Chest chest = (Chest) place.getState();
                    chest.getSnapshotInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
                    place.setBlockData(before, false);
                    other = chest;
                } else {
                    other.setType(Material.GOLD_BLOCK);
                }
                list.removeIf(s -> s.getLocation().equals(place.getLocation()));
                list.add(other);
            }
            case "more" -> {
                if (early) {
                    BlockState below = place.getRelative(0, -5, 0).getState();
                    below.setType(Material.GOLD_BLOCK);
                    list.add(below);
                }
            }
            default -> {}
        }
    }
}
