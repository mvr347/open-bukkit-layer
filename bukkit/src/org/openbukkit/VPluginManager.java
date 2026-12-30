// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.manager.PaperPluginInstanceManager;
import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;
import java.io.File;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.Server;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginLoader;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.SimplePluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Plugins, event dispatch and Bukkit's permission registry, behind the server's
 * {@link SimplePluginManager} (which delegates to it as on Paper). Permission plugins replace the
 * public maps of that manager ({@code permissions}, {@code defaultPerms}, {@code permSubs},
 * {@code defSubs}) by reflection, so every method here reads those fields anew. The plugins are
 * those of Paper's {@link PaperPluginInstanceManager} (its {@code plugins} and {@code lookupNames},
 * which plugin managers like PlugManX edit by reflection), behind Paper's
 * {@link PaperPluginManagerImpl}, the object plugins find in {@code SimplePluginManager.paperPluginManager}.
 */
public abstract class VPluginManager implements org.bukkit.plugin.PluginManager {
    static final java.lang.invoke.MethodHandle NEW = Impl.constructor(VPluginManager.class, SimplePluginManager.class);

    /** The loaded plugins in load order and by lower-case name ({@code PaperPluginManagerImpl.instanceManager}). */
    final PaperPluginInstanceManager instances = new PaperPluginInstanceManager();
    /** Names of the plugins loaded from a {@code paper-plugin.yml}. */
    final Set<String> paperPlugins = new HashSet<>();
    /** Plugins an admin disabled for good: not loaded, listed as disabled. */
    final Map<String, Layer.Candidate> parked = new LinkedHashMap<>();
    /** Every plugin found at start: those that did not load are listed as disabled, as on Paper. */
    final Map<String, Layer.Candidate> found = new LinkedHashMap<>();
    /** The manager plugins see. */
    final SimplePluginManager spm;
    /** The plugins whose enabling was tried, whether it worked or not. */
    private final Set<Plugin> enableTried = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    protected VPluginManager(SimplePluginManager spm) {
        this.spm = spm;
    }

