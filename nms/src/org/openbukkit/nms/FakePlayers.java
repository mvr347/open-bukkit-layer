// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.authlib.properties.Property;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

/**
 * Players a plugin made itself and placed with {@code PlayerList.placeNewPlayer} and its own
 * connection (bot plugins such as FakePlayerPlugin), as on Paper: Soulshale places them as players
 * without a client ({@code soulshale.fakeplayers}), online and in their world when the call
 * returns, and the plugin's {@code ServerPlayer} is their mirror. The plugin moves the mirror
 * itself ({@code doTick}, {@code setPos}, or its own {@code tick()}, {@link FakeActions}): its position goes to Soulshale as the client's moves at
 * the start of each tick, checked like any client's. A position Soulshale sets itself (a teleport,
 * a correction of a refused move) goes back to the mirror. The motion Soulshale gives the player
 * (a hit's knockback, {@code setVelocity}, an explosion's push) goes to the mirror and the plugin's
 * connection between ticks, as Paper's tracker sends that connection the packets at the end of the
 * tick, before the plugins' next tasks. Citizens' player NPCs come through {@code addFreshEntity},
 * not here.
 */
final class FakePlayers {
    private FakePlayers() {}

    /** Ticks a sent move may take to show in Soulshale's position before Soulshale's position counts as its own. */
    private static final int MOVE_TICKS = 3;

    private static final double EPSILON = 1.0e-6;

    /** Ticks a player Soulshale places at its world's next phase boundary may take to join (a redirect to its saved world takes two). */
    private static final int PENDING_TICKS = 20;

    /** The most motion packets Soulshale keeps for a placed player between two ticks. */
    private static final int KEPT_PACKETS = 64;

    /**
     * A placed player: what its mirror last sent ({@code x, y, z, yaw, pitch}), what Soulshale had
     * before, and the tick it was sent in.
     */
    private static final class Fake {
        final ServerPlayer player;
        final FakeActions actions;
        final double[] sent = new double[5];
        final double[] before = new double[5];
        int sentTick;
        /** A damage listener set the mirror's motion: the hurt's result goes to the mirror between ticks. */
        volatile boolean hurt;
        /** The tick ({@link Nms#ticks}) whose first motion packet echoes a hurt the mirror already took. */
        int echoAt = -1;
        /** Soulshale places it at its world's next phase boundary; the ticks waited for that. */
        volatile boolean pending;

        int waited;
        /** Removed while pending: it quits once it joined. */
        volatile boolean removed;

        Fake(ServerPlayer player) {
            this.player = player;
            this.actions = new FakeActions(player);
        }
    }

    private static final Map<UUID, Fake> FAKES = new ConcurrentHashMap<>();

    static boolean any() {
        return !FAKES.isEmpty();
    }

    static boolean is(UUID uuid) {
        return FAKES.containsKey(uuid);
    }

    /**
     * A packet a plugin feeds a placed player's listener (a bot's click, swing or attack): its
     * client's input, handled by Soulshale.
     *
     * @return false for other players
     */
    static boolean input(ServerPlayer player, net.minecraft.network.protocol.Packet<?> packet) {
        if (!placed(player)) {
            return false;
        }
        byte[] body = Nms.encode(packet);
        if (body != null) {
            Nms.host().receivePacket(player.getUUID(), body);
        }
        return true;
    }

    /** What a placed player does; null for any other player and one Soulshale has not placed yet. */
    static FakeActions actions(ServerPlayer player) {
        Fake fake = FAKES.get(player.getUUID());
        return fake != null && fake.player == player && !fake.pending ? fake.actions : null;
    }

    /** Whether {@code entity} is a placed player's mirror. */
    static boolean placed(net.minecraft.world.entity.Entity entity) {
        return entity instanceof ServerPlayer p && FAKES.get(p.getUUID()) instanceof Fake fake && fake.player == p;
    }

