// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.TickThrottler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.level.GameType;

/**
 * Mirrors: instances of Mojang's real classes ({@code ServerPlayer}, {@code Zombie}, ...) for
 * Soulshale's players and entities, created on first use and refreshed from Soulshale when a
 * plugin asks for one again (at most every {@value #REFRESH_NANOS} ns). Soulshale stays the only
 * source of truth: a mirror is a view, and what a plugin changes in it has no effect except
 * through the hand-over points (packets on its connection, blocks, kicks, and what {@link
 * EntityEdits} hands over: an entity's place, data and riding).
 */
final class Mirrors {
    private Mirrors() {}

    private static final long REFRESH_NANOS = 25_000_000L;

    private record PlayerMirror(ServerPlayer player, long[] refreshed) {}

    private static final Map<UUID, PlayerMirror> PLAYERS = new ConcurrentHashMap<>();
    private static final Map<Integer, Entity> BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, Entity> ENTITIES = new ConcurrentHashMap<>();
    /** Adopted entities whose spawn the server queued: their network id comes once it is added ({@link #numbered}). */
    private static final java.util.Set<UUID> UNNUMBERED = ConcurrentHashMap.newKeySet();
    /** The players of {@link #register} that Soulshale is placing. */
    private static final java.util.Set<UUID> PLACING = ConcurrentHashMap.newKeySet();

    /** The mirror of an online player, refreshed; null when the player is offline. */
    static ServerPlayer player(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        long now = System.nanoTime();
        if (m != null && now - m.refreshed[0] < REFRESH_NANOS) {
            return m.player;
        }
        NmsHost.Player info = Nms.host().player(uuid);
        if (info == null) {
            // A plugin's player Soulshale is placing stays its mirror until it is online.
            if (!PLACING.contains(uuid)) {
                quit(uuid);
            }
            return null;
        }
        if (m == null) {
            synchronized (Mirrors.class) {
                m = PLAYERS.get(uuid);
                if (m == null) {
                    m = new PlayerMirror(create(info), new long[1]);
                    PLAYERS.put(uuid, m);
                    add(m.player);
                }
            }
        }
        refresh(m.player, info);
        m.refreshed[0] = now;
        return m.player;
    }

    /** Forgets a player who left. */
    static void quit(UUID uuid) {
        LoginConnections.Login login = LoginConnections.forget(uuid);
        PlayerMirror m = PLAYERS.remove(uuid);
        if (m == null) {
            if (login != null) {
                login.close();
            }
            return;
        }
        ServerPlayer p = m.player;
        BY_ID.remove(p.getId(), p);
        PaperMembers.valid(p, false);
        PacketRiders.end(p);
        Nms.server().getPlayerList().getPlayers().remove(p);
        Nms.server().getPlayerList().getPlayersByUUID().remove(uuid);
        if (p.level() instanceof ShadowLevel level) {
            level.playerList().remove(p);
        }
        FakePlayers.quit(uuid);
        if (p.connection == null) {
            return;
        }
        if (p.connection instanceof ShadowListener listener) {
            listener.left();
        }
        Connection connection =
                (Connection) Fields.get(p.connection, ServerCommonPacketListenerImpl.class, "connection");
        io.netty.channel.Channel channel = connection == null
                ? null
                : (io.netty.channel.Channel) Fields.get(connection, Connection.class, "channel");
        if (connection instanceof ShadowConnection shadow) {
            shadow.left();
        }
        // A tapped one closes in Taps.quit.
        if (channel != null && !(channel instanceof TapChannel)) {
            channel.close();
        }
    }

    /**
     * A plugin's own player that Soulshale is about to place ({@link FakePlayers#place}): its
     * mirror from now on, refreshed on its next use.
     */
    static void register(ServerPlayer player, Connection connection) {
        PlayerMirror m = new PlayerMirror(player, new long[] {System.nanoTime() - 2 * REFRESH_NANOS});
        if (PLAYERS.putIfAbsent(player.getUUID(), m) != null) {
            throw new IllegalStateException("A player with the UUID " + player.getUUID() + " is online");
        }
        PLACING.add(player.getUUID());
        // Paper's placeNewPlayer gives the player its packet listener on the plugin's connection.
        if (player.connection == null) {
            ShadowListener listener = listener(player);
            if (connection != null) {
                Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", connection);
            } else {
                ShadowConnection own = new ShadowConnection(player.getUUID());
                LoginConnections.open(own, new VirtualChannel(player.getUUID(), (String) null));
                Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", own);
                own.setupInboundProtocol(Nms.serverbound(), listener);
            }
        }
        PaperMembers.valid(player, true);
        watchAttributes(player);
        ShadowAbilities.install(player);
        add(player);
    }

