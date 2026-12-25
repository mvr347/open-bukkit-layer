// SPDX-License-Identifier: Apache-2.0
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/**
 * Checks the layer's table of Paper's refusals off its main thread ({@code
 * org.openbukkit.PaperRefusals}) against the pinned Paper server: every place where Paper's code
 * throws on a thread that is not its main thread ({@code AsyncCatcher.catchOp}, {@code
 * TickThread.ensureTickThread} and the methods that pass their reason on to them) is in the
 * table with its reason, and nothing else is; and the blocks whose placement does not reach the
 * check of {@code BlockBehaviour.onPlace} are the table's. Fails with the differences.
 *
 * <p>{@code scan <Paper's server jar> <class path of Mojang's server> <out>} writes what the pinned
 * Paper has (Mojang's block registry gives block id to class); {@code check <scan> <class path of
 * the layer>} compares the layer's table with it.
 */
public final class PaperRefusalScan {
    private static final String BLOCKS = "blocks: ";
    private static final String CATCH_OP = "org/spigotmc/AsyncCatcher.catchOp";
    private static final String TICK_THREAD = "ca/spottedleaf/moonrise/common/util/TickThread.ensureTickThread";
    private static final String BEHAVIOUR = "net/minecraft/world/level/block/state/BlockBehaviour";
    private static final String ON_PLACE = "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;Z)V";

    public static void main(String[] args) throws Exception {
        if (args.length == 4 && args[0].equals("scan")) {
            scan(Path.of(args[1]), args[2], Path.of(args[3]));
        } else if (args.length == 3 && args[0].equals("check")) {
            check(Path.of(args[1]), args[2]);
        } else {
            System.err.println("usage: scan <paper jar> <mojang class path> <out> | check <scan> <layer class path>");
            System.exit(2);
        }
    }

    /** Writes the pinned Paper's check sites, one a line, then the blocks placed without the check. */
    private static void scan(Path paper, String mojang, Path out) throws Exception {
        Map<String, ClassModel> classes = classes(paper);
        List<String> lines = new ArrayList<>(sites(classes));
        lines.add(BLOCKS + String.join(" ", placedWithoutCheck(classes, blockClasses(mojang))));
        Files.write(out, lines);
    }

    private static void check(Path scan, String layerClassPath) throws Exception {
        Set<String> sites = new TreeSet<>();
        Set<String> blocks = new TreeSet<>();
        for (String line : Files.readAllLines(scan)) {
            if (line.startsWith(BLOCKS)) {
                blocks.addAll(List.of(line.substring(BLOCKS.length()).split(" ")));
            } else {
                sites.add(line);
            }
        }
        List<URL> urls = new ArrayList<>();
        for (String entry : layerClassPath.split(":"))
            urls.add(Path.of(entry).toUri().toURL());
        try (var layer = new URLClassLoader(urls.toArray(URL[]::new))) {
            Class<?> table = Class.forName("org.openbukkit.PaperRefusals", true, layer);
            var sitesOf = table.getDeclaredMethod("sites");
            var blocksOf = table.getDeclaredMethod("placedWithoutCheck");
            sitesOf.setAccessible(true);
            blocksOf.setAccessible(true);
            Set<String> listed = new TreeSet<>();
            for (String[] site : (String[][]) sitesOf.invoke(null)) {
                listed.add(site[0] + "\t" + site[1]);
            }
            @SuppressWarnings("unchecked")
            Set<String> listedBlocks = new TreeSet<>((Set<String>) blocksOf.invoke(null));
            List<String> problems = new ArrayList<>();
            diff(problems, "check site", sites, listed);
            diff(problems, "block placed without the onPlace check", blocks, listedBlocks);
            if (!problems.isEmpty()) {
                problems.forEach(System.out::println);
                System.out.println("PaperRefusals differs from the pinned Paper (nms/paper.txt): "
                        + "refuse there as Paper does or say why not, then list the site");
                System.exit(1);
            }
            System.out.println(sites.size() + " check sites and " + blocks.size() + " blocks as Paper's");
        }
    }

    private static void diff(List<String> problems, String what, Set<String> paper, Set<String> listed) {
        for (String s : paper) if (!listed.contains(s)) problems.add("missing " + what + ": " + s);
        for (String s : listed) if (!paper.contains(s)) problems.add("not in Paper, " + what + ": " + s);
    }

    private static Map<String, ClassModel> classes(Path jar) throws IOException {
        Map<String, ClassModel> out = new HashMap<>();
        try (var zip = new ZipFile(jar.toFile())) {
            for (var e : Collections.list(zip.entries())) {
                if (e.getName().endsWith(".class") && !e.getName().startsWith("META-INF/")) {
                    ClassModel cm = ClassFile.of().parse(zip.getInputStream(e).readAllBytes());
                    out.put(cm.thisClass().asInternalName(), cm);
                }
            }
        }
        return out;
    }

