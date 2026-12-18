// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** An online player as a Bukkit {@link Player}. Permissions go through its {@code perm} permissible. */
public abstract class VPlayer extends VPlayerDisplay
        implements Player,
                VPlayerClient,
                VPlayerFakes,
                VPlayerMore,
                VPlayerViews,
                VPlayerDialogs,
                VPlayerBorders,
                VPlayerGaps {
    static final MethodHandle NEW = Impl.constructor(VPlayer.class, VWorld.class, UUID.class, String.class);

    /** The profile a plugin gave the player ({@code setPlayerProfile}), null for its own. */
    private volatile com.destroystokyo.paper.profile.PlayerProfile profile;

    private String displayName;
    private Component displayComponent;
    private String listName;
    private final long joined = System.currentTimeMillis();

    @SuppressWarnings("this-escape")
    protected VPlayer(VWorld world, UUID uuid, String name) {
        super(world, uuid);
        this.name = name;
        this.perm = new PermissibleBase(this);
    }

    static VPlayer create(VWorld world, UUID uuid, String name) {
        try {
            return (VPlayer) NEW.invokeExact(world, uuid, name);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    protected int worldId() {
        return currentWorld().id;
    }

    private VWorld currentWorld() {
        int id = EntityApi.worldIndex(info(), SoulPlayers.PlayerInfo.world);
        VWorld current = Layer.server.world(id);
        if (current == null) {
            throw new IllegalStateException("Player has no loaded world");
        }
        world = current;
        return current;
    }

    @Override
    public org.bukkit.World getWorld() {
        return currentWorld();
    }

    /** NMS mode: the player's last mirror ({@code CraftPlayer.getHandle()}), kept after quit. */
    volatile Object nmsHandle;

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() {
        com.destroystokyo.paper.profile.PlayerProfile own = profile;
        return own != null ? own.clone() : VProfile.create(getUniqueId(), getName());
    }

    /**
     * Paper's: the player's name and properties (its skin in {@code textures}) change for this
     * session; everyone gets its tab list entry again and sees it anew, the player itself too
     * ({@link #refresh}). The UUID stays.
     */
    @Override
    public void setPlayerProfile(com.destroystokyo.paper.profile.PlayerProfile profile) {
        applyProfile(profile, true);
    }

    /**
     * {@link #setPlayerProfile}; with {@code refresh} the player's own client also sees it anew
     * (without: a plugin that changed the profile of the player's mirror respawns it itself).
     */
    public void applyProfile(com.destroystokyo.paper.profile.PlayerProfile profile, boolean refresh) {
        VEntityKinds.notNull(profile, "Profile");
        com.google.gson.JsonArray properties = new com.google.gson.JsonArray();
        for (com.destroystokyo.paper.profile.ProfileProperty p : profile.getProperties()) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", p.getName());
            o.addProperty("value", p.getValue());
            if (p.getSignature() != null) {
                o.addProperty("signature", p.getSignature());
            }
            properties.add(o);
        }
        String newName = profile.getName() != null ? profile.getName() : name;
        var s = Native.scratch();
        Ctx.check(
                SoulPlayers.set_profile(Ctx.current(), s.uuid(uuid), s.str(newName), s.str(properties.toString())),
                "Player.setPlayerProfile");
        this.name = newName;
        this.profile = profile.clone();
        if (refresh) {
            refresh(true);
        }
    }

    /**
     * Paper's {@code CraftPlayer.refreshPlayer}: the player's own client sees the player anew,
     * with {@code respawn} as a new client player at the same place (which shows a new skin),
     * then its abilities, health, experience, inventory, effects and operator level again;
     * without, only the latter (after a plugin sent its own respawn packet).
     */
    public void refresh(boolean respawn) {
        request(
                () -> SoulPlayers.refresh(Ctx.current(), Native.scratch().uuid(uuid), respawn ? 1 : 0),
                "Player.refreshPlayer");
    }

    /**
     * Paper's {@code internalTeleport}: the server moves the player (it gets its position with
     * the server's teleport id) without a {@code PlayerTeleportEvent}.
     */
    public boolean teleportSilently(Location to) {
        return teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN, false);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getDisplayName() {
        return displayName != null ? displayName : name;
    }

    @Override
    public void setDisplayName(String name) {
        displayName = name;
        displayComponent =
                name == null ? null : LegacyComponentSerializer.legacySection().deserialize(name);
        sendDisplayName();
    }

    @Override
    public Component name() {
        return Component.text(getName());
    }

    @Override
    public Component displayName() {
        return displayComponent != null ? displayComponent : Component.text(name);
    }

    @Override
    public void displayName(Component name) {
        displayComponent = name;
        displayName =
                name == null ? null : LegacyComponentSerializer.legacySection().serialize(name);
        sendDisplayName();
    }

    /** {@code players.set_display_name}: the name the player's chat messages show (null: the name), as Paper's chat type binding. */
    private void sendDisplayName() {
        var s = Native.scratch();
        try {
            SoulPlayers.set_display_name(
                    Native.plugin,
                    s.uuid(uuid),
                    displayComponent == null
                            ? s.text("", SoulCore.text_format.PLAIN)
                            : EntityApi.json(s, Texts.json(displayComponent)));
        } catch (UnsupportedOperationException e) {
            olderServer("display names in chat");
        }
    }

    @Override
    public String getPlayerListName() {
        return listName != null ? listName : name;
    }

    @Override
    public void setPlayerListName(String name) {
        listName = name;
        sendListName(name == null ? null : Texts.legacyJson(name));
    }

    /** {@code players.set_list_name}: everyone's player list shows it (null: the name). */
    private void sendListName(String json) {
        var s = Native.scratch();
        try {
            SoulPlayers.set_list_name(
                    Native.plugin,
                    s.uuid(uuid),
                    json == null ? s.text("", SoulCore.text_format.PLAIN) : EntityApi.json(s, json));
        } catch (UnsupportedOperationException e) {
            olderServer("player list names and their order");
        }
    }

    private static final Set<String> OLDER_SERVER = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A feature the server is too old for (the layer is newer): plugins keep working, the
     * feature is not shown; the operator is told once.
     */
    static void olderServer(String what) {
        if (OLDER_SERVER.add(what)) {
            Native.log(
                    SoulCore.log_level.WARN,
                    "This server is older than the Open Bukkit Layer: " + what
                            + " set by plugins are not shown; update the server");
        }
    }

    private int listOrder;

    @Override
    public int getPlayerListOrder() {
        return listOrder;
    }

    @Override
    public void setPlayerListOrder(int order) {
        if (order < 0) {
            throw new IllegalArgumentException("order cannot be negative");
        }
        listOrder = order;
        try {
            SoulPlayers.set_list_order(Native.plugin, Native.scratch().uuid(uuid), order);
        } catch (UnsupportedOperationException e) {
            olderServer("player list names and their order");
        }
    }

    @Override
    public Component playerListName() {
        return LegacyComponentSerializer.legacySection().deserialize(getPlayerListName());
    }

    @Override
    public void playerListName(Component name) {
        listName =
                name == null ? null : LegacyComponentSerializer.legacySection().serialize(name);
        sendListName(name == null ? null : Texts.json(name));
    }

    @Override
    public EntityType getType() {
        return EntityType.PLAYER;
    }

    @Override
    public boolean isOnline() {
        return Layer.server.players.get(uuid) == this;
    }

    @Override
    public boolean isConnected() {
        return !leaving && isOnline();
    }

    @Override
    public boolean isValid() {
        return (!leaving || Events.quitting(this)) && isOnline();
    }

    @Override
    public Player getPlayer() {
        return isOnline() ? this : null;
    }

    @Override
    public boolean hasPlayedBefore() {
        long[] t = VOfflinePlayer.playTimes(uuid);
        return t != null && t[0] != 0;
    }

    @Override
    public long getFirstPlayed() {
        long[] t = VOfflinePlayer.playTimes(uuid);
        return t == null ? joined : t[1];
    }

    @Override
    public long getLastPlayed() {
        long[] t = VOfflinePlayer.playTimes(uuid);
        return t == null ? 0 : t[2];
    }

    @Override
    public long getLastLogin() {
        long[] t = VOfflinePlayer.playTimes(uuid);
        return t == null ? joined : t[3];
    }

    @Override
    public long getLastSeen() {
        return System.currentTimeMillis();
    }

    @Override
    public boolean isBanned() {
        return VOfflinePlayer.onList(SoulServer.access_list.BAN, uuid, name);
    }

    @Override
    public boolean isWhitelisted() {
        return VOfflinePlayer.whitelisted(uuid);
    }

    // ----- Plugin messages

    @Override
    public void sendPluginMessage(Plugin source, String channel, byte[] message) {
        validateOutgoing(source, channel, message);
        // As CraftPlayer: legacy names such as "BungeeCord" go out as their namespaced form.
        sendPayload(org.bukkit.plugin.messaging.StandardMessenger.validateAndCorrectChannel(channel), message);
    }

    /**
     * As Bukkit's check of an outgoing plugin message, but a channel the plugin never registered
     * is registered for it with a warning (Paper refuses the message; plugins ported from mods
     * such as TPS HUD forget it).
     */
    static void validateOutgoing(Plugin source, String channel, byte[] message) {
        var messenger = Layer.server.getMessenger();
        if (source != null
                && channel != null
                && source.isEnabled()
                && !messenger.isOutgoingChannelRegistered(source, channel)) {
            try {
                messenger.registerOutgoingPluginChannel(source, channel);
                source.getLogger()
                        .warning("sends on plugin channel " + channel + " without registering it: "
                                + "the Open Bukkit Layer registers it (Paper would refuse the message)");
            } catch (RuntimeException e) {
                // an invalid or reserved channel: the check below reports it
            }
        }
        org.bukkit.plugin.messaging.StandardMessenger.validatePluginMessage(messenger, source, channel, message);
    }

    /** Sends a custom payload (the client ignores channels it does not know). */
    void sendPayload(String channel, byte[] message) {
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(message.length, 1));
        MemorySegment.copy(message, 0, data, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, message.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(java.lang.foreign.ValueLayout.ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulCore.Bytes.len, message.length);
        SoulNetwork.send_plugin_message(Native.plugin, s.uuid(uuid), s.str(channel), bytes);
    }

    /** Tells the client the channels the server's plugins listen on ({@code minecraft:register}). */
    void registerChannels() {
        Set<String> incoming = Layer.server.getMessenger().getIncomingChannels();
        if (!incoming.isEmpty()) {
            sendPayload(
                    "minecraft:register",
                    String.join("\0", incoming).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @Override
    public Set<String> getListeningPluginChannels() {
        return Set.copyOf(channels);
    }

    @Override
    public void kickPlayer(String reason) {
        var s = Native.scratch();
        SoulPlayers.kick(
                Native.plugin, s.uuid(uuid), EntityApi.json(s, Texts.legacyJson(reason == null ? "" : reason)));
    }

    @Override
    public void kick(Component reason) {
        var s = Native.scratch();
        SoulPlayers.kick(
                Native.plugin,
                s.uuid(uuid),
                EntityApi.json(s, Texts.json(reason == null ? Component.empty() : reason)));
    }

    @Override
    public void kick() {
        kick(Component.translatable("multiplayer.disconnect.kicked"));
    }

    @Override
    public boolean performCommand(String command) {
        if (command == null) throw new IllegalArgumentException("command cannot be null");
        return Layer.server.commandMap.dispatch(this, command) || VanillaDispatch.run(this, command, true);
    }

    /** As Paper: a command line runs as the player's command, other text is said in chat. */
    @Override
    public void chat(String message) {
        if (message.startsWith("/")) {
            performCommand(message.substring(1));
            return;
        }
        if (Ctx.asyncTask()) {
            // As Paper also from an async task (InteractiveChat says a player's line from one):
            // said on the player's world, the task waits for it.
            Layer.server.scheduler.onWorldAndWait(worldId(), () -> {
                chat(message);
                return null;
            });
            return;
        }
        var s = Native.scratch();
        // as Paper: a plugin's line is a system message, which no decoration event sees
        Events.Chat.API.set(Boolean.TRUE);
        try {
            Ctx.check(SoulPlayers.chat(Ctx.current(), s.uuid(getUniqueId()), s.str(message)), "Player.chat");
        } finally {
            Events.Chat.API.remove();
        }
    }

    /** The address while online, kept for the quit handlers that ask after the player left (CraftBukkit keeps it too). */
    private volatile InetSocketAddress address;

    @Override
    public InetSocketAddress getAddress() {
        if (leaving || !isOnline()) {
            return address;
        }
        var s = Native.scratch();
        String[] text = new String[1];
        int status = Native.forEach(
                sink -> SoulPlayers.client(Native.plugin, s.uuid(uuid), sink),
                info -> text[0] = Native.string(info.asSlice(SoulPlayers.ClientInfo.address, SoulCore.Str.SIZE)));
        Ctx.check(status, "Player.getAddress");
        requireSession();
        address = text[0] == null || text[0].isEmpty() ? null : socketAddress(text[0]);
        return address;
    }

    /** An address as the server writes it ({@code ip:port}, an IPv6 address in brackets). */
    private static InetSocketAddress socketAddress(String text) {
        int colon = text.lastIndexOf(':');
        String host = text;
        int port = 0;
        if (colon > 0 && colon > text.lastIndexOf(']')) {
            host = text.substring(0, colon);
            try {
                port = Integer.parseInt(text.substring(colon + 1));
            } catch (NumberFormatException e) {
                port = 0;
            }
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return new InetSocketAddress(host, port);
    }

    // ----- Permissions

    @Override
    public boolean isPermissionSet(String name) {
        return perm.isPermissionSet(name);
    }

    @Override
    public boolean isPermissionSet(Permission p) {
        return perm.isPermissionSet(p);
    }

    @Override
    public boolean hasPermission(String name) {
        return perm.hasPermission(name);
    }

    @Override
    public boolean hasPermission(Permission p) {
        return perm.hasPermission(p);
    }

    @Override
    public PermissionAttachment addAttachment(Plugin plugin, String name, boolean value) {
        return perm.addAttachment(plugin, name, value);
    }

    @Override
    public PermissionAttachment addAttachment(Plugin plugin) {
        return perm.addAttachment(plugin);
    }

    @Override
    public PermissionAttachment addAttachment(Plugin plugin, String name, boolean value, int ticks) {
        return perm.addAttachment(plugin, name, value, ticks);
    }

    @Override
    public PermissionAttachment addAttachment(Plugin plugin, int ticks) {
        return perm.addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(PermissionAttachment attachment) {
        perm.removeAttachment(attachment);
    }

    /** The operator state the permissions were last calculated with: -1 before the first. */
    private volatile int calculatedOp = -1;

    @Override
    public void recalculatePermissions() {
        calculatedOp = isOp() ? 1 : 0;
        perm.recalculatePermissions();
    }

    /** Recalculates the permissions when the operator state changed (op, deop), as Paper does. */
    void checkOp() {
        if ((isOp() ? 1 : 0) != calculatedOp) {
            recalculatePermissions();
        }
    }

    @Override
    public Set<PermissionAttachmentInfo> getEffectivePermissions() {
        return perm.getEffectivePermissions();
    }

    @Override
    public boolean isOp() {
        if (Native.host.byteSize() == 0) {
            return false;
        }
        var s = Native.scratch();
        if (!isValid()) {
            MemorySegment out = s.alloc(4);
            Ctx.check(
                    SoulServer.access_get(
                            Native.plugin, SoulServer.access_list.OPERATOR, s.uuid(uuid), s.str(name), out),
                    "Player.isOp");
            return out.get(JAVA_INT, 0) != 0;
        }
        return info().get(JAVA_INT, SoulPlayers.PlayerInfo.op_level) >= 1;
    }

    @Override
    public void setOp(boolean value) {
        if (!isValid() && Layer.server.joining(uuid) != this) {
            throw new IllegalStateException("Player session is no longer active");
        }
        if (value != isOp()) {
            // at once and without the commands' broadcast, as Paper
            VOfflinePlayer.setOnList(SoulServer.access_list.OPERATOR, uuid, name, value, "");
        }
    }

    @Override
    public org.bukkit.Location getRespawnLocation(boolean loadLocationAndValidate) {
        return VOfflinePlayer.respawn(savedPlayer().get("respawn"), loadLocationAndValidate);
    }

    @Override
    public org.bukkit.Location getPotentialRespawnLocation() {
        return getRespawnLocation(false);
    }

    /** The status the client reported last for a resource pack, null before any. */
    volatile org.bukkit.event.player.PlayerResourcePackStatusEvent.Status resourcePackStatus;

    @Override
    public org.bukkit.event.player.PlayerResourcePackStatusEvent.Status getResourcePackStatus() {
        return resourcePackStatus;
    }

    @Override
    public String getLocale() {
        return options().locale();
    }

    @Override
    public java.util.Locale locale() {
        java.util.Locale l = net.kyori.adventure.translation.Translator.parseLocale(getLocale());
        return l == null ? java.util.Locale.US : l;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getClientOption(com.destroystokyo.paper.ClientOption<T> option) {
        return (T) options().value(option);
    }

    @Override
    public int getClientViewDistance() {
        return options().viewDistance();
    }

    /** The plugin scoreboard this player sees; null for the server's main scoreboard. */
    private VPluginScoreboard scoreboard;

    @Override
    public synchronized org.bukkit.scoreboard.Scoreboard getScoreboard() {
        return scoreboard == null ? VScoreboard.MAIN : scoreboard;
    }

    @Override
    public synchronized void setScoreboard(org.bukkit.scoreboard.Scoreboard board) {
        if (board == null) {
            throw new IllegalArgumentException("Scoreboard cannot be null");
        }
        if (!(board instanceof VPluginScoreboard) && board != VScoreboard.MAIN) {
            throw new IllegalArgumentException("Unknown scoreboard " + board);
        }
        VPluginScoreboard next = board instanceof VPluginScoreboard p ? p : null;
        if (next == scoreboard) {
            return;
        }
        if (ClientApi.on()) {
            // The host takes the old board from the player and keeps the new one.
            ClientApi.boardShow(getUniqueId(), next == null ? 0 : next.handle);
            scoreboard = next;
            return;
        }
        if (scoreboard != null) {
            scoreboard.hide(getUniqueId(), true);
        }
        scoreboard = next;
        if (next != null) {
            next.show(getUniqueId());
        }
    }

    /** The player left: its plugin scoreboard no longer sends to it. */
    synchronized void leaveScoreboard() {
        if (scoreboard != null) {
            if (!ClientApi.on()) {
                scoreboard.hide(getUniqueId(), false);
            }
            scoreboard = null;
        }
    }

    @Override
    public float getFlySpeed() {
        return (float) get(SoulEntities.prop.PLAYER_FLY_SPEED) * 2;
    }

    @Override
    public void setFlySpeed(float value) {
        if (Ctx.asyncTask()) {
            change(() -> setFlySpeed(value));
            return;
        }
        if (value < -1 || value > 1) {
            throw new IllegalArgumentException(value + " is not between -1 and 1");
        }
        if (value / 2 != get(SoulEntities.prop.PLAYER_FLY_SPEED)) {
            set(SoulEntities.prop.PLAYER_FLY_SPEED, value / 2);
        }
    }

    @Override
    public float getWalkSpeed() {
        return (float) get(SoulEntities.prop.PLAYER_WALK_SPEED) * 2;
    }

    @Override
    public void setWalkSpeed(float value) {
        if (Ctx.asyncTask()) {
            change(() -> setWalkSpeed(value));
            return;
        }
        if (value < -1 || value > 1) {
            throw new IllegalArgumentException(value + " is not between -1 and 1");
        }
        if (value / 2 != get(SoulEntities.prop.PLAYER_WALK_SPEED)) {
            set(SoulEntities.prop.PLAYER_WALK_SPEED, value / 2);
        }
    }

    @Override
    public boolean isGliding() {
        return get(SoulEntities.prop.GLIDING) != 0;
    }

    /** Vanilla's player: never swimming while flying or as a spectator. */
    @Override
    public boolean isSwimming() {
        return get(SoulEntities.prop.SWIMMING) != 0 && !isFlying() && getGameMode() != org.bukkit.GameMode.SPECTATOR;
    }

    @Override
    public boolean isSneaking() {
        return get(SoulEntities.prop.SNEAKING) != 0;
    }

    /** The client sets its own crouching again with its next input, as in Paper. */
    @Override
    public void setSneaking(boolean sneak) {
        set(SoulEntities.prop.SNEAKING, sneak ? 1 : 0);
    }

    @Override
    public boolean isSprinting() {
        return get(SoulEntities.prop.SPRINTING) != 0;
    }

    @Override
    public void setSprinting(boolean sprinting) {
        set(SoulEntities.prop.SPRINTING, sprinting ? 1 : 0);
    }

    /** A level event (Vanilla's sounds and particles of blocks and mobs) for this player only. */
    @Override
    public void playEffect(org.bukkit.Location location, org.bukkit.Effect effect, int data) {
        VParticles.send(location, effect, VParticles.effectData(effect, data), java.util.List.of(uuid));
    }

    @Override
    public <T> void playEffect(org.bukkit.Location location, org.bukkit.Effect effect, T data) {
        VParticles.send(location, effect, VParticles.effectData(effect, data), java.util.List.of(uuid));
    }

    /** Particles for this player only. */
    @Override
    public <T> void spawnParticle(
            org.bukkit.Particle particle,
            double x,
            double y,
            double z,
            int count,
            double offsetX,
            double offsetY,
            double offsetZ,
            double extra,
            double extraY,
            double extraZ,
            T data,
            boolean force,
            org.bukkit.Particle.RandomizationType randomization) {
        if (particle == null) {
            throw new IllegalArgumentException("Particle cannot be null");
        }
        VParticles.checkRandomization(randomization);
        VParticles.send(uuid, VParticles.text(particle, data), x, y, z, count, offsetX, offsetY, offsetZ, extra, force);
    }

    @Override
    public void setPlayerTime(long time, boolean relative) {
        if (Ctx.asyncTask()) {
            change(() -> setPlayerTime(time, relative));
            return;
        }
        // Plugins call this on every move (PlotMe): an unchanged time costs nothing.
        if (time == getPlayerTimeOffset() && relative == isPlayerTimeRelative()) {
            return;
        }
        set(relative ? SoulEntities.prop.PLAYER_TIME : SoulEntities.prop.PLAYER_TIME_FIXED, time);
    }

    @Override
    public boolean isPlayerTimeRelative() {
        return get(SoulEntities.prop.PLAYER_TIME_FIXED) == 0;
    }

    @Override
    public long getPlayerTimeOffset() {
        return (long) get(SoulEntities.prop.PLAYER_TIME);
    }

    @Override
    public void setPlayerWeather(org.bukkit.WeatherType type) {
        if (Ctx.asyncTask()) {
            change(() -> setPlayerWeather(type));
            return;
        }
        if (type == getPlayerWeather()) {
            return;
        }
        set(SoulEntities.prop.PLAYER_WEATHER, type == org.bukkit.WeatherType.DOWNFALL ? 2 : 1);
    }

    @Override
    public org.bukkit.WeatherType getPlayerWeather() {
        return switch ((int) get(SoulEntities.prop.PLAYER_WEATHER)) {
            case 1 -> org.bukkit.WeatherType.CLEAR;
            case 2 -> org.bukkit.WeatherType.DOWNFALL;
            default -> null;
        };
    }

    @Override
    public int getNoDamageTicks() {
        return (int) get(SoulEntities.prop.NO_DAMAGE_TICKS);
    }

    @Override
    public void setNoDamageTicks(int ticks) {
        set(SoulEntities.prop.NO_DAMAGE_TICKS, ticks);
    }

    // ----- Game state

    @Override
    public void setSleepingIgnored(boolean ignored) {
        set(SoulEntities.prop.PLAYER_SLEEPING_IGNORED, ignored ? 1 : 0);
    }

    /** Bukkit's compass target; null: the world spawn. Kept by the layer, not sent to the client. */
    private volatile org.bukkit.Location compassTarget;

    /** A block position, as Paper keeps it. */
    @Override
    public void setCompassTarget(org.bukkit.Location target) {
        compassTarget = target == null
                ? null
                : new org.bukkit.Location(
                        target.getWorld(), target.getBlockX(), target.getBlockY(), target.getBlockZ());
    }

    /** As Paper: the compass points to the world spawn of the player's join or last respawn until a plugin sets it. */
    void resetCompassTarget() {
        try {
            setCompassTarget(getWorld().getSpawnLocation());
        } catch (RuntimeException e) {
            compassTarget = null;
        }
    }

    @Override
    public org.bukkit.Location getCompassTarget() {
        org.bukkit.Location target = compassTarget;
        return target != null ? target.clone() : getWorld().getSpawnLocation();
    }

    @Override
    public boolean isSleepingIgnored() {
        return get(SoulEntities.prop.PLAYER_SLEEPING_IGNORED) != 0;
    }
    /** A player's custom name: kept here (the server has none for players; clients do not show it). */
    private volatile net.kyori.adventure.text.Component playerCustomName;

    @Override
    public net.kyori.adventure.text.Component customName() {
        return playerCustomName;
    }

    @Override
    public void customName(net.kyori.adventure.text.Component name) {
        playerCustomName = name;
    }

    @Override
    public GameMode getGameMode() {
        // players.info answers on any thread (LuckPerms reads the game mode asynchronously).
        if (!isOnline() && Layer.server.joining(uuid) == this) {
            // Before the player is in a world (pre-login, login): the mode a new player gets.
            return Bukkit.getDefaultGameMode();
        }
        Native.scratch();
        int mode = info().get(JAVA_INT, SoulPlayers.PlayerInfo.game_mode);
        return switch (mode) {
            case 1 -> GameMode.CREATIVE;
            case 2 -> GameMode.ADVENTURE;
            case 3 -> GameMode.SPECTATOR;
            case 0 -> GameMode.SURVIVAL;
            default -> throw new IllegalStateException("Unknown player game mode " + mode);
        };
    }

    @Override
    public void setGameMode(GameMode mode) {
        if (Ctx.asyncTask()) {
            change(() -> setGameMode(mode));
            return;
        }
        if (mode == null) {
            throw new IllegalArgumentException("GameMode cannot be null");
        }
        // Paper: the change event's cause is PLUGIN; a cancelled change leaves the mode, quietly.
        PlayerEvents.GAME_MODE_BY_PLUGIN.set(Boolean.TRUE);
        try {
            set(
                    SoulEntities.prop.PLAYER_GAME_MODE,
                    switch (mode) {
                        case CREATIVE -> 1;
                        case ADVENTURE -> 2;
                        case SPECTATOR -> 3;
                        default -> 0;
                    },
                    true);
        } finally {
            PlayerEvents.GAME_MODE_BY_PLUGIN.remove();
        }
    }

    @Override
    public double getHealth() {
        return get(SoulEntities.prop.HEALTH);
    }

    /** {@link #setHealthScale}: the health the client shows its hearts for (kept, not sent: the client shows real health). */
    private volatile double healthScale = 20.0;

    private volatile boolean healthScaled;

    @Override
    public double getHealthScale() {
        return healthScale;
    }

    @Override
    public void setHealthScale(double scale) {
        if (!(scale > 0)) {
            throw new IllegalArgumentException("Must be greater than 0");
        }
        healthScale = scale;
        healthScaled = true;
    }

    @Override
    public boolean isHealthScaled() {
        return healthScaled;
    }

    @Override
    public void setHealthScaled(boolean scaled) {
        healthScaled = scaled;
    }

    @Override
    public void setHealth(double health) {
        if (Ctx.asyncTask()) {
            change(() -> setHealth(health));
            return;
        }
        if (health != 0) {
            set(SoulEntities.prop.HEALTH, health);
            return;
        }
        // The death this causes comes without a hurt: Paper plays no death sound for it.
        Boolean before = SET_HEALTH_DEATH.get();
        SET_HEALTH_DEATH.set(Boolean.TRUE);
        try {
            set(SoulEntities.prop.HEALTH, health);
        } finally {
            SET_HEALTH_DEATH.set(before);
        }
    }

    /** Set while {@code setHealth(0)} kills the player. */
    static final ThreadLocal<Boolean> SET_HEALTH_DEATH = new ThreadLocal<>();

    @Override
    public int getFoodLevel() {
        return (int) get(SoulEntities.prop.PLAYER_FOOD);
    }

    @Override
    public void setFoodLevel(int value) {
        set(SoulEntities.prop.PLAYER_FOOD, value);
    }

    @Override
    public boolean getAllowFlight() {
        return get(SoulEntities.prop.PLAYER_MAY_FLY) != 0;
    }

    @Override
    public void setAllowFlight(boolean flight) {
        // Taking flight away also lands the player (the core ends the flight).
        set(SoulEntities.prop.PLAYER_MAY_FLY, flight ? 1 : 0);
    }

    @Override
    public boolean isFlying() {
        return get(SoulEntities.prop.PLAYER_FLYING) != 0;
    }

    @Override
    public void setFlying(boolean value) {
        if (Ctx.asyncTask()) {
            change(() -> setFlying(value));
            return;
        }
        if (value && !getAllowFlight()) {
            throw new IllegalArgumentException("Player is not allowed to fly (check #getAllowFlight())");
        }
        if (value != isFlying()) {
            set(SoulEntities.prop.PLAYER_FLYING, value ? 1 : 0);
        }
    }

    @Override
    public int getLevel() {
        return (int) get(SoulEntities.prop.PLAYER_XP_LEVEL);
    }

    @Override
    public float getExp() {
        return (float) get(SoulEntities.prop.PLAYER_XP_PROGRESS);
    }

    @Override
    public int getTotalExperience() {
        return (int) get(SoulEntities.prop.PLAYER_XP_TOTAL);
    }

    // ----- Teleports

    boolean localTeleport;

    @Override
    public boolean teleport(Location location) {
        return teleport(location, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    @Override
    public boolean teleport(Location location, PlayerTeleportEvent.TeleportCause cause) {
        return teleport(location, cause, true);
    }

    boolean teleport(Location location, PlayerTeleportEvent.TeleportCause cause, boolean fireEvent) {
        return teleport(location, cause, fireEvent, true);
    }

    /**
     * A world change asked for where the server cannot move the player between worlds (an event
     * handler on a world's owner): it runs at the next safe point unless a later teleport
     * replaced it; null when none waits. Only touched under the layer's lock.
     */
    private Object pendingTransfer;

    private boolean teleport(
            Location location, PlayerTeleportEvent.TeleportCause cause, boolean fireEvent, boolean mayDefer) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("location" + (location == null ? "" : ".world") + " cannot be null");
        }
        location.checkFinite();
        if (!isValid() || !(location.getWorld() instanceof VWorld target)) {
            return false;
        }
        VWorld from = currentWorld();
        Location to = location.clone();
        if (fireEvent && Events.listens(PlayerTeleportEvent.class)) {
            PlayerTeleportEvent event = new PlayerTeleportEvent(this, getLocation(), to, cause);
            if (!ApiEvents.call(event) || event.getTo() == null) {
                return false;
            }
            to = event.getTo().clone();
            if (to.getWorld() == null) {
                to.setWorld(target);
            }
            to.checkFinite();
        }
        if (!(to.getWorld() instanceof VWorld destination)
                || !isValid()
                || currentWorld() != from
                || Layer.server.world(destination.id) != destination) {
            return false;
        }
        boolean crossWorld = destination != from;
        if (crossWorld && SoulPlayers.hostMinor() < 18) {
            var s = Native.scratch();
            MemorySegment loc = s.location(destination.handle, to.getX(), to.getY(), to.getZ(), to.getYaw(), to.getPitch());
            int status = SoulPlayers.move_to(Native.plugin, s.uuid(uuid), loc);
            if (status != SoulCore.status.OK) {
                return false;
            }
            movedFrom = null;
            return true;
        }
        if (!Ctx.mine()) {
            return false;
        }
        if (!crossWorld) {
            int x = to.getBlockX() >> 4;
            int z = to.getBlockZ() >> 4;
            if (!from.isChunkLoaded(x, z) && !NativeAccess.loadChunk(from.id, x, z)) {
                return false;
            }
            if (!isValid() || currentWorld() != from || !from.isChunkLoaded(x, z)) {
                return false;
            }
        }
        Integer before = teleportId();
        if (before == null) {
            return false;
        }
        var s = Native.scratch();
        MemorySegment loc = s.location(destination.handle, to.getX(), to.getY(), to.getZ(), to.getYaw(), to.getPitch());
        boolean previous = localTeleport;
        localTeleport = true;
        try {
            int status = crossWorld
                    ? SoulPlayers.move_now(Ctx.current(), s.uuid(uuid), loc)
                    : SoulEntities.teleport(Ctx.current(), s.uuid(uuid), loc);
            if (crossWorld && status == SoulCore.status.WRONG_OWNER && mayDefer) {
                return deferTransfer(to, cause);
            }
            if (status != SoulCore.status.OK) {
                return false;
            }
        } finally {
            localTeleport = previous;
        }
        if (!crossWorld) {
            // Older hosts also return OK when a native listener cancelled the move.
            Integer after = teleportId();
            if (after == null || after < 0 || after.equals(before)) {
                return false;
            }
        }
        pendingTransfer = null;
        movedFrom = null;
        return true;
    }

    /**
     * Paper changes the world inside an event handler at once; the worlds tick in parallel here,
     * so the player moves at the next safe point (the global owner between ticks, where the
     * teleport event has already fired). Refused now where that move would be refused.
     */
    private boolean deferTransfer(Location to, PlayerTeleportEvent.TeleportCause cause) {
        if (isDead() || Math.abs(to.getX()) >= 3.0E7 || Math.abs(to.getZ()) >= 3.0E7 || Math.abs(to.getY()) >= 2.0E7) {
            return false;
        }
        Object token = new Object();
        Location target = to.clone();
        try {
            Layer.server.scheduler.onMain(() -> {
                if (pendingTransfer != token) {
                    return;
                }
                pendingTransfer = null;
                if (isValid() && !teleport(target, cause, false, false)) {
                    Layer.server
                            .getLogger()
                            .warning("The world change of " + getName() + " to "
                                    + target.getWorld().getName() + " was refused at the next tick");
                }
            });
        } catch (RuntimeException e) {
            return false;
        }
        pendingTransfer = token;
        movedFrom = null;
        return true;
    }

    private Integer teleportId() {
        var s = Native.scratch();
        MemorySegment state = s.alloc(SoulPlayers.PlayerState.SIZE);
        state.set(JAVA_INT, SoulPlayers.PlayerState.size, (int) SoulPlayers.PlayerState.SIZE);
        if (SoulPlayers.state(Ctx.current(), s.uuid(uuid), state) != SoulCore.status.OK
                || (state.get(JAVA_INT, SoulPlayers.PlayerState.flags) & SoulPlayers.player_flag.DETAILED) == 0) {
            return null;
        }
        return state.get(JAVA_INT, SoulPlayers.PlayerState.teleport_id);
    }

    /**
     * Where the player was before the movement packet whose {@code PlayerMoveEvent} runs now;
     * null outside one. As on Paper, the player's location in the event is still that one
     * (anti-cheats compare it with the event's {@code from}); the server may not have moved
     * the player's entity for earlier packets of this tick yet.
     */
    Location movedFrom;
    /** With {@link #movedFrom}: the packet's {@code onGround}, which Paper has applied already. */
    boolean movedOnGround;
    /** Where the last fired {@code PlayerMoveEvent} left the player (Paper's next {@code from}); null: none. */
    Location moveEventAt;
    /** Where the last movement packet took the player: a next move from elsewhere was moved by the server. */
    Location movePacketTo;

    @Override
    public boolean teleport(org.bukkit.entity.Entity destination) {
        return teleport(destination.getLocation());
    }

    @Override
    public boolean teleport(org.bukkit.entity.Entity destination, PlayerTeleportEvent.TeleportCause cause) {
        return teleport(destination.getLocation(), cause);
    }

    @Override
    public String toString() {
        return "CraftPlayer{name=" + name + "}";
    }

    private static volatile boolean warnedRespawnUnsupported;

    private final Player.Spigot spigot = new Player.Spigot() {
        @Override
        public void respawn() {
            if (SoulPlayers.hostMinor() < 17) {
                if (!warnedRespawnUnsupported) {
                    warnedRespawnUnsupported = true;
                    Native.log(
                            SoulCore.log_level.WARN,
                            "Player.Spigot.respawn() skipped: server players ABI is below 1.17 (set gamerule immediate_respawn true for auto-respawn).");
                }
                return;
            }
            request(
                    () -> SoulPlayers.request_respawn(
                            Ctx.current(), Native.scratch().uuid(uuid)),
                    "Player.Spigot.respawn");
        }

        @Override
        public java.util.Set<Player> getHiddenPlayers() {
            java.util.Set<Player> hidden = new java.util.HashSet<>();
            for (Player other : Layer.server.getOnlinePlayers()) {
                if (!VPlayer.this.canSee(other)) hidden.add(other);
            }
            return java.util.Set.copyOf(hidden);
        }

        @Override
        public java.net.InetSocketAddress getRawAddress() {
            return getAddress();
        }

        @Override
        public int getPing() {
            return VPlayer.this.getPing();
        }

        @Override
        public void sendMessage(net.md_5.bungee.api.chat.BaseComponent component) {
            VPlayer.this.sendMessage(Texts.bungee(component));
        }

        @Override
        public void sendMessage(net.md_5.bungee.api.chat.BaseComponent... components) {
            VPlayer.this.sendMessage(Texts.bungee(components));
        }

        @Override
        public void sendMessage(UUID sender, net.md_5.bungee.api.chat.BaseComponent component) {
            VPlayer.this.sendMessage(Texts.bungee(component));
        }

        @Override
        public void sendMessage(UUID sender, net.md_5.bungee.api.chat.BaseComponent... components) {
            VPlayer.this.sendMessage(Texts.bungee(components));
        }

        @Override
        public void sendMessage(
                net.md_5.bungee.api.ChatMessageType position, net.md_5.bungee.api.chat.BaseComponent component) {
            sendMessage(position, new net.md_5.bungee.api.chat.BaseComponent[] {component});
        }

        @Override
        public void sendMessage(
                net.md_5.bungee.api.ChatMessageType position, net.md_5.bungee.api.chat.BaseComponent... components) {
            if (position == net.md_5.bungee.api.ChatMessageType.ACTION_BAR) {
                sendActionBar(Texts.bungee(components));
            } else {
                VPlayer.this.sendMessage(Texts.bungee(components));
            }
        }

        @Override
        public void sendMessage(
                net.md_5.bungee.api.ChatMessageType position,
                UUID sender,
                net.md_5.bungee.api.chat.BaseComponent component) {
            sendMessage(position, component);
        }

        @Override
        public void sendMessage(
                net.md_5.bungee.api.ChatMessageType position,
                UUID sender,
                net.md_5.bungee.api.chat.BaseComponent... components) {
            sendMessage(position, components);
        }
    };

    @Override
    public Player.Spigot spigot() {
        return spigot;
    }
}
