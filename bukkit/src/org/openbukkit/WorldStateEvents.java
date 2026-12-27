// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.world;

import io.papermc.paper.event.world.StructuresLocateEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.event.Event;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.generator.structure.Structure;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulWorlds;

/**
 * Native world events → Bukkit events: chunks loading and unloading, worlds saving and
 * unloading, weather changes (rain and thunder) and structure searches.
 */
final class WorldStateEvents {
    private WorldStateEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(ChunkLoadEvent.class, SoulEvents.EVENT_CHUNK_LOAD);
        m.put(ChunkUnloadEvent.class, SoulEvents.EVENT_CHUNK_UNLOAD);
        m.put(WorldSaveEvent.class, SoulEvents.EVENT_WORLD_SAVE);
        m.put(WeatherChangeEvent.class, SoulEvents.EVENT_WEATHER_CHANGE);
        m.put(ThunderChangeEvent.class, SoulEvents.EVENT_WEATHER_CHANGE);
        m.put(WorldUnloadEvent.class, SoulEvents.EVENT_WORLD_UNLOAD);
        m.put(org.bukkit.event.world.ChunkPopulateEvent.class, SoulEvents.EVENT_CHUNK_LOAD);
        m.put(org.bukkit.event.world.EntitiesUnloadEvent.class, SoulEvents.EVENT_CHUNK_UNLOAD);
        m.put(org.bukkit.event.world.EntitiesLoadEvent.class, SoulEvents.EVENT_CHUNK_LOAD);
        m.put(org.bukkit.event.world.TimeSkipEvent.class, SoulEvents.EVENT_TIME_SKIP);
        m.put(org.bukkit.event.world.ClockTimeSkipEvent.class, SoulEvents.EVENT_TIME_SKIP);
        m.put(PortalCreateEvent.class, SoulEvents.EVENT_PORTAL_CREATE);
        m.put(StructuresLocateEvent.class, SoulEvents.EVENT_STRUCTURES_LOCATE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_CHUNK_LOAD, SoulEvents.EVENT_CHUNK_UNLOAD ->
                chunk(kind, h.reinterpret(SoulEvents.ChunkEvent.SIZE));
            case SoulEvents.EVENT_WORLD_SAVE, SoulEvents.EVENT_WORLD_UNLOAD ->
                worldEvent(kind, h.reinterpret(SoulEvents.WorldEvent.SIZE));
            case SoulEvents.EVENT_WEATHER_CHANGE -> weather(h.reinterpret(SoulEvents.WeatherChangeEvent.SIZE));
            case SoulEvents.EVENT_PORTAL_CREATE -> portal(h.reinterpret(SoulEvents.PortalCreateEvent.SIZE));
            case SoulEvents.EVENT_TIME_SKIP -> timeSkip(h.reinterpret(SoulEvents.TimeSkipEvent.SIZE));
            case SoulEvents.EVENT_STRUCTURES_LOCATE ->
                structuresLocate(h.reinterpret(SoulEvents.StructuresLocateEvent.SIZE));
            default -> null;
        };
    }

    private static Events.State chunk(int kind, MemorySegment e) {
        boolean load = kind == SoulEvents.EVENT_CHUNK_LOAD;
        VWorld w = world(e, SoulEvents.ChunkEvent.world);
        boolean generated = e.get(JAVA_INT, SoulEvents.ChunkEvent.generated) != 0;
        if (w == null
                || !(load
                        ? EventStates.listens(
                                ChunkLoadEvent.class,
                                org.bukkit.event.world.ChunkPopulateEvent.class,
                                org.bukkit.event.world.EntitiesLoadEvent.class)
                        : EventStates.listens(
                                ChunkUnloadEvent.class, org.bukkit.event.world.EntitiesUnloadEvent.class))) {
            return null;
        }
        var chunk =
                VChunk.create(w, e.get(JAVA_INT, SoulEvents.ChunkEvent.x), e.get(JAVA_INT, SoulEvents.ChunkEvent.z));
        List<Event> events = new ArrayList<>(2);
        if (load) {
            if (Events.listens(ChunkLoadEvent.class)) {
                events.add(new ChunkLoadEvent(chunk, generated));
            }
            // The chunk's entities load with it (where the server has no event of its own).
            if (!ServerStateEvents.NATIVE && Events.listens(org.bukkit.event.world.EntitiesLoadEvent.class)) {
                events.add(new org.bukkit.event.world.EntitiesLoadEvent(chunk, List.of(chunk.getEntities())));
            }
            // A new chunk is complete with its features when it loads: populated now, after the
            // event of its entities, which the server fires right after this one.
            if (generated && Events.listens(org.bukkit.event.world.ChunkPopulateEvent.class)) {
                if (ServerStateEvents.NATIVE
                        && Events.listens(org.bukkit.event.world.EntitiesLoadEvent.class)
                        && chunk.isEntitiesLoaded()) {
                    w.populating.add(VWorld.packChunk(chunk.getX(), chunk.getZ()));
                } else {
                    events.add(new org.bukkit.event.world.ChunkPopulateEvent(chunk));
                }
            }
        } else {
            if (!ServerStateEvents.NATIVE && Events.listens(org.bukkit.event.world.EntitiesUnloadEvent.class)) {
                events.add(new org.bukkit.event.world.EntitiesUnloadEvent(chunk, List.of(chunk.getEntities())));
            }
            if (Events.listens(ChunkUnloadEvent.class)) {
                events.add(new ChunkUnloadEvent(chunk, true));
            }
        }
        if (events.isEmpty()) {
            return null;
        }
        if (!load) {
            return new EventStates.Fire(e, events, null);
        }
        w.loadEventChunk = VWorld.packChunk(chunk.getX(), chunk.getZ());
        return new EventStates.Fire(e, events, null).then(() -> w.loadEventChunk = VWorld.NO_CHUNK);
    }

    /** The world clock of a world for time skip events (the world's own). */
    static io.papermc.paper.world.WorldClock clock(VWorld w) {
        return new org.openbukkit.registry.KeyedClock(w.getKey());
    }

    private static Events.State timeSkip(MemorySegment e) {
        VWorld w = world(e, SoulEvents.TimeSkipEvent.world);
        if (w == null
                || !EventStates.listens(
                        org.bukkit.event.world.TimeSkipEvent.class, org.bukkit.event.world.ClockTimeSkipEvent.class)) {
            return null;
        }
        var reason = switch (e.get(JAVA_INT, SoulEvents.TimeSkipEvent.reason)) {
            case SoulEvents.TIME_SKIP_REASON_COMMAND -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.COMMAND;
            case SoulEvents.TIME_SKIP_REASON_CUSTOM -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.CUSTOM;
            default -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.NIGHT_SKIP;
        };
        long ticks = e.get(java.lang.foreign.ValueLayout.JAVA_LONG, SoulEvents.TimeSkipEvent.ticks);
        // TimeSkipEvent is a ClockTimeSkipEvent: listeners of either get it.
        var event = new org.bukkit.event.world.TimeSkipEvent(w, clock(w), reason, ticks);
        return EventStates.Fire.of(
                e,
                event,
                () -> e.set(
                        java.lang.foreign.ValueLayout.JAVA_LONG,
                        SoulEvents.TimeSkipEvent.ticks,
                        event.getSkipAmount()));
    }

    /**
     * A structure search is about to run (Paper's {@code StructuresLocateEvent}): listeners may
     * cancel it, give its result or change the structures, the radius and whether only unexplored
     * structures count. Structures the registry does not know are left out of the list.
     */
    private static Events.State structuresLocate(MemorySegment e) {
        VWorld w = world(e, SoulEvents.StructuresLocateEvent.world);
        if (w == null || !Events.listens(StructuresLocateEvent.class)) {
            return null;
        }
        int[] origin = WorldEvents.pos(e, SoulEvents.StructuresLocateEvent.origin);
        List<Structure> structures = structures(e);
        List<Structure> known = new ArrayList<>(structures);
        StructuresLocateEvent.Result[] written = {null};
        var event = new StructuresLocateEvent(
                w,
                new org.bukkit.Location(w, origin[0], origin[1], origin[2]),
                structures,
                e.get(JAVA_INT, SoulEvents.StructuresLocateEvent.radius),
                e.get(JAVA_INT, SoulEvents.StructuresLocateEvent.find_unexplored) != 0);
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.StructuresLocateEvent.radius, event.getRadius());
                    e.set(
                            JAVA_INT,
                            SoulEvents.StructuresLocateEvent.find_unexplored,
                            event.shouldFindUnexplored() ? 1 : 0);
                    if (!event.getStructures().equals(known)) {
                        Shared.replace(known, event.getStructures());
                        StringBuilder ids = new StringBuilder();
                        for (Structure st : event.getStructures()) {
                            ids.append(ids.isEmpty() ? "" : " ").append(st.getKey());
                        }
                        Events.setText(
                                e.get(ADDRESS, SoulEvents.StructuresLocateEvent.structures_out),
                                ids.toString(),
                                SoulCore.TEXT_FORMAT_PLAIN);
                    }
                    StructuresLocateEvent.Result result = event.getResult();
                    if (Objects.equals(result, written[0])) {
                        return;
                    }
                    written[0] = result;
                    e.set(JAVA_INT, SoulEvents.StructuresLocateEvent.found, result == null ? 0 : 1);
                    if (result != null) {
                        long at = SoulEvents.StructuresLocateEvent.result;
                        e.set(JAVA_INT, at + SoulCore.BlockPos.x, result.pos().blockX());
                        e.set(JAVA_INT, at + SoulCore.BlockPos.y, result.pos().blockY());
                        e.set(JAVA_INT, at + SoulCore.BlockPos.z, result.pos().blockZ());
                        e.set(
                                JAVA_INT,
                                SoulEvents.StructuresLocateEvent.result_structure,
                                Api.key(result.structure().getKey().toString()));
                    }
                })
                .follows(JAVA_LONG, SoulEvents.StructuresLocateEvent.structures, start -> {
                    // Another plugin of the server set them.
                    List<Structure> now = structures(e);
                    if (!now.equals(known)) {
                        Shared.replace(known, now);
                        event.setStructures(now);
                    }
                })
                .followsFlag(SoulEvents.StructuresLocateEvent.find_unexplored, event::setFindUnexplored)
                .follows(JAVA_INT, SoulEvents.StructuresLocateEvent.radius, v -> event.setRadius((int) v));
    }

    /** The structures looked for that the registry knows. */
    private static List<Structure> structures(MemorySegment e) {
        long list = SoulEvents.StructuresLocateEvent.structures;
        long count = e.get(JAVA_LONG, list + SoulCore.Items.len);
        MemorySegment keys = e.get(ADDRESS, list + SoulCore.Items.ptr).reinterpret(count * JAVA_INT.byteSize());
        List<Structure> structures = new ArrayList<>((int) count);
        for (long i = 0; i < count; i++) {
            Structure st = structure(Api.keyName(keys.getAtIndex(JAVA_INT, i)));
            if (st != null) {
                structures.add(st);
            }
        }
        return structures;
    }

    private static Structure structure(String key) {
        NamespacedKey k = key == null ? null : NamespacedKey.fromString(key);
        return k == null ? null : Registry.STRUCTURE.get(k);
    }

    /**
     * A nether portal is about to be lit (by fire, or for a traveller's way back): its blocks are
     * given as the portal block at its lowest corner, which tells plugins the portal's kind.
     */
    private static Events.State portal(MemorySegment e) {
        VWorld w = world(e, SoulEvents.PortalCreateEvent.world);
        if (w == null || !Events.listens(PortalCreateEvent.class)) {
            return null;
        }
        java.util.UUID id = Events.uuid(e, SoulEvents.PortalCreateEvent.entity);
        org.bukkit.entity.Entity entity = id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0
                ? null
                : WorldEvents.entity(w, id, null);
        return EventStates.Fire.of(
                e,
                new PortalCreateEvent(
                        portalBlocks(e, w),
                        w,
                        entity,
                        entity == null
                                ? PortalCreateEvent.CreateReason.FIRE
                                : PortalCreateEvent.CreateReason.NETHER_PAIR));
    }

    /**
     * Every block the portal sets with its new state (events 1.39: a traveller's exit portal
     * with platform and frame, the portal blocks of a lit frame); an older server's corner only.
     */
    private static java.util.List<org.bukkit.block.BlockState> portalBlocks(MemorySegment e, VWorld w) {
        java.util.List<org.bukkit.block.BlockState> out = new java.util.ArrayList<>();
        int n = e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.PortalCreateEvent.states + SoulCore.Items.SIZE
                ? 0
                : Math.min(
                        WorldEvents.count(e, SoulEvents.PortalCreateEvent.blocks),
                        WorldEvents.count(e, SoulEvents.PortalCreateEvent.states));
        if (n == 0) {
            org.bukkit.block.BlockState corner = WorldEvents.block(
                            w, WorldEvents.pos(e, SoulEvents.PortalCreateEvent.pos))
                    .getState();
            corner.setType(org.bukkit.Material.NETHER_PORTAL);
            out.add(corner);
            return out;
        }
        MemorySegment blocks = WorldEvents.items(e, SoulEvents.PortalCreateEvent.blocks, SoulCore.BlockPos.SIZE);
        MemorySegment states = WorldEvents.items(e, SoulEvents.PortalCreateEvent.states, JAVA_INT.byteSize());
        for (int i = 0; i < n; i++) {
            int[] p = WorldEvents.pos(blocks, i * SoulCore.BlockPos.SIZE);
            out.add(VBlockState.create(w, p[0], p[1], p[2], states.getAtIndex(JAVA_INT, i)));
        }
        return out;
    }

    private static Events.State worldEvent(int kind, MemorySegment e) {
        VWorld w = world(e, SoulEvents.WorldEvent.world);
        boolean save = kind == SoulEvents.EVENT_WORLD_SAVE;
        if (w == null || !Events.listens(save ? WorldSaveEvent.class : WorldUnloadEvent.class)) {
            return null;
        }
        if (save) return EventStates.Fire.of(e, new WorldSaveEvent(w));
        // again, with what the listeners changed
        return EventStates.Fire.of(e, new WorldUnloadEvent(w), null).then(() -> UnloadedEntities.leaving(w));
    }

    private static Events.State weather(MemorySegment e) {
        VWorld w = world(e, SoulEvents.WeatherChangeEvent.world);
        if (w == null || !EventStates.listens(WeatherChangeEvent.class, ThunderChangeEvent.class)) {
            return null;
        }
        int to = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.to);
        int from = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.from);
        boolean rainNow = to != SoulWorlds.WEATHER_CLEAR;
        boolean thunderNow = to == SoulWorlds.WEATHER_THUNDER;
        boolean thunderBefore = from == SoulWorlds.WEATHER_THUNDER;
        boolean command = false;
        if (NativeProps.hasEventCauses()) {
            // the thunder flag itself: it is kept while it does not rain
            int thunder = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.thunder);
            thunderBefore = (thunder & SoulEvents.WEATHER_THUNDER_BEFORE) != 0;
            thunderNow = (thunder & SoulEvents.WEATHER_THUNDER_NOW) != 0;
            command = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.cause) == SoulEvents.WEATHER_CAUSE_COMMAND;
        }
        List<Event> events = new ArrayList<>();
        if (rainNow != (from != SoulWorlds.WEATHER_CLEAR) && Events.listens(WeatherChangeEvent.class)) {
            events.add(new WeatherChangeEvent(
                    w, rainNow, command ? WeatherChangeEvent.Cause.COMMAND : WeatherChangeEvent.Cause.NATURAL));
        }
        if (thunderNow != thunderBefore && Events.listens(ThunderChangeEvent.class)) {
            events.add(new ThunderChangeEvent(
                    w, thunderNow, command ? ThunderChangeEvent.Cause.COMMAND : ThunderChangeEvent.Cause.NATURAL));
        }
        return events.isEmpty() ? null : new EventStates.Fire(e, events, null);
    }
}
