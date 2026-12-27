// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulEvents;

/**
 * The native events of the areas in {@link PlayerEvents}, {@link EntityEvents},
 * {@link BlockEvents}, {@link ContainerEvents}, {@link WorldStateEvents}, {@link VehicleEvents},
 * {@link MenuEvents}, {@link PlayerMenuEvents}, {@link TradeEvents} and {@link CookEvents}: their
 * Bukkit event classes and the state that runs one native event's Bukkit events through the
 * priorities.
 */
final class EventStates {
    private EventStates() {}

    /** The native kinds of {@link BlockSystemEvents} and {@link WorldSystemEvents}. */
    private static final java.util.Set<Integer> SYSTEM_KINDS = systemKinds();

    private static java.util.Set<Integer> systemKinds() {
        Map<Class<? extends Event>, Integer> k = new HashMap<>();
        BlockSystemEvents.kinds(k);
        WorldSystemEvents.kinds(k);
        return java.util.Set.copyOf(k.values());
    }

    /** The Bukkit event classes (internal names) of these areas → native kinds. */
    static void kinds(Map<String, Integer> m) {
        Map<Class<? extends Event>, Integer> k = new HashMap<>();
        PlayerEvents.kinds(k);
        EntityEvents.kinds(k);
        BlockEvents.kinds(k);
        ContainerEvents.kinds(k);
        WorldStateEvents.kinds(k);
        BlockSystemEvents.kinds(k);
        WorldSystemEvents.kinds(k);
        LivingEvents.kinds(k);
        PlayerActionEvents.kinds(k);
        GameplayEvents.kinds(k);
        ActionEvents.kinds(k);
        ClientEvents.kinds(k);
        VehicleEvents.kinds(k);
        MenuEvents.kinds(k);
        PlayerMenuEvents.kinds(k);
        TradeEvents.kinds(k);
        CookEvents.kinds(k);
        ProtectionEvents.kinds(k);
        PaperEvents.kinds(k);
        // Last: where the server fires them, its events replace the layer's emulations above.
        ServerStateEvents.kinds(k);
        k.forEach((c, kind) -> m.put(c.getName().replace('.', '/'), kind));
    }

    /** The state of a native event of these areas; null when no listener wants it. */
    static Events.State create(int kind, MemorySegment header) {
        if (SYSTEM_KINDS.contains(kind)) {
            return BlockSystemEvents.create(kind, header);
        }
        if (kind >= SoulEvents.EVENT_CHUNK_LOAD && kind <= SoulEvents.EVENT_WORLD_UNLOAD
                || kind == SoulEvents.EVENT_STRUCTURES_LOCATE) {
            return WorldStateEvents.create(kind, header);
        }
        if (kind >= SoulEvents.EVENT_VEHICLE_CREATE && kind <= SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION
                || kind == SoulEvents.EVENT_VEHICLE_STEER) {
            return VehicleEvents.create(kind, header);
        }
        if (kind >= SoulEvents.EVENT_TAB_COMPLETE && kind <= SoulEvents.EVENT_PERMISSIONS_CHANGED
                || kind >= SoulEvents.EVENT_TICK_START && kind <= SoulEvents.EVENT_RESOURCES_RELOADED
                || kind == SoulEvents.EVENT_ENTITIES_LOAD
                || kind == SoulEvents.EVENT_ENTITIES_UNLOAD) {
            return ServerStateEvents.create(kind, header);
        }
        Events.State s = GameplayEvents.create(kind, header);
        if (s == null) {
            s = ActionEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerEvents.create(kind, header);
        }
        if (s == null) {
            s = EntityEvents.create(kind, header);
        }
        if (s == null) {
            s = BlockEvents.create(kind, header);
        }
        if (s == null) {
            s = LivingEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerActionEvents.create(kind, header);
        }
        if (s == null) {
            s = ClientEvents.create(kind, header);
        }
        if (s == null) {
            s = ContainerEvents.create(kind, header);
        }
        if (s == null) {
            s = MenuEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerMenuEvents.create(kind, header);
        }
        if (s == null) {
            s = TradeEvents.create(kind, header);
        }
        if (s == null) {
            s = ProtectionEvents.create(kind, header);
        }
        return s == null ? CookEvents.create(kind, header) : s;
    }

