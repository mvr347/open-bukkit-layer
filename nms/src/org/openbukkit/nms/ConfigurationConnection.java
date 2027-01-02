// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.destroystokyo.paper.ClientOption;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.connection.PaperCommonConnection;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.mods.ModList;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.ServerLinks;
import org.bukkit.plugin.Plugin;

/**
 * Paper's {@link PlayerConfigurationConnection} of a tapped connection in configuration, backed
 * by its Mojang configuration listener ({@link Configuration}).
 */
public final class ConfigurationConnection extends PaperCommonConnection<ServerConfigurationPacketListenerImpl>
        implements PlayerConfigurationConnection {
    private final TapChannel channel;

    ConfigurationConnection(ServerConfigurationPacketListenerImpl listener, TapChannel channel) {
        super(listener);
        this.channel = channel;
    }

    ServerConfigurationPacketListenerImpl listener() {
        return packetListener;
    }

    private static UnsupportedOperationException unsupported(String what) {
        return new UnsupportedOperationException(
                "PlayerConfigurationConnection." + what + " is not supported by the Open Bukkit Layer yet");
    }

    @Override
    public Audience getAudience() {
        return Audience.empty();
    }

    @Override
    public PlayerProfile getProfile() {
        var profile = channel.profile;
        return Bukkit.createProfile(profile.id(), profile.name());
    }

    @Override
    public void clearChat() {}

    @Override
    public void completeReconfiguration() {
        Nms.host().releaseConfiguration(channel.id);
    }

    @Override
    public void sendReportDetails(Map<String, String> details) {
        throw unsupported("sendReportDetails");
    }

    @Override
    public void sendLinks(ServerLinks links) {
        throw unsupported("sendLinks");
    }

    @Override
    public void transfer(String host, int port) {
        throw unsupported("transfer");
    }

    @Override
    public <T> T getClientOption(ClientOption<T> option) {
        throw unsupported("getClientOption");
    }

    @Override
    public String getClientBrandName() {
        return null;
    }

    @Override
    public ModList getModList() {
        return Nms.host().connectionMods(channel.id);
    }

    @Override
    public void storeCookie(NamespacedKey key, byte[] value) {
        throw unsupported("storeCookie");
    }

    @Override
    public CompletableFuture<byte[]> retrieveCookie(NamespacedKey key) {
        return CompletableFuture.failedFuture(unsupported("retrieveCookie"));
    }

    @Override
    public void sendPluginMessage(Plugin source, String channel, byte[] message) {
        packetListener.send(
                new ClientboundCustomPayloadPacket(PaperBridge.discarded(Identifier.parse(channel), message)));
    }

    @Override
    public Set<String> getListeningPluginChannels() {
        return Set.of();
    }

    @Override
    public void disconnect(Component reason) {
        packetListener.disconnect(net.minecraft.network.chat.Component.literal(
                PlainTextComponentSerializer.plainText().serialize(reason)));
    }

    @Override
    public boolean isConnected() {
        return channel.isActive();
    }

    @Override
    public boolean isTransferred() {
        return false;
    }

    @Override
    public SocketAddress getAddress() {
        return channel.remoteAddress();
    }

    @Override
    public InetSocketAddress getClientAddress() {
        return (InetSocketAddress) channel.remoteAddress();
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
