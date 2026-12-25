// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.boot;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.function.Predicate;

/**
 * The class loader of the API layer: the layer's jar, the Paper API and its libraries. In NMS
 * mode it also hands out the classes of Mojang's loader ({@link #attach}): the packages that
 * loader owns go there directly, and a class the layer does not have is looked up there last
 * (Mojang's bundled libraries, as on Paper's class path). Without NMS mode it behaves like a
 * plain {@link URLClassLoader}.
 */
public final class LayerLoader extends URLClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    private volatile ClassLoader nms;
    private volatile Predicate<String> owned = name -> false;

    /** This loader without the hand-over to Mojang's loader: the parent Mojang's loader uses. */
    private final ClassLoader own = new ClassLoader("openbukkit-own", null) {
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            return LayerLoader.this.loadOwn(name, resolve);
        }

        @Override
        public URL getResource(String name) {
            return LayerLoader.this.findResourceOwn(name);
        }
    };

    LayerLoader(URL[] urls, ClassLoader parent) {
        super("openbukkit", urls, parent);
    }

    /** The view of this loader for Mojang's loader (never hands classes back to it). */
    public ClassLoader own() {
        return own;
    }

    /** Hands the packages {@code owned} names over to {@code nms} from now on. */
    public void attach(ClassLoader nms, Predicate<String> owned) {
        this.owned = owned;
        this.nms = nms;
    }

    /** Whether NMS mode attached Mojang's loader. */
    public boolean attached() {
        return nms != null;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.equals(LayerLoader.class.getName())) {
            // The layer's jar has this class too: the layer must see this one (NmsMode attaches to it).
            return LayerLoader.class;
        }
        ClassLoader n = nms;
        if (n != null && owned.test(name)) {
            return n.loadClass(name);
        }
        try {
            return loadOwn(name, resolve);
        } catch (ClassNotFoundException e) {
            if (n == null) {
                throw e;
            }
            return n.loadClass(name);
        }
    }

    private Class<?> loadOwn(String name, boolean resolve) throws ClassNotFoundException {
        return super.loadClass(name, resolve);
    }

    /**
     * The CraftBukkit entity classes and the Mojang type of their {@code getHandle()}. Without NMS
     * mode they declare no member that names Mojang's types (plugins reflect over them, LuckPerms);
     * in NMS mode they declare {@code getHandle()} as on Paper, for plugins that look it up with
     * {@code getDeclaredMethod} (ViaVersion, LevelledMobs).
     */
    private static final java.util.Map<String, String> HANDLES = java.util.Map.of(
            "org.bukkit.craftbukkit.entity.CraftEntity", "net/minecraft/world/entity/Entity",
            "org.bukkit.craftbukkit.entity.CraftLivingEntity", "net/minecraft/world/entity/LivingEntity",
            "org.bukkit.craftbukkit.entity.CraftHumanEntity", "net/minecraft/world/entity/player/Player",
            "org.bukkit.craftbukkit.entity.CraftPlayer", "net/minecraft/server/level/ServerPlayer");

    /**
     * The superclasses of the CraftBukkit entity, world and block classes that declare their members
     * naming Mojang's types. Without NMS mode those members are left out, so that {@code getMethod("getHandle")}
     * on a player's or world's class fails with {@link NoSuchMethodException} (WorldGuard, Orbital
     * Strike Cannon fall back on it)
     * instead of a {@link NoClassDefFoundError}.
     */
    private static final java.util.Set<String> MOJANG_MEMBERS = java.util.Set.of(
            "org.bukkit.craftbukkit.entity.CraftEntityHandle",
            "org.bukkit.craftbukkit.entity.CraftLivingEntityHandle",
            "org.bukkit.craftbukkit.entity.CraftHumanEntityHandle",
            "org.bukkit.craftbukkit.entity.CraftPlayerHandle",
            "org.bukkit.craftbukkit.CraftWorld",
            "org.bukkit.craftbukkit.block.CraftBlock",
            "org.bukkit.craftbukkit.block.CraftBlockState",
            "org.bukkit.craftbukkit.block.CraftBlockEntityState");

    /**
     * Whether a class's members naming Mojang's types are left out without NMS mode: those of
     * {@link #MOJANG_MEMBERS} and the CraftBukkit entity hierarchy ({@code CraftMob.getHandle()}),
     * which plugins test entities against ({@code instanceof CraftMob}) also without NMS mode.
     */
    private static boolean mojangMembers(String name) {
        return MOJANG_MEMBERS.contains(name)
                || (name.startsWith("org.bukkit.craftbukkit.entity.") && name.indexOf('$') < 0)
                || name.equals("org.bukkit.craftbukkit.damage.CraftDamageSource");
    }

    /**
     * Fields of the layer's libraries that Paper's builds of them make public, by class: plugins
     * compiled against Paper read them directly (Dream Displays reads a command node's requirement).
     * Paper's brigadier also has {@code CommandNode.removeCommand(String)} ({@link #withRemoveCommand}),
     * which plugins call to unregister their commands (Typewriter).
     */
    private static final java.util.Map<String, java.util.Set<String>> OPENED =
            java.util.Map.of("com.mojang.brigadier.tree.CommandNode", java.util.Set.of("requirement"));

    /**
     * CraftBukkit helpers that only convert to and from Mojang's types. Without NMS mode they are
     * not there, as before the layer had them: plugins that look one up by name (Multiverse-Core's
     * {@code CraftSpawnCategory}) and then over its methods take their path for servers without them.
     */
    private static final java.util.Set<String> NMS_ONLY = java.util.Set.of(
            "org.bukkit.craftbukkit.CraftSound",
            "org.bukkit.craftbukkit.block.CraftBlockType",
            "org.bukkit.craftbukkit.inventory.CraftContainer",
            "org.bukkit.craftbukkit.inventory.CraftItemType",
            "org.bukkit.craftbukkit.util.CraftLocation",
            "org.bukkit.craftbukkit.util.CraftSpawnCategory",
            "org.bukkit.craftbukkit.util.CraftVector");

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        boolean attached = nms != null;
        if (!attached && NMS_ONLY.contains(name)) {
            throw new ClassNotFoundException(name);
        }
        if (OPENED.containsKey(name)) {
            return defineOpened(name);
        }
        boolean meta = name.equals(META_ITEM);
        if (!meta && (attached ? !HANDLES.containsKey(name) : !mojangMembers(name))) {
            return super.findClass(name);
        }
        URL url = findResource(name.replace('.', '/') + ".class");
        if (url == null) {
            throw new ClassNotFoundException(name);
        }
        try (java.io.InputStream in = url.openStream()) {
            byte[] bytes = in.readAllBytes();
            bytes = meta
                    ? metaTexts(bytes, attached)
                    : attached ? declareHandle(name, bytes) : withoutMojangMembers(name, bytes);
            return defineClass(name, bytes, 0, bytes.length);
        } catch (java.io.IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    private static final String META_ITEM = "org.bukkit.craftbukkit.inventory.CraftMetaItem";

    /**
     * {@code CraftMetaItem} with its {@code displayName} declared as Mojang's {@code Component}, as on
     * Paper, or without NMS mode as Adventure's: plugins read the field's type to tell what to set.
     */
    public static byte[] metaTexts(byte[] bytes, boolean mojang) {
        java.lang.constant.ClassDesc text = java.lang.constant.ClassDesc.of(
                mojang ? "net.minecraft.network.chat.Component" : "net.kyori.adventure.text.Component");
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
        java.lang.classfile.CodeTransform typed = (code, e) -> {
            if (e instanceof java.lang.classfile.instruction.FieldInstruction f
                    && f.name().equalsString("displayName")) {
                if (f.opcode() == java.lang.classfile.Opcode.PUTFIELD) {
                    code.checkcast(text);
                }
                code.fieldAccess(f.opcode(), f.owner().asSymbol(), "displayName", text);
            } else {
                code.with(e);
            }
        };
        return cf.transformClass(cf.parse(bytes), (cb, e) -> {
            if (e instanceof java.lang.classfile.FieldModel f && f.fieldName().equalsString("displayName")) {
                cb.withField("displayName", text, f.flags().flagsMask());
            } else if (e instanceof java.lang.classfile.MethodModel m) {
                cb.transformMethod(m, java.lang.classfile.MethodTransform.transformingCode(typed));
            } else {
                cb.with(e);
            }
        });
    }

    private Class<?> defineOpened(String name) throws ClassNotFoundException {
        URL url = findResource(name.replace('.', '/') + ".class");
        if (url == null) {
            throw new ClassNotFoundException(name);
        }
        try (java.io.InputStream in = url.openStream()) {
            java.util.Set<String> fields = OPENED.get(name);
            java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
            byte[] bytes = cf.transformClass(cf.parse(in.readAllBytes()), (cb, e) -> {
                if (e instanceof java.lang.classfile.FieldModel f
                        && fields.contains(f.fieldName().stringValue())) {
                    int flags = f.flags().flagsMask()
                            & ~(java.lang.classfile.ClassFile.ACC_PRIVATE
                                    | java.lang.classfile.ClassFile.ACC_PROTECTED);
                    cb.withField(f.fieldName(), f.fieldType(), fb -> {
                        fb.withFlags(flags | java.lang.classfile.ClassFile.ACC_PUBLIC);
                        f.forEach(fe -> {
                            if (!(fe instanceof java.lang.classfile.AccessFlags)) {
                                fb.with(fe);
                            }
                        });
                    });
                } else {
                    cb.with(e);
                }
            });
            if (name.equals("com.mojang.brigadier.tree.CommandNode")) {
                bytes = withRemoveCommand(bytes);
            }
            return defineClass(name, bytes, 0, bytes.length);
        } catch (java.io.IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    /**
     * Brigadier's {@code CommandNode} with Paper's {@code removeCommand(String)}: the child of that
     * name goes from the node's children, literals and arguments.
     */
    public static byte[] withRemoveCommand(byte[] bytes) {
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
        java.lang.constant.ClassDesc node = java.lang.constant.ClassDesc.of("com.mojang.brigadier.tree.CommandNode");
        java.lang.constant.ClassDesc map = java.lang.constant.ClassDesc.of("java.util.Map");
        java.lang.constant.MethodTypeDesc remove = java.lang.constant.MethodTypeDesc.of(
                java.lang.constant.ConstantDescs.CD_Object, java.lang.constant.ConstantDescs.CD_Object);
        return cf.transformClass(
                cf.parse(bytes),
                java.lang.classfile.ClassTransform.endHandler(cb -> cb.withMethodBody(
                        "removeCommand",
                        java.lang.constant.MethodTypeDesc.of(
                                java.lang.constant.ConstantDescs.CD_void, java.lang.constant.ConstantDescs.CD_String),
                        java.lang.classfile.ClassFile.ACC_PUBLIC,
                        code -> {
                            for (String field : new String[] {"children", "literals", "arguments"}) {
                                code.aload(0)
                                        .getfield(node, field, map)
                                        .aload(1)
                                        .invokeinterface(map, "remove", remove)
                                        .pop();
                            }
                            code.return_();
                        })));
    }

    /** The class file of a class of {@link #mojangMembers} without the methods whose signature names Mojang's types ({@link #mojangTypes}). */
    public static byte[] withoutMojangMembers(String name, byte[] bytes) {
        if (!mojangMembers(name)) {
            return bytes;
        }
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
        return cf.transformClass(
                cf.parse(bytes),
                java.lang.classfile.ClassTransform.dropping(e -> e instanceof java.lang.classfile.MethodModel m
                        && mojangTypes(m.methodType().stringValue())));
    }

    /** Whether a signature names a type of Mojang's server jar or its libraries (authlib), absent without NMS mode. */
    public static boolean mojangTypes(String descriptor) {
        return descriptor.contains("Lnet/minecraft/") || descriptor.contains("Lcom/mojang/authlib/");
    }

    /**
     * The class file of a CraftBukkit entity class ({@link #HANDLES}) with its own {@code getHandle()},
     * which calls its superclass's; other classes unchanged. {@code CraftEntity} also gets Paper's
     * {@code static CraftEntity getEntity(CraftServer, Entity)} ({@link #withGetEntity}).
     */
    public static byte[] declareHandle(String name, byte[] bytes) {
        String handle = HANDLES.get(name);
        if (handle == null) {
            return bytes;
        }
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
        java.lang.classfile.ClassModel model = cf.parse(bytes);
        java.lang.constant.ClassDesc owner = model.superclass().orElseThrow().asSymbol();
        java.lang.constant.MethodTypeDesc type =
                java.lang.constant.MethodTypeDesc.of(java.lang.constant.ClassDesc.ofInternalName(handle));
        boolean entity = name.equals("org.bukkit.craftbukkit.entity.CraftEntity");
        return cf.transformClass(model, java.lang.classfile.ClassTransform.endHandler(cb -> {
            cb.withMethodBody(
                    "getHandle",
                    type,
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    code -> code.aload(0)
                            .invokespecial(owner, "getHandle", type)
                            .areturn());
            if (entity) {
                withGetEntity(cb, java.lang.constant.ClassDesc.ofInternalName(handle));
            }
        }));
    }

    /**
     * Paper's {@code CraftEntity.getEntity(CraftServer, Entity)}, the Bukkit object of a Mojang
     * entity (eco's {@code toBukkitEntity}): the entity's own ({@code getBukkitEntity()}). Its
     * descriptor names {@code CraftServer}, which the layer generates when the server starts, so it
     * is added here instead of compiled.
     */
    private static void withGetEntity(java.lang.classfile.ClassBuilder cb, java.lang.constant.ClassDesc entity) {
        java.lang.constant.ClassDesc craft =
                java.lang.constant.ClassDesc.of("org.bukkit.craftbukkit.entity.CraftEntity");
        cb.withMethodBody(
                "getEntity",
                java.lang.constant.MethodTypeDesc.of(
                        craft, java.lang.constant.ClassDesc.of("org.bukkit.craftbukkit.CraftServer"), entity),
                java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC,
                code -> code.aload(1)
                        .invokevirtual(entity, "getBukkitEntity", java.lang.constant.MethodTypeDesc.of(craft))
                        .areturn());
    }

    private URL findResourceOwn(String name) {
        return super.getResource(name);
    }

    @Override
    public URL getResource(String name) {
        URL url = super.getResource(name);
        ClassLoader n = nms;
        return url != null || n == null ? url : n.getResource(name);
    }
}
