// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;

/**
 * A plugin's own {@code HandlerList.register} and {@code registerAll} calls (listeners added
 * without the plugin manager) go through {@link #register} and {@link #registerAll}: their
 * classes are rewritten when they load, so that a resting native subscription ({@link
 * RestingEvents}) is armed before the new listener may hear its next event. Classes that never
 * name {@code HandlerList} are not touched.
 */
public final class ListenerCalls {
    private ListenerCalls() {}

    private static final String HANDLER_LIST = "org/bukkit/event/HandlerList";
    private static final byte[] NAME = HANDLER_LIST.getBytes(StandardCharsets.ISO_8859_1);
    private static final ClassDesc SELF = ClassDesc.of("org.openbukkit.ListenerCalls");
    private static final ClassDesc CD_HANDLER_LIST = ClassDesc.of("org.bukkit.event.HandlerList");
    private static final MethodTypeDesc REGISTER =
            MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.of("org.bukkit.plugin.RegisteredListener"));
    private static final MethodTypeDesc REGISTER_ALL =
            MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.of("java.util.Collection"));

    // Called by rewritten plugin classes.

    /** {@code handlers.register(listener)}, then arms what the listener hears. */
    public static void register(HandlerList handlers, RegisteredListener listener) {
        handlers.register(listener);
        RestingEvents.listened();
    }

    /** {@code handlers.registerAll(listeners)}, then arms what the listeners hear. */
    public static void registerAll(HandlerList handlers, Collection<RegisteredListener> listeners) {
        handlers.registerAll(listeners);
        RestingEvents.listened();
    }

    /** The class with its {@code HandlerList.register}/{@code registerAll} calls redirected. */
    static byte[] rewrite(byte[] bytes, VPluginClassLoader plugin) {
        return LegacyNames.indexOf(bytes, NAME) < 0
                ? bytes
                : CallRewrite.rewrite(bytes, plugin, ListenerCalls::redirected);
    }

    /** The static method a call becomes; null when it stays. */
    private static CallRewrite.Target redirected(InvokeInstruction ii) {
        if (ii.opcode() != Opcode.INVOKEVIRTUAL || !ii.owner().asInternalName().equals(HANDLER_LIST)) {
            return null;
        }
        String name = ii.name().stringValue();
        if ((name.equals("register") && ii.typeSymbol().equals(REGISTER))
                || (name.equals("registerAll") && ii.typeSymbol().equals(REGISTER_ALL))) {
            return new CallRewrite.Target(SELF, name, ii.typeSymbol().insertParameterTypes(0, CD_HANDLER_LIST));
        }
        return null;
    }
}
