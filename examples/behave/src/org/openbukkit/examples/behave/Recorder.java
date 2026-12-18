// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.hanging.HangingEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.event.vehicle.VehicleEvent;

/**
 * Records every event of the Paper API: at start it finds all event classes of the API jar that
 * have a handler list of their own and registers one MONITOR listener for each (and a LOWEST one
 * for the mutation policy). An event is recorded with its API class name, whether it is
 * asynchronous and cancelled, and the values of all its getters, normalized ({@link Norm}).
 * Frequent timing events (ticks, chunk loading, movement of mobs) are only counted.
 */
final class Recorder implements Listener {
    /** Events that fire by timing, not by what a scenario does: only counted, never compared in order. */
    static final Set<String> NOISE = Set.of(
            "ServerTickStartEvent",
            "ServerTickEndEvent",
            "ChunkLoadEvent",
            "ChunkUnloadEvent",
            "EntityCollideWithEntityEvent",
            "BlockBreakProgressUpdateEvent",
            "PlayerChunkLoadEvent",
            "PlayerChunkUnloadEvent",
            "EntitiesLoadEvent",
            "EntitiesUnloadEvent",
            "EntityMoveEvent",
            "BlockPhysicsEvent",
            "GenericGameEvent",
            "BlockDestroyEvent",
            "ServerResourcesReloadedEvent",
            "PlayerTrackEntityEvent",
            "PlayerUntrackEntityEvent",
            "EntityAddToWorldEvent",
            "EntityRemoveFromWorldEvent",
            "ChunkPopulateEvent",
            "AsyncPlayerSendSuggestionsEvent",
            "AsyncPlayerSendCommandsEvent",
            "ServerExceptionEvent",
            "PlayerNaturallySpawnCreaturesEvent",
            "PreCreatureSpawnEvent",
            "LootGenerateEvent",
            "EntityAirChangeEvent",
            "SlimeSplitEvent",
            "BlockFormEvent",
            "BlockFadeEvent",
            "BlockSpreadEvent",
            "LeavesDecayEvent",
            "BlockGrowEvent",
            "ServerListPingEvent",
            "PaperServerListPingEvent",
            "WorldSaveEvent",
            "ClientTickEndEvent",
            "VehicleUpdateEvent",
            "AsyncStructureGenerateEvent",
            "AsyncStructureSpawnEvent",
            "StructuresLocateEvent",
            "EntityInsideBlockEvent");

    private static final Set<String> SKIP_GETTERS = Set.of(
            "getHandlers",
            "getHandlerList",
            "getEventName",
            "isAsynchronous",
            "isCancelled",
            "callEvent",
            "getClass",
            "hashCode",
            "toString");

    /** {@code -Dbehave.trace}: the stack traces of getters that throw go to the log. */
    private static final boolean TRACE = Boolean.getBoolean("behave.trace");

    private final BehavePlugin plugin;
    private final List<Map<String, Object>> events = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Integer> noise = new ConcurrentHashMap<>();
    private final Map<Class<?>, List<Method>> getters = new ConcurrentHashMap<>();
    private volatile boolean recording = true;
    final Set<String> registered = new TreeSet<>();
    final Set<String> seen = ConcurrentHashMap.newKeySet();
    /** Mutation policy: event name → action ("cancel", "uncancel", "set:<method>:<value>", "call:<target>:<method>[:<arg>...]"). */
    final Map<String, String> policy = new ConcurrentHashMap<>();

    Recorder(BehavePlugin plugin) {
        this.plugin = plugin;
    }

