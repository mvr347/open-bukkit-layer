// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.registry.event;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.registry.RegistryBuilder;
import io.papermc.paper.registry.RegistryElement;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.event.type.RegistryEntryAddConfiguration;
import io.papermc.paper.registry.event.type.RegistryEntryAddEventType;
import java.util.function.Predicate;
import org.openbukkit.PaperCommands;

/**
 * The registry lifecycle event types on Soulshale (found through {@link java.util.ServiceLoader};
 * in the API's package because the provider interface is package-private). Composition fires in
 * the bootstrap and adds the plugin's entries as a data pack; entry additions (changing entries,
 * the server's and the plugins') are handed to the server, which calls them while it loads its
 * data packs ({@code org.openbukkit.RegistryModifications}).
 */
public final class OpenBukkitRegistryEventTypes implements RegistryEventTypeProvider {
    public OpenBukkitRegistryEventTypes() {}

    @Override
    public <T extends RegistryElement.Modifiable<T, E, B>, E, B extends RegistryBuilder<T>>
            RegistryEntryAddEventType<T, B> registryEntryAdd(RegistryKey<T> key) {
        String name = "registry_entry_add:" + key.key().asString();
        return new RegistryEntryAddEventType<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public RegistryEntryAddConfiguration<T> newHandler(
                    LifecycleEventHandler<? super RegistryEntryAddEvent<T, B>> handler) {
                return new EntryAdd<>(key, handler);
            }
        };
    }

    @Override
    public <T extends RegistryElement.Modifiable<T, E, B>, E, B extends RegistryBuilder<T>>
            LifecycleEventType.Prioritizable<BootstrapContext, RegistryComposeEvent<T, B>> registryCompose(
                    RegistryKey<T> key) {
        return PaperCommands.prioritized("registry_compose:" + key.key().asString());
    }

    /**
     * The configuration of an entry addition handler: its registry, priority (monitor: last,
     * {@link Integer#MAX_VALUE}) and filter; the one key of {@link #filter(TypedKey)}, so the
     * server calls it for that entry only.
     */
    public static final class EntryAdd<T> implements RegistryEntryAddConfiguration<T> {
        private final RegistryKey<T> registry;
        private final LifecycleEventHandler<? super RegistryEntryAddEvent<T, ?>> handler;
        private Predicate<TypedKey<T>> filter = k -> true;
        private TypedKey<T> key;
        private boolean keyOnly;
        private int priority;

        @SuppressWarnings({"unchecked", "rawtypes"})
        EntryAdd(RegistryKey<T> registry, LifecycleEventHandler<?> handler) {
            this.registry = registry;
            this.handler = (LifecycleEventHandler) handler;
        }

        @Override
        public RegistryEntryAddConfiguration<T> filter(TypedKey<T> key) {
            this.filter = key::equals;
            this.key = key;
            this.keyOnly = true;
            return this;
        }

        @Override
        public RegistryEntryAddConfiguration<T> filter(Predicate<TypedKey<T>> filter) {
            this.filter = filter;
            this.key = null;
            this.keyOnly = false;
            return this;
        }

        @Override
        public RegistryEntryAddConfiguration<T> priority(int priority) {
            this.priority = priority;
            return this;
        }

        @Override
        public RegistryEntryAddConfiguration<T> monitor() {
            this.priority = Integer.MAX_VALUE;
            return this;
        }

        public RegistryKey<T> registry() {
            return registry;
        }

        /** The one entry it is for; null for a filter that may take any. */
        public TypedKey<T> key() {
            return keyOnly ? key : null;
        }

        public int priority() {
            return priority;
        }

        public boolean accepts(TypedKey<T> key) {
            return filter.test(key);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        public void run(RegistryEntryAddEvent<T, ?> event) {
            ((LifecycleEventHandler) handler).run(event);
        }
    }
}
