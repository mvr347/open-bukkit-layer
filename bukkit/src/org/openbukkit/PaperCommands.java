// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandRegistrationFlag;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.MonitorLifecycleEventHandlerConfiguration;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.PrioritizedLifecycleEventHandlerConfiguration;
import io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEventImpl;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.TagEventTypeProvider;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's lifecycle events with the {@code COMMANDS} registrar: Brigadier commands and
 * {@link BasicCommand}s of Paper plugins. They run in the layer's Brigadier dispatcher and are
 * Bukkit commands of the command map at the same time, so the server's tab completion and
 * permission filter treat them like every Bukkit command; the client gets the Brigadier tree
 * with its argument types ({@link CommandTrees}), a basic command a literal with a greedy
 * argument. The bootstrap events (tags, datapack discovery, registry composition) fire when a
 * bootstrapper's handlers are handed over ({@link BootstrapEvents}). The API finds the event types through
 * {@link io.papermc.paper.plugin.lifecycle.event.types.OpenBukkitLifecycleEventTypes}.
 */
public final class PaperCommands {
    private PaperCommands() {}

    private static final String COMMANDS = "commands";
    static final CommandDispatcher<CommandSourceStack> DISPATCHER = new CommandDispatcher<>();
    private static final List<Registered> HANDLERS = new ArrayList<>();
    private static boolean started;

    private record Registered(Plugin plugin, Config<?> config) {}

    /** A handler configuration of any lifecycle event type. */
    static final class Config<O extends LifecycleEventOwner>
            implements PrioritizedLifecycleEventHandlerConfiguration<O>, MonitorLifecycleEventHandlerConfiguration<O> {
        final String type;
        final LifecycleEventHandler<LifecycleEvent> handler;
        int priority;

        @SuppressWarnings("unchecked")
        Config(String type, LifecycleEventHandler<?> handler) {
            this.type = type;
            this.handler = (LifecycleEventHandler<LifecycleEvent>) handler;
        }

        @Override
        public Config<O> priority(int value) {
            priority = value;
            return this;
        }

        @Override
        public Config<O> monitor() {
            priority = Integer.MAX_VALUE;
            return this;
        }
    }

    private record Type<O extends LifecycleEventOwner, E extends LifecycleEvent>(String name)
            implements LifecycleEventType.Prioritizable<O, E> {
        @Override
        public PrioritizedLifecycleEventHandlerConfiguration<O> newHandler(LifecycleEventHandler<? super E> handler) {
            return new Config<>(name, handler);
        }
    }

    private record MonitorType<O extends LifecycleEventOwner, E extends LifecycleEvent>(String name)
            implements LifecycleEventType.Monitorable<O, E> {
        @Override
        public MonitorLifecycleEventHandlerConfiguration<O> newHandler(LifecycleEventHandler<? super E> handler) {
            return new Config<>(name, handler);
        }
    }

    /** {@code LifecycleEventTypeProvider.monitor}. */
    public static <O extends LifecycleEventOwner, E extends LifecycleEvent>
            LifecycleEventType.Monitorable<O, E> monitor(String name) {
        return new MonitorType<>(name);
    }

    /** {@code LifecycleEventTypeProvider.prioritized}. */
    public static <O extends LifecycleEventOwner, E extends LifecycleEvent>
            LifecycleEventType.Prioritizable<O, E> prioritized(String name) {
        return new Type<>(name);
    }

    /** {@code LifecycleEventTypeProvider.tagProvider}: tag events of a registry ({@link BootstrapEvents}). */
    public static TagEventTypeProvider tagProvider() {
        return new TagEventTypeProvider() {
            @Override
            public <T>
                    LifecycleEventType.Prioritizable<
                                    io.papermc.paper.plugin.bootstrap.BootstrapContext,
                                    ReloadableRegistrarEvent<io.papermc.paper.tag.PreFlattenTagRegistrar<T>>>
                            preFlatten(RegistryKey<T> key) {
                return new Type<>(BootstrapEvents.TAGS_PRE + key.key().asString());
            }

            @Override
            public <T>
                    LifecycleEventType.Prioritizable<
                                    io.papermc.paper.plugin.bootstrap.BootstrapContext,
                                    ReloadableRegistrarEvent<io.papermc.paper.tag.PostFlattenTagRegistrar<T>>>
                            postFlatten(RegistryKey<T> key) {
                return new Type<>(BootstrapEvents.TAGS_POST + key.key().asString());
            }
        };
    }

