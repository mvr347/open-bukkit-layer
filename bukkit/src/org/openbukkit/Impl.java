// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.craftbukkit.CraftServerBase;
import org.bukkit.craftbukkit.CraftServerPlain;

/**
 * Makes the layer's partial API implementations instantiable: for an abstract class that
 * implements some methods of a large API interface, it generates (once, at run time) a final
 * subclass whose every still-abstract method throws {@link UnsupportedOperationException} naming
 * the method. Implemented methods stay ordinary virtual calls.
 */
public final class Impl {
    private Impl() {}

    private static final Map<Class<?>, Class<?>> GENERATED = new ConcurrentHashMap<>();
    private static final Map<java.util.List<Class<?>>, Class<?>> GENERATED_WITH = new ConcurrentHashMap<>();
    private static final ClassDesc UOE = ClassDesc.of("java.lang.UnsupportedOperationException");

    /**
     * A field or method that plugins look up by reflection on the server's class itself
     * ({@code getClass().getDeclaredField(name)}, {@code getDeclaredMethod(name)}, as CraftBukkit
     * declares them there): the generated class declares a field of the same name and type
     * ({@link #mirror} copies the value), or a method that calls the inherited one.
     */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target({java.lang.annotation.ElementType.FIELD, java.lang.annotation.ElementType.METHOD})
    public @interface Mirrored {}

