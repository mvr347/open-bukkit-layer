// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/** What a bot plugin's player did and what happened to it, without the numbers its AI rolls. */
final class BotProbe implements Listener {
    private final String name;
    private Location start;
    private double farthest;
    private boolean turned;
    private int hits;
    private int hurt;
    private int deaths;
    private int quits;
    private final Map<String, Integer> dropped = new TreeMap<>();
    private final Map<String, Integer> spawned = new TreeMap<>();
    private final Map<String, Integer> effects = new TreeMap<>();
    private final Map<String, Integer> hurtBy = new TreeMap<>();
    private Location walkFrom;
    private double walked;
    private boolean walking;
    private double top;

    BotProbe(Plugin plugin, String name) {
        this.name = name;
        look(); // what spawns in this tick counts too
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, 1, 1);
    }

    private void look() {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            return;
        }
        Location at = p.getLocation();
        top = Math.max(top, at.getY() - 200);
        if (start == null) {
            start = at;
        } else if (at.getWorld() == start.getWorld()) {
            farthest = Math.max(farthest, at.distance(start));
            turned |= at.getYaw() != start.getYaw();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void hit(EntityDamageByEntityEvent e) {
        if (e.getDamager().getName().equals(name)) {
            hits++;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void hurt(EntityDamageEvent e) {
        if (e.getEntity().getName().equals(name)) {
            hurt++;
            hurtBy.merge(e.getDamageSource().getDamageType().getKey().getKey(), 1, Integer::sum);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void effect(EntityPotionEffectEvent e) {
        if (e.getEntity().getName().equals(name)) {
            effects.merge(
                    e.getAction() + " " + e.getModifiedType().getKey().getKey() + " " + e.getCause(), 1, Integer::sum);
        }
    }

    /** What the server says it has, its events so far, and how far it ran since {@link #walk}. */
    Map<String, Object> effects() {
        Map<String, Object> m = new LinkedHashMap<>();
        Player p = Bukkit.getPlayerExact(name);
        Map<String, Integer> now = new TreeMap<>();
        p.getActivePotionEffects().forEach(e -> now.put(e.getType().getKey().getKey(), e.getAmplifier()));
        m.put("now", now);
        m.put("events", new TreeMap<>(effects));
        Bukkit.getLogger().info("bot " + name + ": walked " + walked + ", jumped " + top);
        m.put("walked", walked < 1 ? "no" : walked < 5 ? "slow" : "fast");
        m.put("jumped", top < 1 ? "no" : top < 2 ? "low" : "high");
        walked = 0;
        top = 0;
        return m;
    }

    /** Gives the server's player object itself an effect, as bot plugins do: {@code addEffect(MobEffectInstance)}. */
    Object effect(String effect, int ticks, int amplifier) {
        try {
            Player bukkit = Bukkit.getPlayerExact(name);
            Object player = bukkit.getClass().getMethod("getHandle").invoke(bukkit);
            Class<?> holder = Class.forName("net.minecraft.core.Holder");
            Class<?> instance = Class.forName("net.minecraft.world.effect.MobEffectInstance");
            Object type = Class.forName("net.minecraft.world.effect.MobEffects")
                    .getField(effect)
                    .get(null);
            Object given = instance.getConstructor(holder, int.class, int.class).newInstance(type, ticks, amplifier);
            return player.getClass().getMethod("addEffect", instance).invoke(player, given);
        } catch (ReflectiveOperationException e) {
            return e.toString();
        }
    }

    Map<String, Integer> hits() {
        return new TreeMap<>(hurtBy);
    }

    /** Whether its run of {@link #walk} still goes on and its effects: both end after ticks, not seconds. */
    Map<String, Object> now() {
        List<String> has = new ArrayList<>();
        Bukkit.getPlayerExact(name)
                .getActivePotionEffects()
                .forEach(e -> has.add(e.getType().getKey().getKey()));
        return Map.of("walking", walking, "effects", has);
    }

    /** Lets it run east for one second. */
    String walk() {
        Player p = Bukkit.getPlayerExact(name);
        walking = true;
        p.teleport(new Location(p.getWorld(), 0.5, 200, 0.5, -90, 0));
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "vexbot control " + name + " look -90 0");
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "vexbot control " + name + " move forward");
        Plugin plugin = Bukkit.getPluginManager().getPlugin("OpenBukkitProbe");
        Bukkit.getScheduler().runTaskLater(plugin, () -> walkFrom = p.getLocation(), 5);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> Bukkit.dispatchCommand(
                                Bukkit.getConsoleSender(), "vexbot control " + name + " jump once"),
                        10);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            walked = p.getLocation().distance(walkFrom);
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "vexbot control " + name + " stop");
                            walking = false;
                        },
                        25);
        return "started";
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void died(PlayerDeathEvent e) {
        if (e.getEntity().getName().equals(name)) {
            deaths++;
            e.getDrops().forEach(i -> dropped.merge(i.getType().name(), i.getAmount(), Integer::sum));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void spawned(ItemSpawnEvent e) {
        Item item = e.getEntity();
        if (start == null
                || e.getLocation().getWorld() != start.getWorld()
                || e.getLocation().distance(start) > 40) {
            return; // the world's own drops
        }
        spawned.merge(item.getItemStack().getType().name(), item.getItemStack().getAmount(), Integer::sum);
    }

    @EventHandler
    void left(PlayerQuitEvent e) {
        if (e.getPlayer().getName().equals(name)) {
            quits++;
        }
    }

    Map<String, Object> result() {
        Map<String, Object> m = new LinkedHashMap<>();
        Player p = Bukkit.getPlayerExact(name);
        m.put("inventory", p == null ? null : ScenarioProbe.items(p.getInventory()));
        m.put("walked", farthest > 3);
        m.put("turned", turned);
        m.put("hits", hits > 1);
        m.put("hurt", hurt > 0);
        m.put("deaths", deaths);
        m.put("quits", quits);
        m.put("dropped", dropped);
        m.put("spawned", spawned);
        Bukkit.getLogger().info("bot " + name + ": farthest " + farthest + ", hits " + hits + ", hurt " + hurt);
        return m;
    }
}
