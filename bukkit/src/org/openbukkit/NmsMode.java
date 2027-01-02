// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;
import org.openbukkit.abi.*;
import org.openbukkit.boot.LayerLoader;
import org.openbukkit.jvm.Native;

/**
 * NMS mode: plugins that use Minecraft's internals ({@code net.minecraft.*}, CraftBukkit) get
 * Mojang's real classes from the server jar on the user's machine, on top of Soulshale (the
 * {@code nms} module, {@code org.openbukkit.nms}). It starts only when an installed plugin refers
 * to them ({@link #wanted}) or {@code nms = "on"}; otherwise nothing of it is loaded.
 *
 * <p>This class has no reference to Mojang's or the NMS module's classes; {@link NmsBridge} has
 * and is only loaded once Mojang's loader is attached.
 */
public final class NmsMode {
    private NmsMode() {}

    private static volatile boolean attached;
    private static volatile boolean running;
    /** Whether {@link #enable} has run (the shadow server started or failed). */
    private static volatile boolean started;

    private static volatile String off = "no installed plugin uses Minecraft's internals";
    /** The operator turned NMS mode off ({@code nms = "off"}). */
    private static volatile boolean turnedOff;

    private static CompletableFuture<Void> bootstrap;
    /** {@code MojangLoader.definedClassFile} of the attached loader; null before. */
    private static volatile java.lang.invoke.MethodHandle definedClassFile;
    /** {@code bukkit.data-fixer-keep}: seconds Mojang's data fixer stays after its last use. */
    static volatile long dataFixerKeep = 60;

    /** Whether Mojang's classes are attached (decided by {@link #load}; the shadow server starts later). */
    public static boolean attached() {
        return attached;
    }

    /** Whether Mojang's classes are attached but the shadow server has not started yet (plugins load). */
    static boolean pending() {
        return attached && !started;
    }

    /** Whether the shadow server runs (CraftBukkit handles work). */
    public static boolean running() {
        return running;
    }

    /** Throws when NMS mode is not running: for the CraftBukkit members that need it. */
    public static void require(String what) {
        if (!running) {
            if (attached && !started) {
                throw new NotYet("Open Bukkit Layer: " + what
                        + " needs Minecraft's internals (NMS mode), which start with " + "the worlds");
            }
            throw new UnsupportedOperationException("Open Bukkit Layer: " + what
                    + " needs Minecraft's internals (NMS mode), " + "which are off: " + off);
        }
    }

    /** NMS mode is attached, but its shadow server starts only at enable (a plugin's {@code onLoad} was too early). */
    static final class NotYet extends UnsupportedOperationException {
        NotYet(String message) {
            super(message);
        }
    }

