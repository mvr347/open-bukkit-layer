// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.fromJson;
import static org.openbukkit.Events.setText;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;

import com.destroystokyo.paper.ClientOption;
import com.destroystokyo.paper.event.player.PlayerClientOptionsChangeEvent;
import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent;
import com.destroystokyo.paper.event.profile.ProfileWhitelistVerifyEvent;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent;
import io.papermc.paper.event.connection.configuration.PlayerConnectionInitialConfigureEvent;
import io.papermc.paper.event.player.AsyncChatCommandDecorateEvent;
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import io.papermc.paper.event.player.PlayerServerFullCheckEvent;
import java.lang.foreign.MemorySegment;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.command.UnknownCommandEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerChangedMainHandEvent;
import org.bukkit.event.player.PlayerHideEntityEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerPreLoginEvent;
import org.bukkit.event.player.PlayerRecipeBookSettingsChangeEvent;
import org.bukkit.event.player.PlayerShowEntityEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.MainHand;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;

/**
 * Native events of connections, clients and commands → Bukkit and Paper events: client options
 * and the main hand, the loaded world, movement keys, arm swings, unknown entities, recipe book
 * settings, closed connections, spawn locations, console and unknown commands; the events of
 * the login that come from {@code PLAYER_LOGIN} (pre-login, whitelist, validation, the start of
 * the configuration); entity visibility changes. Keeps each player's last client options.
 */
final class ClientEvents {
    private ClientEvents() {}

