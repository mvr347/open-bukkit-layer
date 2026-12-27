// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.laterlisteners;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Test plugin of scripts/later-listeners-test.sh: logs "ok: ..." or "FAILED: ..." per check. */
public final class LaterListenersPlugin extends JavaPlugin implements Listener {
    /** What the native handlers do (native/later_native.c). */
    private enum Native {
        NOTHING,
        WRITE_BACK,
        TAKE_ALL,
        TAKE_FIRST,
        FLAG,
        CANCEL,
        ADD
    }

    /** What the listener between them does. */
    private enum Act {
        NOTHING,
        CLEAR,
        REMOVE_FIRST,
        CHANGE_FIRST,
        CANCEL,
        ADD
    }

    /** The amount {@link Act#CHANGE_FIRST} sets. */
    private static final int CHANGED = 5;
    /** What {@link Act#ADD} adds. */
    private static final String EXTRA = "DIAMOND 4";

    /** The drops as they should be: those with an item entity of the server first. */
    private static final class Drops {
        final List<String> stacks = new ArrayList<>();
        int entities;
        boolean cancelled;

        void apply(Native act) {
            switch (act) {
                case TAKE_ALL -> stacks.clear();
                case TAKE_FIRST -> {
                    if (!stacks.isEmpty()) stacks.removeFirst();
                }
                case FLAG -> {
                    if (entities > 0) {
                        stacks.removeFirst();
                        entities--;
                    }
                }
                case CANCEL -> cancelled = true;
                case ADD -> {
                    if (!stacks.isEmpty()) stacks.add(stacks.getFirst());
                }
                default -> {}
            }
            entities = Math.min(entities, stacks.size());
        }

        void apply(Act act) {
            switch (act) {
                case CLEAR, CANCEL -> stacks.clear();
                case REMOVE_FIRST -> {
                    if (!stacks.isEmpty()) {
                        stacks.removeFirst();
                        entities = Math.max(0, entities - 1);
                    }
                }
                case CHANGE_FIRST -> {
                    if (!stacks.isEmpty()) {
                        stacks.set(0, stacks.getFirst().split(" ")[0] + " " + CHANGED);
                    }
                }
                case ADD -> stacks.add(EXTRA);
                default -> {}
            }
            entities = Math.min(entities, stacks.size());
        }
    }

