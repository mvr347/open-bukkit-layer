// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;

/**
 * A mob-pickup plugin's placement: its BlockPlaceEvent listener cancels the placement, spawns the
 * mob where the block would go and works with it at once (reads its riders, place, health and
 * name, teleports and names it): one with {@code World.spawnEntity}, one from an entity snapshot
 * ({@code EntitySnapshot.createEntity(Location)}), and one removed again in the same handler. On
 * Paper each is in the world at once.
 */
final class PlacedMobs implements Listener {
    private boolean armed;
    private Location at;
    private final List<String> made = new ArrayList<>();

    /**
     * {@code mobplace} arms the listener for the next placement, {@code mobplaced} logs the
     * report, {@code mobremoved} spawns a mob in world {@code w} and removes it at once (outside an
     * event): on Paper the removed mob keeps answering its place, size, health and fire.
     */
    void command(String name, World w, Logger log) {
        switch (name) {
            case "mobplaced" -> log.info("placed mobs: " + report());
            case "mobremoved" -> {
                LivingEntity pig = (LivingEntity) w.spawnEntity(new Location(w, 4.5, 200, -2.5), EntityType.PIG);
                pig.setFireTicks(40);
                pig.remove();
                Location place = pig.getLocation();
                log.info("removed mob: valid " + pig.isValid() + " height " + pig.getHeight() + " width "
                        + pig.getWidth() + " at " + place.getBlockX() + "," + place.getBlockY() + ","
                        + place.getBlockZ() + " health " + pig.getHealth() + " of " + pig.getMaxHealth() + " fire "
                        + pig.getFireTicks() + " absorption " + pig.getAbsorptionAmount());
            }
            default -> {
                armed = true;
                made.clear();
            }
        }
    }

    @EventHandler
    public void placed(BlockPlaceEvent e) {
        if (!armed) return;
        armed = false;
        e.setCancelled(true);
        at = e.getBlockPlaced().getLocation().add(0.5, 0, 0.5);
        World w = at.getWorld();
        try {
            made.add(use(w.spawnEntity(at, EntityType.PIG), "pig"));
            String snbt = "{id:\"minecraft:sheep\",Health:5.0f,CustomName:\"woolly\"}";
            made.add(use(Bukkit.getEntityFactory().createEntitySnapshot(snbt).createEntity(at), "sheep"));
            Entity cow = w.spawnEntity(at, EntityType.COW);
            cow.remove();
            made.add("cow removed valid " + cow.isValid());
        } catch (RuntimeException ex) {
            made.add("failed " + ex);
        }
    }

    private String use(Entity mob, String name) {
        Location place = mob.getLocation();
        String read = name + " valid " + mob.isValid() + " riders "
                + mob.getPassengers().size() + " vehicle "
                + mob.getVehicle() + " at " + place.getBlockX() + "," + place.getBlockY() + "," + place.getBlockZ()
                + " health " + ((LivingEntity) mob).getHealth() + " name " + mob.getCustomName();
        boolean moved = mob.teleport(at.clone().add(0, 0, 1));
        mob.setCustomName(name + " placed");
        Location now = mob.getLocation();
        return read + " teleported " + moved + " to z " + now.getBlockZ() + " named " + mob.getCustomName();
    }

    /**
     * What the handler did, and the mobs near the place a tick later by type and name (not by
     * place: on Paper a snapshot's mob teleported in the handler is back where it spawned a tick
     * later, which this does not check).
     */
    String report() {
        if (at == null) return made + " not placed";
        Map<String, Integer> near = new TreeMap<>();
        for (Entity e : at.getWorld().getNearbyEntities(at, 3, 3, 3)) {
            if (e instanceof LivingEntity && !(e instanceof org.bukkit.entity.Player)) {
                near.merge(e.getType() + " " + e.getCustomName(), 1, Integer::sum);
            }
        }
        return made + " near " + near;
    }
}
