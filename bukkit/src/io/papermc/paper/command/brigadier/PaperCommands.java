// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.command.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.registrar.PaperRegistrar;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * The server's command registrar under Paper's name, the {@code registrar()} of every
 * {@code COMMANDS} lifecycle event. Command libraries reach it directly: CommandAPI takes Mojang's
 * {@code getBuildContext()} for its argument types, plugins that register commands
 * after the start (TheBrewingProject, zMenu) make it {@link #setValid() valid} for a moment, call
 * {@code register} and read {@link #getDispatcherInternal()}. The commands go to the layer's
 * Brigadier dispatcher and the command map ({@link org.openbukkit.PaperCommands}). Its own fields
 * and methods name no Minecraft class (plugin managers list them by reflection, also without NMS
 * mode); {@code getBuildContext()} comes from {@link org.openbukkit.PaperCommandsContext}.
 */
public class PaperCommands
        implements Commands, PaperRegistrar<LifecycleEventOwner>, org.openbukkit.PaperCommandsContext {
    public static final PaperCommands INSTANCE = new PaperCommands();

    /** The owner of the handler that runs; null outside the event. */
    private LifecycleEventOwner currentContext;
    /**
     * Paper's field of Mojang's build context, which plugins read by reflection in the event
     * (MonkeyLib538); null without NMS mode, typed Object for the plugin managers above.
     */
    private Object buildContext;
    /** Whether the registrar is closed: outside the {@code COMMANDS} event, as on Paper (plugins set it by reflection). */
    private boolean invalid = true;

    @Override
    public void setCurrentContext(LifecycleEventOwner context) {
        currentContext = context;
    }

    public void setValid() {
        if (org.openbukkit.NmsMode.running()) {
            buildContext = getBuildContext();
        }
        invalid = false;
    }

    @Override
    public void invalidate() {
        invalid = true;
    }

    /** The dispatcher, also outside the event. */
    public CommandDispatcher<CommandSourceStack> getDispatcherInternal() {
        return org.openbukkit.PaperCommands.dispatcher();
    }

    @Override
    public CommandDispatcher<CommandSourceStack> getDispatcher() {
        if (invalid) {
            throw new IllegalStateException("cannot access the dispatcher in this context");
        }
        return getDispatcherInternal();
    }

    @Override
    public Set<String> register(
            LiteralCommandNode<CommandSourceStack> node, String description, Collection<String> aliases) {
        return register(owner().getPluginMeta(), node, description, aliases);
    }

    @Override
    public Set<String> register(
            PluginMeta meta,
            LiteralCommandNode<CommandSourceStack> node,
            String description,
            Collection<String> aliases) {
        return registerWithFlags(meta, node, description, aliases, Set.of());
    }

    @Override
    public Set<String> registerWithFlags(
            PluginMeta meta,
            LiteralCommandNode<CommandSourceStack> node,
            String description,
            Collection<String> aliases,
            Set<CommandRegistrationFlag> flags) {
        return org.openbukkit.PaperCommands.registerWithFlags(plugin(meta), meta, node, description, aliases, flags);
    }

    @Override
    public Set<String> register(String label, String description, Collection<String> aliases, BasicCommand basic) {
        return register(owner().getPluginMeta(), label, description, aliases, basic);
    }

    @Override
    public Set<String> register(
            PluginMeta meta, String label, String description, Collection<String> aliases, BasicCommand basic) {
        return org.openbukkit.PaperCommands.register(plugin(meta), meta, label, description, aliases, basic);
    }

    private LifecycleEventOwner owner() {
        return Objects.requireNonNull(currentContext, "No lifecycle owner context is set");
    }

    /** The plugin a command of {@code meta} belongs to: the event's owner, else the plugin of that name. */
    private Plugin plugin(PluginMeta meta) {
        if (currentContext instanceof Plugin p && p.getPluginMeta() == meta) {
            return p;
        }
        Plugin p = Bukkit.getPluginManager().getPlugin(meta.getName());
        if (p == null) {
            throw new IllegalArgumentException("No plugin " + meta.getName() + " to register commands for");
        }
        return p;
    }
}
