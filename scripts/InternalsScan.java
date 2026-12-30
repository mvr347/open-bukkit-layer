// SPDX-License-Identifier: Apache-2.0
// Paper's internals that plugins use, from the class files alone (nothing is loaded or run).
//
// scan: reads plugin jars (and the jars nested in them, one level) and lists every reference to a
// server-internal class (org.bukkit.craftbukkit, Paper's io.papermc.paper / com.destroystokyo.paper /
// org.spigotmc / co.aikar.timings / ca.spottedleaf classes that are not part of the API) with the
// methods and fields used, plus the class names that plugins look up by name (string constants,
// also those concatenated with a version such as "org.bukkit.craftbukkit." + v + ".entity.CraftPlayer").
// Only references that Paper's server resolves are written (the others belong to other Minecraft
// versions); classes of a plugin that are named for a Minecraft version before 1.21 (its adapters
// for older servers, e.g. .../v1_20_R3/...) are left out, they never load on this version.
//   java scripts/InternalsScan.java scan <api class path> <paper server jar> <refs out> <name>=<jar>... | @<list>
// The refs file has one line per reference, most used first: <plugins>\t<kind> <ref>\t<plugin names>,
// kind class <name> | method <owner> <name><descriptor> | field <owner> <name>:<descriptor>.
//
// check: resolves every reference of a refs file in the layer's classes the way the JVM links it
// (superclasses and interfaces); a method that always throws counts as missing. Fails when one is
// missing and not in the known gaps file (lines <kind> <ref> | <reason>; a class line covers its
// members; a reason "runtime: ..." says the layer serves it at run time where the class files do
// not show it, it counts as there), or when a known gap is there now. Writes a ranked report.
//   java scripts/InternalsScan.java check <refs> <known gaps> <layer class path> <report.md>

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class InternalsScan {
    private static final String CRAFT = "org/bukkit/craftbukkit/";
    private static final String ENTITY = CRAFT + "entity/";
    /** The reason of a known gap that the layer covers at run time only (rewritten plugin classes). */
    private static final String RUNTIME = "runtime:";
    /** Marks a plugin that only looks a class up by name. */
    private static final String BY_NAME = "~";

    private static final List<String> INTERNAL = List.of(
            CRAFT,
            "io/papermc/paper/",
            "com/destroystokyo/paper/",
            "org/spigotmc/",
            "co/aikar/timings/",
            "ca/spottedleaf/");
    private static final Pattern DESCRIPTOR_CLASS =
            Pattern.compile("L((?:org/bukkit/craftbukkit|io/papermc/paper|com/destroystokyo/paper|org/spigotmc"
                    + "|co/aikar/timings|ca/spottedleaf)/[\\w/$]+)[;<]");
    // A versioned package (v1_20_R3) or the \1 of a string concatenation stands for the version.
    private static final Pattern REFLECTED = Pattern.compile(
            "org\\.bukkit\\.craftbukkit\\.(?:(?:v\\d+_\\d+_R\\d+|\\x01)\\.)?((?:[a-z]+\\.)*[A-Z][\\w$]*)");
    private static final Pattern REFLECTED_TAIL = Pattern.compile("^\\.?((?:[a-z]+\\.)*Craft[A-Z][\\w$]*)$");
    private static final Pattern REFLECTED_PAPER =
            Pattern.compile("^((?:io\\.papermc\\.paper|com\\.destroystokyo\\.paper)\\.(?:[a-z]\\w*\\.)*[A-Z][\\w$]*)$");
    private static final Pattern OLD_ADAPTER = Pattern.compile("(?:^|[/_$vV.])1_(\\d+)(?=_R\\d|_\\d|[/$]|$)");

    private InternalsScan() {}

    public static void main(String[] args) throws Exception {
        if (args.length >= 4 && args[0].equals("scan")) {
            scan(new ClassPath(args[1] + ":" + args[2]), new ClassPath(args[1]), Path.of(args[3]), plugins(args));
        } else if (args.length == 5 && args[0].equals("check")) {
            System.exit(check(Path.of(args[1]), Path.of(args[2]), new ClassPath(args[3], true), Path.of(args[4])));
        } else {
            System.err.println("usage: InternalsScan scan <api cp> <paper jar> <refs out> <name>=<jar>... | @<list>\n"
                    + "       InternalsScan check <refs> <known gaps> <layer cp> <report.md>");
            System.exit(2);
        }
    }

    private static Map<String, Path> plugins(String[] args) throws IOException {
        List<String> specs = new ArrayList<>();
        for (int i = 4; i < args.length; i++) {
            if (args[i].startsWith("@")) {
                for (String line : Files.readAllLines(Path.of(args[i].substring(1)))) {
                    if (!line.isBlank()) {
                        specs.add(line.strip());
                    }
                }
            } else {
                specs.add(args[i]);
            }
        }
        Map<String, Path> out = new TreeMap<>();
        for (String s : specs) {
            int eq = s.indexOf('=');
            out.put(s.substring(0, eq), Path.of(s.substring(eq + 1)));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------ scan

    /** What one plugin references, and its own classes (left out). */
    static final class Found {
        final Set<String> calls = new HashSet<>();
        final Set<String> reflective = new HashSet<>();
        int skipped;
        final Set<String> refs = new HashSet<>();
        /** The refs the plugin's bytecode links to (the others it only looks up by name). */
        final Set<String> linked = new HashSet<>();

        final Set<String> ownClasses = new HashSet<>();
    }

    private static void scan(ClassPath paper, ClassPath api, Path out, Map<String, Path> plugins) throws IOException {
        Map<String, Set<String>> users = new TreeMap<>();
        Map<String, Set<String>> notInPaper = new TreeMap<>();
        Map<String, Set<String>> calls = new TreeMap<>();
        int jars = 0;
        int using = 0;
        for (var e : plugins.entrySet()) {
            Found found = new Found();
            try (InputStream in = Files.newInputStream(e.getValue())) {
                readJar(in, found, true);
            } catch (IOException | RuntimeException ex) {
                System.err.println(e.getKey() + ": " + ex);
                continue;
            }
            jars++;
            for (String call : found.calls) {
                calls.computeIfAbsent(call, k -> new TreeSet<>()).add(e.getKey());
            }
            for (String lookup : found.reflective) {
                int dot = lookup.indexOf('.');
                String owner = lookup.substring(0, dot);
                ClassModel model = api.get(owner);
                if (model == null) continue;
                for (MethodModel method : model.methods()) {
                    if (method.methodName().equalsString(lookup.substring(dot + 1))) {
                        String call = lookup + method.methodType().stringValue();
                        if (!found.calls.contains(call)) {
                            calls.computeIfAbsent(call, k -> new TreeSet<>()).add(e.getKey() + BY_NAME);
                        }
                    }
                }
            }
            if (found.skipped != 0) System.err.println(e.getKey() + ": " + found.skipped + " unreadable classes");
            boolean uses = false;
            for (String ref : found.refs) {
                String owner = ref.split(" ")[1];
                if (found.ownClasses.contains(owner) || api.has(owner)) {
                    continue;
                }
                boolean inPaper = resolves(paper, ref) != Resolved.MISSING;
                (inPaper ? users : notInPaper)
                        .computeIfAbsent(ref, k -> new TreeSet<>())
                        .add(e.getKey() + (found.linked.contains(ref) ? "" : BY_NAME));
                uses |= inPaper;
            }
            if (uses) {
                using++;
            }
        }
        List<Map.Entry<String, Set<String>>> ranked = new ArrayList<>(users.entrySet());
        ranked.sort((a, b) -> b.getValue().size() != a.getValue().size()
                ? b.getValue().size() - a.getValue().size()
                : a.getKey().compareTo(b.getKey()));
        StringBuilder sb = new StringBuilder("# Paper internals that plugins use (scripts/InternalsScan.java scan, "
                + "scripts/internals-scan.sh): <plugins>\\t<kind> <ref>\\t<plugin names>; a name ending in "
                + BY_NAME + " only looks the class up by name (reflection, it can fall back).\n");
        for (var e : ranked) {
            sb.append(e.getValue().size())
                    .append('\t')
                    .append(e.getKey())
                    .append('\t')
                    .append(String.join(",", e.getValue()))
                    .append('\n');
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, sb);
        StringBuilder methods = new StringBuilder();
        calls.forEach((call, names) -> methods.append(names.size())
                .append('\t')
                .append(call)
                .append('\t')
                .append(String.join(",", names))
                .append('\n'));
        Files.writeString(out.resolveSibling("api-refs.tsv"), methods);
        System.out.printf(
                "%d plugin jars scanned, %d use Paper internals, %d references (%d more that Paper does not"
                        + " resolve: other versions)%n",
                jars, using, users.size(), notInPaper.size());
    }

    private static void readJar(InputStream in, Found found, boolean outer) throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        Map<String, byte[]> classes = new LinkedHashMap<>();
        for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
            String name = entry.getName();
            if (name.endsWith(".class") && !name.startsWith("META-INF/versions/")) {
                classes.put(name.substring(0, name.length() - 6), zip.readAllBytes());
            } else if (outer && name.endsWith(".jar")) {
                readJar(new ByteArrayInputStream(zip.readAllBytes()), found, false);
            }
        }
        found.ownClasses.addAll(classes.keySet());
        for (var e : classes.entrySet()) {
            boolean old = oldAdapter(e.getKey());
            try {
                readClass(ClassFile.of().parse(e.getValue()), found, old);
            } catch (IllegalArgumentException ex) {
                found.skipped++;
            }
        }
    }

    static boolean oldAdapter(String name) {
        Matcher m = OLD_ADAPTER.matcher(name);
        while (m.find()) {
            if (Integer.parseInt(m.group(1)) < 21) {
                return true;
            }
        }
        return false;
    }

    private static void readClass(ClassModel cm, Found found, boolean old) {
        boolean reflects = false;
        for (PoolEntry pe : cm.constantPool()) {
            if (pe instanceof MemberRefEntry member && member.tag() != PoolEntry.TAG_FIELDREF) {
                String type = member.owner().asInternalName();
                if (type.equals("java/lang/Class") && member.name().equalsString("getMethod")) reflects = true;
                if (apiOwner(type)) {
                    found.calls.add(type + "." + member.name().stringValue()
                            + member.type().stringValue());
                }
            }
            if (old) {
                continue;
            }
            switch (pe) {
                case ClassEntry c -> addClass(found, c.asInternalName(), true);
                case MemberRefEntry m -> {
                    String owner = m.owner().asInternalName();
                    if (internal(owner)) {
                        String kind = m.tag() == PoolEntry.TAG_FIELDREF ? "field" : "method";
                        String sep = kind.equals("field") ? ":" : "";
                        String ref = kind + " " + owner + " " + m.name().stringValue() + sep
                                + m.type().stringValue();
                        found.refs.add(ref);
                        found.linked.add(ref);
                    }
                }
                case StringEntry s -> reflected(s.stringValue(), found);
                case Utf8Entry u -> {
                    Matcher d = DESCRIPTOR_CLASS.matcher(u.stringValue());
                    while (d.find()) {
                        addClass(found, d.group(1), true);
                    }
                }
                default -> {}
            }
        }
        if (reflects) reflectedCalls(cm, found);
    }

    private static boolean apiOwner(String type) {
        return !type.startsWith(CRAFT)
                && (type.startsWith("org/bukkit/")
                        || type.startsWith("io/papermc/")
                        || type.startsWith("com/destroystokyo/")
                        || type.startsWith("net/kyori/")
                        || type.startsWith("org/spigotmc/"));
    }

    // Literal ApiType.class.getMethod("name", ...). Keep every overload as a candidate.
    private static void reflectedCalls(ClassModel cm, Found found) {
        for (MethodModel method : cm.methods()) {
            if (method.code().isEmpty()) continue;
            String owner = null;
            String lookup = null;
            for (var element : method.code().orElseThrow()) {
                if (element instanceof ConstantInstruction.LoadConstantInstruction load) {
                    if (load.constantEntry() instanceof StringEntry text && owner != null) {
                        lookup = owner + "." + text.stringValue();
                    }
                    owner = load.constantEntry() instanceof ClassEntry c && apiOwner(c.asInternalName())
                            ? c.asInternalName()
                            : null;
                } else if (element instanceof InvokeInstruction call) {
                    if (lookup != null
                            && call.owner().asInternalName().equals("java/lang/Class")
                            && call.name().equalsString("getMethod")) found.reflective.add(lookup);
                    lookup = null;
                    owner = null;
                }
            }
        }
    }

    private static void addClass(Found found, String name, boolean linked) {
        String n = name.replaceFirst("^\\[+L?", "").replaceFirst(";$", "");
        if (internal(n)) {
            found.refs.add("class " + n);
            if (linked) {
                found.linked.add("class " + n);
            }
        }
    }

    private static void reflected(String s, Found found) {
        Matcher m = REFLECTED.matcher(s);
        if (m.find()) {
            addClass(found, CRAFT + m.group(1).replace('.', '/'), false);
            return;
        }
        Matcher tail = REFLECTED_TAIL.matcher(s);
        if (tail.find()) {
            addClass(found, CRAFT + tail.group(1).replace('.', '/'), false);
            return;
        }
        Matcher paper = REFLECTED_PAPER.matcher(s);
        if (paper.find()) {
            addClass(found, paper.group(1).replace('.', '/'), false);
        }
    }

    static boolean internal(String name) {
        for (String p : INTERNAL) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------------------------ resolve

    enum Resolved {
        OK,
        THROWS,
        MISSING
    }

    static Resolved resolves(ClassPath cp, String ref) {
        String[] p = ref.split(" ");
        if (p[0].equals("class")) {
            return cp.has(p[1]) ? Resolved.OK : Resolved.MISSING;
        }
        if (cp.generatedEntity(p[1]) && p[2].startsWith("getHandle()Lnet/minecraft/")) {
            // the generated entity class declares getHandle() with the type of the entity's mirror
            return Resolved.OK;
        }
        if (p[0].equals("field")) {
            int c = p[2].indexOf(':');
            return field(cp, p[1], p[2].substring(0, c), p[2].substring(c + 1), new HashSet<>());
        }
        int c = p[2].indexOf('(');
        return method(cp, p[1], p[2].substring(0, c), p[2].substring(c));
    }

    private static Resolved field(ClassPath cp, String owner, String name, String desc, Set<String> seen) {
        ClassModel cm = cp.get(owner);
        if (cm == null || !seen.add(owner)) {
            return Resolved.MISSING;
        }
        for (FieldModel f : cm.fields()) {
            if (f.fieldName().stringValue().equals(name)
                    && f.fieldType().stringValue().equals(desc)) {
                return Resolved.OK;
            }
        }
        for (ClassEntry i : cm.interfaces()) {
            if (field(cp, i.asInternalName(), name, desc, seen) == Resolved.OK) {
                return Resolved.OK;
            }
        }
        return cm.superclass().isPresent()
                ? field(cp, cm.superclass().get().asInternalName(), name, desc, seen)
                : Resolved.MISSING;
    }

    /** Superclasses first, then every superinterface (JVM method resolution, JVMS 5.4.3.3/4). */
    private static Resolved method(ClassPath cp, String owner, String name, String desc) {
        if (cp.get(owner) == null) {
            return Resolved.MISSING;
        }
        Deque<String> interfaces = new ArrayDeque<>();
        for (String c = owner; c != null; ) {
            ClassModel cm = cp.get(c);
            if (cm == null) {
                break;
            }
            Resolved r = declared(cm, name, desc);
            if (r != null) {
                return r;
            }
            cm.interfaces().forEach(i -> interfaces.add(i.asInternalName()));
            c = cm.superclass().map(ClassEntry::asInternalName).orElse(null);
        }
        Set<String> seen = new HashSet<>();
        while (!interfaces.isEmpty()) {
            String i = interfaces.poll();
            ClassModel cm = seen.add(i) ? cp.get(i) : null;
            if (cm != null) {
                Resolved r = declared(cm, name, desc);
                if (r != null) {
                    return r;
                }
                cm.interfaces().forEach(x -> interfaces.add(x.asInternalName()));
            }
        }
        return Resolved.MISSING;
    }

    private static Resolved declared(ClassModel cm, String name, String desc) {
        for (MethodModel m : cm.methods()) {
            if (m.methodName().stringValue().equals(name)
                    && m.methodType().stringValue().equals(desc)) {
                if (m.flags().has(AccessFlag.ABSTRACT) || m.flags().has(AccessFlag.NATIVE)) {
                    return Resolved.OK;
                }
                CodeModel code = m.code().orElse(null);
                return code == null || code.elementStream().anyMatch(e -> e instanceof ReturnInstruction)
                        ? Resolved.OK
                        : Resolved.THROWS;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------ check

    private static int check(Path refsFile, Path gapsFile, ClassPath layer, Path report) throws IOException {
        Map<String, String> known = new LinkedHashMap<>();
        for (String line : Files.readAllLines(gapsFile)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                int bar = line.indexOf('|');
                known.put(
                        line.substring(0, bar).strip(), line.substring(bar + 1).strip());
            }
        }
        List<String[]> rows = new ArrayList<>();
        for (String line : Files.readAllLines(refsFile)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                rows.add(line.split("\t", -1));
            }
        }
        Set<String> knownStillMissing = new HashSet<>();
        Set<String> knownReferenced = new HashSet<>();
        List<String> unknown = new ArrayList<>();
        StringBuilder gaps = new StringBuilder();
        int covered = 0;
        long uses = 0;
        long coveredUses = 0;
        for (String[] r : rows) {
            int n = Integer.parseInt(r[0]);
            String ref = r[1];
            uses += n;
            String gap = knownGap(known, ref);
            if (gap != null) {
                knownReferenced.add(gap);
            }
            Resolved res = resolves(layer, ref);
            if (res == Resolved.OK) {
                covered++;
                coveredUses += n;
                continue;
            }
            if (gap != null) {
                knownStillMissing.add(gap);
                if (known.get(gap).startsWith(RUNTIME)) {
                    covered++;
                    coveredUses += n;
                    continue;
                }
            } else {
                unknown.add(n + "\t" + ref);
            }
            gaps.append("| ")
                    .append(n)
                    .append(" | `")
                    .append(ref)
                    .append("` | ")
                    .append(res == Resolved.THROWS ? "throws" : "missing")
                    .append(" | ")
                    .append(gap == null ? "**not listed**" : known.get(gap))
                    .append(" | ")
                    .append(r.length > 2 ? r[2].replace(",", ", ") : "")
                    .append(" |\n");
        }
        List<String> stale = new ArrayList<>();
        for (String k : known.keySet()) {
            if (knownReferenced.contains(k) && !knownStillMissing.contains(k)) {
                stale.add(k);
            }
        }
        String md = "# Paper internals that plugins use\n\n" + rows.size() + " references (" + uses
                + " plugin uses); the layer has " + covered + " (" + coveredUses + " uses).\n\n"
                + "| Plugins | Reference | Layer | Known gap | Used by (" + BY_NAME + ": by name only) |\n"
                + "|---|---|---|---|---|\n" + gaps;
        Files.createDirectories(report.toAbsolutePath().getParent());
        Files.writeString(report, md);
        System.out.printf(
                "%d references, %d plugin uses: the layer has %d (%d uses), %d known gaps%n",
                rows.size(), uses, covered, coveredUses, rows.size() - covered - unknown.size());
        Files.writeString(report.resolveSibling("missing.tsv"), String.join("\n", unknown) + "\n");
        for (String u : unknown) {
            System.out.println("missing and not a known gap (scripts/internals-gaps.txt): " + u);
        }
        for (String s : stale) {
            System.out.println("known gap the layer has now, remove it from scripts/internals-gaps.txt: " + s);
        }
        return unknown.isEmpty() && stale.isEmpty() ? 0 : 1;
    }

    private static String knownGap(Map<String, String> known, String ref) {
        if (known.containsKey(ref)) {
            return ref;
        }
        String[] p = ref.split(" ");
        String cls = "class " + p[1];
        return known.containsKey(cls) ? cls : null;
    }

    // ------------------------------------------------------------------------------------ classes

    /**
     * Classes by internal name from folders and jars, then the JDK; parsed once. The layer's
     * classes (check) also have the classes it generates at run time (org.openbukkit.Impl): the
     * server's CraftServer (a subclass of CraftServerBase) and in NMS mode the CraftBukkit entity
     * classes Craft&lt;interface&gt; of the API's entity interfaces (a subclass of the layer's entity
     * classes that implements the interface, defined once such an entity exists), and the classes
     * its loader builds whole (PaperMemberTable.classes()).
     */
    static final class ClassPath {
        private final boolean layer;
        private final List<Path> dirs = new ArrayList<>();
        private final List<JarFile> jars = new ArrayList<>();
        private final Map<String, ClassModel> parsed = new HashMap<>();
        private final Set<String> absent = new HashSet<>();

        ClassPath(String cp) throws IOException {
            this(cp, false);
        }

        ClassPath(String cp, boolean layer) throws IOException {
            this.layer = layer;
            for (String e : cp.split(":")) {
                if (e.isEmpty()) {
                    continue;
                }
                Path p = Path.of(e);
                if (Files.isDirectory(p)) {
                    dirs.add(p);
                } else if (Files.isRegularFile(p)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }

        boolean has(String name) {
            return get(name) != null;
        }

        ClassModel get(String name) {
            ClassModel cm = parsed.get(name);
            if (cm != null || absent.contains(name)) {
                return cm;
            }
            try {
                // the generated server class wins over the offline self test's stand-in (nms/test)
                byte[] bytes = layer && name.equals(CRAFT + "CraftServer") ? null : bytes(name + ".class");
                if (bytes == null && layer) {
                    bytes = generated(name);
                }
                cm = bytes == null ? null : ClassFile.of().parse(bytes);
            } catch (IOException | IllegalArgumentException e) {
                cm = null;
            }
            if (cm == null) {
                absent.add(name);
            } else {
                parsed.put(name, cm);
            }
            return cm;
        }

        boolean generatedEntity(String name) {
            return layer && name.startsWith(ENTITY) && entityApi(name) != null;
        }

        /** The generated classes whose name is not {@code Craft<API interface>} (as the layer's CraftEntities). */
        private static final Map<String, String> RENAMED = Map.ofEntries(
                Map.entry("CraftMinecartChest", "minecart/StorageMinecart"),
                Map.entry("CraftMinecartCommand", "minecart/CommandMinecart"),
                Map.entry("CraftMinecartHopper", "minecart/HopperMinecart"),
                Map.entry("CraftMinecartFurnace", "minecart/PoweredMinecart"),
                Map.entry("CraftMinecartMobSpawner", "minecart/SpawnerMinecart"),
                Map.entry("CraftMinecartRideable", "minecart/RideableMinecart"),
                Map.entry("CraftMinecartTNT", "minecart/ExplosiveMinecart"),
                Map.entry("CraftLeash", "LeashHitch"),
                Map.entry("CraftThrownLingeringPotion", "LingeringPotion"),
                Map.entry("CraftThrownSplashPotion", "SplashPotion"),
                Map.entry("CraftVillagerZombie", "ZombieVillager"));

        private String entityApi(String name) {
            if (!name.startsWith(ENTITY + "Craft") || name.indexOf('$') >= 0) {
                return null;
            }
            String simple = name.substring(ENTITY.length());
            String api = "org/bukkit/entity/" + RENAMED.getOrDefault(simple, simple.substring("Craft".length()));
            try {
                return bytes(api + ".class") != null ? api : null;
            } catch (IOException e) {
                return null;
            }
        }

        private byte[] generated(String name) {
            String parent;
            List<java.lang.constant.ClassDesc> interfaces = new ArrayList<>();
            if (name.equals(CRAFT + "CraftServer")) {
                parent = CRAFT + "CraftServerBase";
            } else if (generatedEntity(name)) {
                String api = entityApi(name);
                parent = extendsInterface(api, "org/bukkit/entity/LivingEntity", new HashSet<>())
                        ? ENTITY + "CraftLivingEntity"
                        : "org/openbukkit/VEntity";
                interfaces.add(java.lang.constant.ClassDesc.ofInternalName(api));
            } else {
                var whole = wholeClasses().get(name);
                return whole == null ? null : whole.get();
            }
            return ClassFile.of()
                    .build(
                            java.lang.constant.ClassDesc.ofInternalName(name),
                            cb -> cb.withSuperclass(java.lang.constant.ClassDesc.ofInternalName(parent))
                                    .withInterfaceSymbols(interfaces));
        }

        private Map<String, java.util.function.Supplier<byte[]>> whole;

        @SuppressWarnings("unchecked")
        private Map<String, java.util.function.Supplier<byte[]>> wholeClasses() {
            if (whole == null) {
                try {
                    List<java.net.URL> urls = new ArrayList<>();
                    for (Path d : dirs) {
                        urls.add(d.toUri().toURL());
                    }
                    var loader = new java.net.URLClassLoader(
                            urls.toArray(java.net.URL[]::new), ClassLoader.getPlatformClassLoader());
                    var classes = loader.loadClass("org.openbukkit.nms.boot.PaperMemberTable")
                            .getDeclaredMethod("classes");
                    classes.setAccessible(true);
                    whole = (Map<String, java.util.function.Supplier<byte[]>>) classes.invoke(null);
                } catch (IOException | ReflectiveOperationException e) {
                    throw new IllegalStateException("the classes the layer's loader builds", e);
                }
            }
            return whole;
        }

        private boolean extendsInterface(String c, String target, Set<String> seen) {
            if (c.equals(target)) {
                return true;
            }
            ClassModel cm = seen.add(c) ? get(c) : null;
            if (cm != null) {
                for (ClassEntry i : cm.interfaces()) {
                    if (extendsInterface(i.asInternalName(), target, seen)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private byte[] bytes(String file) throws IOException {
            for (Path d : dirs) {
                Path p = d.resolve(file);
                if (Files.isRegularFile(p)) {
                    return Files.readAllBytes(p);
                }
            }
            for (JarFile j : jars) {
                ZipEntry e = j.getEntry(file);
                if (e != null) {
                    try (InputStream in = j.getInputStream(e)) {
                        return in.readAllBytes();
                    }
                }
            }
            if (file.startsWith("java/") || file.startsWith("javax/") || file.startsWith("jdk/")) {
                try (InputStream in = ClassLoader.getSystemResourceAsStream(file)) {
                    return in == null ? null : in.readAllBytes();
                }
            }
            return null;
        }
    }
}
