// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Calls the API by reflection: every public method of the API interfaces of the test objects
 * ({@link Fixture}), with arguments from fixed pools per parameter type that hold ordinary values
 * and edge cases (null, empty, negative, NaN, huge, unloaded places, offline players). The same
 * seed picks the same calls with the same arguments on every server, so every difference is
 * reproducible. Methods that would stop the server, kick the bots or change files are left out.
 */
final class Fuzz {
    /** Names never called: they end the run, disconnect the bots or touch files and other servers. */
    private static final Set<String> DENY = Set.of(
            "kick",
            "kickPlayer",
            "ban",
            "banPlayer",
            "banIp",
            "banPlayerFull",
            "banPlayerIP",
            "shutdown",
            "restart",
            "reload",
            "reloadData",
            "reloadPermissions",
            "reloadCommandAliases",
            "savePlayers",
            "unloadWorld",
            "createWorld",
            "setWhitelist",
            "setWhitelistEnforced",
            "setWhitelisted",
            "setIdleTimeout",
            "clearRecipes",
            "resetRecipes",
            "removeRecipe",
            "disablePlugin",
            "disablePlugins",
            "enablePlugin",
            "loadPlugin",
            "loadPlugins",
            "clearPlugins",
            "transfer",
            "setResourcePack",
            "addResourcePack",
            "sendResourcePacks",
            "removeResourcePacks",
            "clearResourcePacks",
            "setTexturePack",
            "createExplosion",
            "locateNearestStructure",
            "locateNearestBiome",
            "locateNearestRaid",
            "createExplorerMap",
            "regenerateChunk",
            "save",
            "loadData",
            "saveData",
            "setPlayerProfile",
            "setDefaultGameMode",
            "sleep",
            "setViewDistance",
            "setSendViewDistance",
            "setSimulationDistance",
            "setHardcore");

    private final BehavePlugin plugin;
    private final Fixture fx;
    private final Map<Class<?>, List<Method>> methods = new ConcurrentHashMap<>();
    final Set<String> covered = ConcurrentHashMap.newKeySet();
    /** The API declarations (owner.name+descriptor, as scripts/ApiCoverage.java names them) invoked. */
    static final Set<String> KEYS = ConcurrentHashMap.newKeySet();

    private final List<Map<String, Object>> inside = new ArrayList<>();

    Fuzz(BehavePlugin plugin, Fixture fx) {
        this.plugin = plugin;
        this.fx = fx;
    }

    // ------------------------------------------------------------------ methods

    /** The callable API methods of a type, sorted by signature (the same order on every server). */
    List<Method> methodsOf(Class<?> api) {
        return methods.computeIfAbsent(api, k -> {
            List<Method> out = new ArrayList<>();
            Set<String> sigs = new TreeSet<>();
            for (Method m : k.getMethods()) {
                if (Modifier.isStatic(m.getModifiers())
                        || m.isBridge()
                        || m.isSynthetic()
                        || !Norm.isApi(m.getDeclaringClass())
                        || DENY.contains(m.getName())
                        || m.getDeclaringClass() == Object.class
                        || legacy(m)) {
                    continue;
                }
                boolean ok = true;
                for (Type t : m.getGenericParameterTypes()) {
                    ok &= generatable(t);
                }
                if (ok && sigs.add(sig(m))) {
                    out.add(m);
                }
            }
            out.sort(Comparator.comparing(Fuzz::sig));
            return out;
        });
    }

    /** All public API methods of a type (the coverage base). */
    static Set<String> allOf(Class<?> api) {
        Set<String> out = new TreeSet<>();
        for (Method m : api.getMethods()) {
            if (!Modifier.isStatic(m.getModifiers())
                    && !m.isBridge()
                    && !m.isSynthetic()
                    && Norm.isApi(m.getDeclaringClass())) {
                out.add(m.getDeclaringClass().getSimpleName() + "." + sig(m));
            }
        }
        return out;
    }

    /**
     * Legacy material calls (a Material with a data byte, MaterialData, the deprecated data bytes
     * of blocks such as Block.getData): Paper converts them with its legacy tables, whose first use
     * takes longer than its watchdog allows.
     */
    static boolean legacy(Method m) {
        List<Class<?>> p = List.of(m.getParameterTypes());
        return p.contains(org.bukkit.material.MaterialData.class)
                || m.getReturnType() == org.bukkit.material.MaterialData.class
                || p.contains(org.bukkit.Material.class) && p.contains(byte.class)
                || (m.getReturnType() == byte.class || p.contains(byte.class))
                        && m.isAnnotationPresent(Deprecated.class);
    }

