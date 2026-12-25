// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Visibility reads in a plugin message handler, as the voice chat makes them for every online
 * player, also one in another world: on a message of the viewer on {@link #CHANNEL}, canSee and
 * isVisibleByDefault of every online player. Also what the voice chat's own handlers of the
 * viewer's messages logged as failed (Bukkit logs a handler's exception as a warning).
 */
final class VisibilityProbe implements PluginMessageListener {
    static final String CHANNEL = "openbukkit:see";

    private final Player viewer;
    private final List<String> reads = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();

    VisibilityProbe(ProbePlugin plugin, Player viewer) {
        this.viewer = viewer;
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        Plugin voicechat = Bukkit.getPluginManager().getPlugin("voicechat");
        if (voicechat != null) {
            voicechat.getLogger().addHandler(new Handler() {
                @Override
                public void publish(LogRecord record) {
                    if (record.getLevel().intValue() >= Level.WARNING.intValue() && record.getThrown() != null) {
                        synchronized (failures) {
                            failures.add(record.getThrown().toString());
                        }
                    }
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            });
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!player.getUniqueId().equals(viewer.getUniqueId())) {
            return;
        }
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        players.sort(Comparator.comparing(Player::getName));
        List<String> out = new ArrayList<>();
        for (Player p : players) {
            String read;
            try {
                read = player.canSee(p) + "/" + p.isVisibleByDefault();
            } catch (RuntimeException e) {
                read = e.toString();
            }
            out.add(p.getName() + "=" + read);
        }
        synchronized (reads) {
            reads.addAll(out);
        }
    }

    List<Object> result() {
        List<Object> out = new ArrayList<>();
        synchronized (reads) {
            out.add(List.copyOf(reads));
        }
        synchronized (failures) {
            out.add(List.copyOf(failures));
        }
        return out;
    }
}
