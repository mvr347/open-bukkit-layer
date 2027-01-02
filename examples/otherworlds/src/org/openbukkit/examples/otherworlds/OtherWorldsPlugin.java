// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.otherworlds;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Test plugin of scripts/other-worlds-test.sh: logs the world events and "ok: ..." or "FAILED: ..."
 * per check of a world another plugin created.
 */
public final class OtherWorldsPlugin extends JavaPlugin implements Listener {
    private final Set<World> initialized = new HashSet<>();
    private boolean keep;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        getLogger().info("server loaded: " + event.getType());
    }

    @EventHandler
    public void onInit(WorldInitEvent event) {
        initialized.add(event.getWorld());
        found("init", event.getWorld());
    }

    @EventHandler
    public void onLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        check("load after init " + world.getName(), initialized.contains(world));
        found("load", world);
        world.getBlockAt(1, 100, 1).setType(Material.STONE);
        check("blocks of " + world.getName(), world.getBlockAt(1, 100, 1).getType() == Material.STONE);
    }

    @EventHandler
    public void onUnload(WorldUnloadEvent event) {
        found("unload", event.getWorld());
        event.setCancelled(keep);
        keep = false;
    }

    /**
     * {@code listed <key> <name>}, {@code gone <key> <name>}, {@code keep}, {@code create <name>}, {@code unload <name>},
     * {@code loads}, {@code leaveloads}.
     */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args[0]) {
            case "listed" -> {
                World world = Bukkit.getWorld(NamespacedKey.fromString(args[1]));
                check("listed " + args[1], world != null);
                if (world != null) {
                    check(
                            "named " + args[2] + ": " + world.getName(),
                            world.getName().equals(args[2]));
                    found("listed", world);
                }
            }
            case "gone" -> {
                check("gone by key " + args[1], Bukkit.getWorld(NamespacedKey.fromString(args[1])) == null);
                check("gone by name " + args[2], Bukkit.getWorld(args[2]) == null);
                check(
                        "gone from the list " + args[2],
                        Bukkit.getWorlds().stream().noneMatch(w -> w.getName().equals(args[2])));
            }
            case "keep" -> keep = true;
            case "create" -> check("create " + args[1], new org.bukkit.WorldCreator(args[1]).createWorld() != null);
            case "unload" -> check("unload " + args[1], Bukkit.unloadWorld(args[1], true));
            case "loads" -> {
                new ChunkLoadChecks(this, this::check).run().whenComplete((v, error) -> {
                    if (error != null) check("chunk loads: " + error, false);
                    getLogger().info("done: chunk loads");
                });
            }
            case "leaveloads" -> ChunkLoadChecks.leaveOpen(this);
            default -> {
                return false;
            }
        }
        getLogger().info("done: " + String.join(" ", args));
        return true;
    }

    private void found(String when, World world) {
        String name = world.getName();
        getLogger().info(when + ": " + world.getKey() + " " + name);
        check(when + " by name " + name, Bukkit.getWorld(name) == world);
        check(when + " by name in capitals " + name, Bukkit.getWorld(name.toUpperCase(Locale.ROOT)) == world);
        check(when + " by key " + name, Bukkit.getWorld(world.getKey()) == world);
        check(when + " by UUID " + name, Bukkit.getWorld(world.getUID()) == world);
        check(when + " in the list " + name, Bukkit.getWorlds().contains(world));
        check(
                when + " alone with its name " + name,
                Bukkit.getWorlds().stream()
                                .filter(w -> w.getName().equalsIgnoreCase(name))
                                .count()
                        == 1);
    }

    private void check(String what, boolean ok) {
        getLogger().info((ok ? "ok: " : "FAILED: ") + what);
    }
}
