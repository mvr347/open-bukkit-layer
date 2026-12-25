// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Test helper of the plugin test (scripts/plugin-test.sh): one tick after the server started it
 * writes {@code plugins.json} into its data folder, with every plugin's name, version, whether it
 * is enabled and the commands it registered.
 */
public final class ProbePlugin extends JavaPlugin {
    /** Whether the block tag {@code minecraft:slabs} held oak slabs in {@code onLoad} (GSit reads its seat blocks there). */
    static boolean slabsOnLoad;

    @Override
    public void onLoad() {
        var slabs = org.bukkit.Bukkit.getTag(
                org.bukkit.Tag.REGISTRY_BLOCKS, org.bukkit.NamespacedKey.minecraft("slabs"), org.bukkit.Material.class);
        slabsOnLoad = slabs != null && slabs.isTagged(org.bukkit.Material.OAK_SLAB);
    }

    @Override
    public void onEnable() {
        getServer().getScheduler().runTaskLater(this, this::write, 1);
        var remote = getCommand("ssrcon");
        if (remote != null) {
            remote.setExecutor(new RemoteConsoleProbe(this));
        }
        var command = getCommand("ssprobe");
        if (command != null) {
            command.setExecutor(new ScenarioProbe(this));
            getServer().getPluginManager().registerEvents(new LocateProbe(), this);
            getServer().getPluginManager().registerEvents(new ArrowProbe(), this);
            getServer().getPluginManager().registerEvents(new VehicleProbe(), this);
            getServer().getPluginManager().registerEvents(new DropPickProbe(), this);
            ScenarioProbe.startPositionReader();
        }
    }

    private void write() {
        Map<String, List<String>> commands = new TreeMap<>();
        for (Map.Entry<String, Command> e :
                getServer().getCommandMap().getKnownCommands().entrySet()) {
            if (e.getKey().contains(":")) {
                continue;
            }
            Plugin owner = e.getValue() instanceof PluginIdentifiableCommand p ? p.getPlugin() : null;
            if (owner != null && e.getKey().equals(e.getValue().getName())) {
                commands.computeIfAbsent(owner.getName(), k -> new ArrayList<>())
                        .add(e.getKey());
            }
        }
        StringBuilder json = new StringBuilder("[");
        for (Plugin p : getServer().getPluginManager().getPlugins()) {
            if (p == this) {
                continue;
            }
            if (json.length() > 1) {
                json.append(',');
            }
            json.append("{\"name\":")
                    .append(quote(p.getName()))
                    .append(",\"version\":")
                    .append(quote(p.getPluginMeta().getVersion()))
                    .append(",\"enabled\":")
                    .append(p.isEnabled())
                    .append(",\"commands\":[");
            List<String> own = commands.getOrDefault(p.getName(), List.of());
            for (int i = 0; i < own.size(); i++) {
                json.append(i > 0 ? "," : "").append(quote(own.get(i)));
            }
            json.append("]}");
        }
        json.append(']');
        try {
            Files.createDirectories(getDataFolder().toPath());
            Files.writeString(getDataFolder().toPath().resolve("plugins.json"), json);
        } catch (IOException e) {
            getLogger().severe("cannot write plugins.json: " + e);
        }
        getLogger().info("probe written");
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : String.valueOf(s).toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
