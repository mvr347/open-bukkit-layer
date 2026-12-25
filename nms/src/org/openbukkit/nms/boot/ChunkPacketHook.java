// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import static org.openbukkit.nms.boot.MojangLoader.BRIDGE;
import static org.openbukkit.nms.boot.MojangLoader.OBJECT;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Label;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Function;

/**
 * {@code ClientboundLevelChunkPacketData(chunk)} of a chunk of a shadow level: its fields come from
 * {@code PaperBridge.chunkPacketData} when that has them, else Mojang's constructor goes on.
 */
final class ChunkPacketHook {
    private ChunkPacketHook() {}

    static final String PACKET_DATA = "net/minecraft/network/protocol/game/ClientboundLevelChunkPacketData";
    private static final String CONSTRUCTOR = "(Lnet/minecraft/world/level/chunk/LevelChunk;)V";

    static byte[] transform(byte[] original, Function<ClassDesc, InputStream> resources) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(resources)
                        .orElse(java.lang.classfile.ClassHierarchyResolver.defaultResolver())));
        return cf.transformClass(
                cf.parse(original),
                ClassTransform.transformingMethodBodies(
                        m -> m.methodName().equalsString(ConstantDescs.INIT_NAME)
                                && m.methodType().equalsString(CONSTRUCTOR),
                        ChunkPacketHook::constructor));
    }

    private static void constructor(CodeBuilder code, CodeElement e) {
        code.with(e);
        if (!(e instanceof InvokeInstruction i
                && i.name().equalsString(ConstantDescs.INIT_NAME)
                && i.owner().asInternalName().equals("java/lang/Object"))) {
            return;
        }
        ClassDesc parts = OBJECT.arrayType();
        int ready = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
        Label read = code.newLabel();
        code.aload(1)
                .invokestatic(ClassDesc.ofInternalName(BRIDGE), "chunkPacketData", MethodTypeDesc.of(parts, OBJECT))
                .astore(ready)
                .aload(ready)
                .ifnull(read);
        field(code, ready, 0, "heightmaps", ClassDesc.of("java.util.Map"));
        field(code, ready, 1, "buffer", ConstantDescs.CD_byte.arrayType());
        field(code, ready, 2, "blockEntitiesData", ConstantDescs.CD_List);
        code.return_().labelBinding(read);
    }

    private static void field(CodeBuilder code, int parts, int index, String name, ClassDesc type) {
        code.aload(0)
                .aload(parts)
                .loadConstant(index)
                .aaload()
                .checkcast(type)
                .putfield(ClassDesc.ofInternalName(PACKET_DATA), name, type);
    }
}
