// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;

/**
 * Mojang's setters of an entity that hand what a plugin sets on a mirror to Soulshale's entity, as
 * Paper's entity would have it: GSit hides the player it shows lying as an NPC with
 * {@code setInvisible(true)} and moves the player's glowing tag to the NPC.
 */
final class MirrorMembers {
    private MirrorMembers() {}

    private static final String ENTITY = "net/minecraft/world/entity/Entity";

    /** {@code Entity.setInvisible} and {@code setGlowingTag}: Mojang's own, then {@code PaperBridge.invisible} or {@code glowingTag}. */
    static Map.Entry<String, MojangLoader.Addition> entity() {
        return Map.entry(
                ENTITY,
                new MojangLoader.Addition(
                        List.of(then("setInvisible", "invisible"), then("setGlowingTag", "glowingTag")),
                        // When EntityEdits last read what the mirror rides and its custom data.
                        List.of(
                                new MojangLoader.Field("openbukkitRidingRead", "J"),
                                new MojangLoader.Field("openbukkitDataRead", "J"),
                                // PacketRiders: who only clients know on it, or what such an entity rides.
                                new MojangLoader.Field("openbukkitPacketRiders", "Ljava/lang/Object;")),
                        List.of(),
                        List.of("setInvisible", "setGlowingTag")));
    }

    /** {@code name(Z)V}: the renamed original, then {@code PaperBridge.bridge(this, value)}. */
    private static MojangLoader.Member then(String name, String bridge) {
        return new MojangLoader.Member(
                name,
                "(Z)V",
                ClassFile.ACC_PUBLIC,
                code -> code.aload(0)
                        .iload(1)
                        .invokevirtual(
                                ClassDesc.ofInternalName(ENTITY),
                                MojangLoader.renamed(name),
                                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_boolean))
                        .aload(0)
                        .iload(1)
                        .invokestatic(
                                ClassDesc.ofInternalName(MojangLoader.BRIDGE),
                                bridge,
                                MethodTypeDesc.of(ConstantDescs.CD_void, MojangLoader.OBJECT, ConstantDescs.CD_boolean))
                        .return_());
    }
}
