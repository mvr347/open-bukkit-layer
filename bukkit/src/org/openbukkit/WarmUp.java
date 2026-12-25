// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.net.InetAddress;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Prepares what the first login and join would otherwise pay for: the generated player, profile
 * and inventory classes ({@link Impl}), the event classes and the text serializers; with a building
 * plugin also what its first large edit would. Runs once after startup on a low-priority daemon
 * thread and only does pure Java work: no plugin is called, no event fired, no native call made, so
 * it may run beside the server thread.
 */
final class WarmUp {
    private WarmUp() {}

    /** The classes the login and join events create, initialized (their static state built). */
    private static final String[] CLASSES = {
        "org.openbukkit.VProfile",
        "org.openbukkit.VOfflinePlayer",
        "org.openbukkit.VPlayer",
        "org.openbukkit.VPlayerInventory",
        "org.bukkit.event.player.AsyncPlayerPreLoginEvent",
        "org.bukkit.event.player.PlayerLoginEvent",
        "org.bukkit.event.player.PlayerJoinEvent",
        "org.bukkit.event.player.PlayerQuitEvent",
    };

    static void start() {
        Thread thread = new Thread(WarmUp::run, "Open Bukkit Layer warm-up");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static void run() {
        ClassLoader loader = WarmUp.class.getClassLoader();
        for (String name : CLASSES) {
            try {
                Class.forName(name, true, loader);
            } catch (Throwable ignored) {
                // the first login does it then
            }
        }
        try {
            // The join message and kick texts: JSON both ways, legacy codes.
            Component joined = Component.translatable("multiplayer.player.joined", Component.text("Steve"))
                    .color(NamedTextColor.YELLOW);
            Component back = Events.fromJson(Texts.json(joined));
            Events.legacy(back);
            Texts.legacy("§ewarm");
            InetAddress.getByName("127.0.0.1");
        } catch (Throwable ignored) {
            // the first login does it then
        }
        try {
            if (NmsMode.running() && NmsChunks.available() && editsSections()) {
                NmsChunks.warmUp();
                org.openbukkit.nms.Nms.rehearseChunkEdits();
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "Chunk edits were not prepared: " + Native.trace(t));
        }
    }

    /** Whether an enabled plugin writes into Minecraft's chunk sections. */
    private static boolean editsSections() {
        for (VPluginClassLoader loader : VPluginClassLoader.ALL) {
            if (NmsMode.editsSections(loader.jar())) {
                return true;
            }
        }
        return false;
    }
}
