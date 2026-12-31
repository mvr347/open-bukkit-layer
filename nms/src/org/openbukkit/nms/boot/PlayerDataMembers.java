// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;

/** Mojang's methods plugins save an offline player with: its object, and the file of its data. */
final class PlayerDataMembers {
    private PlayerDataMembers() {}

    private static final String UTIL = "net/minecraft/util/Util";
    private static final String REPLACE = "safeReplaceFile";

    /** {@code ServerPlayer}, for LeftPlayers: its Bukkit object, from the quit until a plugin uses it. */
    static final MojangLoader.Field LEFT = new MojangLoader.Field("openbukkitLeft", "Ljava/lang/Object;");

    static final String SAVE = "addAdditionalSaveData";

    /** {@code ServerPlayer.addAdditionalSaveData(output)}: Mojang's, then {@code PaperBridge.playerSaved(this, output)}. */
    static MojangLoader.Member saved(String owner) {
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/level/storage/ValueOutput;)V");
        return new MojangLoader.Member(
                SAVE,
                type.descriptorString(),
                ClassFile.ACC_PROTECTED,
                code -> code.aload(0)
                        .aload(1)
                        .invokevirtual(ClassDesc.ofInternalName(owner), MojangLoader.renamed(SAVE), type)
                        .aload(0)
                        .aload(1)
                        .invokestatic(
                                ClassDesc.ofInternalName(MojangLoader.BRIDGE),
                                "playerSaved",
                                MethodTypeDesc.of(ConstantDescs.CD_void, MojangLoader.OBJECT, MojangLoader.OBJECT))
                        .return_());
    }

    /** {@code Util.safeReplaceFile(file, with, backup)}: Mojang's unless {@code PaperBridge.fileReplaced} did it. */
    static Map.Entry<String, MojangLoader.Addition> util() {
        ClassDesc path = ClassDesc.of("java.nio.file.Path");
        MethodTypeDesc type = MethodTypeDesc.of(ConstantDescs.CD_void, path, path, path);
        return Map.entry(
                UTIL,
                new MojangLoader.Addition(
                        List.of(new MojangLoader.Member(
                                REPLACE,
                                type.descriptorString(),
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                code -> code.aload(0)
                                        .aload(1)
                                        .invokestatic(
                                                ClassDesc.ofInternalName(MojangLoader.BRIDGE),
                                                "fileReplaced",
                                                MethodTypeDesc.of(ConstantDescs.CD_boolean, path, path))
                                        .ifThen(
                                                java.lang.classfile.Opcode.IFEQ,
                                                other -> other.aload(0)
                                                        .aload(1)
                                                        .aload(2)
                                                        .invokestatic(
                                                                ClassDesc.ofInternalName(UTIL),
                                                                MojangLoader.renamed(REPLACE),
                                                                type))
                                        .return_())),
                        List.of(),
                        List.of(),
                        List.of(REPLACE)));
    }
}
