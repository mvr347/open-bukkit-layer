// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The class loader of one plugin jar: the API and the layer first, then the jar, then its
 * {@code libraries:}, then the classes of the other plugins (Bukkit's shared class lookup). Plugins
 * get one of its subclasses under Paper's names: {@link org.bukkit.plugin.java.PluginClassLoader} for
 * a Bukkit plugin, {@link io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader} for a
 * Paper plugin.
 */
public abstract class VPluginClassLoader extends URLClassLoader implements ConfiguredPluginClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** Every plugin's loader in load order. */
    static final List<VPluginClassLoader> ALL = new CopyOnWriteArrayList<>();

    private final PluginDescriptionFile description;
    private final File file;
    private final File dataFolder;
    private final Logger logger;
    private final ClassLoader libraries;
    /** The paths of the jars the plugin's loader added ({@code addToPluginClasspath}). */
    private final Set<String> added;

    private JavaPlugin plugin;
    /** Adapts the classes of a plugin built against an older API; null when it needs nothing. */
    private LegacyApi legacy;
    /** Built for 1.12 or older (no api-version): sees the legacy materials ({@link LegacyMaterialCalls}). */
    private boolean legacyMaterials;
    /** The Minecraft version this plugin is told ({@link PretendVersions}); null: the real one. */
    private volatile String pretendVersion;

    /** A class of this plugin as the layer loads it: rewritten for the current API ({@code UnsafeValues.processClass}). */
    byte[] process(String name, byte[] bytes) {
        return process(name, bytes, true);
    }

    /** With {@code adapt} also for a plugin built for an older API, which the jars its loader added are not. */
    private byte[] process(String name, byte[] bytes, boolean adapt) {
        PlayerRecords.scan(bytes);
        if (adapt && legacyMaterials) {
            bytes = LegacyMaterialCalls.rewrite(bytes, this);
        }
        if (adapt) {
            bytes = LegacyNames.rewrite(bytes, getParent(), this);
        }
        bytes = Detached.rewrite(bytes);
        bytes = ListenerCalls.rewrite(bytes, this);
        bytes = PluginExit.rewrite(bytes, this);
        if (adapt && legacy != null) {
            bytes = legacy.rewrite(name, bytes);
        }
        return bytes;
    }

    // Listed at once for the shared class lookup; the subclasses only add fields that lookups never
    // read.
    @SuppressWarnings("this-escape")
    protected VPluginClassLoader(
            File file,
            PluginDescriptionFile description,
            File dataFolder,
            Logger logger,
            ClassLoader parent,
            ClassLoader libraries,
            List<Path> pluginClasspath)
            throws java.net.MalformedURLException {
        super(description.getName(), urls(file, pluginClasspath), parent);
        this.added = Arrays.stream(getURLs()).skip(1).map(URL::getPath).collect(Collectors.toUnmodifiableSet());
        this.file = file;
        this.description = description;
        this.dataFolder = dataFolder;
        this.logger = logger;
        this.libraries = libraries;
        ALL.add(this);
    }

    private static URL[] urls(File file, List<Path> pluginClasspath) throws java.net.MalformedURLException {
        URL[] urls = new URL[pluginClasspath.size() + 1];
        urls[0] = file.toURI().toURL();
        for (int i = 1; i < urls.length; i++) {
            urls[i] = pluginClasspath.get(i - 1).toUri().toURL();
        }
        return urls;
    }

    /** The logger of a plugin, under its prefix as on Paper. */
    protected static Logger pluginLogger(PluginDescriptionFile description) {
        return Layer.pluginLogger(description.getPrefix() != null ? description.getPrefix() : description.getName());
    }

    /** Construction failed before registration. Leave the shared lookup and close only our loaders. */
    void discard(Throwable failure, boolean ownLibraries) {
        ALL.remove(this);
        for (ClassLoader loader : new ClassLoader[] {this, compat, ownLibraries ? libraries : null}) {
            if (loader instanceof URLClassLoader urls) {
                try {
                    urls.close();
                } catch (java.io.IOException | RuntimeException e) {
                    failure.addSuppressed(e);
                }
            }
        }
    }

    /** The plugin's jar. */
    File jar() {
        return file;
    }

    /** Defines a class of the jar, with renamed API constants replaced ({@link LegacyNames}). */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/') + ".class";
        URL url = compat != null ? compat.findResource(path) : null;
        if (url == null) {
            url = findResource(path);
        }
        if (url == null) {
            throw new ClassNotFoundException(name);
        }
        try {
            java.net.URLConnection connection = url.openConnection();
            byte[] bytes;
            URL source = url;
            java.security.CodeSigner[] signers = null;
            java.util.jar.Manifest manifest = null;
            // Signers and manifest are read before the stream closes: without URL caches
            // (URLConnection.setDefaultUseCaches(false)) closing it closes the jar file.
            try (java.io.InputStream in = connection.getInputStream()) {
                bytes = in.readAllBytes();
                if (connection instanceof java.net.JarURLConnection jar) {
                    source = jar.getJarFileURL();
                    signers = jar.getJarEntry().getCodeSigners();
                    manifest = jar.getManifest();
                }
            }
            int dot = name.lastIndexOf('.');
            if (dot > 0 && getDefinedPackage(name.substring(0, dot)) == null) {
                try {
                    if (manifest != null) {
                        definePackage(name.substring(0, dot), manifest, source);
                    } else {
                        definePackage(name.substring(0, dot), null, null, null, null, null, null, null);
                    }
                } catch (IllegalArgumentException e) {
                    // defined concurrently
                }
            }
            bytes = process(name, bytes, !added.contains(source.getPath()));
            return defineClass(name, bytes, 0, bytes.length, new java.security.CodeSource(source, signers));
        } catch (java.io.IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    /** Whether {@link #missingServerClass} has warned for this plugin. */
    private volatile boolean warnedMissing;

    /**
     * Says once per plugin that it needs a server class that is not there: one of Mojang's that
     * Minecraft has no longer (renamed or removed since the version the plugin is built for), or
     * one of Paper's CraftBukkit internals that Soulshale does not have. What fails next comes from
     * that. Lookups by name ({@code Class.forName}), the packages of old versions
     * ({@code net.minecraft.server.Entity}, {@code net.minecraft.server.v1_..},
     * {@code org.bukkit.craftbukkit.v1_..}) and the client's classes are left out: plugins probe
     * them to find their version or side.
     */
    private void missingServerClass(String name) {
        boolean mojang = name.startsWith("net.minecraft.");
        boolean craft = name.startsWith("org.bukkit.craftbukkit.");
        if (warnedMissing
                || !(mojang || craft)
                || name.startsWith("net.minecraft.client.")
                || name.startsWith("net.minecraft.server.v1_")
                || name.startsWith("org.bukkit.craftbukkit.v1_")
                || name.lastIndexOf('.') == "net.minecraft.server".length()
                || (mojang && !NmsMode.attached())
                || StackWalker.getInstance()
                        .walk(s -> s.anyMatch(f -> f.getClassName().equals("java.lang.Class")))) {
            return;
        }
        warnedMissing = true;
        logger.warning(
                mojang
                        ? description.getFullName() + " needs Minecraft's " + name + ", which Minecraft "
                                + VServer.MINECRAFT
                                + " does not have: the plugin is built for another Minecraft version, and what uses"
                                + " that class fails"
                        : description.getFullName() + " needs Paper's internal " + name
                                + ", which the Open Bukkit Layer does not have: " + "what uses that class fails");
    }

    /** Adapts this plugin's classes to the current API when it is built against an older one. */
    void adaptToApi(String current) {
        pretendVersion = PretendVersions.of(description, logger);
        if (description.getAPIVersion() == null) {
            // As Paper says it.
            logger.warning("Legacy plugin " + description.getFullName() + " does not specify an api-version.");
            legacyMaterials = true;
            LegacyMaterials.prepare();
        }
        if (LegacyApi.older(description.getAPIVersion(), current)) {
            legacy = LegacyApi.open(file, description, this);
        }
    }

    /** The Minecraft version this plugin is told, null for the real one ({@link PretendVersions}). */
    String pretendVersion() {
        return pretendVersion;
    }

    /**
     * The class file of an internal name as this plugin sees it (API and layer, jar, libraries,
     * other plugins), without loading the class; null when there is none.
     */
    java.io.InputStream classFile(String internalName) {
        String resource = internalName + ".class";
        try {
            URL url = getResource(resource);
            if (url == null && libraries != null) {
                url = libraries.getResource(resource);
            }
            if (url == null) {
                for (VPluginClassLoader other : ALL) {
                    url = other.findResource(resource);
                    if (url != null) {
                        break;
                    }
                }
            }
            return url != null ? url.openStream() : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** Adds a library jar the layer provides for this plugin's adapter to its class path. */
    void addLibrary(URL jar) {
        addURL(jar);
    }

    /**
     * The class of this plugin's adapter that connects it to the server's standard contracts
     * ({@code META-INF/openbukkit/bridge} in its adapter jar), null without one.
     */
    String bridge() {
        URL url = compat != null ? compat.findResource("META-INF/openbukkit/bridge") : null;
        if (url == null) {
            return null;
        }
        try (java.io.InputStream in = url.openStream()) {
            String name = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            return name.isEmpty() ? null : name;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * The layer's adapter class this plugin (WorldEdit or FastAsyncWorldEdit) is told to use in
     * {@code -Dworldedit.bukkit.adapter} when it enables, null for none: both read the same property,
     * so it is set for each right before its {@code onEnable}.
     */
    volatile String worldEditAdapter;

    /** Adds the layer's adapter jar for this plugin to its class path. */
    void addCompat(URL jar) {
        addURL(jar);
        compat = new URLClassLoader(new URL[] {jar}, null);
    }

    /**
     * The layer's adapter jar for this plugin ({@code compat/openbukkit-compat-<plugin>.jar}), null without one:
     * its classes come first, also those the plugin has itself (a replacement for a class that
     * reaches into Paper's internals, as squaremap's chunk reader).
     */
    private URLClassLoader compat;

    @Override
    public PluginMeta getConfiguration() {
        return description;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        return loadClass(name, resolve, true, true);
    }

    @Override
    public Class<?> loadClass(String name, boolean resolve, boolean checkGlobal, boolean checkLibraries)
            throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null) {
                try {
                    c = getParent().loadClass(name);
                } catch (ClassNotFoundException e) {
                    // not an API or layer class
                }
            }
            if (c == null) {
                // NMS mode: an entity type's CraftBukkit class before its first entity exists
                c = CraftEntities.generated(name);
            }
            if (c == null) {
                try {
                    c = findClass(name);
                } catch (ClassNotFoundException e) {
                    // not in this jar
                }
            }
            if (c == null && NmsMode.attached() && name.startsWith("org.bukkit.craftbukkit.block.")) {
                // CraftBukkit's names of block state and block data classes, which the layer
                // generates on first use: made now when a plugin names one first.
                c = VTileKinds.craftClass(name);
                if (c == null) {
                    c = VBlockData.craftClass(name);
                }
            }
            if (c == null && checkLibraries && libraries != null) {
                try {
                    c = libraries.loadClass(name);
                } catch (ClassNotFoundException e) {
                    // not in its libraries
                }
            }
            // Minecraft's names never come from another plugin: its stand-ins (markers, adapter
            // stubs) are for that plugin only.
            if (c == null && checkGlobal && !name.startsWith("net.minecraft.")) {
                for (VPluginClassLoader other : ALL) {
                    if (other == this) {
                        continue;
                    }
                    try {
                        // The libraries of a plugin it depends on, as in Bukkit (CustomCrafting
                        // uses the Jackson of scafall, its dependency).
                        c = other.loadClass(name, false, false, dependsOn(other));
                        break;
                    } catch (ClassNotFoundException e) {
                        // try the next plugin
                    }
                }
            }
            if (c == null && checkGlobal && !NmsMode.attached() && name.equals(MARKERS.get(description.getName()))) {
                c = marker(name);
            }
            if (c == null) {
                if (checkGlobal) {
                    missingServerClass(name);
                }
                throw new ClassNotFoundException(name);
            }
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    /**
     * Plugins that probe for Minecraft's server class only to tell a server that runs plugins
     * using Minecraft's internals from one that cannot (EssentialsX's "cleanroom" check): Soulshale
     * can (NMS mode starts for such plugins), so without NMS mode the probing plugin, and only it,
     * finds an empty class of that name. With NMS mode the real class comes first.
     */
    private static final java.util.Map<String, String> MARKERS =
            java.util.Map.of("Essentials", "net.minecraft.server.MinecraftServer");

    /** An empty public final class named {@code name}, defined in this loader. */
    private Class<?> marker(String name) {
        byte[] bytes = java.lang.classfile.ClassFile.of()
                .build(
                        java.lang.constant.ClassDesc.of(name),
                        cls -> cls.withFlags(
                                java.lang.reflect.AccessFlag.PUBLIC,
                                java.lang.reflect.AccessFlag.FINAL,
                                java.lang.reflect.AccessFlag.SUPER));
        return defineClass(name, bytes, 0, bytes.length);
    }

    /**
     * The names this plugin depends on, directly or through others (hard and soft), and those the
     * plugins on the way provide, as Paper's dependency tree reaches them.
     */
    private volatile java.util.Set<String> dependencies;

    private boolean dependsOn(VPluginClassLoader other) {
        java.util.Set<String> d = dependencies;
        if (d == null) {
            d = new java.util.HashSet<>();
            java.util.Set<String> reached = new java.util.HashSet<>();
            boolean complete = true;
            java.util.ArrayDeque<PluginDescriptionFile> todo = new java.util.ArrayDeque<>(List.of(description));
            while (!todo.isEmpty()) {
                PluginDescriptionFile next = todo.pop();
                d.addAll(next.getProvides());
                for (String n : concat(next.getDepend(), next.getSoftDepend())) {
                    if (reached.add(n)) {
                        d.add(n);
                        boolean found = false;
                        for (VPluginClassLoader l : ALL) {
                            if (l.description.getName().equals(n)) {
                                todo.push(l.description);
                                found = true;
                            }
                            found |= l.description.getProvides().contains(n);
                        }
                        complete &= found;
                    }
                }
            }
            if (complete) {
                // Kept once every dependency has its loader (one may load later, as NMS plugins do).
                dependencies = d;
            }
        }
        return d.contains(other.description.getName())
                || !java.util.Collections.disjoint(d, other.description.getProvides());
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new java.util.ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /**
     * Declared here, not only in {@link URLClassLoader}: agents that hook the closing of a
     * plugin's class loader (Iris defers it while its worlds save) instrument the loader's own
     * class, as on Paper; Java's own classes are off limits to them.
     */
    @Override
    public void close() throws java.io.IOException {
        super.close();
    }

    @Override
    public URL getResource(String name) {
        URL own = findResource(name);
        if (own == null) {
            own = super.getResource(name);
        }
        return own == null && name.equals("version.json") ? versionJson() : own;
    }

    /**
     * Mojang's {@code version.json}, which Paper's class path has from the server jar: plugins
     * read the game's data pack format from it (Nilla). Null when the server has no jar.
     */
    private static URL versionJson() {
        byte[] bytes = VanillaJar.versionJson();
        if (bytes == null) {
            return null;
        }
        try {
            return URL.of(java.net.URI.create("openbukkit:/version.json"), new java.net.URLStreamHandler() {
                @Override
                protected java.net.URLConnection openConnection(URL u) {
                    return new java.net.URLConnection(u) {
                        @Override
                        public void connect() {}

                        @Override
                        public java.io.InputStream getInputStream() {
                            return new java.io.ByteArrayInputStream(bytes);
                        }
                    };
                }
            });
        } catch (java.net.MalformedURLException e) {
            return null;
        }
    }

    @Override
    public java.util.Enumeration<URL> getResources(String name) throws java.io.IOException {
        if (libraries == null) {
            return super.getResources(name);
        }
        // With the libraries' resources, as for classes: services of a library (a JDBC driver's
        // META-INF/services/java.sql.Driver) are found through the plugin's loader (ChessCraft).
        java.util.Set<URL> all = new java.util.LinkedHashSet<>(java.util.Collections.list(super.getResources(name)));
        all.addAll(java.util.Collections.list(libraries.getResources(name)));
        return java.util.Collections.enumeration(all);
    }

    @Override
    public void init(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.init(Layer.server, description, dataFolder, file, this, description, logger);
    }

    @Override
    public JavaPlugin getPlugin() {
        return plugin;
    }

    @Override
    public PluginClassLoaderGroup getGroup() {
        return VClassLoaderStorage.global();
    }
}
