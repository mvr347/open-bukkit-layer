// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.ChestedHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pillager;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * Prism reads the inventory of every dying mob that has one. Here a mob's inventory is read when it
 * spawns, dies and is gone, and written while it lives, in its death event and after it is gone. The drops of a mob named "cleared" are cleared.
 */
final class MobInventoryProbe implements Listener {
    private final ProbePlugin plugin;
    private final Map<String, List<String>> seen = new LinkedHashMap<>();

    MobInventoryProbe(ProbePlugin plugin) {
        this.plugin = plugin;
    }

    private void note(Entity mob, String when) {
        String name = mob.getType() + (mob.customName() == null ? "" : " cleared");
        String state;
        try {
            Inventory inventory = ((InventoryHolder) mob).getInventory();
            state = inventory.getSize() + " " + inventory.getType() + " holder " + (inventory.getHolder() != null)
                    + " place " + (inventory.getLocation() != null) + " "
                    + text(Arrays.asList(inventory.getContents()));
        } catch (RuntimeException e) {
            state = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        seen.computeIfAbsent(name, k -> new ArrayList<>()).add(when + " " + state);
    }

    private static String text(List<ItemStack> stacks) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack s = stacks.get(i);
            // the loot of their tables is random
            if (s != null
                    && (s.getType() == Material.CHEST || s.getType().name().matches("GOLD_INGOT|EMERALD|DIAMOND"))) {
                out.append(i)
                        .append('=')
                        .append(s.getType())
                        .append('x')
                        .append(s.getAmount())
                        .append(' ');
            }
        }
        return out.toString().trim();
    }

    private static void put(Entity mob, int slot, Material type) {
        ((InventoryHolder) mob).getInventory().setItem(slot, new ItemStack(type, 2));
    }

    @EventHandler
    public void spawn(CreatureSpawnEvent event) {
        LivingEntity mob = event.getEntity();
        if (!(mob instanceof InventoryHolder)) return;
        note(mob, "spawn");
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            Inventory inventory = ((InventoryHolder) mob).getInventory();
                            if (inventory.getSize() > 1) put(mob, inventory.getSize() - 1, Material.EMERALD);
                            note(mob, "alive");
                        },
                        5);
    }

    @EventHandler
    public void death(EntityDeathEvent event) {
        LivingEntity mob = event.getEntity();
        if (mob instanceof Player || !(mob instanceof InventoryHolder)) return;
        note(mob, "death");
        List<String> drops = new ArrayList<>();
        for (ItemStack s : event.getDrops()) {
            String t = text(List.of(s));
            if (!t.isEmpty()) drops.add(t.substring(2));
        }
        seen.get(mob.getType() + (mob.customName() == null ? "" : " cleared")).add("drops " + drops);
        // piglins and allays lose it again after the event, whatever is written here
        if (mob instanceof AbstractVillager || mob instanceof Pillager) put(mob, 0, Material.DIAMOND);
        if (mob.customName() != null) event.getDrops().clear();
        // a dead horse has lost its chest; Paper still shows what was in it
        if (mob instanceof ChestedHorse) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> note(mob, "dying"), 2);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            note(mob, "gone");
                            put(mob, 0, Material.GOLD_INGOT);
                            note(mob, "written");
                        },
                        40);
    }

    /** What the mobs answered, and the items on the ground. */
    Map<String, Object> result() {
        Map<String, Object> out = new LinkedHashMap<>(seen);
        Map<String, Integer> ground = new java.util.TreeMap<>();
        for (Item item : Bukkit.getWorlds().get(0).getEntitiesByClass(Item.class)) {
            ItemStack s = item.getItemStack();
            String t = text(List.of(s));
            if (!t.isEmpty()) ground.merge(s.getType().toString(), s.getAmount(), Integer::sum);
        }
        out.put("ground", ground);
        return out;
    }
}
