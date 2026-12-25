// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;

/**
 * Knokko's CustomItems: on a mob's spawn it schedules reads of its equipment every few ticks
 * (4 to 28) through the entity its spawn event holds, also once the mob is gone. Paper answers
 * them from the entity object it keeps (its last equipment), its writes stay there. Here every 10
 * ticks up to 70: a killed mob leaves its world 20 ticks after its death. The stacks read are copies:
 * their changes stay out of the slots, in the world and after.
 */
final class GoneEquipmentProbe implements Listener {
    private final ProbePlugin plugin;
    private final TreeSet<String> answers = new TreeSet<>();
    private final TreeSet<String> threw = new TreeSet<>();
    private Boolean same;
    private Boolean validAtEnd;
    private String written;

    GoneEquipmentProbe(ProbePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void spawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Zombie)) return;
        for (int i = 1; i <= 7; i++) {
            boolean last = i == 7;
            Bukkit.getScheduler().runTaskLater(plugin, () -> read(event, last), i * 10L);
        }
    }

    private void read(CreatureSpawnEvent event, boolean last) {
        LivingEntity mob = event.getEntity();
        try {
            if (same == null) same = Bukkit.getEntity(mob.getUniqueId()) == mob;
            EntityEquipment gear = mob.getEquipment();
            // the getters give copies: this stays out of the slots
            gear.getItemInMainHand().setAmount(5);
            gear.getArmorContents()[3].setAmount(5);
            answers.add(gear.getItemInMainHand().getType() + " x"
                    + gear.getItemInMainHand().getAmount() + "/"
                    + gear.getHelmet().getType() + " x" + gear.getHelmet().getAmount());
            if (last) {
                validAtEnd = mob.isValid();
                gear.setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
                written = gear.getItemInMainHand().getType().toString();
            }
        } catch (RuntimeException e) {
            threw.add(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    Map<String, Object> result() {
        Map<String, Object> out = new TreeMap<>();
        out.put("answers", answers);
        out.put("threw", threw);
        out.put("same", same);
        out.put("validAtEnd", validAtEnd);
        out.put("written", written);
        return out;
    }
}
