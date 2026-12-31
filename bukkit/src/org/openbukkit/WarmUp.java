// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.net.InetAddress;
import java.util.EnumSet;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Prepares what the first login and join would otherwise pay for: the generated player, profile
 * and inventory classes ({@link Impl}), the event classes and the text serializers; with a building
 * plugin also what its first large edit would, and with one that asks for them Minecraft's loot
 * tables and advancements. Runs once after startup on a low-priority daemon thread and only does
 * Java work: no plugin is called and no event fired, so it may run beside the server thread.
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

    /** Whether the loot tables and advancements are prepared for a plugin. */
    private static volatile boolean loot;

    static void start() {
        inBackground(WarmUp::run);
    }

    /** The data packs were reloaded: what was prepared of them and not asked for yet is loaded again. */
    static void dataReloaded() {
        if (loot) {
            org.openbukkit.nms.Nms.lootReloaded();
            inBackground(WarmUp::prepareLoot);
        }
    }

    private static void inBackground(Runnable work) {
        Thread thread = new Thread(work, "Open Bukkit Layer warm-up");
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
        if (!NmsMode.running()) {
            return;
        }
        Set<NmsMode.Uses> uses = pluginsUse();
        if (uses.contains(NmsMode.Uses.LOOT)) {
            prepareLoot();
        }
        try {
            if (uses.contains(NmsMode.Uses.SECTIONS) && NmsChunks.available()) {
                NmsChunks.warmUp();
                org.openbukkit.nms.Nms.rehearseChunkEdits();
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "Chunk edits were not prepared: " + Native.trace(t));
        }
    }

    private static Set<NmsMode.Uses> pluginsUse() {
        Set<NmsMode.Uses> uses = EnumSet.noneOf(NmsMode.Uses.class);
        for (VPluginClassLoader loader : VPluginClassLoader.ALL) {
            if (loader.getPlugin() instanceof org.bukkit.plugin.Plugin p && p.isEnabled()) {
                uses.addAll(NmsMode.uses(loader.jar()));
            }
        }
        return uses;
    }

    private static void prepareLoot() {
        VServer server = Layer.server;
        if (server == null || server.stopping) {
            return;
        }
        try {
            // Without the event of a reload (an older server) the plugin would get the data from before it.
            if (Events.need(SoulEvents.EVENT_RESOURCES_RELOADED)) {
                loot = true;
                org.openbukkit.nms.Nms.prepareLoot();
            }
        } catch (Throwable t) {
            // the plugin that asks for them gets the error
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "Loot tables and advancements were not prepared: " + Native.trace(t));
        }
    }
}
