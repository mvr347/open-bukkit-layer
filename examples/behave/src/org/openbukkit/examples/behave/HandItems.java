// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@code hand <event> <how>[@<place>] <material>}: the next handler of the event takes every stack of
 * the material out of a place while the game uses or moves one of them. {@code take} keeps the stacks
 * in the plugin's memory, {@code chest} puts them into a chest, {@code swap} keeps them and leaves a
 * stick, {@code later} keeps them and clears the slot by its object's amount, {@code move} gives them
 * to the player and {@code send} to the other player. The places, several joined by "+": the
 * player's inventory ({@code inv}, also without one), its {@code cursor}, the container {@code block}
 * at 1/200/1, the {@code top} of its menu, the {@code other} player's inventory, the container
 * {@code far} away at 1/200/1 in the nether, and {@code current} and {@code held} for the clicked
 * stack and the one on the cursor as the click event has them. {@code hand open} opens the container
 * far away, {@code hand <event> less <material>} leaves three in every slot, {@code hand count <material> <name>} says where the items are, {@code hand clear} forgets them.
 */
final class HandItems {
    private static final Location CHEST = new Location(null, -3, Fixture.Y, -3);
    private static final List<ItemStack> KEPT = new ArrayList<>();
    private static Listener active;

    /** A slot of one of the places. */
    private record Slot(ItemStack stack, Consumer<ItemStack> write) {}

    private HandItems() {}

    static Object run(List<Class<? extends Event>> events, String[] a, Player player, World world, Fixture fixture) {
        switch (a[0]) {
            case "clear" -> {
                listen(null);
                KEPT.clear();
                world.getBlockAt(CHEST).setType(Material.AIR);
                nearby(world, Item.class).forEach(Item::remove);
                nearby(world, AbstractArrow.class).forEach(AbstractArrow::remove);
                player.getInventory().clear();
                return "done";
            }
            case "open" -> {
                player.openInventory(container(fixture.nether()));
                return "done";
            }
            case "count" -> {
                Object left = count(Material.valueOf(a[1]), player, world, fixture);
                player.sendMessage("hand " + left);
                return Map.of("call", "hand " + a[2], "r", left);
            }
            default -> {
                on(events, a, player, fixture);
                return "done";
            }
        }
    }

    private static void listen(Listener next) {
        if (active != null) {
            HandlerList.unregisterAll(active);
        }
        active = next;
    }

