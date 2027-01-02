// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleConsumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Native events → Bukkit events. Every native kind some plugin may listen to is subscribed once
 * per Bukkit priority, so Bukkit listeners interleave with native plugins: the listeners of
 * {@code LOWEST} run at the native {@code LOWEST} stage, and so on. The Bukkit event objects of one
 * native event live from its first stage to its {@code MONITOR} stage; after each stage the
 * changes (cancelled, texts, locations) are written back into the native event.
 */
final class Events {
    private Events() {}

    /** Bukkit event class (internal name) → native kind. */
    static final Map<String, Integer> KINDS = WorldEvents.withKinds(
            Map.entry("org/bukkit/event/player/PlayerJoinEvent", SoulEvents.EVENT_PLAYER_JOIN),
            Map.entry("org/bukkit/event/player/PlayerQuitEvent", SoulEvents.EVENT_PLAYER_LEAVE),
            Map.entry("org/bukkit/event/block/BlockBreakEvent", SoulEvents.EVENT_BLOCK_BREAK),
            Map.entry("org/bukkit/event/player/AsyncPlayerPreLoginEvent", PreLogin.KIND),
            Map.entry("com/destroystokyo/paper/event/player/PlayerHandshakeEvent", PreLogin.KIND),
            Map.entry("org/bukkit/event/player/PlayerLoginEvent", SoulEvents.EVENT_PLAYER_LOGIN),
            Map.entry("io/papermc/paper/event/player/PlayerServerFullCheckEvent", SoulEvents.EVENT_PLAYER_LOGIN),
            Map.entry(
                    "io/papermc/paper/event/connection/configuration/AsyncPlayerConnectionConfigureEvent",
                    SoulEvents.EVENT_PLAYER_LOGIN),
            Map.entry("org/bukkit/event/player/AsyncPlayerChatEvent", SoulEvents.EVENT_PLAYER_CHAT),
            Map.entry("io/papermc/paper/event/player/AsyncChatEvent", SoulEvents.EVENT_PLAYER_CHAT),
            Map.entry("io/papermc/paper/event/player/ChatEvent", SoulEvents.EVENT_PLAYER_CHAT),
            Map.entry("io/papermc/paper/event/player/AsyncChatDecorateEvent", SoulEvents.EVENT_PLAYER_CHAT),
            Map.entry("org/bukkit/event/player/PlayerChatEvent", SoulEvents.EVENT_PLAYER_CHAT),
            Map.entry("org/bukkit/event/player/PlayerCommandPreprocessEvent", SoulEvents.EVENT_PLAYER_COMMAND),
            Map.entry("io/papermc/paper/event/player/AsyncChatCommandDecorateEvent", ClientEvents.decorateKind()),
            Map.entry("org/bukkit/event/player/PlayerTeleportEvent", SoulEvents.EVENT_PLAYER_TELEPORT),
            Map.entry("org/bukkit/event/player/PlayerRespawnEvent", RespawnEvents.KIND),
            Map.entry("com/destroystokyo/paper/event/player/PlayerPostRespawnEvent", SoulEvents.EVENT_PLAYER_RESPAWN),
            Map.entry("org/bukkit/event/entity/ArrowBodyCountChangeEvent", SoulEvents.EVENT_PLAYER_RESPAWN),
            Map.entry("org/bukkit/event/player/PlayerChangedWorldEvent", SoulEvents.EVENT_PLAYER_CHANGE_WORLD),
            Map.entry("org/bukkit/event/world/AsyncStructureSpawnEvent", StructureEvents.KIND),
            Map.entry("org/bukkit/event/world/AsyncStructureGenerateEvent", StructureEvents.KIND));

    /**
     * Event classes that need a second native kind besides {@link #KINDS}: {@code
     * ArrowBodyCountChangeEvent} comes with the respawn and from the server's stuck arrows
     * (events 1.38; an older server never fires that action), {@code BlockExpEvent} is also what its
     * listeners get of a {@code FurnaceExtractEvent}, {@code ServerCommandEvent} comes from
     * the console and from command blocks (events 1.39), {@code PlayerChangedWorldEvent} also
     * from a respawn in another world.
     */
    static final Map<String, Integer> ALSO = Map.of(
            "org/bukkit/event/entity/ArrowBodyCountChangeEvent", SoulEvents.EVENT_GAMEPLAY_ACTION,
            "org/bukkit/event/entity/PotionSplashEvent", SoulEvents.EVENT_POTION_WATER_SPLASH,
            "org/bukkit/event/block/BlockExpEvent", SoulEvents.EVENT_FURNACE_EXTRACT,
            "org/bukkit/event/server/ServerCommandEvent", SoulEvents.EVENT_BLOCK_COMMAND,
            "org/bukkit/event/player/PlayerChangedWorldEvent", SoulEvents.EVENT_PLAYER_RESPAWN);

    /** Adds the native kinds of the event class {@code internalName} to {@code kinds}. */
    static void kindsOf(String internalName, Set<Integer> kinds) {
        Integer kind = KINDS.get(internalName);
        if (kind != null) {
            kinds.add(kind);
            Integer also = ALSO.get(internalName);
            if (also != null) {
                kinds.add(also);
            }
        }
    }

    /** True while listeners of an event run whose menu the server holds: their menu changes wait a tick. */
    static boolean inMenuEvent;

    /** How many native events are being dispatched right now (nested events count each). */
    static int depth;

    /** Kinds subscribed (at load, and later for listeners registered at run time). */
    static final Set<Integer> subscribed = ConcurrentHashMap.newKeySet();

    private static final Set<Class<?>> warned = ConcurrentHashMap.newKeySet();

