// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

final class InteractionProbe implements Listener {
    private final ProbePlugin plugin;
    private final Player player;
    private final List<String> actions = new ArrayList<>();
    private final NamespacedKey bread = NamespacedKey.minecraft("bread");
    private int teleports;
    private boolean moving;

    InteractionProbe(ProbePlugin plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    List<String> result() {
        return List.copyOf(actions);
    }

    @EventHandler
    public void teleport(PlayerTeleportEvent event) {
        if (event.getPlayer().equals(player)) teleports++;
    }

    @EventHandler
    public void use(PlayerInteractEvent event) {
        if (!event.getPlayer().equals(player)
                || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock().getType() != Material.STONE) return;
        event.setCancelled(true);
        var target = player.getLocation().add(0, 0, 3);
        actions.add("use/" + player.getCurrentInput().isForward() + "/" + player.getHealth() + "/"
                + player.teleport(target));
        player.setHealth(15);
        actions.add("heal/" + player.performCommand("essentials:heal") + "/" + player.getHealth());
        player.setLevel(24);
        player.setFoodLevel(12);
        player.setHealth(10);
        var stand =
                player.getWorld().spawn(event.getClickedBlock().getLocation().add(0, 1, 0), ArmorStand.class);
        actions.add("actions/" + stand.isValid() + "/"
                + player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 500, 0)) + "/"
                + player.performCommand("minecraft:tag @s add used") + "/" + player.discoverRecipe(bread));
        // A UUID no world has, as a sit plugin's new seat before it adds it (GSit).
        actions.add("lookup/" + (player.getWorld().getEntity(UUID.randomUUID()) == null));
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            actions.add(
                                    "used/" + player.getLocation().getZ() + "/" + teleports + "/" + player.getLevel()
                                            + "/" + player.getFoodLevel() + "/" + player.getHealth()
                                            + "/"
                                            + player.getWorld()
                                                    .getEntitiesByClass(ArmorStand.class)
                                                    .size()
                                            + "/" + player.hasPotionEffect(PotionEffectType.SPEED)
                                            + "/" + player.getScoreboardTags().contains("used") + "/"
                                            + player.hasDiscoveredRecipe(bread));
                            moving = true;
                        },
                        10L);
    }

    @EventHandler
    public void move(PlayerMoveEvent event) {
        if (!moving || !event.getPlayer().equals(player) || event.getFrom().distance(event.getTo()) <= 0.03) return;
        moving = false;
        var target = event.getFrom().clone().add(0, 0, 6);
        actions.add("move/" + player.getCurrentInput().isForward() + "/" + player.getHealth() + "/"
                + player.teleport(target));
        player.setFoodLevel(8);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> actions.add("moved/" + player.getLocation().getZ() + "/" + teleports + "/"
                                + player.getFoodLevel() + "/" + player.getHealth()),
                        10L);
    }
}
