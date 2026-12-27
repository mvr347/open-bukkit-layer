// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.MemoryLayout.PathElement.groupElement;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Notice.command;
import static org.openbukkit.Notice.error;
import static org.openbukkit.Notice.faulty;
import static org.openbukkit.Notice.tell;
import static org.openbukkit.Notice.text;
import static org.openbukkit.Notice.value;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The manager of single plugins behind the server's {@code soulshale plugins} command (the
 * service {@code soulshale.plugin-manager}): enables, disables and reloads one plugin (with the
 * plugins that need it) and loads a jar added while the server runs. Reloading all plugins is
 * the server's: it loads the whole layer anew. A plugin disabled here stays disabled after a
 * restart ({@code plugins/openbukkit/disabled-plugins.txt}) until it is enabled again.
 */
final class PluginAdmin {
    private PluginAdmin() {}

    /** The service name and its operations (the server's {@code manager_op}). */
    private static final String SERVICE = "soulshale.plugin-manager";

    private static final int ENABLE = 1;
    private static final int DISABLE = 2;
    private static final int RELOAD = 3;
    private static final int LOAD = 4;
    /**
     * The service's records (the server's {@code ManagerTable} and {@code ManagerRequest}): not part
     * of the plugin ABI, so they are built from its generated layouts here.
     */
    private static final StructLayout TABLE = MemoryLayout.structLayout(
            JAVA_INT.withName("size"),
            MemoryLayout.paddingLayout(ADDRESS.byteSize() - JAVA_INT.byteSize()),
            ADDRESS.withName("run"));

    private static final StructLayout REQUEST = MemoryLayout.structLayout(
            JAVA_INT.withName("size"),
            JAVA_INT.withName("op"),
            SoulCore.Str.LAYOUT.withName("name"),
            ADDRESS.withName("sender"));
    private static final long TABLE_SIZE = TABLE.byteOffset(groupElement("size"));
    private static final long TABLE_RUN = TABLE.byteOffset(groupElement("run"));
    private static final long REQUEST_SIZE = REQUEST.byteOffset(groupElement("size"));
    private static final long OP = REQUEST.byteOffset(groupElement("op"));
    private static final long NAME = REQUEST.byteOffset(groupElement("name"));
    private static final long SENDER = REQUEST.byteOffset(groupElement("sender"));
    /** The plugins disabled for good, one name per line. */
    private static final String PARKED = "disabled-plugins.txt";
    /** Whether the warning about reloading a single plugin was given. */
    private static boolean warned;