    /** Events the layer fires itself, without a native event. */
    static final java.util.Set<Class<? extends Event>> FIRED =
            java.util.Set.of(PlayerHideEntityEvent.class, PlayerShowEntityEvent.class);

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(PlayerClientOptionsChangeEvent.class, SoulEvents.EVENT_PLAYER_CLIENT_OPTIONS);
        m.put(PlayerChangedMainHandEvent.class, SoulEvents.EVENT_PLAYER_CLIENT_OPTIONS);
        m.put(PlayerClientLoadedWorldEvent.class, SoulEvents.EVENT_PLAYER_CLIENT_LOADED);
        m.put(PlayerInputEvent.class, SoulEvents.EVENT_PLAYER_INPUT);
        m.put(PlayerArmSwingEvent.class, SoulEvents.EVENT_PLAYER_ARM_SWING);
        m.put(PlayerAnimationEvent.class, SoulEvents.EVENT_PLAYER_ARM_SWING);
        m.put(PlayerUseUnknownEntityEvent.class, SoulEvents.EVENT_PLAYER_USE_UNKNOWN_ENTITY);
        m.put(PlayerRecipeBookSettingsChangeEvent.class, SoulEvents.EVENT_PLAYER_RECIPE_BOOK_SETTINGS);
        m.put(PlayerConnectionCloseEvent.class, SoulEvents.EVENT_PLAYER_CONNECTION_CLOSE);
        m.put(AsyncPlayerSpawnLocationEvent.class, SoulEvents.EVENT_PLAYER_SPAWN_LOCATION);
        m.put(PlayerSpawnLocationEvent.class, SoulEvents.EVENT_PLAYER_SPAWN_LOCATION);
        m.put(ServerCommandEvent.class, SoulEvents.EVENT_SERVER_COMMAND);
        m.put(RemoteServerCommandEvent.class, SoulEvents.EVENT_SERVER_COMMAND);
        m.put(UnknownCommandEvent.class, SoulEvents.EVENT_UNKNOWN_COMMAND);
        m.put(PlayerPreLoginEvent.class, PreLogin.KIND);
        m.put(ProfileWhitelistVerifyEvent.class, SoulEvents.EVENT_PLAYER_LOGIN);
        m.put(PlayerConnectionValidateLoginEvent.class, SoulEvents.EVENT_PLAYER_LOGIN);
        m.put(PlayerConnectionInitialConfigureEvent.class, SoulEvents.EVENT_PLAYER_LOGIN);
        m.put(org.bukkit.event.player.PlayerLinksSendEvent.class, SoulEvents.EVENT_PLAYER_LOGIN);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_CLIENT_OPTIONS -> options(h.reinterpret(SoulEvents.ClientOptionsEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CLIENT_LOADED -> loaded(h.reinterpret(SoulEvents.ClientLoadedEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_INPUT -> input(h.reinterpret(SoulEvents.InputEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ARM_SWING -> swing(h.reinterpret(SoulEvents.ArmSwingEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_USE_UNKNOWN_ENTITY ->
                unknownEntity(h.reinterpret(SoulEvents.UnknownEntityEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_RECIPE_BOOK_SETTINGS ->
                recipeBook(h.reinterpret(SoulEvents.RecipeBookSettingsEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CONNECTION_CLOSE -> close(h.reinterpret(SoulEvents.ConnectionCloseEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_SPAWN_LOCATION ->
                SpawnLocation.of(h.reinterpret(SoulEvents.SpawnLocationEvent.SIZE));
            case SoulEvents.EVENT_SERVER_COMMAND -> serverCommand(h.reinterpret(SoulEvents.ServerCommandEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_COMMAND -> blockCommand(h.reinterpret(SoulEvents.BlockCommandEvent.SIZE));
            case SoulEvents.EVENT_UNKNOWN_COMMAND -> unknownCommand(h.reinterpret(SoulEvents.UnknownCommandEvent.SIZE));
            case SoulEvents.EVENT_COMMAND_MESSAGE -> commandMessage(h.reinterpret(SoulEvents.CommandMessageEvent.SIZE));
            default -> null;
        };
    }

    private static VPlayer player(MemorySegment e, long offset) {
        return Layer.server.players.get(uuid(e, offset));
    }

    private static boolean flag(MemorySegment e, long offset) {
        return e.get(JAVA_INT, offset) != 0;
    }

    private static InetAddress inet(String address) {
        try {
            return InetAddress.getByName(address.isEmpty() ? "127.0.0.1" : address);
        } catch (java.net.UnknownHostException ex) {
            return InetAddress.getLoopbackAddress();
        }
    }

    // ----- Client options

    /** What a player's client last reported in {@code client_information}. */
    record Options(
            String locale,
            int viewDistance,
            int chatVisibility,
            boolean chatColors,
            int skinParts,
            MainHand mainHand,
            boolean textFiltering,
            boolean listings,
            int particles) {
        /** Vanilla's {@code ClientInformation.createDefault()}: what the server knows before the client says. */
        static final Options DEFAULT = new Options("en_us", 2, 0, true, 0, MainHand.RIGHT, false, false, 0);

        /** The value of a client option (Paper's {@code Player.getClientOption}). */
        Object value(ClientOption<?> option) {
            if (option == ClientOption.LOCALE) {
                return locale;
            } else if (option == ClientOption.VIEW_DISTANCE) {
                return viewDistance;
            } else if (option == ClientOption.CHAT_VISIBILITY) {
                return switch (chatVisibility) {
                    case 0 -> ClientOption.ChatVisibility.FULL;
                    case 1 -> ClientOption.ChatVisibility.SYSTEM;
                    case 2 -> ClientOption.ChatVisibility.HIDDEN;
                    default -> ClientOption.ChatVisibility.UNKNOWN;
                };
            } else if (option == ClientOption.CHAT_COLORS_ENABLED) {
                return chatColors;
            } else if (option == ClientOption.SKIN_PARTS) {
                return new VSkinParts(skinParts);
            } else if (option == ClientOption.MAIN_HAND) {
                return mainHand;
            } else if (option == ClientOption.TEXT_FILTERING_ENABLED) {
                return textFiltering;
            } else if (option == ClientOption.ALLOW_SERVER_LISTINGS) {
                return listings;
            } else if (option == ClientOption.PARTICLE_VISIBILITY) {
                return switch (particles) {
                    case 1 -> ClientOption.ParticleVisibility.DECREASED;
                    case 2 -> ClientOption.ParticleVisibility.MINIMAL;
                    default -> ClientOption.ParticleVisibility.ALL;
                };
            }
            // as Paper: a plain RuntimeException for an option it does not know (also null)
            throw new RuntimeException("Unknown settings type");
        }

        Map<ClientOption<?>, ?> map() {
            Map<ClientOption<?>, Object> m = new IdentityHashMap<>();
            for (ClientOption<?> o : new ClientOption<?>[] {
                ClientOption.LOCALE,
                ClientOption.VIEW_DISTANCE,
                ClientOption.CHAT_VISIBILITY,
                ClientOption.CHAT_COLORS_ENABLED,
                ClientOption.SKIN_PARTS,
                ClientOption.MAIN_HAND,
                ClientOption.TEXT_FILTERING_ENABLED,
                ClientOption.ALLOW_SERVER_LISTINGS,
                ClientOption.PARTICLE_VISIBILITY
            }) {
                m.put(o, value(o));
            }
            return m;
        }
    }

    /** The options a player's client reported: the events see the old ones on the player, which gets the new ones after them. */
    private static Events.State options(MemorySegment e) {
        UUID id = uuid(e, SoulEvents.ClientOptionsEvent.player);
        VPlayer p = Layer.server.joining(id);
        if (p == null) {
            return null;
        }
        Options o = new Options(
                str(e, SoulEvents.ClientOptionsEvent.locale),
                e.get(JAVA_INT, SoulEvents.ClientOptionsEvent.view_distance),
                e.get(JAVA_INT, SoulEvents.ClientOptionsEvent.chat_visibility),
                flag(e, SoulEvents.ClientOptionsEvent.chat_colors),
                e.get(JAVA_INT, SoulEvents.ClientOptionsEvent.skin_parts),
                e.get(JAVA_INT, SoulEvents.ClientOptionsEvent.main_hand) == 0 ? MainHand.LEFT : MainHand.RIGHT,
                flag(e, SoulEvents.ClientOptionsEvent.text_filtering),
                flag(e, SoulEvents.ClientOptionsEvent.server_listings),
                e.get(JAVA_INT, SoulEvents.ClientOptionsEvent.particle_status));
        if (!p.isOnline()) {
            // As Paper: the options of the configuration phase reach the player without events.
            p.clientOptions = o;
            return null;
        }
        java.util.List<Event> events = new java.util.ArrayList<>();
        if (Events.listens(PlayerClientOptionsChangeEvent.class)) {
            events.add(new PlayerClientOptionsChangeEvent(p, o.map()));
        }
        if (o.mainHand() != p.getMainHand() && Events.listens(PlayerChangedMainHandEvent.class)) {
            events.add(new PlayerChangedMainHandEvent(p, o.mainHand()));
        }
        if (events.isEmpty()) {
            p.clientOptions = o;
            return null;
        }
        return new Events.State(e) {
            @Override
            void stage(EventPriority priority) {
                for (Event event : events) {
                    Layer.server.pluginManager.call(event, priority);
                }
            }

            @Override
            void done() {
                p.clientOptions = o;
            }
        };
    }

    // ----- Player client events

    private static Events.State loaded(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.ClientLoadedEvent.player);
        if (p == null || !Events.listens(PlayerClientLoadedWorldEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e, new PlayerClientLoadedWorldEvent(p, flag(e, SoulEvents.ClientLoadedEvent.timed_out)));
    }

    private static Events.State input(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.InputEvent.player);
        if (p == null || !Events.listens(PlayerInputEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e, new PlayerInputEvent(p, new VPlayerMore.Input(e.get(JAVA_INT, SoulEvents.InputEvent.keys))));
    }

    private static Events.State swing(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.ArmSwingEvent.player);
        if (p == null || !EventStates.listens(PlayerArmSwingEvent.class, PlayerAnimationEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e, new PlayerArmSwingEvent(p, PlayerEvents.hand(e.get(JAVA_INT, SoulEvents.ArmSwingEvent.hand))));
    }

    private static Events.State unknownEntity(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.UnknownEntityEvent.player);
        if (p == null || !Events.listens(PlayerUseUnknownEntityEvent.class)) {
            return null;
        }
        long point = SoulEvents.UnknownEntityEvent.point;
        Vector at = new Vector(
                e.get(JAVA_DOUBLE, point + SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, point + SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, point + SoulCore.Vec3.z));
        return EventStates.Fire.of(
                e,
                new PlayerUseUnknownEntityEvent(
                        p,
                        e.get(JAVA_INT, SoulEvents.UnknownEntityEvent.entity_id),
                        flag(e, SoulEvents.UnknownEntityEvent.attack),
                        PlayerEvents.hand(e.get(JAVA_INT, SoulEvents.UnknownEntityEvent.hand)),
                        at));
    }

    private static Events.State recipeBook(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.RecipeBookSettingsEvent.player);
        var types = PlayerRecipeBookSettingsChangeEvent.RecipeBookType.values();
        int book = e.get(JAVA_INT, SoulEvents.RecipeBookSettingsEvent.book);
        if (p == null
                || book < 0
                || book >= types.length
                || !Events.listens(PlayerRecipeBookSettingsChangeEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new PlayerRecipeBookSettingsChangeEvent(
                        p,
                        types[book],
                        flag(e, SoulEvents.RecipeBookSettingsEvent.open),
                        flag(e, SoulEvents.RecipeBookSettingsEvent.filtering)));
    }

    // ----- Connections

    private static Events.State close(MemorySegment e) {
        SavedPlayer.closed(uuid(e, SoulEvents.ConnectionCloseEvent.player));
        if (!Events.listens(PlayerConnectionCloseEvent.class)) {
            return null;
        }
        InetAddress address = inet(str(e, SoulEvents.ConnectionCloseEvent.address));
        return EventStates.Fire.of(
                e,
                new PlayerConnectionCloseEvent(
                        uuid(e, SoulEvents.ConnectionCloseEvent.player),
                        str(e, SoulEvents.ConnectionCloseEvent.name),
                        new InetSocketAddress(address, 0),
                        !Ctx.primary()));
    }

    /**
     * Where a joining player appears: Paper's {@code AsyncPlayerSpawnLocationEvent} first, whole (the
     * configuration comes before the join), then Spigot's {@code PlayerSpawnLocationEvent} per priority
     * with its result; the place goes back after each stage.
     */
    private static final class SpawnLocation extends Events.State {
        private final PlayerSpawnLocationEvent spigot;
        private Location written;

        private SpawnLocation(MemorySegment e, PlayerSpawnLocationEvent spigot, Location written) {
            super(e);
            this.spigot = spigot;
            this.written = written;
        }

        static SpawnLocation of(MemorySegment e) {
            UUID id = uuid(e, SoulEvents.SpawnLocationEvent.player);
            String name = str(e, SoulEvents.SpawnLocationEvent.name);
            Location at = Events.location(e, SoulEvents.SpawnLocationEvent.location);
            if (at.getWorld() == null) {
                return null;
            }
            Location start = at.clone();
            if (Events.listens(AsyncPlayerSpawnLocationEvent.class)) {
                var connection = new VConfigConnection(VProfile.create(id, name), loginAddress(id));
                var async = new AsyncPlayerSpawnLocationEvent(
                        connection, at, flag(e, SoulEvents.SpawnLocationEvent.new_player));
                Layer.server.pluginManager.fire(async);
                if (async.getSpawnLocation() != null && async.getSpawnLocation().getWorld() != null) {
                    at = async.getSpawnLocation();
                }
            }
            VPlayer p = Layer.server.joining(id);
            PlayerSpawnLocationEvent spigot = p != null && Events.listens(PlayerSpawnLocationEvent.class)
                    ? new PlayerSpawnLocationEvent(p, at)
                    : null;
            SpawnLocation s = new SpawnLocation(e, spigot, start);
            s.write(at);
            return s;
        }

        private void write(Location at) {
            if (at != null && at.getWorld() != null && !at.equals(written)) {
                Events.writeLocation(header, SoulEvents.SpawnLocationEvent.location, at);
                written = at.clone();
            }
        }

        @Override
        void stage(EventPriority p) {
            if (spigot == null) {
                return;
            }
            Layer.server.pluginManager.call(spigot, p);
            if (p != EventPriority.MONITOR) {
                write(spigot.getSpawnLocation());
            }
        }
    }

    // ----- Commands

    private static Events.State serverCommand(MemorySegment e) {
        boolean remote = e.get(JAVA_INT, SoulEvents.ServerCommandEvent.sender) == SoulEvents.COMMAND_SENDER_RCON;
        String command = str(e, SoulEvents.ServerCommandEvent.command);
        boolean listened = Events.listens(remote ? RemoteServerCommandEvent.class : ServerCommandEvent.class);
        if (!listened && bukkitCommand(command) == null) {
            // Paper's AsyncChatCommandDecorateEvent of the console's chat commands (say, me, msg, ...)
            String decorated = remote ? null : Events.decorateCommand(null, command);
            if (decorated != null) {
                setText(
                        e.get(ADDRESS, SoulEvents.ServerCommandEvent.command_out),
                        decorated,
                        SoulCore.TEXT_FORMAT_PLAIN);
            }
            return null;
        }
        CommandSender sender =
                remote ? VRemoteConsole.of(rconAddress(e), rconAnswer(e)) : Layer.server.getConsoleSender();
        ServerCommandEvent event = !listened
                ? null
                : remote ? new RemoteServerCommandEvent(sender, command) : new ServerCommandEvent(sender, command);
        return new ConsoleCommand(e, remote, sender, event, command);
    }

    /**
     * Paper's {@code ServerCommandEvent} of a command block or command block minecart (events
     * 1.39): the block's {@code BlockCommandSender} (named "@" unless the block has a name) or
     * the minecart; a changed command line is the one that runs.
     */
    private static Events.State blockCommand(MemorySegment e) {
        if (!Events.listens(ServerCommandEvent.class)) {
            return null;
        }
        CommandSender sender = blockSender(e);
        if (sender == null) {
            return null;
        }
        String command = str(e, SoulEvents.BlockCommandEvent.command);
        ServerCommandEvent event = new ServerCommandEvent(sender, command);
        return EventStates.Fire.of(e, event)
                .shares(Shared.text(
                        e,
                        SoulEvents.BlockCommandEvent.command,
                        SoulEvents.BlockCommandEvent.command_out,
                        event::getCommand,
                        event::setCommand,
                        command));
    }

    /** The command block at the event's block or its command block minecart; null when gone. */
    private static CommandSender blockSender(MemorySegment e) {
        UUID cart = uuid(e, SoulEvents.BlockCommandEvent.entity);
        if (cart.getMostSignificantBits() != 0 || cart.getLeastSignificantBits() != 0) {
            return Layer.server.getEntity(cart) instanceof CommandSender s ? s : null;
        }
        Location at = Events.location(e, SoulEvents.BlockCommandEvent.location);
        return at.getWorld() == null ? null : VSenders.block(at.getBlock());
    }

    /**
     * The Bukkit command a console line runs on Paper, where a plugin's command takes precedence
     * over a Vanilla one with the same label (Essentials' {@code tp}, {@code give}); null for a
     * line the server runs itself.
     */
    private static org.bukkit.command.Command bukkitCommand(String line) {
        String label =
                (line.startsWith("/") ? line.substring(1) : line).split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
        return label.isEmpty() ? null : Layer.server.commandMap.getCommand(label);
    }

    /**
     * A command line of the console or RCON: its {@code ServerCommandEvent}, then, as on Paper,
     * a line whose label the command map has runs as that Bukkit command (on the main thread,
     * as {@link Commands} runs them) instead of the server's command of the same name.
     */
    private static final class ConsoleCommand extends Events.State {
        private final boolean remote;
        private final CommandSender sender;
        private final ServerCommandEvent event;
        /** The command line, of the event if there is one. */
        private String line;

        private final Shared<String> text;

        ConsoleCommand(MemorySegment e, boolean remote, CommandSender sender, ServerCommandEvent event, String line) {
            super(e);
            this.remote = remote;
            this.sender = sender;
            this.event = event;
            this.line = line;
            if (event != null) {
                event.setCancelled(cancelled());
            }
            text = share(Shared.text(
                    e,
                    SoulEvents.ServerCommandEvent.command,
                    SoulEvents.ServerCommandEvent.command_out,
                    () -> event == null ? this.line : event.getCommand(),
                    now -> {
                        this.line = now;
                        if (event != null) event.setCommand(now);
                    },
                    line));
        }

        @Override
        void adopt(boolean cancelled) {
            if (event != null) {
                event.setCancelled(cancelled);
            }
        }

        @Override
        void stage(EventPriority p) {
            if (event != null) {
                Layer.server.pluginManager.call(event, p);
            }
            if (p == EventPriority.MONITOR) {
                return;
            }
            if (event != null) {
                cancel(event.isCancelled());
                if (event.isCancelled()) {
                    return;
                }
                line = event.getCommand();
                text.write();
            }
            // Also without a Bukkit listener another plugin of the server stops the line.
            if (p != EventPriority.HIGHEST || cancelled()) {
                return;
            }
            if (bukkitCommand(line) != null) {
                String run = line.startsWith("/") ? line.substring(1) : line;
                String blocked = VanillaDispatch.blockedLabel(run.split(" ", 2)[0]);
                if (blocked != null) {
                    line = VanillaDispatch.relabel(run, blocked);
                    text.send(line);
                    return;
                }
                cancel(true);
                Commands.dispatchOnMain(sender, run);
                return;
            }
            String decorated = remote ? null : Events.decorateCommand(null, line);
            if (decorated != null) {
                text.send(decorated);
            }
        }
    }

    /** The connection whose answer the command's output is; 0 from a server that does not say (events before 1.51). */
    private static long rconAnswer(MemorySegment e) {
        return e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.ServerCommandEvent.SIZE
                ? 0
                : e.get(JAVA_LONG, SoulEvents.ServerCommandEvent.answer);
    }

    /** The RCON client's address ({@code ip:port}); null from a server that does not send it (events before 1.15). */
    private static java.net.InetSocketAddress rconAddress(MemorySegment e) {
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.ServerCommandEvent.answer) {
            return null;
        }
        String address = str(e, SoulEvents.ServerCommandEvent.address);
        int colon = address.lastIndexOf(':');
        if (address.isEmpty() || colon < 0) {
            return null;
        }
        try {
            String host = address.substring(0, colon);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            return new java.net.InetSocketAddress(inet(host), Integer.parseInt(address.substring(colon + 1)));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Events.State unknownCommand(MemorySegment e) {
        if (!Events.listens(UnknownCommandEvent.class)) {
            return null;
        }
        UUID id = uuid(e, SoulEvents.UnknownCommandEvent.player);
        // Before events 1.56 the record ends before the answer.
        long answer = e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.UnknownCommandEvent.SIZE
                ? 0
                : e.get(JAVA_LONG, SoulEvents.UnknownCommandEvent.answer);
        CommandSender sender = answer != 0
                ? VRemoteConsole.of(null, answer)
                : id.equals(WorldEvents.NIL) ? Layer.server.getConsoleSender() : Layer.server.players.get(id);
        if (sender == null) {
            return null;
        }
        String line = str(e, SoulEvents.UnknownCommandEvent.command);
        Component message = unknownMessage(fromJson(str(e, SoulEvents.UnknownCommandEvent.message)), line);
        UnknownCommandEvent event = new UnknownCommandEvent(PaperCommands.Source.of(sender), line, message);
        return EventStates.Fire.of(e, event)
                .shares(Shared.message(
                        e,
                        SoulEvents.UnknownCommandEvent.message,
                        SoulEvents.UnknownCommandEvent.message_out,
                        event::message,
                        event::message,
                        message));
    }

    /** The native kind of {@code AsyncChatCommandDecorateEvent}: before events 1.55 it comes with the command line. */
    static int decorateKind() {
        return NativeProps.hasEvents55() ? SoulEvents.EVENT_COMMAND_MESSAGE : SoulEvents.EVENT_PLAYER_COMMAND;
    }

    /**
     * Paper's {@code AsyncChatCommandDecorateEvent}: the message of {@code say}, {@code me}, {@code msg} and
     * {@code teammsg}, also run by another command, with the player the command runs as (null for others).
     */
    static Events.State commandMessage(MemorySegment e) {
        if (!Events.listens(AsyncChatCommandDecorateEvent.class)) {
            return null;
        }
        UUID id = uuid(e, SoulEvents.CommandMessageEvent.player);
        Component message = fromJson(str(e, SoulEvents.CommandMessageEvent.message));
        var event = new AsyncChatCommandDecorateEvent(
                id.equals(WorldEvents.NIL) ? null : Layer.server.players.get(id), message);
        Component[] own = {message};
        return EventStates.Fire.of(e, event)
                .shares(Shared.message(
                        e,
                        SoulEvents.CommandMessageEvent.message,
                        SoulEvents.CommandMessageEvent.message_out,
                        () -> event.isCancelled() ? own[0] : event.result(),
                        now -> {
                            own[0] = now == null ? Component.empty() : now;
                            event.result(own[0]);
                        },
                        message));
    }

    /**
     * The message as Paper hands it to the event: Vanilla's error with its context line below (the
     * whole input marked, as no command matched its first word) when the server gives only the error.
     */
    static Component unknownMessage(Component error, String line) {
        if (!(error instanceof net.kyori.adventure.text.TranslatableComponent t)
                || !t.key().equals("command.unknown.command")
                || !t.children().isEmpty()) {
            return error;
        }
        var red = net.kyori.adventure.text.format.NamedTextColor.RED;
        Component context = Component.text()
                .color(net.kyori.adventure.text.format.NamedTextColor.GRAY)
                .clickEvent(net.kyori.adventure.text.event.ClickEvent.suggestCommand("/" + line))
                .append(Component.text(line, red, net.kyori.adventure.text.format.TextDecoration.UNDERLINED))
                .append(Component.translatable(
                        "command.context.here", red, net.kyori.adventure.text.format.TextDecoration.ITALIC))
                .build();
        return Component.text()
                .color(red)
                .append(error)
                .append(Component.text("\n"))
                .append(context)
                .build();
    }

    // ----- The login (from PLAYER_LOGIN)

    /** Bukkit's deprecated {@code PlayerPreLoginEvent} after {@code AsyncPlayerPreLoginEvent}. */
    static void preLogin(Events.State login, String name, InetAddress address, UUID id) {
        if (login.cancelled() || !Events.listens(PlayerPreLoginEvent.class)) {
            return;
        }
        @SuppressWarnings("deprecation")
        PlayerPreLoginEvent pre = new PlayerPreLoginEvent(name, address, id);
        Layer.server.pluginManager.fire(pre);
        if (pre.getResult() != PlayerPreLoginEvent.Result.ALLOWED) {
            refuse(login, pre.kickMessage());
        }
    }

    /**
     * Paper's {@code ProfileWhitelistVerifyEvent} of every login the bans let through: a plugin
     * may let in a player who is not on the whitelist, or keep out one who is.
     */
    static void whitelist(Events.State login, PlayerProfile profile) {
        if (!Events.listens(ProfileWhitelistVerifyEvent.class)) {
            return;
        }
        MemorySegment e = login.header;
        int reason = e.get(JAVA_INT, SoulEvents.LoginEvent.reason);
        boolean refused = login.cancelled() && reason == SoulEvents.LOGIN_REASON_NOT_WHITELISTED;
        if (login.cancelled() && !refused && reason != SoulEvents.LOGIN_REASON_FULL) {
            return;
        }
        Component message = refused
                ? fromJson(str(e, SoulEvents.LoginEvent.message))
                : Component.translatable("multiplayer.disconnect.not_whitelisted");
        boolean op = profile.getId() != null
                && Layer.server.getOfflinePlayer(profile.getId()).isOp();
        var event = new ProfileWhitelistVerifyEvent(profile, Layer.server.hasWhitelist(), !refused, op, message);
        Layer.server.pluginManager.fire(event);
        if (event.isWhitelisted() == refused) {
            if (event.isWhitelisted()) {
                login.cancel(false);
            } else {
                refuse(login, event.kickMessage() == null ? message : event.kickMessage());
            }
        }
    }

    /**
     * Paper's {@code PlayerServerFullCheckEvent} of every login the bans and the whitelist let
     * through: allowed unless the server is full, and a plugin may change that.
     */
    static void serverFull(Events.State login, PlayerProfile profile) {
        if (!Events.listens(PlayerServerFullCheckEvent.class)) {
            return;
        }
        MemorySegment e = login.header;
        boolean full =
                login.cancelled() && e.get(JAVA_INT, SoulEvents.LoginEvent.reason) == SoulEvents.LOGIN_REASON_FULL;
        if (login.cancelled() && !full) {
            return;
        }
        Component message = full
                ? fromJson(str(e, SoulEvents.LoginEvent.message))
                : Component.translatable("multiplayer.disconnect.server_full");
        var event = new PlayerServerFullCheckEvent(profile, message, full);
        Layer.server.pluginManager.fire(event);
        if (event.isAllowed()) {
            if (full) {
                login.cancel(false);
            }
        } else if (!full || event.kickMessage() != message) {
            refuse(login, event.kickMessage());
        }
    }

    /** Paper's {@code PlayerConnectionValidateLoginEvent} with the server's (and earlier listeners') verdict. */
    static void validate(
            Events.State login,
            PlayerProfile profile,
            InetSocketAddress address,
            java.util.function.BooleanSupplier open) {
        if (!Events.listens(PlayerConnectionValidateLoginEvent.class)) {
            return;
        }
        MemorySegment e = login.header;
        Component message = login.cancelled() ? fromJson(str(e, SoulEvents.LoginEvent.message)) : null;
        VLoginConnection connection = new VLoginConnection(profile, address, PreLogin.hostname(e), open);
        var event = new PlayerConnectionValidateLoginEvent(connection, message);
        Layer.server.pluginManager.fire(event);
        if (connection.kick() != null) {
            refuse(login, connection.kick());
        } else if (event.isAllowed()) {
            login.cancel(false);
        } else if (event.getKickMessage() != message) {
            refuse(login, event.getKickMessage());
        }
    }

    /** Paper's {@code PlayerConnectionValidateLoginEvent} (internal name). */
    static final String VALIDATE = "io/papermc/paper/event/connection/PlayerConnectionValidateLoginEvent";

    /**
     * A player sent back to configuration finished it (network thread, before the server handles
     * it): Paper's {@code PlayerConnectionValidateLoginEvent} with its configuration connection; a
     * refusal kicks it. A joining player's comes with its join checks ({@link #joinChecks}). With
     * the network tap its configuration fires it ({@code Configuration.finish}).
     */
    static byte[] configured(long connection, UUID uuid, String address, byte[] body) {
        if (uuid == null
                || (NmsMode.attached() && NmsBridge.tapping)
                || !Events.listens(PlayerConnectionValidateLoginEvent.class)) {
            return null;
        }
        Player online = Layer.server.getPlayer(uuid);
        if (online == null) {
            return null;
        }
        VConfigConnection view = new VConfigConnection(
                VProfile.create(uuid, online.getName()),
                NmsMode.listLogin(uuid, ServerPackets.address(address)).getAddress());
        var event = new PlayerConnectionValidateLoginEvent(view, null);
        Layer.server.pluginManager.fire(event);
        Component kick = view.kick != null
                ? view.kick
                : event.isAllowed()
                        ? null
                        : event.getKickMessage() == null
                                ? Component.translatable("multiplayer.disconnect.generic")
                                : event.getKickMessage();
        if (kick != null) {
            Layer.server.scheduler.onMain(() -> online.kick(kick));
        }
        return null;
    }

    /**
     * Paper's second check of a configured player right before it joins, while it is not online yet
     * (AuthMe's single-session check looks the name up among the online players):
     * {@code ProfileWhitelistVerifyEvent}, {@code PlayerServerFullCheckEvent} and
     * {@code PlayerConnectionValidateLoginEvent} again, with the server's verdict (it let the player
     * in). The kick message when a listener turns it away, else null.
     */
    static Component joinChecks(UUID id, String name) {
        boolean whitelist = Events.listens(ProfileWhitelistVerifyEvent.class);
        boolean full = Events.listens(PlayerServerFullCheckEvent.class);
        // with the network tap, the connection's configuration fired it already with its Mojang
        // listener (Configuration.finish), which PacketEvents reads the channel from
        boolean validate =
                (!NmsMode.attached() || !NmsBridge.tapping) && Events.listens(PlayerConnectionValidateLoginEvent.class);
        if (!whitelist && !full && !validate) {
            return null;
        }
        PlayerProfile profile = VProfile.create(id, name);
        if (whitelist) {
            Component message = Component.translatable("multiplayer.disconnect.not_whitelisted");
            var event = new ProfileWhitelistVerifyEvent(
                    profile,
                    Layer.server.hasWhitelist(),
                    true,
                    Layer.server.getOfflinePlayer(id).isOp(),
                    message);
            Layer.server.pluginManager.fire(event);
            if (!event.isWhitelisted()) {
                return event.kickMessage() == null ? message : event.kickMessage();
            }
        }
        if (full) {
            var event = new PlayerServerFullCheckEvent(
                    profile, Component.translatable("multiplayer.disconnect.server_full"), false);
            Layer.server.pluginManager.fire(event);
            if (!event.isAllowed()) {
                return event.kickMessage();
            }
        }
        if (validate) {
            // the address its login connection had: plugins tell the login's connections apart by it
            VConfigConnection connection = new VConfigConnection(profile, loginAddress(id));
            var event = new PlayerConnectionValidateLoginEvent(connection, null);
            Layer.server.pluginManager.fire(event);
            if (!event.isAllowed()) {
                return event.getKickMessage() == null
                        ? Component.translatable("multiplayer.disconnect.generic")
                        : event.getKickMessage();
            }
        }
        return null;
    }

    /** The address of a joining player's connection, as its login connection reported it. */
    private static InetSocketAddress loginAddress(UUID id) {
        Player joining = Layer.server.joining(id);
        InetSocketAddress address = joining == null ? null : joining.getAddress();
        // the object its listed connection has: plugins find that connection by it
        return NmsMode.listLogin(
                id, address != null ? address : new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    }

    /** Paper's {@code PlayerConnectionInitialConfigureEvent}: the admitted player's configuration starts. */
    static void initialConfigure(PlayerProfile profile, InetAddress address) {
        // with the network tap, the connection's configuration fires it with its Mojang listener
        if ((!NmsMode.attached() || !NmsBridge.tapping)
                && Events.listens(PlayerConnectionInitialConfigureEvent.class)) {
            Layer.server.pluginManager.fire(
                    new PlayerConnectionInitialConfigureEvent(new VConfigConnection(profile, address)));
        }
    }

    private static void refuse(Events.State login, Component message) {
        login.cancel(true);
        setText(
                login.header.get(ADDRESS, SoulEvents.LoginEvent.message_out),
                Texts.json(message == null ? Component.translatable("multiplayer.disconnect.generic") : message),
                SoulCore.TEXT_FORMAT_JSON);
    }

    // ----- Entity visibility

    /** Bukkit's {@code PlayerHideEntityEvent} and {@code PlayerShowEntityEvent} after a plugin changed what a player sees. */
    static void visibility(Player player, Entity entity, boolean hidden) {
        if (hidden && Events.listens(PlayerHideEntityEvent.class)) {
            Layer.server.pluginManager.fire(new PlayerHideEntityEvent(player, entity));
        } else if (!hidden && Events.listens(PlayerShowEntityEvent.class)) {
            Layer.server.pluginManager.fire(new PlayerShowEntityEvent(player, entity));
        }
    }
}
