// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginLoadOrder;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.java.LibraryLoader;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.JvmPlugin;
import org.openbukkit.jvm.Native;
import org.yaml.snakeyaml.Yaml;

/**
 * The Bukkit/Paper layer: loads plugin jars from the server's {@code plugins/} directory in
 * dependency order, turns native events, commands and tasks into Bukkit calls and serves the Bukkit
 * API from the host.
 */
public final class Layer implements JvmPlugin {
    /** The server object of the running layer. */
    public static VServer server;
    /** The running layer. */
    static Layer instance;

    final List<JavaPlugin> plugins = new ArrayList<>();
    /** Plugins an admin disabled for good ({@link PluginAdmin}): not loaded, by name. */
    final Map<String, Candidate> parked = new LinkedHashMap<>();
    /** Plugins whose {@code onLoad} needed NMS mode before it ran: they load again at enable. */
    private final List<Deferred> loadAgain = new ArrayList<>();
    /** Plugins created again; those of {@link #packsOnly} without their bootstrap handlers. */
    private final Set<Candidate> again = new HashSet<>();
    /** Plugins whose bootstrapper's handlers all acted before the data packs loaded. */
    private final Set<Candidate> packsOnly = new HashSet<>();

    final TreeSet<Integer> kinds = new TreeSet<>();
    /**
     * Loaded without any plugin: only joins and quits are subscribed (who is online, to answer
     * players), so plugins added now need the layer loaded anew ({@link PluginAdmin}).
     */
    boolean bare;
    /** Bukkit events of the plugin jars that the layer builds from packets ({@link ServerPackets}). */
    final java.util.Set<String> packetEvents = new java.util.HashSet<>();
    /** What earlier starts found in unchanged jars ({@link #scan(File)}); read at the first scan. */
    private EventScan eventScan;

    public Layer() {}

    /**
     * A logger that writes through the host under {@code [name]} ({@link Log4j#source}): what its
     * child loggers log, too.
     */
    static Logger logger(String name) {
        Logger logger = Logger.getLogger(name);
        logger.setUseParentHandlers(false);
        for (Handler h : logger.getHandlers()) {
            logger.removeHandler(h);
        }
        logger.addHandler(handler(name));
        return logger;
    }

    /**
     * A plugin's logger: as Paper's, it has no handler of its own and logs through the root logger
     * ({@link #rootLogger}), so a plugin that turns its parent handlers off (BetterRTP writing its
     * own log file) keeps those records out of the server log.
     */
    static Logger pluginLogger(String name) {
        Logger logger = Logger.getLogger(name);
        for (Handler h : logger.getHandlers()) {
            logger.removeHandler(h);
        }
        logger.setUseParentHandlers(true);
        return logger;
    }

    /** Sends what reaches the JUL root logger (plugin libraries) through Log4j to the server log. */
    static void rootLogger() {
        Log4j.install();
        Logger root = Logger.getLogger("");
        for (Handler h : root.getHandlers()) {
            root.removeHandler(h);
        }
        root.addHandler(handler(null));
        Log4j.captureStdio();
    }