    /**
     * Native kinds the listened ones need as well. A Bukkit event without a handler list of its
     * own shares its parent's, so the parent's listeners get it too (as on Paper): {@code
     * PrepareInventoryResultEvent} anvils, {@code BlockCookEvent} furnaces, {@code
     * InventoryBlockStartEvent} all three starts, {@code VehicleCollisionEvent} blocks, {@code
     * InventoryClickEvent} crafts and creative slots. Menu events need the open menu (its view).
     */
    static void implied(Set<Integer> kinds) {
        if (kinds.contains(SoulEvents.EVENT_PREPARE_RESULT)) {
            kinds.add(SoulEvents.EVENT_ANVIL_PREPARE);
        }
        if (kinds.contains(SoulEvents.EVENT_CAMPFIRE_COOK)) {
            kinds.add(SoulEvents.EVENT_FURNACE_SMELT);
        }
        if (kinds.contains(SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION)) {
            kinds.add(SoulEvents.EVENT_VEHICLE_BLOCK_COLLISION);
        }
        List<Integer> starts = List.of(
                SoulEvents.EVENT_FURNACE_START_SMELT, SoulEvents.EVENT_CAMPFIRE_START, SoulEvents.EVENT_BREWING_START);
        if (starts.stream().anyMatch(kinds::contains)) {
            kinds.addAll(starts);
        }
        List<Integer> menus = List.of(
                SoulEvents.EVENT_INVENTORY_OPEN,
                SoulEvents.EVENT_INVENTORY_CLICK,
                SoulEvents.EVENT_INVENTORY_DRAG,
                SoulEvents.EVENT_INVENTORY_CLOSE,
                SoulEvents.EVENT_CRAFT_PREPARE,
                SoulEvents.EVENT_CRAFT_ITEM,
                SoulEvents.EVENT_ITEM_CRAFTED,
                SoulEvents.EVENT_ANVIL_PREPARE,
                SoulEvents.EVENT_ENCHANT_ITEM,
                SoulEvents.EVENT_PREPARE_RESULT,
                SoulEvents.EVENT_ENCHANT_PREPARE,
                SoulEvents.EVENT_INVENTORY_CREATIVE,
                SoulEvents.EVENT_TRADE_SELECT,
                SoulEvents.EVENT_PLAYER_TRADE,
                SoulEvents.EVENT_MENU_SELECT,
                SoulEvents.EVENT_BUNDLE_SELECT,
                SoulEvents.EVENT_ANVIL_DAMAGE,
                SoulEvents.EVENT_BEACON_EFFECT,
                SoulEvents.EVENT_INVENTORY_SLOT_CHANGE);
        if (menus.stream().anyMatch(kinds::contains)) {
            kinds.addAll(List.of(
                    SoulEvents.EVENT_INVENTORY_OPEN,
                    SoulEvents.EVENT_INVENTORY_CLOSE,
                    SoulEvents.EVENT_INVENTORY_CLICK,
                    SoulEvents.EVENT_CRAFT_ITEM,
                    SoulEvents.EVENT_INVENTORY_CREATIVE));
        }
    }

