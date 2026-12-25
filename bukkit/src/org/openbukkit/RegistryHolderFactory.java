// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.registry.RegistryBuilder;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.RegistryElement;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.RegistryBuilderProvider;
import io.papermc.paper.registry.event.RegistryFactory;
import io.papermc.paper.registry.holder.RegistryHolder;
import io.papermc.paper.registry.set.RegistryHolderSet;
import io.papermc.paper.registry.set.RegistryHolderSetBuilder;
import io.papermc.paper.registry.set.RegistrySetProvider;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.bukkit.Keyed;
import org.openbukkit.registry.Holders;

/**
 * Paper's holders and holder sets of the registry events ({@link RegistryFactory}) and of
 * {@code RegistrySet.holderSetBuilder} ({@link RegistrySetProvider}): references by key, inlined
 * values built in place.
 */
public final class RegistryHolderFactory implements RegistryFactory, RegistrySetProvider {
    static final RegistryHolderFactory INSTANCE = new RegistryHolderFactory();

    public RegistryHolderFactory() {}

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <V extends Keyed> Tag<V> getOrCreateTag(TagKey<V> tagKey) {
        return new BootstrapEvents.TagRef(tagKey);
    }

    @Override
    public <V extends Keyed & RegistryElement.Buildable<V, E, B>, E, B extends RegistryBuilder<V>>
            RegistryHolder.Reference<V, E> getOrCreateReferenceHolder(TypedKey<V> key) {
        return new Holders.Reference<>(Objects.requireNonNull(key, "key"));
    }

    @Override
    public <V extends Keyed & RegistryElement.Inlineable<V, E, B>, E, B extends RegistryBuilder<V>>
            RegistryHolder.Inlined<V, E> createInlinedHolder(
                    RegistryKey<V> registryKey, Consumer<RegistryBuilderFactory<V, ? extends B>> value) {
        return inlined(registryKey, RegistryBuilderProvider.instance().create(registryKey, value));
    }

    /** An inlined value: the layer's inlined values are their own registry entries. */
    @SuppressWarnings("unchecked")
    static <V extends RegistryElement.Buildable<V, E, ?>, E> RegistryHolder.Inlined<V, E> inlined(
            RegistryKey<V> registryKey, V value) {
        return new Holders.Inlined<>(registryKey, value, (E) value);
    }

    @Override
    public <V extends Keyed & RegistryElement.Inlineable<V, E, B>, E, B extends RegistryBuilder<V>>
            RegistryHolderSetBuilder<V, E, B> createSetBuilder(RegistryKey<V> registryKey) {
        return new SetBuilder<>(Objects.requireNonNull(registryKey, "registryKey"));
    }

    @Override
    public <T extends Keyed & RegistryElement.Inlineable<T, E, B>, E, B extends RegistryBuilder<T>>
            RegistryHolderSetBuilder<T, E, B> registryHolderSetBuilder(RegistryKey<T> registryKey) {
        return createSetBuilder(registryKey);
    }

    /** A holder set's builder: registered values and keys become references, the others inlined. */
    static final class SetBuilder<
                    V extends Keyed & RegistryElement.Inlineable<V, E, B>, E, B extends RegistryBuilder<V>>
            implements RegistryHolderSetBuilder<V, E, B> {
        private final RegistryKey<V> registryKey;
        private final List<RegistryHolder<V, E>> holders = new ArrayList<>();

        SetBuilder(RegistryKey<V> registryKey) {
            this.registryKey = registryKey;
        }

        @Override
        public RegistryHolderSetBuilder<V, E, B> add(V value) {
            Objects.requireNonNull(value, "value");
            org.bukkit.NamespacedKey key = registered(value);
            holders.add(
                    key != null
                            ? new Holders.Reference<>(TypedKey.create(registryKey, key))
                            : inlined(registryKey, value));
            return this;
        }

        @Override
        public RegistryHolderSetBuilder<V, E, B> add(TypedKey<V> key) {
            holders.add(new Holders.Reference<>(Objects.requireNonNull(key, "key")));
            return this;
        }

        @Override
        public RegistryHolderSetBuilder<V, E, B> add(Consumer<RegistryBuilderFactory<V, ? extends B>> value) {
            holders.add(inlined(registryKey, RegistryBuilderProvider.instance().create(registryKey, value)));
            return this;
        }

        @Override
        public RegistryHolderSet<V, E> build() {
            return new HolderSet<>(registryKey, List.copyOf(holders));
        }

        /** The value's key when it is registered, else null. */
        private static org.bukkit.NamespacedKey registered(Keyed value) {
            try {
                return value.getKey();
            } catch (IllegalStateException e) {
                return null;
            }
        }
    }

    record HolderSet<V extends RegistryElement.Buildable<V, E, ?>, E>(
            RegistryKey<V> registryKey, List<RegistryHolder<V, E>> holderList) implements RegistryHolderSet<V, E> {
        @Override
        public Collection<RegistryHolder<V, E>> holders() {
            return holderList;
        }

        @Override
        public int size() {
            return holderList.size();
        }
    }
}
