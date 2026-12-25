// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import org.bukkit.NamespacedKey;

/**
 * A registry entry of an interface type the layer does not implement yet: it knows its key and
 * translation key; default methods run, every other method throws naming itself.
 */
public final class KeyedStandIn implements InvocationHandler {
    private final NamespacedKey key;
    private final Class<?> type;
    private final String translationKey;

    KeyedStandIn(NamespacedKey key, Class<?> type, String kind) {
        this.key = key;
        this.type = type;
        this.translationKey = translationKey(kind, key);
    }

    /** An entry of an interface type outside any registry (e.g. {@code Biome.CUSTOM}). */
    @SuppressWarnings("unchecked")
    public static <T> T create(Class<T> type, NamespacedKey key, String kind) {
        return (T)
                Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, new KeyedStandIn(key, type, kind));
    }

    static String translationKey(String kind, NamespacedKey key) {
        return kind + "." + key.getNamespace() + "." + key.getKey().replace('/', '.');
    }

    @Override
    public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
        switch (m.getName()) {
            case "getKey", "getKeyOrThrow", "key":
                if (m.getParameterCount() == 0) {
                    return key;
                }
                break;
            case "getKeyOrNull":
                return key;
            case "getDefaultValue":
                if (type == org.bukkit.attribute.Attribute.class && m.getParameterCount() == 0) {
                    return org.openbukkit.VAttribute.defaultOf((org.bukkit.attribute.Attribute) proxy);
                }
                break;
            case "isRegistered":
                return true;
            case "is":
                if (m.getParameterCount() == 1) {
                    return switch (args[0]) {
                        case io.papermc.paper.registry.TypedKey<?> k ->
                            key.asString().equals(k.key().asString());
                        case io.papermc.paper.registry.tag.TagKey<?> t ->
                            VTag.has(t.registryKey().key().asString(), t.key().asString(), key);
                        case net.kyori.adventure.key.Key k -> key.asString().equals(k.asString());
                        case null, default -> false;
                    };
                }
                break;
            case "translationKey", "getTranslationKey":
                // The API's own key where it has one (Villager.Profession, Biome), as Paper keeps it.
                return m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args) : translationKey;
            case "equals":
                return proxy == args[0];
            case "hashCode":
                return key.hashCode();
            case "toString":
                return type.getSimpleName() + "{" + key + "}";
            case "ordinal":
                // Former enums (OldEnum): the index among the type's values, as LegacyEnums counts.
                if (m.getParameterCount() == 0) {
                    return org.openbukkit.LegacyEnums.ordinal(proxy);
                }
                break;
            case "compareTo":
                if (m.getParameterCount() == 1 && args[0] != null && !(args[0] instanceof Enum<?>)) {
                    return org.openbukkit.LegacyEnums.compareTo(proxy, args[0]);
                }
                break;
            case "name":
                if (m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                    return key.getKey()
                            .toUpperCase(java.util.Locale.ROOT)
                            .replace('/', '_')
                            .replace('.', '_');
                }
                break;
            default:
                break;
        }
        if (m.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, m, args);
        }
        throw new UnsupportedOperationException("Open Bukkit Layer: " + type.getSimpleName() + "." + m.getName()
                + " is not implemented yet (" + type.getName() + ")");
    }

    static boolean is(Object o) {
        return Proxy.isProxyClass(o.getClass()) && Proxy.getInvocationHandler(o) instanceof KeyedStandIn;
    }
}