    private Act act = Act.NOTHING;
    /** What the first listener saw and the last one. */
    private final List<List<String>> seen = new ArrayList<>();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player player = Bukkit.getOnlinePlayers().iterator().next();
        switch (args.length == 0 ? "" : args[0]) {
            case "drops" -> drops(player);
            case "deaths" -> deaths(player, 0);
            default -> {
                return false;
            }
        }
        return true;
    }

    private void check(String what, Object now, Object expected) {
        getLogger()
                .info(now.equals(expected) ? "ok: " + what : "FAILED: " + what + ": " + now + ", expected " + expected);
    }

    private static String text(Component message) {
        return message == null ? "" : PlainTextComponentSerializer.plainText().serialize(message);
    }

    private static List<String> names(List<ItemStack> stacks) {
        return new ArrayList<>(
                stacks.stream().map(s -> s.getType() + " " + s.getAmount()).toList());
    }

    private static List<String> sorted(List<String> names) {
        return names.stream().sorted().toList();
    }

    // ----- Blocks

    private void drops(Player player) {
        Block base = player.getWorld()
                .getBlockAt(
                        player.getLocation().getBlockX() & ~15,
                        200,
                        player.getLocation().getBlockZ() & ~15);
        act = Act.NOTHING;
        List<String> all = fall(player, base);
        check("four stacks drop", all.size(), 4);
        check("the listeners see them", sorted(seen.getFirst()), sorted(all));
        List<String> order = List.copyOf(seen.getFirst());
        int failed = 0;
        for (Native before : Native.values()) {
            for (Act own : Act.values()) {
                for (Native after : Native.values()) {
                    act = own;
                    Drops drops = new Drops();
                    drops.stacks.addAll(order);
                    drops.entities = order.size();
                    drops.apply(before);
                    List<String> first = drops.cancelled ? null : List.copyOf(drops.stacks);
                    drops.apply(own);
                    drops.apply(after);
                    boolean shown = !drops.cancelled && own != Act.CANCEL;
                    List<String> last = shown ? List.copyOf(drops.stacks) : null;
                    List<String> lying =
                            fall(player, base.getRelative(before.ordinal(), own.ordinal(), after.ordinal()));
                    String what = before + ", " + own + ", " + after;
                    if (after != Native.TAKE_FIRST && lying.contains(EXTRA) && !named) {
                        failed++;
                        getLogger().info("FAILED: " + what + ": the added item lost its name");
                    }
                    List<String> expected = drops.cancelled ? List.of() : sorted(drops.stacks);
                    if (first != null && !first.equals(seen.getFirst())
                            || last != null && !last.equals(seen.getLast())
                            || !expected.equals(sorted(lying))) {
                        failed++;
                        getLogger()
                                .info("FAILED: " + what + ": seen " + seen + ", expected " + first + " and " + last
                                        + "; lying " + lying + ", expected " + expected);
                    }
                }
            }
        }
        check("drops of every order", failed, 0);
        act = Act.ADD;
        check("the last handler takes what a listener added", fall(player, base.getRelative(0, 10, 0)), List.of());
        getLogger().info("done: drops");
    }

    /** Breaks a barrel with three stacks as the player; what lies there afterwards. */
    private List<String> fall(Player player, Block block) {
        seen.clear();
        block.setType(Material.BARREL, false);
        var contents = ((Barrel) block.getState()).getInventory();
        contents.setItem(0, new ItemStack(Material.DIRT, 1));
        contents.setItem(1, new ItemStack(Material.OAK_LOG, 2));
        contents.setItem(2, new ItemStack(Material.STONE, 3));
        player.breakBlock(block);
        return pickUp(player, 190);
    }

    /** Whether the diamonds picked up last had the name {@link Act#ADD} gave them. */
    private static boolean named;

    private static List<String> pickUp(Player player, int minY) {
        List<ItemStack> lying = new ArrayList<>();
        named = false;
        for (Item item : player.getWorld().getEntitiesByClass(Item.class)) {
            if (item.getLocation().getY() >= minY) {
                lying.add(item.getItemStack());
                named |= item.getItemStack().getType() == Material.DIAMOND && "own".equals(text(item.customName()));
                item.remove();
            }
        }
        return names(lying);
    }

    private void see(BlockDropItemEvent event) {
        seen.add(names(event.getItems().stream().map(Item::getItemStack).toList()));
    }

    @EventHandler
    public void onDrop(BlockDropItemEvent event) {
        see(event);
        switch (act) {
            case CLEAR -> event.getItems().clear();
            case REMOVE_FIRST -> {
                if (!event.getItems().isEmpty()) event.getItems().removeFirst();
            }
            case CHANGE_FIRST -> {
                if (!event.getItems().isEmpty()) {
                    Item item = event.getItems().getFirst();
                    ItemStack stack = item.getItemStack().clone();
                    stack.setAmount(CHANGED);
                    item.setItemStack(stack);
                }
            }
            case CANCEL -> event.setCancelled(true);
            case ADD -> {
                Item item = event.getBlock()
                        .getWorld()
                        .createEntity(event.getBlock().getLocation(), Item.class);
                item.setItemStack(new ItemStack(Material.DIAMOND, 4));
                item.customName(Component.text("own"));
                event.getItems().add(item);
            }
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void afterDrop(BlockDropItemEvent event) {
        see(event);
    }

    // ----- Deaths: the count of the first stack says who does what

    /** First count, what the second listener sees, what lies there, what the player keeps. */
    private record Death(int first, List<Integer> seen, List<Integer> lying, int kept) {}

    private static final List<Death> DEATHS = List.of(
            // The native plugin takes the first, this one the next, both write back.
            new Death(1, List.of(3), List.of(3), 0),
            // This one keeps the inventory and clears the drops.
            new Death(21, List.of(), List.of(), 26),
            // The native plugin keeps the inventory, this one takes that back: the drops of the event.
            new Death(31, List.of(), List.of(), 0),
            // This one takes the first, the native plugin after it keeps the inventory.
            new Death(41, List.of(), List.of(), 46));

    private void deaths(Player player, int i) {
        if (i == DEATHS.size()) {
            getLogger().info("done: deaths");
            return;
        }
        Death death = DEATHS.get(i);
        pickUp(player, -64);
        player.getInventory().clear();
        player.getInventory().setItem(0, new ItemStack(Material.DIRT, death.first));
        player.getInventory().setItem(1, new ItemStack(Material.OAK_LOG, 2));
        player.getInventory().setItem(2, new ItemStack(Material.STONE, 3));
        seen.clear();
        player.setHealth(0);
        List<String> lying = pickUp(player, -64);
        check("death " + death.first + " as seen last", counts(seen.getLast()), death.seen);
        check("death " + death.first + " on the ground", counts(lying), death.lying);
        Bukkit.getScheduler()
                .runTaskLater(
                        this,
                        () -> {
                            if (player.isDead()) player.spigot().respawn();
                            int kept = 0;
                            for (ItemStack stack : player.getInventory().getContents()) {
                                kept += stack == null ? 0 : stack.getAmount();
                            }
                            check("death " + death.first + " kept", kept, death.kept);
                            deaths(player, i + 1);
                        },
                        20);
    }

    private static List<Integer> counts(List<String> names) {
        return names.stream().map(n -> Integer.parseInt(n.split(" ")[1])).toList();
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        List<Integer> drops = counts(names(event.getDrops()));
        check("death message of the plugin before", text(event.deathMessage()), "native");
        event.deathMessage(Component.text("java"));
        // The native plugin before says who does what by the first count, which it may take.
        ItemStack held = event.getEntity().getInventory().getItem(0);
        int first = held == null ? 0 : held.getAmount();
        switch (first) {
            case 1 -> {
                check("death 1 without the first drop", drops, List.of(2, 3));
                event.getDrops().removeFirst();
            }
            case 21 -> {
                check("death 21 with every drop", drops, List.of(21, 2, 3));
                event.setKeepInventory(true);
                event.getDrops().clear();
            }
            case 31 -> {
                check("death 31 kept", event.getKeepInventory() + " " + drops, "true []");
                event.setKeepInventory(false);
            }
            case 41 -> event.getDrops().removeFirst();
            default -> check("the first stack", first, 1);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void afterDeath(PlayerDeathEvent event) {
        seen.add(names(event.getDrops()));
    }

    // ----- Messages

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        check("join message of the plugin before", text(event.joinMessage()), "native");
        event.joinMessage(null);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        check("leave message of the plugin before", text(event.quitMessage()), "");
        event.quitMessage(Component.text("java"));
    }
}