    /** Whether the server takes subscriptions after load (events 1.14), from any thread. */
    private static final boolean LATE =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 14).equals(MemorySegment.NULL);

    /** Whether the kinds found at load are subscribed: later listeners subscribe their own kind. */
    private static volatile boolean started;

    static final EventPriority[] PRIORITIES = EventPriority.values();

    /**
     * All native memory, for reads at absolute addresses: the hot event paths read their records
     * through it instead of a new segment per record and call.
     */
    static final MemorySegment ALL = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);

    /**
     * Whether the server lets a handler take the rest of its dispatch (events 1.28): when no
     * other plugin's handler comes after it, the first stage runs all six at once, one upcall
     * instead of six.
     */
    private static final boolean TAKES =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 28).equals(MemorySegment.NULL);

    /**
     * Whether the server delivers the neighbour {@code BLOCK_PHYSICS} events of one block
     * change in one call (events 1.29, {@link BlockSystemEvents#physicsBatch}).
     */
    private static final boolean BATCHES =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 29).equals(MemorySegment.NULL);

    /**
     * Whether the server hands a batch to the layer's first {@code BLOCK_PHYSICS} handler only
     * (events 1.36, {@code subscribe_flag.BATCH_ONCE}): that handler runs every stage, without
     * taking the rest of the dispatch through {@link #take}.
     */
    private static final boolean BATCH_ONCE =
            BATCHES && !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 36).equals(MemorySegment.NULL);

    /**
     * Whether the server runs a {@code subscribe_flag.SOLE} handler only where it takes the rest of
     * its dispatch (events 1.42): the first stage of a kind is subscribed twice, {@code SOLE} and
     * {@code NOT_SOLE}, and the one that runs tells whether it runs all six, without a
     * {@link #take} per event.
     */
    private static final boolean SOLE =
            TAKES && !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 42).equals(MemorySegment.NULL);

    /** The user value of the {@code SOLE} first stage (the others pass their priority's ordinal). */
    static final int SOLE_STAGE = PRIORITIES.length;

    /** The user value of the stage after every handler of the server ({@link Stages#ends}). */
    private static final int END_STAGE = SOLE_STAGE + 1;

    /** Whether a kind's first stage is subscribed as a {@link #SOLE} pair (not the physics batches). */
    static boolean paired(int kind) {
        return SOLE && !(kind == SoulEvents.EVENT_BLOCK_PHYSICS && BATCHES);
    }

    /** Events the layer fires itself, without a native event of their own. */
    private static final Set<Class<?>> LAYER_FIRED = Set.of(
            org.bukkit.event.world.WorldInitEvent.class,
            org.bukkit.event.world.WorldLoadEvent.class,
            org.bukkit.event.player.PlayerRegisterChannelEvent.class,
            org.bukkit.event.player.PlayerUnregisterChannelEvent.class,
            com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.class,
            io.papermc.paper.threadedregions.RegionizedServerInitEvent.class,
            com.destroystokyo.paper.event.server.ServerTickStartEvent.class,
            com.destroystokyo.paper.event.server.ServerTickEndEvent.class);

    /**
     * A plugin registered a listener: subscribes its native event when no plugin jar named it at
     * load (a class first used at run time), or warns once where the server cannot do that.
     */
    static void listened(Class<?> type) {
        ServerTicks.listened(type);
        RestingEvents.listened();
        Integer kind = KINDS.get(type.getName().replace('.', '/'));
        if (kind != null && LATE && started && !subscribed.contains(kind)) {
            subscribeLate(kind);
        }
        Integer also = ALSO.get(type.getName().replace('.', '/'));
        if (also != null && LATE && started && !subscribed.contains(also)) {
            subscribeLate(also);
        }
        if (kind != null && !subscribed.contains(kind) && warned.add(type)) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    type.getSimpleName() + " listeners registered at run time get no events: "
                            + "the event was not found in any plugin jar at load");
        } else if (kind == null
                && !ServerPackets.CLASSES.contains(type.getName().replace('.', '/'))
                && !ClientEvents.FIRED.contains(type)
                && warned.add(type)
                && !type.getName().startsWith("org.bukkit.event.server")
                && !LAYER_FIRED.contains(type)
                && (type.getName().startsWith("org.bukkit.")
                        || type.getName().startsWith("io.papermc.")
                        || type.getName().startsWith("com.destroystokyo."))) {
            // A protection plugin that relies on an event that never comes protects nothing.
            boolean protection =
                    PROTECTION.contains(type.getName()) || type.getName().startsWith("org.bukkit.event.hanging.");
            Native.log(
                    protection ? SoulCore.LOG_LEVEL_WARN : SoulCore.LOG_LEVEL_DEBUG,
                    "Event " + type.getName() + " is not delivered by the server yet"
                            + (protection ? ": what a plugin protects with it stays open" : ""));
            undelivered++;
        }
    }

    /** Events protection plugins rely on: when one is not delivered, the warning says so. */
    private static final Set<String> PROTECTION = Set.of(
            "org.bukkit.event.player.PlayerPickupArrowEvent",
            "org.bukkit.event.block.BlockDropItemEvent",
            "org.bukkit.event.player.PlayerHarvestBlockEvent",
            "org.bukkit.event.entity.AreaEffectCloudApplyEvent",
            "org.bukkit.event.entity.EntityInteractEvent",
            "org.bukkit.event.player.PlayerEditBookEvent",
            "org.bukkit.event.player.PlayerBucketEntityEvent",
            "org.bukkit.event.entity.EntityPlaceEvent",
            "org.bukkit.event.player.PlayerArmorStandManipulateEvent",
            "org.bukkit.event.player.PlayerDropItemEvent",
            "org.bukkit.event.entity.LingeringPotionSplashEvent",
            "io.papermc.paper.event.player.PlayerOpenSignEvent");

    /** How many event classes plugins listen to that the layer does not deliver (names at debug level). */
    private static int undelivered;

    /** Once the plugins are enabled: one line for the events they listen to that never come. */
    static void reportUndelivered() {
        if (undelivered > 0) {
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    undelivered + " event type(s) the plugins listen to are not delivered by "
                            + "the server yet (names at debug level)");
            undelivered = 0;
        }
    }

    /** Subscribes a kind the layer needs itself (not a listener) once the plugins are loaded; whether it is subscribed. */
    static boolean need(int kind) {
        if (!subscribed.contains(kind) && LATE && started) {
            subscribeLate(kind);
        }
        return subscribed.contains(kind);
    }

    /** Subscribes a kind (and the kinds it implies) after load. */
    private static synchronized void subscribeLate(int kind) {
        Set<Integer> kinds = new HashSet<>(Set.of(kind));
        WorldEvents.implied(kinds);
        kinds.removeAll(subscribed);
        subscribe(kinds);
    }

    /**
     * Subscribes the kinds once per Bukkit priority, {@code MONITOR} first: a native event fired
     * on another thread while a late subscription is under way never sees a {@code LOWEST} stage
     * (which creates the Bukkit side) without its {@code MONITOR} stage (which ends it). With
     * {@link #SOLE} the first stage is also subscribed as {@code SOLE}, before all of them.
     */
    static synchronized void subscribe(Set<Integer> kinds) {
        started = true;
        var upcall = Native.upcall(Events.class, "event", SoulEvents.Fn.EventFn);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            MemorySegment out = arena.allocate(JAVA_LONG);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            // Events fired by a plugin's own action (spawning, an explosion) reach the listeners
            // at once, nested, as in Bukkit.
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_NESTED);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, upcall);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            kinds:
            for (int kind : kinds) {
                if (kind == SoulEvents.EVENT_PLAYER_PRE_LOGIN && PreLogin.SUPPORTED) {
                    if (PreLogin.subscribe()) {
                        subscribed.add(kind);
                    }
                    continue;
                }
                if (kind == StructureEvents.KIND) {
                    if (StructureEvents.subscribe()) {
                        subscribed.add(kind);
                    }
                    continue;
                }
                spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, kind);
                int flags = kind == SoulEvents.EVENT_BLOCK_PHYSICS && BATCHES
                        ? SoulEvents.SUBSCRIBE_FLAG_NESTED
                                | SoulEvents.SUBSCRIBE_FLAG_BATCH
                                | (BATCH_ONCE ? SoulEvents.SUBSCRIBE_FLAG_BATCH_ONCE : 0)
                                | BlockSystemEvents.BATCH_STOPS
                        : kind == SoulEvents.EVENT_PLAYER_CHAT && ChatBeside.SUPPORTED
                                ? SoulEvents.SUBSCRIBE_FLAG_NESTED
                                        | SoulEvents.SUBSCRIBE_FLAG_CONCURRENT
                                        | SoulEvents.SUBSCRIBE_FLAG_BESIDE_TICKS
                                : SoulEvents.SUBSCRIBE_FLAG_NESTED;
                boolean pair = paired(kind);
                // With a pair the SOLE first stage comes first: where it runs it runs every stage,
                // so a dispatch while the others are being added is whole or has no first stage.
                int first = PRIORITIES.length + (pair ? 1 : 0);
                long[] handles = new long[first + (Stages.ends(kind) ? 1 : 0)];
                for (int i = handles.length - 1; i >= 0; i--) {
                    boolean end = i == first;
                    boolean sole = i == SOLE_STAGE && !end;
                    EventPriority p = end ? EventPriority.MONITOR : PRIORITIES[sole ? 0 : i];
                    spec.set(
                            JAVA_INT,
                            SoulEvents.SubscribeSpec.flags,
                            sole
                                    ? flags | SoulEvents.SUBSCRIBE_FLAG_SOLE
                                    : pair && p == EventPriority.LOWEST
                                            ? flags | SoulEvents.SUBSCRIBE_FLAG_NOT_SOLE
                                            : flags);
                    spec.set(
                            JAVA_INT,
                            SoulEvents.SubscribeSpec.priority,
                            end ? Integer.MAX_VALUE : Stages.priority(kind, p));
                    spec.set(
                            ADDRESS,
                            SoulEvents.SubscribeSpec.user,
                            MemorySegment.ofAddress(end ? END_STAGE : sole ? SOLE_STAGE : p.ordinal()));
                    int status = SoulEvents.subscribe(Native.plugin, spec, out);
                    if (status != SoulCore.STATUS_OK && i == handles.length - 1) {
                        // An event of a newer server than this one, or one the server never fires
                        // (UNSUPPORTED, events 1.25): its Bukkit events never come.
                        Native.log(
                                SoulCore.LOG_LEVEL_DEBUG,
                                "The server does not deliver native event " + kind
                                        + (status == SoulCore.STATUS_UNSUPPORTED ? " (it never fires it)" : ""));
                        continue kinds;
                    }
                    Ctx.check(status, "subscribe");
                    handles[i] = out.get(JAVA_LONG, 0);
                }
                RestingEvents.subscribed(kind, handles);
                subscribed.add(kind);
            }
        }
    }

    /** The Bukkit side of one native event, alive from its first to its last stage. */
    abstract static class State {
        final MemorySegment header;

        State(MemorySegment header) {
            this.header = header;
        }

        /** The player of the event that quit already, whose entity leaves the world now; else null. */
        private VPlayer left;

        /** This event about {@code rider}: if it just quit, listeners still read it and see it online. */
        final State about(Entity rider) {
            if (rider instanceof VPlayer p && !p.isOnline()) {
                left = p;
            }
            return this;
        }

        /** Runs the listeners of one priority and writes the changes back. */
        abstract void stage(EventPriority p);

        /** Whether the native event was cancelled after the layer's last stage; null before the first. */
        private Boolean was;

        /**
         * {@link #stage}, with a player that quit as {@link #about} says. What another plugin of
         * the server decided since the last stage goes to the Bukkit event first, so its listeners
         * see it and only one that changes it writes it back.
         */
        final void run(EventPriority p) {
            boolean now = cancelled();
            if (was != null && was != now) {
                adopt(now);
            }
            if (followed != null) {
                for (Followed f : followed) f.read();
            }
            if (shared != null) {
                for (Shared<?> s : shared) s.read();
            }
            if (left == null) {
                stage(p);
            } else {
                ScopedValue.where(QUITTING, left).run(() -> stage(p));
            }
            was = cancelled();
            if (followed != null) {
                for (Followed f : followed) f.keepNow();
            }
            if (shared != null) {
                for (Shared<?> s : shared) s.keepNow();
            }
        }

        /** The values {@link #share} names; null for none. */
        private java.util.List<Shared<?>> shared;

        /** A text or stacks other plugins of the server set too; {@link #stage} writes it back. */
        final <T> Shared<T> share(Shared<T> value) {
            if (shared == null) {
                shared = new java.util.ArrayList<>(2);
            }
            shared.add(value);
            return value;
        }

        /** The values {@link #follow} names; null for none. */
        private java.util.List<Followed> followed;

        /**
         * A value of the event ({@code int}, {@code float}, {@code double} or {@code long} at
         * {@code at} of {@code record}) that other plugins of the server write too: what they set
         * between two stages goes to the Bukkit event ({@code set}) first, so its listeners see it
         * and {@link #stage} writes it back unless one of them changes it.
         */
        final void follow(MemorySegment record, ValueLayout layout, long at, DoubleConsumer set) {
            if (followed == null) {
                followed = new java.util.ArrayList<>(2);
            }
            followed.add(new Followed(record, layout, at, set));
        }

        /** Another plugin of the server cancelled the event between two stages, or took that back. */
        void adopt(boolean cancelled) {}

        /** After the {@code MONITOR} stage, of some kinds after every handler ({@link Stages#ends}). */
        void done() {}

        /**
         * Runs every stage in one call, as the six upcalls would, then {@link #done}: the
         * {@code MONITOR} stage cannot change whether it is cancelled, as the server keeps it
         * for monitors.
         */
        void allStages() {
            for (EventPriority p : PRIORITIES) {
                if (p == EventPriority.MONITOR) {
                    int cancelled = header.get(JAVA_INT, SoulCore.EventHeader.cancelled);
                    run(p);
                    header.set(JAVA_INT, SoulCore.EventHeader.cancelled, cancelled);
                } else if (!idle(p)) {
                    run(p);
                }
            }
            done();
        }

        /** Whether {@link #allStages} can leave the stage of {@code p} out: it would change nothing. */
        boolean idle(EventPriority p) {
            return false;
        }

        boolean cancelled() {
            return header.get(JAVA_INT, SoulCore.EventHeader.cancelled) != 0;
        }

        void cancel(boolean on) {
            header.set(JAVA_INT, SoulCore.EventHeader.cancelled, on ? 1 : 0);
        }
    }

    private static final Map<Long, State> STATES = new HashMap<>();

    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        int kind = ALL.get(JAVA_INT, header.address() + SoulCore.EventHeader.kind);
        if (kind == SoulEvents.EVENT_PLAYER_CHAT
                && ChatBeside.SUPPORTED
                && ALL.get(JAVA_INT, header.address() + SoulEvents.PlayerTextEvent.beside) != 0) {
            return ChatBeside.stage((int) user.address(), ctx, header);
        }
        long previous = Ctx.callbackAddress();
        Ctx.set(lentByCaller(previous, kind, header) ? previous : ctx.address());
        int stage = (int) user.address();
        boolean sole = stage == SOLE_STAGE;
        EventPriority priority = stage == END_STAGE ? EventPriority.MONITOR : PRIORITIES[sole ? 0 : stage];
        long key = header.address();
        depth++;
        try {
            if (kind == SoulEvents.EVENT_BLOCK_PHYSICS_BATCH) {
                // Every stage of every entry runs in the first; later stages, if they come, do nothing.
                if (priority == EventPriority.LOWEST) {
                    if (!BATCH_ONCE) {
                        take(ctx);
                    }
                    BlockSystemEvents.physicsBatch(header.address());
                }
                return SoulCore.STATUS_OK;
            }
            State state = STATES.get(key);
            if (state == null) {
                if (priority != EventPriority.LOWEST) {
                    return SoulCore.STATUS_OK;
                }
                state = create(header);
                if (state == null) {
                    // Nothing to fire: the later stages need not come. Without a listener the
                    // next ones need not come either.
                    if (!sole && !paired(kind)) {
                        take(ctx);
                    }
                    RestingEvents.unheard(kind);
                    return SoulCore.STATUS_OK;
                }
                // A NOT_SOLE first stage could not take the rest: no call needed to learn that.
                if (sole || (!paired(kind) && take(ctx))) {
                    state.allStages();
                    return SoulCore.STATUS_OK;
                }
                STATES.put(key, state);
            }
            if (stage != END_STAGE) state.run(priority);
            if (priority == EventPriority.MONITOR && (stage == END_STAGE || !Stages.ends(kind))) {
                STATES.remove(key);
                state.done();
            }
        } catch (Throwable t) {
            STATES.remove(key);
            VEntityBase.forgetAnnounced();
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Event dispatch failed: " + Native.trace(t));
        } finally {
            depth--;
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    /** Whether the server skips the layer's later stages of the running dispatch (see {@link #TAKES}). */
    static boolean take(MemorySegment ctx) {
        if (!TAKES) {
            return false;
        }
        MemorySegment out = Native.scratch().reset().alloc(4);
        return SoulEvents.take_stages(Native.plugin, ctx, out) == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0;
    }

    /**
     * A kick a plugin asked for ({@code Player.kickPlayer} in a task or listener) fires its
     * {@code PlayerKickEvent} inside that call, without a world: its listeners read the world
     * through the caller's context, which still owns it (Paper fires it on the main thread,
     * where they may). The kick of a command a plugin runs brings the world itself: the command holds it.
     */
    private static boolean lentByCaller(long previous, int kind, MemorySegment header) {
        return kind == SoulEvents.EVENT_PLAYER_KICK
                && previous != 0
                && (SoulEvents.hostMinor() < 74
                        || header.reinterpret(SoulEvents.KickEvent.SIZE).get(JAVA_INT, SoulEvents.KickEvent.cause)
                                == SoulEvents.KICK_CAUSE_PLUGIN);
    }

    static State create(MemorySegment header) {
        int kind = header.reinterpret(SoulCore.EventHeader.SIZE).get(JAVA_INT, SoulCore.EventHeader.kind);
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_LOGIN -> new Login(header.reinterpret(SoulEvents.LoginEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_JOIN -> new Join(header.reinterpret(SoulEvents.PlayerJoinEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_LEAVE -> Quit.of(header.reinterpret(SoulEvents.PlayerJoinEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CHAT -> Chat.of(header.reinterpret(SoulEvents.PlayerTextEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_COMMAND -> CommandLine.of(header.reinterpret(SoulEvents.PlayerTextEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_BREAK -> BreakBlock.of(header.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_TELEPORT ->
                Teleport.of(header.reinterpret(SoulEvents.PlayerTeleportEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_RESPAWN_LOCATION ->
                RespawnEvents.place(header.reinterpret(SoulEvents.RespawnLocationEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_RESPAWN ->
                RespawnEvents.done(header.reinterpret(SoulEvents.PlayerWorldEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CHANGE_WORLD ->
                ChangedWorld.of(header.reinterpret(SoulEvents.PlayerWorldEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_PLUGIN_MESSAGE ->
                PluginMessages.of(header.reinterpret(SoulEvents.PluginMessageEvent.SIZE));
            default -> WorldEvents.create(kind, header);
        };
    }

    // ----- Helpers

    static String str(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
    }

    static UUID uuid(MemorySegment rec, long offset) {
        return Native.uuid(rec.asSlice(offset, SoulCore.Uuid.SIZE));
    }

    /** Text setters by address; the login threads set texts too ({@link PreLogin}). */
    private static final Map<Long, MethodHandle> TEXT_SETTERS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Writes a text through a native {@code TextOut}. */
    static void setText(MemorySegment out, String text, int format) {
        if (out.equals(MemorySegment.NULL)) {
            return;
        }
        MemorySegment rec = out.reinterpret(SoulCore.TextOut.SIZE);
        long fn = rec.get(ADDRESS, SoulCore.TextOut.set).address();
        MethodHandle set = TEXT_SETTERS.computeIfAbsent(
                fn, a -> Native.LINKER.downcallHandle(MemorySegment.ofAddress(a), SoulCore.Fn.TextSetFn));
        try (Arena arena = Arena.ofConfined()) {
            byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            MemorySegment str = arena.allocate(SoulCore.Str.LAYOUT);
            str.set(ADDRESS, SoulCore.Str.ptr, arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_BYTE, bytes));
            str.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            set.invokeExact(rec.get(ADDRESS, SoulCore.TextOut.state), str, format);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    static Component fromJson(String json) {
        if (json.isEmpty()) {
            return Component.empty();
        }
        try {
            return GsonComponentSerializer.gson().deserialize(json);
        } catch (RuntimeException e) {
            return Component.text(json);
        }
    }

    static String legacy(Component c) {
        return LegacyComponentSerializer.legacySection().serialize(c);
    }

    /** The world index of a {@code WorldHandle} field. */
    static int worldIndex(MemorySegment rec, long offset) {
        return rec.get(JAVA_INT, offset + SoulCore.WorldHandle.index);
    }

    /** The world of a {@code WorldHandle} field; null when it is not loaded. */
    static VWorld world(MemorySegment rec, long offset) {
        return Layer.server.world(worldIndex(rec, offset));
    }

    static Location location(MemorySegment loc, long offset) {
        VWorld world = world(loc, offset + SoulCore.Location.world);
        return new Location(
                world,
                loc.get(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.x),
                loc.get(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.y),
                loc.get(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.z),
                loc.get(JAVA_FLOAT, offset + SoulCore.Location.yaw),
                loc.get(JAVA_FLOAT, offset + SoulCore.Location.pitch));
    }

    static void writeLocation(MemorySegment rec, long offset, Location l) {
        long handle = Api.handle(l.getWorld() instanceof VWorld w ? w.id : 0);
        rec.set(JAVA_INT, offset + SoulCore.Location.world + SoulCore.WorldHandle.index, Native.index(handle));
        rec.set(JAVA_INT, offset + SoulCore.Location.world + SoulCore.WorldHandle.generation, (int) (handle >>> 32));
        rec.set(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.x, l.getX());
        rec.set(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.y, l.getY());
        rec.set(JAVA_DOUBLE, offset + SoulCore.Location.pos + SoulCore.Vec3.z, l.getZ());
        rec.set(JAVA_FLOAT, offset + SoulCore.Location.yaw, l.getYaw());
        rec.set(JAVA_FLOAT, offset + SoulCore.Location.pitch, l.getPitch());
    }

    static boolean listens(Class<? extends Event> type) {
        return VPluginManager.handlers(type).getRegisteredListeners().length > 0;
    }

    // ----- Login: AsyncPlayerPreLoginEvent (whole, first), then PlayerLoginEvent per priority

    private static final class Login extends State {
        private final PlayerLoginEvent login;
        private final PlayerProfile profile;
        private final InetAddress inet;
        /** A pre-login event refused the player: final, the later stages run no listener. */
        private boolean preDenied;

        private Shared<Component> message;

        Login(MemorySegment e) {
            super(e);
            UUID id = uuid(e, SoulEvents.LoginEvent.player);
            String name = str(e, SoulEvents.LoginEvent.name);
            String address = str(e, SoulEvents.LoginEvent.address);
            InetAddress inet;
            try {
                inet = InetAddress.getByName(address.isEmpty() ? "127.0.0.1" : address);
            } catch (java.net.UnknownHostException ex) {
                inet = InetAddress.getLoopbackAddress();
            }
            this.inet = inet;
            profile = VProfile.create(id, name);
            boolean refusedBefore = cancelled();
            // With a server that fires the pre-login on its login threads it ran there already.
            if (!PreLogin.async) {
                Component failed = PreLogin.handshake(address.isEmpty() ? "127.0.0.1" : address, PreLogin.hostname(e));
                if (failed != null) {
                    cancel(true);
                    setText(
                            e.get(ADDRESS, SoulEvents.LoginEvent.message_out),
                            Texts.json(failed),
                            SoulCore.TEXT_FORMAT_JSON);
                    preDenied = true;
                } else if (listens(AsyncPlayerPreLoginEvent.class)) {
                    Component refused = PreLogin.preLogin(name, inet, id, profile, PreLogin.hostname(e));
                    if (refused != null) {
                        cancel(true);
                        setText(
                                e.get(ADDRESS, SoulEvents.LoginEvent.message_out),
                                Texts.json(refused),
                                SoulCore.TEXT_FORMAT_JSON);
                        preDenied = true;
                    }
                }
                ClientEvents.preLogin(this, name, inet, id);
                preDenied |= cancelled() && !refusedBefore;
            }
            VPlayer player = Layer.server.pending(id, name);
            // As Paper's connection objects: every one of the login reports the same address.
            NmsBridge.TappedLogin tapped = NmsMode.tappedLogin(name);
            InetSocketAddress socket =
                    tapped != null ? tapped.address() : NmsMode.listLogin(id, new InetSocketAddress(inet, 0));
            player.loginAddress(socket);
            String hostname = PreLogin.hostname(e);
            login = new PlayerLoginEvent(player, hostname.isEmpty() ? address : hostname, inet, inet);
            message = share(Shared.message(
                    e,
                    SoulEvents.LoginEvent.message,
                    SoulEvents.LoginEvent.message_out,
                    login::kickMessage,
                    c -> login.kickMessage(c == null ? Component.empty() : c),
                    login.kickMessage()));
            if (preDenied) {
                // On Paper a refused pre-login ends the login: no later check or event lets it in.
                return;
            }
            ClientEvents.whitelist(this, profile);
            ClientEvents.serverFull(this, profile);
            ClientEvents.validate(this, profile, socket, tapped == null ? null : tapped.open());
            if (cancelled()) {
                int reason = e.get(JAVA_INT, SoulEvents.LoginEvent.reason);
                PlayerLoginEvent.Result result = switch (reason) {
                    case SoulEvents.LOGIN_REASON_BANNED -> PlayerLoginEvent.Result.KICK_BANNED;
                    case SoulEvents.LOGIN_REASON_NOT_WHITELISTED -> PlayerLoginEvent.Result.KICK_WHITELIST;
                    case SoulEvents.LOGIN_REASON_FULL -> PlayerLoginEvent.Result.KICK_FULL;
                    default -> PlayerLoginEvent.Result.KICK_OTHER;
                };
                login.disallow(result, fromJson(str(e, SoulEvents.LoginEvent.message)));
            }
        }

        @Override
        void adopt(boolean cancelled) {
            if (cancelled) {
                login.disallow(
                        PlayerLoginEvent.Result.KICK_OTHER, fromJson(str(header, SoulEvents.LoginEvent.message)));
            } else {
                login.allow();
            }
        }

        @Override
        void stage(EventPriority p) {
            if (preDenied) {
                cancel(true);
                return;
            }
            boolean wasAllowed = login.getResult() == PlayerLoginEvent.Result.ALLOWED;
            Layer.server.pluginManager.call(login, p);
            // As Paper: the configuration phase's events come after the whole login event.
            if (p == EventPriority.MONITOR && login.getResult() == PlayerLoginEvent.Result.ALLOWED) {
                ClientEvents.initialConfigure(profile, inet);
                Layer.server.linksEvent(profile, inet);
                Layer.server.conductEvent(profile, inet);
            }
            if (p == EventPriority.MONITOR
                    && login.getResult() == PlayerLoginEvent.Result.ALLOWED
                    && listens(
                            io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent
                                    .class)) {
                if (ConfigurePhase.installed) {
                    // In the connection's configuration, on a thread of its own: listeners may wait.
                    ConfigurePhase.expect(profile, inet);
                } else {
                    // Paper's configuration phase comes after the login, before the join
                    VConfigConnection connection = new VConfigConnection(profile, inet);
                    Layer.server.pluginManager.fire(
                            new io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent(
                                    connection));
                    if (connection.kick != null) {
                        login.disallow(PlayerLoginEvent.Result.KICK_OTHER, connection.kick);
                    }
                }
            }
            boolean allowed = login.getResult() == PlayerLoginEvent.Result.ALLOWED;
            if (allowed != wasAllowed) {
                cancel(!allowed);
                if (!allowed) {
                    message.send(login.kickMessage());
                }
            } else if (!allowed) {
                message.write();
            }
        }

        @Override
        void done() {
            if (cancelled()) {
                Layer.server.dropPending(login.getPlayer().getUniqueId());
            }
        }
    }

    // ----- Join and quit

    private static final class Join extends State {
        private final PlayerJoinEvent event;
        private final Component denied;
        private final Shared<Component> message;

        Join(MemorySegment e) {
            super(e);
            UUID id = uuid(e, SoulEvents.PlayerJoinEvent.player);
            VWorld world = world(e, SoulEvents.PlayerJoinEvent.world);
            String name = str(e, SoulEvents.PlayerJoinEvent.name);
            var arrived = ArrivingPlayers.joins(id, name, world);
            denied = arrived.denied();
            VPlayer player = arrived.player();
            event = new PlayerJoinEvent(player, fromJson(str(e, SoulEvents.PlayerJoinEvent.message)));
            message = share(Shared.message(
                    e,
                    SoulEvents.PlayerJoinEvent.message,
                    SoulEvents.PlayerJoinEvent.message_out,
                    event::joinMessage,
                    event::joinMessage,
                    event.joinMessage()));
            player.registerChannels();
            Layer.server.sendLinks(player);
        }

        @Override
        void stage(EventPriority p) {
            if (p == EventPriority.LOWEST) {
                if (denied != null) {
                    // the player is in already: it leaves with the message right after its join
                    Player player = event.getPlayer();
                    Layer.server.scheduler.runTask(null, () -> player.kick(denied));
                }
                // As Paper: the slots the player joins with come before its join event.
                if (listens(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent.class)) {
                    ((VPlayer) event.getPlayer()).broadcastChanges();
                }
            }
            Layer.server.pluginManager.call(event, p);
            message.write();
        }

        @Override
        void done() {
            VScheduler.joinEnded(event.getPlayer().getUniqueId());
            NmsMode.afterJoin(event.getPlayer().getUniqueId());
            if (event.getPlayer() instanceof VPlayer p) {
                FakeSpawn.joined(p);
                p.compassJoined();
            }
            VirtualStorage.joined(event.getPlayer().getUniqueId());
            // The command tree of the login went out before the player was known here: Paper sends
            // it (and fires PlayerCommandSendEvent) after the join, so it goes out once more now.
            if (listens(org.bukkit.event.player.PlayerCommandSendEvent.class)
                    || listens(com.destroystokyo.paper.event.brigadier.AsyncPlayerSendCommandsEvent.class)) {
                event.getPlayer().updateCommands();
            }
        }
    }

    /** Only the quit listeners on the callback thread still have the player's live world view. */
    private static final ScopedValue<VPlayer> QUITTING = ScopedValue.newInstance();

    static boolean quitting(VPlayer player) {
        return Ctx.mine() && QUITTING.isBound() && QUITTING.get() == player;
    }

    private static final class Quit extends State {
        private final PlayerQuitEvent event;
        private final VPlayer player;
        private final Shared<Component> message;

        private Quit(MemorySegment e, VPlayer player) {
            super(e);
            this.player = player;
            if (NmsMode.running()) {
                // Paper: the menu closes before the quit event.
                NmsMode.dropPluginMenu(
                        player.getUniqueId(), org.bukkit.event.inventory.InventoryCloseEvent.Reason.CANT_USE, false);
            }
            Component left = fromJson(str(e, SoulEvents.PlayerJoinEvent.message));
            event = player.kicked
                    ? new PlayerQuitEvent(player, player.kickLeaveMessage, PlayerQuitEvent.QuitReason.KICKED)
                    : new PlayerQuitEvent(player, left, PlayerEvents.quitReason(e));
            message = share(Shared.message(
                    e,
                    SoulEvents.PlayerJoinEvent.message,
                    SoulEvents.PlayerJoinEvent.message_out,
                    event::quitMessage,
                    event::quitMessage,
                    left));
            player.beginQuit();
            player.quitCalled = true;
            player.leaving = true;
        }

        static Quit of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerJoinEvent.player));
            return player == null ? null : new Quit(e, player);
        }

        @Override
        void stage(EventPriority p) {
            try {
                ScopedValue.where(QUITTING, player).run(() -> Layer.server.pluginManager.call(event, p));
                message.write();
            } catch (Throwable failure) {
                done();
                throw failure;
            }
        }

        @Override
        void done() {
            player.quitCalled = false;
            if (player.isOnline()) {
                try {
                    // Paper: after the quit event.
                    ScopedValue.where(QUITTING, player).run(() -> {
                        player.closeLeft();
                        player.endSession();
                    });
                } finally {
                    Layer.server.left(player);
                }
            }
        }
    }

    // ----- Chat: AsyncPlayerChatEvent (whole, first), then AsyncChatEvent per priority. A message
    // whose format or viewers plugins changed stays the player's chat message (like Paper). From a
    // server before events 1.93, or without the console among its viewers, it does only when every player
    // sees the same line; otherwise it is sent as system messages to its recipients.

    static final class Chat extends State {
        /** {@code SoulEvents.CHAT_FORMAT_CHAT_LINE}: a whole chat line, sent with a raw chat type. */
        private static final int CHAT_LINE = 2;
        /** Whether the server knows {@link #CHAT_LINE} (soulshale.events 1.2; older ones ignore it). */
        private static final boolean CHAT_LINES =
                !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 2).equals(MemorySegment.NULL);

        /** Set while a plugin's {@code Player.chat} runs on this thread: no decoration. */
        static final ThreadLocal<Boolean> API = new ThreadLocal<>();

        private final VPlayer player;
        private final AsyncChatEvent event;
        /** The message as the server's event holds it, as far as the layer knows. */
        private Component sent;
        /** The viewers the event started with: every player and the console. */
        private Set<Audience> everyone;

        private Set<Player> legacyRecipients;
        /** The format of the old chat events, when they changed the line; else null. */
        private String legacyFormat;

        private String legacyLine;

        /** The line is input for the player's conversation: no chat event, nobody sees it (as on Bukkit). */
        private final boolean conversing;

        private Chat(MemorySegment e, VPlayer player) {
            super(e);
            this.player = player;
            String text = str(e, SoulEvents.PlayerTextEvent.text);
            conversing = player.conversations.isConversing();
            if (conversing) {
                cancel(true);
                Layer.server.scheduler.onMain(() -> player.conversations.accept(text));
                event = null;
                return;
            }
            Component message = Component.text(text);
            if (listens(io.papermc.paper.event.player.AsyncChatDecorateEvent.class) && API.get() == null) {
                // Paper decorates the message first; a cancelled decoration leaves it as it is.
                var decorate = new io.papermc.paper.event.player.AsyncChatDecorateEvent(player, message);
                Layer.server.pluginManager.fire(decorate);
                if (!decorate.isCancelled()) {
                    message = decorate.result();
                }
            }
            sent = message;
            PlayerSignedMessage signed = API.get() == null
                    ? ChatLines.message(e, player.getUniqueId(), text, message)
                    : PlayerSignedMessage.system(text);
            // As Paper: a player's line comes asynchronously, a plugin's (Player.chat) on its thread.
            boolean async = API.get() == null;
            boolean asyncLegacy = listens(AsyncPlayerChatEvent.class);
            boolean syncLegacy = listens(org.bukkit.event.player.PlayerChatEvent.class);
            if (asyncLegacy || syncLegacy) {
                String format = "<%1$s> %2$s";
                String line = text;
                Set<Player> recipients = new LinkedHashSet<>(Layer.server.joinOrder);
                boolean refused = cancelled();
                if (asyncLegacy) {
                    AsyncPlayerChatEvent legacy = new AsyncPlayerChatEvent(async, player, line, recipients);
                    legacy.setCancelled(refused);
                    Layer.server.pluginManager.fire(legacy);
                    refused = legacy.isCancelled();
                    format = legacy.getFormat();
                    line = legacy.getMessage();
                    recipients = legacy.getRecipients();
                }
                if (syncLegacy) {
                    // Paper's deprecated synchronous chat event, after the asynchronous one.
                    @SuppressWarnings("deprecation")
                    var sync = new org.bukkit.event.player.PlayerChatEvent(player, line, format, recipients);
                    sync.setCancelled(refused);
                    refused = !ChatBeside.fireOnMain(sync) || sync.isCancelled();
                    format = sync.getFormat();
                    line = sync.getMessage();
                    recipients = sync.getRecipients();
                }
                if (refused) {
                    cancel(true);
                }
                if (!format.equals("<%1$s> %2$s")
                        || !line.equals(text)
                        || recipients.size() != Layer.server.players.size()) {
                    legacyFormat = format;
                    legacyLine = String.format(format, player.getDisplayName(), line);
                    legacyRecipients = recipients;
                }
                if (!line.equals(text)) {
                    message = Component.text(line);
                }
            }
            Set<Audience> viewers = new LinkedHashSet<>(Layer.server.joinOrder);
            viewers.add(Layer.server.console);
            everyone = Set.copyOf(viewers);
            event = new AsyncChatEvent(
                    async, player, viewers, ChatRenderer.defaultRenderer(), message, message, signed);
            event.setCancelled(cancelled());
            follow(e, JAVA_LONG, SoulEvents.PlayerTextEvent.text, start -> changed());
        }

        /** Another plugin of the server set the text, which the server hands on without its style. */
        private void changed() {
            String now = str(header, SoulEvents.PlayerTextEvent.text);
            if (now.equals(PLAIN.serialize(sent))) {
                return;
            }
            sent = Component.text(now);
            event.message(sent);
            if (legacyLine != null) {
                legacyLine = String.format(legacyFormat, player.getDisplayName(), now);
            }
        }

        private static final net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer PLAIN =
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();

        private void sendMessage() {
            sent = event.message();
            setText(
                    header.get(ADDRESS, SoulEvents.PlayerTextEvent.text_out),
                    Texts.json(sent),
                    SoulCore.TEXT_FORMAT_JSON);
        }

        static Chat of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerTextEvent.player));
            return player == null ? null : new Chat(e, player);
        }

        @Override
        void adopt(boolean cancelled) {
            if (!conversing) {
                event.setCancelled(cancelled);
            }
        }

        @Override
        void stage(EventPriority p) {
            if (conversing) {
                return;
            }
            boolean sync = listens(io.papermc.paper.event.player.ChatEvent.class);
            if (sync && p == EventPriority.MONITOR) {
                // Ran with the HIGHEST stage, before the synchronous ChatEvent.
                return;
            }
            Layer.server.pluginManager.call(event, p);
            if (p == EventPriority.HIGHEST) {
                if (sync) {
                    Layer.server.pluginManager.call(event, EventPriority.MONITOR);
                    syncChat();
                }
                finish();
            } else if (p != EventPriority.MONITOR) {
                cancel(event.isCancelled());
                if (!event.message().equals(sent)) {
                    sendMessage();
                }
            }
        }

        /** Paper's synchronous {@code ChatEvent} after the asynchronous one, with its outcome. */
        private void syncChat() {
            var chat = new io.papermc.paper.event.player.ChatEvent(
                    player,
                    event.viewers(),
                    event.renderer(),
                    event.message(),
                    event.originalMessage(),
                    event.signedMessage());
            chat.setCancelled(event.isCancelled());
            boolean fired = ChatBeside.fireOnMain(chat);
            event.renderer(chat.renderer());
            event.message(chat.message());
            event.setCancelled(!fired || chat.isCancelled());
        }

        /** After the last stage that may change the event: decides how the message is shown. */
        private void finish() {
            if (event.isCancelled()) {
                cancel(true);
                return;
            }
            boolean rendered = event.renderer() != ChatRenderer.defaultRenderer();
            // Viewers removed or added (shadow mutes, ignore lists, staff chat): each viewer
            // gets its own line, only the ones that are left.
            boolean allViewers = event.viewers().size() == everyone.size() && everyone.containsAll(event.viewers());
            if (!rendered && legacyLine == null && allViewers && event.message().equals(sent)) {
                cancel(false);
                return;
            }
            if (!rendered && legacyLine == null && allViewers) {
                // Only the text changed: the server shows it in the player's own chat line.
                cancel(false);
                sendMessage();
                return;
            }
            boolean logged = event.viewers().contains(Layer.server.console);
            boolean signed = logged ? ChatLines.signed() : ChatLines.unlogged(header);
            Set<Audience> viewers = new LinkedHashSet<>(event.viewers());
            if (legacyRecipients != null) {
                viewers.removeIf(v -> v instanceof Player q && !legacyRecipients.contains(q));
            }
            Map<Audience, Component> lines = new LinkedHashMap<>();
            for (Audience viewer : viewers) {
                lines.put(
                        viewer,
                        rendered || legacyLine == null
                                ? event.renderer().render(player, player.displayName(), event.message(), viewer)
                                : LegacyComponentSerializer.legacySection().deserialize(legacyLine));
            }
            if (signed) {
                sendSigned(lines, rendered || legacyLine != null);
                return;
            }
            Set<Component> playerLines = new HashSet<>();
            int players = 0;
            for (Map.Entry<Audience, Component> e : lines.entrySet()) {
                if (e.getKey() instanceof Player) {
                    players++;
                    playerLines.add(e.getValue());
                }
            }
            if (CHAT_LINES && players == Layer.server.players.size() && playerLines.size() == 1) {
                // Every player sees the same line: the server sends it as the player's chat message
                // (raw chat type, signature kept) and logs it.
                cancel(false);
                setText(
                        header.get(ADDRESS, SoulEvents.PlayerTextEvent.text_out),
                        Texts.json(playerLines.iterator().next()),
                        CHAT_LINE);
                return;
            }
            cancel(true);
            ChatLines.sendSystem(lines);
        }

        /**
         * Lets the server send the lines as the player's message; {@code whole}: they are not the
         * player's own chat line. Audiences the server does not know get theirs from here.
         */
        private void sendSigned(Map<Audience, Component> lines, boolean whole) {
            Map<Audience, Component> others = new LinkedHashMap<>(lines);
            others.keySet().removeIf(v -> v instanceof VPlayer || v instanceof VConsole);
            lines.keySet().removeAll(others.keySet());
            cancel(false);
            ChatLines.only(header, lines.keySet());
            Set<Component> different = new HashSet<>(lines.values());
            if (!whole) {
                if (!event.message().equals(sent)) {
                    sendMessage();
                }
            } else if (different.size() == 1) {
                setText(
                        header.get(ADDRESS, SoulEvents.PlayerTextEvent.text_out),
                        Texts.json(different.iterator().next()),
                        CHAT_LINE);
            } else {
                ChatLines.render(header, lines);
            }
            ChatLines.sendSystem(others);
        }
    }

    // ----- Commands: PlayerCommandPreprocessEvent per priority; Bukkit commands run as a task on
    // the player's world (the native command is cancelled after the HIGHEST stage).

    private static final class CommandLine extends State {
        private final VPlayer player;
        private final PlayerCommandPreprocessEvent event;
        /** The command line without its slash. */
        private final Shared<String> line;

        private CommandLine(MemorySegment e, VPlayer player) {
            super(e);
            this.player = player;
            String text = str(e, SoulEvents.PlayerTextEvent.text);
            event = new PlayerCommandPreprocessEvent(player, "/" + text, new HashSet<>(Layer.server.players.values()));
            line = share(Shared.text(
                    e,
                    SoulEvents.PlayerTextEvent.text,
                    SoulEvents.PlayerTextEvent.text_out,
                    this::commandLine,
                    now -> event.setMessage("/" + now),
                    text));
            event.setCancelled(cancelled());
        }

        static CommandLine of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerTextEvent.player));
            return player == null ? null : new CommandLine(e, player);
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            if (p == EventPriority.MONITOR) {
                return;
            }
            cancel(event.isCancelled());
            if (event.isCancelled()) {
                return;
            }
            line.write();
            if (p == EventPriority.HIGHEST) {
                String commandLine = commandLine();
                String label = commandLine.split(" ", 2)[0].toLowerCase(Locale.ROOT);
                Command command = Layer.server.commandMap.getCommand(label);
                // A command the player may not use is not in its tree, as on Paper: the server
                // answers it as an unknown command.
                String blocked = VanillaDispatch.blockedLabel(label);
                if (blocked != null) {
                    line.send(VanillaDispatch.relabel(commandLine, blocked));
                } else if (command != null && command.testPermissionSilent(player)) {
                    cancel(true);
                    Commands.runAsPlayer(player, commandLine);
                } else {
                    decorate(commandLine);
                }
            }
        }

        /**
         * Paper's {@code AsyncChatCommandDecorateEvent} for the Vanilla commands that send a chat message
         * ({@code say}, {@code me}, {@code msg}, {@code teammsg} and their aliases): a changed message goes on as
         * the command's plain text.
         */
        private void decorate(String commandLine) {
            String now = decorateCommand(player, commandLine);
            if (now != null) {
                line.send(now);
            }
        }

        private String commandLine() {
            String message = event.getMessage();
            return message.startsWith("/") ? message.substring(1) : message;
        }
    }

    /**
     * Paper's {@code AsyncChatCommandDecorateEvent} of a command line (without its slash) of a player or, with
     * {@code player} null, the console: the changed command line, or null when it stays. For servers before events
     * 1.55, newer ones ask for the message itself ({@link ClientEvents#commandMessage}).
     */
    static String decorateCommand(Player player, String commandLine) {
        if (NativeProps.hasEvents55() || !listens(io.papermc.paper.event.player.AsyncChatCommandDecorateEvent.class)) {
            return null;
        }
        String[] parts = commandLine.split(" ", 2);
        String label = parts[0].toLowerCase(Locale.ROOT);
        label = label.startsWith("minecraft:") ? label.substring("minecraft:".length()) : label;
        int skip = switch (label) {
            case "say", "me", "teammsg", "tm" -> 0;
            case "msg", "tell", "w" -> 1;
            default -> -1;
        };
        if (skip < 0 || parts.length < 2) {
            return null;
        }
        String args = parts[1];
        int at = skip == 0 ? 0 : args.indexOf(' ') + 1;
        if (at <= 0 && skip > 0 || at >= args.length()) {
            return null;
        }
        String text = args.substring(at);
        var event = new io.papermc.paper.event.player.AsyncChatCommandDecorateEvent(player, Component.text(text));
        Layer.server.pluginManager.fire(event);
        if (event.isCancelled()) {
            return null;
        }
        String now = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(event.result());
        return now.equals(text) ? null : parts[0] + " " + args.substring(0, at) + now;
    }

    // ----- Blocks

    private static final class BreakBlock extends State {
        private final BlockBreakEvent event;

        private final boolean extended;

        private BreakBlock(MemorySegment e, BlockBreakEvent event) {
            super(e);
            this.event = event;
            extended = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.PlayerBlockEvent.SIZE;
        }

        static BreakBlock of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerBlockEvent.player));
            VWorld world = world(e, SoulEvents.PlayerBlockEvent.world);
            if (player == null || world == null) {
                return null;
            }
            Block block = world.getBlockAt(
                    e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.pos + SoulCore.BlockPos.x),
                    e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.pos + SoulCore.BlockPos.y),
                    e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.pos + SoulCore.BlockPos.z));
            return new BreakBlock(e, new BlockBreakEvent(block, player));
        }

        @Override
        void stage(EventPriority p) {
            event.setCancelled(cancelled());
            if (extended) {
                event.setExpToDrop(header.get(JAVA_INT, SoulEvents.PlayerBlockEvent.experience));
                event.setDropItems(header.get(JAVA_INT, SoulEvents.PlayerBlockEvent.drop_items) != 0);
            }
            Layer.server.pluginManager.call(event, p);
            if (p != EventPriority.MONITOR) cancel(event.isCancelled());
            if (extended) {
                header.set(JAVA_INT, SoulEvents.PlayerBlockEvent.experience, Math.max(0, event.getExpToDrop()));
                header.set(JAVA_INT, SoulEvents.PlayerBlockEvent.drop_items, event.isDropItems() ? 1 : 0);
            }
        }
    }

    // ----- Teleport and respawn

    private static final class Teleport extends State {
        private static final java.util.Set<io.papermc.paper.entity.TeleportFlag.Relative> VELOCITY_FLAGS =
                java.util.Set.of(
                        io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_X,
                        io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_Y,
                        io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_Z,
                        io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_ROTATION);
        private final PlayerTeleportEvent event;
        private Location to;
        /** A plugin's teleport whose event fired in its call: only the follow-up runs. */
        private boolean silent;

        private Teleport(MemorySegment e, VPlayer player) {
            super(e);
            Location from = location(e, SoulEvents.PlayerTeleportEvent.from);
            to = location(e, SoulEvents.PlayerTeleportEvent.to);
            PlayerTeleportEvent.TeleportCause cause = switch (e.get(JAVA_INT, SoulEvents.PlayerTeleportEvent.cause)) {
                case SoulEvents.TELEPORT_CAUSE_COMMAND -> PlayerTeleportEvent.TeleportCause.COMMAND;
                case SoulEvents.TELEPORT_CAUSE_PLUGIN -> PlayerTeleportEvent.TeleportCause.PLUGIN;
                case SoulEvents.TELEPORT_CAUSE_ENDER_PEARL -> PlayerTeleportEvent.TeleportCause.ENDER_PEARL;
                case SoulEvents.TELEPORT_CAUSE_CONSUMABLE -> PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT;
                case SoulEvents.TELEPORT_CAUSE_SPECTATE -> PlayerTeleportEvent.TeleportCause.SPECTATE;
                case SoulEvents.TELEPORT_CAUSE_END_GATEWAY -> PlayerTeleportEvent.TeleportCause.END_GATEWAY;
                case SoulEvents.TELEPORT_CAUSE_DISMOUNT -> PlayerTeleportEvent.TeleportCause.DISMOUNT;
                case SoulEvents.TELEPORT_CAUSE_NETHER_PORTAL -> PlayerTeleportEvent.TeleportCause.NETHER_PORTAL;
                case SoulEvents.TELEPORT_CAUSE_END_PORTAL -> RespawnEvents.endPortal(player, from);
                default -> PlayerTeleportEvent.TeleportCause.UNKNOWN;
            };
            // Vanilla's dismount and portal teleports keep the player's velocity (their delta flags)
            boolean keepsVelocity = switch (cause) {
                case DISMOUNT, NETHER_PORTAL, END_PORTAL -> true;
                default -> false;
            };
            event = keepsVelocity
                    ? new PlayerTeleportEvent(player, from, to.clone(), cause, VELOCITY_FLAGS)
                    : new PlayerTeleportEvent(player, from, to.clone(), cause);
            event.setCancelled(cancelled());
            silent = cause == PlayerTeleportEvent.TeleportCause.PLUGIN
                    && (player.localTeleport || player.queuedTeleport(to));
        }

        @Override
        void done() {
            if (cancelled()) {
                return;
            }
            VPlayer player = (VPlayer) event.getPlayer();
            if (to.getWorld() == null || to.getWorld().equals(event.getFrom().getWorld())) {
                return;
            }
            ((VPlayerInventory) player.getInventory()).closeViews();
        }

        static State of(MemorySegment e) {
            VPlayer player = VServer.onlineOrLeaving(uuid(e, SoulEvents.PlayerTeleportEvent.player));
            return player == null ? null : new Teleport(e, player).about(player);
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void stage(EventPriority p) {
            if (silent) {
                return;
            }
            Layer.server.pluginManager.call(event, p);
            if (p == EventPriority.MONITOR) {
                return;
            }
            cancel(event.isCancelled());
            if (!event.getTo().equals(to)) {
                to = event.getTo().clone();
                writeLocation(header, SoulEvents.PlayerTeleportEvent.to, to);
            }
        }
    }

    /** A player arrived in another world (portal or teleport); world plugins apply its settings here. */
    private static final class ChangedWorld extends State {
        private final PlayerChangedWorldEvent event;

        private ChangedWorld(MemorySegment e, PlayerChangedWorldEvent event) {
            super(e);
            this.event = event;
        }

        static ChangedWorld of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerWorldEvent.player));
            VWorld from = world(e, SoulEvents.PlayerWorldEvent.from);
            if (player == null || from == null) {
                return null;
            }
            VWorld world = world(e, SoulEvents.PlayerWorldEvent.to + SoulCore.Location.world);
            if (world != null) {
                if (player.world != world) player.arrived();
                player.world = world;
            }
            return new ChangedWorld(e, new PlayerChangedWorldEvent(player, from));
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
        }
    }
}