    /**
     * {@code PlayerList.placeNewPlayer(connection, player, cookie)} of a player that is no mirror:
     * Soulshale places it at the mirror's position in the mirror's level (its saved data wins, as
     * on joining) and fires the join event, and the player is its mirror from then on.
     *
     * @throws IllegalStateException when Soulshale cannot place it (as {@code placeNewPlayer} fails)
     */
    static void place(ServerPlayer player, Connection connection) {
        UUID uuid = player.getUUID();
        if (Mirrors.byUuid(uuid) != null) {
            throw new IllegalStateException("A player with the UUID " + uuid + " is online");
        }
        if (!(player.level() instanceof ShadowLevel level)) {
            throw new IllegalStateException("The player is in no level of this server");
        }
        // Its mirror before the join event, so the join listeners see this player.
        Mirrors.register(player, connection);
        int status;
        try {
            status = Nms.host()
                    .placeFake(
                            uuid,
                            player.getGameProfile().name(),
                            properties(player),
                            level.dimensionName(),
                            player.getX(),
                            player.getY(),
                            player.getZ(),
                            player.getYRot(),
                            player.getXRot(),
                            player.requestedViewDistance());
        } catch (RuntimeException e) {
            Mirrors.forget(player);
            throw e;
        }
        NmsHost.Player info =
                status == 0 && Mirrors.byUuid(uuid) == player ? Nms.host().player(uuid) : null;
        if (info == null && status == 0 && Mirrors.byUuid(uuid) == player) {
            // Called in an event in the middle of its world's step: the world places it at its
            // next phase boundary and it stays this mirror (placing) until then.
            Fake fake = new Fake(player);
            fake.pending = true;
            FAKES.put(uuid, fake);
            Nms.host()
                    .placing(
                            uuid,
                            player.getGameProfile().name(),
                            level.dimensionName(),
                            player.getX(),
                            player.getY(),
                            player.getZ(),
                            player.getYRot(),
                            player.getXRot());
            Nms.ticking();
            return;
        }
        Mirrors.placed(player);
        if (info == null) {
            if (status == 0) {
                // Placed, but its mirror is gone: it leaves again rather than play unseen by the plugin.
                Nms.host().removeFake(uuid);
            }
            Mirrors.forget(player);
            throw new IllegalStateException(
                    status == NmsHost.FAKE_UNSUPPORTED
                            ? "This server cannot place players of plugins"
                            : "The server did not place "
                                    + player.getGameProfile().name() + " (status " + status + ")");
        }
        Fake fake = new Fake(player);
        FAKES.put(uuid, fake);
        Mirrors.player(uuid);
        position(fake.sent, info);
        position(fake.before, info);
        Nms.ticking();
    }

    /**
     * {@code PlayerList.remove(player)} of a placed player: it quits at once (quit event, saved).
     *
     * @return false when the player is none of these
     */
    static boolean remove(ServerPlayer player) {
        UUID uuid = player.getUUID();
        Fake fake = FAKES.get(uuid);
        if (fake == null || fake.player != player) {
            return false;
        }
        if (fake.pending) {
            fake.removed = true;
            return true;
        }
        FAKES.remove(uuid, fake);
        Nms.host().removeFake(uuid);
        return true;
    }

    /**
     * A placed player is kicked: as on Paper its connection gets the disconnect packet, and closes
     * once that is sent. Whether the player leaves is the plugin's: a connection that sends
     * nothing keeps it.
     */
    static void kicked(ServerPlayer player, net.minecraft.network.chat.Component reason) {
        Connection connection = connection(player);
        if (connection == null) {
            return;
        }
        var details = new net.minecraft.network.DisconnectionDetails(reason);
        connection.send(
                new net.minecraft.network.protocol.common.ClientboundDisconnectPacket(reason),
                net.minecraft.network.PacketSendListener.thenRun(() -> connection.disconnect(details)));
        connection.setReadOnly();
    }

    /** The connection its plugin gave a placed player; null for any other player and without one. */
    static Connection connection(ServerPlayer player) {
        Connection connection = !placed(player) || player.connection == null
                ? null
                : (Connection) Fields.get(player.connection, ServerCommonPacketListenerImpl.class, "connection");
        return connection instanceof ShadowConnection ? null : connection;
    }