    /** Offers the service to the server ({@code load}). */
    static void provide() {
        MemorySegment table = Arena.global().allocate(TABLE);
        table.set(JAVA_INT, TABLE_SIZE, (int) TABLE.byteSize());
        table.set(
                ADDRESS, TABLE_RUN, Native.upcall(PluginAdmin.class, "run", FunctionDescriptor.of(JAVA_INT, ADDRESS)));
        int status =
                SoulLifecycle.provide_service(Native.plugin, Native.scratch().str(SERVICE), 1, table);
        if (status != SoulCore.STATUS_OK) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "The server took no plugin manager (" + status
                            + "): /soulshale plugins cannot act on Java plugins");
        }
    }

    /** The service's function: takes the request and runs it on the main thread. */
    private static int run(MemorySegment request) {
        try {
            MemorySegment r = request.reinterpret(REQUEST.byteSize());
            if (Integer.toUnsignedLong(r.get(JAVA_INT, REQUEST_SIZE)) < REQUEST.byteSize()) {
                return SoulCore.STATUS_INVALID_ARGUMENT;
            }
            int op = r.get(JAVA_INT, OP);
            String name = Native.string(r.asSlice(NAME, SoulCore.Str.SIZE)).strip();
            CommandSender who = Commands.sender(r.get(ADDRESS, SENDER));
            if (who == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            Layer.server.scheduler.onMain(() -> handle(op, name, who));
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Plugin manager: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        }
    }

    private static void handle(int op, String name, CommandSender who) {
        try {
            switch (op) {
                case ENABLE -> enable(name, who);
                case DISABLE -> disable(name, who);
                case RELOAD -> reload(name, who);
                case LOAD -> load(name, who);
                default -> tell(who, error("There is no plugin operation " + op + "."));
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Plugin manager: " + Native.trace(t));
            tell(who, error("That failed: " + t), text(" Details are in the server log."));
        } finally {
            Layer.server.pluginManager.reportHosted();
            if (!Commands.register()) {
                Commands.updateAll();
            }
        }
    }

    private static void unknown(String name, CommandSender who) {
        tell(who, error("There is no plugin named "), faulty(name), error("."));
    }

    private static Layer layer() {
        return Layer.instance;
    }

    private static VPluginManager manager() {
        return Layer.server.pluginManager;
    }

    private static JavaPlugin find(String name) {
        return manager().getPlugin(name) instanceof JavaPlugin p ? p : null;
    }

    /** The loaded plugins that need {@code plugin} ({@code depend}, also through others), in load order. */
    private static List<JavaPlugin> dependents(JavaPlugin plugin) {
        Set<String> names = new HashSet<>();
        names.add(plugin.getName());
        names.addAll(plugin.getDescription().getProvides());
        List<JavaPlugin> out = new ArrayList<>();
        for (JavaPlugin p : layer().plugins) {
            if (p != plugin && p.getDescription().getDepend().stream().anyMatch(names::contains)) {
                out.add(p);
                names.add(p.getName());
                names.addAll(p.getDescription().getProvides());
            }
        }
        return out;
    }

    private static String names(Collection<? extends Plugin> plugins) {
        return String.join(", ", plugins.stream().map(Plugin::getName).toList());
    }

    // ----- Operations

    private static void disable(String name, CommandSender who) {
        JavaPlugin plugin = find(name);
        if (plugin == null) {
            if (parkedCandidate(name) != null) {
                tell(who, faulty(name), error(" is disabled already."));
            } else {
                unknown(name, who);
            }
            return;
        }
        List<JavaPlugin> chain = new ArrayList<>(dependents(plugin));
        chain.addFirst(plugin);
        if (chain.stream().noneMatch(Plugin::isEnabled)) {
            tell(who, faulty(plugin.getName()), error(" is disabled already."));
            return;
        }
        for (JavaPlugin p : chain.reversed()) {
            manager().disablePlugin(p);
        }
        park(chain.stream().map(Plugin::getName).toList(), List.of());
        List<JavaPlugin> others = chain.subList(1, chain.size());
        tell(
                who,
                text("Disabled "),
                value(plugin.getName()),
                text(others.isEmpty() ? "" : " and the plugins that need it: "),
                value(names(others)),
                text(
                        others.isEmpty()
                                ? ". It stays disabled after a restart until "
                                : ". They stay disabled after a restart until "),
                command("/soulshale plugins enable " + plugin.getName()),
                text("."));
    }

    private static void enable(String name, CommandSender who) {
        JavaPlugin plugin = find(name);
        if (plugin == null) {
            Layer.Candidate c = parkedCandidate(name);
            if (c == null) {
                c = onDisk(name);
            }
            if (c == null) {
                unknown(name, who);
                return;
            }
            park(List.of(), List.of(c.description().getName()));
            if (!reloadBare(c, who)) {
                loadAndEnable(List.of(c), who);
            }
            return;
        }
        if (plugin.isEnabled()) {
            tell(who, faulty(plugin.getName()), error(" is enabled already."));
            return;
        }
        List<String> missing = plugin.getDescription().getDepend().stream()
                .filter(d -> !manager().isPluginEnabled(d))
                .toList();
        if (!missing.isEmpty()) {
            tell(
                    who,
                    error(plugin.getName() + " needs "),
                    faulty(String.join(", ", missing)),
                    error("."),
                    text(" Enable that first: "),
                    command("/soulshale plugins enable " + missing.getFirst()));
            return;
        }
        manager().enablePlugin(plugin);
        park(List.of(), List.of(plugin.getName()));
        if (!plugin.isEnabled()) {
            tell(who, faulty(plugin.getName()), error(" failed to enable."), text(" Details are in the server log."));
            return;
        }
        List<JavaPlugin> off =
                dependents(plugin).stream().filter(p -> !p.isEnabled()).toList();
        tell(
                who,
                text("Enabled "),
                value(plugin.getName() + " " + plugin.getDescription().getVersion()),
                text(off.isEmpty() ? "." : ". Still disabled: "),
                value(names(off)));
    }

    private static void reload(String name, CommandSender who) {
        JavaPlugin plugin = find(name);
        if (plugin == null) {
            tell(
                    who,
                    error("No plugin named "),
                    faulty(name),
                    error(" is loaded."),
                    text(" Enable it first: "),
                    command("/soulshale plugins enable " + name));
            return;
        }
        warnOnce(who);
        List<JavaPlugin> chain = new ArrayList<>(dependents(plugin));
        chain.addFirst(plugin);
        reloadChain(chain, who);
    }

    /**
     * {@code Server.reload}: every plugin disabled (dependents first), loaded anew from its jar
     * and enabled again in load order.
     */
    static void reloadAll(CommandSender who) {
        List<JavaPlugin> chain = new ArrayList<>();
        for (Plugin p : manager().getPlugins()) {
            if (p instanceof JavaPlugin j) {
                chain.add(j);
            }
        }
        reloadChain(chain, who);
    }

    /** Disables the plugins (in reverse order), forgets them and loads and enables their jars again in order. */
    private static void reloadChain(List<JavaPlugin> chain, CommandSender who) {
        ServerPing.reloading(List.copyOf(chain), () -> reloadNow(chain, who));
    }

    private static void reloadNow(List<JavaPlugin> chain, CommandSender who) {
        for (JavaPlugin p : chain.reversed()) {
            manager().disablePlugin(p);
        }
        Map<String, File> jars = new LinkedHashMap<>();
        for (JavaPlugin p : chain) {
            File jar = null;
            if (p.getClass().getClassLoader() instanceof VPluginClassLoader loader) {
                jar = loader.jar();
                layer().forget(p, loader);
                try {
                    loader.close();
                } catch (IOException e) {
                    // the jar stays open until the loader is collected
                }
            } else {
                layer().plugins.remove(p);
                manager().forget(p);
            }
            jars.put(p.getName(), jar);
        }
        List<Layer.Candidate> fresh = new ArrayList<>();
        for (var e : jars.entrySet()) {
            Layer.Candidate c = onDisk(e.getKey());
            if (c == null && e.getValue() != null && e.getValue().isFile()) {
                c = describe(e.getValue());
            }
            if (c == null) {
                tell(who, error("The jar of "), faulty(e.getKey()), error(" is gone, it stays unloaded."));
            } else {
                fresh.add(c);
            }
        }
        loadAndEnable(fresh, who);
    }

    private static void load(String file, CommandSender who) {
        if (!file.endsWith(".jar") || file.contains("/") || file.contains("\\")) {
            tell(
                    who,
                    faulty(file),
                    error(" is no file name of a plugin."),
                    text(" Give the name of a .jar in the plugins folder."));
            return;
        }
        File jar = pluginsDir().resolve(file).toFile();
        if (!jar.isFile()) {
            tell(who, error("There is no file "), faulty("plugins/" + file), error("."));
            return;
        }
        Layer.Candidate c = describe(jar);
        if (c == null) {
            tell(who, faulty(file), error(" is no plugin."), text(" It has no plugin.yml or paper-plugin.yml."));
            return;
        }
        String name = c.description().getName();
        if (manager().getPlugin(name) != null) {
            tell(
                    who,
                    error("A plugin named "),
                    faulty(name),
                    error(" is loaded already."),
                    text(" Load it anew: "),
                    command("/soulshale plugins reload " + name));
            return;
        }
        park(List.of(), List.of(name));
        if (!reloadBare(c, who)) {
            loadAndEnable(List.of(c), who);
        }
    }

    /**
     * A layer loaded without plugins subscribed no player events but joins and quits and offers
     * no permissions (#708): a plugin added now would miss them until the next start. Instead
     * the whole layer loads anew ({@code soulshale plugins reload}, as the sender), which loads
     * every jar of the plugins folder with all it needs; the server answers when it is done.
     * Whether it did.
     */
    private static boolean reloadBare(Layer.Candidate c, CommandSender who) {
        if (!layer().bare) {
            return false;
        }
        tell(
                who,
                text("Loading "),
                value(c.description().getName() + " " + c.description().getVersion()),
                text(". The Java plugin layer started without plugins and loads anew with it."));
        if (!Layer.server.dispatchCommand(who, "soulshale:soulshale plugins reload")) {
            tell(
                    who,
                    error("The Java plugins could not be reloaded."),
                    text(" Load "),
                    value(c.description().getName()),
                    text(" with them: "),
                    command("/soulshale plugins reload"));
        }
        return true;
    }

    /** Loads and enables plugins in the given order (dependencies first). */
    private static void loadAndEnable(List<Layer.Candidate> candidates, CommandSender who) {
        Layer layer = layer();
        int kinds = layer.kinds.size();
        int packets = layer.packetEvents.size();
        Set<String> batch = new HashSet<>();
        List<JavaPlugin> loaded = new ArrayList<>();
        for (Layer.Candidate c : candidates) {
            String name = c.description().getName();
            List<String> missing = c.description().getDepend().stream()
                    .filter(d -> !manager().isPluginEnabled(d) && !batch.contains(d))
                    .toList();
            if (!missing.isEmpty()) {
                tell(who, error(name + " needs "), faulty(String.join(", ", missing)), error(", it is not loaded."));
                continue;
            }
            if (!NmsMode.attached() && NmsMode.usesInternals(c.file(), Layer.replacedInternals(name)) != null) {
                tell(
                        who,
                        faulty(name),
                        error(" uses Minecraft's internals, which are not loaded now."),
                        text(" Load it with them: "),
                        command("/soulshale plugins reload"));
                continue;
            }
            try {
                Layer.Created created = layer.create(c);
                layer.onLoad(created);
                if (manager().getPlugin(name) == created.plugin()) {
                    loaded.add(created.plugin());
                    batch.add(name);
                    batch.addAll(c.description().getProvides());
                    layer.parked.remove(name);
                    manager().parked.remove(name);
                }
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR, "Could not load " + c.file().getName() + ": " + Native.trace(t));
                tell(who, faulty(name), error(" failed to load."), text(" Details are in the server log."));
            }
        }
        List<JavaPlugin> enabled = new ArrayList<>();
        for (JavaPlugin p : loaded) {
            manager().enablePlugin(p);
            if (p.isEnabled()) {
                enabled.add(p);
            } else {
                tell(who, faulty(p.getName()), error(" failed to enable."), text(" Details are in the server log."));
            }
        }
        if (!enabled.isEmpty()) {
            tell(
                    who,
                    text("Loaded and enabled "),
                    value(String.join(
                            ", ",
                            enabled.stream()
                                    .map(p -> p.getName() + " "
                                            + p.getDescription().getVersion())
                                    .toList())),
                    text("."));
        }
        if (layer.kinds.size() > kinds || layer.packetEvents.size() > packets) {
            tell(
                    who,
                    text("Some events these plugins listen to were not needed so far. They reach them after "),
                    command("/soulshale plugins reload"),
                    text("."));
        }
    }

    private static void warnOnce(CommandSender who) {
        if (!warned) {
            warned = true;
            tell(
                    who,
                    text("Reloading a single plugin can break plugins that keep state in static fields or in other"
                            + " plugins. The safe way is "),
                    command("/soulshale plugins reload"),
                    text(", it loads all plugins anew."));
        }
    }

    // ----- Plugin files

    private static Path pluginsDir() {
        return Path.of(System.getProperty("openbukkit.jvm.dir"))
                .toAbsolutePath()
                .getParent();
    }

    private static Layer.Candidate describe(File jar) {
        try {
            return layer().describe(jar);
        } catch (Exception e) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not read " + jar.getName() + ": " + Native.trace(e));
            return null;
        }
    }

    /** The jar in the plugins folder of the plugin {@code name} (any case), or null. */
    private static Layer.Candidate onDisk(String name) {
        File[] jars = pluginsDir().toFile().listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null) {
            return null;
        }
        java.util.Arrays.sort(jars);
        for (File jar : jars) {
            Layer.Candidate c = describe(jar);
            if (c != null && c.description().getName().equalsIgnoreCase(name)) {
                return c;
            }
        }
        return null;
    }

    /** The plugin {@code name} (any case) disabled for good since the start, or null. */
    private static Layer.Candidate parkedCandidate(String name) {
        for (var e : layer().parked.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Path parkedFile() {
        return Path.of(System.getProperty("openbukkit.jvm.dir"), PARKED);
    }

    /** The names in {@code disabled-plugins.txt}. */
    static Set<String> parkedNames() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (String line : Files.readAllLines(parkedFile(), StandardCharsets.UTF_8)) {
                String name = line.strip();
                if (!name.isEmpty() && !name.startsWith("#")) {
                    out.add(name);
                }
            }
        } catch (java.nio.file.NoSuchFileException e) {
            return out;
        } catch (IOException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not read " + parkedFile() + ": " + e);
        }
        return out;
    }

    /** Adds and removes names of {@code disabled-plugins.txt}. */
    private static void park(Collection<String> add, Collection<String> remove) {
        Set<String> names = parkedNames();
        names.addAll(add);
        names.removeIf(n -> remove.stream().anyMatch(n::equalsIgnoreCase));
        List<String> lines = new ArrayList<>();
        lines.add("# Plugins disabled with /soulshale plugins disable: not loaded until enabled again. One name per"
                + " line.");
        lines.addAll(names);
        try {
            if (names.isEmpty()) {
                Files.deleteIfExists(parkedFile());
            } else {
                Files.write(parkedFile(), lines, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not write " + parkedFile() + ": " + e);
        }
    }
}
