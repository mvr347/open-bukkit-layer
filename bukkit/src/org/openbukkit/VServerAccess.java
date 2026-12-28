// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.BanList;
import org.bukkit.OfflinePlayer;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Server methods around the access lists (bans, whitelist), the server commands that change
 * settings and the settings of server.properties the server reads.
 */
public abstract class VServerAccess extends VServerSystems {
    protected VServerAccess() {}

    /** A setting of server.properties as the server started with it; {@code fallback} without it. */
    abstract String setting(String key, String fallback);

    private boolean conductWarned;

    /**
     * Paper's {@code PlayerCodeOfConductSendEvent} of a configuring player on a server without a code of
     * conduct (with one, the event comes with the code's packet): Paper fires it without a code. A code a
     * plugin sets here is not sent; the server sends only the codes of conduct it is configured with.
     */
    void conductEvent(com.destroystokyo.paper.profile.PlayerProfile profile, java.net.InetAddress address) {
        if (!Events.listens(io.papermc.paper.event.connection.configuration.PlayerCodeOfConductSendEvent.class)
                || Boolean.parseBoolean(setting("enable-code-of-conduct", "false"))) {
            return;
        }
        var event = new io.papermc.paper.event.connection.configuration.PlayerCodeOfConductSendEvent(
                new VConfigConnection(profile, address), null);
        getPluginManager().callEvent(event);
        if (event.getCodeOfConduct() != null && !conductWarned) {
            conductWarned = true;
            getLogger()
                    .warning("A plugin set a code of conduct for joining players: it is not sent, as the server"
                            + " has no code of conduct (enable-code-of-conduct in server.properties)");
        }
    }

