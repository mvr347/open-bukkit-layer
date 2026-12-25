// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * What a listener does with the entity its event is about to add: {@code spawncopy <event> <type>
 * <act,act,...>} acts in the next such event, {@code spawncopy toss <y>} moves every item that
 * spawns in the blocks at y up as a one-block plugin does (cancels it and spawns a copy 0.8
 * higher), {@code spawncopy count} says what the acts answered and what there is of the type since.
 */
final class SpawnCopies implements Listener {
    private static SpawnCopies active;

    private final String event;
    private final EntityType type;
    private final String[] acts;
    private final Set<UUID> before = new HashSet<>();
    private final List<String> said = new ArrayList<>();
    private final List<Entity> copies = new ArrayList<>();
    private boolean acted;
    private boolean acting;
    private boolean cancelCopy;

    private SpawnCopies(String event, EntityType type, String[] acts, World world) {
        this.event = event;
        this.type = type;
        this.acts = acts;
        world.getEntities().forEach(e -> before.add(e.getUniqueId()));
    }

    static List<String> run(String[] a, Player player, World world) {
        if (a[0].equals("drop")) {
            drop(world, Integer.parseInt(a[1]));
            return List.of("done");
        }
        SpawnCopies last = active;
        if (last != null) {
            HandlerList.unregisterAll(last);
        }
        active = null;
        if (a[0].equals("count")) {
            // The bot's chat is compared
            List<String> lines = last.count(world);
            lines.forEach(player::sendMessage);
            return lines;
        }
        boolean toss = a[0].equals("toss");
        active = new SpawnCopies(
                a[0], toss ? EntityType.ITEM : EntityType.valueOf(a[1]), toss ? a : a[2].split(","), world);
        Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
        return List.of("done");
    }

    /** Stacks and orbs merge: how many items or how much experience there is. */
    private static int amount(Entity e) {
        return e instanceof Item item
                ? item.getItemStack().getAmount()
                : e instanceof ExperienceOrb orb ? orb.getExperience() * orb.getCount() : 1;
    }

    private List<String> count(World world) {
        List<String> out = new ArrayList<>(said);
        if (type != EntityType.EXPERIENCE_ORB && type != EntityType.ITEM) {
            // (stacks and orbs merge: which of two is left is random)
            copies.forEach(c -> out.add("copy valid " + c.isValid()));
        }
        int there = 0;
        // (stacks merge: of each kind how many there are)
        Map<String, Integer> kinds = new TreeMap<>();
        for (Entity e : world.getEntities()) {
            if (!before.contains(e.getUniqueId()) && (e.getType() == type || e instanceof Item)) {
                there += e.getType() == type ? amount(e) : 0;
                if (e instanceof Item item) {
                    ItemStack stack = item.getItemStack();
                    kinds.merge(stack.getType() + " of " + stack.getMaxStackSize(), stack.getAmount(), Integer::sum);
                }
                e.remove();
            }
        }
        if (type == EntityType.ITEM_FRAME) {
            // Paper's copy of a hanging entity faces nowhere: it breaks at its next check, a random one
            return said;
        }
        if (type == EntityType.ITEM) {
            kinds.forEach((stack, n) -> out.add("lies " + stack + " x" + n));
        }
        out.add("there " + there);
        return out;
    }

    private void on(Event e, Entity entity) {
        if (entity == null || entity.getType() != type) {
            return;
        }
        if (event.equals("toss")) {
            toss((Cancellable) e, entity);
            return;
        }
        if (!e.getEventName().equals(event)) {
            return;
        }
        // The copy's own event: inside copy() or right after the event
        if (acting || acted) {
            if (cancelCopy) {
                ((Cancellable) e).setCancelled(true);
            }
            return;
        }
        acted = true;
        acting = true;
        try {
            for (String act : acts) {
                said.add(act + ": " + tried(act, e, entity));
            }
        } finally {
            acting = false;
        }
    }

    /** OneBlock 1.6.4's listener: a copy that is still in the block is tossed up again. */
    private void toss(Cancellable e, Entity entity) {
        Location at = entity.getLocation();
        if (at.getBlockY() != Integer.parseInt(acts[1])) {
            return;
        }
        at.add(0, 0.8, 0);
        e.setCancelled(true);
        try {
            entity.copy(at).setVelocity(new Vector(0, 0.1, 0));
        } catch (RuntimeException ex) {
            said.add(String.valueOf(ex));
        }
    }

