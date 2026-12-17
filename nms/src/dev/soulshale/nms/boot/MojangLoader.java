// SPDX-License-Identifier: Apache-2.0
package dev.soulshale.nms.boot;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The class loader of NMS mode: Mojang's server classes and the libraries they need, read from
 * the server jar on the user's machine, plus this module's shadow server. It defines the
 * packages Mojang owns ({@link #OWN}) itself; everything else (Guava, Gson, fastutil, Brigadier,
 * the Bukkit API) comes from {@code shared}, the loader of the API layer, so plugins and
 * Mojang's code see the same classes, as on Paper.
 *
 * <p>When a class is defined, members that Paper adds to Mojang's classes and that plugins call
 * ({@code Entity.getBukkitEntity()}, {@code ServerLevel.getWorld()}, ...) are added in memory
 * ({@link #ADDITIONS}): new members whose bodies call {@code dev.soulshale.nms.PaperBridge}, and
 * the access of a few fields Paper makes public. Every class, field and method of {@code net.minecraft}
 * is public ({@link Opened}): Spigot and Paper open many of them, and plugins compiled against those
 * servers use them directly. Mojang's existing code is never changed (except
 * that {@code DataFixers} builds its fixer on demand, {@link #dataFixers}, that a structure
 * palette's block cache is concurrent, {@link #concurrentCache}, and that {@code ChunkAccess}'
 * constructors also set Paper's {@code locX}/{@code locZ}, {@link #chunkCoordinates}) and nothing
 * is written to disk.
 */
public final class MojangLoader extends URLClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** Packages this loader defines (child first); the layer loader delegates them here. */
    public static final List<String> OWN = List.of(
            "net.minecraft.", "com.mojang.authlib.", "com.mojang.datafixers.", "com.mojang.serialization.",
            "com.mojang.logging.", "com.mojang.jtracy.", "com.mojang.math.", "com.mojang.blaze3d.", "io.netty.",
            "io.papermc.paper.network.", "io.papermc.paper.connection.", "io.papermc.paper.antixray.",
            "io.papermc.paper.configuration.",
            "ca.spottedleaf.moonrise.common.time.", "ca.spottedleaf.moonrise.common.util.",
            "ca.spottedleaf.moonrise.common.PlatformHooks", "ca.spottedleaf.moonrise.patches.chunk_system.",
            "ca.spottedleaf.moonrise.patches.starlight.", "ca.spottedleaf.concurrentutil.util.Priority", "dev.soulshale.nms.");

    private static final String BRIDGE = "dev/soulshale/nms/PaperBridge";
    private static final ClassDesc OBJECT = ClassDesc.of("java.lang.Object");

    /** A member Paper adds: its name, descriptor, access flags and code. */
    private record Member(String name, String descriptor, int flags, Consumer<CodeBuilder> code) {}

    /** A field Paper adds or makes public and non-final ({@code descriptor} null: an existing field). */
    private record Field(String name, String descriptor, int flags) {
        Field(String name, String descriptor) {
            this(name, descriptor, 0);
        }
    }

    /**
     * Paper's additions to one class; {@code opened}: existing methods Paper makes public;
     * {@code renamed}: existing methods (or the static initializer) that become public under
     * {@link #renamed(String)}, for a new member of the old name that wraps them.
     */
    private record Addition(List<Member> members, List<Field> fields, List<String> opened, List<String> renamed) {}

    /** The new name of a {@code renamed} method: {@code soulshale$<name>}, {@code soulshale$clinit}. */
    private static String renamed(String name) {
        return "soulshale$" + (name.equals("<clinit>") ? "clinit" : name);
    }

    private static ClassDesc type(String internal) {
        return ClassDesc.ofDescriptor(internal.length() == 1 || internal.startsWith("[") || internal.startsWith("L")
                ? internal : "L" + internal + ";");
    }

    /** {@code name()ret} returning {@code (ret) PaperBridge.bridge(this)} (static: {@code bridge()}). */
    private static Member bridge(String name, String ret, String bridge, boolean isStatic) {
        ClassDesc r = type(ret);
        if (isStatic) {
            return new Member(name, "()" + r.descriptorString(), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                    .invokestatic(ClassDesc.ofInternalName(BRIDGE), bridge, MethodTypeDesc.of(OBJECT))
                    .checkcast(r)
                    .areturn());
        }
        return new Member(name, "()" + r.descriptorString(), ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .invokestatic(ClassDesc.ofInternalName(BRIDGE), bridge, MethodTypeDesc.of(OBJECT, OBJECT))
                .checkcast(r)
                .areturn());
    }

    /**
     * An overload or constructor {@code name descriptor} that calls the existing {@code name target}
     * on {@code owner} with its leading parameters (Paper's extra trailing parameters are ignored).
     */
    private static Member delegate(String owner, String name, String descriptor, String target) {
        MethodTypeDesc own = MethodTypeDesc.ofDescriptor(descriptor);
        MethodTypeDesc to = MethodTypeDesc.ofDescriptor(target);
        ClassDesc self = ClassDesc.ofInternalName(owner);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC, code -> {
            code.aload(0);
            int slot = 1;
            for (int i = 0; i < to.parameterCount(); i++) {
                ClassDesc p = to.parameterType(i);
                code.loadLocal(java.lang.classfile.TypeKind.from(p), slot);
                slot += java.lang.classfile.TypeKind.from(p).slotSize();
            }
            if (name.equals("<init>")) {
                code.invokespecial(self, name, to).return_();
            } else {
                code.invokevirtual(self, name, to).return_(java.lang.classfile.TypeKind.from(own.returnType()));
            }
        });
    }

    private static final String PLAYER_INFO = "net/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket";
    private static final String TEAM_PACKET = "net/minecraft/network/protocol/game/ClientboundSetPlayerTeamPacket";
    /** Paper makes this nested class public (plugins call {@code updatePlayer}/{@code removePlayer} directly). */
    private static final String TRACKED_ENTITY = "net/minecraft/server/level/ChunkMap$TrackedEntity";

    /** {@code ClientboundPlayerInfoUpdatePacket(EnumSet actions, List|Entry entries)}: Paper's direct constructors. */
    private static Member playerInfo(boolean single) {
        ClassDesc self = ClassDesc.ofInternalName(PLAYER_INFO);
        ClassDesc list = ClassDesc.of("java.util.List");
        String second = single ? "L" + PLAYER_INFO + "$Entry;" : "Ljava/util/List;";
        return new Member("<init>", "(Ljava/util/EnumSet;" + second + ")V", ClassFile.ACC_PUBLIC, code -> {
            code.aload(0).invokespecial(OBJECT, "<init>", MethodTypeDesc.ofDescriptor("()V"));
            code.aload(0).aload(1).putfield(self, "actions", ClassDesc.of("java.util.EnumSet"));
            code.aload(0).aload(2);
            if (single) {
                code.invokestatic(list, "of", MethodTypeDesc.of(list, OBJECT), true);
            } else {
                code.invokestatic(list, "copyOf", MethodTypeDesc.of(list, ClassDesc.of("java.util.Collection")), true);
            }
            code.putfield(self, "entries", list).return_();
        });
    }

    /** {@code ClientboundSetPlayerTeamPacket.createMultiplePlayerPacket(team, names, action)} (Paper). */
    private static Member teamPlayers() {
        ClassDesc self = ClassDesc.ofInternalName(TEAM_PACKET);
        ClassDesc action = ClassDesc.ofInternalName(TEAM_PACKET + "$Action");
        ClassDesc optional = ClassDesc.of("java.util.Optional");
        ClassDesc string = ClassDesc.of("java.lang.String");
        return new Member("createMultiplePlayerPacket",
                "(Lnet/minecraft/world/scores/PlayerTeam;Ljava/util/Collection;L" + TEAM_PACKET + "$Action;)L" + TEAM_PACKET + ";",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .new_(self).dup()
                        .aload(0).invokevirtual(ClassDesc.of("net.minecraft.world.scores.PlayerTeam"), "getName", MethodTypeDesc.of(string))
                        .aload(2).getstatic(action, "ADD", action)
                        .ifThenElse(java.lang.classfile.Opcode.IF_ACMPEQ, t -> t.iconst_3(), e -> e.iconst_4())
                        .invokestatic(optional, "empty", MethodTypeDesc.of(optional))
                        .aload(1)
                        .invokespecial(self, "<init>", MethodTypeDesc.ofDescriptor(
                                "(Ljava/lang/String;ILjava/util/Optional;Ljava/util/Collection;)V"))
                        .areturn());
    }

    private static Field open(String name) {
        return new Field(name, null);
    }

    private static Map.Entry<String, Addition> add(String owner, List<Member> members, List<Field> fields) {
        return add(owner, members, fields, List.of());
    }

    private static Map.Entry<String, Addition> add(String owner, List<Member> members, List<Field> fields,
            List<String> opened) {
        return Map.entry(owner, new Addition(members, fields, opened, List.of()));
    }

    private static final String DATA_FIXERS = "net/minecraft/util/datafix/DataFixers";

    /**
     * Mojang's data fixer only while plugins use it (#359): it is a few hundred MiB of heap that
     * {@code DataFixers}' static initializer builds for good, but plugins need it only to upgrade
     * old data (NBT-API's self-test at start). The initializer becomes {@code soulshale$clinit},
     * its fields non-final, and {@code getDataFixer}, {@code getFileFixer} and {@code optimize}
     * first have {@code dev.soulshale.nms.DataFixerLease} build it (holding the class's lock,
     * which also guards its release).
     */
    private static Map.Entry<String, Addition> dataFixers() {
        String fileFixer = "()Lnet/minecraft/util/filefix/FileFixerUpper;";
        return Map.entry(DATA_FIXERS, new Addition(List.of(
                leased(DATA_FIXERS, "getDataFixer", "()Lcom/mojang/datafixers/DataFixer;"),
                leased(DATA_FIXERS, "getFileFixer", fileFixer),
                leased(DATA_FIXERS, "optimize", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;")),
                List.of(open("SAME"), open("SAME_NAMESPACED"), open("DATA_FIXER"), open("FILE_FIXER")), List.of(),
                List.of("<clinit>", "getDataFixer", "getFileFixer", "optimize")));
    }

    /**
     * The static synchronized {@code name descriptor} of {@code owner}: calls {@code
     * DataFixerLease.acquire()}, then the renamed original with the same arguments.
     */
    private static Member leased(String owner, String name, String descriptor) {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(descriptor);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_SYNCHRONIZED,
                code -> {
                    code.invokestatic(ClassDesc.of("dev.soulshale.nms.DataFixerLease"), "acquire",
                            MethodTypeDesc.of(ConstantDescs.CD_void));
                    int slot = 0;
                    for (int i = 0; i < type.parameterCount(); i++) {
                        java.lang.classfile.TypeKind kind = java.lang.classfile.TypeKind.from(type.parameterType(i));
                        code.loadLocal(kind, slot);
                        slot += kind.slotSize();
                    }
                    code.invokestatic(ClassDesc.ofInternalName(owner), renamed(name), type)
                            .return_(java.lang.classfile.TypeKind.from(type.returnType()));
                });
    }

    /** {@code SynchedEntityData.markDirty(accessor)} (Paper): calls {@code PaperBridge.markDirty(this, accessor)}. */
    private static Member markDirty() {
        return new Member("markDirty", "(Lnet/minecraft/network/syncher/EntityDataAccessor;)V", ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .aload(1)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "markDirty",
                                MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT, OBJECT))
                        .return_());
    }

    private static final String PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    private static final String MENU = "net/minecraft/world/inventory/AbstractContainerMenu";
    private static final String COMPONENT = "net/minecraft/network/chat/Component";
    private static final String CRAFT_HUMAN = "Lorg/bukkit/craftbukkit/entity/CraftHumanEntity;";

    /**
     * {@code name()ret} that first tells {@code PaperBridge.bridge(this)} and then returns the
     * renamed original ({@code Player.getInventory()}: the mirror's inventory is brought up to
     * date with Soulshale's before a plugin reads it).
     */
    private static Member touched(String owner, String name, String ret, String bridge) {
        ClassDesc r = type(ret);
        return new Member(name, "()" + r.descriptorString(), ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .invokestatic(ClassDesc.ofInternalName(BRIDGE), bridge, MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT))
                .aload(0)
                .invokevirtual(ClassDesc.ofInternalName(owner), renamed(name), MethodTypeDesc.of(r))
                .areturn());
    }

    /** {@code name()ret} returning the field {@code field} of type {@code fieldType} (Paper's {@code getContents()}). */
    private static Member getter(String owner, String name, String ret, String field, String fieldType) {
        return new Member(name, "()" + type(ret).descriptorString(), ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .getfield(ClassDesc.ofInternalName(owner), field, type(fieldType))
                .areturn());
    }

    /** {@code name(value)V} storing its argument in the field {@code field} of type {@code fieldType} (Paper's {@code setTitle}). */
    private static Member setter(String owner, String name, String field, String fieldType) {
        ClassDesc t = type(fieldType);
        return new Member(name, "(" + t.descriptorString() + ")V", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .aload(1)
                .putfield(ClassDesc.ofInternalName(owner), field, t)
                .return_());
    }

    private static final String LOGIN_LISTENER = "net/minecraft/server/network/ServerLoginPacketListenerImpl";

    /** Paper's {@code disconnect(String)} of a login: Mojang's {@code disconnect(Component.literal(reason))}. */
    private static Member loginDisconnect() {
        ClassDesc component = ClassDesc.ofInternalName(COMPONENT);
        MethodTypeDesc literal = MethodTypeDesc.of(ClassDesc.ofInternalName("net/minecraft/network/chat/MutableComponent"),
                ConstantDescs.CD_String);
        return new Member("disconnect", "(Ljava/lang/String;)V", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .aload(1)
                .invokestatic(component, "literal", literal, true)
                .invokevirtual(ClassDesc.ofInternalName(LOGIN_LISTENER), "disconnect",
                        MethodTypeDesc.of(ConstantDescs.CD_void, component))
                .return_());
    }

    /** A method {@code name descriptor} that does nothing and returns null (Paper's defaults of {@code Container}). */
    private static Member nothing(String name, String descriptor) {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(descriptor);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC, code -> {
            if (type.returnType().equals(ConstantDescs.CD_void)) {
                code.return_();
            } else {
                code.aconst_null().areturn();
            }
        });
    }

    /** {@code name(Object...)ret} calling the static {@code PaperBridge.bridge(this, args...)} with the same arguments. */
    private static Member call(String name, String descriptor, String bridge) {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(descriptor);
        ClassDesc[] params = new ClassDesc[type.parameterCount() + 1];
        java.util.Arrays.fill(params, OBJECT);
        boolean isVoid = type.returnType().equals(ConstantDescs.CD_void);
        MethodTypeDesc target = MethodTypeDesc.of(isVoid ? ConstantDescs.CD_void : OBJECT, params);
        return new Member(name, descriptor, ClassFile.ACC_PUBLIC, code -> {
            code.aload(0);
            for (int i = 0; i < type.parameterCount(); i++) {
                code.aload(i + 1);
            }
            code.invokestatic(ClassDesc.ofInternalName(BRIDGE), bridge, target);
            if (isVoid) {
                code.return_();
            } else {
                code.checkcast(type.returnType()).areturn();
            }
        });
    }

    /**
     * Paper's {@code ServerPlayer.nextContainerCounter()} that returns the new id (Mojang's
     * private one of the same name returns nothing; the JVM tells them apart by descriptor).
     */
    private static Member nextContainerCounter() {
        ClassDesc self = ClassDesc.ofInternalName(SERVER_PLAYER);
        return new Member("nextContainerCounter", "()I", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .invokespecial(self, "nextContainerCounter", MethodTypeDesc.of(ConstantDescs.CD_void))
                .aload(0)
                .getfield(self, "containerCounter", ConstantDescs.CD_int)
                .ireturn());
    }

    /** CraftBukkit's {@code ServerGamePacketListenerImpl.isDisconnected()}: the connection is closed. */
    private static Member disconnected() {
        ClassDesc connection = ClassDesc.of("net.minecraft.network.Connection");
        return new Member("isDisconnected", "()Z", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .getfield(ClassDesc.of("net.minecraft.server.network.ServerCommonPacketListenerImpl"), "connection",
                        connection)
                .invokevirtual(connection, "isConnected", MethodTypeDesc.of(ConstantDescs.CD_boolean))
                .iconst_1()
                .ixor()
                .ireturn());
    }

    /**
     * Paper's {@code chat(String, PlayerChatMessage, boolean)}: {@code PaperBridge.chat(this, message)},
     * the player says the message (Bukkit's chat events, then everyone gets it).
     */
    private static Member chatAsPlayer() {
        return new Member("chat", "(Ljava/lang/String;Lnet/minecraft/network/chat/PlayerChatMessage;Z)V", ClassFile.ACC_PUBLIC,
                code -> code
                        .aload(0)
                        .aload(1)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "chat", MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT, OBJECT))
                        .return_());
    }

    /** Paper's {@code ServerChunkCache.isChunkLoaded(x, z)}: Mojang's {@code hasChunk(x, z)}. */
    private static Member chunkLoaded() {
        ClassDesc cache = ClassDesc.of("net.minecraft.server.level.ServerChunkCache");
        return new Member("isChunkLoaded", "(II)Z", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .iload(1)
                .iload(2)
                .invokevirtual(cache, "hasChunk", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_int, ConstantDescs.CD_int))
                .ireturn());
    }

    private static final String DISCARDED = "net/minecraft/network/protocol/common/custom/DiscardedPayload";
    private static final String IDENTIFIER = "Lnet/minecraft/resources/Identifier;";

    /** Paper's {@code DiscardedPayload(id, data)}: Mojang's constructor, then the bytes in {@code data}. */
    private static Member discardedWithData() {
        ClassDesc self = ClassDesc.ofInternalName(DISCARDED);
        return new Member("<init>", "(" + IDENTIFIER + "[B)V", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .aload(1)
                .invokespecial(self, "<init>", MethodTypeDesc.ofDescriptor("(" + IDENTIFIER + ")V"))
                .aload(0)
                .aload(2)
                .putfield(self, "data", ConstantDescs.CD_byte.arrayType())
                .return_());
    }

    /** Paper's {@code DiscardedPayload.codec(id, max)}, which keeps the bytes: {@code PaperBridge.discardedCodec}. */
    private static Member discardedCodec() {
        ClassDesc codec = ClassDesc.of("net.minecraft.network.codec.StreamCodec");
        return new Member("codec", "(" + IDENTIFIER + "I)Lnet/minecraft/network/codec/StreamCodec;",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .aload(0)
                        .iload(1)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "discardedCodec",
                                MethodTypeDesc.of(OBJECT, OBJECT, ConstantDescs.CD_int))
                        .checkcast(codec)
                        .areturn());
    }

    /** Paper's {@code getApiConnection()} of a configuration and its {@code finishCurrentTask}, which plugins call. */
    private static final String CONFIGURATION_LISTENER = "net/minecraft/server/network/ServerConfigurationPacketListenerImpl";
    private static final String COMMON_CONNECTION = "io/papermc/paper/connection/PlayerCommonConnection";

    private static final String BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";

    /**
     * {@code BlockEntity.loadWithComponents(input)}: the renamed original, then
     * {@code PaperBridge.blockEntityLoaded(this, input)} (it keeps Bukkit's persistent data; a
     * block entity of a shadow level is a copy, what a plugin loads into it goes to Soulshale's).
     */
    private static Member blockEntityLoaded() {
        ClassDesc input = ClassDesc.of("net.minecraft.world.level.storage.ValueInput");
        return new Member("loadWithComponents", "(Lnet/minecraft/world/level/storage/ValueInput;)V",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, code -> code
                        .aload(0)
                        .aload(1)
                        .invokevirtual(ClassDesc.ofInternalName(BLOCK_ENTITY), renamed("loadWithComponents"),
                                MethodTypeDesc.of(ConstantDescs.CD_void, input))
                        .aload(0)
                        .aload(1)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "blockEntityLoaded",
                                MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT, OBJECT))
                        .return_());
    }

    /**
     * {@code BlockEntity.saveWithoutMetadata(output)}: the renamed original, then
     * {@code PaperBridge.blockEntitySaved(this, output)}, which adds Bukkit's persistent data
     * ({@code PublicBukkitValues}) as Paper does.
     */
    private static Member blockEntitySaved() {
        ClassDesc output = ClassDesc.of("net.minecraft.world.level.storage.ValueOutput");
        return new Member("saveWithoutMetadata", "(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .aload(1)
                        .invokevirtual(ClassDesc.ofInternalName(BLOCK_ENTITY), renamed("saveWithoutMetadata"),
                                MethodTypeDesc.of(ConstantDescs.CD_void, output))
                        .aload(0)
                        .aload(1)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "blockEntitySaved",
                                MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT, OBJECT))
                        .return_());
    }

    /**
     * {@code BlockEntity.saveWithoutMetadata(registries)}: the renamed original (renaming takes
     * both overloads; it calls the new {@link #blockEntitySaved}).
     */
    private static Member blockEntitySavedTag() {
        ClassDesc registries = ClassDesc.of("net.minecraft.core.HolderLookup$Provider");
        ClassDesc tag = ClassDesc.of("net.minecraft.nbt.CompoundTag");
        return new Member("saveWithoutMetadata", "(Lnet/minecraft/core/HolderLookup$Provider;)Lnet/minecraft/nbt/CompoundTag;",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, code -> code
                        .aload(0)
                        .aload(1)
                        .invokevirtual(ClassDesc.ofInternalName(BLOCK_ENTITY), renamed("saveWithoutMetadata"),
                                MethodTypeDesc.of(tag, registries))
                        .areturn());
    }

    /** Paper's {@code ThreadedLevelLightEngine.starlight$serverRelightChunks}: Soulshale lights its chunks itself, 0 relit here. */
    private static Member relight() {
        return new Member("starlight$serverRelightChunks",
                "(Ljava/util/Collection;Ljava/util/function/Consumer;Ljava/util/function/IntConsumer;)I", ClassFile.ACC_PUBLIC,
                code -> code.iconst_0().ireturn());
    }

    private static final String INGREDIENT = "net/minecraft/world/item/crafting/Ingredient";

    /** Paper's {@code Ingredient.ofStacks(List)}: {@code PaperBridge.ofStacks}. */
    private static Member ofStacks() {
        return new Member("ofStacks", "(Ljava/util/List;)L" + INGREDIENT + ";", ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                code -> code
                        .aload(0)
                        .invokestatic(ClassDesc.ofInternalName(BRIDGE), "ofStacks", MethodTypeDesc.of(OBJECT, OBJECT))
                        .checkcast(ClassDesc.ofInternalName(INGREDIENT))
                        .areturn());
    }

    private static final String CHUNK_SCHEDULER = "ca/spottedleaf/moonrise/patches/chunk_system/scheduling/ChunkTaskScheduler";

    /** Paper's {@code ServerLevel.moonrise$getChunkTaskScheduler()}: {@code ChunkTaskScheduler.of(this)}. */
    private static Member chunkTaskScheduler() {
        ClassDesc scheduler = ClassDesc.ofInternalName(CHUNK_SCHEDULER);
        return new Member("moonrise$getChunkTaskScheduler", "()L" + CHUNK_SCHEDULER + ";", ClassFile.ACC_PUBLIC,
                code -> code
                        .aload(0)
                        .invokestatic(scheduler, "of", MethodTypeDesc.of(scheduler, OBJECT))
                        .areturn());
    }

    private static final String TICK_DATA = "Lca/spottedleaf/moonrise/common/time/TickData;";

    private static final String CHUNK_ACCESS = "net/minecraft/world/level/chunk/ChunkAccess";
    private static final String SECTION = "net/minecraft/world/level/chunk/LevelChunkSection";
    private static final String PALETTED = "net/minecraft/world/level/chunk/PalettedContainer";
    private static final String PALETTED_RO = "net/minecraft/world/level/chunk/PalettedContainerRO";
    private static final String FRIENDLY_BUF = "Lnet/minecraft/network/FriendlyByteBuf;";
    private static final String PACKET_INFO = "Lio/papermc/paper/antixray/ChunkPacketInfo;";
    private static final String NIBBLES = "[Lca/spottedleaf/moonrise/patches/starlight/light/SWMRNibbleArray;";

    /** Paper's {@code write(buf, chunkPacketInfo, sectionY)}: Mojang's {@code write(buf)} (no anti-xray here). */
    private static Member writeWithInfo(String owner) {
        return delegate(owner, "write", "(" + FRIENDLY_BUF + PACKET_INFO + "I)V", "(" + FRIENDLY_BUF + ")V");
    }

    /** {@link #writeWithInfo} as a default method of the interface {@code PalettedContainerRO}. */
    private static Member writeWithInfoDefault() {
        return new Member("write", "(" + FRIENDLY_BUF + PACKET_INFO + "I)V", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .aload(1)
                .invokeinterface(ClassDesc.ofInternalName(PALETTED_RO), "write",
                        MethodTypeDesc.ofDescriptor("(" + FRIENDLY_BUF + ")V"))
                .return_());
    }

    /**
     * Paper's {@code PalettedContainer.codecRW(codec, strategy, default, presets)}: Mojang's
     * {@code codecRW(codec, strategy, default)}; the presets only seed anti-xray palettes.
     */
    private static Member codecWithPresets() {
        String codec = "Lcom/mojang/serialization/Codec;";
        String strategy = "Lnet/minecraft/world/level/chunk/Strategy;";
        return new Member("codecRW", "(" + codec + strategy + "Ljava/lang/Object;[Ljava/lang/Object;)" + codec,
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .aload(0)
                        .aload(1)
                        .aload(2)
                        .invokestatic(ClassDesc.ofInternalName(PALETTED), "codecRW",
                                MethodTypeDesc.ofDescriptor("(" + codec + strategy + "Ljava/lang/Object;)" + codec))
                        .areturn());
    }

    /** Paper's {@code ChunkAccess.setNoiseBiome(quartX, quartY, quartZ, biome)}: {@code PaperBridge.setNoiseBiome}. */
    private static Member setNoiseBiome() {
        return new Member("setNoiseBiome", "(IIILnet/minecraft/core/Holder;)V", ClassFile.ACC_PUBLIC, code -> code
                .aload(0)
                .iload(1)
                .iload(2)
                .iload(3)
                .aload(4)
                .invokestatic(ClassDesc.ofInternalName(BRIDGE), "setNoiseBiome", MethodTypeDesc.of(ConstantDescs.CD_void,
                        OBJECT, ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int, OBJECT))
                .return_());
    }

    /** Paper's {@code starlight$set...Nibbles(nibbles)}: stores them in the field Paper keeps them in. */
    private static Member setNibbles(String name, String field) {
        return setter(CHUNK_ACCESS, name, field, NIBBLES);
    }

    /**
     * {@code ChunkAccess} with Paper's {@code locX} and {@code locZ} set by its constructors (from
     * {@code chunkPos}, as Paper's constructor sets them): after every {@code return} of a constructor.
     */
    private static byte[] chunkCoordinates(byte[] original, java.util.function.Function<ClassDesc, InputStream> resources) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(resources)
                        .orElse(java.lang.classfile.ClassHierarchyResolver.defaultResolver())));
        ClassDesc self = ClassDesc.ofInternalName(CHUNK_ACCESS);
        ClassDesc pos = ClassDesc.of("net.minecraft.world.level.ChunkPos");
        return cf.transformClass(cf.parse(original), java.lang.classfile.ClassTransform.transformingMethodBodies(
                m -> m.methodName().equalsString(ConstantDescs.INIT_NAME), (code, e) -> {
                    if (e instanceof java.lang.classfile.instruction.ReturnInstruction) {
                        for (String axis : new String[] {"x", "z"}) {
                            code.aload(0).aload(0).getfield(self, "chunkPos", pos)
                                    .invokevirtual(pos, axis, MethodTypeDesc.of(ConstantDescs.CD_int))
                                    .putfield(self, "loc" + axis.toUpperCase(java.util.Locale.ROOT), ConstantDescs.CD_int);
                        }
                    }
                    code.with(e);
                }));
    }

    /** Paper's additions by internal class name. */
    private static final Map<String, Addition> ADDITIONS = Map.ofEntries(
            add("net/minecraft/world/entity/Entity", List.of(
                    bridge("getBukkitEntity", "org/bukkit/craftbukkit/entity/CraftEntity", "bukkitEntity", false),
                    bridge("getBukkitEntityRaw", "org/bukkit/craftbukkit/entity/CraftEntity", "bukkitEntity", false)),
                    // persist: Paper's flag whether the entity is saved (GSit clears it on its seats); the
                    // server saves by its own rules, so it is only kept for the plugin.
                    List.of(new Field("bukkitEntity", "Lorg/bukkit/craftbukkit/entity/CraftEntity;"), new Field("persist", "Z")),
                    List.of("getEncodeId", "isInvulnerableToBase")),
            add("net/minecraft/world/entity/LivingEntity", List.of(
                    bridge("getBukkitEntity", "org/bukkit/craftbukkit/entity/CraftLivingEntity", "bukkitEntity", false),
                    bridge("getBukkitLivingEntity", "org/bukkit/craftbukkit/entity/CraftLivingEntity", "bukkitEntity", false),
                    delegate("net/minecraft/world/entity/LivingEntity", "startUsingItem",
                            "(Lnet/minecraft/world/InteractionHand;Z)V", "(Lnet/minecraft/world/InteractionHand;)V")),
                    List.of()),
            Map.entry(PLAYER, new Addition(List.of(
                    bridge("getBukkitEntity", "org/bukkit/craftbukkit/entity/CraftHumanEntity", "bukkitEntity", false),
                    touched(PLAYER, "getInventory", "net/minecraft/world/entity/player/Inventory", "inventory"),
                    touched(PLAYER, "getEnderChestInventory", "net/minecraft/world/inventory/PlayerEnderChestContainer",
                            "enderChest")),
                    List.of(open("gameProfile")), List.of(), List.of("getInventory", "getEnderChestInventory"))),
            Map.entry(SERVER_PLAYER, new Addition(List.of(
                    bridge("getBukkitEntity", "org/bukkit/craftbukkit/entity/CraftPlayer", "bukkitEntity", false),
                    nextContainerCounter()),
                    List.of(new Field("listName", "Lnet/minecraft/network/chat/Component;")),
                    List.of("initMenu"), List.of())),
            add("net/minecraft/world/level/storage/PlayerDataStorage", List.of(
                    getter("net/minecraft/world/level/storage/PlayerDataStorage", "getPlayerDir", "java/io/File",
                            "playerDir", "java/io/File")),
                    List.of()),
            add(MENU, List.of(
                    bridge("getBukkitView", "org/bukkit/inventory/InventoryView", "bukkitView", false),
                    call("transferTo", "(L" + MENU + ";" + CRAFT_HUMAN + ")V", "transferTo"),
                    getter(MENU, "getTitle", COMPONENT, "title", COMPONENT),
                    setter(MENU, "setTitle", "title", COMPONENT)),
                    List.of(new Field("title", "L" + COMPONENT + ";"))),
            add("net/minecraft/world/Container", List.of(
                    call("getContents", "()Ljava/util/List;", "contents"),
                    nothing("onOpen", "(" + CRAFT_HUMAN + ")V"),
                    nothing("onClose", "(" + CRAFT_HUMAN + ")V"),
                    call("getViewers", "()Ljava/util/List;", "viewers"),
                    nothing("getOwner", "()Lorg/bukkit/inventory/InventoryHolder;"),
                    nothing("setMaxStackSize", "(I)V"),
                    nothing("getLocation", "()Lorg/bukkit/Location;")),
                    List.of()),
            add("net/minecraft/world/SimpleContainer", List.of(
                    getter("net/minecraft/world/SimpleContainer", "getContents", "java/util/List", "items",
                            "net/minecraft/core/NonNullList")),
                    List.of()),
            add("net/minecraft/world/inventory/TransientCraftingContainer", List.of(
                    getter("net/minecraft/world/inventory/TransientCraftingContainer", "getContents", "java/util/List",
                            "items", "net/minecraft/core/NonNullList")),
                    List.of()),
            add("net/minecraft/world/inventory/MerchantContainer", List.of(
                    getter("net/minecraft/world/inventory/MerchantContainer", "getContents", "java/util/List",
                            "itemStacks", "net/minecraft/core/NonNullList")),
                    List.of()),
            add("net/minecraft/world/entity/player/Inventory", List.of(
                    call("getArmorContents", "()Ljava/util/List;", "armor")),
                    List.of()),
            add("net/minecraft/world/entity/decoration/ArmorStand", List.of(), List.of(),
                    List.of("setSmall", "setMarker")),
            add("net/minecraft/world/entity/TamableAnimal", List.of(
                    delegate("net/minecraft/world/entity/TamableAnimal", "setInSittingPose", "(ZZ)V", "(Z)V")),
                    List.of()),
            add("net/minecraft/world/entity/animal/fox/Fox", List.of(
                    delegate("net/minecraft/world/entity/animal/fox/Fox", "setSitting", "(ZZ)V", "(Z)V")),
                    List.of()),
            add("net/minecraft/server/level/ServerEntity", List.of(
                    delegate("net/minecraft/server/level/ServerEntity", "<init>",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;"
                                    + "Lnet/minecraft/world/entity/UpdateInterval;Z"
                                    + "Lnet/minecraft/server/level/ServerEntity$Synchronizer;Ljava/util/Set;)V",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;"
                                    + "Lnet/minecraft/world/entity/UpdateInterval;Z"
                                    + "Lnet/minecraft/server/level/ServerEntity$Synchronizer;)V")),
                    List.of()),
            add(PLAYER_INFO, List.of(playerInfo(false), playerInfo(true)), List.of()),
            add(TEAM_PACKET, List.of(teamPlayers()), List.of()),
            add("net/minecraft/world/level/Level", List.of(
                    bridge("getWorld", "org/bukkit/craftbukkit/CraftWorld", "bukkitWorld", false),
                    bridge("getCraftServer", "org/bukkit/craftbukkit/CraftServer", "bukkitServer", false)),
                    // Paper's world of the level (ProtocolLib's world converter reads it) and its
                    // anti-xray (view distance extenders ask it before they write a chunk packet)
                    // and Spigot's world settings (VoxelBench raises maxTntTicksPerTick by reflection)
                    List.of(new Field("world", "Lorg/bukkit/craftbukkit/CraftWorld;"),
                            new Field("spigotConfig", "Lorg/spigotmc/SpigotWorldConfig;"),
                            new Field("chunkPacketBlockController", "Lio/papermc/paper/antixray/ChunkPacketBlockController;"))),
            add("net/minecraft/server/MinecraftServer", List.of(
                    bridge("getServer", "net/minecraft/server/MinecraftServer", "server", true),
                    // Paper's name of isStopped (Iris)
                    new Member("hasStopped", "()Z", ClassFile.ACC_PUBLIC, code -> code
                            .aload(0)
                            .invokevirtual(ClassDesc.ofInternalName("net/minecraft/server/MinecraftServer"), "isStopped",
                                    MethodTypeDesc.of(ConstantDescs.CD_boolean))
                            .ireturn())),
                    List.of(new Field("SERVER", "Lnet/minecraft/server/MinecraftServer;", ClassFile.ACC_STATIC),
                            new Field("server", "Lorg/bukkit/craftbukkit/CraftServer;"),
                            // Paper's command line options (Iris finds spigot.yml and config/ there).
                            new Field("options", "Ljoptsimple/OptionSet;"),
                            new Field("tickTimes5s", TICK_DATA), new Field("tickTimes15s", TICK_DATA),
                            new Field("tickTimes1m", TICK_DATA),
                            // Paper's flag that the server has stopped completely (Iris tests for it).
                            new Field("hasFullyShutdown", "Z", ClassFile.ACC_VOLATILE))),
            add("net/minecraft/server/level/ThreadedLevelLightEngine", List.of(relight()), List.of()),
            // Paper's chunk coordinates, light (Starlight) and biome setter: view distance extenders
            // (BetterView, FartherViewDistance) write chunk packets with them.
            add(CHUNK_ACCESS, List.of(
                    call("starlight$getBlockNibbles", "()" + NIBBLES, "blockNibbles"),
                    call("starlight$getSkyNibbles", "()" + NIBBLES, "skyNibbles"),
                    setNibbles("starlight$setBlockNibbles", "starlight$blockNibbles"),
                    setNibbles("starlight$setSkyNibbles", "starlight$skyNibbles"),
                    setNoiseBiome()),
                    List.of(new Field("persistentDataContainer",
                            "Lorg/bukkit/craftbukkit/persistence/DirtyCraftPersistentDataContainer;"),
                            new Field("locX", "I"), new Field("locZ", "I"),
                            new Field("starlight$blockNibbles", NIBBLES, ClassFile.ACC_VOLATILE),
                            new Field("starlight$skyNibbles", NIBBLES, ClassFile.ACC_VOLATILE))),
            add(SECTION, List.of(
                    delegate(SECTION, "<init>", "(L" + PALETTED + ";L" + PALETTED + ";)V", "(L" + PALETTED + ";L" + PALETTED_RO + ";)V"),
                    delegate(SECTION, "<init>", "(Lnet/minecraft/world/level/chunk/PalettedContainerFactory;"
                            + "Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/ChunkPos;I)V",
                            "(Lnet/minecraft/world/level/chunk/PalettedContainerFactory;)V"),
                    writeWithInfo(SECTION)),
                    List.of()),
            add(PALETTED, List.of(writeWithInfo(PALETTED), codecWithPresets()), List.of()),
            add(PALETTED_RO, List.of(writeWithInfoDefault()), List.of()),
            add("net/minecraft/world/level/chunk/PalettedContainerFactory", List.of(
                    call("biomeContainerRWCodec", "()Lcom/mojang/serialization/Codec;", "biomeContainerRWCodec")),
                    List.of()),
            add("net/minecraft/network/protocol/game/ClientboundLevelChunkPacketData", List.of(
                    delegate("net/minecraft/network/protocol/game/ClientboundLevelChunkPacketData", "<init>",
                            "(Lnet/minecraft/world/level/chunk/LevelChunk;" + PACKET_INFO + ")V",
                            "(Lnet/minecraft/world/level/chunk/LevelChunk;)V")),
                    List.of()),
            add("net/minecraft/server/level/ChunkHolder", List.of(
                    call("getFullChunkNow", "()Lnet/minecraft/world/level/chunk/LevelChunk;", "fullChunkNow")),
                    List.of()),
            add(INGREDIENT, List.of(ofStacks()), List.of(new Field("soulshaleStacks", "Ljava/util/List;"))),
            add("net/minecraft/world/item/crafting/RecipeManager", List.of(
                    call("addRecipe", "(Lnet/minecraft/world/item/crafting/RecipeHolder;)V", "addRecipe"),
                    nothing("finalizeRecipeLoading", "()V")),
                    List.of()),
            add("net/minecraft/network/syncher/SynchedEntityData", List.of(markDirty()), List.of()),
            // getEntities(): public on Paper (Axiom lists a level's entities with it).
            // Paper's isChunkLoaded on the chunk source (Orebfuscator): the shadow level's chunk lookup.
            add("net/minecraft/server/level/ServerChunkCache", List.of(
                    chunkLoaded()),
                    List.of()),
            add("net/minecraft/server/level/ServerLevel", List.of(
                    nothing("getChunkIfLoaded", "(II)Lnet/minecraft/world/level/chunk/LevelChunk;"),
                    bridge("paperConfig", "io/papermc/paper/configuration/WorldConfiguration", "paperConfig", false),
                    chunkTaskScheduler()),
                    List.of(new Field("serverLevelData", "Lio/papermc/paper/world/saveddata/PaperLevelOverrides;")),
                    List.of("getEntities")),
            add("net/minecraft/server/level/ChunkMap", List.of(), List.of(open("entityMap"))),
            add(TRACKED_ENTITY, List.of(), List.of(open("seenBy"), open("serverEntity"))),
            // Paper's spoofedUUID: Floodgate sets it on the connection of a Bedrock player.
            add("net/minecraft/network/Connection", List.of(), List.of(open("channel"), open("address"),
                    new Field("spoofedUUID", "Ljava/util/UUID;", ClassFile.ACC_PUBLIC))),
            // Paper's login methods Floodgate calls; the pre-login events come with Soulshale's login check.
            add(LOGIN_LISTENER, List.of(loginDisconnect(),
                    nothing("callPlayerPreLoginEvents", "(Lcom/mojang/authlib/GameProfile;)V")), List.of()),
            add("net/minecraft/server/players/PlayerList",
                    List.of(new Member("reloadRecipes", "()V", ClassFile.ACC_PUBLIC, CodeBuilder::return_)),
                    List.of(open("playerIo"))),
            add("net/minecraft/server/network/ServerCommonPacketListenerImpl", List.of(
                    delegate("net/minecraft/server/network/ServerCommonPacketListenerImpl", "disconnect",
                            "(L" + COMPONENT + ";Lio/papermc/paper/connection/DisconnectionReason;)V",
                            "(L" + COMPONENT + ";)V")),
                    List.of(open("connection"))),
            add(CONFIGURATION_LISTENER, List.of(getter(CONFIGURATION_LISTENER, "getApiConnection", COMMON_CONNECTION,
                    "soulshaleApiConnection", COMMON_CONNECTION)),
                    List.of(new Field("soulshaleApiConnection", "L" + COMMON_CONNECTION + ";")),
                    List.of("finishCurrentTask")),
            add("net/minecraft/server/network/ServerGamePacketListenerImpl", List.of(disconnected(),
                    bridge("getCraftPlayer", "org/bukkit/craftbukkit/entity/CraftPlayer", "craftPlayer", false),
                    // Paper's command and chat of the player as if the client sent them (InteractiveChat)
                    call("handleCommand", "(Ljava/lang/String;)V", "handleCommand"),
                    chatAsPlayer()),
                    List.of()),
            Map.entry(DISCARDED, new Addition(List.of(discardedWithData(), getter(DISCARDED, "data", "[B", "data", "[B"),
                    discardedCodec()), List.of(new Field("data", "[B")), List.of(), List.of("codec"))),
            Map.entry(BLOCK_ENTITY, new Addition(List.of(blockEntityLoaded(), blockEntitySaved(), blockEntitySavedTag()),
                    List.of(new Field("soulshaleBukkitValues", "Lnet/minecraft/nbt/CompoundTag;")), List.of(),
                    List.of("loadWithComponents", "saveWithoutMetadata"))),
            add("net/minecraft/commands/CommandSourceStack", List.of(
                    bridge("getBukkitSender", "org/bukkit/command/CommandSender", "bukkitSender", false)),
                    List.of()),
            dataFixers());

    private final ClassLoader shared;
    private final Opened opener = new Opened(this::classFile);

    /**
     * @param urls this module's jar, Mojang's inner server jar and the libraries of the bundler
     * @param shared the loader of the API layer, without its delegation to this loader
     */
    public MojangLoader(URL[] urls, ClassLoader shared) {
        super("soulshale-nms", urls, shared);
        this.shared = shared;
    }

    /** Whether this loader defines {@code name} itself. */
    public static boolean owns(String name) {
        for (String prefix : OWN) {
            if (name.startsWith(prefix)) {
                return !name.startsWith("dev.soulshale.nms.boot.");
            }
        }
        return false;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null) {
                if (owns(name)) {
                    try {
                        c = findClass(name);
                    } catch (ClassNotFoundException e) {
                        c = shared.loadClass(name);
                    }
                } else {
                    try {
                        c = shared.loadClass(name);
                    } catch (ClassNotFoundException e) {
                        c = findClass(name);
                    }
                }
            }
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/');
        if (!ADDITIONS.containsKey(path) && !path.startsWith("net/minecraft/")) {
            return super.findClass(name);
        }
        URL url = findResource(path + ".class");
        if (url == null) {
            throw new ClassNotFoundException(name);
        }
        try {
            // The same code source as the jar's other classes (Mojang signs the server jar; a
            // package's classes must share their signers).
            java.net.URLConnection connection = url.openConnection();
            byte[] original;
            try (InputStream in = connection.getInputStream()) {
                original = in.readAllBytes();
            }
            CodeSource source = null;
            if (connection instanceof java.net.JarURLConnection jar) {
                source = new CodeSource(jar.getJarFileURL(), jar.getJarEntry().getCodeSigners());
            }
            byte[] bytes = defined(path, original);
            return defineClass(name, bytes, 0, bytes.length, source);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    /** The class file as this loader defines it: with Paper's additions, opened. */
    private byte[] defined(String path, byte[] original) {
        Addition addition = ADDITIONS.get(path);
        byte[] bytes = addition == null ? original : add(original, addition, this::unchanged);
        if (path.equals(PALETTE)) {
            bytes = concurrentCache(bytes);
        } else if (path.equals(CHUNK_ACCESS)) {
            bytes = chunkCoordinates(bytes, this::unchanged);
        }
        return path.startsWith("net/minecraft/") ? opener.open(path, bytes) : bytes;
    }

    /**
     * A class file of a class this loader defined, as it defined it: agents that redefine
     * Mojang's classes (Iris through ByteBuddy) read the class file here, and a redefinition
     * must keep the defined class's members and modifiers.
     */
    @Override
    public InputStream getResourceAsStream(String name) {
        if (name.endsWith(".class")) {
            String path = name.substring(0, name.length() - ".class".length());
            if (path.startsWith("net/minecraft/") || ADDITIONS.containsKey(path)) {
                Class<?> loaded = findLoadedClass(path.replace('/', '.'));
                byte[] original = loaded != null && loaded.getClassLoader() == this ? classFile(path) : null;
                if (original != null) {
                    return new java.io.ByteArrayInputStream(defined(path, original));
                }
            }
        }
        return super.getResourceAsStream(name);
    }

    /** A class file as the jars hold it, for the class hierarchy of {@link #add} (not {@link #getResourceAsStream}, which adds). */
    private InputStream unchanged(ClassDesc type) {
        String desc = type.descriptorString();
        return super.getResourceAsStream(desc.substring(1, desc.length() - 1) + ".class");
    }

    /** The unchanged class file of {@code path} (internal name); null when there is none. */
    private byte[] classFile(String path) {
        URL url = findResource(path + ".class");
        if (url == null) {
            return null;
        }
        try (InputStream in = url.openStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static final String PALETTE =
            "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate$Palette";

    /**
     * {@code StructureTemplate$Palette} with its block cache ({@code blocks(Block)}, a {@code
     * computeIfAbsent}) created as a {@code ConcurrentHashMap} instead of a {@code HashMap}, as on
     * Paper: plugins (Iris' native structure volumes) generate the same structure on several
     * threads at once, and a shared {@code HashMap} then throws {@code ConcurrentModificationException}.
     * A cache hit stays lock-free.
     */
    private static byte[] concurrentCache(byte[] original) {
        ClassFile cf = ClassFile.of();
        ClassDesc concurrent = ClassDesc.of("java.util.concurrent.ConcurrentHashMap");
        return cf.transformClass(cf.parse(original), java.lang.classfile.ClassTransform.transformingMethodBodies(
                m -> m.methodName().equalsString(ConstantDescs.INIT_NAME), (code, e) -> {
                    if (e instanceof java.lang.classfile.instruction.InvokeInstruction i
                            && i.owner().asInternalName().equals("com/google/common/collect/Maps")
                            && i.name().equalsString("newHashMap") && i.typeSymbol().parameterCount() == 0) {
                        code.new_(concurrent).dup().invokespecial(concurrent, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                    } else {
                        code.with(e);
                    }
                }));
    }

    /** The class with Paper's additions. */
    private static byte[] add(byte[] original, Addition addition,
            java.util.function.Function<ClassDesc, InputStream> resources) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(resources)
                        .orElse(java.lang.classfile.ClassHierarchyResolver.defaultResolver())));
        ClassModel model = cf.parse(original);
        ClassDesc self = model.thisClass().asSymbol();
        return cf.build(self, cb -> {
            for (ClassElement e : model) {
                if (e instanceof FieldModel f && opens(addition, f.fieldName().stringValue())) {
                    int flags = (f.flags().flagsMask() & ~(ClassFile.ACC_PRIVATE | ClassFile.ACC_PROTECTED | ClassFile.ACC_FINAL))
                            | ClassFile.ACC_PUBLIC;
                    cb.withField(f.fieldName(), f.fieldType(), fb -> {
                        fb.withFlags(flags);
                        f.forEach(fe -> {
                            if (!(fe instanceof java.lang.classfile.AccessFlags)) {
                                fb.with(fe);
                            }
                        });
                    });
                } else if (e instanceof java.lang.classfile.MethodModel m && addition.renamed.contains(m.methodName().stringValue())) {
                    int flags = (m.flags().flagsMask() & ~(ClassFile.ACC_PRIVATE | ClassFile.ACC_PROTECTED)) | ClassFile.ACC_PUBLIC;
                    cb.withMethod(cb.constantPool().utf8Entry(renamed(m.methodName().stringValue())), m.methodType(), flags, mb -> m.forEach(me -> {
                        if (!(me instanceof java.lang.classfile.AccessFlags)) {
                            mb.with(me);
                        }
                    }));
                } else if (e instanceof java.lang.classfile.AccessFlags f
                        && model.thisClass().asInternalName().equals(TRACKED_ENTITY)) {
                    cb.withFlags((f.flagsMask() & ~(ClassFile.ACC_PRIVATE | ClassFile.ACC_PROTECTED)) | ClassFile.ACC_PUBLIC);
                } else if (e instanceof java.lang.classfile.MethodModel m && addition.opened.contains(m.methodName().stringValue())) {
                    int flags = (m.flags().flagsMask() & ~(ClassFile.ACC_PRIVATE | ClassFile.ACC_PROTECTED)) | ClassFile.ACC_PUBLIC;
                    cb.withMethod(m.methodName(), m.methodType(), flags, mb -> m.forEach(me -> {
                        if (!(me instanceof java.lang.classfile.AccessFlags)) {
                            mb.with(me);
                        }
                    }));
                } else {
                    cb.with(e);
                }
            }
            for (Field f : addition.fields) {
                if (f.descriptor != null) {
                    cb.withField(f.name, ClassDesc.ofDescriptor(f.descriptor), ClassFile.ACC_PUBLIC | f.flags);
                }
            }
            for (Member m : addition.members) {
                cb.withMethodBody(m.name, MethodTypeDesc.ofDescriptor(m.descriptor), m.flags, m.code);
            }
        });
    }

    private static boolean opens(Addition addition, String field) {
        for (Field f : addition.fields) {
            if (f.descriptor == null && f.name.equals(field)) {
                return true;
            }
        }
        return false;
    }
}
