// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms.boot;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Calls Mojang's entity classes make to {@code EntityEdits}, so that what a plugin does with the
 * mirror of an entity happens to Soulshale's entity: moving, turning, loading data, riding; and so
 * that it reads what Soulshale's entity has (its data, what it rides and carries).
 */
final class EntityHooks {
    private EntityHooks() {}

    private static final ClassDesc EDITS = ClassDesc.of("org.openbukkit.nms.EntityEdits");
    private static final String PACKAGE = "net/minecraft/world/entity/";

    /** Where in a method the call goes. */
    private enum Place {
        /** First, with the method's arguments. */
        FIRST,
        /**
         * First; the method returns at once when it answers true (a method without a result) or a
         * {@code Boolean} (a method with one).
         */
        INSTEAD,
        /** Before each return, with the method's arguments. */
        LAST,
        /** Before each return, with the returned value and the method's arguments; answers the value to return. */
        RESULT
    }

    private record Hook(String method, String descriptor, Place place, String call) {}

    private static final Map<String, List<Hook>> HOOKS = Map.of(
            PACKAGE + "Entity",
            List.of(
                    new Hook("setPosRaw", "(DDD)V", Place.LAST, "moved"),
                    new Hook("setYRot", "(F)V", Place.LAST, "turned"),
                    new Hook("setXRot", "(F)V", Place.LAST, "turned"),
                    new Hook("load", "(Lnet/minecraft/world/level/storage/ValueInput;)V", Place.LAST, "loaded"),
                    new Hook(
                            "saveWithoutId",
                            "(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                            Place.INSTEAD,
                            "save"),
                    new Hook(
                            "get",
                            "(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;",
                            Place.FIRST,
                            "component"),
                    new Hook("getVehicle", "()L" + PACKAGE + "Entity;", Place.FIRST, "riding"),
                    new Hook("getPassengers", "()Ljava/util/List;", Place.FIRST, "riding"),
                    new Hook("getFirstPassenger", "()L" + PACKAGE + "Entity;", Place.FIRST, "riding"),
                    new Hook("isVehicle", "()Z", Place.FIRST, "riding"),
                    new Hook("hasPassenger", "(Ljava/util/function/Predicate;)Z", Place.FIRST, "riding"),
                    new Hook("ejectPassengers", "()V", Place.FIRST, "riding"),
                    new Hook("startRiding", "(L" + PACKAGE + "Entity;ZZ)Z", Place.FIRST, "mounting"),
                    new Hook("startRiding", "(L" + PACKAGE + "Entity;ZZ)Z", Place.RESULT, "mounted"),
                    new Hook("removeVehicle", "()V", Place.FIRST, "riding"),
                    new Hook("removeVehicle", "()V", Place.LAST, "dismounted")),
            PACKAGE + "LivingEntity",
            List.of(
                    new Hook("setYHeadRot", "(F)V", Place.LAST, "headTurned"),
                    new Hook("setYBodyRot", "(F)V", Place.LAST, "bodyTurned")),
            "net/minecraft/server/level/ServerPlayer",
            List.of(new Hook("setGameMode", "(Lnet/minecraft/world/level/GameType;)Z", Place.INSTEAD, "gameMode")),
            PACKAGE + "decoration/HangingEntity",
            List.of(new Hook("setDirectionRaw", "(Lnet/minecraft/core/Direction;)V", Place.LAST, "hung")),
            PACKAGE + "decoration/ItemFrame",
            List.of(new Hook("setRotation", "(I)V", Place.LAST, "hung")));

    static boolean changes(String path) {
        return HOOKS.containsKey(path);
    }

    static byte[] transform(String path, byte[] original, Function<ClassDesc, InputStream> resources) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(resources).orElse(ClassHierarchyResolver.defaultResolver())));
        ClassTransform all = ClassTransform.ACCEPT_ALL;
        for (Hook hook : HOOKS.get(path)) {
            all = all.andThen(ClassTransform.transformingMethodBodies(
                    m -> m.methodName().equalsString(hook.method)
                            && m.methodType().equalsString(hook.descriptor),
                    CodeTransform.ofStateful(() -> new Insert(hook))));
        }
        return cf.transformClass(cf.parse(original), all);
    }

    private static final class Insert implements CodeTransform {
        private final Hook hook;
        private final MethodTypeDesc type;

        Insert(Hook hook) {
            this.hook = hook;
            this.type = MethodTypeDesc.ofDescriptor(hook.descriptor);
        }

        @Override
        public void atStart(CodeBuilder code) {
            if (hook.place == Place.FIRST) {
                call(code, ConstantDescs.CD_void);
            } else if (hook.place == Place.INSTEAD) {
                if (type.returnType().equals(ConstantDescs.CD_void)) {
                    call(code, ConstantDescs.CD_boolean);
                    code.ifThen(CodeBuilder::return_);
                } else {
                    call(code, ConstantDescs.CD_Object);
                    code.dup()
                            .ifThen(
                                    Opcode.IFNONNULL,
                                    answered -> answered.checkcast(ConstantDescs.CD_Boolean)
                                            .invokevirtual(
                                                    ConstantDescs.CD_Boolean,
                                                    "booleanValue",
                                                    MethodTypeDesc.of(ConstantDescs.CD_boolean))
                                            .ireturn())
                            .pop();
                }
            }
        }

        @Override
        public void accept(CodeBuilder code, CodeElement e) {
            if (e instanceof ReturnInstruction) {
                if (hook.place == Place.LAST) {
                    call(code, ConstantDescs.CD_void);
                } else if (hook.place == Place.RESULT) {
                    call(code, type.returnType());
                }
            }
            code.with(e);
        }

        /** {@code EntityEdits.call([result,] this, arguments)}: references as {@code Object}. */
        private void call(CodeBuilder code, ClassDesc returns) {
            List<ClassDesc> parameters = new java.util.ArrayList<>();
            if (hook.place == Place.RESULT) {
                parameters.add(type.returnType()); // on the stack already
            }
            code.aload(0);
            parameters.add(ConstantDescs.CD_Object);
            int slot = 1;
            for (ClassDesc parameter : type.parameterList()) {
                TypeKind kind = TypeKind.from(parameter);
                // The numbers a setter got are in the entity already.
                if (!parameter.isPrimitive()) {
                    code.loadLocal(kind, slot);
                    parameters.add(ConstantDescs.CD_Object);
                }
                slot += kind.slotSize();
            }
            code.invokestatic(EDITS, hook.call, MethodTypeDesc.of(returns, parameters));
        }
    }
}