    private String tried(String act, Event e, Entity entity) {
        try {
            return act(act, e, entity);
        } catch (RuntimeException ex) {
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
    }

    private String act(String act, Event e, Entity entity) {
        switch (act) {
            case "look" -> {
                return look(entity);
            }
            case "found" -> {
                return found(entity);
            }
            case "stack" -> {
                // The item of a copy its own listener has not seen yet
                Item copy = (Item) entity.copy(entity.getLocation().add(0, 0.8, 0));
                copies.add(copy);
                ItemStack named = new ItemStack(Material.EMERALD, 2);
                named.editMeta(m -> m.setMaxStackSize(16));
                copy.setItemStack(named);
                String first = stack(copy);
                copy.setItemStack(new ItemStack(Material.GOLD_INGOT, 5));
                return first + ", " + stack(copy);
            }
            case "nostack" -> {
                Item copy = (Item) entity.copy(entity.getLocation().add(0, 0.8, 0));
                copy.setItemStack(new ItemStack(Material.AIR));
                return stack(copy);
            }
            case "snapshot" -> {
                var snapshot = entity.createSnapshot();
                return snapshot == null ? "none" : snapshot.getEntityType().toString();
            }
            case "copy" -> {
                Entity copy = entity.copy();
                return describe(entity, copy);
            }
            case "copyto" -> {
                float yaw = entity.getYaw();
                Location to = entity.getLocation().add(0, 0.8, 0);
                to.setYaw(yaw + 90);
                Entity copy = entity.copy(to);
                copy.setVelocity(new Vector(0, 0.1, 0));
                copies.add(copy);
                if (cancelCopy) {
                    // Soulshale fires the copy's own event after this one: only then is it known
                    return "done";
                }
                // Paper's copy of a frame has lost the side it faces
                return describe(entity, copy)
                        + (entity instanceof org.bukkit.entity.Hanging
                                ? ""
                                : " turned " + (Math.abs(copy.getYaw() - yaw) > 1));
            }
            case "task" -> {
                var plugin = JavaPlugin.getPlugin(BehavePlugin.class);
                var task = entity.getScheduler().run(plugin, t -> said.add("task ran"), () -> said.add("task retired"));
                boolean accepted = entity.getScheduler()
                        .execute(plugin, () -> said.add("execute ran"), () -> said.add("execute retired"), 1);
                return (task == null ? "none" : "task") + " " + accepted;
            }
            case "later" ->
                Bukkit.getScheduler().runTask(JavaPlugin.getPlugin(BehavePlugin.class), () -> {
                    for (String next : List.of("look", "found", "snapshot", "copyto")) {
                        said.add("later " + next + ": " + tried(next, e, entity));
                    }
                });
            case "cancelcopy" -> cancelCopy = true;
            case "cancel" -> ((Cancellable) e).setCancelled(true);
            case "remove" -> entity.remove();
            default -> throw new IllegalArgumentException(act);
        }
        return "done";
    }

    private static String found(Entity e) {
        UUID id = e.getUniqueId();
        return "ticking " + e.isTicking() + " server " + (Bukkit.getEntity(id) != null) + " world "
                + (e.getWorld().getEntity(id) != null) + " listed "
                + e.getWorld().getEntities().stream()
                        .anyMatch(o -> o.getUniqueId().equals(id));
    }

    private static String stack(Item item) {
        ItemStack stack = item.getItemStack();
        return stack.getType() + " x" + stack.getAmount() + " of " + stack.getMaxStackSize();
    }

    private static String look(Entity e) {
        return "valid " + e.isValid() + " dead " + e.isDead() + " in world " + e.isInWorld()
                + " invulnerable "
                + e.isInvulnerableTo(DamageSource.builder(DamageType.GENERIC).build());
    }

    private static String describe(Entity from, Entity copy) {
        String stack = copy instanceof Item item ? " " + item.getItemStack().getType() : "";
        boolean same = copy.getUniqueId().equals(from.getUniqueId());
        return copy.getType() + stack + " x" + amount(copy) + " valid " + copy.isValid() + " dead " + copy.isDead()
                + " same " + same + " " + copy.getWorld().getName();
    }

    /** Items a block dropped, for {@code toss}: {@code spawncopy drop <n>} (the plugin's own drops). */
    private static void drop(World world, int n) {
        for (int i = 0; i < n; i++) {
            world.dropItemNaturally(new Location(world, 5, Fixture.Y, 5), new ItemStack(Material.DIAMOND));
        }
    }

    @EventHandler
    void spawned(EntitySpawnEvent e) {
        on(e, e.getEntity());
    }

    @EventHandler
    void launched(ProjectileLaunchEvent e) {
        on(e, e.getEntity());
    }

    @EventHandler
    void vehicle(VehicleCreateEvent e) {
        on(e, e.getVehicle());
    }

    @EventHandler
    void hung(HangingPlaceEvent e) {
        on(e, e.getEntity());
    }

    @EventHandler
    void broken(BlockDropItemEvent e) {
        if (!e.getItems().isEmpty()) {
            on(e, e.getItems().getFirst());
        }
    }

    @EventHandler
    void dropped(PlayerDropItemEvent e) {
        on(e, e.getItemDrop());
    }

    @EventHandler
    void shot(EntityShootBowEvent e) {
        on(e, e.getProjectile());
    }
}
