// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketProcessor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * The shadow server's packet processor: a packet the server thread hands it runs at once, those of
 * other threads run on the server thread in the order they came, as soon as the server is between
 * ticks (on Paper in the wait for the next tick and at its start).
 *
 * <p>While plugins placed players ({@link FakePlayers}), every handler asks {@link
 * #scheduleIfPossible}: what a plugin feeds a placed player's listener (a bot's clicks) is its
 * client's input and goes to Soulshale, which handles it with the player's real inventory and
 * world.
 */
public final class ShadowPacketProcessor extends PacketProcessor {
    /** The server thread runs a packet handler at once ({@link #handleNow}). */
    private static final ThreadLocal<boolean[]> DIRECT = ThreadLocal.withInitial(() -> new boolean[1]);

    /** Whether a run of the queue is asked for that has not begun: one at a time, none while it is empty. */
    private final AtomicBoolean asked = new AtomicBoolean();

    ShadowPacketProcessor() {
        super(null);
    }

    @Override
    public boolean isSameThread() {
        boolean server = Nms.host().isServerThread();
        return server && (!FakePlayers.any() || DIRECT.get()[0]);
    }

    @Override
    public <T extends PacketListener & PacketProcessor.Handler> void scheduleIfPossible(
            T listener, Packet<? super T> packet) {
        if (listener instanceof ServerGamePacketListenerImpl game && FakePlayers.input(game.player, packet)) {
            return;
        }
        if (Nms.host().isServerThread()) {
            handleNow(listener, packet);
            return;
        }
        super.scheduleIfPossible(listener, packet);
        ask();
    }

    private void ask() {
        if (asked.compareAndSet(false, true)) {
            try {
                Nms.host().betweenTicks(this::run);
            } catch (Throwable t) {
                asked.set(false);
                throw t;
            }
        }
    }

    /** Runs the queued packets. Cleared first: a packet queued from here on is seen below or asks again. */
    private void run() {
        asked.set(false);
        try {
            directly(this::processQueuedPackets);
        } catch (Throwable t) {
            // An error the listener did not take: the packets behind it still run.
            ask();
            throw t;
        }
    }

    /** Runs Mojang's handler of a packet now, on the server thread ({@link ShadowMenus}). */
    static <T extends PacketListener> void handleNow(T listener, Packet<? super T> packet) {
        directly(() -> packet.handle(listener));
    }

    private static void directly(Runnable handler) {
        boolean[] direct = DIRECT.get();
        boolean was = direct[0];
        direct[0] = true;
        try {
            handler.run();
        } finally {
            direct[0] = was;
        }
    }
}
