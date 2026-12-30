// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.openbukkit.nms.boot.MojangLoader.Addition;
import org.openbukkit.nms.boot.MojangLoader.Field;
import org.openbukkit.nms.boot.MojangLoader.Init;
import org.openbukkit.nms.boot.MojangLoader.Member;

/**
 * More of Paper's additions to Mojang's classes ({@link MojangLoader#ADDITIONS} joins them with
 * its own): the members plugins call, found by {@code scripts/PaperAdditions.java} (Paper's
 * server jar against Mojang's, weighted by the plugins that call them). Bodies with logic are
 * Java in {@code org.openbukkit.nms.PaperMembers} ({@link #java}); overloads that only add
 * parameters Soulshale has no use for call Mojang's method ({@link #forward}).
 */
final class PaperMemberTable {
    private PaperMemberTable() {}

    private static final String MEMBERS = "org/openbukkit/nms/PaperMembers";
    private static final String ENTITY = "net/minecraft/world/entity/Entity";
    private static final String LIVING = "net/minecraft/world/entity/LivingEntity";
    private static final String LEVEL = "net/minecraft/world/level/Level";
    private static final String SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    private static final String BLOCK_GETTER = "net/minecraft/world/level/BlockGetter";
    private static final String CHUNK_ACCESS = "net/minecraft/world/level/chunk/ChunkAccess";
    private static final String CHUNK_CACHE = "net/minecraft/server/level/ServerChunkCache";
    private static final String STATE_BASE = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final String ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String DAMAGE_SOURCE = "net/minecraft/world/damagesource/DamageSource";
    private static final String SECTION_UPDATE =
            "net/minecraft/network/protocol/game/ClientboundSectionBlocksUpdatePacket";
    private static final String TAG_OUTPUT = "net/minecraft/world/level/storage/TagValueOutput";

    private static final String L_ENTITY = "Lnet/minecraft/world/entity/Entity;";
    private static final String L_POS = "Lnet/minecraft/core/BlockPos;";
    private static final String L_STATE = "Lnet/minecraft/world/level/block/state/BlockState;";
    private static final String L_FLUID = "Lnet/minecraft/world/level/material/FluidState;";
    private static final String L_CHUNK = "Lnet/minecraft/world/level/chunk/LevelChunk;";
    private static final String L_SERVER_LEVEL = "Lnet/minecraft/server/level/ServerLevel;";
    private static final String L_LEVEL = "Lnet/minecraft/world/level/Level;";
    private static final String L_ITEM_STACK = "Lnet/minecraft/world/item/ItemStack;";
    private static final String L_LIVING = "Lnet/minecraft/world/entity/LivingEntity;";
    private static final String L_HIT = "Lnet/minecraft/world/phys/BlockHitResult;";
    private static final String L_CLIP = "Lnet/minecraft/world/level/ClipContext;";
    private static final String L_EFFECT = "Lnet/minecraft/world/effect/MobEffectInstance;";
    private static final String SPAWN_REASON = "Lorg/bukkit/event/entity/CreatureSpawnEvent$SpawnReason;";
    private static final String POTION_CAUSE = "Lorg/bukkit/event/entity/EntityPotionEffectEvent$Cause;";

    /**
     * A parameter or result of a {@code PaperMembers} method: CraftBukkit's classes (not visible to
     * the nms module) and Mojang's private nested classes (public only at run time) as Object.
     */
    private static ClassDesc javaType(ClassDesc type) {
        String d = type.descriptorString();
        return d.startsWith("Lorg/bukkit/craftbukkit/")
                        || d.equals("Lnet/minecraft/server/level/ChunkMap$TrackedEntity;")
                        || d.equals(L_LOADED_WORLD)
                ? MojangLoader.OBJECT
                : type;
    }

    private static void load(CodeBuilder code, MethodTypeDesc type, int count, int slot) {
        for (int i = 0; i < count; i++) {
            TypeKind kind = TypeKind.from(type.parameterType(i));
            code.loadLocal(kind, slot);
            slot += kind.slotSize();
        }
    }