    /** Notes the API declaration of a method about to be invoked (the coverage of the run). */
    static void touched(Method m) {
        Class<?> owner = apiDeclaring(m.getDeclaringClass(), m);
        if (owner != null) {
            KEYS.add(owner.getName().replace('.', '/') + "." + m.getName()
                    + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                            .toMethodDescriptorString());
        }
    }

    /** The API type that declares the method (the implementation's own class is not the API's). */
    private static Class<?> apiDeclaring(Class<?> c, Method m) {
        if (c == null) {
            return null;
        }
        if (Norm.isApi(c)) {
            try {
                Method d = c.getDeclaredMethod(m.getName(), m.getParameterTypes());
                if (d.getReturnType() == m.getReturnType()) {
                    return c;
                }
            } catch (NoSuchMethodException e) {
                // declared further up
            }
        }
        Class<?> found = apiDeclaring(c.getSuperclass(), m);
        for (Class<?> i : c.getInterfaces()) {
            if (found == null) {
                found = apiDeclaring(i, m);
            }
        }
        return found;
    }

    static String sig(Method m) {
        StringBuilder s = new StringBuilder(m.getName()).append('(');
        Class<?>[] p = m.getParameterTypes();
        for (int i = 0; i < p.length; i++) {
            s.append(i == 0 ? "" : ",").append(p[i].getSimpleName());
        }
        return s.append(')').toString();
    }

    static boolean isQuery(Method m) {
        return m.getName().matches("(get|is|has|can|count|contains)[A-Z].*")
                || m.getParameterCount() == 0
                        && m.getReturnType() != void.class
                        && !m.getName()
                                .matches(
                                        "(set|add|remove|clear|reset|create|spawn|drop|launch|open|close|play|send|show|hide|eject|leave|update|give|swing|damage|heal|teleport|load|unload|strike|generate|refresh|apply|attack|break|fire|ignite|explode|stop|start|chat|perform|wake|sleep|enter|exit|toggle|lock|unlock|copy|clone).*");
    }

    // ------------------------------------------------------------------ calls