    static VPluginManager create(Server server, SimpleCommandMap commandMap) {
        SimplePluginManager spm = new SimplePluginManager(server, commandMap);
        try {
            VPluginManager pm = (VPluginManager) NEW.invokeExact(spm);
            spm.paperPluginManager = new PaperPluginManagerImpl(pm, pm.instances);
            return pm;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private static UnsupportedOperationException unsupported(String what) {
        return new UnsupportedOperationException(
                "Open Bukkit Layer: PluginManager." + what + " is not implemented yet");
    }

    // ----- Plugins

    @Override
    public void registerInterface(Class<? extends PluginLoader> loader) {
        throw unsupported("registerInterface");
    }

    @Override
    public Plugin[] loadPlugins(File directory) {
        return loadPlugins(directory, List.of());
    }

    public Plugin[] loadPlugins(File directory, List<File> extraPluginJars) {
        if (!directory.isDirectory()) {
            throw new IllegalArgumentException("Directory must be a directory");
        }
        List<File> files = new java.util.ArrayList<>();
        File[] jars = directory.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars != null) {
            java.util.Arrays.sort(jars);
            files.addAll(List.of(jars));
        }
        files.addAll(extraPluginJars);
        return loadPlugins(files.toArray(File[]::new));
    }

    /**
     * One load at a time. Not the manager's own lock, which every lookup of a plugin takes: a
     * plugin loaded on a thread of its own may wait for a world, whose listeners look plugins up.
     */
    private final Object loads = new Object();

    @Override
    public Plugin[] loadPlugins(File[] files) {
        synchronized (loads) {
            return RuntimeLoads.load(List.of(files)).toArray(Plugin[]::new);
        }
    }

    @Override
    public Plugin loadPlugin(File file)
            throws org.bukkit.plugin.InvalidPluginException, org.bukkit.plugin.UnknownDependencyException {
        synchronized (loads) {
            return RuntimeLoads.loadOne(file);
        }
    }

    /** Lists a created plugin. */
    synchronized void loaded(Plugin plugin) {
        instances.loadPlugin(plugin);
    }

    /** Takes a plugin out of the list. */
    synchronized void forget(Plugin plugin) {
        instances.forget(plugin);
    }

    @Override
    public synchronized Plugin getPlugin(String name) {
        return instances.getPlugin(name);
    }

    @Override
    public synchronized Plugin[] getPlugins() {
        return instances.getPlugins();
    }

    @Override
    public boolean isPluginEnabled(String name) {
        Plugin p = getPlugin(name);
        return p != null && p.isEnabled();
    }

    @Override
    public boolean isPluginEnabled(Plugin plugin) {
        return instances.isPluginEnabled(plugin);
    }

    private static final Method SET_ENABLED;

    static {
        try {
            SET_ENABLED = JavaPlugin.class.getDeclaredMethod("setEnabled", boolean.class);
            SET_ENABLED.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public void enablePlugin(Plugin plugin) {
        if (plugin.isEnabled() || !(plugin instanceof JavaPlugin java)) {
            return;
        }
        enableTried.add(plugin);
        if (java.getClass().getClassLoader() instanceof VPluginClassLoader loader && loader.worldEditAdapter != null) {
            System.setProperty("worldedit.bukkit.adapter", loader.worldEditAdapter);
        }
        try {
            plugin.getLogger().info("Enabling " + plugin.getPluginMeta().getDisplayName());
            SET_ENABLED.invoke(java, true);
            if (plugin.isEnabled()) {
                NativeServices.bridge(plugin, true);
                callEvent(new org.bukkit.event.server.PluginEnableEvent(plugin));
                PacketTranslations.check();
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR, "Error enabling " + plugin.getName() + ": " + Native.trace(e.getCause()));
            failedEnable(plugin);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Error enabling " + plugin.getName() + ": " + Native.trace(t));
            failedEnable(plugin);
        }
        // Before an entity loads: its health would be cut to the old maximum and saved so.
        NmsMode.syncAttributeMaxima();
        reportHosted();
        if (!Commands.register()) {
            Commands.updateAll();
        }
    }

    /**
     * Whether enabling the plugin was tried: the layer's own paths that enable a plugin early (a
     * world's generator before the start enabled its plugin) never enable one a second time, as
     * Paper enables each plugin once.
     */
    boolean enableTried(Plugin plugin) {
        return enableTried.contains(plugin);
    }

    /**
     * A plugin whose {@code onEnable} threw is disabled again, as Paper does: what it registered
     * before it failed (listeners, packet listeners, tasks) is removed instead of running half set up.
     */
    private void failedEnable(Plugin plugin) {
        if (plugin.isEnabled()) {
            disablePlugin(plugin);
        }
    }

    /** Paper's message for a plugin whose {@code onDisable} threw, with the trace below it. */
    private static void disableFailed(Plugin plugin, Throwable t) {
        Native.log(
                SoulCore.LOG_LEVEL_ERROR,
                "Error occurred while disabling " + plugin.getDescription().getFullName() + "\n" + Native.trace(t));
    }

    @Override
    public void disablePlugin(Plugin plugin) {
        if (!plugin.isEnabled() || !(plugin instanceof JavaPlugin java)) {
            return;
        }
        plugin.getLogger().info("Disabling " + plugin.getPluginMeta().getDisplayName());
        NativeServices.bridge(plugin, false);
        try {
            SET_ENABLED.invoke(java, false);
        } catch (java.lang.reflect.InvocationTargetException e) {
            disableFailed(plugin, e.getCause());
        } catch (Throwable t) {
            disableFailed(plugin, t);
        }
        try {
            callEvent(new org.bukkit.event.server.PluginDisableEvent(plugin));
        } catch (Throwable t) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Error passing PluginDisableEvent of " + plugin.getName() + ": " + Native.trace(t));
        }
        Layer.server.scheduler.cancelTasks(plugin);
        ChunkLoads.dropPlugin(null, plugin);
        Layer.server.services.unregisterAll(plugin);
        HandlerList.unregisterAll(plugin);
        Layer.server.messenger.unregisterIncomingPluginChannel(plugin);
        Layer.server.messenger.unregisterOutgoingPluginChannel(plugin);
        PluginCalls.closed(plugin);
        reportHosted();
        Commands.updateAll();
    }

    /**
     * Tells the server the plugins and their state for {@code /plugins}, {@code /version <plugin>}
     * and Query, in the {@code Bukkit} or {@code Paper} group as on Paper.
     */
    synchronized void reportHosted() {
        List<PluginMeta> list = new java.util.ArrayList<>();
        Map<String, java.io.File> files = new HashMap<>();
        Set<String> paper = new HashSet<>(paperPlugins);
        Map<String, Plugin> loaded = new HashMap<>();
        for (Plugin p : instances.getPlugins()) {
            list.add(p.getPluginMeta());
            loaded.putIfAbsent(p.getPluginMeta().getName(), p);
            if (p.getClass().getClassLoader() instanceof VPluginClassLoader loader) {
                files.putIfAbsent(p.getPluginMeta().getName(), loader.jar());
            }
        }
        Set<String> listed = new HashSet<>(loaded.keySet());
        for (Map<String, Layer.Candidate> other : List.of(parked, found)) {
            for (Layer.Candidate c : other.values()) {
                if (listed.add(c.description().getName())) {
                    list.add(c.description());
                    files.put(c.description().getName(), c.file());
                    if (c.paper()) {
                        paper.add(c.description().getName());
                    }
                }
            }
        }
        PluginAdmin.told = list.stream()
                .map(meta -> PluginAdmin.told(
                        meta,
                        loaded.get(meta.getName()),
                        paper.contains(meta.getName()) ? "Paper" : "Bukkit",
                        files.get(meta.getName())))
                .toList();
        int count = Math.min(list.size(), SoulHosting.HOSTING_LIMITS_MAX_HOSTED_PLUGINS);
        Native.Scratch s = Native.scratch();
        MemorySegment records = s.alloc(Math.max(1, count) * SoulHosting.HostedPlugin.SIZE);
        for (int i = 0; i < count; i++) {
            PluginMeta meta = list.get(i);
            Plugin p = loaded.get(meta.getName());
            MemorySegment r = records.asSlice(i * SoulHosting.HostedPlugin.SIZE, SoulHosting.HostedPlugin.SIZE);
            r.set(JAVA_INT, SoulHosting.HostedPlugin.size, (int) SoulHosting.HostedPlugin.SIZE);
            r.set(JAVA_INT, SoulHosting.HostedPlugin.enabled, p != null && p.isEnabled() ? 1 : 0);
            String group = paper.contains(meta.getName()) ? "Paper" : "Bukkit";
            hostedStr(s, r, SoulHosting.HostedPlugin.group, group, 256);
            hostedStr(s, r, SoulHosting.HostedPlugin.name, meta.getName(), 256);
            hostedStr(s, r, SoulHosting.HostedPlugin.version, meta.getVersion(), 256);
            hostedStr(s, r, SoulHosting.HostedPlugin.description, meta.getDescription(), 4096);
            hostedStr(s, r, SoulHosting.HostedPlugin.authors, String.join(", ", meta.getAuthors()), 4096);
            hostedStr(s, r, SoulHosting.HostedPlugin.website, meta.getWebsite(), 256);
        }
        int status = SoulHosting.set_hosted(Native.plugin, s.items(records, count));
        if (status != SoulCore.STATUS_OK) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "The server refused the plugin list (status " + status + ")");
        }
        Generators.offer(instances.getPlugins());
    }

