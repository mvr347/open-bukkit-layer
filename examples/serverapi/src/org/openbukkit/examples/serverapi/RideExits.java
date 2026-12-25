// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.Powerable;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Bat;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.boat.OakBoat;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.ItemStack;

/**
 * What a seat plugin sees when a passenger leaves: {@code ride <case> [exit|dismount|teleport]} sets
 * a vehicle with passengers up, makes one of them go and cancels the named event; {@code rides}
 * tells the events in order (repeated ones once), with the block below, and who still rides.
 */
final class RideExits implements Listener {
    private static final int X = 4;
    private static final int Z = 2;
    private final List<String> seen = new ArrayList<>();
    private final List<Entity> stack = new ArrayList<>();
    private boolean armed;
    private String cancel = "";

    /** The events so far, then what is left of the vehicle stack. */
    String report(World w) {
        armed = false;
        List<String> left = new ArrayList<>();
        for (Entity e : w.getNearbyEntities(new Location(w, 2, 201, 0), 12, 8, 12, RideExits::named)) {
            Entity on = e.getVehicle();
            left.add(name(e) + (on == null ? "" : "<" + name(on)));
        }
        left.sort(null);
        return seen + " left " + left;
    }

    void run(World w, String what, String cancelled) {
        for (Entity e : w.getEntities()) {
            if (named(e) && !(e instanceof Player)) e.remove();
        }
        w.getBlockAt(X, 200, Z).setType(Material.AIR);
        stack.clear();
        seen.clear();
        cancel = cancelled;
        Location at = new Location(w, X + 0.5, 200, Z + 0.5);
        Player rider = Bukkit.getPlayerExact("pt00001");
        switch (what) {
            case "remove", "death", "eject", "vehicle" -> {
                Entity boat = add(at, OakBoat.class);
                Entity pig = on(add(at, Pig.class), boat);
                Entity chicken = on(add(at, Chicken.class), pig);
                armed = true;
                switch (what) {
                    case "remove" -> pig.remove();
                    case "death" -> ((LivingEntity) pig).setHealth(0);
                    case "eject" -> seen.add("ejected " + boat.eject());
                    default -> boat.remove();
                }
                if (!what.equals("death")) seen.add("valid " + pig.isValid() + " " + chicken.isValid());
            }
            case "broken" -> {
                Entity boat = add(at, OakBoat.class);
                on(add(at, Pig.class), boat);
                on(add(at, Chicken.class), boat);
                armed = true;
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "damage " + boat.getUniqueId() + " 100");
            }
            case "stand" -> {
                Entity stand = add(at, ArmorStand.class);
                on(add(at, Chicken.class), stand);
                armed = true;
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "kill " + stand.getUniqueId());
            }
            case "rail" -> {
                w.getBlockAt(X, 200, Z).setType(Material.ACTIVATOR_RAIL, false);
                Powerable rail = (Powerable) w.getBlockAt(X, 200, Z).getBlockData();
                rail.setPowered(true);
                w.getBlockAt(X, 200, Z).setBlockData(rail, false);
                Entity cart = add(at, RideableMinecart.class);
                on(add(at, Pig.class), cart);
                armed = true;
            }
            case "item" -> {
                Entity stand = add(at, ArmorStand.class);
                Item item = w.dropItem(at, new ItemStack(Material.STONE));
                item.setTicksLived(5990);
                on(tag(item), stand);
                armed = true;
            }
            case "tnt" -> {
                Entity stand = add(at.clone().add(0, 3, 0), ArmorStand.class);
                stand.setGravity(false);
                stand.setInvulnerable(true);
                TNTPrimed tnt = w.spawn(at, TNTPrimed.class, t -> {
                    t.setFuseTicks(10);
                    t.setYield(0);
                });
                on(tag(tnt), stand);
                armed = true;
            }
            default -> {
                // The player on a boat with a pig, a bat on its head: then it leaves by a command.
                Entity boat = add(at, OakBoat.class);
                rider.leaveVehicle();
                rider.teleport(at);
                on(rider, boat);
                on(add(at, Pig.class), boat);
                if (what.equals("hat")) {
                    on(add(at, Bat.class), rider);
                }
                armed = true;
            }
        }
    }

    private Entity add(Location at, Class<? extends Entity> type) {
        Entity e = at.getWorld().spawn(at, type, s -> {
            if (s instanceof LivingEntity l) l.setAI(false);
        });
        return tag(e);
    }

    private Entity tag(Entity e) {
        e.addScoreboardTag("rides");
        stack.add(e);
        return e;
    }

    private static Entity on(Entity passenger, Entity vehicle) {
        if (!vehicle.addPassenger(passenger)) {
            throw new IllegalStateException(passenger + " did not mount " + vehicle);
        }
        return passenger;
    }

    private static boolean named(Entity e) {
        return e.getScoreboardTags().contains("rides") || e.getName().equals("pt00001");
    }

    private static String name(Entity e) {
        return e instanceof Player ? "player" : e.getType().name().toLowerCase(Locale.ROOT);
    }

    private static String at(Location l) {
        return String.format(Locale.ROOT, "%.2f,%.2f,%.2f", l.getX(), l.getY(), l.getZ());
    }

    /** Notes an event once: what a cancelled exit repeats every tick is timing. */
    private void note(Entity who, String text) {
        if (!armed || !named(who) && !stack.contains(who)) return;
        String line = text + " over "
                + who.getWorld()
                        .getBlockAt(who.getLocation().getBlockX(), 199, Z)
                        .getType();
        if (who instanceof Player p) line += p.isOnline() ? " online" : " offline";
        if (seen.stream().filter(line::equals).count() < (text.startsWith("heard") ? 1 : 3)) seen.add(line);
    }

    private void cancel(String name, Entity who, Cancellable event) {
        if (armed && named(who) && cancel.equals(name)) event.setCancelled(true);
    }

    @EventHandler
    public void exit(VehicleExitEvent e) {
        note(e.getExited(), "exit " + name(e.getExited()) + "<" + name(e.getVehicle()));
        cancel("exit", e.getExited(), e);
    }

    @EventHandler
    public void dismount(EntityDismountEvent e) {
        note(e.getEntity(), "dismount " + name(e.getEntity()) + "<" + name(e.getDismounted()));
        cancel("dismount", e.getEntity(), e);
    }

    @EventHandler
    public void teleport(PlayerTeleportEvent e) {
        note(e.getPlayer(), "teleport " + e.getCause() + " " + at(e.getFrom()) + " to " + at(e.getTo()));
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.DISMOUNT) cancel("teleport", e.getPlayer(), e);
    }

    @EventHandler
    public void remove(EntityRemoveEvent e) {
        note(e.getEntity(), "remove " + name(e.getEntity()) + " " + e.getCause());
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        note(
                e.getPlayer(),
                "quit on "
                        + (e.getPlayer().getVehicle() == null
                                ? null
                                : name(e.getPlayer().getVehicle())) + " with "
                        + e.getPlayer().getPassengers().size());
    }

    @EventHandler
    public void changed(PlayerChangedWorldEvent e) {
        note(e.getPlayer(), "changed world");
    }

    private static final Set<GameEvent> HEARD = Set.of(GameEvent.ENTITY_DISMOUNT);

    @EventHandler
    public void heard(GenericGameEvent e) {
        if (HEARD.contains(e.getEvent()) && e.getEntity() != null) {
            note(e.getEntity(), "heard " + name(e.getEntity()) + " at " + at(e.getLocation()));
        }
    }
}
