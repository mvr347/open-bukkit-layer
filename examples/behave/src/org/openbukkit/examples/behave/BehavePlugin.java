// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Measurement plugin of the behaviour comparison (scripts/behave-test.sh): the same on Paper and on
 * Soulshale, it records every event ({@link Recorder}), calls the API by reflection ({@link Fuzz})
 * and reports the state of a test area ({@link Fixture}). Driven by the console command
 * {@code ssbehave <id> <command> [args]}; each answer is one JSON line {@code {"id", "result"}} in
 * {@code out.jsonl} of the data folder. Commands: {@code begin}, {@code end} (the events since
 * begin), {@code reset}, {@code state}, {@code eid <entity>}, {@code policy <event> <action>|clear},
 * {@code call <target> <method> [args]}, {@code seq <call>; <call>...} (in one tick), {@code api [target]}, {@code fuzz <seed> <n> [segment]},
 * {@code fuzzasync <seed> <n>}, {@code coverage}, {@code genworld <kind> <seed> <radius>} ({@link GenWorlds}). Players can run {@code /bcmd [args]}.
 */
public final class BehavePlugin extends JavaPlugin {
    static BehavePlugin INSTANCE;
    Recorder recorder;
    Fixture fixture;
    Fuzz fuzz;

    @Override
    public void onEnable() {
        INSTANCE = this;
        recorder = new Recorder(this);
        recorder.registerAll();
        fixture = new Fixture(this);
        fuzz = new Fuzz(this, fixture);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("bcmd")) {
            sender.sendMessage(Component.text("bcmd " + String.join(" ", args)));
            return args.length == 0 || !args[0].equals("usage");
        }
        if (!(sender instanceof ConsoleCommandSender) || args.length < 2) {
            return false;
        }
        String id = args[0];
        String[] rest = Arrays.copyOfRange(args, 2, args.length);
        if (args[1].equals("fuzzasync")) {
            fuzz.randomAsync(Long.parseLong(rest[0]), Integer.parseInt(rest[1]), r -> answer(id, r));
            return true;
        }
        Object result;
        try {
            result = run(args[1], rest);
        } catch (RuntimeException e) {
            result = Map.of("error", String.valueOf(e));
        }
        answer(id, result);
        return true;
    }

    private Object run(String cmd, String[] a) {
        return switch (cmd) {
            case "begin" -> {
                recorder.take();
                fuzz.takeInside();
                yield "ok";
            }
            case "end" -> {
                Map<String, Object> out = recorder.take();
                out.put("inside", fuzz.takeInside());
                yield out;
            }
            case "reset" -> {
                recorder.policy.clear();
                fixture.reset();
                yield "ok";
            }
            case "state" -> fixture.state();
            case "eid" -> {
                Entity e = a[0].startsWith("pt") ? Bukkit.getPlayerExact(a[0]) : fixture.entity(a[0]);
                yield e == null ? -1 : e.getEntityId();
            }
            case "policy" -> {
                if (a[0].equals("clear")) {
                    recorder.policy.clear();
                } else {
                    recorder.policy.put(a[0], a[1]);
                }
                yield "ok";
            }
            case "call" -> call(a);
            case "seq" -> {
                // Several calls in the same tick, separated by ";".
                List<Object> out = new ArrayList<>();
                for (String part : String.join(" ", a).split(";")) {
                    out.add(call(part.trim().split(" ")));
                }
                yield out;
            }
            case "api" -> fuzz.battery(a.length > 0 ? a[0] : "");
            case "fuzz" ->
                fuzz.random(Long.parseLong(a[0]), Integer.parseInt(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 25);
            case "coverage" -> coverage();
            case "genworld" -> GenWorlds.run(a);
            default -> Map.of("error", "unknown command " + cmd);
        };
    }

    /** {@code call <target> <method> [args]}: one call with arguments parsed from the words. */
    Object call(String[] a) {
        Object target = fixture.target(a[0]);
        Class<?> api = fixture.apiOf(a[0]);
        if (api == null) {
            return Map.of("error", "unknown target " + a[0]);
        }
        String[] words = Arrays.copyOfRange(a, 2, a.length);
        List<Method> candidates = new ArrayList<>(Arrays.asList(api.getMethods()));
        candidates.sort(java.util.Comparator.comparing(Fuzz::sig));
        for (Method m : candidates) {
            if (!m.getName().equals(a[1]) || m.getParameterCount() != words.length) {
                continue;
            }
            Object[] args = new Object[words.length];
            boolean ok = true;
            for (int i = 0; i < words.length && ok; i++) {
                args[i] = parse(m.getGenericParameterTypes()[i], m.getParameterTypes()[i], words[i]);
                ok = args[i] != NO || words[i].equals("null");
                if (words[i].equals("null")) {
                    args[i] = null;
                }
            }
            if (ok) {
                return fuzz.call(a[0], target, m, args);
            }
        }
        return Map.of("error", "no method " + a[1] + " with " + words.length + " arguments");
    }

    private static final Object NO = new Object();

    private Object parse(Type generic, Class<?> c, String w) {
        try {
            if (w.startsWith("@")) {
                Object t = fixture.target(w.substring(1));
                return t != null && c.isInstance(t) ? t : NO;
            }
            if (w.startsWith("#")) {
                return fuzz.pool(generic).get(Integer.parseInt(w.substring(1))).get();
            }
            if (c == int.class || c == Integer.class) {
                return Integer.parseInt(w);
            } else if (c == long.class || c == Long.class) {
                return Long.parseLong(w);
            } else if (c == double.class || c == Double.class) {
                return Double.parseDouble(w);
            } else if (c == float.class || c == Float.class) {
                return Float.parseFloat(w);
            } else if (c == boolean.class || c == Boolean.class) {
                return w.equals("true") || w.equals("false") ? Boolean.parseBoolean(w) : NO;
            } else if (c == String.class) {
                return w.replace('_', ' ');
            } else if (Component.class.isAssignableFrom(c)) {
                return Component.text(w.replace('_', ' '));
            } else if (c == Material.class) {
                Material m = Material.matchMaterial(w);
                return m == null ? NO : m;
            } else if (c == ItemStack.class) {
                String[] p = w.split("x");
                Material m = Material.matchMaterial(p[0]);
                return m == null ? NO : new ItemStack(m, p.length > 1 ? Integer.parseInt(p[1]) : 1);
            } else if (c == Location.class) {
                String[] p = w.split(",");
                return new Location(
                        p.length > 3 ? Bukkit.getWorld(p[3]) : fixture.world(),
                        Double.parseDouble(p[0]),
                        Double.parseDouble(p[1]),
                        Double.parseDouble(p[2]));
            } else if (c == NamespacedKey.class) {
                NamespacedKey k = NamespacedKey.fromString(w);
                return k == null ? NO : k;
            } else if (c.isEnum()) {
                for (Object k : c.getEnumConstants()) {
                    if (((Enum<?>) k).name().equals(w)) {
                        return k;
                    }
                }
                return NO;
            }
        } catch (RuntimeException e) {
            return NO;
        }
        return NO;
    }

    private Map<String, Object> coverage() {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> all = new TreeSet<>();
        Set<String> callable = new TreeSet<>();
        for (String name : fixture.targetNames()) {
            Class<?> api = fixture.apiOf(name);
            all.addAll(Fuzz.allOf(api));
            for (Method m : fuzz.methodsOf(api)) {
                callable.add(m.getDeclaringClass().getSimpleName() + "." + Fuzz.sig(m));
            }
        }
        Set<String> covered = new TreeSet<>(fuzz.covered);
        out.put("targets", fixture.targetNames().size());
        out.put("methods", all.size());
        out.put("callable", callable.size());
        out.put("covered", covered.size());
        out.put("events_registered", recorder.registered.size());
        out.put("events_seen", new TreeSet<>(recorder.seen));
        List<String> uncovered = new ArrayList<>(all);
        uncovered.removeAll(covered);
        out.put("uncovered", uncovered);
        return out;
    }

    private synchronized void answer(String id, Object result) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", id);
        line.put("result", result);
        try {
            Path dir = getDataFolder().toPath();
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("out.jsonl"),
                    json(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            getLogger().severe("cannot write out.jsonl: " + e);
        }
    }

    static String json(Object v) {
        StringBuilder s = new StringBuilder();
        json(v, s);
        return s.toString();
    }

    private static void json(Object v, StringBuilder s) {
        if (v == null) {
            s.append("null");
        } else if (v instanceof Boolean
                || v instanceof Integer
                || v instanceof Long
                || v instanceof Short
                || v instanceof Byte) {
            s.append(v);
        } else if (v instanceof Number n) {
            double d = n.doubleValue();
            s.append(Double.isFinite(d) ? String.valueOf(d) : "\"" + d + "\"");
        } else if (v instanceof Map<?, ?> m) {
            s.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                s.append(first ? "" : ",");
                first = false;
                string(String.valueOf(e.getKey()), s);
                s.append(':');
                json(e.getValue(), s);
            }
            s.append('}');
        } else if (v instanceof Collection<?> c) {
            s.append('[');
            boolean first = true;
            for (Object o : c) {
                s.append(first ? "" : ",");
                first = false;
                json(o, s);
            }
            s.append(']');
        } else {
            string(String.valueOf(v), s);
        }
    }

    private static void string(String v, StringBuilder s) {
        s.append('"');
        for (char ch : v.toCharArray()) {
            switch (ch) {
                case '"' -> s.append("\\\"");
                case '\\' -> s.append("\\\\");
                case '\n' -> s.append("\\n");
                case '\r' -> s.append("\\r");
                case '\t' -> s.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        s.append(String.format("\\u%04x", (int) ch));
                    } else {
                        s.append(ch);
                    }
                }
            }
        }
        s.append('"');
    }
}
