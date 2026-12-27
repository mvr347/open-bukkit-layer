// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Native kinds whose subscriptions rest while no Bukkit listener could hear them (events 1.40,
 * {@code events.set_armed}): while they rest the server builds no such event, as if the layer had
 * not subscribed. A kind rests once one of its events found no listener to fire for. It is armed
 * again before a listener may hear the next one: when a plugin registers a listener (through the
 * plugin manager, or its own {@code HandlerList.register}, see {@link ListenerCalls}), and at the
 * start of every tick when its handler lists have listeners again (registrations the layer cannot
 * see). Only kinds whose Bukkit side does nothing without a listener are listed in {@link #HEARD_BY}.
 */
final class RestingEvents {
    private RestingEvents() {}

    /** Whether the server lets handlers rest (events 1.40). */
    private static final boolean SUPPORTED =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 40).equals(MemorySegment.NULL);

    /** Kinds are below this ({@code area << 8 | n}). */
    private static final int KINDS = 0x1000;

    /**
     * The kinds that may rest → the event classes whose listeners hear them: their events are
     * built for these listeners only ({@link #heard} is the check they start with).
     */
    private static final Class<?>[][] HEARD_BY = new Class<?>[KINDS][];

    static {
        HEARD_BY[SoulEvents.EVENT_ENTITY_DAMAGE] =
                new Class<?>[] {EntityDamageEvent.class, EntityDamageByEntityEvent.class};
        HEARD_BY[SoulEvents.EVENT_ENTITY_TARGET] = new Class<?>[] {EntityTargetEvent.class};
        HEARD_BY[SoulEvents.EVENT_BLOCK_FLUID_FLOW] = new Class<?>[] {BlockFromToEvent.class};
        HEARD_BY[SoulEvents.EVENT_BLOCK_IGNITE] = new Class<?>[] {BlockIgniteEvent.class};
        HEARD_BY[SoulEvents.EVENT_BLOCK_BURN] = new Class<?>[] {BlockBurnEvent.class};
        HEARD_BY[SoulEvents.EVENT_BLOCK_PHYSICS] = new Class<?>[] {BlockPhysicsEvent.class};
        HEARD_BY[SoulEvents.EVENT_BLOCK_REDSTONE] = new Class<?>[] {BlockRedstoneEvent.class};
        HEARD_BY[SoulEvents.EVENT_VEHICLE_STEER] = new Class<?>[] {org.bukkit.event.player.PlayerMoveEvent.class};
        // removals of entities the layer watches come while it rests ({@link Facades})
        HEARD_BY[SoulEvents.EVENT_ENTITY_WORLD_CHANGE] = new Class<?>[] {
            com.destroystokyo.paper.event.entity.EntityAddToWorldEvent.class,
            com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent.class,
            org.bukkit.event.entity.EntityRemoveEvent.class
        };
    }

    /** Arms ({@code on}) or rests a subscription by its handle. */
    interface Arm {
        void set(long handle, boolean on);
    }

    /** {@code events.set_armed}. */
    private static final Arm NATIVE = (handle, on) -> SoulEvents.set_armed(Native.plugin, handle, on ? 1 : 0);

    /** The handles of one kind's subscriptions (one per priority) and whether they rest. */
    static final class Kind {
        final int kind;
        private final long[] handles;
        volatile boolean resting;

        Kind(int kind, long[] handles) {
            this.kind = kind;
            this.handles = handles.clone();
        }

        /**
         * Rests the subscriptions, then asks {@code heard} again: a listener registered meanwhile
         * (its registration found them armed) arms them again at once. Whether they rest.
         */
        synchronized boolean rest(java.util.function.IntPredicate heard, Arm arm) {
            if (resting) {
                return false;
            }
            set(arm, false);
            resting = true;
            if (heard.test(kind)) {
                set(arm, true);
                resting = false;
            }
            return resting;
        }

        /** Arms resting subscriptions when {@code heard}. */
        void wake(java.util.function.IntPredicate heard, Arm arm) {
            if (resting && heard.test(kind)) {
                synchronized (this) {
                    if (resting) {
                        set(arm, true);
                        resting = false;
                    }
                }
            }
        }

        private void set(Arm arm, boolean on) {
            for (long handle : handles) {
                arm.set(handle, on);
            }
        }
    }

    /** The subscribed kinds that may rest, by kind (a stale null only keeps a kind armed). */
    private static final Kind[] BY_KIND = new Kind[KINDS];

    /** The same kinds, for the checks that go through all of them. */
    private static volatile Kind[] all = new Kind[0];

    /** Whether the tick's check runs (from the first kind that rests on). */
    private static boolean checking;

    /** Whether a listener of the kind's event classes is registered (true for a kind that never rests). */
    static boolean heard(int kind) {
        Class<?>[] classes = kind >= 0 && kind < KINDS ? HEARD_BY[kind] : null;
        if (classes == null) {
            return true;
        }
        for (Class<?> c : classes) {
            if (VPluginManager.handlers(c).getRegisteredListeners().length > 0) {
                return true;
            }
        }
        return false;
    }

    /** The layer subscribed {@code kind} with these handles: it may rest from now on. */
    static synchronized void subscribed(int kind, long[] handles) {
        if (SUPPORTED && kind >= 0 && kind < KINDS && HEARD_BY[kind] != null && BY_KIND[kind] == null) {
            Kind k = new Kind(kind, handles);
            BY_KIND[kind] = k;
            Kind[] more = java.util.Arrays.copyOf(all, all.length + 1);
            more[all.length] = k;
            all = more;
        }
    }

    /** An event of {@code kind} found no listener to fire for: rests the kind's subscriptions. */
    static void unheard(int kind) {
        Kind k = kind >= 0 && kind < KINDS ? BY_KIND[kind] : null;
        if (k != null && !k.resting && !heard(kind) && k.rest(RestingEvents::heard, NATIVE)) {
            startChecking();
        }
    }

    /** A listener was registered: arms every resting kind it (or another new one) hears. */
    static void listened() {
        for (Kind k : all) {
            k.wake(RestingEvents::heard, NATIVE);
        }
    }

    private static synchronized void startChecking() {
        if (!checking) {
            checking = true;
            Layer.server.scheduler.sync(null, RestingEvents::listened, 0, 1, VScheduler.GLOBAL);
        }
    }
}
