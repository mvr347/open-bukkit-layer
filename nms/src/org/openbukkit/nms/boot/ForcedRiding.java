// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.function.Function;

/**
 * {@code Entity.startRiding(vehicle, force, sendEventAndTriggers)} with Paper's rule: a forced
 * ride may also mount a vehicle whose type is never saved (a player), as Bukkit's
 * {@code addPassenger} on a player does and sit plugins seat their entities on players; without
 * {@code force} Mojang's check stays. The check's {@code canSerialize()} becomes
 * {@code canSerialize() | force}.
 */
final class ForcedRiding {
    private ForcedRiding() {}

    static final String ENTITY = "net/minecraft/world/entity/Entity";

    static byte[] transform(byte[] original, Function<ClassDesc, InputStream> resources) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(resources).orElse(ClassHierarchyResolver.defaultResolver())));
        return cf.transformClass(
                cf.parse(original),
                ClassTransform.transformingMethodBodies(
                        m -> m.methodName().equalsString("startRiding")
                                && m.methodType().equalsString("(L" + ENTITY + ";ZZ)Z"),
                        (code, e) -> {
                            code.with(e);
                            if (e instanceof InvokeInstruction i
                                    && i.owner().asInternalName().equals("net/minecraft/world/entity/EntityType")
                                    && i.name().equalsString("canSerialize")) {
                                code.iload(2).ior();
                            }
                        }));
    }
}