    /** Writes {@code text} (null as empty, cut to {@code max} UTF-8 bytes) as a Str field. */
    private static void hostedStr(Native.Scratch s, MemorySegment record, long offset, String text, int max) {
        String t = text == null ? "" : text;
        byte[] bytes = t.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > max) {
            int end = max;
            while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
                end--;
            }
            t = new String(bytes, 0, end, java.nio.charset.StandardCharsets.UTF_8);
        }
        record.asSlice(offset, SoulCore.Str.SIZE).copyFrom(s.str(t));
    }

    @Override
    public void disablePlugins() {
        List<Plugin> list = new java.util.ArrayList<>(List.of(instances.getPlugins()));
        Collections.reverse(list);
        for (Plugin p : list) {
            disablePlugin(p);
        }
    }

    @Override
    public void clearPlugins() {
        disablePlugins();
        instances.clearPlugins();
        paperPlugins.clear();
        reportHosted();
        HandlerList.unregisterAll();
        clearPermissions();
    }

    @Override
    public boolean isTransitiveDependency(PluginMeta plugin, PluginMeta depend) {
        return isTransitiveDepend(plugin, depend, new HashSet<>());
    }

    private boolean isTransitiveDepend(PluginMeta plugin, PluginMeta depend, Set<String> seen) {
        if (!seen.add(plugin.getName())) {
            return false;
        }
        List<String> direct = new java.util.ArrayList<>(plugin.getPluginDependencies());
        direct.addAll(plugin.getPluginSoftDependencies());
        for (String name : direct) {
            if (name.equals(depend.getName()) || depend.getProvidedPlugins().contains(name)) {
                return true;
            }
            Plugin p = getPlugin(name);
            if (p != null && isTransitiveDepend(p.getPluginMeta(), depend, seen)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean useTimings() {
        return false;
    }

    // ----- Events

    @Override
    public void registerEvents(Listener listener, Plugin plugin) {
        if (!plugin.isEnabled()) {
            throw new org.bukkit.plugin.IllegalPluginAccessException(
                    "Plugin attempted to register " + listener + " while not enabled");
        }
        createRegisteredListeners(listener, plugin).forEach((type, listeners) -> {
            handlers(type).registerAll(listeners);
            Events.listened(type);
        });
    }

    /** The handlers of a listener by their event, not registered yet ({@code PluginLoader.createRegisteredListeners}). */
    static Map<Class<? extends Event>, Set<RegisteredListener>> createRegisteredListeners(
            Listener listener, Plugin plugin) {
        Map<Class<? extends Event>, Set<RegisteredListener>> out = new HashMap<>();
        Set<Method> methods = new HashSet<>(List.of(listener.getClass().getMethods()));
        methods.addAll(List.of(listener.getClass().getDeclaredMethods()));
        for (Method m : methods) {
            EventHandler handler = m.getAnnotation(EventHandler.class);
            if (handler == null
                    || m.isBridge()
                    || m.isSynthetic()
                    || m.getParameterCount() != 1
                    || !Event.class.isAssignableFrom(m.getParameterTypes()[0])) {
                continue;
            }
            Class<? extends Event> type = m.getParameterTypes()[0].asSubclass(Event.class);
            m.setAccessible(true);
            EventExecutor executor = EventExecutor.create(m, type);
            out.computeIfAbsent(type, t -> new java.util.LinkedHashSet<>())
                    .add(new RegisteredListener(
                            listener, executor, handler.priority(), plugin, handler.ignoreCancelled()));
        }
        return out;
    }

    @Override
    public void registerEvent(
            Class<? extends Event> event,
            Listener listener,
            EventPriority priority,
            EventExecutor executor,
            Plugin plugin) {
        registerEvent(event, listener, priority, executor, plugin, false);
    }

    @Override
    public void registerEvent(
            Class<? extends Event> event,
            Listener listener,
            EventPriority priority,
            EventExecutor executor,
            Plugin plugin,
            boolean ignoreCancelled) {
        if (!plugin.isEnabled()) {
            throw new org.bukkit.plugin.IllegalPluginAccessException(
                    "Plugin attempted to register " + event + " while not enabled");
        }
        handlers(event).register(new RegisteredListener(listener, executor, priority, plugin, ignoreCancelled));
        Events.listened(event);
    }

    /**
     * The handler list of an event class (its static {@code getHandlerList()}), looked up once per
     * class: events ask for it each time they are fired.
     */
    static HandlerList handlers(Class<?> type) {
        return HANDLER_LISTS.get(type);
    }

    private static final ClassValue<HandlerList> HANDLER_LISTS = new ClassValue<>() {
        @Override
        protected HandlerList computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && Event.class.isAssignableFrom(c); c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod("getHandlerList");
                    m.setAccessible(true);
                    return (HandlerList) m.invoke(null);
                } catch (NoSuchMethodException e) {
                    // try the superclass
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            throw new org.bukkit.plugin.IllegalPluginAccessException(
                    type.getName() + " has no static getHandlerList()");
        }
    };

    /** As Paper: a synchronous event only on the main thread (or while the server stops), an asynchronous one only off it. */
    @Override
    public void callEvent(Event event) {
        if (event.isAsynchronous()) {
            if (!Ctx.offMain()) {
                throw new IllegalStateException(event.getEventName() + " may only be triggered asynchronously.");
            }
        } else if (!Layer.server.isStopping()) {
            PaperRefusals.syncEvent(event.getEventName());
        }
        fire(event);
    }

    /** Calls the listeners of an event the server fires, on the thread it fires it on. */
    void fire(Event event) {
        call(event, null);
    }

    /**
     * The callback whose code runs the listeners of an asynchronous event on this thread (Paper
     * runs them off the main thread): its context's address, 0 outside a callback. A callback
     * nested in them (an event of another world that this thread runs for it) is not asynchronous.
     */
    private static final ThreadLocal<Long> ASYNC_EVENT = new ThreadLocal<>();

    static boolean inAsyncEvent() {
        Long frame = ASYNC_EVENT.get();
        return frame != null && frame == frame();
    }

    /** The callback this thread runs, as {@link #ASYNC_EVENT} names it. */
    private static long frame() {
        return Ctx.callback().address();
    }

    /** Calls the listeners of one priority ({@code null}: all) of an event. */
    void call(Event event, EventPriority only) {
        boolean async = event.isAsynchronous() && !inAsyncEvent();
        Long outer = async ? ASYNC_EVENT.get() : null;
        if (async) {
            ASYNC_EVENT.set(frame());
        }
        try {
            for (RegisteredListener listener : event.getHandlers().getRegisteredListeners()) {
                if (only != null && listener.getPriority() != only) {
                    continue;
                }
                callListener(event, listener);
            }
        } finally {
            if (async) {
                if (outer == null) {
                    ASYNC_EVENT.remove();
                } else {
                    ASYNC_EVENT.set(outer);
                }
            }
        }
    }

    /** Calls one listener of an event when its plugin is enabled; what it throws is logged. */
    static void callListener(Event event, RegisteredListener listener) {
        if (!listener.getPlugin().isEnabled()) {
            return;
        }
        boolean onTick = !event.isAsynchronous();
        long outer = onTick ? PluginTimings.enter() : 0L;
        long start = System.nanoTime();
        try {
            listener.callEvent(event);
        } catch (Throwable t) {
            CompatCheck.recordError(listener.getPlugin().getName(), event.getEventName(), t);
            RepeatedErrors.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Could not pass event " + event.getEventName() + " to "
                            + listener.getPlugin().getPluginMeta().getDisplayName(),
                    t);
        } finally {
            long tookNs = System.nanoTime() - start;
            if (onTick) {
                PluginTimings.leaveEvent(
                        listener.getPlugin().getName(),
                        event.getEventName(),
                        listener.getListener().getClass(),
                        outer,
                        tookNs);
            }
            long tookMs = tookNs / 1_000_000;
            if (tookMs >= PerfMonitor.SLOW_EVENT_MS) {
                PerfMonitor.recordEvent(
                        listener.getPlugin().getName(),
                        event.getEventName(),
                        listener.getListener().getClass().getName(),
                        tookMs);
            }
        }
    }

    // ----- Permissions (Bukkit's registry semantics, on the public maps)

    /** The permission manager a plugin put in place of the server's ({@code overridePermissionManager}), null for none. */
    private volatile io.papermc.paper.plugin.PermissionManager permissionOverride;

    /** Paper's {@code overridePermissionManager}: the permission methods go to {@code manager}; null restores the server's. */
    @Override
    public void overridePermissionManager(
            org.bukkit.plugin.Plugin plugin, io.papermc.paper.plugin.PermissionManager manager) {
        // This manager (or Bukkit's view of it) as the override is the server's own.
        permissionOverride = manager == this || manager == spm ? null : manager;
    }

    @Override
    public Permission getPermission(String name) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            return o.getPermission(name);
        }
        return spm.permissions.get(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public void addPermission(Permission perm) {
        addPermission(perm, true);
    }

    void addPermission(Permission perm, boolean dirty) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.addPermission(perm);
            return;
        }
        String name = perm.getName().toLowerCase(Locale.ROOT);
        if (spm.permissions.containsKey(name)) {
            throw new IllegalArgumentException("The permission " + name + " is already defined!");
        }
        spm.permissions.put(name, perm);
        calculateDefault(perm, dirty);
    }

    @Override
    public void addPermissions(List<Permission> perms) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.addPermissions(perms);
            return;
        }
        for (Permission p : perms) {
            addPermission(p, false);
        }
        dirtyPermissibles();
    }

    @Override
    public Set<Permission> getDefaultPermissions(boolean op) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            return o.getDefaultPermissions(op);
        }
        return Set.copyOf(spm.defaultPerms.get(op));
    }

    @Override
    public void removePermission(Permission perm) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.removePermission(perm);
            return;
        }
        removePermission(perm.getName());
    }

    @Override
    public void removePermission(String name) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.removePermission(name);
            return;
        }
        Permission removed = spm.permissions.remove(name.toLowerCase(Locale.ROOT));
        if (removed != null) {
            spm.defaultPerms.get(true).remove(removed);
            spm.defaultPerms.get(false).remove(removed);
        }
    }

    @Override
    public void recalculatePermissionDefaults(Permission perm) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.recalculatePermissionDefaults(perm);
            return;
        }
        if (perm != null && spm.permissions.containsKey(perm.getName().toLowerCase(Locale.ROOT))) {
            spm.defaultPerms.get(true).remove(perm);
            spm.defaultPerms.get(false).remove(perm);
            calculateDefault(perm, true);
        }
    }

    private void calculateDefault(Permission perm, boolean dirty) {
        PermissionDefault def = perm.getDefault();
        if (def == PermissionDefault.OP || def == PermissionDefault.TRUE) {
            spm.defaultPerms.get(true).add(perm);
            if (dirty) {
                dirty(true);
            }
        }
        if (def == PermissionDefault.NOT_OP || def == PermissionDefault.TRUE) {
            spm.defaultPerms.get(false).add(perm);
            if (dirty) {
                dirty(false);
            }
        }
    }

    void dirtyPermissibles() {
        dirty(true);
        dirty(false);
    }

    private void dirty(boolean op) {
        for (Permissible p : getDefaultPermSubscriptions(op)) {
            p.recalculatePermissions();
        }
    }

    @Override
    public void subscribeToPermission(String permission, Permissible permissible) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.subscribeToPermission(permission, permissible);
            return;
        }
        spm.permSubs
                .computeIfAbsent(permission.toLowerCase(Locale.ROOT), k -> new WeakHashMap<>())
                .put(permissible, true);
    }

    @Override
    public void unsubscribeFromPermission(String permission, Permissible permissible) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.unsubscribeFromPermission(permission, permissible);
            return;
        }
        String name = permission.toLowerCase(Locale.ROOT);
        Map<Permissible, Boolean> map = spm.permSubs.get(name);
        if (map != null) {
            map.remove(permissible);
            if (map.isEmpty()) {
                spm.permSubs.remove(name);
            }
        }
    }

    @Override
    public Set<Permissible> getPermissionSubscriptions(String permission) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            return o.getPermissionSubscriptions(permission);
        }
        Map<Permissible, Boolean> map = spm.permSubs.get(permission.toLowerCase(Locale.ROOT));
        return map == null ? Set.of() : Set.copyOf(map.keySet());
    }

    @Override
    public void subscribeToDefaultPerms(boolean op, Permissible permissible) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.subscribeToDefaultPerms(op, permissible);
            return;
        }
        spm.defSubs.computeIfAbsent(op, k -> new WeakHashMap<>()).put(permissible, true);
    }

    @Override
    public void unsubscribeFromDefaultPerms(boolean op, Permissible permissible) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.unsubscribeFromDefaultPerms(op, permissible);
            return;
        }
        Map<Permissible, Boolean> map = spm.defSubs.get(op);
        if (map != null) {
            map.remove(permissible);
            if (map.isEmpty()) {
                spm.defSubs.remove(op);
            }
        }
    }

    @Override
    public Set<Permissible> getDefaultPermSubscriptions(boolean op) {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            return o.getDefaultPermSubscriptions(op);
        }
        Map<Permissible, Boolean> map = spm.defSubs.get(op);
        return map == null ? Set.of() : Set.copyOf(map.keySet());
    }

    @Override
    public Set<Permission> getPermissions() {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            return o.getPermissions();
        }
        return new HashSet<>(spm.permissions.values());
    }

    @Override
    public void clearPermissions() {
        io.papermc.paper.plugin.PermissionManager o = permissionOverride;
        if (o != null) {
            o.clearPermissions();
            return;
        }
        spm.permissions.clear();
        spm.defaultPerms.get(true).clear();
        spm.defaultPerms.get(false).clear();
    }
}
