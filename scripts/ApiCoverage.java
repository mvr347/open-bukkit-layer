// SPDX-License-Identifier: Apache-2.0
// Measures how much of the Paper API the layer implements, from the class files alone (nothing is
// loaded or run). Counted are the abstract methods of the API interfaces that the server provides
// to plugins (every interface reachable from Server, Bukkit, the events and the other API classes
// through return and field types, and their subinterfaces; interfaces that plugins implement and
// interfaces that the API implements itself are left out). A method is
//   implemented: a layer class that serves the interface has it and the method can return;
//   throws:      every such method always throws (a stub naming the method);
//   missing:     no layer class has it (the layer's generated classes throw for it);
//   mismatch:    a layer class has the name and parameters but another return type (counted as
//                missing: the JVM links calls by the full descriptor, so they never reach it).
// Two more kinds of rows count what the interface scan alone does not see:
//   classes:  the abstract methods (and the methods whose API body only throws) of the API classes
//             the server subclasses: registry entry types (Enchantment, PotionEffectType, GameRule...,
//             found through the type arguments of RegistryKey) and the Spigot inner classes;
//   delegates: the API's own concrete methods that end up calling a counted method (directly or
//             through other API methods, e.g. Material.isInteractable -> BlockType.isInteractable).
//             They are implemented when every counted method they reach is, else "indirect" (the
//             first unimplemented method they reach is in the via column).
// A layer class (or a layer interface with default methods) serves an interface when it implements
// (extends) it, and a family base (an abstract class
// whose generated subclasses take the subinterfaces of its interface at run time, e.g. every
// entity interface for VEntity) serves the family's subinterfaces too.
// Usage: java scripts/ApiCoverage.java <paper-api.jar> <layer classes dir> <out dir>
//            [<family base>=<interface>]... [--check]
// --check: fails when a method is a mismatch (the quick check).
// --calls <scan dir>: classifies the plugin calls of <scan dir>/api-refs.tsv (api-calls.tsv, api-gaps.tsv);
// --paper <server jar>: with them, a call that runs the same code as on Paper or code with the same
// issue as Paper's own is "paper", not a gap (class PaperSide);
// --reviewed <file>: findings checked against Paper by hand (scripts/api-calls-reviewed.txt) are "reviewed".
// Writes <out dir>/coverage.md (per package) and <out dir>/methods.tsv (every method with status).

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ApiCoverage {
    record Method(
            String name,
            String desc,
            int flags,
            boolean returns,
            String issue,
            String literal,
            String signature,
            List<String> calls) {
        String key() {
            return name + desc.substring(0, desc.indexOf(')') + 1);
        }
    }

    record Type(
            String name,
            int flags,
            String superName,
            List<String> interfaces,
            List<Method> methods,
            Set<String> referenced,
            boolean api) {
        boolean isInterface() {
            return (flags & ClassFile.ACC_INTERFACE) != 0;
        }

        boolean isPublic() {
            return (flags & ClassFile.ACC_PUBLIC) != 0;
        }
    }

    /** API interfaces that plugins implement (callbacks, plugin classes), never the server. */
    static final List<String> PLUGIN_SIDE = List.of(
            "org/bukkit/command/CommandExecutor",
            "org/bukkit/command/TabCompleter",
            "org/bukkit/command/TabExecutor",
            "org/bukkit/event/Listener",
            "org/bukkit/plugin/EventExecutor",
            "org/bukkit/plugin/Plugin",
            "org/bukkit/plugin/PluginLoader",
            "org/bukkit/configuration/serialization/ConfigurationSerializable",
            "org/bukkit/conversations/",
            "org/bukkit/metadata/MetadataValue",
            "org/bukkit/plugin/messaging/PluginMessageListener",
            "org/bukkit/help/HelpTopicFactory",
            "org/bukkit/util/Consumer",
            "io/papermc/paper/plugin/bootstrap/",
            "io/papermc/paper/plugin/loader/",
            "io/papermc/paper/plugin/provider/",
            "io/papermc/paper/plugin/lifecycle/event/handler/",
            "io/papermc/paper/command/brigadier/BasicCommand",
            "io/papermc/paper/chat/ChatRenderer",
            "org/bukkit/persistence/PersistentDataType",
            "io/papermc/paper/plugin/entrypoint/",
            "io/papermc/paper/plugin/configuration/",
            "org/bukkit/permissions/PermissionRemovedExecutor",
            "org/bukkit/util/BlockTransformer",
            "org/bukkit/util/EntityTransformer");

    /** The issue (ApiCoverage.issue) of the layer method serving a counted row, by owner.name+descriptor. */
    static final Map<String, String> ISSUES = new HashMap<>();

    static final Pattern CLASS_REF = Pattern.compile("L([\\w/$]+)[<;]");

    public static void main(String[] args) throws IOException {
        Map<String, Type> types = new HashMap<>();
        try (JarFile jar = new JarFile(args[0])) {
            for (var e : java.util.Collections.list(jar.entries())) {
                if (e.getName().endsWith(".class") && !e.getName().contains("module-info")) {
                    Type t = read(jar.getInputStream(e).readAllBytes(), true);
                    types.put(t.name, t);
                }
            }
        }
        Path layer = Path.of(args[1]);
        try (var files = Files.walk(layer)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                Type t = read(Files.readAllBytes(p), false);
                types.put(t.name, t);
            }
        }
        Map<String, String> families = new HashMap<>();
        Path callsDir = null;
        Path paperJar = null;
        Set<String> reviewed = new HashSet<>();
        boolean check = false;
        Audit audit = new Audit();
        for (int i = 3; i < args.length; i++) {
            if (audit.option(args, i)) {
                i++;
                continue;
            }
            if (args[i].equals("--calls")) {
                callsDir = Path.of(args[++i]);
                continue;
            }
            if (args[i].equals("--reviewed")) {
                for (String line : Files.readAllLines(Path.of(args[++i]))) {
                    String[] f = line.split("\t", 3);
                    if (!line.startsWith("#") && f.length == 3) reviewed.add(f[0] + "\t" + f[1]);
                }
                continue;
            }
            if (args[i].equals("--paper")) {
                paperJar = Path.of(args[++i]);
                continue;
            }
            if (args[i].equals("--check")) {
                check = true;
                continue;
            }
            String[] kv = args[i].split("=", 2);
            families.put(kv[0].replace('.', '/'), kv[1].replace('.', '/'));
        }

        // Interfaces with a concrete implementation inside the API itself (MemorySection, JavaPlugin...).
        Set<String> apiImplemented = new HashSet<>();
        for (Type t : types.values()) {
            if (t.api && !t.isInterface() && (t.flags & ClassFile.ACC_ABSTRACT) == 0) {
                apiImplemented.addAll(supertypes(types, t.name));
            }
        }

        Set<String> reached = reachedInterfaces(types);

        Map<String, List<Type>> serving = serving(types);

        List<Row> rows = new ArrayList<>();
        Map<String, String> rowStatus = new HashMap<>();
        for (String i : reached) {
            if (PLUGIN_SIDE.stream().anyMatch(i::startsWith) || apiImplemented.contains(i)) {
                continue;
            }
            Type t = types.get(i);
            List<Type> candidates = new ArrayList<>(serving.getOrDefault(i, List.of()));
            Set<String> supers = supertypes(types, i);
            families.forEach((base, root) -> {
                if (supers.contains(root) && types.containsKey(base)) {
                    candidates.add(types.get(base));
                }
            });
            String pkg = i.substring(0, i.lastIndexOf('/')).replace('/', '.');
            for (Method m : t.methods) {
                if ((m.flags & ClassFile.ACC_ABSTRACT) == 0
                        || (m.flags & ClassFile.ACC_SYNTHETIC) != 0
                        || isObjectMethod(m)) {
                    continue;
                }
                String[] result =
                        status(types, candidates.stream().map(Type::name).toList(), m);
                String status = result[0];
                rows.add(new Row("interfaces", pkg, simple(i), m.name + m.desc, status, result[1]));
                rowStatus.put(i + "." + m.key(), status);
                ISSUES.put(i + "." + m.name + m.desc, result[2]);
            }
        }
        classRows(types, rows, rowStatus);
        delegateRows(types, reached, serving, rows, rowStatus);

        Map<String, int[]> perPackage = new TreeMap<>();
        Map<String, int[]> perKind = new java.util.LinkedHashMap<>();
        int[] total = new int[5];
        for (Row r : rows) {
            int idx = switch (r.status) {
                case "implemented" -> 0;
                case "throws" -> 1;
                case "indirect" -> 3;
                default -> 2;
            };
            for (int[] c : List.of(
                    perPackage.computeIfAbsent(r.pkg, k -> new int[5]),
                    perKind.computeIfAbsent(r.kind, k -> new int[5]),
                    total)) {
                c[idx]++;
                c[4]++;
            }
        }
        StringBuilder md = new StringBuilder();
        String head =
                " | Methods | Implemented | Throws | Missing | Indirect | % |\n|---|---:|---:|---:|---:|---:|---:|\n";
        md.append("| Package").append(head);
        perPackage.forEach((p, c) -> md.append(line(p, c)));
        md.append(line("**Total**", total));
        md.append("\n| Kind").append(head);
        perKind.forEach((k, c) -> md.append(line(k, c)));
        Path out = Path.of(args[2]);
        Files.createDirectories(out);
        Files.writeString(out.resolve("coverage.md"), md.toString());
        writeTsv(rows, out);
        if (audit.out != null) {
            audit.run(types, reached, apiImplemented, serving, rows);
        }
        if (callsDir != null) {
            pluginCalls(callsDir, layer, types, families, rows, paperJar, reviewed);
        } else if (!check) {
            System.out.print(md);
        }
        System.out.printf(
                "%d types, %d methods: %.1f %% implemented (written to %s)%n",
                rows.stream().map(r -> r.pkg + "." + r.type).distinct().count(),
                total[4],
                100.0 * total[0] / total[4],
                out);
        List<Row> mismatches =
                rows.stream().filter(r -> r.status.equals("mismatch")).toList();
        for (Row r : mismatches) {
            System.out.println("error: " + r.pkg + "." + r.type + "." + r.method + " is served by " + r.via
                    + " (another return type): implement it with the API's descriptor");
        }
        if (check && !mismatches.isEmpty()) {
            System.exit(1);
        }
    }

    /** Server-provided interfaces: reachable through return/field types, closed under subinterfaces. */
    static Set<String> reachedInterfaces(Map<String, Type> types) {
        Map<String, Set<String>> subinterfaces = new HashMap<>();
        for (Type t : types.values()) {
            if (t.api && t.isInterface()) {
                for (String s : t.interfaces) {
                    subinterfaces.computeIfAbsent(s, k -> new HashSet<>()).add(t.name);
                }
            }
        }
        Deque<String> work = new ArrayDeque<>();
        work.add("org/bukkit/Server");
        for (Type t : types.values()) {
            if (t.api && !t.isInterface() && t.isPublic()) {
                work.addAll(t.referenced);
            }
        }
        Set<String> reached = new LinkedHashSet<>();
        while (!work.isEmpty()) {
            String n = work.pop();
            Type t = types.get(n);
            if (t == null || !t.api || !t.isInterface() || !t.isPublic() || !reached.add(n)) {
                continue;
            }
            work.addAll(t.referenced);
            work.addAll(subinterfaces.getOrDefault(n, Set.of()));
        }
        return reached;
    }

    /** Writes every row to {@code methods.tsv} in {@code out}, sorted by package, type and method. */
    static void writeTsv(List<Row> rows, Path out) throws IOException {
        StringBuilder tsv = new StringBuilder("package\ttype\tmethod\tstatus\tkind\tvia\n");
        rows.stream()
                .sorted(java.util.Comparator.comparing(Row::pkg)
                        .thenComparing(Row::type)
                        .thenComparing(Row::method))
                .forEach(r -> tsv.append(r.pkg)
                        .append('\t')
                        .append(r.type)
                        .append('\t')
                        .append(r.method)
                        .append('\t')
                        .append(r.status)
                        .append('\t')
                        .append(r.kind)
                        .append('\t')
                        .append(r.via)
                        .append('\n'));
        Files.writeString(out.resolve("methods.tsv"), tsv.toString());
    }

    record Row(String kind, String pkg, String type, String method, String status, String via) {}

    static String line(String name, int[] c) {
        return String.format(
                "| %s | %d | %d | %d | %d | %d | %.1f |%n", name, c[4], c[0], c[1], c[2], c[3], 100.0 * c[0] / c[4]);
    }

    static String pkg(String type) {
        return type.substring(0, type.lastIndexOf('/')).replace('/', '.');
    }

    static String simple(String type) {
        return type.substring(type.lastIndexOf('/') + 1).replace('$', '.');
    }

    /**
     * The API classes the server subclasses: registry entry types that are classes (the type
     * arguments of RegistryKey's constants) and the Spigot inner classes. Counted are their abstract
     * methods and the methods whose API body only throws, as served by the layer's subclasses.
     */
    static void classRows(Map<String, Type> types, List<Row> rows, Map<String, String> rowStatus) {
        Set<String> classes = new java.util.TreeSet<>();
        for (Type t : types.values()) {
            if (t.api && !t.isInterface() && t.isPublic() && t.name.endsWith("$Spigot")) {
                classes.add(t.name);
            }
        }
        Type registryKey = types.get("io/papermc/paper/registry/RegistryKey");
        if (registryKey != null) {
            for (String r : registryKey.referenced) {
                Type t = types.get(r);
                if (t != null && t.api && !t.isInterface() && (t.flags & ClassFile.ACC_ABSTRACT) != 0) {
                    classes.add(r);
                }
            }
        }
        for (String c : classes) {
            Type t = types.get(c);
            List<String> candidates = new ArrayList<>();
            for (Type l : types.values()) {
                if (!l.api && !l.isInterface() && supertypes(types, l.name).contains(c)) {
                    candidates.add(l.name);
                }
            }
            candidates.add(c);
            for (Method m : t.methods) {
                boolean abs = (m.flags & ClassFile.ACC_ABSTRACT) != 0;
                if ((m.flags & ClassFile.ACC_PUBLIC) == 0
                        || (m.flags & (ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC)) != 0
                        || m.name.startsWith("<")
                        || isObjectMethod(m)
                        || (!abs && m.returns)) {
                    continue;
                }
                String[] result = status(types, candidates, m);
                String status = result[0];
                rows.add(new Row("classes", pkg(c), simple(c), m.name + m.desc, status, result[1]));
                rowStatus.put(c + "." + m.key(), status);
                ISSUES.put(c + "." + m.name + m.desc, result[2]);
            }
        }
    }

    /**
     * The API's own concrete methods that reach counted methods: implemented when all reached
     * counted methods are, "indirect" otherwise. Default methods the layer overrides are left out.
     */
    static void delegateRows(
            Map<String, Type> types,
            Set<String> reached,
            Map<String, List<Type>> serving,
            List<Row> rows,
            Map<String, String> rowStatus) {
        // Node state: 0 = reaches nothing counted, 1 = reaches only implemented ones, 2 = reaches a gap.
        Map<String, Integer> state = new HashMap<>();
        Map<String, String> via = new HashMap<>();
        Map<String, Method> nodes = new HashMap<>();
        for (Type t : types.values()) {
            if (t.api) {
                for (Method m : t.methods) {
                    if ((m.flags & ClassFile.ACC_ABSTRACT) == 0 && !m.calls.isEmpty()) {
                        nodes.put(t.name + "." + m.name + m.desc, m);
                    }
                }
            }
        }
        Map<String, String> resolved = new HashMap<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var n : nodes.entrySet()) {
                int s = state.getOrDefault(n.getKey(), 0);
                if (s == 2) {
                    continue;
                }
                for (String call : n.getValue().calls) {
                    String r = resolved.computeIfAbsent(call, k -> resolve(types, k, rowStatus, nodes));
                    int callState;
                    String callVia;
                    if (r.startsWith("row:")) {
                        callVia = r.substring(4);
                        callState = rowStatus.get(callVia).equals("implemented") ? 1 : 2;
                    } else if (r.startsWith("api:")) {
                        callState = state.getOrDefault(r.substring(4), 0);
                        callVia = via.get(r.substring(4));
                    } else {
                        continue;
                    }
                    if (callState > s) {
                        s = callState;
                        state.put(n.getKey(), s);
                        if (s == 2) {
                            via.put(n.getKey(), callVia);
                        }
                        changed = true;
                    }
                    if (s == 2) {
                        break;
                    }
                }
            }
        }
        for (Type t : types.values()) {
            if (!t.api
                    || !t.isPublic()
                    || PLUGIN_SIDE.stream().anyMatch(t.name::startsWith)
                    || (t.isInterface() && !reached.contains(t.name))) {
                continue;
            }
            for (Method m : t.methods) {
                String k = t.name + "." + m.name + m.desc;
                int s = state.getOrDefault(k, 0);
                if (s == 0
                        || (m.flags & (ClassFile.ACC_PUBLIC | ClassFile.ACC_PROTECTED)) == 0
                        || (m.flags & ClassFile.ACC_SYNTHETIC) != 0
                        || m.name.equals("<clinit>")) {
                    continue;
                }
                if (t.isInterface()
                        && serving.getOrDefault(t.name, List.of()).stream()
                                .anyMatch(l -> l.methods.stream()
                                        .anyMatch(lm -> (lm.flags & ClassFile.ACC_ABSTRACT) == 0
                                                && lm.key().equals(m.key())))) {
                    continue;
                }
                String v = s == 2 ? via.getOrDefault(k, "") : "";
                rows.add(new Row(
                        "delegates",
                        pkg(t.name),
                        simple(t.name),
                        m.name + m.desc,
                        s == 2 ? "indirect" : "implemented",
                        v.replace('/', '.')));
            }
        }
    }

    /** What a call reaches: "row:" + a counted row's key, "api:" + an API method with code, or "". */
    static String resolve(
            Map<String, Type> types, String call, Map<String, String> rowStatus, Map<String, Method> nodes) {
        int dot = call.indexOf('.');
        String owner = call.substring(0, dot);
        String nameDesc = call.substring(dot + 1);
        String key = nameDesc.substring(0, nameDesc.indexOf(')') + 1);
        Deque<String> work = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        while (!work.isEmpty()) {
            String n = work.pop();
            if (!seen.add(n)) {
                continue;
            }
            if (rowStatus.containsKey(n + "." + key)) {
                return "row:" + n + "." + key;
            }
            if (nodes.containsKey(n + "." + nameDesc)) {
                return "api:" + n + "." + nameDesc;
            }
            Type t = types.get(n);
            if (t != null) {
                if (t.superName != null) {
                    work.add(t.superName);
                }
                work.addAll(t.interfaces);
            }
        }
        return "";
    }

    static boolean isObjectMethod(Method m) {
        return (m.name.equals("equals") && m.desc.equals("(Ljava/lang/Object;)Z"))
                || (m.name.equals("hashCode") && m.desc.equals("()I"))
                || (m.name.equals("toString") && m.desc.equals("()Ljava/lang/String;"));
    }

    /**
     * Layer types serving each type they extend or implement (also the layer's interfaces whose
     * default methods the generated classes take, e.g. an inventory kind's named slots).
     */
    static Map<String, List<Type>> serving(Map<String, Type> types) {
        Map<String, List<Type>> serving = new HashMap<>();
        for (Type t : types.values()) {
            if (t.api) {
                continue;
            }
            for (String s : supertypes(types, t.name)) {
                serving.computeIfAbsent(s, k -> new ArrayList<>()).add(t);
            }
        }
        return serving;
    }

    /** All supertypes (classes and interfaces, the type itself included) that are known. */
    static Set<String> supertypes(Map<String, Type> types, String name) {
        Set<String> out = new LinkedHashSet<>();
        Deque<String> work = new ArrayDeque<>(List.of(name));
        while (!work.isEmpty()) {
            String n = work.pop();
            Type t = types.get(n);
            if (t == null || !out.add(n)) {
                continue;
            }
            if (t.superName != null) {
                work.add(t.superName);
            }
            work.addAll(t.interfaces);
        }
        return out;
    }

    /**
     * {status, via} of an API method served by the candidates, matched by the full descriptor (the
     * JVM links by it): a candidate whose method has the name and parameters but another return
     * type does not serve it ("mismatch", via names that method), as calls compiled against the
     * API never reach it.
     */
    static String[] status(Map<String, Type> types, List<String> candidates, Method m) {
        String status = "missing";
        String via = "";
        // A covariant clone() is generated from the base's concrete clone() (Impl.of).
        boolean cloneMethod = m.name.equals("clone") && m.desc.startsWith("()");
        for (String c : candidates) {
            Method found = find(types, c, m.name + m.desc, true);
            if (found == null && cloneMethod) {
                found = find(types, c, m.key(), false);
            }
            if (found != null) {
                if (found.returns) {
                    return new String[] {"implemented", "", found.issue};
                }
                status = "throws";
            } else if (status.equals("missing") && (found = find(types, c, m.key(), false)) != null) {
                via = c.replace('/', '.') + "." + found.name + found.desc;
                status = "mismatch";
            }
        }
        return new String[] {status, status.equals("mismatch") ? via : "", ""};
    }

    /** The concrete method with the key in the class or its superclasses (layer or API), or a default method. */
    static Method find(Map<String, Type> types, String cls, String key) {
        return find(types, cls, key, false);
    }

    /** As {@link #find(Map, String, String)}, by name and full descriptor when {@code exact}. */
    static Method find(Map<String, Type> types, String cls, String key, boolean exact) {
        for (String n = cls; n != null; ) {
            Type t = types.get(n);
            if (t == null) {
                break;
            }
            for (Method m : t.methods) {
                if ((m.flags & (ClassFile.ACC_ABSTRACT | ClassFile.ACC_STATIC)) == 0
                        && (exact ? m.name + m.desc : m.key()).equals(key)) {
                    return m;
                }
            }
            n = t.superName;
        }
        for (String s : supertypes(types, cls)) {
            Type t = types.get(s);
            if (t.isInterface()) {
                for (Method m : t.methods) {
                    if ((m.flags & (ClassFile.ACC_ABSTRACT | ClassFile.ACC_STATIC)) == 0
                            && (exact ? m.name + m.desc : m.key()).equals(key)) {
                        return m;
                    }
                }
            }
        }
        return null;
    }

    // Plugin calls use the binary owner and full descriptor, including inherited methods,
    // default methods, constructors and calls compiled against a different API version.
    // With the Paper server jar a finding that behaves as on Paper is "paper" (PaperSide).
    static void pluginCalls(
            Path dir,
            Path layer,
            Map<String, Type> types,
            Map<String, String> families,
            List<Row> rows,
            Path paperJar,
            Set<String> reviewed)
            throws IOException {
        Set<String> loaded = new HashSet<>();
        for (String type : List.copyOf(types.keySet())) loadParents(types, type, loaded);
        // The library types (Adventure, the JDK) are known only now: the layer types serving them too.
        Map<String, List<Type>> serving = serving(types);
        Set<String> proxied = PaperSide.standInMethods(layer);
        PaperSide paper = paperJar == null ? null : new PaperSide(paperJar, types);
        Set<String> supplied = new HashSet<>();
        for (Type type : types.values()) {
            if (type.api && (type.flags & ClassFile.ACC_ABSTRACT) == 0) supplied.addAll(supertypes(types, type.name));
        }
        Map<String, String> indirect = new HashMap<>();
        for (Row row : rows) {
            if (row.status.equals("indirect")) {
                indirect.put(row.pkg.replace('.', '/') + "/" + row.type.replace('.', '$') + "." + row.method, row.via);
            }
        }
        List<String> lines = Files.readAllLines(dir.resolve("api-refs.tsv"));
        lines.sort(java.util.Comparator.comparingInt(
                        (String line) -> Integer.parseInt(line.substring(0, line.indexOf('\t'))))
                .reversed());
        StringBuilder report = new StringBuilder("plugins\tmethod\tstatus\tvia\tusers\n");
        StringBuilder gaps = new StringBuilder(report);
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, List<String>> candidates = new HashMap<>();
        for (String line : lines) {
            String[] fields = line.split("\t", 3);
            String call = fields[1];
            int dot = call.indexOf('.');
            String owner = call.substring(0, dot);
            String signature = call.substring(dot + 1);
            loadParents(types, owner, loaded);
            List<String> receivers = candidates.computeIfAbsent(owner, k -> {
                List<String> names = new ArrayList<>();
                Set<String> supers = supertypes(types, k);
                for (Type t : serving.getOrDefault(k, List.of())) names.add(t.name);
                // Generated families also inherit the mixins of the parent API interfaces.
                for (String parent : supers) {
                    if (parent.equals(k)) continue;
                    for (Type t : serving.getOrDefault(parent, List.of())) {
                        if ((t.isInterface() || supers.contains("org/bukkit/block/TileState"))
                                && t.interfaces.contains(parent)) names.add(t.name);
                    }
                }
                families.forEach((base, root) -> {
                    if (supers.contains(root)) names.add(base);
                });
                return names;
            });
            String[] result = inspect(types, owner, signature, receivers, indirect, supplied);
            if (result[0].equals("missing") && PaperSide.standIn(types, serving, owner, signature, proxied)) {
                result = new String[] {"implemented", PaperSide.STAND_IN};
            }
            if (paper != null && paper.same(owner, signature, result, receivers)) {
                result = new String[] {"paper", result[1]};
            } else if (reviewed.contains(result[0] + "\t" + call)) {
                result = new String[] {"reviewed", result[1]};
            }
            if (owner.equals("org/bukkit/RegionAccessor")) {
                Method region = find(types, "org/openbukkit/VLimitedRegion", signature, true);
                if (region == null) result = new String[] {"partial", "org/openbukkit/VLimitedRegion"};
            }
            counts.merge(result[0], 1, Integer::sum);
            int start = report.length();
            report.append(fields[0])
                    .append('\t')
                    .append(call)
                    .append('\t')
                    .append(result[0])
                    .append('\t')
                    .append(result[1])
                    .append('\t')
                    .append(fields[2])
                    .append('\n');
            switch (result[0]) {
                case "missing", "partial", "throws", "empty", "constant", "conditional" ->
                    gaps.append(report, start, report.length());
                default -> {}
            }
        }
        Files.writeString(dir.resolve("api-gaps.tsv"), gaps);
        Files.writeString(dir.resolve("api-calls.tsv"), report);
        System.out.println("Plugin API calls: " + counts);
    }

    // Read dependencies (including Adventure and the JDK) as class files, never load plugin code.
    static void loadParents(Map<String, Type> types, String name, Set<String> seen) throws IOException {
        if (name == null || !seen.add(name)) return;
        Type type = types.get(name);
        if (type == null) {
            try (var stream = ClassLoader.getSystemResourceAsStream(name + ".class")) {
                if (stream == null) return;
                type = read(stream.readAllBytes(), true);
                types.put(name, type);
            }
        }
        loadParents(types, type.superName, seen);
        for (String parent : type.interfaces) loadParents(types, parent, seen);
    }

    static String[] inspect(
            Map<String, Type> types,
            String owner,
            String signature,
            List<String> receivers,
            Map<String, String> indirect,
            Set<String> supplied) {
        Deque<String> queue = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String name = queue.removeFirst();
            Type type = types.get(name);
            if (type == null || !seen.add(name)) continue;
            for (Method method : type.methods) {
                if (!(method.name + method.desc).equals(signature)) continue;
                String key = name + "." + signature;
                if (indirect.containsKey(key)) return new String[] {"indirect", indirect.get(key)};
                boolean abs = (method.flags & ClassFile.ACC_ABSTRACT) != 0;
                String[] best = null;
                if ((method.flags & ClassFile.ACC_STATIC) == 0 && !signature.startsWith("<")) {
                    for (String cls : receivers) {
                        Method impl = find(types, cls, signature, true);
                        if (impl == null || impl == method) continue;
                        String issue = impl.issue;
                        if (issue.isEmpty()) return new String[] {"implemented", cls};
                        best = new String[] {issue, cls};
                    }
                }
                if (best != null) return best;
                if (!abs) return new String[] {method.issue.isEmpty() ? "api" : method.issue, name};
                if (isObjectMethod(method)
                        || (type.flags & ClassFile.ACC_ANNOTATION) != 0
                        || supplied.contains(owner)
                        || PLUGIN_SIDE.stream().anyMatch(owner::equals)
                        || receivers.isEmpty()) return new String[] {"external", name};
                if (method.name.equals("clone")
                        && receivers.stream().anyMatch(c -> find(types, c, method.key()) != null))
                    return new String[] {"implemented", "generated clone"};
                return new String[] {"missing", name};
            }
            if (!signature.startsWith("<")) {
                if (type.superName != null) queue.addFirst(type.superName);
                queue.addAll(type.interfaces);
            }
        }
        return new String[] {"unresolved", owner};
    }

    // Empty bodies and literal returns are review candidates, not proof of missing behaviour.
    static String issue(CodeModel code) {
        int count = 0;
        boolean returns = false;
        boolean constant = false;
        boolean unsupported = false;
        for (var element : code) {
            if (element instanceof java.lang.classfile.Instruction) {
                count++;
                if (element instanceof ReturnInstruction) returns = true;
                if (element instanceof java.lang.classfile.instruction.ConstantInstruction) constant = true;
                if (element instanceof InvokeInstruction call
                        && call.owner().asInternalName().equals("java/lang/UnsupportedOperationException"))
                    unsupported = true;
            }
        }
        if (!returns) return "throws";
        if (unsupported) return "conditional";
        if (count == 1) return "empty";
        if (count == 2 && constant) return "constant";
        return "";
    }

    /** The value a "constant" method returns, to compare it with Paper's. */
    static String literal(CodeModel code) {
        for (var element : code) {
            if (element instanceof java.lang.classfile.instruction.ConstantInstruction c) {
                return String.valueOf(c.constantValue());
            }
        }
        return "";
    }

    static Type read(byte[] bytes, boolean api) {
        ClassModel c = ClassFile.of().parse(bytes);
        List<Method> methods = new ArrayList<>();
        Set<String> referenced = new HashSet<>();
        boolean isPublicType = (c.flags().flagsMask() & ClassFile.ACC_PUBLIC) != 0;
        for (MethodModel m : c.methods()) {
            int flags = m.flags().flagsMask();
            String problem =
                    m.code().map(ApiCoverage::issue).orElse((flags & ClassFile.ACC_NATIVE) == 0 ? "abstract" : "");
            boolean returns = !problem.equals("throws") && !problem.equals("abstract");
            String sig = m.findAttribute(Attributes.signature())
                    .map(s -> s.signature().stringValue())
                    .orElse(null);
            List<String> calls = new ArrayList<>();
            if (api) {
                m.findAttribute(Attributes.code())
                        .ifPresent(code -> ((CodeModel) code).elementStream().forEach(e -> {
                            if (e instanceof InvokeInstruction ii) {
                                calls.add(ii.owner().asInternalName() + "."
                                        + ii.name().stringValue() + ii.type().stringValue());
                            }
                        }));
            }
            String literal = problem.equals("constant")
                    ? m.code().map(ApiCoverage::literal).orElse("")
                    : "";
            methods.add(new Method(
                    m.methodName().stringValue(),
                    m.methodType().stringValue(),
                    flags,
                    returns,
                    problem,
                    literal,
                    sig,
                    calls));
            if (api && isPublicType && (flags & (ClassFile.ACC_PUBLIC | ClassFile.ACC_PROTECTED)) != 0) {
                String desc = m.methodType().stringValue();
                refs(desc.substring(desc.indexOf(')') + 1), referenced);
                if (sig != null) {
                    refs(sig.substring(sig.lastIndexOf(')') + 1), referenced);
                }
            }
        }
        if (api && isPublicType) {
            for (var f : c.fields()) {
                if ((f.flags().flagsMask() & ClassFile.ACC_PUBLIC) != 0) {
                    refs(f.fieldType().stringValue(), referenced);
                    f.findAttribute(Attributes.signature())
                            .ifPresent(s -> refs(s.signature().stringValue(), referenced));
                }
            }
        }
        return new Type(
                c.thisClass().asInternalName(),
                c.flags().flagsMask(),
                c.superclass().map(s -> s.asInternalName()).orElse(null),
                c.interfaces().stream().map(i -> i.asInternalName()).toList(),
                methods,
                referenced,
                api);
    }

    static void refs(String descriptor, Set<String> out) {
        Matcher m = CLASS_REF.matcher(descriptor);
        while (m.find()) {
            out.add(m.group(1));
        }
    }
}