    /** One call: its signature, the arguments and the result or the exception, normalized. */
    Map<String, Object> call(String targetName, Object target, Method m, Object[] args) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("call", targetName + "." + sig(m));
        List<Object> shown = new ArrayList<>();
        for (Object a : args) {
            shown.add(Norm.of(a, 2));
        }
        rec.put("args", shown);
        covered.add(m.getDeclaringClass().getSimpleName() + "." + sig(m));
        if (target == null) {
            rec.put("r", "!no-target");
            return rec;
        }
        // Replacing or clearing the server's permission system would break every later scenario
        // (Paper recurses until StackOverflowError once the plugin manager is its own permission
        // manager); skipped instead of denied so the seeded calls stay the same.
        if (target instanceof Player && m.getName().equals("remove")
                || m.getName().equals("overridePermissionManager")
                || m.getName().equals("clearPermissions")) {
            rec.put("r", "!skipped");
            return rec;
        }
        touched(m);
        try {
            Object r = m.invoke(target, args);
            if (r instanceof CompletableFuture<?> f) {
                r = f.isDone() && !f.isCompletedExceptionally() ? f.getNow(null) : "future";
            }
            if (r instanceof String[] names && m.getName().equals("getGameRules")) {
                // Paper answers in a hash order that changes from run to run
                r = new java.util.TreeSet<>(java.util.Arrays.asList(names));
            }
            rec.put("r", Norm.of(r, 1));
        } catch (InvocationTargetException e) {
            rec.put("r", "!" + e.getCause().getClass().getSimpleName());
            why(rec, e.getCause());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            rec.put("r", "!" + e.getClass().getSimpleName());
            why(rec, e);
        }
        return rec;
    }

    /** The message of an IllegalStateException, shown in the report (not compared). */
    private static void why(Map<String, Object> rec, Throwable e) {
        if (e instanceof IllegalStateException && e.getMessage() != null) {
            rec.put("why", e.getMessage().length() > 200 ? e.getMessage().substring(0, 200) : e.getMessage());
        }
    }

    Object[] args(Method m, Random r) {
        Type[] types = m.getGenericParameterTypes();
        Object[] out = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            List<Supplier<Object>> pool = pool(types[i]);
            if (m.isVarArgs() && i == types.length - 1) {
                out[i] = java.lang.reflect.Array.newInstance(m.getParameterTypes()[i].getComponentType(), 0);
            } else {
                out[i] = r == null
                        ? pool.get(0).get()
                        : pool.get(r.nextInt(pool.size())).get();
            }
        }
        return out;
    }

    /**
     * The deterministic battery: every query of every test object with the first value of each
     * pool, then every mutation followed by the queries of the same object (its state after it),
     * with a reset of the test area per object.
     */
    List<Object> battery(String only) {
        List<Object> out = new ArrayList<>();
        for (String name : fx.targetNames()) {
            if (!only.isEmpty() && !only.equals(name)) {
                continue;
            }
            fx.reset();
            Class<?> api = fx.apiOf(name);
            List<Method> ms = methodsOf(api);
            List<Method> queries = ms.stream().filter(Fuzz::isQuery).toList();
            for (Method m : queries) {
                out.add(call(name, fx.target(name), m, args(m, null)));
            }
            plugin.recorder.takeNames();
            for (Method m : ms) {
                if (isQuery(m)) {
                    continue;
                }
                Map<String, Object> rec = call(name, fx.target(name), m, args(m, null));
                List<String> fired = plugin.recorder.takeNames();
                if (!fired.isEmpty()) {
                    rec.put("ev", fired);
                }
                out.add(rec);
                for (Method q : queries) {
                    String n = q.getName().replaceFirst("^(get|is|has)", "");
                    if (q.getParameterCount() == 0
                            && !n.isEmpty()
                            && m.getName().endsWith(n)) {
                        Map<String, Object> after = call(name, fx.target(name), q, new Object[0]);
                        after.put("after", sig(m));
                        out.add(after);
                    }
                }
            }
        }
        fx.reset();
        return out;
    }

    /** {@code n} seeded random calls on the main thread, the test area reset every {@code segment} calls. */
    List<Object> random(long seed, int n, int segment) {
        Random r = new Random(seed);
        List<Object> out = new ArrayList<>();
        List<String> names = fx.targetNames();
        fx.reset();
        for (int i = 0; i < n; i++) {
            if (i > 0 && i % segment == 0) {
                fx.reset();
            }
            String name = names.get(r.nextInt(names.size()));
            List<Method> ms = methodsOf(fx.apiOf(name));
            if (ms.isEmpty()) {
                continue;
            }
            Method m = ms.get(r.nextInt(ms.size()));
            Map<String, Object> rec = call(name, fx.target(name), m, args(m, r));
            rec.put("i", i);
            List<String> fired = plugin.recorder.takeNames();
            if (!fired.isEmpty()) {
                rec.put("ev", fired);
            }
            out.add(rec);
        }
        fx.reset();
        return out;
    }

    /**
     * {@code n} seeded random calls on the main thread without a reset before, between or after
     * them: one link of a seeded story (scripts/behave_scenarios.py), whose later steps meet what
     * the calls left behind.
     */
    List<Object> chain(long seed, int n) {
        Random r = new Random(seed);
        List<Object> out = new ArrayList<>();
        List<String> names = fx.targetNames();
        for (int i = 0; i < n; i++) {
            String name = names.get(r.nextInt(names.size()));
            List<Method> ms = methodsOf(fx.apiOf(name));
            if (ms.isEmpty()) {
                continue;
            }
            Method m = ms.get(r.nextInt(ms.size()));
            int before = plugin.recorder.count();
            Map<String, Object> rec = call(name, fx.target(name), m, args(m, r));
            List<String> fired = plugin.recorder.namesFrom(before);
            if (!fired.isEmpty()) {
                rec.put("ev", fired);
            }
            out.add(rec);
        }
        return out;
    }

    /**
     * {@code n} seeded random calls from a thread that is not the main thread, one by one, each
     * given 3 seconds: what the API does when plugins call it asynchronously. The answer is
     * written when all calls ended.
     */
    void randomAsync(long seed, int n, java.util.function.Consumer<Object> done) {
        Random r = new Random(seed);
        List<String> names = fx.targetNames();
        List<Object[]> plan = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String name = names.get(r.nextInt(names.size()));
            List<Method> ms = methodsOf(fx.apiOf(name));
            if (ms.isEmpty()) {
                continue;
            }
            Method m = ms.get(r.nextInt(ms.size()));
            // Only queries: an asynchronous mutation would race with the main thread's next steps.
            if (!isQuery(m)) {
                continue;
            }
            plan.add(new Object[] {name, fx.target(name), m, args(m, r)});
        }
        Thread t = new Thread(
                () -> {
                    List<Object> out = new ArrayList<>();
                    for (Object[] p : plan) {
                        CompletableFuture<Map<String, Object>> f = CompletableFuture.supplyAsync(
                                () -> call((String) p[0], p[1], (Method) p[2], (Object[]) p[3]));
                        try {
                            out.add(f.get(3, TimeUnit.SECONDS));
                        } catch (TimeoutException e) {
                            out.add(Map.of("call", p[0] + "." + sig((Method) p[2]), "r", "!timeout"));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (java.util.concurrent.ExecutionException e) {
                            out.add(Map.of(
                                    "call",
                                    p[0] + "." + sig((Method) p[2]),
                                    "r",
                                    "!" + e.getCause().getClass().getSimpleName()));
                        }
                    }
                    done.accept(out);
                },
                "behave-async");
        t.setDaemon(true);
        t.start();
    }

    /** Seeded random calls from inside an event handler (policy {@code fuzz:<seed>:<n>}). */
    void runInside(Event e, long seed, int n) {
        Random r = new Random(seed);
        List<String> names = fx.targetNames();
        for (int i = 0; i < n; i++) {
            String name = names.get(r.nextInt(names.size()));
            List<Method> ms = methodsOf(fx.apiOf(name));
            if (ms.isEmpty()) {
                continue;
            }
            Method m = ms.get(r.nextInt(ms.size()));
            Map<String, Object> rec = call(name, fx.target(name), m, args(m, r));
            rec.put("in", Norm.eventName(e.getClass()));
            synchronized (inside) {
                inside.add(rec);
            }
        }
    }

    /** One call from inside an event handler (policy {@code call:<target>:<method>[:<arg>...]}). */
    void callInside(Event e, Object rec) {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("in", Norm.eventName(e.getClass()));
        in.put("call", rec);
        synchronized (inside) {
            inside.add(in);
        }
    }

    List<Object> takeInside() {
        synchronized (inside) {
            List<Object> out = new ArrayList<>(inside);
            inside.clear();
            return out;
        }
    }

    /**
     * Calls the one-argument setter {@code name} of an event with the pool value {@code key} (its
     * index) or the location {@code key} ({@code x,y,z[,world]}).
     */
    static void callSetter(Object target, String name, String key) {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == 1) {
                touched(m);
                try {
                    Type type = m.getGenericParameterTypes()[0];
                    m.invoke(
                            target,
                            key.contains(",")
                                    ? BehavePlugin.INSTANCE.parse(type, m.getParameterTypes()[0], key)
                                    : BehavePlugin.INSTANCE
                                            .fuzz
                                            .pool(type)
                                            .get(key.isEmpty() ? 0 : Integer.parseInt(key))
                                            .get());
                } catch (ReflectiveOperationException | RuntimeException e) {
                    BehavePlugin.INSTANCE.getLogger().fine("setter " + name + ": " + e);
                }
                return;
            }
        }
    }

    // ------------------------------------------------------------------ argument pools

    private final Map<Type, List<Supplier<Object>>> pools = new HashMap<>();

    boolean generatable(Type t) {
        return !pool(t).isEmpty();
    }

    /** A pool entry (a non-generic type, so pools can be written as varargs). */
    private interface S extends Supplier<Object> {}

    private static List<Supplier<Object>> of(S... s) {
        return new ArrayList<>(Arrays.asList(s));
    }

    private static List<Supplier<Object>> values(Object... v) {
        List<Supplier<Object>> out = new ArrayList<>();
        for (Object o : v) {
            out.add(() -> o);
        }
        return out;
    }

    synchronized List<Supplier<Object>> pool(Type t) {
        List<Supplier<Object>> p = pools.get(t);
        if (p == null) {
            p = makePool(t);
            pools.put(t, p);
        }
        return p;
    }

    private List<Supplier<Object>> makePool(Type t) {
        if (t instanceof TypeVariable<?>) {
            return values(true, 1, null, "behave");
        }
        if (t instanceof WildcardType w) {
            return pool(w.getUpperBounds()[0]);
        }
        if (t instanceof ParameterizedType pt) {
            return parameterizedPool(pt);
        }
        if (!(t instanceof Class<?> c)) {
            return List.of();
        }
        return classPool(c);
    }

    /** Values of a parameterized type: classes, collections and maps. */
    private List<Supplier<Object>> parameterizedPool(ParameterizedType pt) {
        Class<?> raw = (Class<?>) pt.getRawType();
        if (raw == Class.class) {
            Type bound = pt.getActualTypeArguments()[0];
            Class<?> b = bound instanceof WildcardType w && w.getUpperBounds()[0] instanceof Class<?> c
                    ? c
                    : bound instanceof Class<?> c ? c : Object.class;
            List<Supplier<Object>> out = new ArrayList<>();
            for (Class<?> c : List.of(
                    Pig.class,
                    Zombie.class,
                    ArmorStand.class,
                    Snowball.class,
                    Arrow.class,
                    Item.class,
                    Minecart.class,
                    Player.class,
                    Entity.class)) {
                if (b.isAssignableFrom(c)) {
                    out.add(() -> c);
                }
            }
            if (!out.isEmpty()) {
                out.add(() -> null);
            }
            return out;
        }
        if (Collection.class.isAssignableFrom(raw) && pt.getActualTypeArguments().length == 1) {
            List<Supplier<Object>> inner = pool(pt.getActualTypeArguments()[0]);
            if (inner.isEmpty()) {
                return List.of();
            }
            boolean set = Set.class.isAssignableFrom(raw);
            return of(
                    () -> set ? new java.util.HashSet<>() : new ArrayList<>(),
                    () -> {
                        Object v = inner.get(0).get();
                        return set ? new java.util.HashSet<>(Arrays.asList(v)) : new ArrayList<>(Arrays.asList(v));
                    },
                    () -> null);
        }
        if (Map.class.isAssignableFrom(raw)) {
            return of(HashMap::new, () -> null);
        }
        return pool(raw);
    }

    /** Values of a class: boxed and plain values, text, places, items, then {@link #apiPool}. */
    private List<Supplier<Object>> classPool(Class<?> c) {
        if (c == boolean.class || c == Boolean.class) {
            return values(true, false);
        }
        if (c == int.class || c == Integer.class) {
            return values(1, 0, -1, 20, 64, 1000, Integer.MAX_VALUE, Integer.MIN_VALUE);
        }
        if (c == long.class || c == Long.class) {
            return values(1L, 0L, -1L, 100L, Long.MAX_VALUE);
        }
        if (c == double.class || c == Double.class) {
            return values(1.0, 0.0, -1.0, 0.5, 100.0, Double.NaN, Double.POSITIVE_INFINITY, 1e9);
        }
        if (c == float.class || c == Float.class) {
            return values(1f, 0f, -1f, 0.5f, Float.NaN, Float.MAX_VALUE);
        }
        if (c == short.class || c == Short.class) {
            return values((short) 1, (short) 0, (short) -1);
        }
        if (c == byte.class || c == Byte.class) {
            return values((byte) 1, (byte) 0, (byte) -1);
        }
        if (c == char.class || c == Character.class) {
            return values('a', '&', '§');
        }
        if (c == String.class) {
            return values("behave", "", null, "§cred", "a b", "x".repeat(300), "minecraft:stone", "pt00001");
        }
        if (c == Object.class) {
            return values("behave", null, 1);
        }
        if (c == UUID.class) {
            return of(
                    () -> fx.a() == null ? null : fx.a().getUniqueId(),
                    () -> new UUID(0x1234_5678_9abcL, 0xfedc_ba98_7654L),
                    () -> null);
        }
        if (c == Duration.class) {
            return values(Duration.ofSeconds(1), Duration.ZERO, null);
        }
        if (c == Instant.class) {
            return values(Instant.ofEpochSecond(1_700_000_000L), null);
        }
        if (c == Date.class) {
            return of(() -> new Date(1_700_000_000_000L), () -> null);
        }
        if (Component.class.isAssignableFrom(c)) {
            return values(
                    Component.text("behave"),
                    Component.empty(),
                    null,
                    Component.text("red", NamedTextColor.RED),
                    Component.translatable("block.minecraft.stone"));
        }
        if (c == Key.class || c == NamespacedKey.class) {
            return values(
                    NamespacedKey.minecraft("stone"),
                    new NamespacedKey("behave", "key"),
                    null,
                    NamespacedKey.minecraft("nope"));
        }
        if (c == Location.class) {
            return of(
                    () -> fx.at(0.5, 1, 0.5),
                    () -> null,
                    () -> new Location(null, 0, 200, 0),
                    () -> fx.at(10000, -130, 10000),
                    () -> fx.at(0.5, -300, 0.5),
                    () -> fx.at(3.5, 1, 3.5));
        }
        if (c == Vector.class) {
            return of(
                    () -> new Vector(0, 1, 0),
                    Vector::new,
                    () -> new Vector(Double.NaN, 0, 0),
                    () -> new Vector(100, 100, 100),
                    () -> null);
        }
        if (c == Material.class) {
            return values(
                    Material.STONE,
                    Material.AIR,
                    Material.DIAMOND_SWORD,
                    Material.OAK_LOG,
                    Material.WATER,
                    Material.BEDROCK,
                    null,
                    Material.CHEST,
                    Material.TORCH,
                    Material.OAK_STAIRS);
        }
        if (c == ItemStack.class) {
            return of(
                    () -> new ItemStack(Material.STONE),
                    () -> new ItemStack(Material.AIR),
                    Fuzz::namedSword,
                    () -> null,
                    () -> new ItemStack(Material.STONE, 64),
                    () -> new ItemStack(Material.BREAD, 3));
        }
        if (c == ItemStack[].class) {
            return of(() -> new ItemStack[] {new ItemStack(Material.STONE)}, () -> new ItemStack[0], () -> null);
        }
        if (c == BlockData.class) {
            return of(
                    Material.STONE::createBlockData,
                    () -> Bukkit.createBlockData("minecraft:oak_stairs[facing=east]"),
                    () -> null,
                    Material.CHEST::createBlockData);
        }
        if (c == PotionEffect.class) {
            return of(() -> new PotionEffect(PotionEffectType.SPEED, 100, 1), () -> null);
        }
        if (c == MetadataValue.class) {
            return of(() -> new FixedMetadataValue(plugin, 1), () -> null);
        }
        if (c == Plugin.class) {
            return of(() -> plugin, () -> null);
        }
        if (c == World.class) {
            return of(fx::world, () -> null, fx::nether);
        }
        return apiPool(c);
    }

    /** Values of item metas, enums, arrays, constants and API interfaces. */
    private List<Supplier<Object>> apiPool(Class<?> c) {
        if (c == ItemMeta.class) {
            return of(() -> namedSword().getItemMeta(), () -> null);
        }
        if (c.isEnum()) {
            Object[] k = c.getEnumConstants();
            List<Supplier<Object>> out = new ArrayList<>();
            if (k.length > 0) {
                out.add(() -> k[0]);
                out.add(() -> k[k.length / 2]);
                out.add(() -> k[k.length - 1]);
            }
            out.add(() -> null);
            return out;
        }
        if (c.isArray()) {
            List<Supplier<Object>> inner = pool(c.getComponentType());
            if (inner.isEmpty()) {
                return List.of();
            }
            return of(
                    () -> java.lang.reflect.Array.newInstance(c.getComponentType(), 0),
                    () -> {
                        Object a = java.lang.reflect.Array.newInstance(c.getComponentType(), 1);
                        java.lang.reflect.Array.set(a, 0, inner.get(0).get());
                        return a;
                    },
                    () -> null);
        }
        List<Supplier<Object>> constants = constants(c);
        if (!constants.isEmpty()) {
            return constants;
        }
        if (c.isInterface() && Norm.isApi(c)) {
            // Test objects of this type (players, mobs, blocks, inventories ...) and null.
            List<Supplier<Object>> out = new ArrayList<>();
            for (String name : fx.targetNames()) {
                if (c.isAssignableFrom(fx.apiOf(name))) {
                    out.add(() -> fx.target(name));
                }
            }
            if (!out.isEmpty()) {
                out.add(() -> null);
            }
            return out;
        }
        return List.of();
    }

    /** Registry-like API types (Sound, Biome, Attribute ...): their first and middle constants and null. */
    private static List<Supplier<Object>> constants(Class<?> c) {
        if (!Norm.isApi(c)) {
            return List.of();
        }
        List<Field> fields = new ArrayList<>();
        for (Field f : c.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == c) {
                fields.add(f);
            }
        }
        if (fields.isEmpty()) {
            return List.of();
        }
        fields.sort(Comparator.comparing(Field::getName));
        List<Supplier<Object>> out = new ArrayList<>();
        for (Field f : List.of(fields.get(0), fields.get(fields.size() / 2))) {
            out.add(() -> {
                try {
                    return f.get(null);
                } catch (IllegalAccessException e) {
                    return null;
                }
            });
        }
        out.add(() -> null);
        return out;
    }

    static ItemStack namedSword() {
        ItemStack s = new ItemStack(Material.DIAMOND_SWORD);
        s.editMeta(m -> {
            m.displayName(Component.text("Blade"));
            m.addEnchant(Enchantment.SHARPNESS, 2, true);
        });
        return s;
    }
}
