// SPDX-License-Identifier: Apache-2.0
package dev.soulshale.nms;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import io.netty.channel.ChannelPipeline;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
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
 * through the hand-over points (packets on its connection, blocks, kicks).
 */
final class Mirrors {
    private Mirrors() {}

    private static final long REFRESH_NANOS = 25_000_000L;

    private record PlayerMirror(ServerPlayer player, long[] refreshed) {}

    private static final Map<UUID, PlayerMirror> PLAYERS = new ConcurrentHashMap<>();
    private static final Map<Integer, Entity> BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, Entity> ENTITIES = new ConcurrentHashMap<>();

    /** The mirror of an online player, refreshed; null when the player is offline. */
    static ServerPlayer player(UUID uuid) {
        PlayerMirror m = PLAYERS.get(uuid);
        long now = System.nanoTime();
        if (m != null && now - m.refreshed[0] < REFRESH_NANOS) {
            return m.player;
        }
        NmsHost.Player info = Nms.host().player(uuid);
        if (info == null) {
            quit(uuid);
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
        PlayerMirror m = PLAYERS.remove(uuid);
        if (m == null) {
            return;
        }
        ServerPlayer p = m.player;
        BY_ID.remove(p.getId(), p);
        Nms.server().getPlayerList().getPlayers().remove(p);
        Nms.server().getPlayerList().getPlayersByUUID().remove(uuid);
        if (p.level() instanceof ShadowLevel level) {
            level.playerList().remove(p);
        }
        Connection connection = (Connection) Fields.get(p.connection, ServerCommonPacketListenerImpl.class, "connection");
        ((io.netty.channel.Channel) Fields.get(connection, Connection.class, "channel")).close();
    }

    static Entity byNetworkId(int id) {
        return BY_ID.get(id);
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
            var attributes = (Map<Holder<Attribute>, AttributeInstance>) Fields.get(map, AttributeMap.class, "attributes");
            Fields.set(map, AttributeMap.class, "attributes", new WatchedAttributes(e.getUUID(), attributes));
        }
    }

    /** {@code AttributeMap.attributes} of a living mirror: a new attribute is registered on Soulshale's entity. */
    private static final class WatchedAttributes extends Object2ObjectOpenHashMap<Holder<Attribute>, AttributeInstance> {
        private final transient UUID entity;

        WatchedAttributes(UUID entity, Map<Holder<Attribute>, AttributeInstance> from) {
            super(from);
            this.entity = entity;
        }

        @Override
        public AttributeInstance put(Holder<Attribute> key, AttributeInstance value) {
            AttributeInstance old = super.put(key, value);
            if (old == null) {
                key.unwrapKey().ifPresent(k -> Nms.host().registerAttribute(entity, k.identifier().toString()));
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
            }
        }
        if (e.level() instanceof ShadowLevel level && !level.dimensionName().equals(info.dimension())) {
            Fields.set(e, Entity.class, "level", Nms.level(info.dimension()));
        }
        e.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
        return e;
    }

    /** Forgets an entity that was removed; its riders' mirrors no longer ride it. */
    static void removed(UUID uuid) {
        Entity e = ENTITIES.remove(uuid);
        if (e != null) {
            BY_ID.remove(e.getId(), e);
            for (Entity rider : e.getPassengers()) {
                Fields.set(rider, Entity.class, "vehicle", null);
            }
            Fields.set(e, Entity.class, "passengers", com.google.common.collect.ImmutableList.of());
        }
    }

    /** A plugin's entity that Soulshale spawned ({@link ShadowEntities}) becomes the mirror of the new entity. */
    static void adopt(Entity e, NmsHost.Entity info) {
        BY_ID.remove(e.getId(), e);
        e.setUUID(info.uuid());
        e.setId(info.entityId());
        ENTITIES.put(info.uuid(), e);
        BY_ID.put(info.entityId(), e);
    }

