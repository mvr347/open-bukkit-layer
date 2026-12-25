// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.connection.PlayerGameConnection;
import java.lang.invoke.MethodHandle;
import java.net.InetSocketAddress;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** A player's connection in the play phase, as Paper's connection events hand it out. */
public abstract class VGameConnection implements PlayerGameConnection {
    private static final MethodHandle NEW = Impl.constructor(VGameConnection.class, Player.class);
    private final Player player;

    protected VGameConnection(Player player) {
        this.player = player;
    }

    static PlayerGameConnection of(Player player) {
        try {
            return (VGameConnection) NEW.invokeExact(player);
        } catch (Throwable t) {
            throw org.openbukkit.jvm.Native.rethrow(t);
        }
    }

    @Override
    public Player getPlayer() {
        return player;
    }

    @Override
    public InetSocketAddress getVirtualHost() {
        return player.getVirtualHost();
    }

    @Override
    public InetSocketAddress getHAProxyAddress() {
        return player.getHAProxyAddress();
    }

    @Override
    public java.util.concurrent.CompletableFuture<byte[]> retrieveCookie(org.bukkit.NamespacedKey key) {
        return player.retrieveCookie(key);
    }

    @Override
    public void storeCookie(org.bukkit.NamespacedKey key, byte[] value) {
        player.storeCookie(key, value);
    }

    @Override
    public void sendLinks(org.bukkit.ServerLinks links) {
        player.sendLinks(links);
    }

    @Override
    public <T> T getClientOption(com.destroystokyo.paper.ClientOption<T> option) {
        return player.getClientOption(option);
    }

    @Override
    public void disconnect(Component reason) {
        player.kick(reason);
    }

    @Override
    public boolean isConnected() {
        return player.isOnline();
    }

    @Override
    public boolean isTransferred() {
        return player.isTransferred();
    }

    @Override
    public InetSocketAddress getAddress() {
        return player.getAddress();
    }

    @Override
    public InetSocketAddress getClientAddress() {
        return player.getAddress();
    }

    @Override
    public void transfer(String host, int port) {
        player.transfer(host, port);
    }

    @Override
    public String getClientBrandName() {
        return player.getClientBrandName();
    }

    @Override
    public io.papermc.paper.mods.ModList getModList() {
        return player.getModList();
    }

    @Override
    public void sendPluginMessage(Plugin source, String channel, byte[] message) {
        player.sendPluginMessage(source, channel, message);
    }

    /** Sends the player back into the configuration phase (Vanilla's {@code start_configuration}). */
    @Override
    public void reenterConfiguration() {
        if (org.openbukkit.jvm.Native.table(
                        org.openbukkit.abi.SoulNetwork.NAME, org.openbukkit.abi.SoulNetwork.MAJOR, 2)
                .equals(java.lang.foreign.MemorySegment.NULL)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: reenterConfiguration needs a newer server (network 1.2)");
        }
        if (!player.isOnline()) {
            throw new IllegalStateException("The player is not connected");
        }
        // Recorded first: the client's acknowledgement can arrive before reconfigure returns.
        boolean added = ServerPackets.reconfiguring(player.getUniqueId(), player.getName());
        var s = org.openbukkit.jvm.Native.scratch();
        try {
            Ctx.check(
                    org.openbukkit.abi.SoulNetwork.reconfigure(
                            org.openbukkit.jvm.Native.plugin, s.uuid(player.getUniqueId())),
                    "PlayerGameConnection.reenterConfiguration");
        } catch (RuntimeException e) {
            if (added) {
                ServerPackets.reconfigureFailed(player.getUniqueId());
            }
            throw e;
        }
    }

    @Override
    public Set<String> getListeningPluginChannels() {
        return player.getListeningPluginChannels();
    }
}
