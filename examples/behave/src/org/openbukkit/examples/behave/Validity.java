// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Whether an entity is valid and dead, asked on the main thread and on another one: {@code valid
 * mob <type> <kill|health|damage|remove>} makes a mob and ends it, {@code valid player <name>}
 * watches a player; both say it in the events of the end and in the ticks after it. {@code valid
 * said} answers all that and stops.
 */
final class Validity implements Listener {
    private static Validity active;
    private static final int TICKS = 25;

    private final Entity entity;
    private final String what;
    private final List<String> said = new ArrayList<>();
    private String last = "";
    private int task = -1;

    private Validity(Entity entity, String what) {
        this.entity = entity;
        this.what = what;
    }

    static Object run(String[] a, Fixture fixture) {
        if (a[0].equals("said")) {
            Validity v = active;
            active = null;
            HandlerList.unregisterAll(v);
            Bukkit.getScheduler().cancelTask(v.task);
            return Map.of("call", "valid " + v.what, "args", List.of(), "r", v.said);
        }
        boolean mob = a[0].equals("mob");
        Entity entity = mob
                ? fixture.world()
                        .spawnEntity(
                                new org.bukkit.Location(fixture.world(), 4.5, Fixture.Y, 4.5), EntityType.valueOf(a[1]))
                : Bukkit.getPlayerExact(a[1]);
        JavaPlugin plugin = JavaPlugin.getPlugin(BehavePlugin.class);
        Validity v = new Validity(entity, String.join(" ", a));
        active = v;
        Bukkit.getPluginManager().registerEvents(v, plugin);
        v.say("before");
        if (!mob) {
            v.task = Bukkit.getScheduler()
                    .runTaskTimer(plugin, () -> v.changed("tick"), 1, 1)
                    .getTaskId();
            return "ok";
        }
        switch (a[2]) {
            case "kill" -> ((LivingEntity) entity).damage(1000);
            case "health" -> ((LivingEntity) entity).setHealth(0);
            case "remove" -> entity.remove();
            default -> throw new IllegalArgumentException(a[2]);
        }
        v.say("after");
        int[] tick = {0};
        v.task = Bukkit.getScheduler()
                .runTaskTimer(
                        plugin,
                        () -> {
                            if (++tick[0] <= TICKS) v.changed("tick " + tick[0]);
                        },
                        1,
                        1)
                .getTaskId();
        return "ok";
    }

    private String look() {
        CompletableFuture<String> other = new CompletableFuture<>();
        Thread.ofPlatform().start(() -> other.complete(state()));
        String async;
        try {
            async = other.get(3, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            async = "waits";
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            async = "!" + e;
        }
        return "main " + state() + ", other thread " + async;
    }

    private String state() {
        try {
            return "valid " + entity.isValid() + " dead " + entity.isDead();
        } catch (RuntimeException e) {
            return "!" + e.getClass().getSimpleName();
        }
    }

    private void say(String when) {
        last = look();
        said.add(when + ": " + last);
    }

    /** Only what differs from the look before it. */
    private void changed(String when) {
        String now = look();
        if (!now.equals(last)) {
            last = now;
            said.add(when + ": " + now);
        }
    }

    private void on(String event, Entity e) {
        if (e.getUniqueId().equals(entity.getUniqueId())) {
            say(event);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void on(EntityDeathEvent e) {
        on("EntityDeathEvent", e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void on(EntityRemoveEvent e) {
        on("EntityRemoveEvent", e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void on(EntityRemoveFromWorldEvent e) {
        on("EntityRemoveFromWorldEvent", e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void on(PlayerRespawnEvent e) {
        on("PlayerRespawnEvent", e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void on(PlayerQuitEvent e) {
        Player player = e.getPlayer();
        on("PlayerQuitEvent", player);
        if (player.getUniqueId().equals(entity.getUniqueId())) {
            // The tick it leaves in goes on: another thread's plugin asks right after the event.
            CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS)
                    .execute(() -> said.add("later, other thread " + state()));
        }
    }
}
