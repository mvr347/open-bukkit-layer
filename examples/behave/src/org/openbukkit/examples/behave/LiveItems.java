// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The items entities hold: {@code live item} changes a dropped item through {@code getItemStack},
 * also after the entity got another stack or is gone, {@code live async} from another thread,
 * {@code live merge} while two items merge and {@code live pickup <what>} while a player with room
 * for three picks up ten; {@code live count} tells how many diamonds there are then. {@code live
 * parts} asks an arrow for its weapon and an armor stand for its body item, {@code live use} lets a
 * zombie eat and {@code live used} tells what is left.
 */
final class LiveItems implements Listener {
    private static final List<String> TOLD = new ArrayList<>();
    private static LiveItems active;
    private static Zombie eater;
    private final String what;

    private LiveItems(String what) {
        this.what = what;
    }

    /** The answer, which the player gets as chat too: that is compared. */
    static Object run(String[] a, Player player, World world) {
        TOLD.clear();
        switch (a[0]) {
            case "item" -> item(world);
            case "async" -> async(world);
            case "merge" -> {
                listen("merge");
                drop(world, 5);
                drop(world, 3);
            }
            case "pickup" -> {
                player.getInventory().clear();
                for (int i = 0; i < 36; i++) player.getInventory().setItem(i, new ItemStack(Material.STONE, 64));
                player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 61));
                listen(a[1]);
                world.dropItem(player.getLocation(), new ItemStack(Material.DIAMOND, 10))
                        .setPickupDelay(0);
            }
            case "parts" -> parts(world);
            case "use" -> use(world);
            case "hand" -> {
                use(world);
                TOLD.clear();
                eater.clearActiveItem();
                TOLD.add("hand after the use " + eater.getActiveItemHand());
                eater.remove();
            }
            case "used" -> {
                TOLD.add("used " + eater.getEquipment().getItemInOffHand() + " " + using());
                eater.remove();
            }
            default -> {
                if (active != null) HandlerList.unregisterAll(active);
                active = null;
                int held = 0;
                for (ItemStack stack : player.getInventory().getContents()) {
                    if (stack != null && stack.getType() == Material.DIAMOND) held += stack.getAmount();
                }
                TOLD.add("held " + held + " " + player.getInventory().getItem(0) + ", lying " + lying(world));
                world.getEntitiesByClass(Item.class).forEach(Item::remove);
                player.getInventory().clear();
            }
        }
        List<String> out = List.copyOf(TOLD);
        out.forEach(player::sendMessage);
        return out;
    }

    private static String lying(World world) {
        List<String> out = new ArrayList<>();
        for (Item item : world.getEntitiesByClass(Item.class))
            out.add(item.getItemStack().toString());
        return out.toString();
    }

    private static Item drop(World world, int amount) {
        Item item = world.dropItem(new Location(world, 4.5, Fixture.Y, 4.5), new ItemStack(Material.DIAMOND, amount));
        item.setVelocity(item.getVelocity().zero());
        item.setPickupDelay(1000);
        return item;
    }

    private static void listen(String what) {
        active = new LiveItems(what);
        Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
    }

    private static String refused(Runnable call) {
        try {
            call.run();
            return "taken";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static void item(World world) {
        Item item = drop(world, 10);
        ItemStack live = item.getItemStack();
        live.setAmount(4);
        TOLD.add("amount " + item.getItemStack());
        live.addUnsafeEnchantment(Enchantment.LURE, 2);
        TOLD.add("enchanted " + item.getItemStack());
        live.setAmount(0);
        TOLD.add("emptied " + item.getItemStack().isEmpty() + " " + item.isValid());
        live.setAmount(6);
        TOLD.add("again " + item.getItemStack());
        ItemStack copy = item.getItemStack().clone();
        copy.setAmount(64);
        TOLD.add("a copy " + item.getItemStack());
        item.setItemStack(new ItemStack(Material.DIAMOND, 2));
        live.setAmount(50);
        TOLD.add("another stack " + item.getItemStack());
        Item gone = drop(world, 7);
        ItemStack last = gone.getItemStack();
        gone.remove();
        last.setAmount(20);
        TOLD.add("gone " + last.getAmount() + " " + gone.isValid() + ", lying " + lying(world));
    }

    private static void async(World world) {
        ItemStack live = drop(world, 10).getItemStack();
        Bukkit.getScheduler().runTaskAsynchronously(JavaPlugin.getPlugin(BehavePlugin.class), () -> {
            live.setAmount(8);
            live.setAmount(live.getAmount() - 1);
        });
    }

    @EventHandler
    public void onMerge(ItemMergeEvent event) {
        if (!what.equals("merge")) return;
        int target = event.getTarget().getItemStack().getAmount();
        event.getTarget().getItemStack().setAmount(target - 1);
    }

    @EventHandler
    public void onAttempt(PlayerAttemptPickupItemEvent event) {
        ItemStack live = event.getItem().getItemStack();
        if (what.startsWith("attempt")) live.setAmount(2);
        event.getPlayer().sendMessage("attempt " + event.getItem().getItemStack() + " " + event.getRemaining());
        if (what.equals("attempt-cancel")) {
            event.setCancelled(true);
            HandlerList.unregisterAll(this);
            event.getItem().setPickupDelay(1000);
        }
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        ItemStack live = event.getItem().getItemStack();
        switch (what) {
            case "amount" -> live.setAmount(1);
            case "zero" -> live.setAmount(0);
            case "enchant" -> live.addUnsafeEnchantment(Enchantment.LURE, 1);
            case "replace" -> event.getItem().setItemStack(new ItemStack(Material.DIAMOND, 2));
            case "cancel" -> {
                live.setAmount(1);
                event.setCancelled(true);
            }
            default -> {}
        }
        event.getEntity().sendMessage("pickup " + event.getItem().getItemStack() + " " + event.getRemaining());
        HandlerList.unregisterAll(this);
        event.getItem().setPickupDelay(1000);
    }

    private static void parts(World world) {
        Location at = new Location(world, 4.5, Fixture.Y + 1, 4.5);
        Arrow arrow = world.spawn(at, Arrow.class);
        TOLD.add("weapon " + arrow.getWeapon() + " " + refused(() -> arrow.setWeapon(null)));
        arrow.setWeapon(new ItemStack(Material.BOW));
        TOLD.add("weapon " + arrow.getWeapon());
        arrow.remove();
        ArmorStand stand = world.spawn(at, ArmorStand.class);
        TOLD.add("body " + refused(() -> stand.getItem(EquipmentSlot.BODY)));
        TOLD.add("set body " + refused(() -> stand.setItem(EquipmentSlot.BODY, new ItemStack(Material.STONE))));
        TOLD.add("no slot " + refused(() -> stand.getItem(null)) + ", head " + stand.getItem(EquipmentSlot.HEAD));
        stand.remove();
    }

    private static String using() {
        String hand = eater.hasActiveItem() ? " " + eater.getActiveItemHand() : "";
        return eater.hasActiveItem() + hand + " " + eater.getActiveItemRemainingTime();
    }

    private static void use(World world) {
        eater = world.spawn(new Location(world, 4.5, Fixture.Y, 4.5), Zombie.class, z -> z.setAI(false));
        eater.getEquipment().clear();
        eater.getEquipment().setItemInOffHand(new ItemStack(Material.APPLE, 3));
        eater.startUsingItem(EquipmentSlot.HAND);
        TOLD.add("empty hand " + using());
        TOLD.add("no hand " + refused(() -> eater.startUsingItem(null)));
        TOLD.add("head " + refused(() -> eater.startUsingItem(EquipmentSlot.HEAD)));
        eater.startUsingItem(EquipmentSlot.OFF_HAND);
        TOLD.add("off hand " + using() + " " + eater.getActiveItem());
        eater.clearActiveItem();
        TOLD.add("cleared " + using());
        eater.startUsingItem(EquipmentSlot.OFF_HAND);
    }
}
