// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import com.destroystokyo.paper.event.server.WhitelistToggleEvent;
import io.papermc.paper.event.server.WhitelistStateUpdateEvent;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * What a change of the server's settings and access lists does besides: {@code hear} starts listening, {@code told}
 * says which toggles and kicks came since the last time (every kick is refused, so the bots stay) and what the
 * settings are now, in the API and in server.properties. {@code refuse} refuses changes of the whitelist from
 * now on, {@code file <names>} writes whitelist.json,
 * {@code stop} ends it.
 */
final class Settings implements Listener {
    private static Settings active;

    private final List<String> told = new ArrayList<>();
    /** Whether it refuses the changes of who is on the whitelist. */
    private boolean refuse;

    /** The answer, which the player gets as chat too: that is compared. */
    static Object run(String[] a, Player player) {
        List<String> said = answer(a);
        said.forEach(player::sendMessage);
        return said;
    }

    private static List<String> answer(String[] a) {
        switch (a[0]) {
            case "hear" -> {
                stop();
                active = new Settings();
                Bukkit.getPluginManager().registerEvents(active, JavaPlugin.getPlugin(BehavePlugin.class));
                return List.of();
            }
            case "told" -> {
                List<String> out = new ArrayList<>(active.told);
                active.told.clear();
                out.add(now());
                out.add(saved());
                return out;
            }
            case "refuse" -> {
                active.refuse = true;
                return List.of();
            }
            case "file" -> {
                List<String> entries = new ArrayList<>();
                for (int i = 1; i < a.length; i++) {
                    entries.add("{\"uuid\":\"" + Bukkit.getOfflinePlayer(a[i]).getUniqueId() + "\",\"name\":\"" + a[i]
                            + "\"}");
                }
                try {
                    Files.writeString(Path.of("whitelist.json"), "[" + String.join(",", entries) + "]");
                } catch (IOException e) {
                    return List.of(e.toString());
                }
                return List.of();
            }
            default -> {
                stop();
                return List.of();
            }
        }
    }

    private static void stop() {
        if (active != null) {
            HandlerList.unregisterAll(active);
            active = null;
        }
    }

    private static String now() {
        Server s = Bukkit.getServer();
        var listed = new TreeSet<String>();
        s.getWhitelistedPlayers().forEach(p -> listed.add(String.valueOf(p.getName())));
        var modes = new TreeSet<String>();
        s.getOnlinePlayers().forEach(p -> modes.add(p.getName() + " " + p.getGameMode()));
        return "now whitelist " + s.hasWhitelist() + " enforced " + s.isWhitelistEnforced() + " listed " + listed
                + " idle " + s.getIdleTimeout() + " mode " + s.getDefaultGameMode() + " max " + s.getMaxPlayers()
                + " view " + s.getViewDistance() + " simulation " + s.getSimulationDistance() + " online " + modes;
    }

    private static String saved() {
        var p = new Properties();
        try {
            p.load(new StringReader(Files.readString(new File("server.properties").toPath())));
        } catch (IOException e) {
            return e.toString();
        }
        var out = new StringBuilder("saved");
        for (String key : List.of(
                "white-list",
                "enforce-whitelist",
                "player-idle-timeout",
                "gamemode",
                "max-players",
                "view-distance",
                "simulation-distance")) {
            out.append(' ').append(key).append('=').append(p.getProperty(key));
        }
        return out.toString();
    }

    @EventHandler(priority = EventPriority.HIGH)
    void toggle(WhitelistToggleEvent e) {
        told.add("toggle " + e.isEnabled() + " while " + Bukkit.hasWhitelist() + " async " + e.isAsynchronous());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void listed(WhitelistStateUpdateEvent e) {
        told.add(
                "listed " + e.getPlayerProfile().getName() + " " + e.getPlayer().getName() + " " + e.getStatus()
                        + " while " + e.getPlayer().isWhitelisted() + " async " + e.isAsynchronous());
        e.setCancelled(refuse);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void kick(PlayerKickEvent e) {
        String kick = "kick " + e.getPlayer().getName() + " " + e.getCause() + " whitelist " + Bukkit.hasWhitelist();
        // An idle player is kicked again each tick: how many times until the next question is timing.
        boolean idle = e.getCause() == PlayerKickEvent.Cause.IDLING;
        if (idle && told.contains(kick)) kick += " again";
        if (!idle || !told.contains(kick)) told.add(kick);
        e.setCancelled(true);
    }
}