    /** The player of {@link #register} is placed (or not): its mirror is an online player's from now on. */
    static void placed(ServerPlayer player) {
        PLACING.remove(player.getUUID());
    }

    /** Takes back {@link #register} of a player Soulshale did not place. */
    static void forget(ServerPlayer player) {
        UUID uuid = player.getUUID();
        PLACING.remove(uuid);
        PlayerMirror m = PLAYERS.get(uuid);
        if (m == null || m.player != player || !PLAYERS.remove(uuid, m)) {
            return;
        }
        BY_ID.remove(player.getId(), player);
        PaperMembers.valid(player, false);
        Nms.server().getPlayerList().getPlayers().remove(player);
        Nms.server().getPlayerList().getPlayersByUUID().remove(uuid, player);
        if (player.level() instanceof ShadowLevel level) {
            level.playerList().remove(player);
        }
    }

    /** The next use of a player's mirror reads the player again. */
    static void stale(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        if (m != null) {
            m.refreshed[0] = System.nanoTime() - 2 * REFRESH_NANOS;
        }
    }

    static Entity byNetworkId(int id) {
        return BY_ID.get(id);
    }

    /** Whether an entity is the mirror of a player or entity (not one a plugin made for packets only). */
    static boolean isMirror(Entity e) {
        return byUuid(e.getUUID()) == e;
    }

    static Entity byUuid(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        return m != null ? m.player : ENTITIES.get(uuid);
    }

    /**
     * Has an attribute a plugin puts into a living mirror's attribute map (MythicMobs registers
     * attributes the entity's type lacks this way, then reads them through Bukkit) registered
     * on Soulshale's entity too.
     */
    @SuppressWarnings("unchecked")
    private static void watchAttributes(Entity e) {
        if (e instanceof net.minecraft.world.entity.LivingEntity living) {
            var map = living.getAttributes();
            var attributes =
                    (Map<Holder<Attribute>, AttributeInstance>) Fields.get(map, AttributeMap.class, "attributes");
            Fields.set(map, AttributeMap.class, "attributes", new WatchedAttributes(e.getUUID(), attributes));
        }
    }

    /** {@code AttributeMap.attributes} of a living mirror: a new attribute is registered on Soulshale's entity. */
    private static final class WatchedAttributes
            extends Object2ObjectOpenHashMap<Holder<Attribute>, AttributeInstance> {
        private final transient UUID entity;

        WatchedAttributes(UUID entity, Map<Holder<Attribute>, AttributeInstance> from) {
            super(from);
            this.entity = entity;
        }

        @Override
        public AttributeInstance put(Holder<Attribute> key, AttributeInstance value) {
            AttributeInstance old = super.put(key, value);
            // no entity yet: the attributes it was made with, which Soulshale's entity has
            if (old == null && entity != null) {
                key.unwrapKey()
                        .ifPresent(k -> Nms.host()
                                .registerAttribute(entity, k.identifier().toString()));
            }
            return old;
        }
    }

    /** The mirrors that exist of a level's entities and players. */
    static List<Entity> in(ShadowLevel level) {
        List<Entity> out = new java.util.ArrayList<>();
        for (Entity e : BY_ID.values()) {
            if (e.level() == level) {
                out.add(e);
            }
        }
        return out;
    }

