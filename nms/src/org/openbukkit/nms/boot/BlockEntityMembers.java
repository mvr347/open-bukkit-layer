// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import static org.openbukkit.nms.boot.MojangLoader.BRIDGE;
import static org.openbukkit.nms.boot.MojangLoader.OBJECT;
import static org.openbukkit.nms.boot.MojangLoader.renamed;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;
import org.openbukkit.nms.boot.MojangLoader.Addition;
import org.openbukkit.nms.boot.MojangLoader.Field;
import org.openbukkit.nms.boot.MojangLoader.Member;

/** What the loader changes in {@code BlockEntity}: Bukkit's persistent data, and data a plugin loads into Soulshale's. */
final class BlockEntityMembers {
    private BlockEntityMembers() {}

    private static final String BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";

    /**
     * {@code BlockEntity.loadWithComponents(input)} and {@code loadCustomOnly(input)}: the renamed
     * original, then {@code PaperBridge.blockEntityLoaded(this, input)} (it keeps Bukkit's
     * persistent data; a block entity of a shadow level is a copy, what a plugin loads into it goes
     * to Soulshale's).
     */
    private static Member blockEntityLoaded(String name) {
        ClassDesc input = ClassDesc.of("net.minecraft.world.level.storage.ValueInput");
        return new Member(
                name,
                "(Lnet/minecraft/world/level/storage/ValueInput;)V",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL,
                code -> code.aload(0)
                        .aload(1)
                        .invokevirtual(
                                ClassDesc.ofInternalName(BLOCK_ENTITY),
                                renamed(name),
                                MethodTypeDesc.of(ConstantDescs.CD_void, input))
                        .aload(0)
                        .aload(1)
                        .invokestatic(
                                ClassDesc.ofInternalName(BRIDGE),
                                "blockEntityLoaded",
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
        return new Member(
                "saveWithoutMetadata",
                "(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .aload(1)
                        .invokevirtual(
                                ClassDesc.ofInternalName(BLOCK_ENTITY),
                                renamed("saveWithoutMetadata"),
                                MethodTypeDesc.of(ConstantDescs.CD_void, output))
                        .aload(0)
                        .aload(1)
                        .invokestatic(
                                ClassDesc.ofInternalName(BRIDGE),
                                "blockEntitySaved",
                                MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT, OBJECT))
                        .return_());
    }

    /**
     * {@code BlockEntity.saveWithoutMetadata(registries)}: the renamed original (renaming takes
     * both overloads; it calls the new {@link #blockEntitySaved}).
     */
    private static Member blockEntitySavedTag() {
        ClassDesc registries = ClassDesc.of("net.minecraft.core.HolderGetter$Provider");
        ClassDesc tag = ClassDesc.of("net.minecraft.nbt.CompoundTag");
        return new Member(
                "saveWithoutMetadata",
                "(Lnet/minecraft/core/HolderGetter$Provider;)Lnet/minecraft/nbt/CompoundTag;",
                ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL,
                code -> code.aload(0)
                        .aload(1)
                        .invokevirtual(
                                ClassDesc.ofInternalName(BLOCK_ENTITY),
                                renamed("saveWithoutMetadata"),
                                MethodTypeDesc.of(tag, registries))
                        .areturn());
    }

    /**
     * {@code BlockEntity.applyComponents(prototype, patch)} (the data of a placed item): the renamed
     * original, then {@code PaperBridge.blockEntityApplied(this)}.
     */
    private static Member blockEntityApplied() {
        ClassDesc map = ClassDesc.of("net.minecraft.core.component.DataComponentMap");
        ClassDesc patch = ClassDesc.of("net.minecraft.core.component.DataComponentPatch");
        MethodTypeDesc type = MethodTypeDesc.of(ConstantDescs.CD_void, map, patch);
        return new Member(
                "applyComponents",
                type.descriptorString(),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL,
                code -> code.aload(0)
                        .aload(1)
                        .aload(2)
                        .invokevirtual(ClassDesc.ofInternalName(BLOCK_ENTITY), renamed("applyComponents"), type)
                        .aload(0)
                        .invokestatic(
                                ClassDesc.ofInternalName(BRIDGE),
                                "blockEntityApplied",
                                MethodTypeDesc.of(ConstantDescs.CD_void, OBJECT))
                        .return_());
    }

    static Map.Entry<String, Addition> blockEntity() {
        return Map.entry(
                BLOCK_ENTITY,
                new Addition(
                        List.of(
                                blockEntityLoaded("loadWithComponents"),
                                blockEntityLoaded("loadCustomOnly"),
                                blockEntityApplied(),
                                blockEntitySaved(),
                                blockEntitySavedTag()),
                        List.of(new Field("openbukkitBukkitValues", "Lnet/minecraft/nbt/CompoundTag;")),
                        List.of(),
                        List.of("loadWithComponents", "loadCustomOnly", "applyComponents", "saveWithoutMetadata")));
    }
}
