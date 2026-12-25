// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * What plugins do with a death, several joined by "+": {@code death amounts} changes the stacks of the
 * drops themselves, {@code death again} takes all drops and gives them back at a later priority,
 * {@code death keep} moves the player's stone to the kept items and adds a note, {@code death clear}
 * takes all drops, {@code death inventory} writes the inventory and equipment of the dying mob,
 * {@code death cancel} cancels at a late priority. {@code death count} tells the items in the world and
 * on the player ({@code total}: without their slots), {@code death look} the player or the mob with a
 * tag, {@code death health|damage|kill <tag>} kills it.
 */
final class DeathItems implements Listener {
    private static DeathItems active;

    private final Set<String> how;
    private List<ItemStack> taken = List.of();

    private DeathItems(String how) {
        this.how = Set.of(how.split("\\+"));
    }

    static List<String> run(String[] a, Player player, World world, Fixture fixture) {
        String how = a[0];
        LivingEntity mob = a.length > 1 ? (LivingEntity) fixture.tagged(a[1], LivingEntity.class) : player;
        List<String> lines = switch (how) {
            case "count", "total" -> count(player, world, how.equals("count"));
            case "look" -> look(mob);
            default -> null;
        };
        if (lines != null) {
            lines.forEach(player::sendMessage);
            return lines;
        }
        if (a.length > 1) {
            if (mob != null) {
                switch (how) {
                    case "health" -> mob.setHealth(0);
                    case "damage" -> mob.damage(1000);
                    default -> mob.kill();
                }
            }
            return List.of("done");
        }
        if (active != null) {
            HandlerList.unregisterAll(active);
            active = null;
        }
        if (!how.equals("off")) {
            active = new DeathItems(how);
            Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
        }
        return List.of("done");
    }

    private static List<String> count(Player player, World world, boolean slots) {
        Map<Material, Integer> total = new TreeMap<>();
        for (Item item : world.getNearbyEntitiesByType(Item.class, new Location(world, 0.5, Fixture.Y, 0.5), 60)) {
            total.merge(item.getItemStack().getType(), item.getItemStack().getAmount(), Integer::sum);
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack != null && !stack.isEmpty()) {
                total.merge(stack.getType(), stack.getAmount(), Integer::sum);
                if (slots) {
                    out.add("slot " + i + " " + stack.getType() + "x" + stack.getAmount());
                }
            }
        }
        int orbs = 0;
        for (ExperienceOrb orb :
                world.getNearbyEntitiesByType(ExperienceOrb.class, new Location(world, 0.5, Fixture.Y, 0.5), 60)) {
            orbs += orb.getExperience() * orb.getCount();
        }
        out.add("orbs " + orbs);
        out.add("total " + total);
        out.add("level " + player.getLevel());
        return out;
    }

    /** What an entity is and has after its death or the cancelled one. */
    private static List<String> look(LivingEntity mob) {
        if (mob == null) {
            return List.of("gone");
        }
        List<String> out = new ArrayList<>();
        out.add(mob.getType() + " health " + mob.getHealth() + " dead " + mob.isDead() + " valid " + mob.isValid()
                + " passengers "
                + mob.getPassengers().stream().map(Entity::getType).toList());
        if (mob.getEquipment() != null) {
            out.add("equipment " + items(mob.getEquipment().getArmorContents()) + " "
                    + items(
                            mob.getEquipment().getItemInMainHand(),
                            mob.getEquipment().getItemInOffHand()));
        }
        if (mob instanceof InventoryHolder holder) {
            out.add("inventory " + items(holder.getInventory().getContents()));
        }
        if (mob instanceof Player player) {
            out.add("level " + player.getLevel() + " exp " + Math.round(player.getExp() * 1000) + " total "
                    + player.getTotalExperience() + " deaths " + player.getStatistic(Statistic.DEATHS) + " since "
                    + (player.getStatistic(Statistic.TIME_SINCE_DEATH) > 100) + " died "
                    + (player.getLastDeathLocation() != null));
        }
        return out;
    }

    private static String items(ItemStack... stacks) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < stacks.length; i++) {
            if (stacks[i] != null && !stacks[i].isEmpty()) {
                out.add(i + "=" + stacks[i].getType() + "x" + stacks[i].getAmount());
            }
        }
        return out.toString();
    }

    /** Writes to what the dying mob carries, and what the event and the mob say after each. */
    private static void writeInventory(EntityDeathEvent e) {
        List<String> seen = new ArrayList<>();
        if (e.getEntity() instanceof InventoryHolder holder) {
            Inventory inventory = holder.getInventory();
            seen.add("carried " + items(inventory.getContents()));
            inventory.addItem(new ItemStack(Material.DIRT, 2));
            seen.add("added " + items(inventory.getContents()));
            inventory.setItem(0, new ItemStack(Material.COBBLESTONE, 3));
            seen.add("set " + items(inventory.getContents()));
        }
        e.getEntity().getEquipment().setItemInOffHand(new ItemStack(Material.BREAD));
        seen.add("hand " + e.getEntity().getEquipment().getItemInOffHand().getType());
        seen.add("drops " + items(e.getDrops().toArray(ItemStack[]::new)));
        Bukkit.getOnlinePlayers().forEach(p -> seen.forEach(p::sendMessage));
    }

    @EventHandler(priority = EventPriority.LOW)
    void first(EntityDeathEvent e) {
        how.forEach(what -> first(what, e));
    }

    private void first(String what, EntityDeathEvent e) {
        List<ItemStack> drops = e.getDrops();
        switch (what) {
            case "clear" -> drops.clear();
            case "inventory" -> writeInventory(e);
            case "amounts" -> {
                for (ItemStack stack : drops) {
                    stack.setAmount(stack.getType() == Material.DIRT ? 0 : 7);
                }
            }
            case "again" -> {
                taken = List.copyOf(drops);
                drops.clear();
            }
            case "keep" -> {
                if (e instanceof PlayerDeathEvent death) {
                    drops.stream()
                            .filter(stack -> stack.getType() == Material.STONE)
                            .forEach(death.getItemsToKeep()::add);
                    drops.removeIf(stack -> stack.getType() == Material.STONE);
                    death.getItemsToKeep().add(new ItemStack(Material.PAPER, 2));
                }
            }
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    void second(EntityDeathEvent e) {
        if (how.contains("again")) {
            e.getDrops().addAll(taken);
        }
        if (how.contains("cancel")) {
            e.setCancelled(true);
        }
    }
}
