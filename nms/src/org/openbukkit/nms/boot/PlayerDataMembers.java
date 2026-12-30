// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;

/** Mojang's method that plugins save an offline player's object with. */
final class PlayerDataMembers {
    private PlayerDataMembers() {}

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
}
