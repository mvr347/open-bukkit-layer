// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.servercommands;

import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Test plugin of scripts/server-commands-test.sh: logs "ok: ..." or "FAILED: ..." per check. */
public final class ServerCommandsPlugin extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        getLogger().info("loaded: " + event.getType());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args.length == 0 ? "" : args[0]) {
            case "api" -> api();
            case "player" -> player();
            case "dispatch" -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "tick rate 35");
            case "shutdown" -> Bukkit.shutdown();
            default -> {
                return false;
            }
        }
        getLogger().info("done: " + args[0]);
        return true;
    }

    private void api() {
        var ticks = Bukkit.getServerTickManager();
        check("setTickRate", () -> ticks.setTickRate(25), () -> ticks.getTickRate() == 25);
        check("setFrozen", () -> ticks.setFrozen(true), ticks::isFrozen);
        check("stepGameIfFrozen", () -> ticks.stepGameIfFrozen(1000), ticks::isStepping);
        check("stopStepping", ticks::stopStepping, () -> !ticks.isStepping());
        check("setFrozen(false)", () -> ticks.setFrozen(false), () -> !ticks.isFrozen());
        check(
                "stopSprinting",
                () -> {
                    ticks.requestGameToSprint(100000);
                    ticks.stopSprinting();
                },
                () -> !ticks.isSprinting());
        check(
                "setDefaultGameMode",
                () -> Bukkit.setDefaultGameMode(GameMode.ADVENTURE),
                () -> Bukkit.getDefaultGameMode() == GameMode.ADVENTURE);
        check("setIdleTimeout", () -> Bukkit.setIdleTimeout(17), () -> Bukkit.getIdleTimeout() == 17);
        check("reloadWhitelist", Bukkit::reloadWhitelist, () -> true);
        World nether = Bukkit.getWorlds().get(1);
        check(
                "setRespawnWorld",
                () -> Bukkit.getServer().setRespawnWorld(nether),
                () -> Bukkit.getServer().getRespawnWorld() == nether);
        check(
                "setRespawnWorld back",
                () -> Bukkit.getServer().setRespawnWorld(Bukkit.getWorlds().get(0)),
                () -> true);
        var pack = Bukkit.getDatapackManager().getPack("file/commandtest");
        check("Datapack.setEnabled", () -> pack.setEnabled(false), () -> !pack.isEnabled());
        World world = Bukkit.getWorlds().get(0);
        ArmorStand stand = world.spawn(world.getSpawnLocation(), ArmorStand.class);
        check(
                "setWaypointColor",
                () -> stand.setWaypointColor(Color.RED),
                () -> Color.RED.equals(stand.getWaypointColor()));
        stand.remove();
        check("reloadData", Bukkit::reloadData, () -> true);
    }

    private void player() {
        Player player = Bukkit.getOnlinePlayers().iterator().next();
        ArmorStand stand = player.getWorld().spawn(player.getLocation(), ArmorStand.class);
        player.setGameMode(GameMode.SPECTATOR);
        check(
                "setSpectatorTarget",
                () -> player.setSpectatorTarget(stand),
                () -> stand.equals(player.getSpectatorTarget()));
        check(
                "setSpectatorTarget(null)",
                () -> player.setSpectatorTarget(null),
                () -> player.getSpectatorTarget() == null);
        stand.remove();
    }

    private void check(String what, Runnable call, BooleanSupplier done) {
        String problem = "no effect";
        try {
            call.run();
            if (done.getAsBoolean()) {
                getLogger().info("ok: " + what);
                return;
            }
        } catch (RuntimeException e) {
            problem = e.toString();
        }
        getLogger().severe("FAILED: " + what + ": " + problem);
    }
}