    /** A player left. */
    static void quit(UUID uuid) {
        FAKES.remove(uuid);
    }

    /**
     * The mirror of a placed player on a refresh: it keeps its own position while Soulshale's is
     * the one it sent, or the one before while that move is on its way; any other position is
     * Soulshale's own and the mirror takes it.
     *
     * @return false for a player that is none of these
     */
    static boolean refresh(ServerPlayer player, NmsHost.Player info) {
        Fake fake = FAKES.get(player.getUUID());
        if (fake == null || fake.player != player) {
            return false;
        }
        synchronized (fake) {
            if (same(fake.sent, info)
                    || (same(fake.before, info) && Nms.host().tickCount() - fake.sentTick < MOVE_TICKS)) {
                return true;
            }
            position(fake.sent, info);
            position(fake.before, info);
        }
        player.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
        player.setYHeadRot(info.yaw());
        return true;
    }

    /** The start of a tick: each placed player ticks, and its mirror sends its move. */
    static void tick() {
        for (Map.Entry<UUID, Fake> e : FAKES.entrySet()) {
            Fake fake = e.getValue();
            ServerPlayer p = fake.player;
            NmsHost.Player info = Mirrors.byUuid(e.getKey()) == p ? Nms.host().player(e.getKey()) : null;
            if (fake.pending && !joined(e.getKey(), fake, info)) {
                continue;
            }
            if (info == null) {
                continue;
            }
            // A teleport of Soulshale's first: a move from before it would take the player back.
            refresh(p, info);
            fake.actions.tick();
            if (FAKES.get(e.getKey()) != fake) {
                continue; // it left in its own tick
            }
            double[] now = {p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot()};
            synchronized (fake) {
                if (same(fake.sent, now)) {
                    continue;
                }
                System.arraycopy(fake.sent, 0, fake.before, 0, 5);
                System.arraycopy(now, 0, fake.sent, 0, 5);
                fake.sentTick = Nms.host().tickCount();
            }
            byte[] body = Nms.encode(new ServerboundMovePlayerPacket.PosRot(
                    now[0], now[1], now[2], (float) now[3], (float) now[4], p.onGround(), p.horizontalCollision));
            if (body != null) {
                Nms.host().receivePacket(e.getKey(), body);
                // A client ends its tick after its move: Soulshale takes one move per client tick.
                Nms.host().receivePacket(e.getKey(), tickEnd());
            }
        }
        if (!FAKES.isEmpty()) {
            Nms.host().betweenTicks(FakePlayers::betweenTicks);
        }
    }

    /**
     * A damage listener set a placed player's motion on its mirror ({@code setDeltaMovement}, as
     * bot plugins do on a hit) and Soulshale's player took it, so the hurt's knockback went on from
     * it: on Paper both are the player's own motion at once, so the mirror takes Soulshale's result
     * between ticks, before the plugins' next tasks move it.
     */
    static void hurt(ServerPlayer player) {
        if (FAKES.get(player.getUUID()) instanceof Fake fake && fake.player == player) {
            fake.hurt = true;
        }
    }

    /** Between ticks: each placed player's motion packets of this tick, and the results of hurts. */
    private static void betweenTicks() {
        int tick = Nms.ticks();
        for (Map.Entry<UUID, Fake> e : FAKES.entrySet()) {
            Fake fake = e.getValue();
            ServerPlayer p = fake.player;
            if (fake.pending || Mirrors.byUuid(e.getKey()) != p) {
                continue;
            }
            boolean moved = motion(fake, e.getKey(), tick);
            fake.actions.betweenTicks();
            if (fake.hurt) {
                fake.hurt = false;
                net.minecraft.world.phys.Vec3 v = Nms.host().velocity(e.getKey());
                if (v != null && !moved) {
                    p.setDeltaMovement(v);
                    // A hurt after the tracker (the console's): its motion goes out with the next tick's.
                    fake.echoAt = tick + 1;
                }
            }
        }
    }