    private static ServerPlayer create(NmsHost.Player info) {
        ShadowLevel level = Nms.level(info.dimension());
        ServerPlayer p = new ServerPlayer(Nms.server(), level, profile(info), ClientInformation.createDefault());
        p.setId(info.entityId());
        watchAttributes(p);
        ShadowListener listener = Fields.allocate(ShadowListener.class);
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "server", Nms.server());
        Fields.set(listener, ServerGamePacketListenerImpl.class, "player", p);
        p.connection = listener;
        TapChannel tap = Taps.channel(info.uuid());
        if (tap != null) {
            // A tapped connection: the plugins' handlers sit on its channel since the handshake.
            Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", tap.connection);
            Fields.set(tap.connection, Connection.class, "packetListener", listener);
            return p;
        }
        if (Taps.isTapping()) {
            Nms.host().log(NmsHost.WARN, "Mirrors.create: no TapChannel for " + info.name()
                    + " (" + info.uuid() + "), falling back to VirtualChannel");
        }
        ShadowConnection connection = new ShadowConnection(info.uuid());
        VirtualChannel channel = new VirtualChannel(info.uuid(), null);
        ChannelPipeline pipeline = channel.pipeline();
        Connection.configureSerialization(pipeline, PacketFlow.SERVERBOUND, false, null);
        connection.configurePacketHandler(pipeline);
        VirtualChannel.loop().register(channel).syncUninterruptibly();
        // The register future completes before channelActive (which sets Connection.channel)
        // runs in the same loop task: wait for a task queued after it.
        channel.eventLoop().submit(() -> {}).syncUninterruptibly();
        connection.setupOutboundProtocol(Nms.clientbound());
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", connection);
        connection.setupInboundProtocol(Nms.serverbound(), listener);
        return p;
    }

    /**
     * The online players whose mirror's own channel has a plugin's handler (FartherViewDistance
     * adds its handlers at join, to a connection the tap did not see from its start): the tap
     * moves them to a tapped channel ({@link #tapped}).
     */
    static java.util.Set<UUID> pluginChannels() {
        java.util.Set<UUID> out = java.util.Set.of();
        for (Map.Entry<UUID, PlayerMirror> e : PLAYERS.entrySet()) {
            if (channel(e.getValue().player) instanceof VirtualChannel v && v.isActive() && v.pluginHandlers()) {
                if (out.isEmpty()) {
                    out = new java.util.HashSet<>();
                }
                out.add(e.getKey());
            }
        }
        return out;
    }

    private static io.netty.channel.Channel channel(ServerPlayer p) {
        Connection connection = (Connection) Fields.get(p.connection, ServerCommonPacketListenerImpl.class, "connection");
        return (io.netty.channel.Channel) Fields.get(connection, Connection.class, "channel");
    }

    /**
     * The player's connection is tapped from now on (in play): the mirror takes the tapped
     * channel's connection, and the plugins' handlers move there from its own channel.
     */
    static java.util.List<String> tapped(UUID uuid, TapChannel tap) {
        PlayerMirror m = PLAYERS.get(uuid);
        if (m == null || !(channel(m.player) instanceof VirtualChannel own)) {
            return java.util.List.of();
        }
        ServerGamePacketListenerImpl listener = m.player.connection;
        Fields.set(tap.connection, Connection.class, "packetListener", listener);
        Fields.set(listener, ServerCommonPacketListenerImpl.class, "connection", tap.connection);
        return own.moveHandlers(tap, task -> tap.loop.call(() -> {
            task.run();
            return null;
        }));
    }

    private static GameProfile profile(NmsHost.Player info) {
        if (info.skinValue() == null || info.skinValue().isEmpty()) {
            return new GameProfile(info.uuid(), info.name());
        }
        Property textures = info.skinSignature() == null || info.skinSignature().isEmpty()
                ? new Property("textures", info.skinValue())
                : new Property("textures", info.skinValue(), info.skinSignature());
        return new GameProfile(info.uuid(), info.name(), new PropertyMap(ImmutableMultimap.of("textures", textures)));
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
        p.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
        p.setYHeadRot(info.yaw());
        Fields.set(p.gameMode, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.byId(info.gameMode()));
        Fields.setInt(p.connection, ServerCommonPacketListenerImpl.class, "latency", info.ping());
        // The client's view distance (ServerPlayer.requestedViewDistance(), as Mojang's updateOptions sets it)
        Fields.setInt(p, ServerPlayer.class, "requestedViewDistance", info.viewDistance());
    }

    /** Every online player's mirror (created where missing), as {@code PlayerList.getPlayers()} shows them. */
    static List<ServerPlayer> all() {
        for (UUID uuid : Nms.host().onlinePlayers()) {
            player(uuid);
        }
        return Nms.server().getPlayerList().getPlayers();
    }
}