    private int intSetting(String key, int fallback) {
        try {
            return Integer.parseInt(setting(key, Integer.toString(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void console(String line, String what) {
        VanillaDispatch.apply(line, what);
    }

    // ----- Maps

    @Override
    public org.bukkit.map.MapView getMap(int id) {
        return VMapView.existing(id);
    }

    @Override
    public org.bukkit.map.MapView createMap(org.bukkit.World world) {
        if (world == null) {
            throw new IllegalArgumentException("World cannot be null");
        }
        return VMapView.create(world);
    }

    // ----- Ban lists and the whitelist

    @Override
    @SuppressWarnings("unchecked")
    public <T extends BanList<?>> T getBanList(BanList.Type type) {
        return (T) (type == BanList.Type.IP ? VBanList.IPS : VBanList.PROFILES);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <B extends BanList<E>, E> B getBanList(io.papermc.paper.ban.BanListType<B> type) {
        return (B) (type == io.papermc.paper.ban.BanListType.IP ? VBanList.IPS : VBanList.PROFILES);
    }

    /** An offline player object for {@code id}, with the name known from an earlier join. */
    abstract OfflinePlayer offlineObject(UUID id);

    /** The players on an access list ({@link SoulServer.access_list}). */
    final Set<OfflinePlayer> onList(int list, String what) {
        Set<UUID> ids = new LinkedHashSet<>();
        Native.scratch();
        Ctx.check(
                Native.forEach(
                        sink -> SoulServer.access_list(Native.plugin, list, sink), item -> ids.add(Native.uuid(item))),
                what);
        // As Paper: offline player objects, also for the players online
        Set<OfflinePlayer> out = new LinkedHashSet<>();
        for (UUID id : ids) {
            out.add(offlineObject(id));
        }
        return out;
    }

    @Override
    public Set<OfflinePlayer> getBannedPlayers() {
        Set<OfflinePlayer> out = new LinkedHashSet<>();
        for (var entry : VBanList.PROFILES.read()) {
            out.add(offlineObject(entry.getBanTarget().getId()));
        }
        return out;
    }

    @Override
    public Set<OfflinePlayer> getWhitelistedPlayers() {
        return onList(SoulServer.ACCESS_LIST_WHITELIST, "Server.getWhitelistedPlayers");
    }

    private static String filled(String address) {
        return VBanList.given(
                address == null || address.isBlank() ? null : address, "Address cannot be null or blank.");
    }

    @Override
    public void banIP(String address) {
        VBanList.IPS.addBan(filled(address), null, (java.util.Date) null, null);
    }

    @Override
    public void unbanIP(String address) {
        VBanList.IPS.pardon(filled(address));
    }

    @Override
    public void banIP(InetAddress address) {
        VBanList.IPS.addBan(VBanList.given(address, "Address cannot be null."), null, (java.util.Date) null, null);
    }

    @Override
    public void unbanIP(InetAddress address) {
        VBanList.IPS.pardon(VBanList.given(address, "Address cannot be null."));
    }

    /** Reads the whitelist from its file again; unlike {@code /whitelist reload} nobody is kicked. */
    @Override
    public void reloadWhitelist() {
        if (SoulServer.hostMinor() >= 13) {
            Ctx.check(SoulServer.reload_whitelist(Native.plugin), "Server.reloadWhitelist");
            return;
        }
        console("whitelist reload", "Server.reloadWhitelist");
    }

    // ----- Settings the server commands change too; those also tell the operators

    /** Unlike {@code /defaultgamemode} it leaves the players online alone, also with {@code force-gamemode}. */
    @Override
    @SuppressWarnings("deprecation")
    public void setDefaultGameMode(org.bukkit.GameMode mode) {
        if (mode == null) {
            throw new IllegalArgumentException("GameMode cannot be null");
        }
        if (Api.setting(SoulServer.SERVER_SETTING_DEFAULT_GAME_MODE, mode.getValue(), "Server.setDefaultGameMode")) {
            return;
        }
        console("defaultgamemode " + mode.name().toLowerCase(Locale.ROOT), "Server.setDefaultGameMode");
    }

    /** Minutes before idle players are kicked, kept in server.properties. */
    @Override
    public void setIdleTimeout(int minutes) {
        if (Api.setting(SoulServer.SERVER_SETTING_IDLE_TIMEOUT, minutes, "Server.setIdleTimeout")) {
            return;
        }
        console("setidletimeout " + Math.max(minutes, 0), "Server.setIdleTimeout");
    }

    @Override
    public int getIdleTimeout() {
        var out = Native.scratch().alloc(4);
        Ctx.check(SoulServer.idle_timeout(Native.plugin, out), "Server.getIdleTimeout");
        return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
    }

    /** A known player's UUID by name: online, seen before, or the offline UUID in offline mode; null otherwise. */
    @Override
    public UUID getPlayerUniqueId(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Name cannot be null");
        }
        OfflinePlayer known = getOfflinePlayerIfCached(name);
        if (known != null) {
            return known.getUniqueId();
        }
        if (Boolean.parseBoolean(setting("online-mode", "true"))) {
            return null;
        }
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    // ----- server.properties

    @Override
    public boolean getGenerateStructures() {
        return Boolean.parseBoolean(setting("generate-structures", "true"));
    }

    @Override
    public String getWorldType() {
        return setting("level-type", "minecraft:normal");
    }

    @Override
    public int getMaxWorldSize() {
        return intSetting("max-world-size", 29_999_984);
    }

    @Override
    public boolean isLoggingIPs() {
        return Boolean.parseBoolean(setting("log-ips", "true"));
    }

    @Override
    public boolean isEnforcingSecureProfiles() {
        return Boolean.parseBoolean(setting("enforce-secure-profile", "true"));
    }

    @Override
    public boolean isAcceptingTransfers() {
        return Boolean.parseBoolean(setting("accepts-transfers", "false"));
    }

    @Override
    public boolean getHideOnlinePlayers() {
        return Boolean.parseBoolean(setting("hide-online-players", "false"));
    }

    /**
     * Chained neighbour updates before the rest is skipped: the server's own rule
     * ({@code performance.simulation.max-chained-neighbor-updates}), else server.properties.
     */
    @Override
    public int getMaxChainedNeighborUpdates() {
        var s = Native.scratch();
        var rule = s.str("performance.simulation.max-chained-neighbor-updates");
        String own = Native.readString(buf -> SoulData.server_rule(Native.plugin, rule, buf));
        if (own != null) {
            try {
                return Integer.parseInt(own.strip());
            } catch (NumberFormatException e) {
                // "vanilla": server.properties
            }
        }
        return intSetting("max-chained-neighbor-updates", 1_000_000);
    }

    @Override
    public String getResourcePack() {
        return setting("resource-pack", "");
    }

    @Override
    public String getResourcePackHash() {
        return setting("resource-pack-sha1", "");
    }

    /** {@code resource-pack-prompt} (a JSON text) as legacy text. */
    @Override
    public String getResourcePackPrompt() {
        String prompt = setting("resource-pack-prompt", "");
        if (prompt.isEmpty()) {
            return "";
        }
        Component text;
        try {
            text = net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                    .deserialize(prompt);
        } catch (RuntimeException e) {
            text = Component.text(prompt);
        }
        return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                .serialize(text);
    }

    @Override
    public boolean isResourcePackRequired() {
        return Boolean.parseBoolean(setting("require-resource-pack", "false"));
    }

    /** The server's resource pack (null without one); its id is {@code resource-pack-id} or derived from the URL, as Vanilla. */
    @Override
    public org.bukkit.packs.ResourcePack getServerResourcePack() {
        String url = getResourcePack();
        if (url.isEmpty()) {
            return null;
        }
        UUID id;
        try {
            String text = setting("resource-pack-id", "");
            id = text.isEmpty() ? UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)) : UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            id = UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8));
        }
        return new Pack(id, url, getResourcePackHash(), getResourcePackPrompt(), isResourcePackRequired());
    }

    private record Pack(UUID getId, String getUrl, String getHash, String getPrompt, boolean isRequired)
            implements org.bukkit.packs.ResourcePack {}

    /** What players see when the server stops: Vanilla's translatable message, as the core sends it. */
    @Override
    public Component shutdownMessage() {
        return Component.translatable("multiplayer.disconnect.server_shutdown");
    }

    /** {@code settings.deprecated-verbose} of bukkit.yml. */
    @Override
    public org.bukkit.Warning.WarningState getWarningState() {
        return org.bukkit.Warning.WarningState.value(bukkitYml().getString("settings.deprecated-verbose", "default"));
    }

    /** {@code settings.connection-throttle} of bukkit.yml (milliseconds). */
    @Override
    public long getConnectionThrottle() {
        return bukkitYml().getLong("settings.connection-throttle", 4000);
    }

    /** {@code settings.shutdown-message} of bukkit.yml. */
    @Override
    @SuppressWarnings("deprecation")
    public String getShutdownMessage() {
        return bukkitYml().getString("settings.shutdown-message", "Server closed");
    }

    private volatile Boolean suggestPlayerNames;

    /**
     * {@code commands.suggest-player-names-when-null-tab-completions} of config/paper-global.yml
     * (Paper's default true), read once: whether a command whose tab completer returns null
     * suggests the names of online players.
     */
    @Override
    public boolean suggestPlayerNamesWhenNullTabCompletions() {
        Boolean suggest = suggestPlayerNames;
        if (suggest == null) {
            suggest = ConfigFiles.load(new java.io.File("config/paper-global.yml"))
                    .getBoolean("commands.suggest-player-names-when-null-tab-completions", true);
            suggestPlayerNames = suggest;
        }
        return suggest;
    }

    private static org.bukkit.configuration.file.YamlConfiguration bukkitYml() {
        return ConfigFiles.load(new java.io.File("bukkit.yml"));
    }
}
