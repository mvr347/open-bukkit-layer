// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Chat messages whose listeners run on a chat thread of the server, beside its ticks. */
final class ChatBeside {
    private ChatBeside() {}

    /**
     * Whether chat may run beside the ticks (soulshale.events 1.110), on a thread of the server
     * without the layer's lock ({@link #stage}), as Paper's asynchronous chat events do.
     */
    static final boolean SUPPORTED = SoulEvents.hostMinor() >= 110;

    /** The chat message this thread handles beside the ticks, between its stages. */
    private static final ThreadLocal<Events.State> BESIDE = new ThreadLocal<>();

    /**
     * A stage of a chat message beside the ticks. Other callbacks of the layer run meanwhile, so
     * nothing here touches their state ({@link Ctx#set}, the running events of {@link Events}): the
     * listeners run as on any thread of a plugin.
     */
    static int stage(int stage, MemorySegment ctx, MemorySegment header) {
        boolean sole = stage == Events.SOLE_STAGE;
        EventPriority priority = Events.PRIORITIES[sole ? 0 : stage];
        try {
            Events.State state;
            if (priority == EventPriority.LOWEST) {
                BESIDE.remove();
                state = Events.create(header);
                boolean takes = !sole && !Events.paired(SoulEvents.EVENT_PLAYER_CHAT) && Events.take(ctx);
                if (state == null) {
                    // The player quit before its message was handled: no listener could refuse it
                    // (a mute), so nobody gets it.
                    header.reinterpret(SoulCore.EventHeader.SIZE).set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                    return SoulCore.STATUS_OK;
                }
                if (sole || takes) {
                    state.allStages();
                    return SoulCore.STATUS_OK;
                }
                BESIDE.set(state);
            } else {
                state = BESIDE.get();
                if (state == null || state.header.address() != header.address()) {
                    return SoulCore.STATUS_OK;
                }
            }
            state.run(priority);
            if (priority == EventPriority.MONITOR) {
                BESIDE.remove();
                state.done();
            }
        } catch (Throwable t) {
            BESIDE.remove();
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Event dispatch failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    /**
     * Fires a synchronous chat event and waits for its listeners: from a thread beside the ticks
     * on the main thread as soon as it is between ticks, as Paper does; a server that stops still
     * runs them. False when it did not come to that: they could not refuse the message, so
     * nobody gets it.
     */
    static boolean fireOnMain(Event event) {
        if (Ctx.primary()) {
            Layer.server.pluginManager.fire(event);
            return true;
        }
        var claimed = new AtomicBoolean();
        var ran = new CountDownLatch(1);
        Layer.server.scheduler.betweenTicks(() -> {
            if (claimed.compareAndSet(false, true)) {
                try {
                    Layer.server.pluginManager.fire(event);
                } finally {
                    ran.countDown();
                }
            }
        });
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (ran.await(50, TimeUnit.MILLISECONDS)) {
                        return true;
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                }
                if (Layer.server.isStopping() && claimed.compareAndSet(false, true)) {
                    return false;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