    /** The mirror of a non-player entity; null for a type Mojang's code cannot create here. */
    static Entity entity(NmsHost.Entity info) {
        Entity e = ENTITIES.get(info.uuid());
        if (e != null && e.getId() != info.entityId() && UNNUMBERED.contains(info.uuid())) {
            renumber(e, info.entityId());
        } else if (e != null && e.getId() != info.entityId()) {
            removed(info.uuid());
            e = null;
        }
        if (e == null) {
            EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(info.type()));
            // The entity exists already: no spawn checks (they read the difficulty of a world this thread may not own).
            e = type.create(Nms.level(info.dimension()), new EntitySpawnRequest(EntitySpawnReason.LOAD, true));
            if (e == null) {
                return null;
            }
            e.setUUID(info.uuid());
            e.setId(info.entityId());
            watchAttributes(e);
            Entity old = ENTITIES.putIfAbsent(info.uuid(), e);
            if (old != null) {
                e = old;
            } else {
                BY_ID.put(info.entityId(), e);
                PaperMembers.valid(e, true);
                ShadowEntityManager.watch(e);
            }
        }
        if (e.level() instanceof ShadowLevel level && !level.dimensionName().equals(info.dimension())) {
            Fields.set(e, Entity.class, "level", Nms.level(info.dimension()));
        }
        EntityEdits.place(e, info);
        return e;
    }

    /** A mirror as the host names an entity. */
    static NmsHost.Entity info(Entity e) {
        return new NmsHost.Entity(
                e.getUUID(),
                EntityType.getKey(e.getType()).toString(),
                e.getId(),
                ((ShadowLevel) e.level()).dimensionName(),
                e.getX(),
                e.getY(),
                e.getZ(),
                e.getYRot(),
                e.getXRot());
    }

    /** An adopted entity of a queued spawn was added with its network id: its mirror takes it. */
    static void numbered(UUID uuid, int entityId) {
        Entity e = ENTITIES.get(uuid);
        if (e != null && UNNUMBERED.remove(uuid)) {
            renumber(e, entityId);
        }
    }

    private static void renumber(Entity e, int entityId) {
        BY_ID.remove(e.getId(), e);
        e.setId(entityId);
        BY_ID.put(entityId, e);
    }

    /** Forgets an entity that was removed; its riders' mirrors no longer ride it. */
    static void removed(UUID uuid) {
        UNNUMBERED.remove(uuid);
        Entity e = ENTITIES.remove(uuid);
        if (e != null) {
            BY_ID.remove(e.getId(), e);
            PaperMembers.valid(e, false);
            PacketRiders.end(e);
            for (Entity rider : e.getPassengers()) {
                Fields.set(rider, Entity.class, "vehicle", null);
            }
            Fields.set(e, Entity.class, "passengers", com.google.common.collect.ImmutableList.of());
        }
    }

    /** A plugin's entity that Soulshale spawned ({@link ShadowEntities}) becomes the mirror of the new entity. */
    static void adopt(Entity e, NmsHost.Entity info) {
        PacketRiders.adopted(e);
        BY_ID.remove(e.getId(), e);
        e.setUUID(info.uuid());
        if (info.entityId() > 0) {
            e.setId(info.entityId());
        } else {
            // A queued spawn: the plugin's own id until the server added it.
            UNNUMBERED.add(info.uuid());
        }
        ENTITIES.put(info.uuid(), e);
        BY_ID.put(e.getId(), e);
        PaperMembers.valid(e, true);
    }

    private static ServerPlayer create(NmsHost.Player info) {
        ShadowLevel level = Nms.level(info.dimension());
        ServerPlayer p = new ServerPlayer(Nms.server(), level, profile(info), ClientInformation.createDefault());
        p.setId(info.entityId());
        PaperMembers.valid(p, true);
        watchAttributes(p);
        ShadowAbilities.install(p);
        ShadowListener listener = listener(p);
        TapChannel tap = Taps.channel(info.uuid());
        if (tap != null) {
            // A tapped connection: the plugins' handlers sit on its channel since the handshake.
            Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", tap.connection);
            Fields.set(tap.connection, Connection.class, "packetListener", listener);
            return p;
        }
        // The connection of the player's login when it is listed (plugins may have added their
        // handlers to it), else one of its own.
        LoginConnections.Login login = LoginConnections.get(info.uuid());
        ShadowConnection connection = login != null ? login.connection() : new ShadowConnection(info.uuid());
        if (login == null) {
            LoginConnections.open(connection, new VirtualChannel(info.uuid(), (String) null));
        }
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", connection);
        connection.setupInboundProtocol(Nms.serverbound(), listener);
        return p;
    }

    /** A mirror's packet listener ({@code ServerPlayer.connection}), without its connection yet. */
    private static ShadowListener listener(ServerPlayer p) {
        ShadowListener listener = Fields.allocate(ShadowListener.class);
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "server", Nms.server());
        Fields.set(listener, ServerGamePacketListenerImpl.class, "player", p);
        // The spam counters a plugin may feed (InteractiveChat's detectChatRateSpam) never trip:
        // Soulshale counts the player's spam itself, and nothing ticks this listener's counters down.
        for (String counter : List.of("chatSpamThrottler", "dropSpamThrottler", "commandSpamThrottler")) {
            Fields.set(listener, ServerGamePacketListenerImpl.class, counter, new TickThrottler(0, Integer.MAX_VALUE));
        }
        p.connection = listener;
        return listener;
    }

    /**
     * The online players whose mirror's own channel has a plugin's handler (FartherViewDistance
     * adds its handlers at join, to a connection the tap did not see from its start): the tap
     * moves them to a tapped channel ({@link #tapped}).
     */
    static java.util.Set<UUID> pluginChannels() {
        java.util.Set<UUID> out = new java.util.HashSet<>();
        for (Map.Entry<UUID, PlayerMirror> e : PLAYERS.entrySet()) {
            if (pluginChannel(e.getValue())) {
                out.add(e.getKey());
            }
        }
        LoginConnections.withPluginHandlers(out);
        return out.isEmpty() ? java.util.Set.of() : out;
    }

    /** Whether the player's mirror's own channel has a plugin's handler ({@link #pluginChannels}). */
    static boolean pluginChannel(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        return m != null && pluginChannel(m);
    }

    private static boolean pluginChannel(PlayerMirror m) {
        return channel(m.player) instanceof VirtualChannel v && v.isActive() && v.pluginHandlers();
    }

    /** The tapped channel a player's mirror has; null without a mirror or when it is not tapped. */
    static TapChannel tap(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        return m != null
                        && m.player.connection != null
                        && Fields.get(m.player.connection, ServerCommonPacketListenerImpl.class, "connection")
                                instanceof TapChannel.TapConnection t
                ? t.channel
                : null;
    }

    private static io.netty.channel.Channel channel(ServerPlayer p) {
        Connection connection =
                (Connection) Fields.get(p.connection, ServerCommonPacketListenerImpl.class, "connection");
        return (io.netty.channel.Channel) Fields.get(connection, Connection.class, "channel");
    }

    /**
     * The player's connection is tapped from now on (in play): the mirror takes the tapped
     * channel's connection, and the plugins' handlers move there from its own channel.
     */
    static java.util.List<String> tapped(UUID uuid, TapChannel tap) {
        PlayerMirror m = PLAYERS.get(uuid);
        LoginConnections.Login login = LoginConnections.forget(uuid);
        VirtualChannel own;
        // What plugins send through the tapped channel waits for what they sent through the old one.
        tap.loop.hold();
        if (m != null && channel(m.player) instanceof VirtualChannel mirrored) {
            own = mirrored;
            ServerGamePacketListenerImpl listener = m.player.connection;
            Fields.set(tap.connection, Connection.class, "packetListener", listener);
            Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", tap.connection);
        } else if (m == null && login != null) {
            // No mirror yet: it takes the tapped connection when it is created.
            own = login.channel();
        } else {
            tap.loop.release();
            return java.util.List.of();
        }
        java.util.List<String> moved = own.moveHandlers(
                tap,
                task -> tap.loop.call(() -> {
                    task.run();
                    return null;
                }),
                () -> InlineLoop.onThreads(tap.loop::release));
        return moved;
    }

    /** The player's profile as the server has it: its name and properties (the skin in {@code textures}). */
    private static GameProfile profile(NmsHost.Player info) {
        ImmutableMultimap.Builder<String, Property> properties = ImmutableMultimap.builder();
        String json = Nms.host().profileProperties(info.uuid());
        if (json != null) {
            for (Property p : properties(json)) {
                properties.put(p.name(), p);
            }
        } else if (info.skinValue() != null && !info.skinValue().isEmpty()) {
            properties.put(
                    "textures",
                    info.skinSignature() == null || info.skinSignature().isEmpty()
                            ? new Property("textures", info.skinValue())
                            : new Property("textures", info.skinValue(), info.skinSignature()));
        }
        return new GameProfile(info.uuid(), info.name(), new PropertyMap(properties.build()));
    }

    private static List<Property> properties(String json) {
        List<Property> out = new java.util.ArrayList<>();
        try {
            for (com.google.gson.JsonElement e :
                    com.google.gson.JsonParser.parseString(json).getAsJsonArray()) {
                com.google.gson.JsonObject o = e.getAsJsonObject();
                com.google.gson.JsonElement sig = o.get("signature");
                out.add(new Property(
                        o.get("name").getAsString(),
                        o.get("value").getAsString(),
                        sig == null || sig.isJsonNull() ? null : sig.getAsString()));
            }
        } catch (RuntimeException e) {
            return List.of();
        }
        return out;
    }

    /**
     * The profile of an online player's mirror when its name or properties differ from the
     * server's (a skin plugin replaced them by reflection); null when they are the same or the
     * server's are unknown.
     */
    static GameProfile changedProfile(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        if (m == null) {
            return null;
        }
        GameProfile mirror = m.player.getGameProfile();
        String json = Nms.host().profileProperties(uuid);
        NmsHost.Player info = Nms.host().player(uuid);
        if (json == null || info == null) {
            return null;
        }
        java.util.Set<List<String>> server = new java.util.HashSet<>();
        for (Property p : properties(json)) {
            server.add(java.util.Arrays.asList(p.name(), p.value(), p.signature()));
        }
        java.util.Set<List<String>> own = new java.util.HashSet<>();
        for (Property p : mirror.properties().values()) {
            own.add(java.util.Arrays.asList(p.name(), p.value(), p.signature()));
        }
        return own.equals(server) && mirror.name().equals(info.name()) ? null : mirror;
    }

    private static void add(ServerPlayer p) {
        BY_ID.put(p.getId(), p);
        var list = Nms.server().getPlayerList();
        list.getPlayers().add(p);
        list.getPlayersByUUID().put(p.getUUID(), p);
        ((ShadowLevel) p.level()).playerList().add(p);
    }

    private static void refresh(ServerPlayer p, NmsHost.Player info) {
        if (!((ShadowLevel) p.level()).dimensionName().equals(info.dimension())) {
            ((ShadowLevel) p.level()).playerList().remove(p);
            ShadowLevel level = Nms.level(info.dimension());
            p.setServerLevel(level);
            level.playerList().add(p);
        }
        if (p.getId() != info.entityId()) {
            BY_ID.remove(p.getId(), p);
            p.setId(info.entityId());
            BY_ID.put(p.getId(), p);
        }
        if (!FakePlayers.refresh(p, info)) {
            p.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
            p.setYHeadRot(info.yaw());
        }
        GameType mode = GameType.byId(info.gameMode());
        if (mode != p.gameMode.getGameModeForPlayer()) {
            Fields.set(p.gameMode, ServerPlayerGameMode.class, "gameModeForPlayer", mode);
            // As Mojang's updatePlayerAbilities: menus ask it before they copy a stack to the cursor.
            p.getAbilities().instabuild = mode == GameType.CREATIVE;
        }
        Fields.setInt(p.connection, ServerCommonPacketListenerImpl.class, "latency", info.ping());
        // The client's view distance (ServerPlayer.requestedViewDistance(), as Mojang's updateOptions sets it)
        Fields.setInt(p, ServerPlayer.class, "requestedViewDistance", info.viewDistance());
        // What the client reported (its skin parts and main hand in the entity data, which GSit
        // copies to the NPC it shows lying), as Mojang's updateOptions sets it.
        if (info.client() != null && !info.client().equals(p.clientInformation())) {
            p.updateOptions(info.client());
        }
        // The shared invisible flag and the glowing tag, set past setInvisible and setGlowingTag,
        // which would hand them back to Soulshale.
        Fields.set(p, Entity.class, "hasGlowingTag", info.glowingTag());
        SynchedEntityData data = p.getEntityData();
        byte flags = data.get(SHARED_FLAGS);
        byte now = (byte) ((flags & ~(1 << FLAG_INVISIBLE | 1 << FLAG_GLOWING))
                | (info.invisible() ? 1 << FLAG_INVISIBLE : 0)
                | (info.glowingTag() ? 1 << FLAG_GLOWING : 0));
        if (now != flags) {
            data.set(SHARED_FLAGS, now);
        }
    }

    /** Mojang's {@code Entity.DATA_SHARED_FLAGS_ID} and its invisible and glowing bits. */
    @SuppressWarnings("unchecked")
    private static final EntityDataAccessor<Byte> SHARED_FLAGS =
            (EntityDataAccessor<Byte>) Fields.get(null, Entity.class, "DATA_SHARED_FLAGS_ID");

    private static final int FLAG_INVISIBLE = 5;
    private static final int FLAG_GLOWING = 6;

    /** Every online player's mirror (created where missing), as {@code PlayerList.getPlayers()} shows them. */
    static List<ServerPlayer> all() {
        for (UUID uuid : Nms.host().onlinePlayers()) {
            player(uuid);
        }
        return Nms.server().getPlayerList().getPlayers();
    }
}
