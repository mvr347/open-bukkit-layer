// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryElement;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.holder.RegistryHolder;

/** Paper's registry holders: a reference to a registry value by key, or an inlined value. */
public final class Holders {
    private Holders() {}

    /** A reference by key; its value is looked up in the registry when asked. */
    public record Reference<T extends RegistryElement.Buildable<T, E, ?>, E>(TypedKey<T> key)
            implements RegistryHolder.Reference<T, E> {
        @Override
        public RegistryKey<T> registryKey() {
            return key.registryKey();
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public T value() {
            org.bukkit.Registry registry = RegistryAccess.registryAccess().getRegistry((RegistryKey) key.registryKey());
            return (T) registry.getOrThrow((TypedKey) key);
        }

        @Override
        public E entry() {
            throw new UnsupportedOperationException("Open Bukkit Layer: the registry entry of a reference holder ("
                    + key.key().asString() + ")");
        }
    }

    /** An inlined value with its entry. */
    public record Inlined<T extends RegistryElement.Buildable<T, E, ?>, E>(RegistryKey<T> registryKey, T value, E entry)
            implements RegistryHolder.Inlined<T, E> {}
}
