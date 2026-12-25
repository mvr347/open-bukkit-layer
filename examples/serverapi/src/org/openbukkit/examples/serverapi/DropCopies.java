// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.util.Vector;

/**
 * A one-block plugin's drop toss: an ItemSpawnEvent listener cancels a block's drop and spawns a
 * copy 0.8 higher ({@code Entity.copy(Location)}) that flies up. With {@code cancelCopy} the
 * listener also cancels the copy's own spawn event (the copy then stays out of the world).
 */
final class DropCopies implements Listener {
    private boolean armed;
    private boolean cancelCopy;
    private int depth;
    private final List<Entity> copies = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();

    void arm(boolean cancelCopy) {
        armed = true;
        this.cancelCopy = cancelCopy;
        copies.clear();
        failures.clear();
    }

    @EventHandler
    public void spawn(ItemSpawnEvent e) {
        Item drop = e.getEntity();
        if (drop.getItemStack().getType() != Material.OAK_LOG) return;
        // The copy's own spawn event: inside copy() on Paper, after the event on Soulshale
        if (depth > 0 || copies.stream().anyMatch(c -> c.getUniqueId().equals(drop.getUniqueId()))) {
            if (cancelCopy) e.setCancelled(true);
            return;
        }
        if (!armed) return;
        armed = false;
        Location to = drop.getLocation().add(0, 0.8, 0);
        e.setCancelled(true);
        depth++;
        try {
            Entity copy = drop.copy(to);
            copy.setVelocity(new Vector(0, 0.1, 0));
            copies.add(copy);
        } catch (RuntimeException ex) {
            failures.add("failed " + ex);
        } finally {
            depth--;
        }
    }

    /** The copies made (a tick later) and the logs lying around the drop. */
    String report(World w, Location at) {
        List<String> made = new ArrayList<>(failures);
        for (Entity copy : copies) {
            var stack = ((Item) copy).getItemStack();
            made.add(copy.getType() + " valid " + copy.isValid() + " " + stack.getType() + " x" + stack.getAmount());
        }
        List<String> logs = w.getNearbyEntities(at, 4, 4, 4).stream()
                .filter(Item.class::isInstance)
                .map(e -> ((Item) e).getItemStack())
                .filter(i -> i.getType() == Material.OAK_LOG)
                .map(i -> i.getType() + " x" + i.getAmount())
                .toList();
        return made + " lying " + logs;
    }
}