    /** Whether {@code t} or one of its causes is a {@link NotYet}. */
    static boolean tooEarly(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof NotYet) {
                return true;
            }
        }
        return false;
    }

    /** Reflective names (dotted strings) a jar needs before it counts: version checks use a few, NBT-API-like libraries dozens. */
    private static final int REFLECTED = 20;

    /**
     * Minecraft classes named as strings a jar needs before it counts: a version check names one,
     * a plugin that reflects on Minecraft's item codec several (Take It Out).
     */
    private static final int MINECRAFT_CLASSES = 3;

    /**
     * The class version checks name to tell a server with Minecraft's internals from one without
     * (EssentialsX); it does not count as reflection, the plugin's loader answers it.
     */
    private static final String VERSION_PROBE = "net/minecraft/server/MinecraftServer";

    /** Whole Minecraft packages (strings) a jar needs before it counts: reflection helpers join them with class names. */
    private static final int PACKAGES = 3;

    /**
     * Libraries a plugin downloads at load ({@code libraries} in plugin.yml) that always use
     * Minecraft's internals: the CommandAPI's shaded builds (Freecam) and cloud's Paper and
     * Bukkit modules (Networks), also when a Paper plugin loader adds them.
     */
    private static final java.util.regex.Pattern LIBRARIES_WITH_INTERNALS =
            java.util.regex.Pattern.compile("dev\\.jorel:commandapi-[\\w-]+|org\\.incendo:cloud-(?:paper|bukkit)");

    /** libby (shaded), which downloads libraries at runtime from coordinates in the plugin's code (NobleWhitelist). */
    private static final String LIBBY = "/alessiodp/libby/";

    /** cloud's Paper and Bukkit modules as an artifact name next to their group (libby's form). */
    private static final java.util.regex.Pattern CLOUD_ARTIFACT =
            java.util.regex.Pattern.compile("cloud-(?:paper|bukkit)(?![\\w-])");

    /** Paper's plugin loader interface: a class naming it may add libraries by their coordinates. */
    private static final String PLUGIN_LOADER = "io/papermc/paper/plugin/loader/PluginLoader";

    /** cloud's class that reads Minecraft's argument types (AdvancedServerList); always linked when cloud registers commands. */
    private static final String CLOUD_ARGUMENT_TYPES = "/cloud/bukkit/internal/MinecraftArgumentTypes.class";

    /** Lamp's Brigadier argument types (shaded; FancyEconomy, AutoTreeChop): Minecraft's argument classes by reflection, created when it loads. */
    private static final String LAMP_ARGUMENT_TYPES = "/bukkit/brigadier/MinecraftArgumentType.class";

    /** takenaka's accessors (shaded under any package; ScreamingBedWars): reflection on Minecraft's classes by mapping. */
    private static final String TAKENAKA_PLATFORMS = "/takenaka/accessor/platform/MapperPlatforms.class";

    /**
     * LocaleLib's item names (shaded under any package; Quests): {@code CraftMagicNumbers.getItem} and
     * Mojang's {@code Item.getDescriptionId} by reflection, looked up when the plugin enables.
     */
    private static final String LOCALE_LIB = "/localelib/LocaleManager.class";

    /**
     * ParticleLib (shaded under any package; BetterRTP): sends particles as Minecraft's packets,
     * the class names joined from the server's package at runtime.
     */
    private static final String PARTICLE_LIB = "/particle/utils/PlayerConnectionCache.class";

    /**
     * Volmit's packed plugin classes (Iris): XZ-packed in one resource and unpacked into a jar
     * only while the plugin loads, so the scan reads none of them; Iris needs Minecraft's
     * internals (its world generation adapters).
     */
    private static final String PACKED_RUNTIME = "META-INF/volmit/runtime.xz";

    /** Marks a package in the set of reflective names. */
    private static final String PACKAGE = "package:";

    /**
     * Why a plugin jar needs Minecraft's internals, null when it does not: a class reference to
     * {@code net/minecraft/} or an unversioned CraftBukkit class the layer does not have without
     * NMS mode (also in nested jars), or at least {@value #REFLECTED} such class names as strings
     * (reflection). Packages of old versions ({@code v1_20_R3}) do not count.
     */
    static String usesInternals(File jar) {
        return usesInternals(jar, List.of());
    }

    /**
     * {@link #usesInternals(File)} without the classes under {@code replaced} (internal name
     * prefixes such as {@code net/citizensnpcs/nms/}): those the layer's adapter for the plugin
     * replaces, so they are never loaded.
     */
    static String usesInternals(File jar, List<String> replaced) {
        java.util.Set<String> reflected = new java.util.TreeSet<>();
        try (JarFile file = new JarFile(jar)) {
            // A jar that brings Netty itself does not need the server's.
            boolean ownNetty = file.getEntry(NETTY + "Channel.class") != null
                    || file.getEntry(NETTY_CONCURRENT + "DefaultThreadFactory.class") != null;
            for (JarEntry e : java.util.Collections.list(file.entries())) {
                if (e.getName().startsWith(OWN_ADAPTERS) || replaced.stream().anyMatch(e.getName()::startsWith)) {
                    // WorldEdit's and FAWE's adapters per Minecraft version and the classes a
                    // plugin's adapter replaces: the layer brings its own
                    continue;
                }
                if (e.getName().endsWith(CLOUD_ARGUMENT_TYPES)
                        || e.getName().endsWith(TAKENAKA_PLATFORMS)
                        || e.getName().endsWith(LAMP_ARGUMENT_TYPES)
                        || e.getName().endsWith(LOCALE_LIB)
                        || e.getName().endsWith(PARTICLE_LIB)) {
                    // cloud (shaded under any package) maps Brigadier's argument types through Minecraft's registry
                    return e.getName();
                }
                if (e.getName().equals(PACKED_RUNTIME)) {
                    return e.getName() + " (packed plugin classes)";
                }
                if (e.getName().equals("plugin.yml") || e.getName().equals("paper-plugin.yml")) {
                    try (InputStream in = file.getInputStream(e)) {
                        var library =
                                LIBRARIES_WITH_INTERNALS.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        if (library.find()) {
                            return e.getName() + " -> library " + library.group();
                        }
                    }
                } else if (e.getName().endsWith(".class")) {
                    try (InputStream in = file.getInputStream(e)) {
                        byte[] bytes = in.readAllBytes();
                        String text = new String(bytes, StandardCharsets.ISO_8859_1);
                        if (text.contains(PLUGIN_LOADER)) {
                            var library = LIBRARIES_WITH_INTERNALS.matcher(text);
                            if (library.find()) {
                                return e.getName() + " -> library " + library.group();
                            }
                        }
                        if (text.contains(LIBBY) && text.contains("incendo")) {
                            // libby downloads cloud at enable (group and artifact as separate strings)
                            var library = CLOUD_ARTIFACT.matcher(text);
                            if (library.find()) {
                                return e.getName() + " -> library " + library.group();
                            }
                        }
                        String hit = scan(bytes, reflected, ownNetty);
                        if (hit != null) {
                            return e.getName() + " -> " + hit;
                        }
                    }
                } else if (e.getName().endsWith(".jar")) {
                    try (ZipInputStream nested = new ZipInputStream(file.getInputStream(e))) {
                        for (var n = nested.getNextEntry(); n != null; n = nested.getNextEntry()) {
                            if (n.getName().endsWith(".class")) {
                                String hit = scan(nested.readAllBytes(), reflected, ownNetty);
                                if (hit != null) {
                                    return e.getName() + "!" + n.getName() + " -> " + hit;
                                }
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            return null;
        }
        long packages = reflected.stream().filter(n -> n.startsWith(PACKAGE)).count();
        if (packages >= PACKAGES) {
            return packages + " Minecraft packages named for reflection, e.g. "
                    + reflected.stream()
                            .filter(n -> n.startsWith(PACKAGE))
                            .findFirst()
                            .orElseThrow()
                            .substring(PACKAGE.length());
        }
        List<String> classes =
                reflected.stream().filter(n -> n.startsWith("net/minecraft/")).toList();
        if (classes.size() >= MINECRAFT_CLASSES) {
            return classes.size() + " Minecraft classes named for reflection, e.g. " + classes.getFirst();
        }
        long names = reflected.size() - packages;
        return names >= REFLECTED
                ? names + " reflective names, e.g. "
                        + reflected.stream()
                                .filter(n -> !n.startsWith(PACKAGE))
                                .findFirst()
                                .orElseThrow()
                : null;
    }

    /**
     * The results of {@link #usesInternals(File, List)} of earlier starts ({@code
     * cache/nms-scan.txt}), by jar, its size and time, the replaced prefixes and the layer's own
     * jar (whose rules decide): a start with unchanged jars reads no class of them.
     */
    private static final class ScanCache {
        private static final String NONE = "-";
        private final Path file;
        private final String layer;
        private final java.util.Map<String, String> known = new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Map<String, String> used = new java.util.concurrent.ConcurrentHashMap<>();

        private ScanCache(Path file, String layer) {
            this.file = file;
            this.layer = layer;
        }

        static ScanCache read() {
            Path dir = Path.of(System.getProperty("openbukkit.jvm.dir", "."))
                    .toAbsolutePath()
                    .normalize();
            ScanCache cache = new ScanCache(
                    dir.resolve("cache").resolve("nms-scan.txt"),
                    stamp(new File(System.getProperty("openbukkit.jvm.main-jar", ""))));
            try {
                for (String line : Files.readAllLines(cache.file, StandardCharsets.UTF_8)) {
                    int tab = line.indexOf('\t');
                    if (tab > 0) {
                        cache.known.put(line.substring(0, tab), line.substring(tab + 1));
                    }
                }
            } catch (IOException e) {
                // first start or no cache: every jar is read
            }
            return cache;
        }

        private static String stamp(File file) {
            return file.getAbsolutePath() + " " + file.length() + " " + file.lastModified();
        }

        String usesInternals(File jar, List<String> replaced) {
            String key = (stamp(jar) + " " + replaced + " " + layer)
                    .replace('\t', ' ')
                    .replace('\n', ' ');
            String hit = known.get(key);
            if (hit == null) {
                String found = NmsMode.usesInternals(jar, replaced);
                hit = found == null ? NONE : found.replace('\t', ' ').replace('\n', ' ');
            }
            used.put(key, hit);
            return hit.equals(NONE) ? null : hit;
        }

        /** Keeps the results of this start's jars (removed jars drop out). */
        void write() {
            if (used.equals(known)) {
                return;
            }
            StringBuilder out = new StringBuilder();
            used.forEach((k, v) -> out.append(k).append('\t').append(v).append('\n'));
            try {
                Files.createDirectories(file.getParent());
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.writeString(tmp, out, StandardCharsets.UTF_8);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                // the next start reads the jars again
            }
        }
    }

    /** What of Mojang's a plugin uses that {@link WarmUp} prepares. */
    enum Uses {
        /** Writes blocks into Minecraft's chunk sections, as building plugins do. */
        SECTIONS,
        /** Asks the server for the loot tables or the advancements, as plugins with bots do. */
        LOOT
    }

    /** What the classes of a plugin jar use, without those for other Minecraft versions. */
    static java.util.Set<Uses> uses(File jar) {
        var uses = java.util.EnumSet.noneOf(Uses.class);
        try (JarFile file = new JarFile(jar)) {
            for (JarEntry e : java.util.Collections.list(file.entries())) {
                String name = e.getName();
                if (!name.endsWith(".class") || name.startsWith(OWN_ADAPTERS)) {
                    continue;
                }
                try (InputStream in = file.getInputStream(e)) {
                    String text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                    if (text.contains(SECTION) && text.contains("setBlockState")) {
                        uses.add(Uses.SECTIONS);
                    }
                    if ((text.contains(ADVANCEMENTS) || text.contains(LOOT_TABLES))
                            && !name.contains(COMMAND_API)
                            && !OLD_ADAPTER.matcher(name).find()) {
                        uses.add(Uses.LOOT);
                    }
                }
            }
        } catch (IOException e) {
            // nothing to prepare for
        }
        return uses;
    }

    private static final String SECTION = "net/minecraft/world/level/chunk/LevelChunkSection";

    /** The types of {@code MinecraftServer.getAdvancements()} and {@code reloadableRegistries()}. */
    private static final String ADVANCEMENTS = "()Lnet/minecraft/server/ServerAdvancementManager;";

    private static final String LOOT_TABLES = "()Lnet/minecraft/server/ReloadableServerRegistries$Holder;";

    /** CommandAPI, in many plugins: asks only to suggest a loot table or an advancement in a command. */
    private static final String COMMAND_API = "/commandapi/nms/";

    /** A class for a Minecraft version before 26 (v1_21_R3, NMS_1_20_R4). */
    private static final java.util.regex.Pattern OLD_ADAPTER = java.util.regex.Pattern.compile("[vV_]1_\\d\\d");

    /** Where WorldEdit and FastAsyncWorldEdit keep their adapters per Minecraft version. */
    private static final String OWN_ADAPTERS = "com/sk89q/worldedit/bukkit/adapter/";

    /**
     * The server's Netty channels: plugins that hook into the network (ViaVersion, PacketEvents)
     * or run their own servers on it (Plasmo Voice) take Netty from the server, which has it in
     * NMS mode. Buffers alone do not count: the Adventure platform that many plugins shade names
     * them in fallbacks Paper never uses.
     */
    private static final String NETTY = "io/netty/channel/";
    /** Netty's executors and thread factories, which plugins take from the server as well (ajLeaderboards). */
    private static final String NETTY_CONCURRENT = "io/netty/util/concurrent/";

    private static final String[] MARKERS = {
        "net/minecraft/",
        "org/bukkit/craftbukkit/",
        NETTY,
        NETTY_CONCURRENT,
        "net.minecraft.",
        "org.bukkit.craftbukkit."
    };

    /**
     * The first internal class a class file links to, null without one; reflective names go to
     * {@code reflected}. Netty's classes count unless the jar brings its own ({@code ownNetty}).
     */
    private static String scan(byte[] cls, java.util.Set<String> reflected, boolean ownNetty) {
        String text = new String(cls, StandardCharsets.ISO_8859_1);
        for (String marker : MARKERS) {
            if (ownNetty && (marker.equals(NETTY) || marker.equals(NETTY_CONCURRENT))) {
                continue;
            }
            boolean dotted = marker.indexOf('/') < 0;
            for (int at = text.indexOf(marker); at >= 0; at = text.indexOf(marker, at + 1)) {
                int end = at + marker.length();
                while (end < text.length()
                        && (nameChar(text.charAt(end)) || text.charAt(end) == (dotted ? '.' : '/'))) {
                    end++;
                }
                String name = text.substring(at, end).replace('.', '/');
                if (name.matches(".*/v1_\\d+_R\\d+(/.*)?")
                        || name.endsWith("/")
                        || name.lastIndexOf('/') < 0
                        || !Character.isUpperCase(name.charAt(name.lastIndexOf('/') + 1))) {
                    // an old version's package or a package prefix; a whole package of Minecraft's
                    // (net.minecraft.world.item) is kept: libraries join it with a class name (nightcore)
                    if (dotted
                            && name.startsWith("net/minecraft/")
                            && !name.endsWith("/")
                            && !name.matches(".*/v1_\\d+_R\\d+(/.*)?")
                            && name.chars().filter(c -> c == '/').count() >= 2) {
                        reflected.add(PACKAGE + name);
                    }
                    continue;
                }
                if (name.startsWith("org/bukkit/craftbukkit/CraftServer")
                        || name.startsWith("org/bukkit/craftbukkit/entity/CraftHumanEntity")) {
                    // the layer has these names without NMS (LuckPerms' permission field, Paper detection)
                    continue;
                }
                if (dotted) {
                    if (!name.equals(VERSION_PROBE)) {
                        reflected.add(name);
                    }
                } else {
                    return name;
                }
            }
        }
        return null;
    }

    /**
     * Whether {@code c} continues a class or package name in a class file. Only ASCII letters,
     * digits, {@code _} and {@code $}: the constant pool's length and tag bytes that follow a
     * string are identifier-ignorable for {@link Character#isJavaIdentifierPart}, which glued
     * neighbouring strings into made-up package names (Adventure's shaded {@code MinecraftReflection}).
     */
    private static boolean nameChar(char c) {
        return c < 128 && (Character.isLetterOrDigit(c) || c == '_' || c == '$');
    }

    /**
     * Decides at load whether NMS mode starts ({@code setting}: auto, on, off) and, if so,
     * attaches Mojang's loader and runs Mojang's static bootstrap in the background ({@code
     * dataFixerKeep}: {@code bukkit.data-fixer-keep}).
     */
    static void load(java.util.Map<File, List<String>> jars, String setting, long dataFixerKeep) {
        NmsMode.dataFixerKeep = dataFixerKeep;
        String mode = setting == null ? "auto" : setting.toLowerCase(Locale.ROOT);
        if (mode.equals("off")) {
            off = "nms = \"off\" in plugins/openbukkit/config.toml";
            turnedOff = true;
            return;
        }
        List<String> reasons = new ArrayList<>();
        // The plugins (jar names without .jar) for the log line; details at debug level.
        List<String> names = new ArrayList<>();
        if (mode.equals("auto")) {
            ScanCache cache = ScanCache.read();
            // Side by side: reading every class of the plugin jars took a third of a second of
            // the start before Mojang's bootstrap could begin (#594); unchanged jars come from
            // the cache.
            List<String> hits = jars.entrySet().parallelStream()
                    .map(j -> cache.usesInternals(j.getKey(), j.getValue()))
                    .toList();
            cache.write();
            int i = 0;
            for (File jar : jars.keySet()) {
                String hit = hits.get(i++);
                if (hit != null) {
                    reasons.add(jar.getName() + " (" + hit + ")");
                    names.add(jar.getName().replaceFirst("(?i)\\.jar$", ""));
                }
            }
            if (reasons.isEmpty()) {
                return;
            }
        } else {
            reasons.add("nms = \"on\"");
            names.add("all plugins (nms = \"on\")");
        }
        // Mojang's classes come from the server's jar: the layer's internals are made for one version.
        if (VBuildInfo.otherMinecraft()) {
            off = "the server runs Minecraft " + VServer.MINECRAFT + "; NMS mode is made for Minecraft "
                    + VBuildInfo.NMS_MINECRAFT + " only (plugins that use only the Bukkit/Paper API are not affected)";
            Native.log(SoulCore.LOG_LEVEL_WARN, "NMS mode is off for " + String.join(", ", names) + ": " + off);
            return;
        }
        if (!(NmsMode.class.getClassLoader() instanceof LayerLoader loader)) {
            off = "the layer runs from the JVM's class path (jvm.class-path); NMS mode needs the default";
            Native.log(SoulCore.LOG_LEVEL_WARN, "NMS mode is off: " + off);
            return;
        }
        long start = System.nanoTime();
        try {
            URL[] urls = classPath();
            URLClassLoader boot = new URLClassLoader("openbukkit-nms-boot", new URL[] {urls[0]}, loader.own());
            Class<?> type = boot.loadClass("org.openbukkit.nms.boot.MojangLoader");
            ClassLoader mojang = (ClassLoader)
                    type.getConstructor(URL[].class, ClassLoader.class).newInstance(urls, loader.own());
            java.lang.invoke.MethodHandle owns = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(type, "owns", java.lang.invoke.MethodType.methodType(boolean.class, String.class));
            Predicate<String> owned = name -> {
                try {
                    return (boolean) owns.invokeExact(name);
                } catch (Throwable t) {
                    return false;
                }
            };
            loader.attach(mojang, owned);
            definedClassFile = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(
                            type,
                            "definedClassFile",
                            java.lang.invoke.MethodType.methodType(byte[].class, String.class))
                    .bindTo(mojang);
            // The version first, in the loading thread: plugins read it in static initialisers
            // while they load (ScreamingBedWars), before the background bootstrap ends.
            Class.forName("net.minecraft.SharedConstants", true, mojang)
                    .getMethod("tryDetectVersion")
                    .invoke(null);
            attached = true;
        } catch (Throwable t) {
            off = "Mojang's classes could not be loaded: " + t;
            Native.log(SoulCore.LOG_LEVEL_ERROR, "NMS mode is off: " + Native.trace(t));
            return;
        }
        Native.log(SoulCore.LOG_LEVEL_INFO, "NMS mode for " + String.join(", ", names));
        Native.log(
                SoulCore.LOG_LEVEL_DEBUG,
                "NMS mode for " + String.join(", ", reasons) + ": Mojang's classes attached in "
                        + (System.nanoTime() - start) / 1_000_000 + " ms; bootstrapping in the background");
        bootstrap = CompletableFuture.runAsync(NmsBridge::bootstrap, r -> {
            Thread t = new Thread(r, "Open Bukkit Layer NMS bootstrap");
            t.setDaemon(true);
            t.start();
        });
    }

    /**
     * Before a plugin loads: PacketEvents (also shaded into a plugin) reads Mojang's server
     * object in {@code onLoad}, so such a plugin waits for the bootstrap that creates it. Other
     * plugins load while the bootstrap runs. Says before the plugin's own error when its
     * PacketEvents cannot start.
     */
    static void beforeLoad(File jar) {
        if (!attached && !turnedOff) {
            return;
        }
        try (JarFile file = new JarFile(jar)) {
            boolean packetEvents = file.stream().anyMatch(e -> e.getName().endsWith("/SpigotReflectionUtil.class"));
            if (!packetEvents) {
                return;
            }
            String problem = packetEventsProblem(jar.getName(), newestIfTooOld(file), turnedOff);
            if (problem != null) {
                Native.log(SoulCore.LOG_LEVEL_WARN, problem);
            }
            if (!attached) {
                return;
            }
        } catch (IOException e) {
            return;
        }
        if (bootstrap.isDone()) {
            return;
        }
        long start = System.nanoTime();
        try {
            bootstrap.join();
        } catch (Throwable t) {
            // enable() reports it
            return;
        }
        Native.log(
                SoulCore.LOG_LEVEL_DEBUG,
                "NMS mode: " + jar.getName() + " waited " + (System.nanoTime() - start) / 1_000_000
                        + " ms for Mojang's bootstrap (PacketEvents reads the server while it loads)");
    }

    /**
     * PacketEvents (also shaded into a plugin) takes the newest release of its version table
     * ({@code ServerVersion}) whose name is part of {@code getBukkitVersion()} (26.4 for
     * 26.4.1-R0.1-SNAPSHOT: it starts, as on Paper, and says itself that it does not know the
     * exact version). Without any it takes the server for 1.8.8 and fails to start with a
     * NullPointerException (on Paper as well): packet ids and block states change between
     * releases, so it cannot be told an older one either (told 26.3 on 26.4.1, AntiPopup 13.3
     * starts, but no player can join). Returns the newest release such a table has, null when
     * it has the server's or the jar has no table.
     */
    static String newestIfTooOld(JarFile file) throws IOException {
        JarEntry table = file.stream()
                .filter(e -> e.getName().endsWith("/manager/server/ServerVersion.class"))
                .findFirst()
                .orElse(null);
        if (table == null) {
            return null;
        }
        byte[] bytes;
        try (InputStream in = file.getInputStream(table)) {
            bytes = in.readAllBytes();
        }
        List<String> releases = java.util.regex.Pattern.compile("V_\\d+(?:_\\d+)+")
                .matcher(new String(bytes, StandardCharsets.ISO_8859_1))
                .results()
                .map(m -> m.group().substring(2).replace('_', '.'))
                .toList();
        String bukkitVersion = VServer.MINECRAFT + "-R0.1-SNAPSHOT";
        if (releases.stream().anyMatch(bukkitVersion::contains)) {
            return null;
        }
        return releases.stream().max(PretendVersions::compare).orElse(null);
    }

    /**
     * What keeps a jar's PacketEvents from starting and what to do about it, null when nothing
     * does: {@code newest} of {@link #newestIfTooOld}, {@code nmsOff}: the operator's setting.
     */
    static String packetEventsProblem(String jar, String newest, boolean nmsOff) {
        if (newest != null) {
            return jar + " does not support Minecraft " + VServer.MINECRAFT + ": the PacketEvents library inside it"
                    + " knows Minecraft only up to " + newest + ". The plugin most likely cannot start, also not on"
                    + " Paper " + VServer.MINECRAFT + ". Install a version of it made for Minecraft "
                    + VServer.MINECRAFT;
        }
        return nmsOff
                ? jar + " needs Minecraft's internals (PacketEvents), which are turned off: set nms = \"auto\""
                        + " under [bukkit] in plugins/openbukkit/config.toml and restart the server"
                : null;
    }

    /**
     * The class file of a Mojang class (internal name) as NMS mode defined it, for the class
     * cache ({@link ClassCache}): null without NMS mode, for a class it did not define or one it
     * defined as Mojang's jar holds it.
     */
    static byte[] definedClassFile(String path) {
        java.lang.invoke.MethodHandle handle = definedClassFile;
        if (handle == null) {
            return null;
        }
        try {
            return (byte[]) handle.invokeExact(path);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Waits for Mojang's bootstrap: when the layer loads anew, off the server thread before enable. */
    static void awaitBootstrap() {
        if (attached && bootstrap != null) {
            try {
                bootstrap.join();
            } catch (Throwable t) {
                // enable() reports it
            }
        }
    }

    /** A world is saved: with it what plugins keep in {@code getDataStorage()}. */
    static void saveData(VWorld world) {
        if (running()) {
            org.openbukkit.nms.Nms.saveData(world.dimensionKey());
        }
    }

    /** {@link #saveData} at once: the world unloads, its folder may be deleted right after. */
    static void closeData(VWorld world) {
        if (running()) {
            org.openbukkit.nms.Nms.closeData(world.dimensionKey());
        }
    }

    /** {@link #saveData} of all worlds at once: the layer stops, its plugins are disabled. */
    static void saveAllData() {
        if (running()) {
            org.openbukkit.nms.Nms.saveAllData();
        }
    }

    /** The plugins' network handlers see the end of the connections closed so far, for a moment at most. */
    static void awaitCloses() {
        if (running()) {
            org.openbukkit.nms.Nms.awaitCloses();
        }
    }

    /** Ends NMS mode's threads (the layer is unloaded). */
    static void unload() {
        if (attached) {
            awaitBootstrap();
            try {
                org.openbukkit.nms.Nms.shutdown();
            } catch (Throwable t) {
                Native.log(SoulCore.LOG_LEVEL_WARN, "NMS mode did not stop cleanly: " + t);
            }
        }
    }

    /**
     * Starts the shadow server at enable (before any plugin's {@code onEnable}), or earlier when
     * a world of the default world needs a STARTUP plugin's generator; once.
     */
    static void enable() {
        if (!attached || started) {
            return;
        }
        started = true;
        long start = System.nanoTime();
        try {
            bootstrap.join();
            long booted = System.nanoTime();
            List<String> differences = NmsBridge.start();
            if (!differences.isEmpty()) {
                off = "Mojang's registries differ from the server's: " + String.join("; ", differences);
                Native.log(SoulCore.LOG_LEVEL_ERROR, "NMS mode is off: " + off);
                return;
            }
            running = true;
            // Paper's MinecraftServer.currentTick (a static field plugins read): set at each tick start.
            Layer.server.scheduler.sync(
                    null,
                    () -> {
                        int tick = Layer.server.getCurrentTick();
                        VFolia.tick = tick;
                        org.openbukkit.nms.PaperMembers.serverTick(tick);
                        org.openbukkit.nms.AttributeMaxima.tick();
                    },
                    0,
                    1,
                    VScheduler.GLOBAL);
            Native.log(
                    SoulCore.LOG_LEVEL_INFO,
                    "NMS mode ready in " + (System.nanoTime() - start) / 1_000_000 + " ms (waited "
                            + (booted - start) / 1_000_000 + " ms for the bootstrap)");
        } catch (Throwable t) {
            off = "the shadow server failed to start: " + t;
            Native.log(SoulCore.LOG_LEVEL_ERROR, "NMS mode is off: " + Native.trace(t));
        }
    }

    /**
     * Before an attribute is written and after a plugin loaded or enabled: the server gets the
     * maxima plugins changed in Mojang's attributes ({@code RangedAttribute.maxValue}).
     */
    static void syncAttributeMaxima() {
        if (attached) {
            org.openbukkit.nms.AttributeMaxima.sync();
        }
    }

    /** A plugin removed an entity: its mirror (if any) is forgotten, riders' mirrors leave it. */
    static void removed(java.util.UUID uuid) {
        if (running) {
            NmsBridge.removed(uuid);
        }
    }

    /** How long after the start the bootstrap's garbage is collected. */
    private static final long STARTUP_GC_DELAY_MS = 1_000;

    /**
     * The bootstrap leaves much garbage (data pack parsing): collected once after the start so
     * the heap shrinks back instead of staying at its peak. On a daemon thread a moment after
     * the plugins are enabled: a full collection stops every thread that runs Java code, also
     * the server thread while it still enables the layer (#580, #594) and, for half a second and
     * longer on a busy machine, the game of players already online: then {@link IdleGc} collects
     * once they left.
     */
    static void collectBootstrapGarbage() {
        if (!running) {
            return;
        }
        Thread thread = new Thread(
                () -> {
                    try {
                        Thread.sleep(STARTUP_GC_DELAY_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (Layer.server.players.isEmpty()) {
                        System.gc();
                    }
                },
                "Open Bukkit Layer startup GC");
        thread.setDaemon(true);
        thread.start();
    }

    /** The mirror of an entity ({@code CraftEntity.getHandle()}). */
    public static Object handle(Object entity) {
        return NmsBridge.handle((VEntity) entity);
    }

    /** Mojang's damage source of a Bukkit one ({@code CraftDamageSource.getHandle()}). */
    public static Object damageSource(org.bukkit.damage.DamageSource source) {
        return NmsBridge.damageSource(source);
    }

    /** The shadow level of a world ({@code CraftWorld.getHandle()}). */
    public static Object level(Object world) {
        return NmsBridge.level((VWorld) world);
    }

    /** A new Mojang entity of a Bukkit entity class, not added to the world ({@code CraftWorld.createEntity}). */
    public static Object createEntity(
            Object world, org.bukkit.Location at, Class<? extends org.bukkit.entity.Entity> type, boolean randomize) {
        return NmsEntities.create((VWorld) world, at, type, randomize);
    }

    /** What a plugin changed through the Mojang entity of an entity made outside the world goes into its spawn data. */
    static void draftChanges(VWorldGaps.Unspawned.State state) {
        NmsEntities.draftChanges(state);
    }

    /** The saved data (SNBT) of a Mojang entity that is only in a shadow level ({@link VEntity#shadow}). */
    static String shadowData(Object entity) {
        return NmsEntities.data(entity);
    }

    /** Loads a Mojang entity that is only in a shadow level from data (SNBT), as {@code /data merge} does. */
    static void setShadowData(Object entity, String snbt) {
        NmsEntities.load(entity, snbt);
    }

    /** A loaded chunk of a world's shadow level ({@code CraftChunk.getHandle()}); null when not loaded. */
    public static Object chunk(Object world, int x, int z) {
        return NmsBridge.chunk((VWorld) world, x, z);
    }

    /** One of Mojang's play packets as Soulshale's protocol carries it: its name, direction and wire body. */
    public record WirePacket(String name, boolean clientbound, byte[] body) {}

    /**
     * A Mojang packet object as wire bytes ({@code PacketContainer.fromPacket}); null outside NMS
     * mode, for anything else than a packet and for a packet the play protocol cannot encode.
     */
    public static WirePacket wire(Object packet) {
        return attached() && packet != null ? NmsPackets.wire(packet) : null;
    }

    /** Mojang's packet object of a play packet's wire body ({@code PacketContainer.getHandle()}); null when it has none. */
    public static Object packet(boolean clientbound, byte[] body) {
        return attached() ? NmsPackets.packet(clientbound, body) : null;
    }

    /** The shadow server ({@code CraftServer.getServer()}). */
    public static Object server() {
        return NmsBridge.server();
    }

    /** Mojang's command source of a sender ({@code VanillaCommandWrapper.getListener}). */
    public static Object commandSource(org.bukkit.command.CommandSender sender) {
        return NmsBridge.commandSource(sender);
    }

    /** A Paper command source that is Mojang's as well ({@code PaperCommands.Source.of} in NMS mode). */
    public static io.papermc.paper.command.brigadier.CommandSourceStack paperSource(
            org.bukkit.command.CommandSender sender, org.bukkit.Location at, org.bukkit.entity.Entity executor) {
        return NmsBridge.paperSource(sender, at, executor);
    }

    /** Mojang's block state of a state id ({@code CraftBlockState.getHandle()}). */
    public static Object blockState(int id) {
        return NmsBridge.blockState(id);
    }

    /** Mojang's copy of a Bukkit item stack. */
    public static Object toMojang(org.bukkit.inventory.ItemStack stack) {
        return NmsBridge.toMojang(stack);
    }

    /** The Bukkit stack of Mojang's item stack: sharing it ({@code mirror}) or a copy. */
    public static org.bukkit.inventory.ItemStack toBukkit(Object stack, boolean mirror) {
        return NmsBridge.toBukkit(stack, mirror);
    }

    /** Mojang's stack of a Bukkit stack: a server stack's own (live) one, else a copy. */
    public static Object itemHandle(org.bukkit.inventory.ItemStack stack) {
        return stack instanceof VItemStack v ? NmsBridge.handle(v) : NmsBridge.toMojang(stack);
    }

    /** A new server stack once Mojang's classes are attached ({@code CraftItemStack}). */
    static VItemStack craftStack(org.bukkit.Material type, int amount) {
        return NmsBridge.craftStack(type, amount);
    }

    /** Mojang's new stack of one of Mojang's items ({@code CraftItemStack.asNewCraftStack}). */
    public static Object newMojangStack(Object item) {
        return NmsBridge.newMojangStack(item);
    }

    /** Gives a new server stack its Mojang stack. */
    static void attach(VItemStack stack) {
        NmsBridge.attach(stack);
    }

    /** Gives a copy of a server stack a copy of the original's Mojang stack. */
    static void attachCopy(VItemStack copy, VItemStack original) {
        NmsBridge.attachCopy(copy, original);
    }

    /** Reads back what a plugin changed in a stack's Mojang stack. */
    static void pull(VItemStack stack) {
        NmsBridge.pull(stack);
    }

    /** Writes a stack's state into its Mojang stack. */
    static void push(VItemStack stack) {
        NmsBridge.push(stack);
    }

    /** Writes a stack's new count into its Mojang stack. */
    static void pushAmount(VItemStack stack, int amount) {
        NmsBridge.pushAmount(stack, amount);
    }

    /** A value of one of Mojang's registries ({@code registry} without namespace: {@code entity_type}); null when unknown. */
    public static Object registryValue(String registry, org.bukkit.NamespacedKey key) {
        return NmsRegistries.registryValue(registry, key);
    }

    /** The holder of a value of one of Mojang's registries; null when unknown. */
    public static Object registryHolder(String registry, org.bukkit.NamespacedKey key) {
        return NmsRegistries.registryHolder(registry, key);
    }

    /** The key of a value of one of Mojang's registries; null when it is not registered. */
    public static org.bukkit.NamespacedKey registryKey(String registry, Object value) {
        return NmsRegistries.registryKey(registry, value);
    }

    /** The shadow server's registries ({@code RegistryAccess}). */
    public static Object registries() {
        return NmsRegistries.registries();
    }

    /** The class of Mojang's entities of a Bukkit entity interface (their mirrors); null when unknown. */
    static Class<?> entityClass(Class<?> bukkit) {
        return NmsRegistries.entityClass(bukkit);
    }

    /** A potion's effects from Mojang's {@code potion} registry. */
    static org.bukkit.potion.PotionType.InternalPotionData potionData(org.bukkit.NamespacedKey key) {
        return NmsRegistries.potionData(key);
    }

    /** Mojang's compound tag of an SNBT compound ({@code CraftPersistentDataContainer.toTagCompound}). */
    public static Object tag(String snbt) {
        return NmsRegistries.tag(snbt);
    }

    /** The SNBT of one of Mojang's tags. */
    public static String snbt(Object tag) {
        return tag.toString();
    }

    /** The server's copy of a Bukkit item stack ({@code CraftItemStack.asCraftCopy}). */
    public static org.bukkit.inventory.ItemStack copy(org.bukkit.inventory.ItemStack stack) {
        return VItemStack.view(stack).clone();
    }

    /** Gives the server the profile a plugin set on the player's mirror, when it changed. */
    static void syncProfile(VPlayer player) {
        NmsBridge.syncProfile(player);
    }

    /** The Bukkit view of the menu a plugin runs that a player sees ({@code getOpenInventory()}); null for none. */
    static org.bukkit.inventory.InventoryView pluginMenuView(UUID player) {
        return NmsBridge.pluginMenuView(player);
    }

    /**
     * Opens the menu of an inventory over one of Mojang's containers for a player ({@code
     * HumanEntity.openInventory}): the view of the open menu, null when a listener cancelled it.
     */
    static org.bukkit.inventory.InventoryView openMenu(VPlayer player, VMojangInventory inventory) {
        return NmsOpenMenus.open(player, inventory);
    }

    /** Closes the menu a plugin runs that a player sees, with its close event; false when there is none. */
    static boolean closePluginMenu(UUID player, org.bukkit.event.inventory.InventoryCloseEvent.Reason reason) {
        return NmsBridge.closePluginMenu(player, reason);
    }

    /**
     * The server opens a menu of its own for a player, or the player leaves: a plugin's menu the
     * player sees ends, {@code quiet} without its close event.
     */
    static void dropPluginMenu(
            UUID player, org.bukkit.event.inventory.InventoryCloseEvent.Reason reason, boolean quiet) {
        NmsBridge.dropPluginMenu(player, reason, quiet);
    }

    /** Sends a player's open menu again under a new title ({@code CraftInventoryView.sendInventoryTitleChange}). */
    public static void retitle(org.bukkit.entity.HumanEntity player, String title) {
        NmsBridge.retitle(player, title);
    }

    /** A player's join listeners ran: what Paper sends only after them goes out now (NMS mode). */
    static void afterJoin(UUID player) {
        if (running) {
            try {
                NmsBridge.afterJoin(player);
            } catch (Throwable t) {
                Native.log(SoulCore.LOG_LEVEL_ERROR, "NMS mode: after the join of " + player + ": " + Native.trace(t));
            }
        }
    }

    /** A player joined: its mirror exists from now on (Mojang's player list shows every player). */
    static void joined(UUID player) {
        if (running) {
            try {
                NmsBridge.joined(player);
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR, "NMS mode: no mirror for player " + player + ": " + Native.trace(t));
            }
        }
    }

    /**
     * A login's connection the network tap does not see, listed in the shadow server's connections
     * as on Paper (plugins look it up by the address object of its {@code PlayerConnection}): the
     * address object to report for the login ({@code address} itself unless it was listed before).
     */
    static java.net.InetSocketAddress listLogin(UUID player, java.net.InetSocketAddress address) {
        return running ? NmsBridge.listLogin(player, address) : address;
    }

    /** The tapped connection that logs in with {@code name}, null without NMS mode or when the tap does not have it. */
    static NmsBridge.TappedLogin tappedLogin(String name) {
        // NmsBridge implements a class of nms.jar: only loaded once NMS mode is attached
        return attached ? NmsBridge.tappedLogin(name) : null;
    }

    /** A player left. */
    static void quit(UUID player) {
        if (running) {
            NmsBridge.quit(player);
        }
    }

    /**
     * A library jar of Mojang's server jar (Soulshale's cached copy, unpacked as for NMS mode),
     * e.g. {@code com/mojang/authlib/}: for an adapter whose plugin needs Mojang's account
     * types without NMS mode (Citizens' skins). Null when there is none.
     */
    static URL mojangLibrary(String path) {
        try {
            Path out = unpacked();
            try (var files = Files.walk(out.resolve("libraries"))) {
                String sep = out.getFileSystem().getSeparator();
                String want = path.replace("/", sep);
                return files.filter(p -> p.toString().endsWith(".jar")
                                && out.relativize(p).toString().startsWith("libraries" + sep + want))
                        .findFirst()
                        .map(p -> {
                            try {
                                return p.toUri().toURL();
                            } catch (java.net.MalformedURLException e) {
                                return null;
                            }
                        })
                        .orElse(null);
            }
        } catch (Exception e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "No " + path + " from Minecraft's server jar: " + e);
            return null;
        }
    }

    /** Mojang's server jar unpacked into {@code libraries/minecraft/<sha1>/} (once). */
    static Path unpacked() throws Exception {
        Path dir = Path.of(System.getProperty("openbukkit.jvm.dir"))
                .toAbsolutePath()
                .normalize();
        var s = Native.scratch();
        MemorySegment buf = s.strBuf(4096);
        int status = SoulHosting.vanilla_server_jar(Native.plugin, buf);
        if (status != SoulCore.STATUS_OK) {
            throw new IOException("the server has no Minecraft server jar (status " + status + ")");
        }
        Path jar = Path.of(Native.string(buf, true));
        // "-2": the inner server jar is unpacked without its signature (older unpacks kept it).
        String name = jar.getFileName().toString().replaceAll("\\.jar$", "") + "-2";
        Path out = dir.resolve("libraries").resolve("minecraft").resolve(name);
        synchronized (NmsMode.class) {
            privateDir(out.getParent());
            if (!Files.isRegularFile(out.resolve(".complete"))) {
                unpack(jar, out);
                // Only one Minecraft version is in use: earlier unpacks are removed.
                try (var others = Files.list(out.getParent())) {
                    for (Path other : others.filter(p -> !p.equals(out)).toList()) {
                        delete(other);
                    }
                }
            }
        }
        return out;
    }

    /** The jars of an unpacked server jar: the inner server jar first, then its libraries. */
    static URL[] jarsOf(Path unpacked) throws IOException {
        List<URL> urls = new ArrayList<>();
        try (var files = Files.walk(unpacked)) {
            for (Path p :
                    files.filter(p -> p.toString().endsWith(".jar")).sorted().toList()) {
                urls.add(
                        p.toString().contains("versions") ? 0 : urls.size(),
                        p.toUri().toURL());
            }
        }
        return urls.toArray(URL[]::new);
    }

    /**
     * The class path of Mojang's loader: the NMS module's jar, then the inner server jar and the
     * libraries of Mojang's server jar (Soulshale's cached copy), unpacked once into
     * {@code libraries/minecraft/<sha1>/}.
     */
    private static URL[] classPath() throws Exception {
        Path dir = Path.of(System.getProperty("openbukkit.jvm.dir"))
                .toAbsolutePath()
                .normalize();
        Path module = dir.resolve("nms.jar");
        if (!Files.isRegularFile(module)) {
            throw new IOException("missing " + module);
        }
        Path out = unpacked();
        List<URL> urls = new ArrayList<>();
        urls.add(module.toUri().toURL());
        try (var files = Files.walk(out)) {
            List<Path> jars =
                    files.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
            for (Path p : jars) {
                if (p.toString().contains("versions")) {
                    urls.add(1, p.toUri().toURL());
                } else {
                    urls.add(p.toUri().toURL());
                }
            }
        }
        return urls.toArray(URL[]::new);
    }

    /**
     * Copies Mojang's inner server jar without its signature (manifest digests and signature
     * files): a signed jar makes the JVM hash every class it loads and keep the 2.7 MB manifest
     * of per-class digests in memory as long as the jar is open. The classes are the same.
     */
    private static void unsigned(InputStream in, Path to) throws IOException {
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in);
                java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                        new java.io.BufferedOutputStream(Files.newOutputStream(to), 1 << 16))) {
            out.setLevel(java.util.zip.Deflater.BEST_SPEED);
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                String n = e.getName().toUpperCase(Locale.ROOT);
                if (n.equals("META-INF/MANIFEST.MF")
                        || (n.startsWith("META-INF/")
                                && n.indexOf('/', 9) < 0
                                && (n.endsWith(".SF")
                                        || n.endsWith(".RSA")
                                        || n.endsWith(".DSA")
                                        || n.endsWith(".EC")))) {
                    continue;
                }
                out.putNextEntry(new java.util.zip.ZipEntry(e.getName()));
                zip.transferTo(out);
                out.closeEntry();
            }
        }
    }

    /** Deletes a file or a directory with its contents; nothing when it does not exist. */
    private static void delete(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var files = Files.walk(path)) {
            for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    /** A folder of code the JVM runs: only accessible to the server's user (POSIX). */
    private static void privateDir(Path dir) throws IOException {
        Files.createDirectories(dir);
        try {
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException e) {
            // not POSIX
        }
    }

    /** Unpacks the inner server jar and the libraries of Mojang's bundler jar. */
    private static void unpack(Path jar, Path out) throws IOException {
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        delete(tmp);
        try (JarFile file = new JarFile(jar.toFile())) {
            for (JarEntry e : java.util.Collections.list(file.entries())) {
                String n = e.getName();
                if (e.isDirectory()
                        || !n.endsWith(".jar")
                        || !(n.startsWith("META-INF/versions/") || n.startsWith("META-INF/libraries/"))) {
                    continue;
                }
                Path to = tmp.resolve(n.substring("META-INF/".length())).normalize();
                if (!to.startsWith(tmp)) {
                    continue;
                }
                Files.createDirectories(to.getParent());
                try (InputStream in = file.getInputStream(e)) {
                    if (n.startsWith("META-INF/versions/")) {
                        unsigned(in, to);
                    } else {
                        Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        Files.createFile(tmp.resolve(".complete"));
        Files.move(tmp, out, StandardCopyOption.ATOMIC_MOVE);
    }
}
