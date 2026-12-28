// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.net.URLClassLoader;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * A plugin's class loader is Paper's class with Paper's fields (#1961): spark maps classes to
 * plugins through {@code PluginClassLoader.plugin} and {@code PaperPluginClassLoader.loadedJavaPlugin}
 * (its static setup failed without the latter), ViaVersion reads {@code description}, Iris swaps
 * {@code jar}, WorldGuard calls {@code loadClass0}.
 */
final class SelfTestPluginLoaders {
    private SelfTestPluginLoaders() {}

    private static final String MAIN = "loadertest.Main";

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** Plugins find the JDBC drivers on their class path by their names and through DriverManager. */
    private static void databaseDrivers(ClassLoader plugin) throws Exception {
        for (String name : new String[] {"org.sqlite.JDBC", "com.mysql.cj.jdbc.Driver", "com.mysql.jdbc.Driver"}) {
            check(
                    Class.forName(name, true, plugin).getDeclaredConstructor().newInstance() instanceof java.sql.Driver,
                    "plugin loaders: a plugin loads the driver " + name);
        }
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:");
                var statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE homes (name TEXT, x REAL)");
            statement.executeUpdate("INSERT INTO homes VALUES ('base', 1.5)");
            try (var row = statement.executeQuery("SELECT name, x FROM homes")) {
                check(
                        row.next() && row.getString(1).equals("base") && row.getDouble(2) == 1.5,
                        "plugin loaders: SQLite stores and reads a row");
            }
        }
        String refused = "";
        try {
            // Nothing listens on port 1: the driver answers for the address and cannot connect.
            java.sql.DriverManager.getConnection("jdbc:mysql://127.0.0.1:1/test?connectTimeout=2000", "user", "")
                    .close();
        } catch (java.sql.SQLException e) {
            refused = e.getClass().getName();
        }
        check(
                refused.equals("com.mysql.cj.jdbc.exceptions.CommunicationsException"),
                "plugin loaders: the MySQL driver tries to connect");
    }

    static void run() throws Exception {
        SelfTestDownloads.run();
        SelfTestNotSupported.run();
        // the service classes a plugin needs, made as Layer.load makes them
        Impl.of(VBridge.class);
        Impl.of(VPluginLoader.class);
        File dir = java.nio.file.Files.createTempDirectory("plugin-loaders").toFile();
        File file = new File(dir, "LoaderTest.jar");
        writeJar(file);
        var description = new PluginDescriptionFile("LoaderTest", "1", MAIN);
        File data = new File(dir, "LoaderTest");

        Class<?> bukkitType = Class.forName("org.bukkit.plugin.java.PluginClassLoader");
        var bukkit = new org.bukkit.plugin.java.PluginClassLoader(
                Layer.class.getClassLoader(), description, data, file, null, new JarFile(file), null);
        try {
            JavaPlugin plugin = create(bukkit);
            check(
                    bukkitType.isInstance(bukkit)
                            && bukkit.getClass().getName().equals("org.bukkit.plugin.java.PluginClassLoader"),
                    "plugin loaders: a Bukkit plugin's loader is a PluginClassLoader");
            check(
                    read(bukkitType, "plugin", JavaPlugin.class, bukkit) == plugin && bukkit.getPlugin() == plugin,
                    "plugin loaders: PluginClassLoader.plugin is the plugin (spark, ParticleLib)");
            check(
                    read(bukkitType, "description", PluginDescriptionFile.class, bukkit) == description,
                    "plugin loaders: PluginClassLoader.description (ViaVersion)");
            check(
                    read(bukkitType, "jar", JarFile.class, bukkit) instanceof JarFile jar
                            && jar.getEntry(MAIN.replace('.', '/') + ".class") != null,
                    "plugin loaders: PluginClassLoader.jar is the plugin's jar (Iris)");
            var loadClass0 = bukkitType.getDeclaredMethod(
                    "loadClass0", String.class, boolean.class, boolean.class, boolean.class);
            loadClass0.setAccessible(true);
            check(
                    loadClass0.invoke(bukkit, MAIN, false, false, false) == plugin.getClass(),
                    "plugin loaders: PluginClassLoader.loadClass0 finds the plugin's classes (WorldGuard)");
            check(
                    SelfTest.refuses(() -> bukkit.initialize(plugin), IllegalArgumentException.class),
                    "plugin loaders: a plugin is initialized once");
            databaseDrivers(bukkit);
        } finally {
            ((VPluginClassLoader) bukkit).discard(new Exception(), false);
        }

        File added = new File(dir, "Added.jar");
        writeJar(added, "loadertest.Added");
        var both = new org.bukkit.plugin.java.PluginClassLoader(
                Layer.class.getClassLoader(),
                description,
                data,
                file,
                null,
                new JarFile(file),
                null,
                java.util.List.of(added.toPath()));
        try {
            check(
                    Class.forName("loadertest.Added", true, both).getClassLoader() == both,
                    "plugin loaders: a jar of addToPluginClasspath is searched by the plugin's own loader");
        } finally {
            ((VPluginClassLoader) both).discard(new Exception(), false);
        }

        var paper = new PaperPluginClassLoader(
                file,
                description,
                data,
                VPluginClassLoader.pluginLogger(description),
                Layer.class.getClassLoader(),
                new URLClassLoader(new java.net.URL[0], null),
                java.util.List.of());
        try {
            JavaPlugin plugin = create(paper);
            check(
                    !bukkitType.isInstance(paper)
                            && read(PaperPluginClassLoader.class, "loadedJavaPlugin", JavaPlugin.class, paper)
                                    == plugin,
                    "plugin loaders: PaperPluginClassLoader.loadedJavaPlugin is the plugin (spark)");
        } finally {
            ((VPluginClassLoader) paper).discard(new Exception(), true);
        }
        providedNames(dir);
        asOnPaper();
    }

    /** A plugin that depends on a name another one provides uses that one's libraries, as on Paper. */
    private static void providedNames(File dir) throws Exception {
        File library = new File(dir, "library.jar");
        writeJar(library, "loadertest.Library");
        File jar = new File(dir, "Empty.jar");
        writeJar(jar, "loadertest.Empty");
        var loaders = new java.util.ArrayList<VPluginClassLoader>();
        try (var libraries =
                new URLClassLoader(new java.net.URL[] {library.toURI().toURL()}, Layer.class.getClassLoader())) {
            for (String yml :
                    new String[] {"name: Bundle\nprovides: [Api]", "name: User\ndepend: [Api]", "name: Other"}) {
                loaders.add((VPluginClassLoader) (Object) new org.bukkit.plugin.java.PluginClassLoader(
                        Layer.class.getClassLoader(),
                        new PluginDescriptionFile(
                                new java.io.StringReader(yml + "\nversion: '1'\nmain: loadertest.Empty\n")),
                        dir,
                        jar,
                        loaders.isEmpty() ? libraries : null,
                        new JarFile(jar),
                        null));
            }
            boolean hidden = false;
            try {
                loaders.get(2).loadClass("loadertest.Library");
            } catch (ClassNotFoundException e) {
                hidden = true;
            }
            var known = VPluginClassLoader.class.getDeclaredField("dependencies");
            known.setAccessible(true);
            check(
                    loaders.get(1).loadClass("loadertest.Library").getClassLoader() == libraries
                            && known.get(loaders.get(1)) != null
                            && hidden,
                    "plugin loaders: the libraries of a plugin that provides a dependency");
        } finally {
            for (VPluginClassLoader loader : loaders) {
                loader.discard(new Exception(), false);
            }
        }
    }

    /** A plugin that notes the context class loader its {@code onLoad} runs with. */
    static final class Loading extends JavaPlugin {
        ClassLoader context;
        int disables;

        @SuppressWarnings("deprecation")
        Loading(PluginDescriptionFile description) {
            super(
                    new org.bukkit.plugin.java.JavaPluginLoader(Layer.server),
                    description,
                    new File("loading"),
                    new File("loading.jar"));
        }

        @Override
        public void onLoad() {
            context = Thread.currentThread().getContextClassLoader();
        }

        @Override
        public void onDisable() {
            disables++;
        }
    }

    /** What plugins of the start test (#2356) rely on while they load and enable. */
    @SuppressWarnings("deprecation")
    private static void asOnPaper() throws Exception {
        var description = new PluginDescriptionFile(
                new java.io.StringReader("name: Loading\nversion: '1'\nmain: " + Loading.class.getName() + "\n"));
        Loading plugin = new Loading(description);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        ClassLoader server = new URLClassLoader(new java.net.URL[0], null);
        try {
            thread.setContextClassLoader(server);
            try {
                new Layer()
                        .onLoad(new Layer.Created(
                                new Layer.Candidate(new File("loading.jar"), description, false), plugin, null));
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
        } finally {
            thread.setContextClassLoader(before);
        }
        check(
                plugin.context == server,
                "plugin loaders: onLoad runs with the server's context class loader (LiteEco's Flyway)");

        var loader = (org.bukkit.plugin.PluginLoader)
                Impl.of(VPluginLoader.class).getDeclaredConstructor().newInstance();
        Layer.server.pluginManager.instances.loadPlugin(plugin);
        try {
            quietly(() -> loader.enablePlugin(plugin));
            boolean enabled = plugin.isEnabled();
            quietly(() -> loader.disablePlugin(plugin));
            check(
                    enabled && !plugin.isEnabled() && plugin.disables == 1 && loader.getPluginFileFilters().length == 0,
                    "plugin loaders: PluginLoader enables and disables a plugin (QualityArmory)");
        } finally {
            Layer.server.pluginManager.instances.forget(plugin);
        }

        check(
                org.bukkit.Bukkit.getName().matches("[A-Za-z0-9._-]{1,32}")
                        && org.bukkit.Bukkit.getName()
                                .toLowerCase(java.util.Locale.ROOT)
                                .contains("paper"),
                "the server's name fits into an address (JustTPA), VoxelBench's report and Iris's check");

        var commands = io.papermc.paper.command.brigadier.PaperCommands.INSTANCE;
        Field context = commands.getClass().getDeclaredField("buildContext");
        context.setAccessible(true);
        check(context.get(commands) == null, "PaperCommands.buildContext (MonkeyLib538) is null without NMS mode");
    }

    /** Runs a call of the plugin manager; without a server, up to telling the host its plugin list. */
    private static void quietly(Runnable call) {
        try {
            call.run();
        } catch (UnsupportedOperationException e) {
            // no host to tell: the plugin's own state is already set
        }
    }

    private static JavaPlugin create(VPluginClassLoader loader) throws Exception {
        return Class.forName(MAIN, true, loader)
                .asSubclass(JavaPlugin.class)
                .getDeclaredConstructor()
                .newInstance();
    }

    /** A declared field as plugins read it: by name, with its type checked. */
    private static Object read(Class<?> owner, String name, Class<?> type, Object loader) throws Exception {
        Field f = owner.getDeclaredField(name);
        check(
                f.getType() == type,
                "plugin loaders: " + owner.getSimpleName() + "." + name + " is a " + type.getSimpleName());
        f.setAccessible(true);
        return f.get(loader);
    }

    private static void writeJar(File file) throws Exception {
        writeJar(file, MAIN);
    }

    /** A jar with only the class {@code name}: an empty JavaPlugin subclass. */
    private static void writeJar(File file, String name) throws Exception {
        ClassDesc javaPlugin = ClassDesc.of(JavaPlugin.class.getName());
        byte[] main = ClassFile.of()
                .build(
                        ClassDesc.of(name),
                        cls -> cls.withFlags(AccessFlag.PUBLIC, AccessFlag.SUPER)
                                .withSuperclass(javaPlugin)
                                .withMethodBody(
                                        ConstantDescs.INIT_NAME,
                                        MethodTypeDesc.of(ConstantDescs.CD_void),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .invokespecial(
                                                        javaPlugin,
                                                        ConstantDescs.INIT_NAME,
                                                        MethodTypeDesc.of(ConstantDescs.CD_void))
                                                .return_()));
        try (var out = new JarOutputStream(new java.io.FileOutputStream(file))) {
            out.putNextEntry(new JarEntry(name.replace('.', '/') + ".class"));
            out.write(main);
            out.closeEntry();
        }
    }
}
