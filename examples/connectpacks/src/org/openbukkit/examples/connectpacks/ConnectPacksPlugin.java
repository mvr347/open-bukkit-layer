// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.connectpacks;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Resource packs while a player connects, as item and menu plugins send them: each test player gets
 * another case, the packs' URLs tell the load bot what to answer (tools/loadbot, {@code bot::pack}).
 */
public final class ConnectPacksPlugin extends JavaPlugin implements Listener {
    private static final String LOADED = "accepted,downloaded,successfully_loaded";

    /** What happened to each player since it last connected, in order. */
    private final Map<String, List<String>> notes = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void note(String player, String what) {
        List<String> list = notes.computeIfAbsent(player, k -> new ArrayList<>());
        synchronized (list) {
            list.add(what);
        }
    }

    private static ResourcePackInfo pack(String name, String answers) {
        return ResourcePackInfo.resourcePackInfo(
                id(name),
                URI.create("http://127.0.0.1:9/" + name + ".zip?answer=" + answers),
                "0123456789abcdef0123456789abcdef01234567");
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    /** A request whose callback notes each answer and counts the final ones down. */
    private ResourcePackRequest.Builder request(String player, CountDownLatch left, ResourcePackInfo... packs) {
        return ResourcePackRequest.resourcePackRequest()
                .packs(List.of(packs))
                .prompt(Component.text("Packs for " + player))
                .callback((id, status, audience) -> {
                    String pack = "?";
                    for (ResourcePackInfo p : packs) {
                        pack = p.id().equals(id) ? p.uri().getPath().substring(1) : pack;
                    }
                    note(
                            player,
                            pack + " " + status + " for " + audience.getOrDefault(Identity.NAME, "nobody")
                                    + (audience instanceof Player ? " in the world" : "")
                                    + (Bukkit.isPrimaryThread() ? " on the main thread" : " elsewhere"));
                    if (!status.intermediate()) {
                        left.countDown();
                    }
                });
    }

    @EventHandler
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) throws InterruptedException {
        Audience audience = event.getConnection().getAudience();
        String name = event.getConnection().getProfile().getName();
        notes.remove(name);
        note(name, "configures");
        switch (name) {
            case "pt00000" -> {
                // Two required packs, waited for: one loads, one fails.
                CountDownLatch left = new CountDownLatch(2);
                audience.sendResourcePacks(
                        request(name, left, pack("items", LOADED), pack("menus", "accepted,failed_download"))
                                .required(true)
                                .build());
                note(name, "answered " + left.await(20, TimeUnit.SECONDS));
            }
            case "pt00001" ->
                // Nobody waits: the player joins while the client still downloads.
                audience.sendResourcePacks(request(
                                name,
                                new CountDownLatch(1),
                                pack("late", "accepted&later=downloaded,successfully_loaded"))
                        .build());
            case "pt00002" -> {
                CountDownLatch first = new CountDownLatch(2);
                audience.sendResourcePacks(
                        request(name, first, pack("refused", "declined"), pack("broken", "accepted,invalid_url"))
                                .required(true)
                                .build());
                note(name, "answered " + first.await(20, TimeUnit.SECONDS));
                CountDownLatch second = new CountDownLatch(1);
                audience.sendResourcePacks(request(name, second, pack("instead", "accepted,downloaded,failed_reload"))
                        .prompt(null)
                        .replace(true)
                        .build());
                note(name, "answered " + second.await(20, TimeUnit.SECONDS));
                audience.removeResourcePacks(id("instead"), id("other"));
                audience.clearResourcePacks();
                try {
                    audience.sendResourcePacks(ResourcePackInfo.resourcePackInfo(
                            id("hash"), URI.create("http://127.0.0.1:9/hash.zip"), "0".repeat(41)));
                } catch (IllegalArgumentException e) {
                    note(name, e.getMessage());
                }
            }
            default -> {
                CountDownLatch left = new CountDownLatch(1);
                audience.sendResourcePacks(
                        request(name, left, pack("gone", "quit")).build());
                note(name, "answered " + left.await(20, TimeUnit.SECONDS));
            }
        }
        note(name, "configured");
    }

    @EventHandler
    public void onStatus(PlayerResourcePackStatusEvent event) {
        String pack = "?";
        for (String known : new String[] {"items", "menus", "late", "refused", "broken", "instead", "one", "two"}) {
            pack = id(known).equals(event.getID()) ? known : pack;
        }
        note(event.getPlayer().getName(), "event " + pack + " " + event.getStatus());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        note(event.getPlayer().getName(), "joins, " + status(event.getPlayer()));
    }

    @EventHandler
    public void onClose(PlayerConnectionCloseEvent event) {
        // The others' earlier connection may close while the next one configures.
        if (event.getPlayerName().equals("pt00003")) {
            note(event.getPlayerName(), "connection closed");
        }
    }

    private static String status(Player player) {
        return "status " + player.getResourcePackStatus() + ", has a pack: " + player.hasResourcePack();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 2) {
            return false;
        }
        String name = args[1];
        Player player = Bukkit.getPlayerExact(name);
        if (args[0].equals("play") && player != null) {
            player.sendResourcePacks(
                    request(name, new CountDownLatch(2), pack("one", LOADED), pack("two", "accepted,failed_download"))
                            .build());
            return true;
        }
        List<String> list = notes.getOrDefault(name, List.of());
        synchronized (list) {
            for (String line : list) {
                getLogger().info(name + ": " + line);
            }
        }
        if (player != null) {
            getLogger().info(name + " now: " + status(player));
        }
        return true;
    }
}
