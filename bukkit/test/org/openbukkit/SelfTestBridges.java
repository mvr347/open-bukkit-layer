// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.bukkit.entity.EntityType;

/**
 * Covariant API methods of the generated classes: a method an interface declares with a wider
 * return type than the one the layer implements (InventoryHolder getInventory() of a horse, whose
 * AbstractHorse getInventory() returns an AbstractHorseInventory) forwards to that implementation
 * instead of throwing, for every entity type and every other class the self test generated.
 */
final class SelfTestBridges {
    private SelfTestBridges() {}

    @SuppressWarnings("unchecked")
    static void run() throws Exception {
        for (EntityType t : EntityType.values()) {
            if (t != EntityType.UNKNOWN
                    && t != EntityType.PLAYER
                    && t.getEntityClass() != null
                    && t.getEntityClass().isInterface()) {
                Impl.of(VEntity.class, VEntityKinds.interfaces(t));
            }
        }
        Method missingMethods = Impl.class.getDeclaredMethod("missingMethods", Class.class, List.class, Set.class);
        Method covariant = Impl.class.getDeclaredMethod("covariant", Method.class);
        Method key = Impl.class.getDeclaredMethod("key", Method.class);
        missingMethods.setAccessible(true);
        covariant.setAccessible(true);
        key.setAccessible(true);
        List<List<Class<?>>> generated = new ArrayList<>();
        for (String name : new String[] {"GENERATED", "GENERATED_WITH"}) {
            Field f = Impl.class.getDeclaredField(name);
            f.setAccessible(true);
            for (Object k : ((Map<Object, Class<?>>) f.get(null)).keySet()) {
                generated.add(k instanceof Class<?> c ? List.of(c) : (List<Class<?>>) k);
            }
        }
        Set<String> shadowed = new TreeSet<>();
        Set<String> forwarded = new TreeSet<>();
        Set<String> toStubs = new TreeSet<>();
        for (List<Class<?>> k : generated) {
            Map<String, Method> missing = (Map<String, Method>)
                    missingMethods.invoke(null, k.get(0), k.subList(1, k.size()), new HashSet<Class<?>>());
            for (Method m : missing.values()) {
                String what = m.getDeclaringClass().getSimpleName() + "." + m.getName() + " of "
                        + k.get(k.size() - 1).getSimpleName();
                if (!m.isBridge()) {
                    Method impl = narrower(k, m);
                    if (impl != null) {
                        shadowed.add(what + " (" + impl.getDeclaringClass().getSimpleName() + " has it)");
                    }
                    continue;
                }
                Method target = (Method) covariant.invoke(null, m);
                if (target == null) {
                    shadowed.add(what + " (bridge without its method)");
                } else if (missing.containsKey((String) key.invoke(null, target))) {
                    toStubs.add(target.getDeclaringClass().getSimpleName() + "." + target.getName() + " of " + k);
                } else {
                    forwarded.add(m.getDeclaringClass().getSimpleName() + "." + m.getName() + " -> "
                            + target.getDeclaringClass().getSimpleName());
                }
            }
        }
        System.out.println("covariant API methods forwarded: " + forwarded);
        System.out.println("covariant API methods whose method the layer lacks (they throw as that one): " + toStubs);
        check(
                shadowed.isEmpty(),
                "no generated stub hides a covariant implementation in " + generated.size() + " classes: " + shadowed);
    }

    /** A non-abstract method of {@code k}'s classes or interfaces like {@code m} with a narrower return type. */
    private static Method narrower(List<Class<?>> k, Method m) {
        List<Class<?>> types = new ArrayList<>();
        for (Class<?> c = k.get(0); c != null; c = c.getSuperclass()) {
            types.add(c);
            types.addAll(List.of(c.getInterfaces()));
        }
        types.addAll(k.subList(1, k.size()));
        Set<Class<?>> seen = new HashSet<>();
        for (int i = 0; i < types.size(); i++) {
            Class<?> c = types.get(i);
            if (!seen.add(c)) {
                continue;
            }
            if (c.isInterface()) {
                types.addAll(List.of(c.getInterfaces()));
            }
            Method[] declared;
            try {
                declared = c.getDeclaredMethods();
            } catch (LinkageError e) {
                // CraftBukkit's facades name Mojang's classes, which the self test has not.
                continue;
            }
            for (Method o : declared) {
                if (!Modifier.isAbstract(o.getModifiers())
                        && !Modifier.isStatic(o.getModifiers())
                        && !o.isBridge()
                        && o.getName().equals(m.getName())
                        && o.getReturnType() != m.getReturnType()
                        && m.getReturnType().isAssignableFrom(o.getReturnType())
                        && java.util.Arrays.equals(o.getParameterTypes(), m.getParameterTypes())) {
                    return o;
                }
            }
        }
        return null;
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }
}