    /**
     * Every check site as "class.method TAB reason": the reason is the string constant the
     * check gets, or the pattern of the string it builds ({} for each part it adds).
     */
    private static Set<String> sites(Map<String, ClassModel> classes) {
        // Methods that hand a parameter on to a check: calls to them with a constant are sites.
        Set<String> checks = new HashSet<>(Set.of(CATCH_OP, TICK_THREAD));
        Set<String> sites = new TreeSet<>();
        for (int round = 0; round < 3; round++) {
            Set<String> wrappers = new HashSet<>();
            for (ClassModel cm : classes.values()) {
                for (var m : cm.methods()) {
                    if (m.code().isEmpty()) continue;
                    String reason = null;
                    boolean fromParameter = false;
                    for (var el : m.code().get()) {
                        if (el instanceof InvokeInstruction inv) {
                            String target = inv.owner().asInternalName() + "."
                                    + inv.name().stringValue();
                            if (checks.contains(target)
                                    || checks.contains(inv.name().stringValue()
                                            + inv.type().stringValue())) {
                                if (reason != null) {
                                    sites.add(cm.thisClass().asInternalName().replace('/', '.') + "."
                                            + m.methodName().stringValue() + "\t" + reason);
                                } else if (fromParameter) {
                                    wrappers.add(m.methodName().stringValue()
                                            + m.methodType().stringValue());
                                } else {
                                    sites.add(cm.thisClass().asInternalName().replace('/', '.') + "."
                                            + m.methodName().stringValue() + "\t(computed)");
                                }
                            }
                            reason = null;
                            fromParameter = false;
                        } else if (el instanceof ConstantInstruction.LoadConstantInstruction c) {
                            reason = c.constantValue() instanceof String s ? s : null;
                            fromParameter = false;
                        } else if (el instanceof InvokeDynamicInstruction indy) {
                            reason = indy.bootstrapArgs().isEmpty()
                                    ? null
                                    : String.valueOf(indy.bootstrapArgs().getFirst())
                                            .replace("\u0001", "{}");
                            fromParameter = false;
                        } else if (el instanceof LoadInstruction load && load.typeKind() == TypeKind.REFERENCE) {
                            fromParameter = load.slot() <= m.methodTypeSymbol().parameterCount();
                            reason = null;
                        }
                    }
                }
            }
            // A wrapper is known by name and descriptor: its overrides and callers are found too.
            if (!checks.addAll(wrappers)) break;
        }
        return sites;
    }

    /** Block id to class name of Mojang's block registry. */
    private static Map<String, String> blockClasses(String classPath) throws Exception {
        List<URL> urls = new ArrayList<>();
        for (String entry : classPath.split(":")) {
            if (!entry.isEmpty()) urls.add(Path.of(entry).toUri().toURL());
        }
        Map<String, String> out = new HashMap<>();
        // Left open: Mojang's logging keeps loading its classes until the end.
        var mojang = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
        // Mojang's logging finds its configuration through the context class loader.
        Thread.currentThread().setContextClassLoader(mojang);
        Class.forName("net.minecraft.SharedConstants", true, mojang)
                .getMethod("tryDetectVersion")
                .invoke(null);
        Class.forName("net.minecraft.server.Bootstrap", true, mojang)
                .getMethod("bootStrap")
                .invoke(null);
        Object registry = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, mojang)
                .getField("BLOCK")
                .get(null);
        var key = registry.getClass().getMethod("getKey", Object.class);
        for (Object block : (Iterable<?>) registry) {
            out.put(
                    String.valueOf(key.invoke(registry, block)),
                    block.getClass().getName().replace('.', '/'));
        }
        return out;
    }

    /** The blocks whose {@code onPlace} does not reach {@code BlockBehaviour.onPlace} in Paper's classes. */
    private static Set<String> placedWithoutCheck(Map<String, ClassModel> classes, Map<String, String> blocks) {
        Set<String> out = new TreeSet<>();
        for (var e : blocks.entrySet()) {
            if (!reachesCheck(classes, e.getValue())) out.add(e.getKey());
        }
        return out;
    }

    /** Whether the {@code onPlace} of class {@code c} calls the base one (which checks first). */
    private static boolean reachesCheck(Map<String, ClassModel> classes, String c) {
        while (!c.equals(BEHAVIOUR)) {
            ClassModel cm = classes.get(c);
            if (cm == null) throw new IllegalStateException("not in Paper's server: " + c);
            var own = cm.methods().stream()
                    .filter(m -> m.methodName().stringValue().equals("onPlace")
                            && m.methodType().stringValue().equals(ON_PLACE))
                    .findFirst();
            if (own.isPresent()) {
                boolean branches = false;
                for (var el : own.get().code().orElseThrow()) {
                    if (el instanceof java.lang.classfile.instruction.BranchInstruction) branches = true;
                    if (el instanceof InvokeInstruction inv
                            && inv.opcode() == Opcode.INVOKESPECIAL
                            && inv.name().stringValue().equals("onPlace")) {
                        if (branches)
                            throw new IllegalStateException("onPlace of " + c + " calls the base one only sometimes");
                        return reachesCheck(
                                classes, cm.superclass().orElseThrow().asInternalName());
                    }
                }
                return false;
            }
            c = cm.superclass().orElseThrow().asInternalName();
        }
        return true;
    }
}