    private static void on(List<Class<? extends Event>> events, String[] a, Player player, Fixture fixture) {
        String name = a[0];
        String how = a[1];
        Material material = Material.valueOf(a[2]);
        for (Class<? extends Event> type : events) {
            if (type.getSimpleName().equals(name)) {
                Listener listener = new Listener() {};
                listen(listener);
                if (how.startsWith("chest")) {
                    fixture.world().getBlockAt(CHEST).setType(Material.CHEST);
                }
                Bukkit.getPluginManager()
                        .registerEvent(
                                type,
                                listener,
                                EventPriority.NORMAL,
                                (l, event) -> {
                                    if (active == listener
                                            && event.getEventName().equals(name)) {
                                        listen(null);
                                        take(how, material, player, fixture, event);
                                    }
                                },
                                JavaPlugin.getPlugin(BehavePlugin.class));
                return;
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static Inventory container(World world) {
        return world.getBlockAt(1, Fixture.Y, 1).getState(false) instanceof InventoryHolder h ? h.getInventory() : null;
    }

    private static List<Slot> slots(String place, Player player, Fixture fixture, Event event) {
        return switch (place) {
            case "cursor" -> List.of(new Slot(player.getItemOnCursor(), player::setItemOnCursor));
            case "current" -> {
                InventoryClickEvent click = (InventoryClickEvent) event;
                yield List.of(new Slot(click.getCurrentItem(), click::setCurrentItem));
            }
            case "held" -> {
                InventoryClickEvent click = (InventoryClickEvent) event;
                yield List.of(new Slot(click.getCursor(), click.getView()::setCursor));
            }
            case "block" -> slots(container(fixture.world()));
            case "far" -> slots(container(fixture.nether()));
            case "top" -> slots(player.getOpenInventory().getTopInventory());
            case "other" -> slots(Bukkit.getPlayerExact(Fixture.B).getInventory());
            default -> slots(player.getInventory());
        };
    }

    private static List<Slot> slots(Inventory inventory) {
        return IntStream.range(0, inventory.getSize())
                .mapToObj(slot -> new Slot(inventory.getItem(slot), stack -> inventory.setItem(slot, stack)))
                .toList();
    }

    private static void take(String how, Material material, Player player, Fixture fixture, Event event) {
        String[] parts = how.split("@");
        int taken = 0;
        for (String place : (parts.length > 1 ? parts[1] : "inv").split("\\+")) {
            for (Slot slot : slots(place, player, fixture, event)) {
                ItemStack stack = slot.stack();
                if (stack == null || stack.getType() != material) {
                    continue;
                }
                if (parts[0].equals("less")) {
                    stack.setAmount(3);
                    continue;
                }
                taken += stack.getAmount();
                ItemStack copy = stack.clone();
                Inventory into = switch (parts[0]) {
                    case "chest" ->
                        ((InventoryHolder) fixture.world().getBlockAt(CHEST).getState()).getInventory();
                    case "move" -> player.getInventory();
                    case "send" -> Bukkit.getPlayerExact(Fixture.B).getInventory();
                    default -> null;
                };
                if (into == null) {
                    KEPT.add(copy);
                }
                if (parts[0].equals("later")) {
                    stack.setAmount(0);
                } else {
                    slot.write().accept(parts[0].equals("swap") ? new ItemStack(Material.STICK) : null);
                }
                if (into != null) {
                    into.addItem(copy);
                }
            }
        }
        player.sendMessage("hand took " + taken);
    }

    private static <T extends Entity> List<T> nearby(World world, Class<T> type) {
        return List.copyOf(world.getNearbyEntitiesByType(type, new Location(world, 0.5, Fixture.Y, 0.5), 100));
    }

    private static int sum(Material material, Stream<ItemStack> stacks) {
        return stacks.filter(s -> s != null && s.getType() == material)
                .mapToInt(ItemStack::getAmount)
                .sum();
    }

    private static int inside(Material material, Inventory inventory) {
        return inventory == null ? 0 : sum(material, Stream.of(inventory.getContents()));
    }

    private static String count(Material material, Player player, World world, Fixture fixture) {
        // Who holds what lies there or flies is timing: one number.
        int kept = sum(material, KEPT.stream());
        int held = inside(material, player.getInventory()) + sum(material, Stream.of(player.getItemOnCursor()));
        Inventory top = player.getOpenInventory().getTopInventory();
        // The menu's own slots, not those of a block or a player counted below.
        if (!(top instanceof PlayerInventory)
                && (top.getLocation() == null
                        || !(top.getLocation().getBlock().getState(false) instanceof InventoryHolder))) {
            held += inside(material, top);
        }
        int lying = 0;
        for (World w : List.of(world, fixture.nether())) {
            lying += sum(material, nearby(w, Item.class).stream().map(Item::getItemStack));
        }
        int shot = sum(
                material,
                nearby(world, AbstractArrow.class).stream()
                        .filter(arrow -> arrow.getPickupStatus() == AbstractArrow.PickupStatus.ALLOWED)
                        .map(AbstractArrow::getItemStack));
        int worn = sum(
                material,
                nearby(world, ArmorStand.class).stream()
                        .flatMap(stand -> Stream.of(stand.getEquipment().getArmorContents())));
        int stored = 0;
        for (Block block : List.of(
                world.getBlockAt(CHEST),
                world.getBlockAt(1, Fixture.Y, 1),
                world.getBlockAt(1, Fixture.Y + 1, 1),
                world.getBlockAt(1, Fixture.Y - 1, 1),
                fixture.nether().getBlockAt(1, Fixture.Y, 1))) {
            stored += block.getState(false) instanceof InventoryHolder holder
                    ? inside(material, holder.getInventory())
                    : 0;
        }
        Player other = Bukkit.getPlayerExact(Fixture.B);
        int others = other == null ? 0 : inside(material, other.getInventory());
        int sticks = inside(Material.STICK, player.getInventory());
        int all = kept + held + lying + shot + worn + stored + others;
        return "all " + all + ": kept " + kept + " held " + held + " lying " + lying + " shot " + shot + " worn " + worn
                + " stored " + stored + " other " + others + " sticks " + sticks;
    }
}
