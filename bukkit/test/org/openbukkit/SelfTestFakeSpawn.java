// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;

/**
 * A bot plugin's player placed with {@code placeNewPlayer} in an event inside its world's step
 * (PlayerInteractEvent): Soulshale places it after the world's tick. Until then its Bukkit player
 * answers from the data it was placed with and keeps a teleport and a game mode set right after
 * the call (no NOT_FOUND, as Paper's player is online then); one that never joins goes.
 */
final class SelfTestFakeSpawn {
    private SelfTestFakeSpawn() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    static void run(VWorld world) {
        UUID id = new UUID(0x1969, 0x1);
        Layer.server.placing(id, "Bot", new Location(world, 4.5, 80, 2.5, 90, 0));
        VPlayer bot = Layer.server.joining(id);
        check(
                bot != null && bot.placing != null && bot.getName().equals("Bot") && bot.getWorld() == world,
                "a player placed after its world's tick has its Bukkit player at once");
        Location at = bot.getLocation();
        check(at.getX() == 4.5 && at.getY() == 80 && at.getZ() == 2.5 && at.getYaw() == 90, "it is where it is placed");
        try {
            check(bot.getGameMode() == org.bukkit.Bukkit.getDefaultGameMode(), "it has the default game mode");
        } catch (UnsupportedOperationException e) {
            // the test host has no default game mode
        }
        check(bot.teleport(new Location(world, 8.5, 81, -1.5)), "a teleport right after placeNewPlayer succeeds");
        at = bot.getLocation();
        check(at.getX() == 8.5 && at.getY() == 81 && at.getZ() == -1.5, "its reads answer the teleport's target");
        bot.setGameMode(GameMode.CREATIVE);
        check(bot.getGameMode() == GameMode.CREATIVE, "its reads answer the game mode set");
        Layer.server.placingFailed(id);
        check(Layer.server.joining(id) == null, "a player that never joins goes");
    }
}