    /**
     * {@code name descriptor} of {@code owner} (an interface's: a default method) whose body is the
     * static {@code PaperMembers.target(this, args...)} (a static member: without {@code this}).
     */
    private static Member java(String owner, String name, String descriptor, String target, boolean isStatic) {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(descriptor);
        List<ClassDesc> params = new ArrayList<>();
        if (!isStatic) {
            params.add(ClassDesc.ofInternalName(owner));
        }
        type.parameterList().forEach(p -> params.add(javaType(p)));
        ClassDesc ret = javaType(type.returnType());
        MethodTypeDesc to = MethodTypeDesc.of(ret, params);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC | (isStatic ? ClassFile.ACC_STATIC : 0), code -> {
            if (!isStatic) {
                code.aload(0);
            }
            load(code, type, type.parameterCount(), isStatic ? 0 : 1);
            code.invokestatic(ClassDesc.ofInternalName(MEMBERS), target, to);
            if (!ret.equals(type.returnType())) {
                code.checkcast(type.returnType());
            }
            code.return_(TypeKind.from(type.returnType()));
        });
    }

    private static Member java(String owner, String name, String descriptor, String target) {
        return java(owner, name, descriptor, target, false);
    }

    /**
     * {@code name descriptor} of {@code owner} that calls {@code target targetDescriptor} of the
     * same class with its leading arguments (Paper's extra parameters: an event cause, a flag
     * Soulshale has no use for). A void target gives a boolean member {@code true} and an object
     * member {@code null}; a void member drops the target's result.
     */
    private static Member forward(
            String owner,
            boolean isInterface,
            boolean isStatic,
            String name,
            String descriptor,
            String target,
            String targetDescriptor) {
        MethodTypeDesc own = MethodTypeDesc.ofDescriptor(descriptor);
        MethodTypeDesc to = MethodTypeDesc.ofDescriptor(targetDescriptor);
        ClassDesc self = ClassDesc.ofInternalName(owner);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC | (isStatic ? ClassFile.ACC_STATIC : 0), code -> {
            if (!isStatic) {
                code.aload(0);
            }
            load(code, own, to.parameterCount(), isStatic ? 0 : 1);
            if (isStatic) {
                code.invokestatic(self, target, to, isInterface);
            } else if (isInterface) {
                code.invokeinterface(self, target, to);
            } else {
                code.invokevirtual(self, target, to);
            }
            TypeKind result = TypeKind.from(own.returnType());
            TypeKind given = TypeKind.from(to.returnType());
            if (result == TypeKind.VOID && given != TypeKind.VOID) {
                if (given.slotSize() == 2) {
                    code.pop2();
                } else {
                    code.pop();
                }
            } else if (result != TypeKind.VOID && given == TypeKind.VOID) {
                if (result == TypeKind.REFERENCE) {
                    code.aconst_null();
                } else {
                    code.iconst_1();
                }
            }
            code.return_(result);
        });
    }

    private static Member forward(String owner, String name, String descriptor, String targetDescriptor) {
        return forward(owner, false, false, name, descriptor, name, targetDescriptor);
    }

    private static Member forwardInterface(String owner, String name, String descriptor, String targetDescriptor) {
        return forward(owner, true, false, name, descriptor, name, targetDescriptor);
    }

    private static Member forwardStatic(String owner, String name, String descriptor, String targetDescriptor) {
        return forward(owner, false, true, name, descriptor, name, targetDescriptor);
    }

    private static Init init(String field, String descriptor, Consumer<CodeBuilder> value) {
        return new Init(field, descriptor, false, value);
    }

    private static Consumer<CodeBuilder> javaValue(String method, String descriptor) {
        return code ->
                code.invokestatic(ClassDesc.ofInternalName(MEMBERS), method, MethodTypeDesc.ofDescriptor(descriptor));
    }

    private static Map.Entry<String, Addition> add(
            String owner, List<Member> members, List<Field> fields, List<Init> inits) {
        return Map.entry(owner, new Addition(members, fields, List.of(), List.of(), inits));
    }

    private static Map.Entry<String, Addition> add(String owner, Member... members) {
        return add(owner, List.of(members), List.of(), List.of());
    }

    /**
     * Paper's {@code ClientboundSectionBlocksUpdatePacket(sectionPos, positions, states)}: the
     * changed blocks of a section, given directly.
     */
    private static Member sectionUpdate() {
        ClassDesc self = ClassDesc.ofInternalName(SECTION_UPDATE);
        ClassDesc shortSet = ClassDesc.of("it.unimi.dsi.fastutil.shorts.ShortSet");
        ClassDesc states = ClassDesc.ofDescriptor("[" + L_STATE);
        return new Member(
                "<init>",
                "(Lnet/minecraft/core/SectionPos;Lit/unimi/dsi/fastutil/shorts/ShortSet;[" + L_STATE + ")V",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .invokespecial(MojangLoader.OBJECT, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .aload(0)
                        .aload(1)
                        .putfield(self, "sectionPos", ClassDesc.of("net.minecraft.core.SectionPos"))
                        .aload(0)
                        .aload(2)
                        .invokeinterface(shortSet, "toShortArray", MethodTypeDesc.ofDescriptor("()[S"))
                        .putfield(self, "positions", ClassDesc.ofDescriptor("[S"))
                        .aload(0)
                        .aload(3)
                        .putfield(self, "states", states)
                        .return_());
    }

    private static final String COOKIE = "net/minecraft/server/network/CommonListenerCookie";
    private static final String L_KEEP_ALIVE = "Lio/papermc/paper/util/KeepAlive;";

    /**
     * Paper's {@code CommonListenerCookie} components {@code channels} (the plugin channels the
     * client registered) and {@code keepAlive}, with its constructor of seven: Mojang's five, then
     * both (NpcPlugin builds the connection of an NPC with it). Mojang's own constructor gives a
     * cookie an empty channel set and a new keep-alive state.
     */
    private static Map.Entry<String, Addition> cookie() {
        ClassDesc self = ClassDesc.ofInternalName(COOKIE);
        ClassDesc set = ClassDesc.of("java.util.Set");
        ClassDesc keepAlive = ClassDesc.ofDescriptor(L_KEEP_ALIVE);
        String mojang = "(Lcom/mojang/authlib/GameProfile;ILnet/minecraft/server/level/ClientInformation;Z"
                + "Lnet/minecraft/server/network/ClientDebugInfo;";
        Member constructor = new Member(
                ConstantDescs.INIT_NAME,
                mojang + "Ljava/util/Set;" + L_KEEP_ALIVE + ")V",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .aload(1)
                        .iload(2)
                        .aload(3)
                        .iload(4)
                        .aload(5)
                        .invokespecial(self, ConstantDescs.INIT_NAME, MethodTypeDesc.ofDescriptor(mojang + ")V"))
                        .aload(0)
                        .aload(6)
                        .putfield(self, "channels", set)
                        .aload(0)
                        .aload(7)
                        .putfield(self, "keepAlive", keepAlive)
                        .return_());
        ClassDesc hashSet = ClassDesc.of("java.util.HashSet");
        return add(
                COOKIE,
                List.of(
                        constructor,
                        MojangLoader.getter(COOKIE, "channels", "Ljava/util/Set;", "channels", "Ljava/util/Set;"),
                        MojangLoader.getter(COOKIE, "keepAlive", L_KEEP_ALIVE, "keepAlive", L_KEEP_ALIVE)),
                List.of(new Field("channels", "Ljava/util/Set;"), new Field("keepAlive", L_KEEP_ALIVE)),
                List.of(
                        init(
                                "channels",
                                "Ljava/util/Set;",
                                c -> c.new_(hashSet)
                                        .dup()
                                        .invokespecial(hashSet, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)),
                        init(
                                "keepAlive",
                                L_KEEP_ALIVE,
                                c -> c.new_(keepAlive)
                                        .dup()
                                        .invokespecial(keepAlive, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void))));
    }

    /** Paper's {@code CustomData.contains(key)}: whether the custom data has a value of that key. */
    private static Member customDataContains() {
        ClassDesc compound = ClassDesc.of("net.minecraft.nbt.CompoundTag");
        return new Member(
                "contains",
                "(Ljava/lang/String;)Z",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .getfield(ClassDesc.of("net.minecraft.world.item.component.CustomData"), "tag", compound)
                        .aload(1)
                        .invokevirtual(compound, "contains", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Z"))
                        .ireturn());
    }

    /** Paper's {@code TagValueOutput.createWrappingWithContext(reporter, registries, tag)}: an output that writes into {@code tag}. */
    private static Member wrappingOutput() {
        ClassDesc self = ClassDesc.ofInternalName(TAG_OUTPUT);
        ClassDesc provider = ClassDesc.of("net.minecraft.core.HolderGetter$Provider");
        ClassDesc ops = ClassDesc.of("com.mojang.serialization.DynamicOps");
        ClassDesc nbtOps = ClassDesc.of("net.minecraft.nbt.NbtOps");
        return new Member(
                "createWrappingWithContext",
                "(Lnet/minecraft/util/ProblemReporter;Lnet/minecraft/core/HolderGetter$Provider;"
                        + "Lnet/minecraft/nbt/CompoundTag;)L" + TAG_OUTPUT + ";",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                code -> code.new_(self)
                        .dup()
                        .aload(0)
                        .aload(1)
                        .getstatic(nbtOps, "INSTANCE", nbtOps)
                        .invokeinterface(
                                provider,
                                "createSerializationContext",
                                MethodTypeDesc.of(ClassDesc.of("net.minecraft.resources.RegistryOps"), ops))
                        .aload(2)
                        .invokespecial(
                                self,
                                ConstantDescs.INIT_NAME,
                                MethodTypeDesc.of(
                                        ConstantDescs.CD_void,
                                        ClassDesc.of("net.minecraft.util.ProblemReporter"),
                                        ops,
                                        ClassDesc.of("net.minecraft.nbt.CompoundTag")))
                        .areturn());
    }

    /** Paper's {@code BlockStateBase.asBlockData()}: the Bukkit block data of the state. */
    private static Member asBlockData() {
        ClassDesc data = ClassDesc.of("org.bukkit.craftbukkit.block.data.CraftBlockData");
        ClassDesc state = ClassDesc.ofDescriptor(L_STATE);
        return new Member(
                "asBlockData",
                "()Lorg/bukkit/craftbukkit/block/data/CraftBlockData;",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .checkcast(state)
                        .invokestatic(data, "fromData", MethodTypeDesc.of(data, state))
                        .areturn());
    }

    /**
     * {@code BlockStateBase.initCache()}: Mojang's, then Paper's field {@code shapeExceedsCube}, its
     * copy of {@code hasLargeCollisionShape()} (true until the first call).
     */
    private static Member initCache() {
        ClassDesc self = ClassDesc.ofInternalName(STATE_BASE);
        return new Member(
                "initCache",
                "()V",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .invokevirtual(self, MojangLoader.renamed("initCache"), ConstantDescs.MTD_void)
                        .aload(0)
                        .aload(0)
                        .invokevirtual(self, "hasLargeCollisionShape", MethodTypeDesc.of(ConstantDescs.CD_boolean))
                        .putfield(self, "shapeExceedsCube", ConstantDescs.CD_boolean)
                        .return_());
    }

    /** Paper's data of a world a plugin creates (a CraftBukkit-side record: Object to {@code PaperMembers}). */
    private static final String L_LOADED_WORLD = "Lio/papermc/paper/world/PaperWorldLoader$LoadedWorldData;";

    private static final String PAPER_LEVEL =
            "(Lnet/minecraft/world/level/storage/WritableLevelData;Lnet/minecraft/resources/ResourceKey;"
                + "Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/core/Holder;ZILjava/lang/String;Lorg/bukkit/generator/ChunkGenerator;"
                + "Lorg/bukkit/generator/BiomeProvider;Lorg/bukkit/World$Environment;Ljava/util/function/Supplier;"
                + "Ljava/util/concurrent/Executor;)V";
    private static final String PAPER_SERVER_LEVEL =
            "(Lnet/minecraft/server/MinecraftServer;Ljava/util/concurrent/Executor;"
                + "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/world/level/levelgen/WorldGenSettings;"
                + "Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/level/dimension/LevelStem;Ljava/util/List;Z"
                + "Lnet/minecraft/resources/ResourceKey;Lorg/bukkit/World$Environment;Lorg/bukkit/generator/ChunkGenerator;"
                + "Lorg/bukkit/generator/BiomeProvider;Lnet/minecraft/world/level/storage/SavedDataStorage;"
                    + L_LOADED_WORLD + ")V";

    /**
     * Paper's {@code Level} constructor with the Bukkit world's generator, environment and
     * settings. Only Paper's {@code ServerLevel} constructor calls it here ({@link #serverLevelInit}),
     * which fills the level's fields from the world's shadow level.
     */
    private static Member levelInit() {
        return new Member(
                ConstantDescs.INIT_NAME,
                PAPER_LEVEL,
                ClassFile.ACC_PROTECTED,
                code -> code.aload(0)
                        .invokespecial(MojangLoader.OBJECT, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .return_());
    }

    /**
     * Paper's {@code ServerLevel} constructor of a world a plugin creates (Worlds): Paper's
     * {@code Level} constructor ({@link #levelInit}), then {@code PaperMembers.newLevel(this, args...)},
     * which has Soulshale create the world.
     */
    private static Member serverLevelInit() {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(PAPER_SERVER_LEVEL);
        MethodTypeDesc level = MethodTypeDesc.ofDescriptor(PAPER_LEVEL);
        List<ClassDesc> params = new ArrayList<>();
        params.add(ClassDesc.ofInternalName(SERVER_LEVEL));
        type.parameterList().forEach(p -> params.add(javaType(p)));
        return new Member(ConstantDescs.INIT_NAME, PAPER_SERVER_LEVEL, ClassFile.ACC_PUBLIC, code -> {
            code.aload(0);
            for (ClassDesc p : level.parameterList()) {
                switch (TypeKind.from(p)) {
                    case REFERENCE -> code.aconst_null();
                    case LONG -> code.lconst_0();
                    default -> code.iconst_0();
                }
            }
            code.invokespecial(ClassDesc.ofInternalName(LEVEL), ConstantDescs.INIT_NAME, level);
            code.aload(0);
            load(code, type, type.parameterCount(), 1);
            code.invokestatic(
                    ClassDesc.ofInternalName(MEMBERS), "newLevel", MethodTypeDesc.of(ConstantDescs.CD_void, params));
            code.return_();
        });
    }

    private static final String CHAT = "net/minecraft/network/chat/PlayerChatMessage";
    /** Paper's {@code PlayerChatMessage.AdventureView}: a chat message as Adventure's {@code SignedMessage}. */
    static final String ADVENTURE_VIEW = CHAT + "$AdventureView";

    /** Paper's {@code PlayerChatMessage.adventureView()}: the message's {@link #ADVENTURE_VIEW}. */
    private static Member adventureView() {
        ClassDesc view = ClassDesc.ofInternalName(ADVENTURE_VIEW);
        return new Member(
                "adventureView",
                "()L" + ADVENTURE_VIEW + ";",
                ClassFile.ACC_PUBLIC,
                code -> code.new_(view)
                        .dup()
                        .aload(0)
                        .invokespecial(
                                view,
                                ConstantDescs.INIT_NAME,
                                MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.ofInternalName(CHAT)))
                        .areturn());
    }

    /**
     * The class file of {@link #ADVENTURE_VIEW}: it keeps the message and answers each of
     * {@code SignedMessage}'s methods through {@code PaperMembers.chat<Method>(message)}.
     */
    private static byte[] adventureViewClass() {
        ClassDesc self = ClassDesc.ofInternalName(ADVENTURE_VIEW);
        ClassDesc message = ClassDesc.ofInternalName(CHAT);
        ClassDesc members = ClassDesc.ofInternalName(MEMBERS);
        String[][] methods = {
            {"timestamp", "Ljava/time/Instant;", "chatTimestamp"},
            {"salt", "J", "chatSalt"},
            {"signature", "Lnet/kyori/adventure/chat/SignedMessage$Signature;", "chatSignature"},
            {"unsignedContent", "Lnet/kyori/adventure/text/Component;", "chatUnsignedContent"},
            {"message", "Ljava/lang/String;", "chatMessage"},
            {"identity", "Lnet/kyori/adventure/identity/Identity;", "chatIdentity"},
        };
        return ClassFile.of().build(self, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withInterfaceSymbols(ClassDesc.of("net.kyori.adventure.chat.SignedMessage"));
            cb.withField("message", message, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            cb.withMethodBody(
                    ConstantDescs.INIT_NAME,
                    MethodTypeDesc.of(ConstantDescs.CD_void, message),
                    0,
                    code -> code.aload(0)
                            .invokespecial(MojangLoader.OBJECT, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                            .aload(0)
                            .aload(1)
                            .putfield(self, "message", message)
                            .return_());
            for (String[] m : methods) {
                ClassDesc ret = ClassDesc.ofDescriptor(m[1]);
                cb.withMethodBody(
                        m[0],
                        MethodTypeDesc.of(ret),
                        ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .getfield(self, "message", message)
                                .invokestatic(members, m[2], MethodTypeDesc.of(ret, message))
                                .return_(TypeKind.from(ret)));
            }
            cb.withMethodBody(
                    "playerChatMessage",
                    MethodTypeDesc.of(message),
                    ClassFile.ACC_PUBLIC,
                    code -> code.aload(0).getfield(self, "message", message).areturn());
        });
    }

    /** Classes Paper adds to Mojang's packages, built whole: name and class file. */
    static Map<String, java.util.function.Supplier<byte[]>> classes() {
        return Map.of(
                ADVENTURE_VIEW, PaperMemberTable::adventureViewClass, TRACKED, PaperMemberTable::trackedInterface);
    }

    /** What Paper's {@code Entity} implements beside Mojang's interfaces ({@link EntityHooks} adds it). */
    static final String TRACKED = "ca/spottedleaf/moonrise/patches/entity_tracker/EntityTrackerEntity";

    /** {@link #TRACKED}, built here: its method returns a class that is private in Mojang's jar. */
    private static byte[] trackedInterface() {
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName(TRACKED),
                        cb -> cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)
                                .withMethod(
                                        "moonrise$getTrackedEntity",
                                        MethodTypeDesc.of(
                                                ClassDesc.of("net.minecraft.server.level.ChunkMap$TrackedEntity")),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT,
                                        m -> {}));
    }

    private static final String KNOCKBACK = "(DDDLnet/minecraft/world/damagesource/DamageSource;FZ";
    private static final String GET_IF_LOADED = "(" + L_POS + ")";
    private static final String TICKET = "Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;I";

    static List<Map.Entry<String, Addition>> entries() {
        List<Map.Entry<String, Addition>> all = new java.util.ArrayList<>(entries1());
        all.addAll(entries2());
        all.addAll(entries3());
        all.addAll(entries4());
        all.addAll(entries5());
        all.addAll(entries6());
        all.addAll(entries7());
        all.addAll(entries8());
        all.add(cookie());
        return List.copyOf(all);
    }

    /** Part 1 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries1() {
        return List.of(
                add(
                        "net/minecraft/server/players/UserNameToIdResolver",
                        java(
                                "net/minecraft/server/players/UserNameToIdResolver",
                                "getIfCached",
                                "(Ljava/lang/String;)Lnet/minecraft/server/players/NameAndId;",
                                "getIfCached")),
                add(
                        ITEM_STACK,
                        java(ITEM_STACK, "setItem", "(Lnet/minecraft/world/item/Item;)V", "setItem"),
                        java(
                                ITEM_STACK,
                                "hurtAndBreak",
                                "(I" + L_SERVER_LEVEL + L_LIVING + "Ljava/util/function/Consumer;)V",
                                "hurtAndBreak"),
                        java(
                                ITEM_STACK,
                                "hurtAndBreak",
                                "(I" + L_SERVER_LEVEL + L_LIVING + "Ljava/util/function/Consumer;Z)V",
                                "hurtAndBreak")),
                add(
                        "net/minecraft/world/level/LevelAccessor",
                        java(
                                "net/minecraft/world/level/LevelAccessor",
                                "getMinecraftWorld",
                                "()" + L_SERVER_LEVEL,
                                "minecraftWorld")),
                add(
                        "net/minecraft/world/level/ServerLevelAccessor",
                        forwardInterface(
                                "net/minecraft/world/level/ServerLevelAccessor",
                                "addFreshEntityWithPassengers",
                                "(" + L_ENTITY + SPAWN_REASON + ")V",
                                "(" + L_ENTITY + ")V"),
                        forward(
                                "net/minecraft/world/level/ServerLevelAccessor",
                                true,
                                false,
                                "getMinecraftWorld",
                                "()" + L_SERVER_LEVEL,
                                "getLevel",
                                "()" + L_SERVER_LEVEL)),
                add(
                        "net/minecraft/world/level/LevelWriter",
                        forwardInterface(
                                "net/minecraft/world/level/LevelWriter",
                                "addFreshEntity",
                                "(" + L_ENTITY + SPAWN_REASON + ")Z",
                                "(" + L_ENTITY + ")Z")),
                add(
                        SERVER_LEVEL,
                        List.of(
                                forward(
                                        SERVER_LEVEL,
                                        "addFreshEntity",
                                        "(" + L_ENTITY + SPAWN_REASON + ")Z",
                                        "(" + L_ENTITY + ")Z"),
                                java(SERVER_LEVEL, "getTypeKey", "()Lnet/minecraft/resources/ResourceKey;", "typeKey"),
                                java(SERVER_LEVEL, "getChunkIfLoaded", "(II)" + L_CHUNK, "chunkNow"),
                                serverLevelInit()),
                        // uuid: the Bukkit world's UID; worldGenSettings: the world's seed and dimensions (set on the
                        // shadow level)
                        List.of(
                                new Field("uuid", "Ljava/util/UUID;"),
                                new Field("worldGenSettings", "Lnet/minecraft/world/level/levelgen/WorldGenSettings;")),
                        List.of()),
                add(
                        "net/minecraft/server/MinecraftServer",
                        List.of(
                                java(
                                        "net/minecraft/server/MinecraftServer",
                                        "setWeatherParameters",
                                        "(" + L_SERVER_LEVEL + "IIZZ)V",
                                        "setWeather"),
                                java(
                                        "net/minecraft/server/MinecraftServer",
                                        "addLevel",
                                        "(" + L_SERVER_LEVEL + ")V",
                                        "addLevel"),
                                java(
                                        "net/minecraft/server/MinecraftServer",
                                        "initWorld",
                                        "(" + L_SERVER_LEVEL + "Lorg/bukkit/WorldCreator;)V",
                                        "initWorld"),
                                java(
                                        "net/minecraft/server/MinecraftServer",
                                        "prepareLevel",
                                        "(" + L_SERVER_LEVEL + ")V",
                                        "prepareLevel"),
                                java(
                                        "net/minecraft/server/MinecraftServer",
                                        "removeLevel",
                                        "(" + L_SERVER_LEVEL + ")V",
                                        "removeLevel")),
                        // currentTick: the server's tick, set each tick while NMS mode runs (PaperMembers.serverTick);
                        // worldLoaderContext: the data packs' registries (set on the shadow server);
                        // entitySchedulerTickList: the entities' task lists (set by the layer, VFolia)
                        List.of(
                                new Field("currentTick", "I", ClassFile.ACC_STATIC | ClassFile.ACC_VOLATILE),
                                new Field("worldLoaderContext", "Lnet/minecraft/server/WorldLoader$DataLoadContext;"),
                                new Field(
                                        "entitySchedulerTickList",
                                        "Lio/papermc/paper/threadedregions/EntityScheduler$EntitySchedulerTickList;")),
                        List.of()));
    }

    /** Part 2 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries2() {
        return List.of(
                add(
                        ENTITY,
                        List.of(
                                java(ENTITY, "canCollideWithBukkit", "(" + L_ENTITY + ")Z", "canCollideWithBukkit"),
                                java(ENTITY, "isCollidable", "(Z)Z", "isCollidable"),
                                java(ENTITY, "getBukkitYaw", "()F", "bukkitYaw"),
                                java(
                                        ENTITY,
                                        "moonrise$getTrackedEntity",
                                        "()Lnet/minecraft/server/level/ChunkMap$TrackedEntity;",
                                        "trackedEntity"),
                                forward(ENTITY, "igniteForSeconds", "(FZ)V", "(F)V"),
                                forward(ENTITY, "push", "(DDD" + L_ENTITY + ")V", "(DDD)V"),
                                forward(ENTITY, "stopRiding", "(Z)V", "()V")),
                        // valid: the entity is in a world (mirrors while they mirror one); the others
                        // are only kept for plugins.
                        List.of(
                                new Field("valid", "Z"),
                                new Field("generation", "Z"),
                                new Field("activatedTick", "J"),
                                new Field("projectileSource", "Lorg/bukkit/projectiles/ProjectileSource;"),
                                new Field("spawnReason", SPAWN_REASON)),
                        List.of()),
                add(
                        LIVING,
                        List.of(
                                forward(
                                        LIVING,
                                        "knockback",
                                        KNOCKBACK + L_ENTITY
                                                + "Lio/papermc/paper/event/entity/EntityKnockbackEvent$Cause;)V",
                                        KNOCKBACK + ")V"),
                                forward(
                                        LIVING,
                                        "addEffect",
                                        "(" + L_EFFECT + L_ENTITY + POTION_CAUSE + ")Z",
                                        "(" + L_EFFECT + L_ENTITY + ")Z"),
                                forward(
                                        LIVING,
                                        "addEffect",
                                        "(" + L_EFFECT + L_ENTITY + POTION_CAUSE + "Z)Z",
                                        "(" + L_EFFECT + L_ENTITY + ")Z"),
                                forward(
                                        LIVING,
                                        "addEffect",
                                        "(" + L_EFFECT + POTION_CAUSE + ")Z",
                                        "(" + L_EFFECT + ")Z"),
                                forward(
                                        LIVING,
                                        "remove",
                                        "(Lnet/minecraft/world/entity/Entity$RemovalReason;"
                                                + "Lorg/bukkit/event/entity/EntityRemoveEvent$Cause;)V",
                                        "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V")),
                        List.of(new Field("collides", "Z"), new Field("invulnerableDuration", "I")),
                        List.of(
                                init("collides", "Z", CodeBuilder::iconst_1),
                                init("invulnerableDuration", "I", c -> c.bipush(20)))));
    }

    /** Part 3 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries3() {
        return List.of(
                add(
                        "net/minecraft/world/entity/Mob",
                        List.of(),
                        List.of(new Field("aware", "Z")),
                        List.of(init("aware", "Z", CodeBuilder::iconst_1))),
                add(
                        "net/minecraft/server/level/ServerPlayer",
                        List.of(java("net/minecraft/server/level/ServerPlayer", "drop", "(Z)Z", "drop")),
                        List.of(
                                new Field("listOrder", "I"),
                                new Field("mobCounts", "[I"),
                                new Field("mobBackoffCounts", "[I")),
                        List.of(
                                init("mobCounts", "[I", javaValue("mobCounts", "()[I")),
                                init("mobBackoffCounts", "[I", javaValue("mobCounts", "()[I")))),
                add(
                        "net/minecraft/world/entity/decoration/ArmorStand",
                        forward(
                                "net/minecraft/world/entity/decoration/ArmorStand",
                                "setItemSlot",
                                "(Lnet/minecraft/world/entity/EquipmentSlot;" + L_ITEM_STACK + "Z)V",
                                "(Lnet/minecraft/world/entity/EquipmentSlot;" + L_ITEM_STACK + ")V")),
                add(
                        "net/minecraft/world/entity/player/Inventory",
                        List.of(),
                        List.of(new Field(
                                "EQUIPMENT_SLOTS_SORTED_BY_INDEX",
                                "[Lnet/minecraft/world/entity/EquipmentSlot;",
                                ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)),
                        List.of(new Init(
                                "EQUIPMENT_SLOTS_SORTED_BY_INDEX",
                                "[Lnet/minecraft/world/entity/EquipmentSlot;",
                                true,
                                javaValue("equipmentSlotsByIndex", "()[Lnet/minecraft/world/entity/EquipmentSlot;")))),
                add(
                        "net/minecraft/world/inventory/AbstractContainerMenu",
                        List.of(java(
                                "net/minecraft/world/inventory/AbstractContainerMenu",
                                "broadcastCarriedItem",
                                "()V",
                                "broadcastCarriedItem")),
                        List.of(new Field("checkReachable", "Z")),
                        List.of(init("checkReachable", "Z", CodeBuilder::iconst_1))),
                add(
                        "net/minecraft/world/inventory/AnvilMenu",
                        List.of(),
                        List.of(new Field("maximumRepairCost", "I")),
                        List.of(init("maximumRepairCost", "I", c -> c.bipush(40)))),
                add(
                        "net/minecraft/world/item/trading/MerchantOffer",
                        List.of(java(
                                "net/minecraft/world/item/trading/MerchantOffer",
                                "asBukkit",
                                "()Lorg/bukkit/craftbukkit/inventory/CraftMerchantRecipe;",
                                "bukkitOffer")),
                        List.of(new Field("ignoreDiscounts", "Z"), new Field("rewardExp", null)),
                        List.of()),
                // Paper's block capture of a level (the shadow level never captures: its blocks are Soulshale's)
                add(
                        LEVEL,
                        List.of(
                                java(LEVEL, "getBlockStateIfLoaded", GET_IF_LOADED + L_STATE, "blockStateIfLoaded"),
                                java(LEVEL, "getFluidIfLoaded", GET_IF_LOADED + L_FLUID, "fluidIfLoaded"),
                                java(LEVEL, "getChunkIfLoaded", GET_IF_LOADED + L_CHUNK, "chunkIfLoaded"),
                                java(
                                        LEVEL,
                                        "getChunkIfLoadedImmediately",
                                        "(II)Lnet/minecraft/world/level/chunk/ChunkAccess;",
                                        "chunkIfLoadedImmediately"),
                                java(LEVEL, "getChunkEntities", "(II)[Lorg/bukkit/entity/Entity;", "chunkEntities"),
                                java(
                                        LEVEL,
                                        "moonrise$getEntityLookup",
                                        "()Lca/spottedleaf/moonrise/patches/chunk_system/level/entity/EntityLookup;",
                                        "entityLookup"),
                                java(
                                        LEVEL,
                                        "paperConfig",
                                        "()Lio/papermc/paper/configuration/WorldConfiguration;",
                                        "paperConfig"),
                                java(
                                        LEVEL,
                                        "notifyAndUpdatePhysics",
                                        "(" + L_POS + L_CHUNK + L_STATE + L_STATE + L_STATE + "II)V",
                                        "notifyAndUpdatePhysics"),
                                levelInit()),
                        List.of(
                                new Field("captureBlockStates", "Z"), new Field("captureTreeGeneration", "Z"),
                                new Field("captureDrops", "Ljava/util/List;"),
                                        new Field("capturedBlockStates", "Ljava/util/Map;")),
                        List.of(init(
                                "capturedBlockStates",
                                "Ljava/util/Map;",
                                c -> c.new_(ClassDesc.of("java.util.LinkedHashMap"))
                                        .dup()
                                        .invokespecial(
                                                ClassDesc.of("java.util.LinkedHashMap"),
                                                ConstantDescs.INIT_NAME,
                                                ConstantDescs.MTD_void)))));
    }

    /** Part 4 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries4() {
        return List.of(
                add(
                        BLOCK_GETTER,
                        java(BLOCK_GETTER, "getBlockStateIfLoaded", GET_IF_LOADED + L_STATE, "blockStateIfLoaded"),
                        java(BLOCK_GETTER, "getFluidIfLoaded", GET_IF_LOADED + L_FLUID, "fluidIfLoaded"),
                        java(
                                BLOCK_GETTER,
                                "getBlockIfLoaded",
                                GET_IF_LOADED + "Lnet/minecraft/world/level/block/Block;",
                                "blockIfLoaded"),
                        forwardInterface(
                                BLOCK_GETTER, "clip", "(" + L_CLIP + L_POS + ")" + L_HIT, "(" + L_CLIP + ")" + L_HIT),
                        java(BLOCK_GETTER, "clip", "(" + L_CLIP + "Ljava/util/function/Predicate;)" + L_HIT, "clip"),
                        java(
                                BLOCK_GETTER,
                                "clip",
                                "(" + L_CLIP + L_POS + "Ljava/util/function/Predicate;)" + L_HIT,
                                "clip")),
                // Starlight's emptiness maps of a chunk: kept for plugins (Soulshale lights chunks itself)
                add(
                        CHUNK_ACCESS,
                        List.of(
                                java(CHUNK_ACCESS, "getBlockState", "(III)" + L_STATE, "blockState"),
                                MojangLoader.getter(
                                        CHUNK_ACCESS,
                                        "starlight$getBlockEmptinessMap",
                                        "[Z",
                                        "starlight$blockEmptinessMap",
                                        "[Z"),
                                MojangLoader.getter(
                                        CHUNK_ACCESS,
                                        "starlight$getSkyEmptinessMap",
                                        "[Z",
                                        "starlight$skyEmptinessMap",
                                        "[Z"),
                                MojangLoader.setter(
                                        CHUNK_ACCESS,
                                        "starlight$setBlockEmptinessMap",
                                        "starlight$blockEmptinessMap",
                                        "[Z"),
                                MojangLoader.setter(
                                        CHUNK_ACCESS,
                                        "starlight$setSkyEmptinessMap",
                                        "starlight$skyEmptinessMap",
                                        "[Z")),
                        List.of(
                                new Field("starlight$blockEmptinessMap", "[Z", ClassFile.ACC_VOLATILE),
                                new Field("starlight$skyEmptinessMap", "[Z", ClassFile.ACC_VOLATILE)),
                        List.of()),
                add(
                        "net/minecraft/world/level/chunk/LevelChunk",
                        List.of(),
                        List.of(new Field("mustNotSave", "Z")),
                        List.of()),
                add(
                        CHUNK_CACHE,
                        forward(CHUNK_CACHE, "close", "(Z)V", "()V"),
                        forward(
                                CHUNK_CACHE,
                                false,
                                false,
                                "getChunkAtIfCachedImmediately",
                                "(II)" + L_CHUNK,
                                "getChunkNow",
                                "(II)" + L_CHUNK),
                        forward(
                                CHUNK_CACHE,
                                false,
                                false,
                                "getChunkAtIfLoadedImmediately",
                                "(II)" + L_CHUNK,
                                "getChunkNow",
                                "(II)" + L_CHUNK),
                        java(CHUNK_CACHE, "addTicketAtLevel", "(" + TICKET + ")V", "addTicketAtLevel"),
                        java(CHUNK_CACHE, "removeTicketAtLevel", "(" + TICKET + ")V", "removeTicketAtLevel")));
    }

    /** Part 5 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries5() {
        return List.of(
                add(
                        "net/minecraft/world/level/storage/LevelStorageSource",
                        java(
                                "net/minecraft/world/level/storage/LevelStorageSource",
                                "readExistingSavedData",
                                "(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"
                                    + "Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/core/HolderGetter$Provider;"
                                    + "Lnet/minecraft/world/level/saveddata/SavedDataType;)Lcom/mojang/serialization/DataResult;",
                                "readExistingSavedData",
                                true)),
                add(CHAT, adventureView()),
                add(
                        "net/minecraft/world/level/block/Block",
                        java(
                                "net/minecraft/world/level/block/Block",
                                "getExpDrop",
                                "(" + L_STATE + L_SERVER_LEVEL + L_POS + L_ITEM_STACK + "Z)I",
                                "expDrop")),
                add(
                        STATE_BASE,
                        forward(
                                STATE_BASE,
                                false,
                                false,
                                "is",
                                "(Lnet/minecraft/world/level/block/Block;)Z",
                                "is",
                                "(Ljava/lang/Object;)Z"),
                        asBlockData()),
                Map.entry(
                        STATE_BASE,
                        new Addition(
                                List.of(initCache()),
                                List.of(new Field("shapeExceedsCube", "Z")),
                                List.of(),
                                List.of("initCache"),
                                List.of(init("shapeExceedsCube", "Z", CodeBuilder::iconst_1)))),
                add(
                        "net/minecraft/world/level/block/state/BlockState",
                        java(
                                "net/minecraft/world/level/block/state/BlockState",
                                "getBukkitMaterial",
                                "()Lorg/bukkit/Material;",
                                "bukkitMaterial")),
                add(
                        "net/minecraft/world/level/material/FluidState",
                        forward(
                                "net/minecraft/world/level/material/FluidState",
                                false,
                                false,
                                "is",
                                "(Lnet/minecraft/world/level/material/Fluid;)Z",
                                "is",
                                "(Ljava/lang/Object;)Z")),
                add(
                        "net/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket",
                        MojangLoader.delegate(
                                "net/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket",
                                "<init>",
                                "(" + L_CHUNK
                                        + "Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;Z)V",
                                "(" + L_CHUNK
                                        + "Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V")),
                add(SECTION_UPDATE, sectionUpdate()),
                add(
                        "net/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket",
                        java(
                                "net/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket",
                                "updateListed",
                                "(Ljava/util/UUID;Z)Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket;",
                                "updateListed",
                                true)));
    }

    /** Part 6 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries6() {
        return List.of(
                add(
                        "net/minecraft/network/syncher/SynchedEntityData",
                        java(
                                "net/minecraft/network/syncher/SynchedEntityData",
                                "packAll",
                                "()Ljava/util/List;",
                                "packAll")),
                add(
                        "net/minecraft/server/players/PlayerList",
                        forward(
                                "net/minecraft/server/players/PlayerList",
                                "remove",
                                "(Lnet/minecraft/server/level/ServerPlayer;)Lnet/kyori/adventure/text/Component;",
                                "(Lnet/minecraft/server/level/ServerPlayer;)V")),
                add(
                        "net/minecraft/world/item/component/BlocksAttacks",
                        forward(
                                "net/minecraft/world/item/component/BlocksAttacks",
                                "disable",
                                "(" + L_SERVER_LEVEL + L_LIVING + "F" + L_ITEM_STACK + L_LIVING + ")V",
                                "(" + L_SERVER_LEVEL + L_LIVING + "F" + L_ITEM_STACK + ")V")),
                add(
                        "net/minecraft/world/item/crafting/RecipeHolder",
                        java(
                                "net/minecraft/world/item/crafting/RecipeHolder",
                                "toBukkitRecipe",
                                "()Lorg/bukkit/inventory/Recipe;",
                                "bukkitRecipe")),
                add(
                        "net/minecraft/advancements/AdvancementHolder",
                        java(
                                "net/minecraft/advancements/AdvancementHolder",
                                "toBukkit",
                                "()Lorg/bukkit/advancement/Advancement;",
                                "bukkitAdvancement")),
                add(TAG_OUTPUT, wrappingOutput()),
                // Paper's per-player mob caps: Soulshale counts and spawns mobs itself.
                add(
                        "net/minecraft/server/level/ChunkMap",
                        MojangLoader.nothing("updatePlayerMobTypeMap", "(" + L_ENTITY + ")V"),
                        MojangLoader.nothing(
                                "updateFailurePlayerMobTypeMap", "(IILnet/minecraft/world/entity/MobCategory;)V")),
                add(
                        DAMAGE_SOURCE,
                        List.of(
                                java(
                                        DAMAGE_SOURCE,
                                        "knownCause",
                                        "()Lorg/bukkit/event/entity/EntityDamageEvent$DamageCause;",
                                        "knownCause"),
                                java(
                                        DAMAGE_SOURCE,
                                        "knownCause",
                                        "(Lorg/bukkit/event/entity/EntityDamageEvent$DamageCause;)L" + DAMAGE_SOURCE
                                                + ";",
                                        "knownCause")),
                        List.of(new Field(
                                "openbukkitKnownCause", "Lorg/bukkit/event/entity/EntityDamageEvent$DamageCause;")),
                        List.of()),
                add(
                        "net/minecraft/world/entity/InsideBlockEffectApplier$StepBasedCollector",
                        forward(
                                "net/minecraft/world/entity/InsideBlockEffectApplier$StepBasedCollector",
                                "advanceStep",
                                "(I" + L_POS + ")V",
                                "(I)V")),
                add(
                        "net/minecraft/world/inventory/ContainerLevelAccess",
                        java(
                                "net/minecraft/world/inventory/ContainerLevelAccess",
                                "getLocation",
                                "()Lorg/bukkit/Location;",
                                "location")),
                add(
                        "net/minecraft/world/inventory/ContainerSynchronizer",
                        MojangLoader.nothing("sendOffHandSlotChange", "()V")));
    }

    /** Part 7 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries7() {
        return List.of(
                add(
                        "net/minecraft/world/item/BoneMealItem",
                        java(
                                "net/minecraft/world/item/BoneMealItem",
                                "applyBonemeal",
                                "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;",
                                "applyBonemeal",
                                true)),
                add(
                        "net/minecraft/world/item/ProjectileWeaponItem",
                        forward(
                                "net/minecraft/world/item/ProjectileWeaponItem",
                                "shoot",
                                "(" + L_SERVER_LEVEL + L_LIVING + "Lnet/minecraft/world/InteractionHand;" + L_ITEM_STACK
                                        + "Ljava/util/List;FFZ" + L_LIVING + "F)V",
                                "(" + L_SERVER_LEVEL + L_LIVING + "Lnet/minecraft/world/InteractionHand;" + L_ITEM_STACK
                                        + "Ljava/util/List;FFZ" + L_LIVING + ")V")),
                add(
                        "net/minecraft/world/item/component/BundleContents",
                        java(
                                "net/minecraft/world/item/component/BundleContents",
                                "getMaxAmountToAdd",
                                "(" + L_ITEM_STACK + ")I",
                                "maxAmountToAdd")),
                add(
                        "net/minecraft/world/item/component/CustomData",
                        MojangLoader.getter(
                                "net/minecraft/world/item/component/CustomData",
                                "getUnsafe",
                                "net/minecraft/nbt/CompoundTag",
                                "tag",
                                "net/minecraft/nbt/CompoundTag"),
                        customDataContains()),
                add(
                        "net/minecraft/world/item/component/TypedEntityData",
                        java(
                                "net/minecraft/world/item/component/TypedEntityData",
                                "copyTagWithBlockEntityId",
                                "()Lnet/minecraft/nbt/CompoundTag;",
                                "tagWithId")),
                add(
                        "net/minecraft/world/item/crafting/Ingredient",
                        java(
                                "net/minecraft/world/item/crafting/Ingredient",
                                "itemStacks",
                                "()Ljava/util/Set;",
                                "itemStacks")),
                // Vanilla's commands and those plugins register (CustomCrafting): set by UpstreamCommands.
                Map.entry(
                        "net/minecraft/commands/Commands",
                        new Addition(
                                List.of(),
                                List.of(new Field("upstreamDispatcher", "Lcom/mojang/brigadier/CommandDispatcher;")),
                                List.of(),
                                List.of())),
                // Recipes plugins add reach Soulshale at once (RecipeManager.addRecipe): nothing to finish.
                add(
                        "net/minecraft/world/item/crafting/RecipeManager",
                        MojangLoader.nothing("finalizeRecipeLoading", "()V")),
                add(
                        "net/minecraft/world/item/crafting/RecipeMap",
                        java(
                                "net/minecraft/world/item/crafting/RecipeMap",
                                "addRecipe",
                                "(Lnet/minecraft/world/item/crafting/RecipeHolder;)V",
                                "addRecipe"),
                        java(
                                "net/minecraft/world/item/crafting/RecipeMap",
                                "removeRecipe",
                                "(Lnet/minecraft/resources/ResourceKey;)Z",
                                "removeRecipe")));
    }

    /** Part 8 of {@link #entries}, in order. */
    private static List<Map.Entry<String, Addition>> entries8() {
        return List.of(
                add(
                        "net/minecraft/world/level/block/ChestBlock",
                        forward(
                                "net/minecraft/world/level/block/ChestBlock",
                                "getMenuProvider",
                                "(" + L_STATE + L_LEVEL + L_POS + "Z)Lnet/minecraft/world/MenuProvider;",
                                "(" + L_STATE + L_LEVEL + L_POS + ")Lnet/minecraft/world/MenuProvider;")),
                add(
                        "net/minecraft/world/level/block/LayeredCauldronBlock",
                        forwardStatic(
                                "net/minecraft/world/level/block/LayeredCauldronBlock",
                                "lowerFillLevel",
                                "(" + L_STATE + L_LEVEL + L_POS + L_ENTITY
                                        + "Lorg/bukkit/event/block/CauldronLevelChangeEvent$ChangeReason;)Z",
                                "(" + L_STATE + L_LEVEL + L_POS + ")V")),
                add(
                        "net/minecraft/world/level/chunk/PalettedContainer",
                        forwardStatic(
                                "net/minecraft/world/level/chunk/PalettedContainer",
                                "unpack",
                                "(Lnet/minecraft/world/level/chunk/Strategy;Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;"
                                    + "Ljava/lang/Object;[Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;",
                                "(Lnet/minecraft/world/level/chunk/Strategy;Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;)"
                                    + "Lcom/mojang/serialization/DataResult;")),
                add(
                        "net/minecraft/world/level/entity/PersistentEntitySectionManager",
                        java(
                                "net/minecraft/world/level/entity/PersistentEntitySectionManager",
                                "getEntities",
                                "(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;",
                                "entities")),
                add(
                        "net/minecraft/world/level/gamerules/GameRules",
                        java(
                                "net/minecraft/world/level/gamerules/GameRules",
                                "set",
                                "(Lnet/minecraft/world/level/gamerules/GameRule;Ljava/lang/Object;" + L_SERVER_LEVEL
                                        + ")V",
                                "setGameRule")),
                add(
                        "net/minecraft/world/level/levelgen/feature/EndPlatformFeature",
                        forwardStatic(
                                "net/minecraft/world/level/levelgen/feature/EndPlatformFeature",
                                "createEndPlatform",
                                "(Lnet/minecraft/world/level/ServerLevelAccessor;" + L_POS + "Z" + L_ENTITY + ")V",
                                "(Lnet/minecraft/world/level/ServerLevelAccessor;" + L_POS + "Z)V")),
                // 26.3's overload for registry lookups, which 26.4 widened to HolderGetter.Provider
                // (a supertype): called by plugins built for 26.3 (eco).
                add(
                        "net/minecraft/resources/RegistryOps",
                        forwardStatic(
                                "net/minecraft/resources/RegistryOps",
                                "create",
                                "(Lcom/mojang/serialization/DynamicOps;Lnet/minecraft/core/HolderLookup$Provider;)"
                                        + "Lnet/minecraft/resources/RegistryOps;",
                                "(Lcom/mojang/serialization/DynamicOps;Lnet/minecraft/core/HolderGetter$Provider;)"
                                        + "Lnet/minecraft/resources/RegistryOps;")),
                // Paper's world name check before a world is created: Soulshale creates worlds itself.
                add(
                        "net/minecraft/world/level/storage/PrimaryLevelData",
                        MojangLoader.nothing("checkName", "(Ljava/lang/String;)V")),
                // 26.3's create(reporter, HolderLookup.Provider, tag), which 26.4 widened to a
                // HolderGetter.Provider (InteractiveChat's 26.3 internals call it).
                add(
                        "net/minecraft/world/level/storage/TagValueInput",
                        forwardStatic(
                                "net/minecraft/world/level/storage/TagValueInput",
                                "create",
                                "(Lnet/minecraft/util/ProblemReporter;Lnet/minecraft/core/HolderLookup$Provider;"
                                    + "Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/world/level/storage/ValueInput;",
                                "(Lnet/minecraft/util/ProblemReporter;Lnet/minecraft/core/HolderGetter$Provider;"
                                    + "Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/world/level/storage/ValueInput;")));
    }
}
