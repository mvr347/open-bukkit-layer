// SPDX-License-Identifier: Apache-2.0
// Paper's additions to Mojang's classes: NMS mode loads Mojang's own server classes, so every
// class, method and field Paper's server adds to net.minecraft (getBukkitEntity(),
// ServerGamePacketListenerImpl.internalTeleport(Location), ...) is missing there unless the layer
// adds it (org.openbukkit.nms.boot.MojangLoader, ADDITIONS); a plugin that calls one gets
// NoSuchMethodError. From the class files alone (signatures only, nothing is loaded from either
// server), it compares Paper's server jar with Mojang's of the same version and checks that
//   1. every addition a plugin can link to (not private, not synthetic) is either built by the
//      layer or listed as open in <list> (a new Paper version shows its new additions here);
//   2. the list names only additions the layer does not build (it only shrinks);
//   3. every member the layer adds to a Mojang class is one Paper has (same descriptor), so a
//      changed Paper signature does not go unnoticed;
//   4. every method and field the added members' code uses exists (Mojang's, the layer's
//      additions, the nms module's own classes such as PaperMembers), so a wrong descriptor fails
//      here instead of in a plugin's call.
// Usage: java scripts/PaperAdditions.java <Paper server jar> <Mojang server jar> <nms classes> <list> [--write]
//        java scripts/PaperAdditions.java <Paper server jar> <Mojang server jar> <nms classes> --scan <plugin jar>...
// --write writes the list from the current differences; --scan prints the additions the given
// plugin jars (and jars nested in them) refer to, most used first, and whether the layer builds them.

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class PaperAdditions {
    record Type(
            String name,
            String superName,
            List<String> interfaces,
            Map<String, Integer> methods,
            Map<String, Integer> fields) {}

    static final String MC = "net/minecraft/";

    /**
     * Members the layer adds that Paper does not have, on purpose: older Paper members that
     * plugins still use (TabTPS reads tickTimes*, Floodgate calls callPlayerPreLoginEvents and
     * startClientVerification, VoxelBench raises spigotConfig.maxTntTicksPerTick), the fields behind Paper's Starlight
     * getters and Mojang members of the previous version that plugins built for it call (eco's RegistryOps.create,
     * InteractiveChat's TagValueInput.create with a HolderLookup.Provider).
     */
    static final Set<String> KEPT = Set.of(
            "method net/minecraft/resources/RegistryOps create(Lcom/mojang/serialization/DynamicOps;"
                    + "Lnet/minecraft/core/HolderLookup$Provider;)Lnet/minecraft/resources/RegistryOps;",
            "field net/minecraft/world/level/Level spigotConfig:Lorg/spigotmc/SpigotWorldConfig;",
            "field net/minecraft/server/MinecraftServer tickTimes5s:Lca/spottedleaf/moonrise/common/time/TickData;",
            "field net/minecraft/server/MinecraftServer tickTimes15s:Lca/spottedleaf/moonrise/common/time/TickData;",
            "field net/minecraft/server/MinecraftServer tickTimes1m:Lca/spottedleaf/moonrise/common/time/TickData;",
            "field net/minecraft/world/level/chunk/ChunkAccess starlight$blockEmptinessMap:[Z",
            "field net/minecraft/world/level/chunk/ChunkAccess starlight$skyEmptinessMap:[Z",
            "field net/minecraft/world/level/chunk/ChunkAccess starlight$blockNibbles:"
                    + "[Lca/spottedleaf/moonrise/patches/starlight/light/SWMRNibbleArray;",
            "field net/minecraft/world/level/chunk/ChunkAccess starlight$skyNibbles:"
                    + "[Lca/spottedleaf/moonrise/patches/starlight/light/SWMRNibbleArray;",
            "method net/minecraft/server/network/ServerLoginPacketListenerImpl"
                    + " callPlayerPreLoginEvents(Lcom/mojang/authlib/GameProfile;)V",
            "method net/minecraft/server/network/ServerLoginPacketListenerImpl"
                    + " startClientVerification(Lcom/mojang/authlib/GameProfile;)V",
            "method net/minecraft/world/entity/LivingEntity"
                    + " getBukkitLivingEntity()Lorg/bukkit/craftbukkit/entity/CraftLivingEntity;",
            "method net/minecraft/world/level/storage/TagValueInput create(Lnet/minecraft/util/ProblemReporter;"
                    + "Lnet/minecraft/core/HolderLookup$Provider;Lnet/minecraft/nbt/CompoundTag;)"
                    + "Lnet/minecraft/world/level/storage/ValueInput;");

    public static void main(String[] args) throws Exception {
        var paperJar = java.util.concurrent.CompletableFuture.supplyAsync(() -> readJarUnchecked(args[0]));
        Map<String, Type> mojang = readJar(args[1]);
        Map<String, Type> paper = paperJar.join();
        Set<String> built = built(Path.of(args[2]));
        if (args[3].equals("--scan")) {
            scan(paper, mojang, built, List.of(args).subList(4, args.length));
            return;
        }
        Set<String> additions = additions(paper, mojang);
        Path list = Path.of(args[3]);
        TreeSet<String> open = new TreeSet<>();
        for (String a : additions) {
            if (!isBuilt(a, built, mojang)) {
                open.add(a);
            }
        }
        if (args.length > 4 && args[4].equals("--write")) {
            List<String> lines = new ArrayList<>(List.of(
                    "# Paper's additions to Mojang's classes that NMS mode does not build yet"
                            + " (scripts/PaperAdditions.java).",
                    "# One per line: class <name> | method <owner> <name><descriptor> | field <owner>"
                            + " <name>:<descriptor>."));
            lines.addAll(open);
            Files.write(list, lines);
            System.out.println("wrote " + list + ": " + open.size() + " open of " + additions.size() + " additions");
            return;
        }
        Set<String> listed = new TreeSet<>();
        for (String line : Files.readAllLines(list)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                listed.add(line.strip());
            }
        }
        List<String> errors = new ArrayList<>();
        for (String a : open) {
            if (!listed.contains(a)) {
                errors.add("Paper adds, the layer neither builds nor lists as open: " + a);
            }
        }
        for (String l : listed) {
            if (!open.contains(l)) {
                errors.add((additions.contains(l)
                                ? "built by the layer, still listed as open: "
                                : "listed, but not a Paper addition (anymore): ")
                        + l);
            }
        }
        for (String b : built) {
            String[] parts = b.split(" ", 3);
            if (parts[0].equals("class")) {
                if (!additions.contains(b)) {
                    errors.add("the layer adds a class Paper does not have: " + b);
                }
                continue;
            }
            if (!additions.contains(b)
                    && !mojangHas(mojang, b)
                    && !parts[2].startsWith("openbukkit")
                    && !KEPT.contains(b)
                    && declaring(paper, parts[1], parts[2], parts[0].equals("field")) == null) {
                errors.add("the layer adds a member Paper does not have (changed signature?): " + b);
            }
        }
        for (String r : references(Path.of(args[2]))) {
            String problem = missing(r, built, mojang, Path.of(args[2]));
            if (problem != null) {
                errors.add("an added member uses " + problem + ": " + r);
            }
        }
        if (!errors.isEmpty()) {
            errors.forEach(System.err::println);
            System.err.println(errors.size() + " problem(s); after building or on purpose: --write updates " + list);
            System.exit(1);
        }
        System.out.println("Paper additions: " + (additions.size() - open.size()) + " built, " + open.size() + " open");
    }

    /** What the layer adds (MojangLoader.added()); members of an existing name that it wraps are no additions. */
    static Set<String> built(Path nmsClasses) throws Exception {
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {nmsClasses.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            @SuppressWarnings("unchecked")
            Set<String> added = (Set<String>) loader.loadClass("org.openbukkit.nms.boot.MojangLoader")
                    .getMethod("added")
                    .invoke(null);
            return added;
        }
    }

    /** The methods and fields the added members use (MojangLoader.references()). */
    static Set<String> references(Path nmsClasses) throws Exception {
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {nmsClasses.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            @SuppressWarnings("unchecked")
            Set<String> refs = (Set<String>) loader.loadClass("org.openbukkit.nms.boot.MojangLoader")
                    .getMethod("references")
                    .invoke(null);
            return refs;
        }
    }

    /**
     * Why a method or field an added member uses does not exist (null when it does): Mojang's
     * (through the hierarchy) or added by the layer; the nms module's own classes from their
     * class files. Others (the JDK, the Bukkit API, libraries, CraftBukkit) are not checked.
     */
    static String missing(String ref, Set<String> built, Map<String, Type> mojang, Path nmsClasses) throws IOException {
        String[] p = ref.split(" ", 3);
        boolean field = p[0].equals("field");
        if (p[2].startsWith("openbukkit$")) {
            // a Mojang method the layer renamed to wrap it
            p[2] = p[2].substring("openbukkit$".length());
            ref = p[0] + " " + p[1] + " " + p[2];
        }
        if (mojang.containsKey(p[1])) {
            return declaring(mojang, p[1], p[2], field) != null || isBuilt(ref, built, mojang)
                    ? null
                    : "a missing member";
        }
        if (built.contains("class " + p[1])) {
            // a class the layer builds whole: its members are its own
            return null;
        }
        Path file = nmsClasses.resolve(p[1] + ".class");
        if (!Files.exists(file)) {
            return p[1].startsWith(MC) || p[1].startsWith("org/openbukkit/") ? "a missing class" : null;
        }
        ClassModel m = ClassFile.of().parse(Files.readAllBytes(file));
        boolean found = field
                ? m.fields().stream()
                        .anyMatch(x -> (x.fieldName().stringValue() + ":"
                                        + x.fieldType().stringValue())
                                .equals(p[2]))
                : m.methods().stream()
                        .anyMatch(x ->
                                (x.methodName().stringValue() + x.methodType().stringValue()).equals(p[2]));
        return found ? null : "a missing member";
    }

    /**
     * Whether the layer builds an addition: on its class or, as the JVM resolves a call or field
     * access, on one of its supertypes in Mojang's hierarchy ({@code Container.getContents()}
     * serves {@code ChestBlockEntity.getContents()}).
     */
    static boolean isBuilt(String addition, Set<String> built, Map<String, Type> mojang) {
        String[] p = addition.split(" ", 3);
        if (p[0].equals("class")) {
            return built.contains(addition);
        }
        Deque<String> queue = new ArrayDeque<>(List.of(p[1]));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) {
                continue;
            }
            if (built.contains(p[0] + " " + name + " " + p[2])) {
                return true;
            }
            Type t = mojang.get(name);
            if (t != null && !p[2].startsWith("<init>")) {
                if (t.superName != null) {
                    queue.add(t.superName);
                }
                queue.addAll(t.interfaces);
            }
        }
        return false;
    }

    static boolean mojangHas(Map<String, Type> mojang, String member) {
        String[] p = member.split(" ", 3);
        Type t = mojang.get(p[1]);
        if (t == null) {
            return false;
        }
        return p[0].equals("method") ? t.methods.containsKey(p[2]) : t.fields.containsKey(p[2]);
    }

    /** Paper's linkable additions to net.minecraft: new classes, and new members of Mojang's classes. */
    static Set<String> additions(Map<String, Type> paper, Map<String, Type> mojang) {
        Set<String> out = new TreeSet<>();
        for (Type p : paper.values()) {
            if (!p.name.startsWith(MC)) {
                continue;
            }
            Type m = mojang.get(p.name);
            if (m == null) {
                out.add("class " + p.name);
                continue;
            }
            p.methods.forEach((key, flags) -> {
                if (!m.methods.containsKey(key) && linkable(flags) && !key.startsWith("lambda$")) {
                    out.add("method " + p.name + " " + key);
                }
            });
            p.fields.forEach((key, flags) -> {
                if (!m.fields.containsKey(key) && linkable(flags)) {
                    out.add("field " + p.name + " " + key);
                }
            });
        }
        return out;
    }

    static boolean linkable(int flags) {
        return (flags & (ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC)) == 0;
    }

    /** The additions the plugins refer to (resolved through Paper's class hierarchy), with the plugins. */
    static void scan(Map<String, Type> paper, Map<String, Type> mojang, Set<String> built, List<String> jars)
            throws IOException {
        Map<String, Set<String>> uses = new TreeMap<>();
        for (String jar : jars) {
            String plugin = Path.of(jar).getFileName().toString();
            try (InputStream in = Files.newInputStream(Path.of(jar))) {
                scanZip(in, plugin, 0, paper, mojang, uses);
            }
        }
        List<Map.Entry<String, Set<String>>> sorted = new ArrayList<>(uses.entrySet());
        sorted.sort((a, b) -> b.getValue().size() - a.getValue().size());
        int open = 0;
        for (var e : sorted) {
            boolean done = isBuilt(e.getKey(), built, mojang);
            open += done ? 0 : 1;
            System.out.println(e.getValue().size() + "\t" + (done ? "built" : "OPEN") + "\t" + e.getKey() + "\t"
                    + String.join(",", e.getValue()));
        }
        System.out.println(uses.size() + " additions referred to, " + open + " open");
    }

    static void scanZip(
            InputStream in,
            String plugin,
            int depth,
            Map<String, Type> paper,
            Map<String, Type> mojang,
            Map<String, Set<String>> uses)
            throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
            if (e.getName().endsWith(".class")) {
                scanClass(zip.readAllBytes(), plugin, paper, mojang, uses);
            } else if (e.getName().endsWith(".jar") && depth < 3) {
                scanZip(new ByteArrayInputStream(zip.readAllBytes()), plugin, depth + 1, paper, mojang, uses);
            }
        }
    }

    static void scanClass(
            byte[] bytes,
            String plugin,
            Map<String, Type> paper,
            Map<String, Type> mojang,
            Map<String, Set<String>> uses) {
        ClassModel model;
        try {
            model = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException e) {
            return;
        }
        for (PoolEntry entry : model.constantPool()) {
            if (entry instanceof MemberRefEntry ref
                    && ref.owner().asInternalName().startsWith(MC)) {
                boolean field = ref instanceof FieldRefEntry;
                String key = ref.name().stringValue()
                        + (field ? ":" : "")
                        + ref.type().stringValue();
                String owner = declaring(paper, ref.owner().asInternalName(), key, field);
                if (owner != null
                        && declaring(mojang, ref.owner().asInternalName(), key, field) == null
                        && linkable((field ? paper.get(owner).fields : paper.get(owner).methods).get(key))) {
                    uses.computeIfAbsent((field ? "field " : "method ") + owner + " " + key, k -> new TreeSet<>())
                            .add(plugin);
                }
            } else if (entry instanceof ClassEntry c
                    && c.asInternalName().startsWith(MC)
                    && paper.containsKey(c.asInternalName())
                    && !mojang.containsKey(c.asInternalName())) {
                uses.computeIfAbsent("class " + c.asInternalName(), k -> new TreeSet<>())
                        .add(plugin);
            }
        }
    }

    /** The class that declares {@code key}, searched from {@code owner} through its supertypes. */
    static String declaring(Map<String, Type> types, String owner, String key, boolean field) {
        Deque<String> queue = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String name = queue.poll();
            Type t = types.get(name);
            if (t == null || !seen.add(name)) {
                continue;
            }
            if ((field ? t.fields : t.methods).containsKey(key)) {
                return name;
            }
            if (t.superName != null) {
                queue.add(t.superName);
            }
            queue.addAll(t.interfaces);
        }
        return null;
    }

    static Map<String, Type> readJarUnchecked(String jar) {
        try {
            return readJar(jar);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The classes of net.minecraft in a jar (the others are no part of the comparison), parsed in parallel. */
    static Map<String, Type> readJar(String jar) throws IOException {
        List<byte[]> classes = new ArrayList<>();
        try (JarFile file = new JarFile(jar)) {
            for (var e : Collections.list(file.entries())) {
                if (e.getName().startsWith(MC) && e.getName().endsWith(".class")) {
                    try (InputStream in = file.getInputStream(e)) {
                        classes.add(in.readAllBytes());
                    }
                }
            }
        }
        Map<String, Type> out = new java.util.concurrent.ConcurrentHashMap<>();
        classes.parallelStream().forEach(bytes -> {
            ClassModel m = ClassFile.of().parse(bytes);
            Map<String, Integer> methods = new HashMap<>();
            Map<String, Integer> fields = new HashMap<>();
            m.methods()
                    .forEach(x -> methods.put(
                            x.methodName().stringValue() + x.methodType().stringValue(),
                            x.flags().flagsMask()));
            m.fields()
                    .forEach(x -> fields.put(
                            x.fieldName().stringValue() + ":" + x.fieldType().stringValue(),
                            x.flags().flagsMask()));
            out.put(
                    m.thisClass().asInternalName(),
                    new Type(
                            m.thisClass().asInternalName(),
                            m.superclass().map(ClassEntry::asInternalName).orElse(null),
                            m.interfaces().stream()
                                    .map(ClassEntry::asInternalName)
                                    .toList(),
                            methods,
                            fields));
        });
        return out;
    }
}
