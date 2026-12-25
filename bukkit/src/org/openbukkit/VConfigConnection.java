// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.ClientOption;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.ServerLinks;
import org.bukkit.plugin.Plugin;

/**
 * The connection of a player who is logging in, for Paper's {@code AsyncPlayerConnectionConfigureEvent}
 * (in its configuration, held there by the layer: {@link ConfigurePhase}; without that with the
 * login, before the join), or of a player a plugin sent back to configuration
 * ({@code PlayerConnectionReconfigureEvent}, with its connection number). Its client options are
 * Vanilla's defaults: the client's own arrive later. A plugin's {@link #disconnect} refuses the login.
 */
final class VConfigConnection implements PlayerConfigurationConnection {
    private final PlayerProfile profile;
    private final InetSocketAddress address;
    /** The connection a plugin sent back to configuration ({@code network.reconfigure}); 0 at the login. */
    final long reconfiguring;
    /** The connection the layer holds in its first configuration ({@link ConfigurePhase}); 0 when none. */
    final long configuring;
    /** The message of a plugin's {@link #disconnect}, null while the player may join. */
    Component kick;
    /** The resource packs of a held connection. */
    final ConfigurePacks packs = new ConfigurePacks(this);

    private final Audience audience;
    /** Whether the layer still holds the connection: its packets are the configuration's. */
    private boolean held;

    VConfigConnection(PlayerProfile profile, InetAddress address) {
        this(profile, address, 0);
    }

    /** A login's connection with the address its login connection has ({@link VLoginConnection}). */
    VConfigConnection(PlayerProfile profile, InetSocketAddress address) {
        this(profile, address, 0, 0);
    }

    VConfigConnection(PlayerProfile profile, InetAddress address, long reconfiguring) {
        this(profile, address, reconfiguring, 0);
    }

    VConfigConnection(PlayerProfile profile, InetAddress address, long reconfiguring, long configuring) {
        this(profile, new InetSocketAddress(address, 0), reconfiguring, configuring);
    }

    private VConfigConnection(PlayerProfile profile, InetSocketAddress address, long reconfiguring, long configuring) {
        this.profile = profile;
        this.address = address;
        this.reconfiguring = reconfiguring;
        this.configuring = configuring;
        held = configuring != 0;
        audience = held ? ConfigurePhase.audience(this) : Audience.empty();
    }

    /** Sends a held connection a configuration packet; dropped once the event is over and the client joins. */
    synchronized void send(byte[] body) {
        if (held) {
            ConfigurePhase.send(configuring, body);
        }
    }

    /** The event is over: the layer releases the connection next. */
    synchronized void release() {
        held = false;
    }

    /** Dialogs and resource packs of a held connection; nothing reaches a connection the layer does not hold in configuration. */
    @Override
    public Audience getAudience() {
        return audience;
    }

    @Override
    public PlayerProfile getProfile() {
        return profile;
    }

    @Override
    public void clearChat() {
        // nothing has been said to this connection yet
    }

    @Override
    public void completeReconfiguration() {
        if (reconfiguring == 0) {
            throw new UnsupportedOperationException("Open Bukkit Layer: the connection is not being reconfigured");
        }
        // The layer's hold from reenterConfiguration; the client joins again once it is released.
        ServerPackets.releaseReconfiguration(reconfiguring);
    }

    @Override
    public void sendReportDetails(Map<String, String> details) {
        throw new UnsupportedOperationException(
                "Open Bukkit Layer: report details during the login are not supported yet");
    }

    @Override
    public void sendLinks(ServerLinks links) {
        throw new UnsupportedOperationException(
                "Open Bukkit Layer: server links during the login are not supported yet");
    }

    @Override
    public void transfer(String host, int port) {
        throw new UnsupportedOperationException("Open Bukkit Layer: transfers during the login are not supported yet");
    }

    /** Vanilla's {@code ClientInformation.createDefault()}: what the server knows before the client says. */
    @Override
    @SuppressWarnings("unchecked")
    public <T> T getClientOption(ClientOption<T> option) {
        Object value;
        if (option == ClientOption.SKIN_PARTS) {
            value = new VSkinParts(0);
        } else if (option == ClientOption.CHAT_COLORS_ENABLED) {
            value = true;
        } else if (option == ClientOption.CHAT_VISIBILITY) {
            value = ClientOption.ChatVisibility.FULL;
        } else if (option == ClientOption.LOCALE) {
            value = "en_us";
        } else if (option == ClientOption.MAIN_HAND) {
            value = org.bukkit.inventory.MainHand.RIGHT;
        } else if (option == ClientOption.VIEW_DISTANCE) {
            value = 2;
        } else if (option == ClientOption.PARTICLE_VISIBILITY) {
            value = ClientOption.ParticleVisibility.ALL;
        } else {
            // TEXT_FILTERING_ENABLED, ALLOW_SERVER_LISTINGS
            value = false;
        }
        return (T) value;
    }

    @Override
    public String getClientBrandName() {
        return null;
    }

    @Override
    public io.papermc.paper.mods.ModList getModList() {
        return VModList.ofConnection(configuring != 0 ? configuring : reconfiguring);
    }

    @Override
    public void storeCookie(NamespacedKey key, byte[] value) {
        throw new UnsupportedOperationException("Open Bukkit Layer: cookies during the login are not supported yet");
    }

    @Override
    public CompletableFuture<byte[]> retrieveCookie(NamespacedKey key) {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Open Bukkit Layer: cookies during the login are not supported yet"));
    }

    @Override
    public void sendPluginMessage(Plugin source, String channel, byte[] message) {
        throw new UnsupportedOperationException(
                "Open Bukkit Layer: plugin messages during the login are not supported yet");
    }

    @Override
    public Set<String> getListeningPluginChannels() {
        return Set.of();
    }

    @Override
    public void disconnect(Component reason) {
        kick = reason == null ? Component.empty() : reason;
        if (configuring != 0) {
            ConfigurePhase.disconnect(configuring, kick);
        }
    }

    @Override
    public boolean isConnected() {
        return kick == null && (configuring == 0 || ConfigurePhase.open(configuring));
    }

    @Override
    public boolean isTransferred() {
        return false;
    }

    @Override
    public SocketAddress getAddress() {
        return getClientAddress();
    }

    @Override
    public InetSocketAddress getClientAddress() {
        return address;
    }

    @Override
    public InetSocketAddress getVirtualHost() {
        return null;
    }

    @Override
    public InetSocketAddress getHAProxyAddress() {
        return null;
    }
}
