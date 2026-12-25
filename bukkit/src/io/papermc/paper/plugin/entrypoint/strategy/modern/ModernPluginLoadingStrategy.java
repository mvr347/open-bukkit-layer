// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.plugin.entrypoint.strategy.modern;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.dependency.MetaDependencyTree;
import io.papermc.paper.plugin.entrypoint.strategy.ProviderLoadingStrategy;
import io.papermc.paper.plugin.provider.PluginProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.plugin.UnknownDependencyException;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Paper's provider loading, under its name: every provider goes into the dependency tree, one whose
 * required dependencies the tree lacks is logged and left out, the rest are created with the
 * plugins they depend on (required, soft) first. A provider that fails to create is logged and
 * left out; one that gives no instance (a bootstrapper the layer runs with its plugin) too.
 */
public class ModernPluginLoadingStrategy<T> implements ProviderLoadingStrategy<T> {
    @Override
    public List<ProviderPair<T>> loadProviders(List<PluginProvider<T>> providers, MetaDependencyTree dependencyTree) {
        Map<String, PluginProvider<T>> byName = new LinkedHashMap<>();
        for (PluginProvider<T> provider : providers) {
            PluginMeta meta = provider.getMeta();
            PluginProvider<T> other = byName.putIfAbsent(meta.getName(), provider);
            if (other != null) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "Ambiguous plugin name '" + meta.getName() + "' for files '" + other.getSource() + "' and '"
                                + provider.getSource() + "' in '" + provider.getParentSource() + "'");
                continue;
            }
            dependencyTree.add(provider);
        }
        for (var it = byName.values().iterator(); it.hasNext(); ) {
            PluginProvider<T> provider = it.next();
            List<String> missing = provider.validateDependencies(dependencyTree);
            if (!missing.isEmpty()) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "Could not load '" + provider.getSource() + "' in '" + provider.getParentSource() + "': "
                                + Native.trace(new UnknownDependencyException(
                                        missing, provider.getMeta().getName())));
                dependencyTree.remove(provider);
                it.remove();
            }
        }
        List<ProviderPair<T>> loaded = new ArrayList<>();
        for (PluginProvider<T> provider : order(byName)) {
            try {
                T provided = provider.createInstance();
                if (provided != null) {
                    loaded.add(new ProviderPair<>(provider, provided));
                }
            } catch (Throwable t) {
                Native.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "Could not load plugin '" + provider.getFileName() + "' in folder '"
                                + provider.getParentSource() + "': " + Native.trace(t));
            }
        }
        return loaded;
    }

    /** The providers with those they depend on (by name or provided name) first; a cycle keeps the given order. */
    private static <T> List<PluginProvider<T>> order(Map<String, PluginProvider<T>> byName) {
        Map<String, PluginProvider<T>> owner = new LinkedHashMap<>();
        for (PluginProvider<T> p : byName.values()) {
            owner.putIfAbsent(p.getMeta().getName(), p);
            for (String provided : p.getMeta().getProvidedPlugins()) {
                owner.putIfAbsent(provided, p);
            }
        }
        List<PluginProvider<T>> out = new ArrayList<>();
        Set<PluginProvider<T>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PluginProvider<T> p : byName.values()) {
            visit(p, owner, out, seen);
        }
        return out;
    }

    private static <T> void visit(
            PluginProvider<T> p,
            Map<String, PluginProvider<T>> owner,
            List<PluginProvider<T>> out,
            Set<PluginProvider<T>> seen) {
        if (!seen.add(p)) {
            return;
        }
        List<String> before = new ArrayList<>(p.getMeta().getPluginDependencies());
        before.addAll(p.getMeta().getPluginSoftDependencies());
        for (String name : before) {
            PluginProvider<T> dependency = owner.get(name);
            if (dependency != null && dependency != p) {
                visit(dependency, owner, out, seen);
            }
        }
        out.add(p);
    }
}
