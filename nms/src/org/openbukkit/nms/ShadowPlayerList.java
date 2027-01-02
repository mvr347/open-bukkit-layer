// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.nio.file.Path;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.world.entity.player.Player;

/**
 * The shadow server's {@code PlayerList}: its player list and map hold the mirrors of the online
 * players (kept by {@link Mirrors}), so Mojang's own lookups and broadcasts work on them.
 * Statistics and advancements stay with Soulshale; mirrors get empty ones.
 */
public final class ShadowPlayerList extends DedicatedPlayerList {
    private ShadowPlayerList() {
        super(null, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    @Override
    public ServerStatsCounter getPlayerStats(Player player) {
        return new ServerStatsCounter(getServer(), Path.of("/nonexistent/openbukkit-nms-stats.json"));
    }

    /** Empty and without listeners: criteria triggers a plugin sets off on a mirror (mounting a seat) do nothing. */
    @Override
    public PlayerAdvancements getPlayerAdvancements(ServerPlayer player) {
        PlayerAdvancements advancements = Fields.allocate(PlayerAdvancements.class);
        Fields.set(advancements, PlayerAdvancements.class, "activeTriggers", new java.util.HashMap<>());
        Fields.set(advancements, PlayerAdvancements.class, "progress", new java.util.LinkedHashMap<>());
        Fields.set(advancements, PlayerAdvancements.class, "visible", new java.util.HashSet<>());
        Fields.set(advancements, PlayerAdvancements.class, "progressChanged", new java.util.HashSet<>());
        Fields.set(advancements, PlayerAdvancements.class, "rootsToUpdate", new java.util.HashSet<>());
        Fields.set(advancements, PlayerAdvancements.class, "player", player);
        return advancements;
    }

    /**
     * A player's world (border, time, weather) after a plugin's own respawn packet (skin plugins):
     * Soulshale resends it with the rest of the player's state ({@link NmsHost#resendState}, once
     * a tick); the mirror's server has no clocks or weather of its own.
     */
    @Override
    public void sendLevelInfo(ServerPlayer player, net.minecraft.server.level.ServerLevel level) {
        if (Mirrors.byUuid(player.getUUID()) == player) {
            Nms.host().resendState(player.getUUID());
        } else {
            super.sendLevelInfo(player, level);
        }
    }

    /** The player's inventory, selected slot and health from Soulshale (the mirror's may lag behind), as {@link #sendLevelInfo}. */
    @Override
    public void sendAllPlayerInfo(ServerPlayer player) {
        if (Mirrors.byUuid(player.getUUID()) == player) {
            Nms.host().resendState(player.getUUID());
        } else {
            super.sendAllPlayerInfo(player);
        }
    }

    /**
     * A plugin's own player with its own connection (bot plugins): Soulshale places it, online and
     * in its world when this returns, as on Paper ({@link FakePlayers}).
     */
    @Override
    public void placeNewPlayer(
            net.minecraft.network.Connection connection,
            ServerPlayer player,
            net.minecraft.server.network.CommonListenerCookie cookie) {
        FakePlayers.place(player, connection);
    }

    /** A player {@link #placeNewPlayer} placed quits at once; the others as before. */
    @Override
    public void remove(ServerPlayer player) {
        if (!FakePlayers.remove(player)) {
            super.remove(player);
        }
    }

    @Override
    public boolean isOp(net.minecraft.server.players.NameAndId nameAndId) {
        return Nms.host().opLevel(nameAndId.id()) > 0;
    }

    @Override
    public int getMaxPlayers() {
        return Math.max(getPlayerCount(), Nms.maxPlayers());
    }
}
