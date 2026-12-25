// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.function.Function;

/** Sends chosen method calls of a plugin class to static methods of the layer. */
final class CallRewrite {
    private CallRewrite() {}

    /** The static method a call becomes; it takes the operands of the call, the receiver first. */
    record Target(ClassDesc owner, String name, MethodTypeDesc type) {}

    /**
     * The class with every call redirected for which {@code redirected} names a target; the same
     * array when there is none (or the class cannot be read or written).
     */
    static byte[] rewrite(byte[] bytes, VPluginClassLoader plugin, Function<InvokeInstruction, Target> redirected) {
        ClassModel model;
        try {
            model = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException e) {
            return bytes;
        }
        boolean any = false;
        for (MethodModel m : model.methods()) {
            for (CodeElement e : m.code().map(c -> c.elementList()).orElse(List.of())) {
                any |= e instanceof InvokeInstruction ii && redirected.apply(ii) != null;
            }
        }
        if (!any) {
            return bytes;
        }
        CodeTransform code = (b, e) -> {
            if (e instanceof InvokeInstruction ii) {
                Target to = redirected.apply(ii);
                if (to != null) {
                    b.invokestatic(to.owner(), to.name(), to.type());
                    return;
                }
            }
            b.with(e);
        };
        ClassHierarchyResolver files = ClassHierarchyResolver.ofResourceParsing(d -> plugin == null
                ? null
                : plugin.classFile(
                        d.descriptorString().substring(1, d.descriptorString().length() - 1)));
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.defaultResolver()
                .orElse(files)
                .orElse(d -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object))));
        try {
            return cf.transformClass(model, ClassTransform.transformingMethodBodies(code));
        } catch (RuntimeException e) {
            return bytes;
        }
    }
}