    /**
     * Whether a player Soulshale places at its world's next phase boundary joined now: it is placed as by
     * {@link #place} from then on (a removal meanwhile lets it quit now); one that did not join in
     * {@link #PENDING_TICKS} is no mirror any more.
     */
    private static boolean joined(UUID uuid, Fake fake, NmsHost.Player info) {
        ServerPlayer p = fake.player;
        if (info == null) {
            if (++fake.waited > PENDING_TICKS || Mirrors.byUuid(uuid) != p) {
                FAKES.remove(uuid, fake);
                Mirrors.forget(p);
                Nms.host().placingFailed(uuid);
            }
            return false;
        }
        fake.pending = false;
        Mirrors.placed(p);
        if (fake.removed) {
            FAKES.remove(uuid, fake);
            Nms.host().removeFake(uuid);
            return false;
        }
        Mirrors.player(uuid);
        position(fake.sent, info);
        position(fake.before, info);
        return true;
    }

    /**
     * The motion Soulshale gave a placed player since the last tick: Paper sets it on the player
     * itself ({@code setDeltaMovement}, an explosion's {@code push}) and sends it to the player's
     * connection, where a bot plugin's listener moves its player by it.
     *
     * @return whether a {@code set_entity_motion} came
     */
    private static boolean motion(Fake fake, UUID uuid, int tick) {
        ServerPlayer p = fake.player;
        boolean moved = false;
        byte[] body;
        for (int i = 0; i < KEPT_PACKETS && (body = Nms.host().takeFakePacket(uuid)) != null; i++) {
            net.minecraft.network.protocol.Packet<?> packet = Nms.decode(true, body);
            if (packet instanceof ClientboundSetEntityMotionPacket m && m.id() == p.getId()) {
                moved = true;
                if (fake.echoAt == tick) {
                    // The motion of a hurt the mirror took already: Paper sends the player's motion now.
                    fake.echoAt = -1;
                    packet = new ClientboundSetEntityMotionPacket(p.getId(), p.getDeltaMovement());
                } else {
                    p.setDeltaMovement(m.movement());
                }
            } else if (packet instanceof ClientboundAddEntityMotionPacket a && a.id() == p.getId()) {
                p.push(a.impulse());
            } else {
                continue;
            }
            // Soulshale's own connection of the mirror would send it back to the host.
            if (p.connection != null
                    && !(Fields.get(p.connection, ServerCommonPacketListenerImpl.class, "connection")
                            instanceof ShadowConnection)) {
                p.connection.send(packet);
            }
        }
        return moved;
    }

    private static volatile byte[] tickEnd;

    /** The body of {@code ServerboundClientTickEndPacket}. */
    private static byte[] tickEnd() {
        byte[] body = tickEnd;
        if (body == null) {
            body = Nms.encode(net.minecraft.network.protocol.game.ServerboundClientTickEndPacket.INSTANCE);
            tickEnd = body;
        }
        return body;
    }

    private static void position(double[] out, NmsHost.Player info) {
        out[0] = info.x();
        out[1] = info.y();
        out[2] = info.z();
        out[3] = info.yaw();
        out[4] = info.pitch();
    }

    private static boolean same(double[] a, NmsHost.Player info) {
        return same(a, new double[] {info.x(), info.y(), info.z(), info.yaw(), info.pitch()});
    }

    private static boolean same(double[] a, double[] b) {
        for (int i = 0; i < 5; i++) {
            if (Math.abs(a[i] - b[i]) > EPSILON) {
                return false;
            }
        }
        return true;
    }

    /** The profile's properties as Soulshale takes them: a JSON array of {@code name}, {@code value}, {@code signature}. */
    private static String properties(ServerPlayer player) {
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        for (Property p : player.getGameProfile().properties().values()) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", p.name());
            o.addProperty("value", p.value());
            if (p.signature() != null) {
                o.addProperty("signature", p.signature());
            }
            out.add(o);
        }
        return out.isEmpty() ? "" : out.toString();
    }
}