    /** A plugin's {@code LifecycleEventManager.registerEventHandler}. */
    static void add(Plugin plugin, Object config) {
        if (config instanceof io.papermc.paper.registry.event.OpenBukkitRegistryEventTypes.EntryAdd<?> entryAdd) {
            RegistryModifications.add(plugin, entryAdd);
            return;
        }
        if (!(config instanceof Config<?> c)) {
            return;
        }
        if (BootstrapEvents.handles(c.type)) {
            if (PluginPacks.finished()) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        plugin.getName() + " registered a handler of " + c.type
                                + " after the bootstrap: it never runs");
            } else {
                BootstrapEvents.fire(plugin, c.type, c.handler::run);
            }
            return;
        }
        synchronized (HANDLERS) {
            HANDLERS.add(new Registered(plugin, c));
        }
        if (started && COMMANDS.equals(c.type)) {
            fire(List.of(new Registered(plugin, c)), ReloadableRegistrarEvent.Cause.INITIAL);
        }
    }

    /** Fires {@code COMMANDS} for the handlers so far (once the plugins of the start are enabled). */
    static void start() {
        started = true;
        List<Registered> commands;
        synchronized (HANDLERS) {
            commands = HANDLERS.stream()
                    .filter(r -> COMMANDS.equals(r.config.type))
                    .toList();
        }
        fire(commands, ReloadableRegistrarEvent.Cause.INITIAL);
    }

    /**
     * Fires {@code COMMANDS} again with cause {@code RELOAD} ({@code Bukkit.reloadData}, as on
     * Paper): Skript registers the commands of scripts loaded after the start this way.
     */
    static void reload() {
        if (!started) {
            return;
        }
        List<Registered> commands;
        synchronized (HANDLERS) {
            commands = HANDLERS.stream()
                    .filter(r -> COMMANDS.equals(r.config.type))
                    .toList();
        }
        fire(commands, ReloadableRegistrarEvent.Cause.RELOAD);
    }

    private static void fire(List<Registered> handlers, ReloadableRegistrarEvent.Cause cause) {
        List<Registered> sorted = new ArrayList<>(handlers);
        sorted.sort(Comparator.comparingInt(r -> r.config.priority));
        var commands = io.papermc.paper.command.brigadier.PaperCommands.INSTANCE;
        ReloadableRegistrarEvent<Commands> event = new ReloadableRegistrarEvent<>() {
            @Override
            public Commands registrar() {
                return commands;
            }

            @Override
            public Cause cause() {
                return cause;
            }
        };
        // As on Paper: the registrar is the server's one, valid while the event runs, with the
        // handler's plugin as its context.
        commands.setValid();
        try {
            for (Registered r : sorted) {
                if (!r.plugin.isEnabled()) {
                    continue;
                }
                commands.setCurrentContext(r.plugin);
                try {
                    r.config.handler.run(event);
                } catch (Throwable t) {
                    // Paper's Bukkit.reloadData drops the reload's future, so a handler failing on a
                    // reload goes unreported there; at the start it stops the server.
                    Native.log(
                            cause == ReloadableRegistrarEvent.Cause.RELOAD
                                    ? SoulCore.LOG_LEVEL_DEBUG
                                    : SoulCore.LOG_LEVEL_ERROR,
                            "Command registration of " + r.plugin.getName() + " failed: " + Native.trace(t));
                }
            }
        } finally {
            commands.setCurrentContext(null);
            commands.invalidate();
        }
        if (!org.openbukkit.Commands.register()) {
            org.openbukkit.Commands.updateAll();
        }
    }

    /**
     * Runs the handlers of a lifecycle event type whose plugin {@code owners} accepts, with
     * {@code event} ({@code LifecycleEventRunner.callEvent}): PlugManX fires the {@code COMMANDS}
     * handlers of a plugin it loaded at run time with its own registrar event. A registrar event
     * has each handler's plugin as the registrar's context while the handler runs, as on Paper.
     */
    @SuppressWarnings("unchecked")
    public static void callEvent(Object type, LifecycleEvent event, Predicate<?> owners) {
        String name = type instanceof Type<?, ?> t ? t.name() : type instanceof MonitorType<?, ?> m ? m.name() : null;
        if (name == null) {
            return;
        }
        Predicate<Object> accepts = (Predicate<Object>) owners;
        List<Registered> handlers = new ArrayList<>();
        synchronized (HANDLERS) {
            for (Registered r : HANDLERS) {
                if (name.equals(r.config.type) && accepts.test(r.plugin)) {
                    handlers.add(r);
                }
            }
        }
        handlers.sort(Comparator.comparingInt(r -> r.config.priority));
        var registrar =
                event instanceof RegistrarEventImpl<?, ?> e ? (RegistrarEventImpl<?, LifecycleEventOwner>) e : null;
        try {
            for (Registered r : handlers) {
                if (!r.plugin.isEnabled()) {
                    continue;
                }
                if (registrar != null) {
                    registrar.setOwner(registrar.castOwner(r.plugin));
                }
                try {
                    r.config.handler.run(event);
                } catch (Throwable t) {
                    Native.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Lifecycle handler of " + r.plugin.getName() + " for " + name + " failed: "
                                    + Native.trace(t));
                }
            }
        } finally {
            if (registrar != null) {
                registrar.setOwner(null);
            }
        }
        if (COMMANDS.equals(name) && !org.openbukkit.Commands.register()) {
            org.openbukkit.Commands.updateAll();
        }
    }

    /** Mojang's build context, made at the first use (the worlds' features are fixed); typed Object, see {@link PaperCommandsContext}. */
    private static volatile Object buildContext;

    /** {@code PaperCommands.getBuildContext} (NMS mode). */
    static Object buildContext() {
        Object context = buildContext;
        if (context == null) {
            var server = (net.minecraft.server.MinecraftServer) NmsMode.server();
            context = net.minecraft.commands.CommandBuildContext.simple(
                    server.getWorldData().enabledFeatures());
            buildContext = context;
        }
        return context;
    }

    /** The dispatcher of Paper plugins' Brigadier commands ({@code PaperCommands.getDispatcherInternal}). */
    public static CommandDispatcher<CommandSourceStack> dispatcher() {
        return DISPATCHER;
    }

    /** The Brigadier tree of a Paper plugin's command; null for other commands. */
    static LiteralCommandNode<CommandSourceStack> brigadier(Command command) {
        return command instanceof Wrapped w ? w.tree : null;
    }

    /** The command source of a sender. */
    record Source(CommandSender sender, Location location, Entity executor) implements CommandSourceStack {
        /** The source of a sender; in NMS mode Mojang's source as well, as on Paper (command libraries rely on it). */
        static CommandSourceStack of(CommandSender sender) {
            Entity e = sender instanceof Entity entity ? entity : null;
            Location at;
            try {
                at = e != null
                        ? e.getLocation()
                        : Layer.server.getWorlds().isEmpty()
                                ? null
                                : Layer.server.getWorlds().getFirst().getSpawnLocation();
            } catch (IllegalStateException notOwned) {
                // an event of a command that owns no world (an unknown command, /difficulty): where
                // the layer last saw the entity, the world's spawn as last read
                at = e instanceof VEntityBase v
                        ? v.lastSeen()
                        : ((VWorld) Layer.server.getWorlds().getFirst()).lastSpawn();
            }
            return of(sender, at);
        }

        static CommandSourceStack of(CommandSender sender, Location at) {
            Entity e = sender instanceof Entity entity ? entity : null;
            if (NmsMode.running()) {
                return NmsMode.paperSource(sender, at, e);
            }
            return new Source(sender, at, e);
        }

        @Override
        public Location getLocation() {
            return location;
        }

        @Override
        public CommandSender getSender() {
            return sender;
        }

        @Override
        public Entity getExecutor() {
            return executor;
        }

        @Override
        public Player getPlayerOrThrow() throws CommandSyntaxException {
            if (executor instanceof Player p) {
                return p;
            }
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                    .dispatcherUnknownCommand()
                    .create();
        }

        @Override
        public Entity getEntityOrThrow() throws CommandSyntaxException {
            if (executor != null) {
                return executor;
            }
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                    .dispatcherUnknownCommand()
                    .create();
        }

        @Override
        public CommandSourceStack withLocation(Location at) {
            return new Source(sender, at, executor);
        }

        @Override
        public CommandSourceStack withExecutor(Entity entity) {
            return new Source(sender, location, entity);
        }

        @Override
        public void sendReply(ComponentLike message) {
            sender.sendMessage(message);
        }

        @Override
        public void sendSuccess(ComponentLike message, boolean broadcast) {
            sender.sendMessage(message);
        }

        @Override
        public void sendFailure(ComponentLike message) {
            sender.sendMessage(message.asComponent().colorIfAbsent(NamedTextColor.RED));
        }
    }

    /**
     * Registers a Brigadier command of {@code plugin} ({@code Commands.registerWithFlags}): in the
     * dispatcher under its label and aliases, each also with the plugin's namespace, and as a
     * Bukkit command of the command map.
     */
    public static Set<String> registerWithFlags(
            Plugin plugin,
            PluginMeta meta,
            LiteralCommandNode<CommandSourceStack> node,
            String description,
            Collection<String> aliases,
            Set<CommandRegistrationFlag> flags) {
        String label = node.getLiteral().toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        names.add(label);
        for (String alias : aliases) {
            names.add(alias.toLowerCase(Locale.ROOT));
        }
        String namespace = meta.getName().toLowerCase(Locale.ROOT).replace(' ', '_');
        for (String name : names) {
            DISPATCHER.getRoot().addChild(copy(node, name));
            DISPATCHER.getRoot().addChild(copy(node, namespace + ":" + name));
        }
        var command = new Wrapped(label, description, aliases, plugin, node) {
            @Override
            public boolean execute(CommandSender sender, String used, String[] args) {
                String line = (used + " " + String.join(" ", args)).strip();
                CommandErrors.execute(DISPATCHER, DISPATCHER.parse(line, Source.of(sender)), line);
                return true;
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String used, String[] args) {
                String line = used + " " + String.join(" ", args);
                var parse = DISPATCHER.parse(line, Source.of(sender));
                return DISPATCHER.getCompletionSuggestions(parse).join().getList().stream()
                        .map(Suggestion::getText)
                        .toList();
            }

            @Override
            public boolean testPermissionSilent(CommandSender sender) {
                // A plugin may take its node out of the dispatcher again (Paper's dispatcher
                // is the command list): then the command is gone.
                var current = DISPATCHER.getRoot().getChild(label);
                return current != null && current.canUse(Source.of(sender));
            }
        };
        Layer.server.commandMap.register(namespace, command);
        return Set.copyOf(names);
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /**
     * Registers a command added to Mojang's tree ({@code Commands.upstreamDispatcher}, NMS mode) for
     * the plugin whose code adds it. Its nodes take Mojang's source, which {@link Source#of} gives then.
     */
    @SuppressWarnings("unchecked")
    static void registerUpstream(Object node) {
        VPluginClassLoader loader =
                WALKER.walk(frames -> frames.map(f -> f.getDeclaringClass().getClassLoader())
                        .filter(VPluginClassLoader.class::isInstance)
                        .map(VPluginClassLoader.class::cast)
                        .findFirst()
                        .orElse(null));
        Plugin plugin = loader == null ? null : loader.getPlugin();
        if (plugin != null) {
            registerWithFlags(
                    plugin,
                    plugin.getPluginMeta(),
                    (LiteralCommandNode<CommandSourceStack>) node,
                    null,
                    List.of(),
                    Set.of());
        }
    }

    /** Registers a {@link BasicCommand} of {@code plugin} as a Bukkit command of the command map. */
    public static Set<String> register(
            Plugin plugin,
            PluginMeta meta,
            String label,
            String description,
            Collection<String> aliases,
            BasicCommand basic) {
        String namespace = meta.getName().toLowerCase(Locale.ROOT).replace(' ', '_');
        var command = new Wrapped(label.toLowerCase(Locale.ROOT), description, aliases, plugin, null) {
            @Override
            public boolean execute(CommandSender sender, String used, String[] args) {
                if (!testPermission(sender)) {
                    return true;
                }
                try {
                    basic.execute(Source.of(sender), args);
                } catch (CommandSyntaxException e) {
                    sender.sendMessage(io.papermc.paper.command.brigadier.OpenBukkitMessages.of(e)
                            .colorIfAbsent(NamedTextColor.RED));
                }
                return true;
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String used, String[] args) {
                return List.copyOf(basic.suggest(Source.of(sender), args));
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String used, String[] args, Location at) {
                return List.copyOf(basic.suggest(Source.of(sender, at), args));
            }

            @Override
            public boolean testPermissionSilent(CommandSender sender) {
                String permission = basic.permission();
                return basic.canUse(sender) && (permission == null || sender.hasPermission(permission));
            }
        };
        Layer.server.commandMap.register(namespace, command);
        List<String> names = new ArrayList<>(List.of(command.getName()));
        names.addAll(aliases);
        return Set.copyOf(names);
    }

    private static LiteralCommandNode<CommandSourceStack> copy(
            LiteralCommandNode<CommandSourceStack> node, String name) {
        var b = LiteralArgumentBuilder.<CommandSourceStack>literal(name)
                .requires(node.getRequirement())
                .executes(node.getCommand());
        if (node.getRedirect() != null) {
            b.forward(node.getRedirect(), node.getRedirectModifier(), node.isFork());
        }
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            b.then(child);
        }
        return b.build();
    }

    /** A Bukkit command of a Paper plugin's registrar. */
    private abstract static class Wrapped extends Command implements PluginIdentifiableCommand {
        private final Plugin plugin;
        /** The Brigadier tree; null for a {@link BasicCommand}. */
        final LiteralCommandNode<CommandSourceStack> tree;

        Wrapped(
                String name,
                String description,
                Collection<String> aliases,
                Plugin plugin,
                LiteralCommandNode<CommandSourceStack> tree) {
            super(name, description == null ? "" : description, "/" + name, new ArrayList<>(aliases));
            this.plugin = plugin;
            this.tree = tree;
        }

        @Override
        public Plugin getPlugin() {
            return plugin;
        }

        @Override
        public boolean testPermission(CommandSender sender) {
            if (testPermissionSilent(sender)) {
                return true;
            }
            sender.sendMessage(net.kyori.adventure.text.Component.text(
                    "I'm sorry, but you do not have permission to perform this command.", NamedTextColor.RED));
            return false;
        }
    }
}