/**
 * The audit table (--audit): every public or protected method of every public type of the API jar,
 * all overloads, with what serves it and which tests reach it.
 * Status: implemented, partial (the layer's method throws UnsupportedOperationException on some
 * path), stub (it always throws), missing (no layer method, or one with another return type),
 * incomplete (API code that reaches a stub or missing method), api (the API's own code that
 * reaches no server method), plugin (plugins implement it), unreached (an interface no API method
 * hands out). Kind: server (a server-provided interface or class), delegate (API code reaching
 * server methods), api, plugin, unreached.
 * Tested: the test sources that reach it: static references in compiled test classes (--tests
 * label=dir; classes under .../examples/<name>/ are labelled example:<name>) and the method keys a
 * run recorded (--covered label=file, lines owner.name+descriptor as by the behaviour comparison).
 */
class Audit {
    Path out;
    String api = "";
    final List<String[]> tests = new ArrayList<>();
    final List<String[]> covered = new ArrayList<>();

    /** Takes the option at args[i] and its value; false when it is none of the audit's. */
    boolean option(String[] args, int i) {
        switch (args[i]) {
            case "--audit" -> {
                out = Path.of(args[i + 1]);
                api = Path.of(args[0]).getFileName().toString();
            }
            case "--tests", "--covered" -> {
                (args[i].equals("--tests") ? tests : covered).add(args[i + 1].split("=", 2));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    record Entry(String type, String method, String status, String kind, String note, Set<String> tested) {}

    void run(
            Map<String, ApiCoverage.Type> types,
            Set<String> reached,
            Set<String> apiImplemented,
            Map<String, List<ApiCoverage.Type>> serving,
            List<ApiCoverage.Row> rows)
            throws IOException {
        Map<String, ApiCoverage.Row> byKey = new HashMap<>();
        for (ApiCoverage.Row r : rows) {
            byKey.put(r.pkg().replace('.', '/') + "/" + r.type().replace('.', '$') + "." + r.method(), r);
        }
        Map<String, Set<String>> tested = new HashMap<>();
        for (String[] t : tests) {
            scan(types, t[0], Path.of(t[1]), tested);
        }
        for (String[] c : covered) {
            if (Files.exists(Path.of(c[1]))) {
                for (String line : Files.readAllLines(Path.of(c[1]))) {
                    if (!line.isBlank()) {
                        tested.computeIfAbsent(line.strip(), k -> new java.util.TreeSet<>())
                                .add(c[0]);
                    }
                }
            } else {
                System.out.println("warning: no " + c[1] + " (methods called by a run are not counted)");
            }
        }
        List<Entry> entries = new ArrayList<>();
        for (ApiCoverage.Type t : types.values()) {
            if (!t.api()
                    || !t.isPublic()
                    || t.name().endsWith("module-info")
                    || t.name().endsWith("package-info")) {
                continue;
            }
            for (ApiCoverage.Method m : t.methods()) {
                if ((m.flags() & (ClassFile.ACC_PUBLIC | ClassFile.ACC_PROTECTED)) == 0
                        || (m.flags() & (ClassFile.ACC_SYNTHETIC | ClassFile.ACC_BRIDGE)) != 0
                        || m.name().startsWith("<")) {
                    continue;
                }
                String key = t.name() + "." + m.name() + m.desc();
                String[] sk = classify(t, m, byKey.get(key), reached, apiImplemented, serving);
                entries.add(new Entry(
                        t.name().replace('/', '.'),
                        m.name() + m.desc(),
                        sk[0],
                        sk[1],
                        sk[2],
                        tested.getOrDefault(key, Set.of())));
            }
        }
        entries.sort(java.util.Comparator.comparing(Entry::type).thenComparing(Entry::method));
        write(entries);
    }

    /** {status, kind, note} of one API method. */
    static String[] classify(
            ApiCoverage.Type t,
            ApiCoverage.Method m,
            ApiCoverage.Row row,
            Set<String> reached,
            Set<String> apiImplemented,
            Map<String, List<ApiCoverage.Type>> serving) {
        boolean abs = (m.flags() & ClassFile.ACC_ABSTRACT) != 0;
        if (row != null) {
            String kind = row.kind().equals("delegates") ? "delegate" : "server";
            return switch (row.status()) {
                case "implemented" -> {
                    String issue = ApiCoverage.ISSUES.getOrDefault(t.name() + "." + m.name() + m.desc(), "");
                    yield issue.equals("conditional")
                            ? new String[] {"partial", kind, "throws UnsupportedOperationException on some path"}
                            : new String[] {"implemented", kind, issue.isEmpty() ? "" : issue + " body"};
                }
                case "throws" -> new String[] {"stub", kind, ""};
                case "indirect" -> new String[] {"incomplete", kind, "via " + row.via()};
                case "mismatch" -> new String[] {"missing", kind, "other return type: " + row.via()};
                default -> new String[] {"missing", kind, ""};
            };
        }
        boolean pluginSide = ApiCoverage.PLUGIN_SIDE.stream().anyMatch(t.name()::startsWith);
        if (t.isInterface()
                && reached.contains(t.name())
                && !pluginSide
                && !abs
                && serving.getOrDefault(t.name(), List.of()).stream()
                        .anyMatch(l -> l.methods().stream()
                                .anyMatch(lm -> (lm.flags() & ClassFile.ACC_ABSTRACT) == 0
                                        && lm.key().equals(m.key())))) {
            return new String[] {"implemented", "server", "layer overrides the default method"};
        }
        if (!abs) {
            return new String[] {"api", "api", ""};
        }
        if (pluginSide || !t.isInterface()) {
            return new String[] {"plugin", "plugin", ""};
        }
        if (apiImplemented.contains(t.name()) || reached.contains(t.name())) {
            return new String[] {"api", "api", ""};
        }
        return new String[] {"unreached", "unreached", ""};
    }

    /** Marks the API declarations that the compiled classes under dir reference (calls and method references). */
    static void scan(Map<String, ApiCoverage.Type> types, String label, Path dir, Map<String, Set<String>> tested)
            throws IOException {
        if (!Files.isDirectory(dir)) {
            throw new IOException("no test classes in " + dir);
        }
        Map<String, ApiCoverage.Type> own = new HashMap<>();
        Map<String, List<java.lang.classfile.constantpool.MemberRefEntry>> refs = new HashMap<>();
        try (var files = Files.walk(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                byte[] bytes = Files.readAllBytes(p);
                ApiCoverage.Type t = ApiCoverage.read(bytes, false);
                own.put(t.name(), t);
                List<java.lang.classfile.constantpool.MemberRefEntry> list = new ArrayList<>();
                for (var e : ClassFile.of().parse(bytes).constantPool()) {
                    if (e instanceof java.lang.classfile.constantpool.MethodRefEntry
                            || e instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry) {
                        list.add((java.lang.classfile.constantpool.MemberRefEntry) e);
                    }
                }
                refs.put(t.name(), list);
            }
        }
        for (var r : refs.entrySet()) {
            Matcher ex = Pattern.compile("/examples/(\\w+)/").matcher("/" + r.getKey());
            String lbl = ex.find() ? "example:" + ex.group(1) : label;
            for (var e : r.getValue()) {
                String owner = e.owner().asInternalName();
                if (owner.startsWith("[")) {
                    continue;
                }
                String decl = declaration(
                        types, own, owner, e.name().stringValue() + e.type().stringValue());
                if (decl != null) {
                    tested.computeIfAbsent(decl, k -> new java.util.TreeSet<>()).add(lbl);
                }
            }
        }
    }

    /** The API declaration a reference to owner.nameDesc links to, or null (not the API's). */
    static String declaration(
            Map<String, ApiCoverage.Type> types, Map<String, ApiCoverage.Type> own, String owner, String nameDesc) {
        Deque<String> work = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        while (!work.isEmpty()) {
            String n = work.pop();
            ApiCoverage.Type t = own.containsKey(n) ? own.get(n) : types.get(n);
            if (t == null || !seen.add(n)) {
                continue;
            }
            for (ApiCoverage.Method m : t.methods()) {
                if ((m.name() + m.desc()).equals(nameDesc)) {
                    return t.api() ? n + "." + nameDesc : null;
                }
            }
            if (t.superName() != null) {
                work.add(t.superName());
            }
            work.addAll(t.interfaces());
        }
        return null;
    }

    void write(List<Entry> entries) throws IOException {
        Files.createDirectories(out);
        StringBuilder tsv = new StringBuilder("# Generated by scripts/api-coverage.sh --audit; do not edit.\n"
                + "type\tmethod\tstatus\tkind\ttested\tnote\n");
        for (Entry e : entries) {
            tsv.append(e.type())
                    .append('\t')
                    .append(e.method())
                    .append('\t')
                    .append(e.status())
                    .append('\t')
                    .append(e.kind())
                    .append('\t')
                    .append(e.tested().isEmpty() ? "-" : String.join(",", e.tested()))
                    .append('\t')
                    .append(e.note())
                    .append('\n');
        }
        Files.writeString(out.resolve("api-coverage.tsv"), tsv.toString());
        Files.writeString(out.resolve("api-coverage.md"), summary(entries, api));
        System.out.print(totals(entries));
    }

    static boolean provided(Entry e) {
        return e.kind().equals("server") || e.kind().equals("delegate");
    }

    static String totals(List<Entry> entries) {
        Map<String, int[]> by = new TreeMap<>();
        for (Entry e : entries) {
            int[] c = by.computeIfAbsent(e.status(), k -> new int[2]);
            c[0]++;
            c[1] += e.tested().isEmpty() ? 0 : 1;
        }
        StringBuilder s = new StringBuilder("| Status | Methods | Tested |\n|---|---:|---:|\n");
        int[] all = new int[2];
        by.forEach((k, c) -> {
            s.append("| ")
                    .append(k)
                    .append(" | ")
                    .append(c[0])
                    .append(" | ")
                    .append(c[1])
                    .append(" |\n");
            all[0] += c[0];
            all[1] += c[1];
        });
        long prov = entries.stream().filter(Audit::provided).count();
        long provTested = entries.stream()
                .filter(e -> provided(e) && !e.tested().isEmpty())
                .count();
        s.append("| **Total** | ")
                .append(all[0])
                .append(" | ")
                .append(all[1])
                .append(" |\n\n")
                .append(String.format(
                        "Served by the layer (kind server or delegate): %d methods, %d tested (%.1f %%).%n",
                        prov, provTested, 100.0 * provTested / Math.max(1, prov)));
        return s.toString();
    }

    static String summary(List<Entry> entries, String api) {
        StringBuilder s = new StringBuilder("# API coverage audit\n\n"
                + "<!-- Generated by scripts/api-coverage.sh --audit; do not edit. -->\n\n"
                + "Every public or protected method of the Paper API jar (" + api
                + "; Bukkit and Paper, all overloads; the full table with descriptors is api-coverage.tsv next to this"
                + " file): whether the layer serves it and which tests reach it. Static analysis of the class files"
                + " plus the methods the behaviour comparison (scripts/behave-test.sh) called; see"
                + " scripts/ApiCoverage.java for the statuses.\n\n");
        s.append(totals(entries));
        for (String status : List.of("missing", "stub", "partial", "incomplete")) {
            List<Entry> list =
                    entries.stream().filter(e -> e.status().equals(status)).toList();
            s.append("\n## ").append(status).append(" (").append(list.size()).append(")\n\n");
            for (Entry e : list) {
                s.append("- `")
                        .append(e.type())
                        .append('.')
                        .append(e.method())
                        .append('`')
                        .append(e.tested().isEmpty() ? "" : " (tested: " + String.join(", ", e.tested()) + ")")
                        .append(e.note().isEmpty() ? "" : " — " + e.note())
                        .append('\n');
            }
        }
        Map<String, int[]> pkg = new TreeMap<>();
        for (Entry e : entries) {
            if (provided(e)) {
                int[] c = pkg.computeIfAbsent(e.type().substring(0, e.type().lastIndexOf('.')), k -> new int[2]);
                c[0]++;
                c[1] += e.tested().isEmpty() ? 1 : 0;
            }
        }
        s.append("\n"
                + "## Untested methods the layer serves, per package\n\n"
                + "| Package | Served | Untested |\n"
                + "|---|---:|---:|\n");
        pkg.forEach((k, c) -> s.append("| ")
                .append(k)
                .append(" | ")
                .append(c[0])
                .append(" | ")
                .append(c[1])
                .append(" |\n"));
        return s.toString();
    }
}

/**
 * What a plugin call runs on Paper (--paper <patched server jar>), to tell the layer's review
 * candidates from Paper's own behaviour: Paper's targets of a call are the methods its concrete
 * server classes that extend or implement the call's owner dispatch to (and the owner's own method
 * when the owner is a concrete class). A layer finding (empty, constant, conditional, throws) is
 * "paper" when every target has the same issue (constants: the same value), e.g. a deprecated
 * method that throws on Paper too, or when no Paper server class serves the owner and the code
 * found is the API's or a library's own (plugin-side classes such as JavaPlugin, library
 * internals): then both servers run the same bytes.
 */
class PaperSide {
    static final String STAND_IN = "org/openbukkit/registry/KeyedStandIn";
    static final Set<String> ISSUES = Set.of("empty", "constant", "conditional", "throws");

    final Map<String, ApiCoverage.Type> types;
    final Map<String, ApiCoverage.Type> paper;
    final Map<String, List<String>> servers = new HashMap<>();

    PaperSide(Path jar, Map<String, ApiCoverage.Type> types) throws IOException {
        this.types = types;
        // Paper's view: the API and the libraries, with the server's classes over the layer's.
        paper = new HashMap<>(types);
        List<String> own = new ArrayList<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (var e : java.util.Collections.list(file.entries())) {
                if (e.getName().endsWith(".class") && !e.getName().contains("module-info")) {
                    ApiCoverage.Type t = ApiCoverage.read(file.getInputStream(e).readAllBytes(), false);
                    paper.put(t.name(), t);
                    own.add(t.name());
                }
            }
        }
        Set<String> seen = new HashSet<>();
        for (String name : own) {
            ApiCoverage.loadParents(paper, name, seen);
        }
        for (String name : own) {
            ApiCoverage.Type t = paper.get(name);
            if (t.isInterface() || (t.flags() & ClassFile.ACC_ABSTRACT) != 0) {
                continue;
            }
            for (String s : ApiCoverage.supertypes(paper, name)) {
                servers.computeIfAbsent(s, k -> new ArrayList<>()).add(name);
            }
        }
    }

    /**
     * Whether the finding behaves as on Paper: the issues (and constants) of what the layer runs,
     * the found method or, for an issue of the layer's own classes, the method of each receiver,
     * are those of Paper's targets.
     */
    boolean same(String owner, String signature, String[] result, List<String> receivers) {
        if (!ISSUES.contains(result[0])) {
            return false;
        }
        ApiCoverage.Type via = types.get(result[1]);
        boolean shared = via != null && via.api();
        Set<String> layer = new HashSet<>();
        if (shared) {
            ApiCoverage.Method m = ApiCoverage.find(types, result[1], signature, true);
            if (m == null) {
                // A static or private method: no dispatch, both servers run the API's or library's code.
                return true;
            }
            layer.add(m.issue() + " " + m.literal());
        } else {
            for (String c : receivers) {
                ApiCoverage.Method m = ApiCoverage.find(types, c, signature, true);
                if (m != null) {
                    layer.add(m.issue() + " " + m.literal());
                }
            }
        }
        Set<String> targets = new HashSet<>();
        ApiCoverage.Type type = paper.get(owner);
        if (type != null && !type.isInterface() && (type.flags() & ClassFile.ACC_ABSTRACT) == 0) {
            ApiCoverage.Method m = ApiCoverage.find(paper, owner, signature, true);
            if (m != null) {
                targets.add(m.issue() + " " + m.literal());
            }
        }
        for (String c : servers.getOrDefault(owner, List.of())) {
            ApiCoverage.Method m = ApiCoverage.find(paper, c, signature, true);
            if (m != null) {
                targets.add(m.issue() + " " + m.literal());
            }
        }
        return targets.isEmpty() ? shared : targets.equals(layer);
    }

    /**
     * The method names that KeyedStandIn answers for the registry entries of interface types no
     * layer class implements (its invoke switch: the string constants that are method names).
     */
    static Set<String> standInMethods(Path layer) throws IOException {
        Path file = layer.resolve(STAND_IN + ".class");
        Set<String> names = new HashSet<>();
        if (!Files.exists(file)) {
            return names;
        }
        ClassModel c = ClassFile.of().parse(Files.readAllBytes(file));
        for (MethodModel m : c.methods()) {
            if (!m.methodName().stringValue().equals("invoke")) {
                continue;
            }
            m.code()
                    .ifPresent(code -> code.elementStream().forEach(e -> {
                        if (e instanceof java.lang.classfile.instruction.ConstantInstruction ci
                                && ci.constantValue() instanceof String v
                                && v.matches("[a-z][A-Za-z]*")) {
                            names.add(v);
                        }
                    }));
        }
        return names;
    }

    /** A Keyed interface no layer class implements: the registry hands out KeyedStandIn proxies. */
    static boolean standIn(
            Map<String, ApiCoverage.Type> types,
            Map<String, List<ApiCoverage.Type>> serving,
            String owner,
            String signature,
            Set<String> proxied) {
        ApiCoverage.Type type = types.get(owner);
        return type != null
                && type.isInterface()
                && proxied.contains(signature.substring(0, signature.indexOf('(')))
                && ApiCoverage.supertypes(types, owner).contains("org/bukkit/Keyed")
                && serving.getOrDefault(owner, List.of()).stream().allMatch(ApiCoverage.Type::isInterface);
    }
}