    /** Registers the listeners; the names of the event classes found. */
    void registerAll() {
        for (Class<? extends Event> c : eventClasses()) {
            try {
                Method m = c.getDeclaredMethod("getHandlerList");
                if (!Modifier.isStatic(m.getModifiers()) || !(m.invoke(null) instanceof HandlerList)) {
                    continue;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                continue;
            }
            try {
                Bukkit.getPluginManager()
                        .registerEvent(c, this, EventPriority.LOWEST, (l, e) -> mutate(e), plugin, false);
                Bukkit.getPluginManager()
                        .registerEvent(c, this, EventPriority.MONITOR, (l, e) -> record(e), plugin, false);
                registered.add(c.getSimpleName());
            } catch (RuntimeException | LinkageError e) {
                plugin.getLogger().fine("cannot listen to " + c.getName() + ": " + e);
            }
        }
    }

    private List<Class<? extends Event>> eventClasses() {
        List<Class<? extends Event>> out = new ArrayList<>();
        try {
            // Written by scripts/behave-test.sh: all event classes of the API as class literals.
            Object all = Class.forName("org.openbukkit.examples.behave.AllEvents")
                    .getDeclaredField("ALL")
                    .get(null);
            for (Class<?> c : (Class<?>[]) all) {
                if (Event.class.isAssignableFrom(c) && !c.isInterface()) {
                    out.add(c.asSubclass(Event.class));
                }
            }
            out.sort(Comparator.comparing(Class::getName));
            return out;
        } catch (ReflectiveOperationException | LinkageError e) {
            plugin.getLogger().info("no AllEvents list, reading the API jar");
        }
        Path jar;
        try {
            jar = Path.of(Event.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
        } catch (URISyntaxException | RuntimeException e) {
            plugin.getLogger().severe("cannot find the API jar: " + e);
            return out;
        }
        try (JarFile f = new JarFile(jar.toFile())) {
            Enumeration<JarEntry> entries = f.entries();
            List<String> names = new ArrayList<>();
            while (entries.hasMoreElements()) {
                String n = entries.nextElement().getName();
                if (n.endsWith("Event.class") && !n.contains("$")) {
                    names.add(n.substring(0, n.length() - 6).replace('/', '.'));
                }
            }
            Collections.sort(names);
            for (String n : names) {
                try {
                    Class<?> c = Class.forName(n, false, Event.class.getClassLoader());
                    if (Event.class.isAssignableFrom(c) && !c.isInterface()) {
                        out.add(c.asSubclass(Event.class));
                    }
                } catch (ClassNotFoundException | LinkageError e) {
                    plugin.getLogger().fine("no event class " + n);
                }
            }
        } catch (IOException e) {
            plugin.getLogger().severe("cannot read the API jar " + jar + ": " + e);
        }
        return out;
    }

    private void mutate(Event e) {
        String name = Norm.eventName(e.getClass());
        String p = policy.get(name);
        if (p == null || e instanceof ServerCommandEvent c && c.getCommand().startsWith("ssbehave ")) {
            return;
        }
        if (p.equals("cancel") && e instanceof Cancellable c) {
            c.setCancelled(true);
        } else if (p.equals("uncancel") && e instanceof Cancellable c) {
            c.setCancelled(false);
        } else if (p.startsWith("set:")) {
            String[] parts = p.split(":", 3);
            Fuzz.callSetter(e, parts[1], parts.length > 2 ? parts[2] : "");
        } else if (p.startsWith("call:")) {
            policy.remove(name);
            plugin.fuzz.callInside(e, plugin.call(p.substring(5).split(":")));
        } else if (p.startsWith("fuzz:")) {
            policy.remove(name);
            String[] parts = p.split(":");
            plugin.fuzz.runInside(e, Long.parseLong(parts[1]), Integer.parseInt(parts[2]));
        }
    }

    private void record(Event e) {
        String name = Norm.eventName(e.getClass());
        seen.add(name);
        if (!recording) {
            return;
        }
        if (NOISE.contains(name)) {
            noise.merge(name, 1, Integer::sum);
            return;
        }
        if (far(e) || e instanceof ServerCommandEvent c && c.getCommand().startsWith("ssbehave ")) {
            return;
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("ev", name);
        if (e.isAsynchronous()) {
            rec.put("async", true);
        } else {
            // The server tick it came in, to read the order of a scenario's ticks (not compared).
            rec.put("t", Bukkit.getCurrentTick());
        }
        if (e instanceof Cancellable c) {
            rec.put("cancelled", c.isCancelled());
        }
        Map<String, Object> fields = new TreeMap<>();
        for (Method m : getters.computeIfAbsent(Norm.apiClass(e.getClass()), Recorder::gettersOf)) {
            Object v;
            try {
                Object raw = m.invoke(e);
                // The command list whole (it is longer than lists are kept): every command counts.
                v = e instanceof org.bukkit.event.player.PlayerCommandSendEvent
                                && raw instanceof java.util.Collection<?> c
                        ? c.stream().map(String::valueOf).sorted().toList()
                        : Norm.of(raw, 1);
            } catch (InvocationTargetException ex) {
                v = "!" + ex.getCause().getClass().getSimpleName();
                if (TRACE) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, name + "." + m.getName(), ex.getCause());
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                v = "!" + ex.getClass().getSimpleName();
            }
            fields.put(m.getName(), v);
        }
        rec.put("f", fields);
        events.add(rec);
    }

    /**
     * Events of blocks and entities away from the test area (the world's own water, mobs, bees):
     * not part of a scenario. Events of the bots are always kept.
     */
    private static boolean far(Event e) {
        Location l = null;
        try {
            if (e instanceof PlayerEvent) {
                return false;
            } else if (e instanceof BlockEvent b) {
                l = b.getBlock().getLocation();
            } else if (e instanceof EntityEvent ee) {
                if (ee.getEntity() instanceof Player) {
                    return false;
                }
                l = ee.getEntity().getLocation();
            } else if (e instanceof VehicleEvent v) {
                l = v.getVehicle().getLocation();
            } else if (e instanceof HangingEvent h) {
                l = h.getEntity().getLocation();
            }
        } catch (RuntimeException ex) {
            return false;
        }
        if (l == null) {
            return false;
        }
        World main = Bukkit.getWorlds().get(0);
        return l.getWorld() != main || Math.abs(l.getX()) > 32 || Math.abs(l.getZ()) > 32 || l.getY() < Fixture.Y - 40;
    }

    static List<Method> gettersOf(Class<?> c) {
        List<Method> out = new ArrayList<>();
        Set<String> names = new TreeSet<>();
        for (Method m : c.getMethods()) {
            String n = m.getName();
            if (m.getParameterCount() == 0
                    && !Modifier.isStatic(m.getModifiers())
                    && !SKIP_GETTERS.contains(n)
                    && m.getReturnType() != void.class
                    && Norm.isApi(m.getDeclaringClass())
                    && isGetterName(n)
                    && names.add(n)) {
                m.setAccessible(true);
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(Method::getName));
        return out;
    }

    /** get/is/has... getters, and Paper's record style accessors of Adventure values (joinMessage()). */
    private static boolean isGetterName(String n) {
        return n.matches("(get|is|has|can|should|will)[A-Z].*")
                || n.equals("message")
                || n.endsWith("Message")
                || n.equals("viewers")
                || n.equals("motd")
                || n.equals("reason")
                || n.equals("title")
                || n.equals("lines");
    }

    /** The events since the last call, and the counts of the timing events. */
    Map<String, Object> take() {
        Map<String, Object> out = new LinkedHashMap<>();
        synchronized (events) {
            out.put("events", new ArrayList<>(events));
            events.clear();
        }
        out.put("noise", new TreeMap<>(noise));
        noise.clear();
        return out;
    }

    /** The names of the events since the last take (a cancelled one with "!"), for the fuzz calls. */
    List<String> takeNames() {
        List<String> out = new ArrayList<>();
        synchronized (events) {
            for (Map<String, Object> e : events) {
                out.add(e.get("ev") + (Boolean.TRUE.equals(e.get("cancelled")) ? "!" : ""));
            }
            events.clear();
        }
        return out;
    }

    void setRecording(boolean on) {
        recording = on;
    }
}