    /** Copies the {@link Mirrored} fields of {@code o} into the generated class's fields of the same name. */
    public static void mirror(Object o) {
        try {
            for (Class<?> c = o.getClass().getSuperclass(); c != null; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.isAnnotationPresent(Mirrored.class)) {
                        f.setAccessible(true);
                        java.lang.reflect.Field copy = o.getClass().getDeclaredField(f.getName());
                        copy.setAccessible(true);
                        copy.set(o, f.get(o));
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The generated concrete subclass of {@code base}. */
    @SuppressWarnings("unchecked")
    public static <T> Class<? extends T> of(Class<T> base) {
        return (Class<? extends T>) GENERATED.computeIfAbsent(base, b -> generate(b, java.util.List.of(), null, null));
    }

    /** The classes {@link #named} generated, by base and interfaces. */
    private static final Map<java.util.List<Class<?>>, Class<?>> NAMED = new ConcurrentHashMap<>();

    /**
     * NMS mode: the generated concrete subclass of {@code base} that also implements {@code extra},
     * under a CraftBukkit name plugins cast to ({@code org.bukkit.craftbukkit.block.CraftChest}),
     * defined in the package of {@code host}. One class per base and interfaces: the first name
     * asked for stays.
     */
    @SuppressWarnings("unchecked")
    public static <T> Class<? extends T> named(Class<T> base, String name, Class<?> host, Class<?>... extra) {
        java.util.List<Class<?>> key = new java.util.ArrayList<>();
        key.add(base);
        key.addAll(java.util.List.of(extra));
        return (Class<? extends T>) NAMED.computeIfAbsent(
                java.util.List.copyOf(key), k -> generate(base, k.subList(1, k.size()), null, new Named(name, host)));
    }

    /** The name of a generated class and the class whose package it is defined in. */
    private record Named(String name, Class<?> host) {}

    private static final Map<Class<?>, Class<?>> OPEN = new ConcurrentHashMap<>();

    /**
     * NMS mode: the generated public, non-final subclass {@code <base>$Open} that plugin classes
     * written against a CraftBukkit entity class (InvSee++'s {@code FakeCraftPlayer extends
     * CraftPlayer}) extend instead ({@link Detached#rewrite}). Its still-abstract methods throw;
     * it has Paper's field {@code protected CraftServer server} and Paper's constructor {@code
     * (CraftServer, handle)}, which sets it and calls {@code base(Object, handle)}.
     */
    static Class<?> open(Class<?> base, ClassDesc handle) {
        return OPEN.computeIfAbsent(base, b -> generate(b, java.util.List.of(), handle, null));
    }

    /** {@link #open} for a base whose own constructors plugin classes call: the generated class has them. */
    private static final ClassDesc BASE_CONSTRUCTORS = ConstantDescs.CD_void;

    /**
     * NMS mode: the generated public, non-final subclass {@code <base>$Open} with the base's
     * constructors, which plugin classes written against a CraftBukkit class extend instead
     * ({@link Detached#rewrite}). Its still-abstract methods throw.
     */
    static Class<?> extensible(Class<?> base) {
        return OPEN.computeIfAbsent(base, b -> generate(b, java.util.List.of(), BASE_CONSTRUCTORS, null));
    }

    /**
     * The generated concrete subclass of {@code base} that also implements the API interfaces
     * {@code extra} (their methods that {@code base} does not have throw), e.g. an item meta of a
     * kind the layer implements only in part.
     */
    @SuppressWarnings("unchecked")
    public static <T> Class<? extends T> of(Class<T> base, Class<?>... extra) {
        if (extra.length == 0) {
            return of(base);
        }
        java.util.List<Class<?>> key = new java.util.ArrayList<>();
        key.add(base);
        key.addAll(java.util.List.of(extra));
        return (Class<? extends T>) GENERATED_WITH.computeIfAbsent(
                java.util.List.copyOf(key), k -> generate(base, k.subList(1, k.size()), null, null));
    }

    /** A constructor of the generated subclass of {@code base} with the given parameter types. */
    public static MethodHandle constructor(Class<?> base, Class<?>... params) {
        try {
            MethodType type = MethodType.methodType(void.class, params);
            return MethodHandles.privateLookupIn(of(base), MethodHandles.lookup())
                    .findConstructor(of(base), type)
                    .asType(MethodType.methodType(base, params));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A constructor of the generated subclass of {@code base} that also implements {@code extra}, typed to return {@code as}. */
    public static MethodHandle constructorWith(Class<?> base, Class<?> extra, Class<?> as, Class<?>... params) {
        try {
            Class<?> c = of(base, extra);
            return MethodHandles.privateLookupIn(c, MethodHandles.lookup())
                    .findConstructor(c, MethodType.methodType(void.class, params))
                    .asType(MethodType.methodType(as, params));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new instance of the generated subclass of {@code base} (no-argument constructor). */
    public static <T> T create(Class<T> base) {
        try {
            return base.cast(of(base).getDeclaredConstructor().newInstance());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The name of the server's generated class, as on Paper (plugins derive CraftBukkit's package from it). */
    private static final String SERVER = "org.bukkit.craftbukkit.CraftServer";

    /**
     * NMS mode: the CraftBukkit name of an entity's class ({@code org.bukkit.craftbukkit.entity.CraftItem}
     * for an {@code Item}), which plugins cast to; null for other generated classes.
     */
    private static String craftEntityName(Class<?> base, java.util.List<Class<?>> extra) {
        Class<?> api = entityApi(extra);
        if (!NmsMode.running()
                || !entity(base)
                || api == null
                || base.getClassLoader() != Impl.class.getClassLoader()) {
            return null;
        }
        String name = CraftEntities.craftName(api);
        if (CraftEntities.written(name)) {
            // a class of the hierarchy (CraftZombie): this one extends it under another name
            return null;
        }
        // one class per name: two entity types of one API interface (other mixins) or bases keep the other name
        java.util.List<Class<?>> key = new java.util.ArrayList<>(extra);
        key.add(0, base);
        java.util.List<Class<?>> owner = CRAFT_NAMES.putIfAbsent(name, java.util.List.copyOf(key));
        return owner == null || owner.equals(key) ? name : null;
    }

    /** The CraftBukkit entity class names given out, with the base and interfaces of their class. */
    private static final java.util.Map<String, java.util.List<Class<?>>> CRAFT_NAMES =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The one entity API interface among the extra interfaces (the others are the layer's mixins), else null. */
    private static Class<?> entityApi(java.util.List<Class<?>> extra) {
        java.util.List<Class<?>> api = extra.stream()
                .filter(i -> !i.getName().startsWith("org.openbukkit."))
                .toList();
        return api.size() == 1 && api.get(0).getName().startsWith("org.bukkit.entity.") ? api.get(0) : null;
    }

    private static String key(Method m) {
        return m.getName()
                + MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                        .toMethodDescriptorString();
    }

    /**
     * Whether {@code c} is a layer entity class, by name: {@code VEntity.class} would load the
     * CraftBukkit entity classes when the layer starts, before NMS mode can give them
     * {@code getHandle()} (GrimAC looks it up).
     */
    private static boolean entity(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (k.getName().equals("org.openbukkit.VEntity")) {
                return true;
            }
        }
        return false;
    }

    /**
     * The CraftBukkit compatibility classes ({@code org.bukkit.craftbukkit}) name Mojang's types in
     * their signatures; reflection over their methods would load Mojang's classes (and fail
     * without NMS mode). Their methods are read from the class file instead; their abstract
     * methods are all implemented by the layer's own subclasses.
     */
    private static boolean facade(Class<?> c) {
        return c.getName().startsWith("org.bukkit.craftbukkit.");
    }

    /**
     * The class configuration serialization reads instances of {@code base}'s subclasses as: the
     * nearest ancestor's {@code DelegateDeserialization} target, or the nearest ancestor with an
     * alias ({@code SerializableAs}); null for none.
     */
    static Class<?> serialDelegate(Class<?> base) {
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            var delegate = c.getAnnotation(org.bukkit.configuration.serialization.DelegateDeserialization.class);
            if (delegate != null) {
                return delegate.value();
            }
            if (c.isAnnotationPresent(org.bukkit.configuration.serialization.SerializableAs.class)) {
                return c;
            }
        }
        return null;
    }

    /** The concrete {@link Mirrored} methods of a class, read from its class file. */
    private static java.util.List<java.lang.classfile.MethodModel> mirroredFromClassFile(Class<?> c) {
        String resource = "/" + c.getName().replace('.', '/') + ".class";
        String mirrored = Mirrored.class.descriptorString();
        try (java.io.InputStream in = c.getResourceAsStream(resource)) {
            java.util.List<java.lang.classfile.MethodModel> out = new java.util.ArrayList<>();
            for (var m : ClassFile.of().parse(in.readAllBytes()).methods()) {
                if ((m.flags().flagsMask() & ClassFile.ACC_ABSTRACT) == 0
                        && m.findAttribute(java.lang.classfile.Attributes.runtimeVisibleAnnotations())
                                .map(a -> a.annotations().stream()
                                        .anyMatch(
                                                x -> x.className().stringValue().equals(mirrored)))
                                .orElse(false)) {
                    out.add(m);
                }
            }
            return out;
        } catch (java.io.IOException | NullPointerException e) {
            return java.util.List.of();
        }
    }

    /** The {@link Mirrored} fields of a class, read from its class file. */
    private static java.util.List<java.lang.classfile.FieldModel> mirroredFieldsFromClassFile(Class<?> c) {
        String resource = "/" + c.getName().replace('.', '/') + ".class";
        String mirrored = Mirrored.class.descriptorString();
        try (java.io.InputStream in = c.getResourceAsStream(resource)) {
            java.util.List<java.lang.classfile.FieldModel> out = new java.util.ArrayList<>();
            for (var f : ClassFile.of().parse(in.readAllBytes()).fields()) {
                if (f.findAttribute(java.lang.classfile.Attributes.runtimeVisibleAnnotations())
                        .map(a -> a.annotations().stream()
                                .anyMatch(x -> x.className().stringValue().equals(mirrored)))
                        .orElse(false)) {
                    out.add(f);
                }
            }
            return out;
        } catch (java.io.IOException | NullPointerException e) {
            return java.util.List.of();
        }
    }

    private static Set<String> concreteFromClassFile(Class<?> c) {
        String resource = "/" + c.getName().replace('.', '/') + ".class";
        try (java.io.InputStream in = c.getResourceAsStream(resource)) {
            Set<String> keys = new HashSet<>();
            for (var m : ClassFile.of().parse(in.readAllBytes()).methods()) {
                if ((m.flags().flagsMask() & ClassFile.ACC_ABSTRACT) == 0) {
                    keys.add(m.methodName().stringValue() + m.methodType().stringValue());
                }
            }
            return keys;
        } catch (java.io.IOException | NullPointerException e) {
            throw new IllegalStateException("cannot read " + resource, e);
        }
    }

    private static Class<?> generate(Class<?> base, java.util.List<Class<?>> extra, ClassDesc open, Named named) {
        Set<Class<?>> seen = new HashSet<>();
        Map<String, Method> missing = missingMethods(base, extra, seen);
        String craft = named != null ? named.name() : craftEntityName(base, extra);
        StringBuilder name = new StringBuilder(
                base == CraftServerBase.class || base == CraftServerPlain.class
                        ? SERVER
                        : base.getName() + (open != null ? "$Open" : "$Impl"));
        for (Class<?> i : extra) {
            name.append('$').append(i.getSimpleName());
        }
        ClassDesc self = ClassDesc.of(craft != null ? craft : name.toString());
        // NMS mode: the entity's getHandle() with the type of its mirror (CraftItem.getHandle() is an ItemEntity).
        Class<?> handle = craft != null && named == null ? NmsMode.entityClass(entityApi(extra)) : null;
        ClassDesc parent = ClassDesc.of(base.getName());
        String api = apiName(base);
        byte[] bytes = ClassFile.of().build(self, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC
                    | (open != null ? 0 : ClassFile.ACC_FINAL)
                    | ClassFile.ACC_SUPER
                    | ClassFile.ACC_SYNTHETIC);
            cb.withSuperclass(parent);
            // The base's API interfaces declared again, as CraftBukkit's classes declare them
            // (CraftPlayer implements Player): AxAPI files a placeholder value under the direct
            // interfaces of its class (AxPlayerWarps).
            Set<Class<?>> declared = new java.util.LinkedHashSet<>();
            for (Class<?> i : base.getInterfaces()) {
                if (Modifier.isPublic(i.getModifiers()) && !i.getName().startsWith("org.openbukkit.")) {
                    declared.add(i);
                }
            }
            declared.addAll(extra);
            if (!declared.isEmpty()) {
                cb.withInterfaceSymbols(
                        declared.stream().map(i -> ClassDesc.of(i.getName())).toList());
            }
            Class<?> serialAs = serialDelegate(base);
            if (serialAs != null) {
                // Configuration serialization names an object by its class's own annotations
                // (they are not inherited): the generated class names the alias as its base does.
                cb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                        java.lang.classfile.Annotation.of(
                                ClassDesc.of(
                                        org.bukkit.configuration.serialization.DelegateDeserialization.class.getName()),
                                java.lang.classfile.AnnotationElement.ofClass(
                                        "value", ClassDesc.of(serialAs.getName())))));
            }
            for (Class<?> c = base; c != null; c = c.getSuperclass()) {
                if (facade(c)) {
                    // Paper's fields on CraftBukkit's classes (CraftMetaSkull.profile): Mojang's types, NMS mode only
                    for (var f : NmsMode.attached()
                            ? mirroredFieldsFromClassFile(c)
                            : java.util.List.<java.lang.classfile.FieldModel>of()) {
                        cb.withField(f.fieldName().stringValue(), f.fieldTypeSymbol(), ClassFile.ACC_PUBLIC);
                    }
                    continue;
                }
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.isAnnotationPresent(Mirrored.class)) {
                        cb.withField(
                                f.getName(),
                                ClassDesc.ofDescriptor(f.getType().descriptorString()),
                                ClassFile.ACC_PUBLIC);
                    }
                }
            }
            mirrorMethods(cb, base, extra);
            boolean handleConstructor = open != null && !open.equals(BASE_CONSTRUCTORS);
            if (handleConstructor) {
                ClassDesc server = ClassDesc.of(SERVER);
                cb.withField("server", server, ClassFile.ACC_PROTECTED);
                cb.withMethodBody(
                        ConstantDescs.INIT_NAME,
                        MethodTypeDesc.of(ConstantDescs.CD_void, server, open),
                        ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .aload(1)
                                .aload(2)
                                .invokespecial(
                                        parent,
                                        ConstantDescs.INIT_NAME,
                                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, open))
                                .aload(0)
                                .aload(1)
                                .putfield(self, "server", server)
                                .return_());
            }
            for (Constructor<?> c : base.getDeclaredConstructors()) {
                if (handleConstructor || Modifier.isPrivate(c.getModifiers())) {
                    continue;
                }
                MethodTypeDesc type = MethodType.methodType(void.class, c.getParameterTypes())
                        .describeConstable()
                        .orElseThrow();
                cb.withMethodBody(ConstantDescs.INIT_NAME, type, ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    int slot = 1;
                    for (Class<?> p : c.getParameterTypes()) {
                        var kind = java.lang.classfile.TypeKind.from(p);
                        code.loadLocal(kind, slot);
                        slot += kind.slotSize();
                    }
                    code.invokespecial(parent, ConstantDescs.INIT_NAME, type);
                    code.return_();
                });
            }
            if (handle == null
                    && craft == null
                    && open == null
                    && NmsMode.running()
                    && base.getName().equals("org.openbukkit.VPlayer")) {
                // Players keep the layer's name; their class declares Paper's getHandle() too (Orebfuscator
                // looks it up among the declared methods of the player's class).
                ClassDesc h = ClassDesc.of("net.minecraft.server.level.ServerPlayer");
                cb.withMethodBody(
                        "getHandle",
                        MethodTypeDesc.of(h),
                        ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .invokespecial(parent, "getHandle", MethodTypeDesc.of(h))
                                .areturn());
            }
            if (handle != null) {
                ClassDesc h = ClassDesc.of(handle.getName());
                ClassDesc entity = ClassDesc.of("net.minecraft.world.entity.Entity");
                cb.withMethodBody(
                        "getHandle",
                        MethodTypeDesc.of(h),
                        ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .invokespecial(
                                        ClassDesc.of("org.bukkit.craftbukkit.entity.CraftEntity"),
                                        "getHandle",
                                        MethodTypeDesc.of(entity))
                                .checkcast(h)
                                .areturn());
            }
            stubMissing(cb, base, missing, api);
            if (open == null && entity(base)) {
                goneGuards(cb, base, extra, seen, missing.keySet(), parent);
            }
        });
        try {
            Class<?> host = named != null
                    ? named.host()
                    : craft != null ? org.bukkit.craftbukkit.entity.CraftEntity.class : base;
            return MethodHandles.privateLookupIn(host, MethodHandles.lookup()).defineClass(bytes);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The abstract methods of {@code base}, its superclasses and interfaces (and {@code extra}) that no class or
     * default method implements, by key; {@code seen} gets every interface visited.
     */
    private static Map<String, Method> missingMethods(
            Class<?> base, java.util.List<Class<?>> extra, Set<Class<?>> seen) {
        Set<String> concrete = new HashSet<>();
        Map<String, Method> missing = new LinkedHashMap<>();
        Deque<Class<?>> interfaces = new ArrayDeque<>();
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            if (facade(c)) {
                concrete.addAll(concreteFromClassFile(c));
            } else {
                for (Method m : c.getDeclaredMethods()) {
                    if (!Modifier.isAbstract(m.getModifiers())) {
                        concrete.add(key(m));
                    }
                }
            }
            interfaces.addAll(java.util.List.of(c.getInterfaces()));
        }
        interfaces.addAll(extra);
        java.util.List<Method> abstracts = new java.util.ArrayList<>();
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            if (facade(c)) {
                continue;
            }
            for (Method m : c.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isAbstract(mod) && (Modifier.isPublic(mod) || Modifier.isProtected(mod))) {
                    abstracts.add(m);
                }
            }
        }
        Map<String, Method> bridges = new HashMap<>();
        while (!interfaces.isEmpty()) {
            Class<?> i = interfaces.pop();
            if (!seen.add(i)) {
                continue;
            }
            interfaces.addAll(java.util.List.of(i.getInterfaces()));
            for (Method m : i.getDeclaredMethods()) {
                if (m.isBridge() && !Modifier.isStatic(m.getModifiers())) {
                    bridges.putIfAbsent(key(m), m);
                }
                if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic()) {
                    continue;
                }
                if (Modifier.isAbstract(m.getModifiers())) {
                    abstracts.add(m);
                } else {
                    concrete.add(key(m));
                }
            }
        }
        for (Method m : abstracts) {
            String k = key(m);
            if (!concrete.contains(k)) {
                missing.putIfAbsent(k, bridges.getOrDefault(k, m));
            }
        }
        return missing;
    }

    /**
     * The API methods a class generated for {@code base} and {@code extra} has only as stubs that throw "not
     * implemented yet", by the interface that declares them (the self test's guard).
     */
    static java.util.List<String> stubs(Class<?> base, Class<?>... extra) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Method m :
                missingMethods(base, java.util.List.of(extra), new HashSet<>()).values()) {
            boolean clone = m.getName().equals("clone") && m.getParameterCount() == 0 && concreteClone(base) != null;
            if (!clone && !(m.isBridge() && covariant(m) != null)) {
                out.add(m.getDeclaringClass().getSimpleName() + "." + m.getName());
            }
        }
        return out;
    }

    /** Methods that call the inherited {@link Mirrored} one, declared on the generated class itself. */
    private static void mirrorMethods(
            java.lang.classfile.ClassBuilder cb, Class<?> base, java.util.List<Class<?>> extra) {
        // Plugins discover enum properties by reflection. Expose only those on this block's data interface.
        Set<String> properties = Set.of();
        if (BlockProperties.class.isAssignableFrom(base)) {
            properties = new HashSet<>();
            for (Class<?> data : extra) {
                for (Method property : data.getMethods()) {
                    properties.add(key(property));
                }
            }
        }
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            if (facade(c)) {
                // Read from the class file: the signatures name Mojang's types (CraftServer.getServer()),
                // so only with NMS mode, where reflection over them can load those types.
                ClassDesc owner = ClassDesc.of(c.getName());
                for (var m : NmsMode.attached()
                        ? mirroredFromClassFile(c)
                        : java.util.List.<java.lang.classfile.MethodModel>of()) {
                    MethodTypeDesc type = m.methodTypeSymbol();
                    cb.withMethodBody(m.methodName().stringValue(), type, ClassFile.ACC_PUBLIC, code -> {
                        code.aload(0);
                        int slot = 1;
                        for (ClassDesc p : type.parameterList()) {
                            var kind = java.lang.classfile.TypeKind.from(p);
                            code.loadLocal(kind, slot);
                            slot += kind.slotSize();
                        }
                        code.invokespecial(owner, m.methodName().stringValue(), type);
                        code.return_(java.lang.classfile.TypeKind.from(type.returnType()));
                    });
                }
                continue;
            }
            for (Method m : c.getDeclaredMethods()) {
                if ((m.isAnnotationPresent(Mirrored.class)
                                || (c == BlockProperties.class
                                        && Modifier.isProtected(m.getModifiers())
                                        && properties.contains(key(m))))
                        && !Modifier.isAbstract(m.getModifiers())) {
                    MethodTypeDesc type = MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                            .describeConstable()
                            .orElseThrow();
                    ClassDesc owner = ClassDesc.of(c.getName());
                    cb.withMethodBody(m.getName(), type, ClassFile.ACC_PUBLIC, code -> {
                        code.aload(0);
                        int slot = 1;
                        for (Class<?> p : m.getParameterTypes()) {
                            var kind = java.lang.classfile.TypeKind.from(p);
                            code.loadLocal(kind, slot);
                            slot += kind.slotSize();
                        }
                        code.invokespecial(owner, m.getName(), type);
                        code.return_(java.lang.classfile.TypeKind.from(m.getReturnType()));
                    });
                }
            }
        }
    }

    /** The still-abstract methods: a covariant clone() calls the base's, every other one throws. */
    private static void stubMissing(
            java.lang.classfile.ClassBuilder cb, Class<?> base, Map<String, Method> missing, String api) {
        for (Method m : missing.values()) {
            MethodTypeDesc type = MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                    .describeConstable()
                    .orElseThrow();
            Method copy = m.getName().equals("clone") && m.getParameterCount() == 0 ? concreteClone(base) : null;
            if (copy != null) {
                // An interface's covariant clone() (EnchantmentStorageMeta clone()): the base's
                // clone, whose object is of this class and so implements the interface.
                ClassDesc ret = ClassDesc.of(m.getReturnType().getName());
                MethodTypeDesc baseType =
                        MethodTypeDesc.of(ClassDesc.of(copy.getReturnType().getName()));
                cb.withMethodBody(
                        "clone",
                        type,
                        ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .invokevirtual(
                                        ClassDesc.of(copy.getDeclaringClass().getName()), "clone", baseType)
                                .checkcast(ret)
                                .areturn());
                continue;
            }
            Method covariant = m.isBridge() ? covariant(m) : null;
            if (covariant != null) {
                // An API interface's bridge (InventoryHolder.getInventory() of an AbstractHorse): the
                // covariant method it stands for, which the layer implements or stubs.
                MethodTypeDesc target = MethodType.methodType(covariant.getReturnType(), covariant.getParameterTypes())
                        .describeConstable()
                        .orElseThrow();
                ClassDesc owner = ClassDesc.of(covariant.getDeclaringClass().getName());
                cb.withMethodBody(m.getName(), type, ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    int slot = 1;
                    for (Class<?> p : m.getParameterTypes()) {
                        var kind = java.lang.classfile.TypeKind.from(p);
                        code.loadLocal(kind, slot);
                        slot += kind.slotSize();
                    }
                    code.invokeinterface(owner, covariant.getName(), target);
                    code.return_(java.lang.classfile.TypeKind.from(m.getReturnType()));
                });
                continue;
            }
            String message = "Open Bukkit Layer: " + m.getDeclaringClass().getSimpleName() + "." + m.getName()
                    + " is not implemented yet (" + api + ")";
            int flags = Modifier.isProtected(m.getModifiers()) ? ClassFile.ACC_PROTECTED : ClassFile.ACC_PUBLIC;
            cb.withMethodBody(
                    m.getName(),
                    type,
                    flags,
                    code -> code.new_(UOE)
                            .dup()
                            .ldc(message)
                            .invokespecial(
                                    UOE,
                                    ConstantDescs.INIT_NAME,
                                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))
                            .athrow());
        }
    }

    /** The method a bridge with only a wider return type stands for, in the bridge's interface; null otherwise. */
    private static Method covariant(Method bridge) {
        for (Method m : bridge.getDeclaringClass().getDeclaredMethods()) {
            if (!m.isBridge()
                    && m.getName().equals(bridge.getName())
                    && java.util.Arrays.equals(m.getParameterTypes(), bridge.getParameterTypes())
                    && bridge.getReturnType().isAssignableFrom(m.getReturnType())) {
                return m;
            }
        }
        return null;
    }

    private static final ClassDesc ISE = ClassDesc.of("java.lang.IllegalStateException");
    /**
     * By name: {@code VEntity.class} here would load the CraftBukkit entity classes when the layer
     * starts, before NMS mode can give them {@code getHandle()} (GrimAC looks it up).
     */
    private static final ClassDesc ENTITY = ClassDesc.of("org.openbukkit.VEntity");

    /**
     * Entities: every API method the layer implements gets an override that calls it and, when
     * it throws {@link IllegalStateException} because the entity is gone (removed, dead,
     * unloaded, a player who left), answers as Paper's detached entity does instead: writes do
     * nothing, reads answer an empty value ({@link VEntity#gone}). Nothing changes while the
     * entity exists; the exception's other causes are thrown on.
     */
    private static void goneGuards(
            java.lang.classfile.ClassBuilder cb,
            Class<?> base,
            java.util.List<Class<?>> extra,
            Set<Class<?>> seen,
            Set<String> skip,
            ClassDesc parent) {
        Set<String> inClass = new HashSet<>();
        Set<String> finals = new HashSet<>();
        Set<String> inBaseMixins = new HashSet<>();
        Deque<Class<?>> mixins = new ArrayDeque<>();
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            if (facade(c)) {
                // their mirrored methods are declared already; their other methods are no API
                for (var m : NmsMode.attached()
                        ? mirroredFromClassFile(c)
                        : java.util.List.<java.lang.classfile.MethodModel>of()) {
                    finals.add(m.methodName().stringValue() + m.methodType().stringValue());
                }
                continue;
            }
            for (Method m : c.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (!Modifier.isAbstract(mod) && !Modifier.isStatic(mod)) {
                    boolean own =
                            Modifier.isFinal(mod) || !Modifier.isPublic(mod) || m.isAnnotationPresent(Mirrored.class);
                    (own ? finals : inClass).add(key(m));
                }
            }
            mixins.addAll(java.util.List.of(c.getInterfaces()));
        }
        defaults(mixins, inBaseMixins::add);
        Map<String, Class<?>> inExtra = new java.util.HashMap<>();
        for (Class<?> i : extra) {
            // Of two mixins the one that extends the other answers, as Java chooses between them.
            defaults(
                    new ArrayDeque<>(java.util.List.of(i)),
                    k -> inExtra.merge(k, i, (a, b) -> a.isAssignableFrom(b) ? b : a));
        }
        Set<String> done = new HashSet<>(skip);
        for (Class<?> i : seen) {
            if (i.getName().startsWith("org.openbukkit.") || !Modifier.isPublic(i.getModifiers())) {
                continue;
            }
            for (Method m : i.getDeclaredMethods()) {
                String k = key(m);
                if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || finals.contains(k) || !done.add(k)) {
                    continue;
                }
                Class<?> owner = inClass.contains(k) ? null : inExtra.get(k);
                if (owner == null && !inClass.contains(k) && !inBaseMixins.contains(k)) {
                    continue;
                }
                guard(cb, m, owner == null ? parent : ClassDesc.of(owner.getName()), owner != null);
            }
        }
    }

    /** The keys of the default methods of the layer's interfaces among {@code todo} and their super-interfaces. */
    private static void defaults(Deque<Class<?>> todo, java.util.function.Consumer<String> out) {
        Set<Class<?>> visited = new HashSet<>();
        while (!todo.isEmpty()) {
            Class<?> i = todo.pop();
            if (!visited.add(i) || !i.getName().startsWith("org.openbukkit.")) {
                continue;
            }
            for (Method m : i.getDeclaredMethods()) {
                if (m.isDefault()) {
                    out.accept(key(m));
                }
            }
            todo.addAll(java.util.List.of(i.getInterfaces()));
        }
    }

    private static void guard(java.lang.classfile.ClassBuilder cb, Method m, ClassDesc owner, boolean iface) {
        MethodTypeDesc type = MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                .describeConstable()
                .orElseThrow();
        var ret = java.lang.classfile.TypeKind.from(m.getReturnType());
        String getKey = detachedGetter(m);
        String setKey = detachedSetter(m);
        boolean notNull = ret == java.lang.classfile.TypeKind.REFERENCE && notNull(m);
        cb.withMethodBody(m.getName(), type, ClassFile.ACC_PUBLIC, code -> {
            if (getKey != null) {
                // a value a plugin set while the entity was gone answers as on Paper's detached entity
                var live = code.newLabel();
                Class<?> r = m.getReturnType();
                code.aload(0)
                        .ldc(getKey)
                        .ldc(ClassDesc.ofDescriptor(boxed(r).descriptorString()))
                        .loadConstant(r.isPrimitive() ? 1 : 0)
                        .invokestatic(
                                ENTITY,
                                "detachedHas",
                                MethodTypeDesc.of(
                                        ConstantDescs.CD_boolean,
                                        ConstantDescs.CD_Object,
                                        ConstantDescs.CD_String,
                                        ConstantDescs.CD_Class,
                                        ConstantDescs.CD_boolean))
                        .ifeq(live)
                        .aload(0)
                        .ldc(getKey)
                        .invokestatic(
                                ENTITY,
                                "detached",
                                MethodTypeDesc.of(
                                        ConstantDescs.CD_Object, ConstantDescs.CD_Object, ConstantDescs.CD_String))
                        .checkcast(ClassDesc.ofDescriptor(boxed(r).descriptorString()));
                if (r.isPrimitive()) {
                    code.invokevirtual(
                            ClassDesc.ofDescriptor(boxed(r).descriptorString()),
                            r.getName() + "Value",
                            MethodTypeDesc.of(ClassDesc.ofDescriptor(r.descriptorString())));
                }
                code.return_(ret).labelBinding(live);
            }
            if (writes(m)) writeStored(code, m, type, ret);
            var start = code.newLabel();
            var end = code.newLabel();
            var handler = code.newLabel();
            code.labelBinding(start);
            code.aload(0);
            loadArguments(code, m);
            code.invokespecial(owner, m.getName(), type, iface);
            code.labelBinding(end);
            code.return_(ret);
            code.labelBinding(handler);
            int thrown = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
            code.astore(thrown);
            code.aload(0);
            code.aload(thrown);
            code.invokestatic(ENTITY, "gone", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, ISE));
            var again = code.newLabel();
            var againEnd = code.newLabel();
            var unanswered = code.newLabel();
            if (reads(m)) {
                // the entity left the world during the call: its kept state answers now
                code.labelBinding(again);
                code.aload(0).invokespecial(owner, m.getName(), type, iface);
                code.labelBinding(againEnd);
                code.return_(ret);
                code.labelBinding(unanswered);
                code.astore(thrown);
            }
            if (setKey != null) {
                Class<?> p = m.getParameterTypes()[0];
                code.aload(0).ldc(setKey).loadLocal(java.lang.classfile.TypeKind.from(p), 1);
                if (p.isPrimitive()) {
                    code.invokestatic(
                            ClassDesc.ofDescriptor(boxed(p).descriptorString()),
                            "valueOf",
                            MethodTypeDesc.of(
                                    ClassDesc.ofDescriptor(boxed(p).descriptorString()),
                                    ClassDesc.ofDescriptor(p.descriptorString())));
                }
                code.invokestatic(
                        ENTITY,
                        "detach",
                        MethodTypeDesc.of(
                                ConstantDescs.CD_void,
                                ConstantDescs.CD_Object,
                                ConstantDescs.CD_String,
                                ConstantDescs.CD_Object));
            }
            switch (ret) {
                case VOID -> {}
                case LONG -> code.lconst_0();
                case FLOAT -> code.fconst_0();
                case DOUBLE -> code.dconst_0();
                case REFERENCE -> {
                    code.aload(0).ldc(ClassDesc.ofDescriptor(m.getReturnType().descriptorString()));
                    if (notNull) {
                        code.aload(thrown);
                    } else {
                        code.aconst_null();
                    }
                    code.invokestatic(
                                    ENTITY,
                                    "goneValue",
                                    MethodTypeDesc.of(
                                            ConstantDescs.CD_Object,
                                            ConstantDescs.CD_Object,
                                            ConstantDescs.CD_Class,
                                            ISE))
                            .checkcast(ClassDesc.ofDescriptor(m.getReturnType().descriptorString()));
                }
                default -> code.iconst_0();
            }
            code.return_(ret);
            code.exceptionCatch(start, end, handler, ISE);
            if (reads(m)) code.exceptionCatch(again, againEnd, unanswered, ISE);
        });
    }

    private static void loadArguments(CodeBuilder code, Method m) {
        int slot = 1;
        for (Class<?> p : m.getParameterTypes()) {
            var kind = java.lang.classfile.TypeKind.from(p);
            code.loadLocal(kind, slot);
            slot += kind.slotSize();
        }
    }

    /**
     * An entity stored with its unloaded chunk, which Paper still has as an object: the write goes to
     * it first ({@link UnloadedEntities#open}), then to the state its facade keeps. One that is in the
     * world after it has the write already.
     */
    private static void writeStored(CodeBuilder code, Method m, MethodTypeDesc type, java.lang.classfile.TypeKind ret) {
        MethodTypeDesc ends = MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object);
        var here = code.newLabel();
        var start = code.newLabel();
        var end = code.newLabel();
        var failed = code.newLabel();
        int stored = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
        code.aload(0)
                .invokestatic(
                        ENTITY, "openUnloaded", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object))
                .astore(stored)
                .aload(stored)
                .ifnull(here);
        boolean answers = ret != java.lang.classfile.TypeKind.VOID;
        int answer = answers ? code.allocateLocal(ret) : 0;
        code.labelBinding(start);
        code.aload(stored).checkcast(ClassDesc.of(m.getDeclaringClass().getName()));
        loadArguments(code, m);
        code.invokeinterface(ClassDesc.of(m.getDeclaringClass().getName()), m.getName(), type);
        if (answers) code.storeLocal(ret, answer);
        code.labelBinding(end);
        code.aload(0).invokestatic(ENTITY, "closeUnloaded", ends).ifeq(here);
        if (answers) code.loadLocal(ret, answer);
        code.return_(ret);
        code.labelBinding(failed);
        code.aload(0).invokestatic(ENTITY, "closeUnloaded", ends).pop().athrow();
        code.exceptionCatchAll(start, end, failed);
        code.labelBinding(here);
    }

    private static final java.util.regex.Pattern WRITES =
            java.util.regex.Pattern.compile("(set|add|clear|damage|heal|registerAttribute|remove(?=.))(?!Passenger).*");

    /** Whether {@code m} changes the entity; {@code remove()} and rides have their own way ({@link UnloadedEntities}), teleports Paper refuses. */
    private static boolean writes(Method m) {
        return detachedSetter(m) != null || WRITES.matcher(m.getName()).matches();
    }

    /** Whether {@code m} is a getter ({@code getX}, {@code isX}, {@code hasX}, a name): a second call changes nothing. */
    private static boolean reads(Method m) {
        String n = m.getName();
        String property = detachedGetter(m);
        return property != null && !property.equals(n)
                || m.getParameterCount() == 0 && (n.equals("name") || n.equals("customName"));
    }

    /**
     * Whether the API promises that {@code m} never returns null: its return is annotated
     * {@code @NotNull} (JetBrains, kept in the class file only) or {@code @NonNull} (JSpecify).
     * A gone entity's guard must then answer a value or throw ({@link VEntity#goneValue}), as
     * Paper's detached entity never answers null there.
     */
    static boolean notNull(Method m) {
        return NOT_NULL.computeIfAbsent(m.getDeclaringClass(), Impl::notNullMethods)
                .contains(m.getName()
                        + MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                                .toMethodDescriptorString());
    }

    private static final Map<Class<?>, Set<String>> NOT_NULL = new ConcurrentHashMap<>();

    /** The methods of {@code c} whose return is annotated non-null, by name and descriptor. */
    private static Set<String> notNullMethods(Class<?> c) {
        String resource = "/" + c.getName().replace('.', '/') + ".class";
        try (java.io.InputStream in = c.getResourceAsStream(resource)) {
            if (in == null) {
                return Set.of();
            }
            Set<String> out = new HashSet<>();
            for (var m : ClassFile.of().parse(in.readAllBytes()).methods()) {
                boolean marked = false;
                for (var a : m.attributes()) {
                    switch (a) {
                        case java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute r ->
                            marked |= r.annotations().stream().anyMatch(x -> nonNullName(x.className()));
                        case java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute r ->
                            marked |= r.annotations().stream().anyMatch(x -> nonNullName(x.className()));
                        case java.lang.classfile.attribute.RuntimeInvisibleTypeAnnotationsAttribute r ->
                            marked |= r.annotations().stream().anyMatch(Impl::nonNullReturn);
                        case java.lang.classfile.attribute.RuntimeVisibleTypeAnnotationsAttribute r ->
                            marked |= r.annotations().stream().anyMatch(Impl::nonNullReturn);
                        default -> {}
                    }
                }
                if (marked) {
                    out.add(m.methodName().stringValue() + m.methodType().stringValue());
                }
            }
            return out;
        } catch (java.io.IOException e) {
            return Set.of();
        }
    }

    private static boolean nonNullReturn(java.lang.classfile.TypeAnnotation t) {
        return t.targetInfo().targetType() == java.lang.classfile.TypeAnnotation.TargetType.METHOD_RETURN
                && t.targetPath().isEmpty()
                && nonNullName(t.annotation().className());
    }

    private static boolean nonNullName(java.lang.classfile.constantpool.Utf8Entry name) {
        String n = name.stringValue();
        return n.equals("Lorg/jetbrains/annotations/NotNull;") || n.equals("Lorg/jspecify/annotations/NonNull;");
    }

    /** The property a getter ({@code getX}, {@code isX}, {@code hasX} or {@code x()}) reads, null for other methods. */
    private static String detachedGetter(Method m) {
        if (m.getParameterCount() != 0 || m.getReturnType() == void.class) {
            return null;
        }
        String n = m.getName();
        for (String prefix : new String[] {"get", "is", "has"}) {
            if (n.length() > prefix.length()
                    && n.startsWith(prefix)
                    && Character.isUpperCase(n.charAt(prefix.length()))) {
                return n.substring(prefix.length());
            }
        }
        return n;
    }

    /**
     * The property a one-argument void setter ({@code setX(v)}, or {@code x(v)} next to a getter
     * {@code x()}) or a {@code setX(v, fireEvent)} next to {@code getX()} writes, null for other methods.
     */
    private static String detachedSetter(Method m) {
        if (m.getParameterCount() == 2 && m.getParameterTypes()[1] == boolean.class) {
            // setX(value, fireEvent): Paper's detached entity keeps the value as setX(value) does
            String n = m.getName();
            String key =
                    n.length() > 3 && n.startsWith("set") && Character.isUpperCase(n.charAt(3)) ? n.substring(3) : null;
            try {
                return key != null
                                && m.getReturnType() == void.class
                                && m.getDeclaringClass().getMethod("get" + key).getReturnType()
                                        == m.getParameterTypes()[0]
                        ? key
                        : null;
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
        if (m.getParameterCount() != 1 || m.getReturnType() != void.class) {
            return null;
        }
        String n = m.getName();
        if (n.length() > 3 && n.startsWith("set") && Character.isUpperCase(n.charAt(3))) {
            return n.substring(3);
        }
        try {
            return m.getDeclaringClass().getMethod(n).getReturnType() == m.getParameterTypes()[0] ? n : null;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Class<?> boxed(Class<?> c) {
        return c.isPrimitive() ? MethodType.methodType(c).wrap().returnType() : c;
    }

    /** The public, non-bridge clone() of a base class, null when it has none. */
    private static Method concreteClone(Class<?> base) {
        for (Class<?> c = base; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals("clone")
                        && m.getParameterCount() == 0
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && Modifier.isPublic(m.getModifiers())
                        && !Modifier.isAbstract(m.getModifiers())
                        && !m.getReturnType().isPrimitive()) {
                    return m;
                }
            }
        }
        return null;
    }

    private static String apiName(Class<?> base) {
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                if (!i.getName().startsWith("org.openbukkit")) {
                    return i.getName();
                }
            }
        }
        return base.getName();
    }
}