    /** A JUL handler that logs through Log4j under {@code logger} (null: the record's logger). */
    private static Handler handler(String logger) {
        return new Handler() {
            @Override
            public void publish(LogRecord r) {
                String message = r.getMessage();
                if (r.getParameters() != null && message != null) {
                    try {
                        message = java.text.MessageFormat.format(message, r.getParameters());
                    } catch (IllegalArgumentException e) {
                        // keep the pattern
                    }
                }
                Log4j.log(logger != null ? logger : r.getLoggerName(), r.getLevel(), message, r.getThrown());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
    }

    /** The updates and hangs of the plugins; set at the start. */
    PluginHealth health;

    /** The plugins this start left out after repeated hangs. */
    private final Set<String> quarantined = new HashSet<>();

    /** Adds what an updated plugin's jar brought to its YAML files ({@link ConfigUpdates}). */
    private static void updateConfigs(java.util.Collection<Candidate> found, Path plugins) {
        if (!settingBool("safety.update-configs", true)) {
            return;
        }
        String keep = setting("safety.keep-configs");
        Set<String> kept = keep == null ? Set.of() : names(keep);
        for (Candidate c : found) {
            String name = c.description.getName();
            if (!kept.contains(name)) {
                ConfigUpdates.apply(
                        name, c.file, plugins.resolve(name), plugins.resolve("openbukkit/shipped").resolve(name));
            }
        }
    }

    /** The names of a list setting, written as TOML text or as a list. */
    private static Set<String> names(String value) {
        return java.util.stream.Stream.of(value.split(","))
                .map(n -> n.replaceAll("[\\[\\]\"']", "").strip())
                .filter(n -> !n.isEmpty())
                .collect(java.util.stream.Collectors.toSet());
    }

    /** The names of {@code safety.never-quarantine}; without it the login plugins, which must not go missing. */
    static Set<String> neverQuarantined(String value) {
        return names(value == null ? "LoveAuth,AuthMe,nLogin" : value);
    }

    /** A setting of {@code plugins/openbukkit/config.toml}; null when it is not set. */
    private static String setting(String key) {
        var s = Native.scratch();
        return Native.readString(buf -> org.openbukkit.abi.SoulData.config_string(Native.plugin, s.str(key), buf));
    }

    /** An integer of {@code plugins/openbukkit/config.toml}; {@code fallback} when missing or not an integer. */
    private static long settingInt(String key, long fallback) {
        var s = Native.scratch();
        java.lang.foreign.MemorySegment out = s.alloc(8);
        if (org.openbukkit.abi.SoulData.config_int(Native.plugin, s.str(key), out) != SoulCore.STATUS_OK) {
            return fallback;
        }
        return out.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0);
    }

    /** A boolean of {@code plugins/openbukkit/config.toml}; {@code fallback} when missing or not a boolean. */
    private static boolean settingBool(String key, boolean fallback) {
        var s = Native.scratch();
        java.lang.foreign.MemorySegment out = s.alloc(1);
        if (org.openbukkit.abi.SoulData.config_bool(Native.plugin, s.str(key), out) != SoulCore.STATUS_OK) {
            return fallback;
        }
        return out.get(java.lang.foreign.ValueLayout.JAVA_BYTE, 0) != 0;
    }

    /** A plugin jar and its description; a Paper plugin's {@code bootstrapper} and {@code loader} classes (null when none). */
    record Candidate(File file, PluginDescriptionFile description, boolean paper, String bootstrapper, String loader) {
        Candidate(File file, PluginDescriptionFile description, boolean paper) {
            this(file, description, paper, null, null);
        }
    }

    @Override
    public void load() throws Exception {
        // As on Paper, plugins load on the main thread: Bukkit.isPrimaryThread holds while they do.
        Ctx.loading(true);
        try {
            loadAll();
        } finally {
            Ctx.loading(false);
        }
    }

    /** The plugins folder as plugins see it ({@link #asOnPaper}). */
    static Path pluginsDir() {
        // Normalized: plugins compare paths under their data folder with it (InteractionVisualizer's zip check).
        return asOnPaper(Path.of(System.getProperty("openbukkit.jvm.dir"))
                .toAbsolutePath()
                .normalize()
                .getParent());
    }

    /**
     * The plugins folder {@code dir} as Paper names it, relative to the server folder ({@code
     * plugins}), when that name leads to the same folder. It stays absolute when the server runs
     * in another working directory ({@code --dir}): plugins would lose their files there.
     */
    static Path asOnPaper(Path dir) {
        Path name = dir.getFileName();
        try {
            // java.io asks the process's working directory, java.nio the property user.dir: both must fit.
            return new File(name.toFile(), "openbukkit").isDirectory() && Files.isSameFile(name, dir) ? name : dir;
        } catch (java.io.IOException e) {
            return dir;
        }
    }

    /** The folder of a plugin's files: next to its jar, also when that was named by its full path. */
    static File dataFolder(File jar, String plugin) {
        File parent = jar.getParentFile();
        Path plugins = pluginsDir();
        boolean installed =
                parent != null && parent.toPath().toAbsolutePath().normalize().equals(plugins.toAbsolutePath());
        return new File(installed ? plugins.toFile() : parent, plugin);
    }

    /** Finds, creates and loads the plugins and installs what the layer offers the server. */
    private void loadAll() throws Exception {
        long start = System.nanoTime();
        CommandErrors.install();
        instance = this;
        java.util.concurrent.CompletableFuture<Void> drivers = jdbcDrivers();
        rootLogger();
        optional("hang reports", HangReport::register);
        Impl.of(VBridge.class);
        Impl.of(io.papermc.paper.datacomponent.item.OpenBukkitItemComponents.class);
        Impl.of(io.papermc.paper.command.brigadier.argument.OpenBukkitArguments.class);
        Impl.of(VPluginLoader.class);
        Path dir = pluginsDir();
        health = new PluginHealth(dir);
        health.countHang();
        health.rollBack();
        PluginUpdates.install(dir, health);
        List<Path> jars;
        try (var files = Files.list(dir)) {
            jars = files.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
        }
        Map<String, Candidate> found = new LinkedHashMap<>();
        for (Path jar : jars) {
            try {
                Candidate c = describe(jar.toFile());
                if (c == null) {
                    continue;
                }
                Candidate other = found.putIfAbsent(c.description.getName(), c);
                if (other != null) {
                    Native.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Ambiguous plugin name " + c.description.getName() + ": " + other.file.getName() + " and "
                                    + jar.getFileName() + "; the second is skipped");
                }
            } catch (Throwable t) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not read " + jar.getFileName() + ": " + Native.trace(t));
            }
        }
        Map<String, Candidate> notSupported = NotSupported.remove(found);
        bundled(found);
        SparkStats.enableEarlyIfRequested(found.containsKey(SparkStats.PLUGIN));
        for (String name : health.quarantine(
                List.copyOf(found.keySet()),
                (int) settingInt("safety.quarantine-after", 3),
                neverQuarantined(setting("safety.never-quarantine")))) {
            found.remove(name);
            quarantined.add(name);
        }
        for (String name : PluginAdmin.parkedNames()) {
            Candidate c = found.remove(name);
            if (c != null) {
                parked.put(name, c);
                Native.log(
                        SoulCore.LOG_LEVEL_INFO, "Not loading " + name + ": disabled with /soulshale plugins disable");
            }
        }
        Map<File, List<String>> scanned = new LinkedHashMap<>();
        for (Candidate c : found.values()) {
            scanned.put(c.file, replacedInternals(c.description.getName()));
            String api = c.description.getAPIVersion();
            if (c.paper && api != null && LegacyApi.older(api, "1.19")) {
                // Paper refuses such a Paper plugin; it loads here.
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        c.description.getName() + " declares api-version " + api.strip()
                                + " in paper-plugin.yml, which Paper refuses as too old (1.19 or newer);"
                                + " it is loaded anyway");
            }
        }
        PretendVersions.configure(setting("bukkit.pretend-versions"));
        NmsMode.load(scanned, setting("bukkit.nms"), settingInt("bukkit.data-fixer-keep", 60));
        // Without NMS mode the server class names no Mojang type: plugins that look up its
        // methods by reflection (Multiverse-Core) would otherwise fail to link them.
        Class<? extends VServer> base = NmsMode.attached()
                ? org.bukkit.craftbukkit.CraftServerBase.class
                : org.bukkit.craftbukkit.CraftServerPlain.class;
        server = Impl.create(base);
        Bukkit.setServer(server);
        server.init(dir.toFile());
        // As on Paper, GameRule initializes before GameRules: GameRule's constants copy those of
        // GameRules, which would stay null if GameRules (whose rules are GameRule subclasses)
        // started GameRule's initialization itself.
        try {
            java.util.Objects.requireNonNull(org.bukkit.GameRule.ANNOUNCE_ADVANCEMENTS);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Game rule constants: " + Native.trace(t));
        }
        for (Candidate c : parked.values()) {
            server.pluginManager.parked.put(c.description.getName(), c);
        }
        server.pluginManager.found.putAll(found);
        server.pluginManager.found.putAll(notSupported);
        // As on Paper, every plugin found at start is a provider of the launch entry points.
        for (Candidate c : found.values()) {
            PluginSource.launch(c);
        }
        drivers.join();
        // As Bukkit: every plugin is created before the first one loads (ViaVersion's add-ons
        // register with ViaVersion in their constructors, before its onLoad).
        // Names (and provided names) of plugins that load again later: a plugin that needs one
        // loads again after it, as its classes come only then.
        Set<String> later = new HashSet<>();
        if (CustomPermissions.beforePlugins()) {
            CustomPermissions.load();
        }
        PluginPacks.beforePlugins();
        // Before a plugin's code runs: it may read its files as early as its constructor.
        updateConfigs(found.values(), dir);
        List<Created> created = createAll(found, later);
        for (Created p : created) {
            try {
                PluginDescriptionFile d = p.candidate.description;
                String needed = java.util.stream.Stream.concat(d.getDepend().stream(), d.getSoftDepend().stream())
                        .filter(later::contains)
                        .findFirst()
                        .orElse(null);
                int before = loadAgain.size();
                if (needed != null) {
                    Native.log(SoulCore.LOG_LEVEL_INFO, d.getName() + " needs " + needed + "; it loads again after it");
                    loadAgain.add(new Deferred(p.candidate, forget(p.plugin, p.loader)));
                } else {
                    onLoad(p);
                }
                if (loadAgain.size() > before) {
                    later.add(d.getName());
                    later.addAll(d.getProvides());
                }
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "Could not load " + p.candidate.file.getName() + ": " + Native.trace(t));
            }
        }
        PluginPacks.finish();
        optional("new data packs", PluginPacks::deferNew);
        RegistryModifications.install();
        // Plugins that load again once tags or Minecraft's internals are up count as loaded: the
        // layer needs the same events, channels and English texts for them.
        bare = plugins.isEmpty() && loadAgain.isEmpty();
        kinds.addAll(baseKinds(bare));
        if (!bare) {
            // The channels clients listen on (Player.getListeningPluginChannels).
            optional("plugin channels", () -> {
                for (String c : List.of("minecraft:register", "minecraft:unregister")) {
                    org.openbukkit.abi.SoulNetwork.register_channel(
                            Native.plugin, Native.scratch().str(c));
                }
            });
            optional("permission providers", Commands::providePermissions);
        }
        optional("commands", Commands::register);
        optional("services", PluginAdmin::provide);
        optional("world generators", Generators::register);
        optional("world initialization", WorldInit::subscribe);
        WorldEvents.implied(kinds);
        optional("events", () -> Events.subscribe(kinds));
        optional("events", NativeHooks::subscribe);
        optional("packet listeners", () -> ServerPackets.install(packetEvents));
        if (eventScan != null) {
            eventScan.write();
        }
        if (Native.loads > 1) {
            // Loaded anew while the server runs: Mojang's bootstrap ends here, not in the tick.
            NmsMode.awaitBootstrap();
        }
        if (!bare) {
            Translations.load();
        }
        Native.log(
                SoulCore.LOG_LEVEL_INFO,
                "Loaded " + plugins.size() + " Bukkit plugin(s) in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        Native.log(SoulCore.LOG_LEVEL_DEBUG, "Native events: " + kinds);
    }

    /**
     * Runs a step of the start that needs a part of the plugin API the server may not offer
     * (another server than Soulshale): without it the layer starts anyway, and only the Bukkit
     * functions that need that part throw {@link UnsupportedOperationException}.
     */
    private static void optional(String what, Runnable step) {
        try {
            step.run();
        } catch (UnsupportedOperationException e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "The server does not offer " + what + " to plugins (" + e.getMessage()
                            + "): Bukkit plugins that use them get UnsupportedOperationException");
        }
    }

    /**
     * The native events the layer needs without a listener of its plugins. Joins and quits
     * always: who is online, so that the plugin manager answers a player and not the console
     * (#708); the rest only with plugins.
     */
    static Set<Integer> baseKinds(boolean bare) {
        Set<Integer> out = new TreeSet<>(List.of(SoulEvents.EVENT_PLAYER_JOIN, SoulEvents.EVENT_PLAYER_LEAVE));
        if (!bare) {
            out.add(SoulEvents.EVENT_PLAYER_LOGIN);
            out.add(SoulEvents.EVENT_PLAYER_COMMAND);
            // A plugin's command runs instead of the server's of the same name for the console and
            // RCON too, and an RCON sender gets its address here (ClientEvents.serverCommand).
            out.add(SoulEvents.EVENT_SERVER_COMMAND);
            out.add(SoulEvents.EVENT_PLAYER_PLUGIN_MESSAGE);
            // What plugins saved of a player that just left follows the server's save (SavedPlayer).
            out.add(SoulEvents.EVENT_PLAYER_CONNECTION_CLOSE);
            // Dialog callbacks (DialogAction.customClick) need the clicks without a listener.
            out.add(SoulEvents.EVENT_PLAYER_CUSTOM_CLICK);
            // The players' client options (Player.getLocale, getClientOption).
            out.add(SoulEvents.EVENT_PLAYER_CLIENT_OPTIONS);
            // The status of the players' resource packs (Player.getResourcePackStatus).
            out.add(SoulEvents.EVENT_PLAYER_RESOURCE_PACK);
        }
        return out;
    }

    /**
     * JDBC drivers (as on Paper's class path) register with DriverManager when loaded; it would
     * only look for them in the system class loader by itself. Loaded beside the layer's start
     * (a quarter of a second, #594), done before the first plugin is created.
     */
    private static java.util.concurrent.CompletableFuture<Void> jdbcDrivers() {
        ClassLoader loader = Layer.class.getClassLoader();
        return java.util.concurrent.CompletableFuture.runAsync(
                () -> {
                    try {
                        java.util.ServiceLoader.load(java.sql.Driver.class, loader).stream()
                                .forEach(java.util.ServiceLoader.Provider::get);
                    } catch (Throwable t) {
                        Native.log(SoulCore.LOG_LEVEL_WARN, "JDBC drivers: " + t);
                    }
                },
                r -> {
                    Thread t = new Thread(r, "Open Bukkit Layer JDBC drivers");
                    t.setDaemon(true);
                    t.setContextClassLoader(loader);
                    t.start();
                });
    }

    /**
     * Plugins the layer implements itself ({@code compat/openbukkit-compat-<name>.jar} with a {@code plugin.yml}),
     * loaded when the real plugin is installed or another plugin depends on it: ProtocolLib takes
     * the place of a real jar built for another Minecraft release (one for this release runs
     * itself in NMS mode, {@link #runsItself}); the Floodgate API
     * (Bedrock players of Soulshale's own Bedrock frontend) only when no real Floodgate is there
     * and the frontend is on: without it, as on Paper without Floodgate, there is no floodgate
     * plugin (ResourcePackManager takes Floodgate without Geyser for a proxy in front). Simple
     * Voice Chat's plugin API ({@link VoicechatApiJar}) only without the real plugin, on the
     * server's own voice chat.
     */
    private void bundled(Map<String, Candidate> found) {
        bundled(found, "ProtocolLib", "protocollib", true, "on the server's packet interface");
        if (ownBedrock()) {
            bundled(found, "floodgate", "floodgate", false, "for the server's Bedrock players");
        }
        if (VoicechatApiJar.wanted(found)) {
            bundled(found, VoicechatApiJar.PLUGIN, "voicechat", false, "on the server's voice chat");
        }
        bedrock(found);
    }

    /** Geyser as a plugin next to Soulshale's own Bedrock frontend: both accept Bedrock players. */
    private static void bedrock(Map<String, Candidate> found) {
        Candidate geyser = found.get("Geyser-Spigot");
        if (geyser != null && ownBedrock()) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    geyser.file.getName() + ": Geyser accepts Bedrock players as a plugin, and so does the server's"
                            + " own Bedrock frontend ([bedrock] enabled in soulshale.toml). Use one of"
                            + " them: on the same port (Geyser's bedrock.port, the server's [bedrock]"
                            + " port) the second cannot start");
        }
    }

    /** Whether Soulshale's own Bedrock frontend is on ({@code [bedrock] enabled} or its environment variable). */
    private static boolean ownBedrock() {
        String env = System.getenv("SOULSHALE_BEDROCK__ENABLED");
        if (env != null) {
            return Boolean.parseBoolean(env.strip());
        }
        try {
            boolean section = false;
            for (String line : Files.readAllLines(Path.of("soulshale.toml"))) {
                String l = line.strip().replace(" ", "");
                if (l.startsWith("[")) {
                    section = l.startsWith("[bedrock]");
                } else if (section ? l.startsWith("enabled=true") : l.startsWith("bedrock.enabled=true")) {
                    return true;
                }
            }
        } catch (java.io.IOException e) {
            // no soulshale.toml: the defaults (off)
        }
        return false;
    }

    /** Jars of {@link #bundled(Map)}: never attached to a real plugin as its adapter. */
    private static final Set<String> BUNDLED = Set.of("protocollib", "floodgate", VoicechatApiJar.PLUGIN);

    private void bundled(Map<String, Candidate> found, String name, String compat, boolean replace, String what) {
        Path jar = compatJar(compat);
        if (!Files.isRegularFile(jar) || (!replace && found.containsKey(name))) {
            return;
        }
        Candidate installed = found.get(name);
        if (installed != null && runsItself(installed)) {
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    installed.file.getName() + ": " + name + " "
                            + installed.description.getVersion() + " is built for Minecraft "
                            + installed.description.getAPIVersion() + " and runs itself in NMS mode, as on Paper");
            return;
        }
        boolean wanted = found.containsKey(name)
                || found.values().stream()
                        .anyMatch(c -> c.description.getDepend().contains(name)
                                || c.description.getSoftDepend().contains(name));
        if (!wanted) {
            return;
        }
        try {
            Candidate own = describe(jar.toFile());
            Candidate real = found.put(name, own);
            if (real != null) {
                Native.log(
                        SoulCore.LOG_LEVEL_INFO,
                        real.file.getName() + " is replaced by the Open Bukkit Layer's " + name + " "
                                + own.description.getVersion() + " (" + what + ")");
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not read " + jar + ": " + Native.trace(t));
        }
    }

    /**
     * Whether an installed plugin that the layer would replace runs itself instead: one built
     * for this Minecraft release ({@code api-version} of the same major version, a ProtocolLib
     * build for 26.x), while NMS mode may start. Builds for older releases fail on Paper as well;
     * the layer's own implementation takes their place.
     */
    private static boolean runsItself(Candidate c) {
        String api = c.description.getAPIVersion();
        String setting = setting("bukkit.nms");
        if (api == null || (setting != null && setting.equalsIgnoreCase("off"))) {
            return false;
        }
        String major = VServer.MINECRAFT.substring(0, VServer.MINECRAFT.indexOf('.') + 1);
        return api.strip().startsWith(major);
    }

    /** Reads {@code paper-plugin.yml} or {@code plugin.yml} of a jar; null without either. */
    Candidate describe(File file) throws Exception {
        Candidate c = read(file);
        if (c == null) {
            Native.log(SoulCore.LOG_LEVEL_WARN, file.getName() + ": no plugin.yml or paper-plugin.yml; skipped");
        }
        return c;
    }

    /** {@link #describe} without a word in the log. */
    static Candidate read(File file) throws Exception {
        try (JarFile jar = new JarFile(file)) {
            JarEntry paper = jar.getJarEntry("paper-plugin.yml");
            if (paper != null) {
                try (InputStream in = jar.getInputStream(paper)) {
                    Map<String, Object> yml = new Yaml().load(in);
                    return new Candidate(
                            file,
                            fromPaperYml(yml, file),
                            true,
                            className(yml.get("bootstrapper")),
                            className(yml.get("loader")));
                }
            }
            JarEntry yml = jar.getJarEntry("plugin.yml");
            if (yml == null) {
                return null;
            }
            try (InputStream in = jar.getInputStream(yml)) {
                return new Candidate(file, new PluginDescriptionFile(in), false);
            }
        }
    }

    /**
     * A {@code paper-plugin.yml} as a Bukkit description: its server dependencies become
     * {@code depend}/{@code softdepend} ({@code load: BEFORE}, the default: the dependency loads
     * first) or {@code loadbefore} ({@code load: AFTER}).
     */
    @SuppressWarnings("unchecked")
    private static PluginDescriptionFile fromPaperYml(Map<String, Object> yml, File file) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of(
                "name",
                "version",
                "main",
                "api-version",
                "description",
                "author",
                "authors",
                "contributors",
                "website",
                "prefix",
                "load",
                "permissions",
                "default-permission",
                "provides")) {
            if (yml.containsKey(key)) {
                out.put(key, yml.get(key));
            }
        }
        List<String> depend = new ArrayList<>();
        List<String> soft = new ArrayList<>();
        List<String> before = new ArrayList<>();
        if (yml.get("dependencies") instanceof Map<?, ?> deps && deps.get("server") instanceof Map<?, ?> serverDeps) {
            for (var e : ((Map<String, Object>) serverDeps).entrySet()) {
                Map<String, Object> spec = e.getValue() instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                String load = String.valueOf(spec.getOrDefault("load", "OMIT")).toUpperCase(Locale.ROOT);
                boolean required = !Boolean.FALSE.equals(spec.get("required"));
                if (load.equals("AFTER")) {
                    before.add(e.getKey());
                } else if (required) {
                    depend.add(e.getKey());
                } else {
                    soft.add(e.getKey());
                }
            }
        }
        out.put("depend", depend);
        out.put("softdepend", soft);
        out.put("loadbefore", before);
        return new PluginDescriptionFile(new StringReader(new Yaml().dump(out)));
    }

    private static String className(Object v) {
        return v instanceof String s && !s.isBlank() ? s.strip() : null;
    }

    /**
     * Load order: dependencies ({@code depend}, {@code softdepend}) first, {@code loadbefore}
     * reversed, {@code STARTUP} plugins before {@code POSTWORLD} ones; a plugin whose required
     * dependency is missing is skipped. A cycle is broken inside itself, at a plugin whose required
     * dependencies are loaded; plugins that only depend on the cycle wait for it.
     */
    static List<Candidate> order(Map<String, Candidate> found) {
        return order(found, Set.of());
    }

    /** Load order of {@code found} where the plugins (and provided names) {@code present} are loaded already. */
    static List<Candidate> order(Map<String, Candidate> found, Set<String> present) {
        Map<String, String> provided = new HashMap<>();
        for (String p : present) {
            provided.put(p, p);
        }
        for (Candidate c : found.values()) {
            provided.put(c.description.getName(), c.description.getName());
            for (String p : c.description.getProvides()) {
                provided.putIfAbsent(p, c.description.getName());
            }
        }
        Map<String, Set<String>> after = new LinkedHashMap<>();
        Set<String> skip = new HashSet<>();
        for (Candidate c : found.values()) {
            String name = c.description.getName();
            Set<String> deps = after.computeIfAbsent(name, k -> new HashSet<>());
            for (String d : c.description.getDepend()) {
                String real = provided.get(d);
                if (real == null) {
                    Native.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Could not load " + c.file.getName() + ": it needs the plugin " + d);
                    skip.add(name);
                } else {
                    deps.add(real);
                }
            }
            for (String d : c.description.getSoftDepend()) {
                String real = provided.get(d);
                if (real != null) {
                    deps.add(real);
                }
            }
            for (String d : c.description.getLoadBefore()) {
                String real = provided.get(d);
                if (real != null) {
                    after.computeIfAbsent(real, k -> new HashSet<>()).add(name);
                }
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var e : after.entrySet()) {
                if (!skip.contains(e.getKey())
                        && found.get(e.getKey()) != null
                        && found.get(e.getKey()).description.getDepend().stream()
                                .map(provided::get)
                                .anyMatch(skip::contains)) {
                    Native.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Could not load " + e.getKey() + ": a plugin it needs is not loaded");
                    skip.add(e.getKey());
                    changed = true;
                }
            }
        }
        List<Candidate> out = new ArrayList<>();
        Set<String> done = new HashSet<>(skip);
        List<Candidate> rest = new ArrayList<>(found.values());
        rest.removeIf(c -> skip.contains(c.description.getName()));
        rest.sort((a, b) -> Boolean.compare(
                a.description.getLoad() != PluginLoadOrder.STARTUP,
                b.description.getLoad() != PluginLoadOrder.STARTUP));
        while (!rest.isEmpty()) {
            Candidate next = null;
            for (Candidate c : rest) {
                if (unmet(c.description.getName(), after, found, done).isEmpty()) {
                    next = c;
                    break;
                }
            }
            if (next == null) {
                next = breakCycle(rest, after, found, done, provided);
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        "Circular dependency: loading " + next.description.getName() + " before "
                                + String.join(", ", unmet(next.description.getName(), after, found, done)));
            }
            rest.remove(next);
            done.add(next.description.getName());
            out.add(next);
        }
        return out;
    }

    /** The plugins {@code name} still waits for. */
    private static List<String> unmet(
            String name, Map<String, Set<String>> after, Map<String, Candidate> found, Set<String> done) {
        return after.getOrDefault(name, Set.of()).stream()
                .filter(d -> found.containsKey(d) && !done.contains(d))
                .sorted()
                .toList();
    }

    /**
     * The plugin to load although it still waits: one of a cycle that waits for nothing outside
     * it, so only an edge of the cycle is ignored, and if there is one, a plugin whose required
     * dependencies are loaded.
     */
    private static Candidate breakCycle(
            List<Candidate> rest,
            Map<String, Set<String>> after,
            Map<String, Candidate> found,
            Set<String> done,
            Map<String, String> provided) {
        Candidate inCycle = null;
        for (Candidate c : rest) {
            String name = c.description.getName();
            Set<String> waitsFor = reach(name, after, found, done);
            if (!waitsFor.stream().allMatch(d -> reach(d, after, found, done).contains(name))) {
                continue;
            }
            if (c.description.getDepend().stream().map(provided::get).allMatch(done::contains)) {
                return c;
            }
            if (inCycle == null) {
                inCycle = c;
            }
        }
        return inCycle != null ? inCycle : rest.getFirst();
    }

    /** Everything {@code name} waits for, directly or not. */
    private static Set<String> reach(
            String name, Map<String, Set<String>> after, Map<String, Candidate> found, Set<String> done) {
        Set<String> seen = new HashSet<>();
        List<String> todo = new ArrayList<>(unmet(name, after, found, done));
        while (!todo.isEmpty()) {
            String next = todo.removeLast();
            if (seen.add(next)) {
                todo.addAll(unmet(next, after, found, done));
            }
        }
        return seen;
    }

    private LibraryLoader libraryLoader;

    private void loadPlugin(Candidate c) throws Throwable {
        onLoad(create(c));
    }

    /** A plugin created and registered whose {@code onLoad} has not run yet. */
    record Created(Candidate candidate, JavaPlugin plugin, VPluginClassLoader loader) {}

    /** What to do about a plugin built for a newer Java than the runtime the layer runs on. */
    static String newerJava(UnsupportedClassVersionError e) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("class file version (\\d+)").matcher(String.valueOf(e.getMessage()));
        String needs = m.find() ? "Java " + (Integer.parseInt(m.group(1)) - 44) : "a newer Java";
        return "it is built for " + needs + ", the layer runs on Java "
                + Runtime.version().feature() + " ("
                + System.getProperty("java.home") + "). Set jvm.java-home in plugins/openbukkit/config.toml to a "
                + needs
                + " or newer runtime, or let the server's plugins.openbukkit.auto-setup install a matching one into "
                + "plugins/openbukkit/runtime/ (without jvm.java-home and JAVA_HOME) [" + e.getMessage() + "]";
    }

    /**
     * Says that a plugin is also a Java agent ({@code Premain-Class}, as Nova): such plugins
     * rewrite Paper's server classes when the JVM starts, and Soulshale's game does not run in
     * those classes, so the agent cannot work here even when started with {@code -javaagent}.
     */
    private static void javaAgent(Candidate c) {
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(c.file)) {
            java.util.jar.Manifest manifest = jar.getManifest();
            if (manifest != null && manifest.getMainAttributes().getValue("Premain-Class") != null) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        c.description.getFullName() + " is a Java agent that rewrites Paper's server code: the"
                                + " server's game does not run in that code, so the plugin cannot"
                                + " work here (also not with -javaagent)");
            }
        } catch (java.io.IOException e) {
            // read by describe already; a broken jar fails there
        }
    }

    /** The loader of a Bukkit plugin, with its jar open as Paper's loader has it. */
    private static VPluginClassLoader bukkitLoader(
            File file,
            PluginDescriptionFile description,
            File data,
            ClassLoader libraries,
            List<java.nio.file.Path> jars)
            throws Exception {
        java.util.jar.JarFile jar = new java.util.jar.JarFile(file);
        try {
            return new org.bukkit.plugin.java.PluginClassLoader(
                    Layer.class.getClassLoader(), description, data, file, libraries, jar, null, jars);
        } catch (Exception | Error e) {
            jar.close();
            throw e;
        }
    }

    /** Creates a plugin (its class loader and instance) and registers it, its commands and permissions. */
    Created create(Candidate c) throws Exception {
        PluginDescriptionFile description = c.description;
        NotSupported.check(description.getName());
        scan(c.file);
        javaAgent(c);
        NmsMode.beforeLoad(c.file);
        ClassLoader libraries = null;
        boolean ownLibraries = true;
        List<java.nio.file.Path> jars = List.of();
        File data = dataFolder(c.file, description.getName());
        if (c.loader != null) {
            PaperBootstrap.Classpath classpath = PaperBootstrap.classpath(c.file, description, data, c.loader);
            libraries = classpath.libraries();
            jars = classpath.jars();
            for (java.nio.file.Path jar : jars) {
                scan(jar.toFile());
                NmsMode.beforeLoad(jar.toFile());
            }
        } else if (!description.getLibraries().isEmpty()) {
            if (libraryLoader == null) {
                libraryLoader = new LibraryLoader(logger("LibraryLoader"));
            }
            ownLibraries = LibraryLoader.LIBRARY_LOADER_FACTORY == null;
            libraries = libraryLoader.createLoader(description);
        }
        // As on Paper, a Paper plugin's loader is a PaperPluginClassLoader with a library loader
        // (Libby's PaperLibraryManager adds downloaded jars to it), a Bukkit plugin's a PluginClassLoader.
        VPluginClassLoader loader = c.paper
                ? new io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader(
                        c.file,
                        description,
                        data,
                        VPluginClassLoader.pluginLogger(description),
                        Layer.class.getClassLoader(),
                        PaperBootstrap.libraryLoader(description.getName(), libraries),
                        jars)
                : bukkitLoader(c.file, description, data, libraries, jars);
        boolean registering = false;
        try {
            if (!c.file.getParentFile().getName().equals("compat")) {
                attachCompat(description.getName(), loader);
                loader.adaptToApi(server.getMinecraftVersion());
            } else if (description.getName().equals(VoicechatApiJar.PLUGIN) && VoicechatApiJar.url() != null) {
                loader.addLibrary(VoicechatApiJar.url());
            }
            // The thread keeps its context class loader, the server's, here and in onLoad, as on Paper:
            // libraries that search it (Flyway) do not find the plugin's own resources there.
            Set<java.net.URL> own = new HashSet<>(List.of(loader.getURLs()));
            PaperBootstrap bootstrap = c.bootstrapper != null
                    ? PluginPacks.inBootstrap(
                            () -> PaperBootstrap.bootstrap(loader, c.file, description, data, c.bootstrapper))
                    : null;
            JavaPlugin plugin = bootstrap != null ? bootstrap.createPlugin() : null;
            if (plugin == null) {
                Class<? extends JavaPlugin> main =
                        Class.forName(description.getMain(), true, loader).asSubclass(JavaPlugin.class);
                plugin = main.getDeclaredConstructor().newInstance();
            }
            // Jars the plugin added to its own class loader (Iris unpacks its packed classes into
            // one): the events they name count as the plugin's.
            for (File jar : addedJars(loader.getURLs(), own)) {
                scan(jar);
            }
            if (bootstrap != null && !(again.contains(c) && bootstrap.onlyBeforePacks())) {
                // created again: its handlers acted at the first hand-over
                bootstrap.handOver(plugin);
            }
            if (bootstrap != null && bootstrap.onlyBeforePacks()) {
                packsOnly.add(c);
            }
            registering = true;
            server.pluginManager.loaded(plugin);
            if (c.paper) {
                server.pluginManager.paperPlugins.add(description.getName());
            }
            plugins.add(plugin);
            if (!c.paper) {
                server.commandMap.registerAll(description.getName(), commands(plugin, description));
            }
            for (Permission p : description.getPermissions()) {
                try {
                    server.pluginManager.addPermission(p, false);
                } catch (IllegalArgumentException e) {
                    Native.log(
                            SoulCore.LOG_LEVEL_WARN,
                            "Plugin " + description.getFullName() + " tried to register permission '" + p.getName()
                                    + "' but it's already registered");
                }
            }
            return new Created(c, plugin, loader);
        } catch (Exception | Error failure) {
            if (!registering) {
                loader.discard(failure, ownLibraries);
            }
            throw failure;
        }
    }

    /**
     * Creates the plugins in load order; those that read tags or call the server when they are
     * created load again later (their names go to {@code later}).
     */
    private List<Created> createAll(Map<String, Candidate> found, Set<String> later) {
        List<Created> created = new ArrayList<>();
        for (Candidate c : order(found)) {
            try {
                org.openbukkit.registry.VTag.readBeforePacks();
                Created p = create(c);
                if (org.openbukkit.registry.VTag.readBeforePacks()) {
                    if (c.bootstrapper == null || packsOnly.contains(c)) {
                        // Paper has the data packs' tags when it creates plugins (TARDIS reads
                        // them in its constructor); here they come with the worlds. A
                        // bootstrapper's pack handlers acted already and do not run again.
                        Native.log(
                                SoulCore.LOG_LEVEL_INFO,
                                c.description.getName() + " reads tags when it is created; it loads again when"
                                        + " they are up");
                        loadAgain.add(new Deferred(c, forget(p.plugin, p.loader)));
                        later.add(c.description.getName());
                        later.addAll(c.description.getProvides());
                        continue;
                    }
                    Native.log(
                            SoulCore.LOG_LEVEL_WARN,
                            c.description.getName() + " read tags in its bootstrapper's createPlugin, before the"
                                    + " data packs loaded: what it read there was empty (Paper has them then)");
                }
                created.add(p);
            } catch (UnsupportedClassVersionError e) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not load " + c.file.getName() + ": " + newerJava(e));
            } catch (Throwable t) {
                if (Ctx.wrongPhase(t) && c.bootstrapper == null) {
                    // The constructor called the server before its services are up (Tweaks reads
                    // the proxy setting); Paper has them then.
                    Native.log(
                            SoulCore.LOG_LEVEL_INFO,
                            c.description.getName() + " calls the server when it is created; it loads again when"
                                    + " the server is up");
                    loadAgain.add(new Deferred(c, plugins.size()));
                    later.add(c.description.getName());
                    later.addAll(c.description.getProvides());
                    continue;
                }
                Native.log(SoulCore.LOG_LEVEL_ERROR, "Could not load " + c.file.getName() + ": " + Native.trace(t));
            }
        }
        return created;
    }

    /** Runs a created plugin's {@code onLoad}. */
    void onLoad(Created created) throws Throwable {
        Candidate c = created.candidate;
        JavaPlugin plugin = created.plugin;
        VPluginClassLoader loader = created.loader;
        PluginDescriptionFile description = c.description;
        plugin.getLogger().info("Loading server plugin " + description.getFullName());
        org.openbukkit.registry.VTag.readBeforePacks();
        try {
            plugin.onLoad();
            NmsMode.syncAttributeMaxima();
            if (org.openbukkit.registry.VTag.readBeforePacks() && (c.bootstrapper == null || packsOnly.contains(c))) {
                // Paper has the data packs' tags before plugins load (GSit reads its seat
                // blocks then); here they come with the worlds.
                Native.log(
                        SoulCore.LOG_LEVEL_INFO,
                        description.getName() + " reads tags while it loads; it loads again when they are up");
                loadAgain.add(new Deferred(c, forget(plugin, loader)));
            }
        } catch (Throwable t) {
            // A failure while Mojang's internals are not up yet, also one that the plugin
            // caught and turned into another (Sonar reads the server's network through
            // CraftServer's fields, null now, and fails logging its error).
            boolean early = NmsMode.tooEarly(t) || NmsMode.pending();
            if (!(early || Ctx.wrongPhase(t)) || c.bootstrapper != null && !packsOnly.contains(c)) {
                throw t;
            }
            // Paper has Mojang's registries before plugins load; here they come with the
            // worlds: the plugin is dropped and loads again from scratch (new class loader,
            // fresh static state) once NMS mode runs, before any plugin enables.
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    description.getName()
                            + (early
                                    ? " uses Minecraft's internals while it loads; "
                                    : " calls the server while it loads; ")
                            + "it loads again when they are up"
                            + (NmsMode.tooEarly(t) || Ctx.wrongPhase(t) ? "" : " (" + t + ")"));
            loadAgain.add(new Deferred(c, forget(plugin, loader)));
        }
    }

    /** A plugin that loads again at enable, at {@code index} of the load order. */
    private record Deferred(Candidate candidate, int index) {}

    /** Undoes what loading a plugin registered (it loads again later); its place in the load order. */
    int forget(JavaPlugin plugin, VPluginClassLoader loader) {
        String name = plugin.getDescription().getName();
        int index = plugins.indexOf(plugin);
        plugins.remove(plugin);
        server.pluginManager.forget(plugin);
        server.pluginManager.paperPlugins.remove(name);
        for (Permission p : plugin.getDescription().getPermissions()) {
            server.pluginManager.removePermission(p);
        }
        server.commandMap
                .getKnownCommands()
                .values()
                .removeIf(command ->
                        command instanceof org.bukkit.command.PluginIdentifiableCommand pc && pc.getPlugin() == plugin);
        VPluginClassLoader.ALL.remove(loader);
        PluginCalls.closed(plugin);
        return index;
    }

    /**
     * Plugins that reach into a server's internals get the layer's adapter for them, when it has one
     * ({@code compat/openbukkit-compat-<plugin>.jar}): it joins the plugin's class path and the plugin is
     * told to use it. Adapters are the Open Bukkit Layer's own, not made or supported by the plugin's authors.
     */
    private static void attachCompat(String plugin, VPluginClassLoader loader) throws java.net.MalformedURLException {
        String name = plugin.toLowerCase(java.util.Locale.ROOT);
        Path jar = compatJar(name);
        if (BUNDLED.contains(name) || !Files.isRegularFile(jar)) {
            return;
        }
        loader.addCompat(jar.toUri().toURL());
        if (plugin.equals("WorldEdit")) {
            loader.worldEditAdapter = "org.openbukkit.compat.worldedit.OpenBukkitAdapter";
        } else if (plugin.equals("FastAsyncWorldEdit")) {
            loader.worldEditAdapter = "org.openbukkit.compat.fawe.OpenBukkitFaweAdapter";
        }
        // Citizens' skins use Mojang's account types, which Paper has from Minecraft: without NMS
        // mode they come from Minecraft's server jar on the user's machine.
        if (plugin.equals("Citizens") && !NmsMode.attached()) {
            java.net.URL authlib = NmsMode.mojangLibrary("com/mojang/authlib/");
            if (authlib != null) {
                loader.addLibrary(authlib);
            }
        }
        Native.log(
                SoulCore.LOG_LEVEL_INFO,
                "Loaded the Open Bukkit Layer compatibility adapter for " + plugin
                        + " (unofficial: made by the Open Bukkit Layer, not by the plugin's authors, who do not"
                        + " support it)");
    }

    /** The layer's jar for a plugin ({@code compat/openbukkit-compat-<name>.jar}, name in lower case). */
    private static Path compatJar(String name) {
        return Path.of(System.getProperty("openbukkit.jvm.dir"), "compat", "openbukkit-compat-" + name + ".jar");
    }

    /**
     * The classes of a plugin its adapter ({@code compat/openbukkit-compat-<plugin>.jar}) replaces, as internal
     * name prefixes listed in the adapter's {@code META-INF/openbukkit/replaces}: they are never
     * loaded, so they do not start NMS mode.
     */
    static List<String> replacedInternals(String plugin) {
        String name = plugin.toLowerCase(java.util.Locale.ROOT);
        Path jar = compatJar(name);
        if (BUNDLED.contains(name) || !Files.isRegularFile(jar)) {
            return List.of();
        }
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry e = file.getJarEntry("META-INF/openbukkit/replaces");
            if (e == null) {
                return List.of();
            }
            try (InputStream in = file.getInputStream(e)) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                        .lines()
                        .map(String::strip)
                        .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                        .toList();
            }
        } catch (java.io.IOException e) {
            return List.of();
        }
    }

    private static final java.lang.reflect.Constructor<org.bukkit.command.PluginCommand> NEW_COMMAND;

    static {
        try {
            NEW_COMMAND = org.bukkit.command.PluginCommand.class.getDeclaredConstructor(
                    String.class, org.bukkit.plugin.Plugin.class);
            NEW_COMMAND.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The commands of a {@code plugin.yml}. */
    private static List<Command> commands(JavaPlugin plugin, PluginDescriptionFile description) throws Exception {
        List<Command> out = new ArrayList<>();
        for (var entry : description.getCommands().entrySet()) {
            if (entry.getKey().contains(":")) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        "Could not load command " + entry.getKey() + " for plugin " + description.getName()
                                + ": illegal characters");
                continue;
            }
            org.bukkit.command.PluginCommand command = NEW_COMMAND.newInstance(entry.getKey(), plugin);
            Map<String, Object> props = entry.getValue() == null ? Map.of() : entry.getValue();
            if (props.get("description") != null) {
                command.setDescription(props.get("description").toString());
            }
            if (props.get("usage") != null) {
                command.setUsage(props.get("usage").toString());
            }
            if (props.get("permission") != null) {
                command.setPermission(props.get("permission").toString());
            }
            if (props.get("permission-message") != null) {
                command.setPermissionMessage(props.get("permission-message").toString());
            }
            Object aliases = props.get("aliases");
            List<String> list = new ArrayList<>();
            if (aliases instanceof List<?> l) {
                for (Object a : l) {
                    if (!a.toString().contains(":")) {
                        list.add(a.toString());
                    }
                }
            } else if (aliases != null && !aliases.toString().contains(":")) {
                list.add(aliases.toString());
            }
            command.setAliases(list);
            out.add(command);
        }
        return out;
    }

    /**
     * The jar files of {@code urls} not in {@code own} that still exist: AxAPI adds a downloaded
     * library to the plugin's class loader and deletes the file once it has relocated it.
     */
    static List<File> addedJars(java.net.URL[] urls, Set<java.net.URL> own) throws java.net.URISyntaxException {
        List<File> out = new ArrayList<>();
        for (java.net.URL url : urls) {
            if (!own.contains(url)
                    && url.getProtocol().equals("file")
                    && url.getPath().endsWith(".jar")) {
                File jar = new File(url.toURI());
                if (jar.isFile()) {
                    out.add(jar);
                }
            }
        }
        return out;
    }

    /**
     * Finds the event classes a jar (and the jars inside it) refers to, so only those native events
     * are subscribed.
     */
    private void scan(File file) throws Exception {
        if (eventScan == null) {
            eventScan = EventScan.read();
        }
        if (eventScan.get(file, kinds, packetEvents)) {
            return;
        }
        TreeSet<Integer> found = new TreeSet<>();
        Set<String> packets = new TreeSet<>();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            scan(in, 0, found, packets);
        }
        eventScan.put(file, found, packets);
        kinds.addAll(found);
        packetEvents.addAll(packets);
    }

    private static void scan(InputStream raw, int depth, Set<Integer> kinds, Set<String> packetEvents)
            throws Exception {
        java.util.jar.JarInputStream jar = new java.util.jar.JarInputStream(raw);
        for (JarEntry entry; (entry = jar.getNextJarEntry()) != null; ) {
            String name = entry.getName();
            if ((name.endsWith(".jar") || name.endsWith(".jarinjar")) && depth < 2) {
                scan(new java.io.ByteArrayInputStream(jar.readAllBytes()), depth + 1, kinds, packetEvents);
                continue;
            }
            if (!name.endsWith(".class")) {
                continue;
            }
            ClassModel model;
            try {
                model = ClassFile.of().parse(jar.readAllBytes());
            } catch (IllegalArgumentException e) {
                continue;
            }
            for (PoolEntry p : model.constantPool()) {
                if (p instanceof ClassEntry ce) {
                    Events.kindsOf(ce.asInternalName(), kinds);
                    if (ServerPackets.CLASSES.contains(ce.asInternalName())) {
                        packetEvents.add(ce.asInternalName());
                    }
                }
            }
            // A handler that only passes its event on names the event in its descriptor alone
            // (EssentialsX's PaperRecipeBookListener).
            for (var method : model.methods()) {
                var params = method.methodTypeSymbol().parameterList();
                String d = params.size() == 1 ? params.getFirst().descriptorString() : "";
                if (d.startsWith("L")) {
                    Events.kindsOf(d.substring(1, d.length() - 1), kinds);
                }
            }
        }
    }

    @Override
    public int enable(MemorySegment ctx) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            // As Paper: STARTUP plugins see no worlds yet; the worlds then load (WorldInitEvent,
            // WorldLoadEvent), then the POSTWORLD plugins are enabled and the server is loaded.
            NmsMode.enable();
            MemoryUsage.offer();
            for (Deferred d : loadAgain) {
                again.add(d.candidate);
                try {
                    int before = plugins.size();
                    loadPlugin(d.candidate);
                    if (plugins.size() > before) {
                        // back to its place in the load order
                        plugins.add(Math.min(d.index, plugins.size() - 1), plugins.removeLast());
                    }
                } catch (Throwable t) {
                    Native.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Could not load " + d.candidate.file.getName() + ": " + Native.trace(t));
                }
            }
            loadAgain.clear();
            // Loaded anew while the server runs (soulshale plugins reload): as on Paper after a
            // reload, the worlds are there before any plugin enables, the online players stay
            // (no join event) and no world events come again.
            boolean reload = Native.loads > 1;
            if (reload) {
                server.discoverWorlds();
                adoptOnlinePlayers();
            }
            List<JavaPlugin> postWorld = new ArrayList<>();
            for (JavaPlugin p : plugins) {
                if (p.getDescription().getLoad() == PluginLoadOrder.STARTUP) {
                    enableTimed(p);
                } else {
                    postWorld.add(p);
                }
            }
            if (!reload) {
                server.discoverWorlds();
                // As Paper: every world is initialised before the first one is loaded.
                for (org.bukkit.World w : server.getWorlds()) {
                    server.pluginManager.callEvent(new org.bukkit.event.world.WorldInitEvent(w));
                }
                for (org.bukkit.World w : server.getWorlds()) {
                    server.pluginManager.callEvent(new org.bukkit.event.world.WorldLoadEvent(w));
                }
            }
            if (NmsMode.running()) {
                // Mojang's entity classes need a world: generated once the worlds are there.
                try {
                    VEntity.prepareCraftClasses();
                } catch (RuntimeException e) {
                    Native.log(SoulCore.LOG_LEVEL_WARN, "NMS mode: CraftBukkit entity classes: " + Native.trace(e));
                }
            }
            for (JavaPlugin p : postWorld) {
                enableTimed(p);
            }
            // As Paper once the POSTWORLD plugins are enabled: Bukkit's own permissions
            // (bukkit.command.*, bukkit.broadcast.*) and Minecraft's (minecraft.*), with the console subscribed to the
            // defaults
            org.bukkit.util.permissions.DefaultPermissions.registerCorePermissions();
            VanillaPermissions.register();
            if (!CustomPermissions.beforePlugins()) {
                CustomPermissions.load();
            }
            server.getConsoleSender().recalculatePermissions();
            registerServerAliases();
            PaperCommands.start();
            server.pluginManager.callEvent(new org.bukkit.event.server.ServerLoadEvent(
                    reload
                            ? org.bukkit.event.server.ServerLoadEvent.LoadType.RELOAD
                            : org.bukkit.event.server.ServerLoadEvent.LoadType.STARTUP));
            // Also lists the plugins that did not load (red in /plugins) when none enabled.
            server.pluginManager.reportHosted();
            health.started(
                    plugins.stream()
                            .filter(JavaPlugin::isEnabled)
                            .map(JavaPlugin::getName)
                            .collect(java.util.stream.Collectors.toSet()),
                    java.util.stream.Stream.concat(quarantined.stream(), parked.keySet().stream())
                            .toList());
            // A hang the server came out of is no reason to hold anything against a plugin.
            server.scheduler.runTaskTimer(null, health::recovered, 200, 200);
            CompatCheck.registerCommand(server);
            CompatCheck.scheduleStartupReport(server);
            PerfMonitor.setFfiCounters(settingBool("metrics.ffi-counters", false));
            PerfMonitor.start();
            // As Paper's bundled spark: the server starts ticking.
            SparkStats.enableAfterPlugins(server.pluginManager);
            if (reload) {
                Commands.updateAll();
            } else {
                // Paper too: the server is initialized, its regions (here: the one main thread) start ticking
                server.pluginManager.callEvent(new io.papermc.paper.threadedregions.RegionizedServerInitEvent());
            }
            Events.reportUndelivered();
            server.pluginManager.dirtyPermissibles();
            WarmUp.start();
            NmsMode.collectBootstrapGarbage();
            if (!bare) {
                server.scheduler.sync(null, this::trimIdle, 400, 400, VScheduler.GLOBAL);
                // Translations a plugin registers later (item names reach the host without Texts.json).
                server.scheduler.sync(null, PacketTranslations::check, 20, 20, VScheduler.GLOBAL);
            }
            IdleGc.schedule(server);
            ClassCache.schedule(server);
            return SoulCore.STATUS_OK;
        } finally {
            Ctx.set(previous);
        }
    }

    private void trimIdle() {
        if (server.players.isEmpty() && !Generators.busy(15_000)) {
            Native.trimIdleBuffers();
            BlockCache.trimIdle();
        }
    }

    /** Enables a plugin; the time its {@code onEnable} took at debug level (startup profile, #580). */
    private void enableTimed(JavaPlugin p) {
        if (server.pluginManager.enableTried(p)) {
            // As on Paper, a plugin is enabled once at start: also when a world's generator
            // enabled it early and it failed.
            return;
        }
        long start = System.nanoTime();
        server.pluginManager.enablePlugin(p);
        Native.log(
                SoulCore.LOG_LEVEL_DEBUG,
                "Enabled " + p.getName() + " in " + (System.nanoTime() - start) / 1_000_000 + " ms");
    }

    /** The players online when the layer loads anew: they join it without a join event. */
    private static void adoptOnlinePlayers() {
        List<java.util.UUID> online = Native.uuids(out -> SoulPlayers.online(Native.plugin, out));
        if (online == null) {
            return;
        }
        for (java.util.UUID id : online) {
            MemorySegment uuid = Native.scratch().uuid(id);
            String name = Native.readString(buf -> SoulPlayers.name(Native.plugin, uuid, buf));
            if (name != null) {
                server.joined(id, name, null).registerChannels();
            }
        }
    }

    /**
     * After {@link #disable} when the server loads the layer anew: ends the layer's threads,
     * closes the plugins' class loaders and drops the hooks that would keep the layer's classes.
     */
    @Override
    public void unload() {
        server.scheduler.shutdown();
        NmsMode.unload();
        VFolia.shutdown();
        ((java.util.concurrent.ExecutorService) ChunkLoads.CHUNK_READS).shutdownNow();
        for (VPluginClassLoader loader : VPluginClassLoader.ALL) {
            try {
                loader.close();
            } catch (java.io.IOException e) {
                // the jar stays open until the loader is collected
            }
        }
        VPluginClassLoader.ALL.clear();
        Logger root = Logger.getLogger("");
        for (Handler h : root.getHandlers()) {
            root.removeHandler(h);
        }
        Log4j.releaseStdio();
        org.apache.logging.log4j.LogManager.shutdown();
        plugins.clear();
        server = null;
        instance = null;
    }

    @Override
    public int disable(MemorySegment ctx) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            PerfMonitor.stop();
            server.stopping = true;
            NmsMode.awaitCloses();
            server.pluginManager.disablePlugins();
            OfflineStats.stop();
            SavedPlayer.stop();
            NmsMode.saveAllData();
            if (health != null) {
                health.cleanStop();
            }
            SparkStats.disable();
            server.scheduler.cancelTasks(null);
            org.openbukkit.jvm.Leftovers.runShutdownHooks(Layer.class.getClassLoader());
            org.openbukkit.jvm.Leftovers.deleteExitFiles();
            return SoulCore.STATUS_OK;
        } finally {
            Ctx.set(previous);
        }
    }

    /**
     * The aliases of {@code commands.yml} as commands of the map, as Paper registers them. Unlike
     * {@code SimpleCommandMap.registerServerAliases} also for the server's own commands
     * ({@code version}, Vanilla's), which are not in the map; an alias does not replace a command.
     */
    static void registerServerAliases() {
        Map<String, org.bukkit.command.Command> known = server.commandMap.getKnownCommands();
        known.values().removeIf(c -> c instanceof org.bukkit.command.FormattedCommandAlias);
        for (var alias : server.getCommandAliases().entrySet()) {
            String label = alias.getKey().toLowerCase(java.util.Locale.ROOT);
            if (label.isEmpty()
                    || label.contains(" ")
                    || label.contains(":")
                    || known.containsKey(label)
                    || alias.getValue().length == 0) {
                continue;
            }
            known.put(label, new org.bukkit.command.FormattedCommandAlias(label, alias.getValue()));
        }
    }
}
