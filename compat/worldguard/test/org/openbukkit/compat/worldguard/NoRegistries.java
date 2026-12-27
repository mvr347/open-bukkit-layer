// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.worldguard;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.stream.Stream;
import org.bukkit.Keyed;
import org.bukkit.Registry;
import org.bukkit.potion.PotionEffectType;

/**
 * The registries of {@link UseFlagsTest}, which has no server: all empty, but every potion effect
 * is there, as the API reads its constants from them.
 */
public final class NoRegistries implements RegistryAccess {
    @Override
    @Deprecated(since = "1.20.6", forRemoval = true)
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return registry(type == PotionEffectType.class);
    }

    @Override
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
        return registry(key == RegistryKey.MOB_EFFECT);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> registry(boolean effects) {
        return (Registry<T>) Proxy.newProxyInstance(
                NoRegistries.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (self, method, with) -> switch (method.getName()) {
                    case "iterator" -> Collections.emptyIterator();
                    case "stream", "keyStream" -> Stream.empty();
                    case "get", "getOrThrow" -> effects ? Effect.NEW.invoke() : null;
                    default -> null;
                });
    }

    /** A potion effect without any of its methods. */
    private static final class Effect {
        private static final MethodHandle NEW = constructor();

        private static MethodHandle constructor() {
            ClassDesc base = ClassDesc.of(PotionEffectType.class.getName());
            byte[] code = ClassFile.of()
                    .build(
                            ClassDesc.of(NoRegistries.class.getPackageName(), "NoEffect"),
                            type -> type.withSuperclass(base)
                                    .withMethodBody(
                                            ConstantDescs.INIT_NAME,
                                            ConstantDescs.MTD_void,
                                            ClassFile.ACC_PUBLIC,
                                            body -> body.aload(0)
                                                    .invokespecial(
                                                            base, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                                                    .return_()));
            try {
                var lookup = MethodHandles.lookup();
                return lookup.findConstructor(lookup.defineClass(code), MethodType.methodType(void.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