    /** Whether any of the classes has a listener. */
    @SafeVarargs
    static boolean listens(Class<? extends Event>... types) {
        for (Class<? extends Event> t : types) {
            if (Events.listens(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bukkit events of one native event, called in order at each priority; any cancelled one
     * cancels the native event. {@code after} writes the other changes back after each stage
     * before {@code MONITOR}.
     */
    static final class Fire extends Events.State {
        private final List<Event> events;
        /** Whether any of the events can be cancelled (their state is written back after each stage). */
        private boolean cancellable;

        private final Runnable after;
        /** What {@link #shares} names, written after each stage before {@code MONITOR}; null for none. */
        private List<Shared<?>> written;

        private Runnable done;
        /** Whether an event after a cancelled one is not fired any further (Paper fires it only after one that went through). */
        private boolean chain;
        /** Whether the layer alone fires the events one after the other, each through all its priorities, as Paper calls them. */
        private boolean inTurn;

        private Runnable takenBack;
        /** Runs on each event right before its first listener. */
        private java.util.function.Consumer<Event> begin;
        /** How many of the events {@link #begin} is done with. */
        private int begun;

        private java.util.function.Predicate<Event> stops;

        private boolean apart;
        /** Whether the last cancellable event alone decides (it starts with the state of those before it). */
        private boolean lastDecides;

        Fire(MemorySegment header, List<Event> events, Runnable after) {
            super(header);
            this.events = events;
            this.after = after;
            boolean any = false;
            for (Event e : events) {
                if (e instanceof Cancellable c) {
                    c.setCancelled(cancelled());
                    any = true;
                }
            }
            this.cancellable = any;
        }

        static Fire of(MemorySegment header, Event event) {
            return event == null ? null : new Fire(header, List.of(event), null);
        }

        static Fire of(MemorySegment header, Event event, Runnable after) {
            return event == null ? null : new Fire(header, List.of(event), after);
        }

        /** The events as a chain: one is fired only while those before it are not cancelled. */
        Fire chain() {
            this.chain = true;
            return this;
        }

        /**
         * The events one after the other where the layer has every stage ({@link #allStages}):
         * each goes through all its priorities before the next starts, as Paper calls them
         * (a handler of the last sees what the handlers of the first did, and its own changes
         * come after their monitors).
         */
        Fire inTurn() {
            this.inTurn = true;
            return this;
        }

        /** The last cancellable event decides whether the action is cancelled, as Paper's hit after its collide event. */
        Fire lastDecides() {
            this.lastDecides = true;
            return this;
        }

        /** {@link #follow} for a value {@code after} writes back. */
        Fire follows(java.lang.foreign.ValueLayout layout, long at, java.util.function.DoubleConsumer set) {
            follow(header, layout, at, set);
            return this;
        }

        /** {@link #follows} for a yes or no. */
        Fire followsFlag(long at, java.util.function.Consumer<Boolean> set) {
            return follows(java.lang.foreign.ValueLayout.JAVA_INT, at, v -> set.accept(v != 0));
        }

        /** {@link #share}, written back after each stage. */
        Fire shares(Shared<?> value) {
            if (written == null) {
                written = new java.util.ArrayList<>(2);
            }
            written.add(share(value));
            return this;
        }

        /** The events each speak for a part of the action: one that is cancelled leaves the others and the header. */
        Fire apart() {
            this.apart = true;
            return this;
        }

        /** Paper ignores whether these events are cancelled: the header keeps what other plugins of the server say. */
        Fire cancelsNothing() {
            this.cancellable = false;
            return this;
        }

        /** Runs {@code taken} when another plugin of the server took a cancelling back. */
        Fire onTakenBack(Runnable taken) {
            this.takenBack = taken;
            return this;
        }

        /** Runs {@code begin} on each event of a chain right before its first listener, after all those before it. */
        Fire beginning(java.util.function.Consumer<Event> begin) {
            this.begin = begin;
            return this;
        }

        private void begin(int index) {
            if (begin != null && index >= begun) {
                begun = index + 1;
                begin.accept(events.get(index));
            }
        }

        /** Ends a chain after an event for which {@code stops} holds: the action is cancelled and none after it is fired. */
        Fire stopping(java.util.function.Predicate<Event> stops) {
            this.stops = stops;
            return this;
        }

        /** Runs {@code done} after the {@code MONITOR} stage. */
        Fire then(Runnable done) {
            this.done = done;
            return this;
        }

        @Override
        void done() {
            if (done != null) {
                done.run();
            }
        }

        /**
         * One event without write-backs between stages: one pass over its listeners, which
         * its handler list keeps in priority order (as Paper calls them); whether it is
         * cancelled is written back before the first {@code MONITOR} listener.
         */
        @Override
        void allStages() {
            if (inTurn && after == null && written == null && events.size() > 1) {
                boolean cancelled = false;
                for (int i = 0; i < events.size(); i++) {
                    if (chain && cancelled) {
                        break;
                    }
                    begin(i);
                    Event e = events.get(i);
                    if (cancelled && e instanceof Cancellable c && !c.isCancelled()) {
                        c.setCancelled(true);
                    }
                    for (RegisteredListener l : e.getHandlers().getRegisteredListeners()) {
                        VPluginManager.callListener(e, l);
                    }
                    cancelled = next(cancelled, e);
                }
                if (cancellable) {
                    cancel(cancelled);
                }
                done();
                return;
            }
            if (events.size() != 1 || after != null || written != null) {
                super.allStages();
                return;
            }
            Event e = events.get(0);
            boolean written = !cancellable;
            for (RegisteredListener l : e.getHandlers().getRegisteredListeners()) {
                if (!written && l.getPriority() == EventPriority.MONITOR) {
                    cancel(((Cancellable) e).isCancelled());
                    written = true;
                }
                VPluginManager.callListener(e, l);
            }
            if (!written) {
                cancel(((Cancellable) e).isCancelled());
            }
            done();
        }

        @Override
        void adopt(boolean cancelled) {
            for (Event e : events) {
                if (e instanceof Cancellable c) {
                    c.setCancelled(cancelled);
                }
            }
            if (!cancelled) {
                begun = events.size();
            }
            if (!cancelled && takenBack != null) {
                takenBack.run();
            }
        }

        /** Whether the events up to {@code e} cancel the action. */
        private boolean next(boolean cancelled, Event e) {
            if (!(e instanceof Cancellable c)) {
                return cancelled;
            }
            return (cancelled && !lastDecides) || c.isCancelled() || stops != null && stops.test(e);
        }

        @Override
        void stage(EventPriority p) {
            if (apart) {
                for (Event e : events) {
                    Layer.server.pluginManager.call(e, p);
                }
                if (p != EventPriority.MONITOR) {
                    after.run();
                }
                return;
            }
            boolean cancelled = false;
            for (int i = 0; i < events.size(); i++) {
                if (chain && cancelled) {
                    break;
                }
                begin(i);
                Event e = events.get(i);
                // Only a change: cancelling a pickup again would reset its animation.
                if (cancelled && e instanceof Cancellable c && !c.isCancelled()) {
                    c.setCancelled(true);
                }
                Layer.server.pluginManager.call(e, p);
                cancelled = next(cancelled, e);
            }
            if (p != EventPriority.MONITOR) {
                if (cancellable) {
                    cancel(cancelled);
                }
                if (after != null) {
                    after.run();
                }
                if (written != null) {
                    for (Shared<?> s : written) s.write();
                }
            }
        }
    }
}
