// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Loads plugins built against an older Bukkit API (an {@code api-version} below the server's, or
 * none): API types that were enums then and are interfaces now ({@link LegacyEnums#isFormer})
 * break such classes ({@code IncompatibleClassChangeError: Found interface ..., but class was
 * expected}). Their classes are rewritten when loaded:
 *
 * <ul>
 *   <li>method calls on a former enum compiled as class calls become interface calls; the enum
 *       methods ({@code name()}, {@code ordinal()}, {@code compareTo(Enum)},
 *       {@code getDeclaringClass()}, {@code toString()}), {@code values()} and
 *       {@code valueOf(String)} go to {@link LegacyEnums} (so {@code switch} maps work);
 *   <li>{@code Enum.valueOf(Class, String)} followed by a cast to a former enum and
 *       {@code Class.getEnumConstants()}
 *       go to {@link LegacyEnums};
 *   <li>method handles of lambdas and method references to former enums become interface handles;
 *   <li>in a jar that makes an {@code EnumSet} or {@code EnumMap} of a former enum, those types
 *       become {@link LegacyEnumSet} and {@link LegacyEnumMap} in all its classes;
 *   <li>method calls on a former class that is an interface now ({@code InventoryView}) become
 *       interface calls;
 *   <li>types that moved to another package ({@code org.spigotmc.event.entity.EntityMountEvent})
 *       get their new names;
 *   <li>calls of methods and reads of static fields whose descriptor changed
 *       ({@code SlimePathfindEvent.getEntity()} returned a {@code Slime}) go to their
 *       {@link LegacyAdapters}.
 * </ul>
 *
 * <p>Plugins for the current API and jars that never name a former enum are not touched. Which
 * jar needs what and the rewritten classes are kept in {@code cache/legacy-api/} of the layer.
 */
final class LegacyApi {
    /** Part of the cache key: raise when the rewritten bytecode changes. */
    private static final int VERSION = 4;

    private static final ClassDesc HELPERS = ClassDesc.of("org.openbukkit.LegacyEnums");
    private static final ClassDesc ADAPTERS = ClassDesc.of("org.openbukkit.LegacyAdapters");
    /** The {@link LegacyAdapters} by the replaced member's name and descriptor (or type). */
    private static final Map<String, java.util.List<Adapter>> ADAPTED = adapters();

    private static final String ENUM_SET = "java/util/EnumSet";
    private static final String ENUM_MAP = "java/util/EnumMap";
    private static final String LEGACY_SET = "org/openbukkit/LegacyEnumSet";
    private static final String LEGACY_MAP = "org/openbukkit/LegacyEnumMap";
    /** {@code EnumSet} or {@code EnumMap} as a class name or in a descriptor or signature. */
    private static final java.util.regex.Pattern COLLECTION_NAME =
            java.util.regex.Pattern.compile("java/util/Enum(Set|Map)(?=[;<]|$)");
    /** Classes of the older API that are interfaces now. */
    private static final java.util.Set<String> FORMER_CLASSES = java.util.Set.of("org/bukkit/inventory/InventoryView");
    /** Types of the older API that moved, by their old name. */
    private static final Map<String, String> MOVED = Map.of(
            "org/spigotmc/event/entity/EntityMountEvent", "org/bukkit/event/entity/EntityMountEvent",
            "org/spigotmc/event/entity/EntityDismountEvent", "org/bukkit/event/entity/EntityDismountEvent");
    /** A moved type as a class name or in a descriptor or signature. */
    private static final java.util.regex.Pattern MOVED_NAME =
            java.util.regex.Pattern.compile("org/spigotmc/event/entity/Entity(?:Dism|M)ountEvent(?=[;<]|$)");

    private static final MethodTypeDesc OBJECT_STRING =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Ljava/lang/String;");
    private static final MethodTypeDesc OBJECT_INT = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)I");
    private static final MethodTypeDesc OBJECT_OBJECT_INT =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;)I");
    private static final MethodTypeDesc OBJECT_CLASS =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Ljava/lang/Class;");
    private static final MethodTypeDesc CLASS_ARRAY =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Class;)[Ljava/lang/Object;");
    private static final MethodTypeDesc CLASS_STRING_OBJECT =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;");

    private final String plugin;
    private final ClassLoader api;
    private final ClassFile classFile;
    /** The jar names a former enum: otherwise nothing is rewritten. */
    private final boolean uses;
    /** The jar makes enum sets or maps of former enums. */
    private final boolean collections;
    /** Rewritten classes; null without a cache. */
    private final Path classes;

    private final Map<String, Boolean> warned = new ConcurrentHashMap<>();

    private LegacyApi(String plugin, VPluginClassLoader loader, boolean uses, boolean collections, Path classes) {
        this.plugin = plugin;
        this.api = loader.getParent();
        this.uses = uses;
        this.collections = collections;
        this.classes = classes;
        // Stack maps are computed again; the class hierarchy is read from class files, without
        // loading classes. Types nobody knows count as plain classes.
        ClassHierarchyResolver files = ClassHierarchyResolver.ofResourceParsing(d -> loader.classFile(internal(d)));
        this.classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.defaultResolver()
                .orElse(files)
                .orElse(d -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object))
                .cached(ConcurrentHashMap::new)));
    }

    /** Whether a plugin of this {@code api-version} is built against an older API than {@code current}. */
    static boolean older(String apiVersion, String current) {
        if (apiVersion == null) {
            return true;
        }
        String[] a = apiVersion.trim().split("\\.");
        String[] b = current.split("\\.");
        try {
            for (int i = 0; i < Math.max(a.length, b.length); i++) {
                int x = i < a.length ? Integer.parseInt(a[i]) : 0;
                int y = i < b.length ? Integer.parseInt(b[i]) : 0;
                if (x != y) {
                    return x < y;
                }
            }
            return false;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** The rewriter of a plugin built against an older API, null when its jar needs none. */
    static LegacyApi open(File jar, PluginDescriptionFile description, VPluginClassLoader loader) {
        Path dir = cacheDir(jar, description.getName());
        Path flags = dir != null ? dir.resolve("flags") : null;
        String known = null;
        try {
            if (flags != null && Files.isRegularFile(flags)) {
                known = Files.readString(flags, StandardCharsets.ISO_8859_1);
            }
        } catch (IOException e) {
            // scan again
        }
        if (known == null) {
            boolean[] found = scan(jar, loader.getParent());
            known = (found[0] ? "uses" : "") + (found[1] ? " collections" : "");
            if (flags != null) {
                try {
                    Files.createDirectories(dir.resolve("classes"));
                    Files.writeString(flags, known, StandardCharsets.ISO_8859_1);
                } catch (IOException e) {
                    dir = null;
                }
            }
        }
        if (!known.contains("uses")) {
            return null;
        }
        return new LegacyApi(
                description.getName(),
                loader,
                true,
                known.contains("collections"),
                dir != null ? dir.resolve("classes") : null);
    }

    /**
     * The cache folder of this jar (by its path and content (SHA-256) and the layer and API
     * jars), null without a layer folder: a replaced jar never meets classes rewritten from
     * another. Folders of earlier versions of the jar are removed.
     */
    private static Path cacheDir(File jar, String plugin) {
        String base = System.getProperty("openbukkit.jvm.dir");
        if (base == null) {
            return null;
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            StringBuilder key = new StringBuilder()
                    .append(VERSION)
                    .append('\n')
                    .append(jar.getAbsolutePath())
                    .append('\n')
                    .append(sha256(jar));
            for (Class<?> c : new Class<?>[] {LegacyApi.class, org.bukkit.Bukkit.class}) {
                var source = c.getProtectionDomain().getCodeSource();
                if (source != null && source.getLocation() != null) {
                    File f = new File(source.getLocation().toURI());
                    key.append('\n')
                            .append(f.getAbsolutePath())
                            .append(' ')
                            .append(f.length())
                            .append(' ')
                            .append(f.lastModified());
                }
            }
            String name = plugin.replaceAll("[^A-Za-z0-9_.-]", "_");
            String hash = HexFormat.of().formatHex(sha.digest(key.toString().getBytes(StandardCharsets.UTF_8)), 0, 8);
            Path root = Path.of(base, "cache", "legacy-api");
            Path dir = root.resolve(name + "-" + hash);
            if (!Files.isDirectory(dir) && Files.isDirectory(root)) {
                try (var old = Files.list(root)) {
                    for (Path p : old.filter(p -> p.getFileName().toString().startsWith(name + "-"))
                            .toList()) {
                        delete(p);
                    }
                }
            }
            return dir;
        } catch (Exception e) {
            return null;
        }
    }

    private static String sha256(File jar) throws IOException, java.security.NoSuchAlgorithmException {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.security.DigestInputStream(Files.newInputStream(jar.toPath()), sha)) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static void delete(Path p) throws IOException {
        try (var walk = Files.walk(p)) {
            for (Path q : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(q);
            }
        }
    }

    /** {uses a former enum, makes enum sets or maps of one}. */
    private static boolean[] scan(File file, ClassLoader api) {
        boolean[] found = new boolean[2];
        try (JarFile jar = new JarFile(file)) {
            for (JarEntry e : java.util.Collections.list(jar.entries())) {
                if (!e.getName().endsWith(".class") || found[1]) {
                    continue;
                }
                ClassModel model;
                try (InputStream in = jar.getInputStream(e)) {
                    model = ClassFile.of().parse(in.readAllBytes());
                } catch (IllegalArgumentException | IOException x) {
                    continue;
                }
                boolean former = false;
                boolean collection = false;
                for (PoolEntry p : model.constantPool()) {
                    if (p instanceof MemberRefEntry r && ADAPTED.containsKey(signature(r))) {
                        former = true;
                    } else if (p instanceof ClassEntry c) {
                        String n = c.asInternalName();
                        former |= LegacyEnums.isFormer(n, api) || FORMER_CLASSES.contains(n) || MOVED.containsKey(n);
                        collection |= n.equals(ENUM_SET) || n.equals(ENUM_MAP);
                    }
                }
                found[0] |= former;
                if (former && collection) {
                    found[1] = makesCollections(model, api);
                }
            }
        } catch (IOException e) {
            found[0] = true;
        }
        return found;
    }

    /**
     * Whether a method passes a former enum's class or constants straight to an {@code EnumSet}
     * factory or an {@code EnumMap} constructor ({@code EnumSet.of(Biome.OCEAN, Biome.RIVER)},
     * {@code new EnumMap<>(Sound.class)}).
     */
    private static boolean makesCollections(ClassModel model, ClassLoader api) {
        for (MethodModel m : model.methods()) {
            CodeModel code = m.code().orElse(null);
            if (code == null) {
                continue;
            }
            boolean former = false;
            for (CodeElement e : code) {
                if (!(e instanceof Instruction i)) {
                    continue;
                }
                if (i instanceof ConstantInstruction c
                        && c.constantValue() instanceof ClassDesc d
                        && !d.isPrimitive()
                        && !d.isArray()) {
                    former = LegacyEnums.isFormer(internal(d), api);
                } else if (i instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC) {
                    former = LegacyEnums.isFormer(f.owner().asInternalName(), api)
                            && f.typeSymbol()
                                    .descriptorString()
                                    .equals("L" + f.owner().asInternalName() + ";");
                } else if (i instanceof NewReferenceArrayInstruction a) {
                    former = LegacyEnums.isFormer(a.componentType().asInternalName(), api);
                } else if (i instanceof InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    if (former
                            && (owner.equals(ENUM_SET)
                                    || (owner.equals(ENUM_MAP) && ii.name().equalsString("<init>")))) {
                        return true;
                    }
                    former = false;
                } else {
                    switch (i.opcode()) {
                        case DUP, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5, BIPUSH, SIPUSH, AASTORE:
                            break;
                        default:
                            former = false;
                    }
                }
            }
        }
        return false;
    }

    private static String internal(ClassDesc d) {
        String s = d.descriptorString();
        return s.substring(1, s.length() - 1);
    }

    /** The class rewritten for the current API; the same array when it needs nothing. */
    byte[] rewrite(String name, byte[] bytes) {
        Path cached = classes != null ? classes.resolve(name.replace('.', '/') + ".class") : null;
        if (cached != null && Files.isRegularFile(cached)) {
            try {
                return Files.readAllBytes(cached);
            } catch (IOException e) {
                // rewrite again
            }
        }
        ClassModel model;
        try {
            model = classFile.parse(bytes);
        } catch (IllegalArgumentException e) {
            return bytes;
        }
        boolean remap = false;
        boolean moved = false;
        boolean needed = false;
        boolean former = false;
        boolean enumValueOf = false;
        for (PoolEntry p : model.constantPool()) {
            if (p instanceof MemberRefEntry r && ADAPTED.containsKey(signature(r))) {
                needed = true;
            }
            if (p instanceof MethodRefEntry m) {
                String owner = m.owner().asInternalName();
                needed |= LegacyEnums.isFormer(owner, api)
                        || FORMER_CLASSES.contains(owner)
                        || (owner.equals("java/lang/Class") && m.name().equalsString("getEnumConstants"));
                enumValueOf |= owner.equals("java/lang/Enum") && m.name().equalsString("valueOf");
            } else if (p instanceof ClassEntry c) {
                String n = c.asInternalName();
                former |= LegacyEnums.isFormer(n, api);
                remap |= collections && (n.equals(ENUM_SET) || n.equals(ENUM_MAP));
                moved |= MOVED.containsKey(n);
            } else if (collections
                    && !remap
                    && p instanceof Utf8Entry u
                    && COLLECTION_NAME.matcher(u.stringValue()).find()) {
                // Only in a descriptor (a call of a method that returns an EnumMap): renamed too,
                // or it no longer matches the renamed method.
                remap = true;
            }
        }
        // Enum.valueOf is only rewritten before a cast to a former enum (not in the plugin's own enums).
        needed |= enumValueOf && former;
        if (!needed && !remap && !moved) {
            return bytes;
        }
        ClassTransform transform = ClassTransform.transformingMethodBodies(CodeTransform.ofStateful(Code::new));
        byte[] out;
        try {
            if (remap || moved) {
                // Renamed in the constant pool first, so the stack maps computed below already
                // know the new types.
                model = classFile.parse(rename(bytes, remap, moved));
            }
            out = classFile.transformClass(model, transform);
        } catch (RuntimeException e) {
            if (warned.putIfAbsent(name, true) == null) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        plugin + ": class " + name + " could not be adapted to the current API (" + e
                                + "); it is loaded as it is");
            }
            return bytes;
        }
        if (cached != null) {
            try {
                Files.createDirectories(cached.getParent());
                Path tmp = Files.createTempFile(cached.getParent(), "class", ".tmp");
                Files.write(tmp, out);
                Files.move(tmp, cached, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                // not cached
            }
        }
        return out;
    }

    /** A {@link LegacyAdapters} method for the member {@code owner.member} of the older API. */
    private record Adapter(String owner, boolean isStatic, String method, MethodTypeDesc type) {}

    private static Map<String, java.util.List<Adapter>> adapters() {
        Map<String, java.util.List<Adapter>> out = new java.util.HashMap<>();
        for (java.lang.reflect.Method m : LegacyAdapters.class.getDeclaredMethods()) {
            LegacyAdapters.Replaces r = m.getAnnotation(LegacyAdapters.Replaces.class);
            if (r == null) {
                continue;
            }
            String v = r.value();
            int dot = v.indexOf('.');
            String member = v.substring(dot + 1);
            String owner = v.substring(0, dot);
            String own = MethodTypeDesc.ofDescriptor(
                            java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                                    .toMethodDescriptorString())
                    .descriptorString();
            // A static method's and a field's adapter has the member's own descriptor; an instance
            // method's takes the receiver first.
            boolean isStatic = member.contains(":") || own.equals(member.substring(member.indexOf('(')));
            out.computeIfAbsent(member, k -> new java.util.ArrayList<>())
                    .add(new Adapter(owner, isStatic, m.getName(), MethodTypeDesc.ofDescriptor(own)));
        }
        return Map.copyOf(out);
    }

    private static String signature(MemberRefEntry r) {
        return r.name().stringValue()
                + (r instanceof java.lang.classfile.constantpool.FieldRefEntry ? ":" : "")
                + r.type().stringValue();
    }

    private final Map<String, Class<?>> apiTypes = new ConcurrentHashMap<>();

    /** An API type by internal name, null for the plugin's own types (never loaded from here). */
    private Class<?> apiType(String internal) {
        Class<?> c = apiTypes.computeIfAbsent(internal, n -> {
            try {
                return Class.forName(n.replace('/', '.'), false, api);
            } catch (ClassNotFoundException | LinkageError e) {
                return Void.class;
            }
        });
        return c == Void.class ? null : c;
    }

    /** The adapter of a use of {@code owner.member} (owner: the type named at the use, the member's or a subtype), or null. */
    private Adapter adapter(String owner, String member, boolean isStatic) {
        java.util.List<Adapter> candidates = ADAPTED.get(member);
        if (candidates == null) {
            return null;
        }
        for (Adapter a : candidates) {
            if (a.isStatic != isStatic) {
                continue;
            }
            if (a.owner.equals(owner)) {
                return a;
            }
            Class<?> declared = apiType(a.owner);
            Class<?> used = apiType(owner);
            if (declared != null && used != null && declared.isAssignableFrom(used)) {
                return a;
            }
        }
        return null;
    }

    /**
     * The class with {@code EnumSet} and {@code EnumMap} renamed to {@link LegacyEnumSet} and
     * {@link LegacyEnumMap} ({@code collections}) and the moved types renamed ({@code moved}) in
     * every name, descriptor and signature of its constant pool.
     */
    static byte[] rename(byte[] in, boolean collections, boolean moved) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length + 256);
        int count = ((in[8] & 0xff) << 8) | (in[9] & 0xff);
        int pos = 10;
        out.write(in, 0, pos);
        for (int i = 1; i < count; i++) {
            int tag = in[pos] & 0xff;
            int size = switch (tag) {
                case 1 -> 3 + (((in[pos + 1] & 0xff) << 8) | (in[pos + 2] & 0xff));
                case 3, 4, 9, 10, 11, 12, 17, 18 -> 5;
                case 5, 6 -> 9;
                case 7, 8, 16, 19, 20 -> 3;
                case 15 -> 4;
                default -> throw new IllegalArgumentException("constant pool tag " + tag);
            };
            if (tag == 1) {
                String utf = readUtf(in, pos + 3, size - 3);
                String renamed = utf;
                if (collections) {
                    renamed = COLLECTION_NAME
                            .matcher(renamed)
                            .replaceAll(r -> r.group(1).equals("Set") ? LEGACY_SET : LEGACY_MAP);
                }
                if (moved) {
                    renamed = MOVED_NAME.matcher(renamed).replaceAll(r -> MOVED.get(r.group()));
                }
                if (!renamed.equals(utf)) {
                    java.io.ByteArrayOutputStream utfOut = new java.io.ByteArrayOutputStream();
                    try (var data = new java.io.DataOutputStream(utfOut)) {
                        data.writeUTF(renamed);
                    } catch (IOException e) {
                        throw new IllegalArgumentException(e);
                    }
                    out.write(1);
                    out.writeBytes(utfOut.toByteArray());
                    pos += size;
                    continue;
                }
            }
            out.write(in, pos, size);
            pos += size;
            if (tag == 5 || tag == 6) {
                i++;
            }
        }
        out.write(in, pos, in.length - pos);
        return out.toByteArray();
    }

    private static String readUtf(byte[] in, int offset, int length) {
        try {
            byte[] withLength = new byte[length + 2];
            withLength[0] = (byte) (length >> 8);
            withLength[1] = (byte) length;
            System.arraycopy(in, offset, withLength, 2, length);
            return new java.io.DataInputStream(new java.io.ByteArrayInputStream(withLength)).readUTF();
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** The rewriting of one method body. */
    private final class Code implements CodeTransform {
        /** An {@code Enum.valueOf} waiting for the next instruction: rewritten when that is a cast. */
        private InvokeInstruction valueOf;

        @Override
        public void accept(CodeBuilder b, CodeElement e) {
            if (valueOf != null) {
                InvokeInstruction pending = valueOf;
                valueOf = null;
                if (e instanceof TypeCheckInstruction t
                        && t.opcode() == Opcode.CHECKCAST
                        && LegacyEnums.isFormer(t.type().asInternalName(), api)) {
                    b.invokestatic(HELPERS, "valueOf", CLASS_STRING_OBJECT);
                } else {
                    b.with(pending);
                }
            }
            if (e instanceof InvokeInstruction ii) {
                String owner = ii.owner().asInternalName();
                String n = ii.name().stringValue();
                Adapter a = ii.opcode() == Opcode.INVOKESPECIAL
                        ? null
                        : adapter(owner, n + ii.type().stringValue(), ii.opcode() == Opcode.INVOKESTATIC);
                if (a != null) {
                    b.invokestatic(ADAPTERS, a.method, a.type);
                    return;
                }
                if (!ii.isInterface() && ii.opcode() == Opcode.INVOKEVIRTUAL && FORMER_CLASSES.contains(owner)) {
                    b.invokeinterface(ii.owner().asSymbol(), n, ii.typeSymbol());
                    return;
                }
                if (!ii.isInterface() && LegacyEnums.isFormer(owner, api)) {
                    formerCall(b, ii, owner, n);
                    return;
                }
                if (owner.equals("java/lang/Enum") && n.equals("valueOf") && ii.opcode() == Opcode.INVOKESTATIC) {
                    valueOf = ii;
                    return;
                }
                if (owner.equals("java/lang/Class")
                        && n.equals("getEnumConstants")
                        && ii.opcode() == Opcode.INVOKEVIRTUAL) {
                    b.invokestatic(HELPERS, "getEnumConstants", CLASS_ARRAY);
                    return;
                }
                if (collections
                        && (owner.equals(LEGACY_SET) || owner.equals(LEGACY_MAP))
                        && ii.type().stringValue().contains("Ljava/lang/Enum;")) {
                    // EnumSet.of(Enum) etc.: the stand-ins take Object, so interface values verify.
                    MethodTypeDesc type = MethodTypeDesc.ofDescriptor(
                            ii.type().stringValue().replace("Ljava/lang/Enum;", "Ljava/lang/Object;"));
                    switch (ii.opcode()) {
                        case INVOKESTATIC -> b.invokestatic(ii.owner().asSymbol(), n, type);
                        case INVOKESPECIAL -> b.invokespecial(ii.owner().asSymbol(), n, type);
                        default -> b.invokevirtual(ii.owner().asSymbol(), n, type);
                    }
                    return;
                }
            } else if (e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC) {
                Adapter a = adapter(
                        f.owner().asInternalName(),
                        f.name().stringValue() + ":" + f.type().stringValue(),
                        true);
                if (a != null) {
                    b.invokestatic(ADAPTERS, a.method, a.type);
                    return;
                }
            } else if (e instanceof InvokeDynamicInstruction indy) {
                ConstantDesc[] args = indy.bootstrapArgs().toArray(ConstantDesc[]::new);
                boolean changed = false;
                for (int i = 0; i < args.length; i++) {
                    if (args[i] instanceof DirectMethodHandleDesc h
                            && FORMER_CLASSES.contains(internal(h.owner()))
                            && h.kind() == DirectMethodHandleDesc.Kind.VIRTUAL) {
                        args[i] = MethodHandleDesc.ofMethod(
                                DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL,
                                h.owner(),
                                h.methodName(),
                                MethodTypeDesc.ofDescriptor(h.lookupDescriptor()));
                        changed = true;
                    } else if (args[i] instanceof DirectMethodHandleDesc h
                            && LegacyEnums.isFormer(internal(h.owner()), api)
                            && (h.kind() == DirectMethodHandleDesc.Kind.VIRTUAL
                                    || h.kind() == DirectMethodHandleDesc.Kind.STATIC)) {
                        args[i] = MethodHandleDesc.ofMethod(
                                h.kind() == DirectMethodHandleDesc.Kind.VIRTUAL
                                        ? DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL
                                        : DirectMethodHandleDesc.Kind.INTERFACE_STATIC,
                                h.owner(),
                                h.methodName(),
                                MethodTypeDesc.ofDescriptor(h.lookupDescriptor()));
                        changed = true;
                    }
                }
                if (changed) {
                    b.invokedynamic(DynamicCallSiteDesc.of(
                            indy.bootstrapMethod(), indy.name().stringValue(), indy.typeSymbol(), args));
                    return;
                }
            }
            b.with(e);
        }

        @Override
        public void atEnd(CodeBuilder b) {
            if (valueOf != null) {
                b.with(valueOf);
                valueOf = null;
            }
        }

        private void formerCall(CodeBuilder b, InvokeInstruction ii, String owner, String n) {
            ClassDesc o = ii.owner().asSymbol();
            String d = ii.type().stringValue();
            switch (ii.opcode()) {
                case INVOKEVIRTUAL -> {
                    switch (n + d) {
                        case "name()Ljava/lang/String;", "toString()Ljava/lang/String;" ->
                            b.invokestatic(HELPERS, "name", OBJECT_STRING);
                        case "ordinal()I" -> b.invokestatic(HELPERS, "ordinal", OBJECT_INT);
                        case "compareTo(Ljava/lang/Enum;)I" -> b.invokestatic(HELPERS, "compareTo", OBJECT_OBJECT_INT);
                        case "getDeclaringClass()Ljava/lang/Class;" ->
                            b.invokestatic(HELPERS, "getDeclaringClass", OBJECT_CLASS);
                        default -> b.invokeinterface(o, n, ii.typeSymbol());
                    }
                }
                case INVOKESTATIC -> {
                    if (n.equals("values") && d.equals("()[L" + owner + ";")) {
                        b.ldc(o).invokestatic(HELPERS, "values", CLASS_ARRAY).checkcast(o.arrayType());
                    } else if (n.equals("valueOf") && d.equals("(Ljava/lang/String;)L" + owner + ";")) {
                        b.ldc(o)
                                .swap()
                                .invokestatic(HELPERS, "valueOf", CLASS_STRING_OBJECT)
                                .checkcast(o);
                    } else {
                        b.invokestatic(o, n, ii.typeSymbol(), true);
                    }
                }
                default -> b.with(ii);
            }
        }
    }
}
