// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Bukkit commands on Soulshale. Every label of the command map (aliases, {@code plugin:label}
 * forms and WorldEdit's {@code /set}) gets a native command tree (a literal with one greedy
 * argument; Paper's Brigadier commands their own tree, {@link CommandTrees}) for the console, command blocks and the client's command list and tab completion,
 * as Paper does; labels the server already has (Vanilla's commands) keep the native tree.
 * Labels that appear later (commands registered in {@code onEnable}) are added after each plugin
 * is enabled; the server then sends every player its tree again. A tree is shown to the players
 * who may use the command ({@link Command#testPermissionSilent}, through the permission provider)
 * while its plugin is enabled. Players' commands go through {@code PlayerCommandPreprocessEvent}
 * ({@link Events}), where a Bukkit command takes precedence over a Vanilla one with the same
 * label, as on Paper.
 */
final class Commands {
    private Commands() {}

    /** Number of the layer's own diagnostics command. */
    static final int DIAG = 65_535;
    /** Numbers above this one are {@link CommandTrees}' suggestion providers; labels have the numbers below. */
    static final int PROVIDERS = 32_768;
    /** Permission node prefix of the trees: the provider answers it for the label after it. */
    private static final String NODE = "openbukkit.command:";

    private static final List<String> LABELS = new ArrayList<>();
    private static final java.util.Set<String> KNOWN = new java.util.HashSet<>();
    private static MemorySegment execute;
    private static MemorySegment suggest;
    /** False once the server refused a late tree. */
    private static boolean late = true;

    /**
     * Registers native trees for the labels of the command map that have none yet: at load and
     * after a plugin was enabled. Returns whether trees were added.
     */
    static synchronized boolean register() {
        if (execute == null) {
            execute = Native.upcall(Commands.class, "execute", SoulCommands.Fn.CommandFn);
            suggest = Native.upcall(Commands.class, "suggest", SoulCommands.Fn.SuggestFn);
        }
        if (!late) {
            return false;
        }
        Map<String, Integer> trees = new java.util.LinkedHashMap<>();
        for (String label : Layer.server.commandMap.getKnownCommands().keySet()) {
            if (LABELS.size() < PROVIDERS - 1
                    && label.length() <= 64
                    && !label.isEmpty()
                    && label.chars().noneMatch(Character::isWhitespace)
                    && KNOWN.add(label)) {
                LABELS.add(label);
                trees.put(label, LABELS.size());
            }
        }
        if (KNOWN.add("vjvm")) {
            trees.put("vjvm", DIAG);
        }
        int added = 0;
        try (Arena arena = Arena.ofConfined()) {
            for (var tree : trees.entrySet()) {
                int number = tree.getValue();
                int level = number == DIAG ? 4 : 0;
                String permission = number == DIAG ? "" : NODE + tree.getKey();
                var brigadier = number == DIAG ? null : PaperCommands.brigadier(command(tree.getKey()));
                List<CommandTrees.Node> shape =
                        brigadier == null ? null : CommandTrees.of(tree.getKey(), brigadier, permission);
                if (shape == null) {
                    shape = List.of(
                            new CommandTrees.Node(
                                    -1, SoulCommands.NODE_LITERAL, tree.getKey(), 0, null, null, true, 0, permission),
                            new CommandTrees.Node(
                                    0,
                                    SoulCommands.NODE_ARGUMENT,
                                    "args",
                                    SoulCommands.ARG_GREEDY_STRING,
                                    null,
                                    null,
                                    true,
                                    number,
                                    ""));
                }
                long stride = SoulCommands.CommandNode.SIZE;
                MemorySegment nodes = arena.allocate(stride * shape.size(), 8);
                for (int i = 0; i < shape.size(); i++) {
                    node(arena, nodes.asSlice(stride * i), shape.get(i), number, level);
                }
                MemorySegment spec = arena.allocate(SoulCommands.CommandSpec.LAYOUT);
                spec.set(JAVA_INT, SoulCommands.CommandSpec.size, (int) SoulCommands.CommandSpec.SIZE);
                spec.set(ADDRESS, SoulCommands.CommandSpec.nodes + SoulCore.Items.ptr, nodes);
                spec.set(JAVA_LONG, SoulCommands.CommandSpec.nodes + SoulCore.Items.len, shape.size());
                spec.set(ADDRESS, SoulCommands.CommandSpec.execute, execute);
                spec.set(ADDRESS, SoulCommands.CommandSpec.suggest, suggest);
                spec.set(ADDRESS, SoulCommands.CommandSpec.user, MemorySegment.NULL);
                if (number != DIAG && SoulCommands.hostMinor() >= 16) {
                    spec.set(JAVA_INT, SoulCommands.CommandSpec.flags, SoulCommands.COMMAND_FLAG_PROGRAMS);
                }
                int status = SoulCommands.add(Native.plugin, spec);
                if (status == SoulCore.STATUS_WRONG_PHASE) {
                    late = false;
                    Native.log(
                            SoulCore.LOG_LEVEL_WARN,
                            "The server takes no commands after the start: "
                                    + "commands registered in onEnable work but are not in the players' command list");
                    break;
                } else if (status == SoulCore.STATUS_OK) {
                    added++;
                }
            }
        }
        return added > 0;
    }

    /** Sends every online player its command tree again (a plugin was enabled or disabled). */
    static void updateAll() {
        for (org.bukkit.entity.Player p : Layer.server.getOnlinePlayers()) {
            p.updateCommands();
        }
    }

    private static void node(Arena arena, MemorySegment n, CommandTrees.Node node, int executes, int level) {
        n.fill((byte) 0);
        n.set(JAVA_INT, SoulCommands.CommandNode.parent, node.parent());
        n.set(JAVA_INT, SoulCommands.CommandNode.kind, node.kind());
        byte[] bytes = node.name().getBytes(StandardCharsets.UTF_8);
        MemorySegment text = arena.allocateFrom(JAVA_BYTE, bytes);
        n.set(ADDRESS, SoulCommands.CommandNode.name + SoulCore.Str.ptr, text);
        n.set(JAVA_LONG, SoulCommands.CommandNode.name + SoulCore.Str.len, bytes.length);
        n.set(
                JAVA_INT,
                SoulCommands.CommandNode.arg_type,
                node.kind() == SoulCommands.NODE_ARGUMENT ? node.argType() : 0);
        if (node.min() != null) {
            n.set(JAVA_INT, SoulCommands.CommandNode.has_min, 1);
            n.set(JAVA_DOUBLE, SoulCommands.CommandNode.min, node.min());
        }
        if (node.max() != null) {
            n.set(JAVA_INT, SoulCommands.CommandNode.has_max, 1);
            n.set(JAVA_DOUBLE, SoulCommands.CommandNode.max, node.max());
        }
        n.set(JAVA_INT, SoulCommands.CommandNode.level, level);
        n.set(JAVA_INT, SoulCommands.CommandNode.executes, node.executes() ? executes : 0);
        n.set(JAVA_INT, SoulCommands.CommandNode.suggests, node.suggests());
        String permission = node.permission();
        if (!permission.isEmpty()) {
            byte[] perm = permission.getBytes(StandardCharsets.UTF_8);
            n.set(ADDRESS, SoulCommands.CommandNode.permission + SoulCore.Str.ptr, arena.allocateFrom(JAVA_BYTE, perm));
            n.set(JAVA_LONG, SoulCommands.CommandNode.permission + SoulCore.Str.len, perm.length);
        }
    }

    /**
     * The Bukkit sender of a native one; {@code null} for a player, entity, command block or
     * program the layer does not know (e.g. during a reload), or for a missing or too short record: such a
     * command is refused, it never runs as the console.
     */
    static CommandSender sender(MemorySegment pointer) {
        if (pointer.equals(MemorySegment.NULL)) {
            return null;
        }
        MemorySegment rec = pointer.reinterpret(SoulCommands.Sender.SIZE);
        long size = Integer.toUnsignedLong(rec.get(JAVA_INT, SoulCommands.Sender.size));
        // Before commands 1.9 the record ends before the answer.
        if (size < SoulCommands.Sender.answer) {
            return null;
        }
        int kind = rec.get(JAVA_INT, SoulCommands.Sender.kind);
        long answer = size < SoulCommands.Sender.SIZE ? 0 : rec.get(JAVA_LONG, SoulCommands.Sender.answer);
        if (kind == SoulCommands.SENDER_PROGRAM) {
            VSenders.Feedback feedback = FeedbackLines.of(answer);
            return feedback != null ? feedback : VProgram.of(answer);
        }
        CommandSender console = answer == 0 ? Layer.server.console : VRemoteConsole.of(null, answer);
        if (kind == SoulCommands.SENDER_CONSOLE) {
            return console;
        }
        if (kind == SoulCommands.SENDER_PLAYER) {
            VPlayer p =
                    Layer.server.players.get(Native.uuid(rec.asSlice(SoulCommands.Sender.entity, SoulCore.Uuid.SIZE)));
            if (p != null) {
                return p;
            }
        } else if (kind == SoulCommands.SENDER_ENTITY) {
            if (console instanceof VRemoteConsole) {
                return console; // as on Paper: the sender stays who sent the command
            }
            // `/execute as` a non-player entity: the original sender is not known here.
            org.bukkit.entity.Entity e =
                    Layer.server.getEntity(Native.uuid(rec.asSlice(SoulCommands.Sender.entity, SoulCore.Uuid.SIZE)));
            if (e != null) {
                return VSenders.proxied(console, e);
            }
        } else if (kind == SoulCommands.SENDER_COMMAND_BLOCK) {
            VWorld world =
                    Layer.server.world(rec.get(JAVA_INT, SoulCommands.Sender.world + SoulCore.WorldHandle.index));
            if (world != null) {
                return VSenders.block(world.getBlockAt(
                        (int) Math.floor(rec.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.x)),
                        (int) Math.floor(rec.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.y)),
                        (int) Math.floor(rec.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.z))));
            }
        }
        return null;
    }

    private static synchronized String label(int number) {
        return LABELS.get(number - 1);
    }

    /** The part of a whole line that is the command {@code label}: after {@code /execute ... run} it is not the start. */
    static String ownPart(String line, String label) {
        int at = 0;
        while (!startsWithWord(line, at, label)) {
            int run = line.indexOf(" run ", at);
            if (run < 0) {
                return line;
            }
            at = run + " run ".length();
        }
        return line.substring(at);
    }

    private static boolean startsWithWord(String line, int at, String word) {
        int end = at + word.length();
        return line.startsWith(word, at) && (end == line.length() || line.charAt(end) == ' ');
    }

    private static int execute(MemorySegment user, MemorySegment ctx, MemorySegment invocation, MemorySegment result) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            MemorySegment inv = invocation.reinterpret(SoulCommands.CommandInvocation.SIZE);
            int number = inv.get(JAVA_INT, SoulCommands.CommandInvocation.command);
            String line = Events.str(inv, SoulCommands.CommandInvocation.line).strip();
            CommandSender who = sender(inv.get(ADDRESS, SoulCommands.CommandInvocation.sender));
            boolean ok;
            if (who == null) {
                Native.log(SoulCore.LOG_LEVEL_WARN, "The command /" + line + " was refused: its sender is unknown");
                ok = false;
            } else if (number == DIAG) {
                String[] words = line.split(" +");
                ok = Diagnostics.run(who, java.util.Arrays.copyOfRange(words, 1, words.length));
            } else {
                // On the main thread, which may use every world, as Bukkit commands expect: the
                // server runs plugin commands (the console's too) without world access.
                String label = label(number);
                ok = Layer.server.commandMap.getCommand(label) != null;
                String own = ownPart(line, label);
                String blocked = VanillaDispatch.blockedLabel(label);
                if (blocked == null || blocked.equals(label)) {
                    onMain(who, () -> {
                        if (!(who instanceof VProgram program) || mayRun(program, label)) {
                            dispatch(who, own);
                        }
                    });
                } else {
                    // Another label of a blocked command: the server decides who may run it.
                    onMain(who, () -> VanillaDispatch.run(who, "/" + VanillaDispatch.relabel(own, blocked), false));
                }
            }
            result.reinterpret(4).set(JAVA_INT, 0, ok ? 1 : 0);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Command failed: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    /** Runs a command line of the console or a remote console on the main thread; a remote client's answer waits for it. */
    static void dispatchOnMain(CommandSender who, String line) {
        onMain(who, () -> dispatch(who, line));
    }

    private static void onMain(CommandSender who, Runnable run) {
        Runnable done = VRemoteConsole.hold(who);
        try {
            Layer.server.scheduler.onMain(() -> {
                try {
                    run.run();
                } finally {
                    done.run();
                }
            });
        } catch (RuntimeException | Error e) {
            done.run();
            throw e;
        }
    }

    /** Runs a command line of the command map; false when it has no such command. */
    static boolean dispatch(CommandSender who, String line) {
        try {
            return CommandOrder.run(() -> {
                if (who instanceof VProgram program) {
                    program.allow(line);
                }
                return Layer.server.commandMap.dispatch(who, line);
            });
        } catch (org.bukkit.command.CommandException e) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    e.getMessage() + ": " + Native.trace(e.getCause() != null ? e.getCause() : e));
            // Paper's answer to a command that threw (Brigadier's generic failure).
            var failed = net.kyori.adventure.text.Component.translatable(
                    "command.failed", net.kyori.adventure.text.format.NamedTextColor.RED);
            if (who instanceof VRemoteConsole remote) {
                remote.fail(failed);
            } else {
                who.sendMessage(failed);
            }
            return false;
        }
    }

    private static final org.apache.logging.log4j.Logger COMMAND_LOG =
            org.apache.logging.log4j.LogManager.getLogger("Minecraft");

    /** Through the logging back end, as on Paper: console filters (e.g. AuthMe's for passwords) apply. */
    static void logged(VPlayer player, String line) {
        COMMAND_LOG.info(player.getName() + " issued server command: " + line);
    }

    /** A player's Bukkit command: runs on the main thread at the start of the next tick. */
    static void runAsPlayer(VPlayer player, String line) {
        logged(player, "/" + line);
        Layer.server.scheduler.onMain(() -> {
            if (player.isOnline()) {
                dispatch(player, line);
            }
        });
    }

    private static final Map<Long, MethodHandle> ADDERS = new HashMap<>();

    private static final class Origin {
        final VPlayer player;
        final Location at;
        Set<UUID> hidden;

        Origin(VPlayer player, Location at) {
            this.player = player;
            this.at = at;
        }

        boolean visibleByDefault(VPlayer target) {
            target.requireSession();
            if (hidden == null) {
                List<UUID> ids = Native.uuids(out -> SoulPlayers.hidden_by_default(Native.plugin, out));
                if (ids == null) throw new IllegalStateException("Player visibility is unavailable");
                hidden = Set.copyOf(ids);
            }
            return !hidden.contains(target.getUniqueId());
        }
    }

    private static final ScopedValue<Origin> ORIGIN = ScopedValue.newInstance();

    /** Only the sender of this callback, including when a provider makes a nested query. */
    static Location origin(VPlayer player) {
        Origin origin = ORIGIN.isBound() ? ORIGIN.get() : null;
        return origin != null && origin.player == player ? origin.at : null;
    }

    /** One read for all players examined by a completer. Per-viewer overrides still apply in canSee. */
    static Boolean visibleByDefault(VPlayer target) {
        Origin origin = ORIGIN.isBound() ? ORIGIN.get() : null;
        return origin != null && SoulPlayers.hostMinor() >= 19 ? origin.visibleByDefault(target) : null;
    }

    private static ScopedValue.Carrier source(CommandSender who, Location at) {
        return ScopedValue.where(ORIGIN, who instanceof VPlayer p && at != null ? new Origin(p, at.clone()) : null);
    }

    private static int suggest(MemorySegment user, MemorySegment ctx, MemorySegment request, MemorySegment sink) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            long size = Integer.toUnsignedLong(
                    request.reinterpret(JAVA_INT.byteSize()).get(JAVA_INT, 0));
            if (size < SoulCommands.SuggestRequest.has_rotation) {
                return SoulCore.STATUS_INVALID_ARGUMENT;
            }
            MemorySegment req = request.reinterpret(Math.min(size, SoulCommands.SuggestRequest.SIZE));
            int number = req.get(JAVA_INT, SoulCommands.SuggestRequest.provider);
            String remaining = Events.str(req, SoulCommands.SuggestRequest.remaining);
            CommandSender who = sender(req.get(ADDRESS, SoulCommands.SuggestRequest.sender));
            if (who == null) {
                return SoulCore.STATUS_OK;
            }
            Location at = suggestionLocation(req);
            List<String> found;
            String prefix = "";
            if (number > PROVIDERS) {
                found = source(who, at).call(() -> CommandTrees.suggest(number, who, remaining, req, at));
            } else if (number >= 1 && number <= LABELS.size()) {
                found = complete(who, LABELS.get(number - 1) + " " + remaining, at);
                int lastSpace = remaining.lastIndexOf(' ');
                prefix = lastSpace < 0 ? "" : remaining.substring(0, lastSpace + 1);
                // As on Paper, the completions replace only the last word: from 1.7 the host
                // takes where they begin, older hosts get the earlier words in front.
                if (!prefix.isEmpty() && req.byteSize() >= SoulCommands.SuggestRequest.SIZE) {
                    MemorySegment start = req.get(ADDRESS, SoulCommands.SuggestRequest.start);
                    if (!start.equals(MemorySegment.NULL)) {
                        start.reinterpret(JAVA_INT.byteSize())
                                .set(JAVA_INT, 0, prefix.getBytes(StandardCharsets.UTF_8).length);
                        prefix = "";
                    }
                }
            } else {
                return SoulCore.STATUS_OK;
            }
            if (found == null || found.isEmpty()) {
                return SoulCore.STATUS_OK;
            }
            MemorySegment s = sink.reinterpret(SoulCore.ListSink.SIZE);
            long fn = s.get(ADDRESS, SoulCore.ListSink.push).address();
            MethodHandle add = ADDERS.computeIfAbsent(
                    fn, a -> Native.LINKER.downcallHandle(MemorySegment.ofAddress(a), SoulCore.ListSink.PUSH));
            MemorySegment state = s.get(ADDRESS, SoulCore.ListSink.state);
            try (Arena arena = Arena.ofConfined()) {
                for (String option : found) {
                    byte[] bytes = (prefix + option).getBytes(StandardCharsets.UTF_8);
                    MemorySegment str = arena.allocate(SoulCore.Str.LAYOUT);
                    str.set(ADDRESS, SoulCore.Str.ptr, arena.allocateFrom(JAVA_BYTE, bytes));
                    str.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
                    add.invokeExact(state, str);
                }
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Tab completion failed: " + Native.trace(t));
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    /** The command source in this request, after sender validation. Providers have no world access. */
    static Location suggestionLocation(MemorySegment req) {
        if (req.byteSize() < SoulCommands.SuggestRequest.pitch + JAVA_FLOAT.byteSize()
                || req.get(JAVA_INT, SoulCommands.SuggestRequest.has_rotation) == 0) {
            return null;
        }
        MemorySegment sender =
                req.get(ADDRESS, SoulCommands.SuggestRequest.sender).reinterpret(SoulCommands.Sender.SIZE);
        VWorld world = Events.world(sender, SoulCommands.Sender.world);
        if (world == null || world.handle != Native.handle(sender, SoulCommands.Sender.world)) {
            return null;
        }
        return new Location(
                world,
                sender.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.x),
                sender.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.y),
                sender.get(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.z),
                req.get(JAVA_FLOAT, SoulCommands.SuggestRequest.yaw),
                req.get(JAVA_FLOAT, SoulCommands.SuggestRequest.pitch));
    }

    /**
     * Tab completion as on Paper: {@code AsyncTabCompleteEvent} first (a handler that sets it
     * handled answers), else the command's completer and {@code TabCompleteEvent}.
     */
    static List<String> complete(CommandSender who, String line, Location at) {
        return source(who, at).call(() -> completeLine(who, line, at));
    }

    private static List<String> completeLine(CommandSender who, String line, Location at) {
        var async = new com.destroystokyo.paper.event.server.AsyncTabCompleteEvent(who, "/" + line, true, null);
        Layer.server.pluginManager.fire(async);
        if (async.isCancelled()) {
            return List.of();
        }
        if (async.isHandled()) {
            return async.getCompletions();
        }
        List<String> found = Layer.server.commandMap.tabComplete(who, line, at == null ? null : at.clone());
        var event = new org.bukkit.event.server.TabCompleteEvent(
                who, "/" + line, found == null ? new ArrayList<>() : new ArrayList<>(found), true, at);
        Layer.server.pluginManager.fire(event);
        return event.isCancelled() ? List.of() : event.getCompletions();
    }

    /** The native permission provider: Bukkit's permissibles (with permission plugins) decide set nodes. */
    static void providePermissions() {
        int status;
        if (SoulSlots.hostMinor() >= 6) {
            var fn = Native.upcall(Commands.class, "permissionWithLocation", SoulSlots.Fn.PermissionWithLocationFn);
            status = SoulSlots.permissions_with_location(Native.plugin, fn, MemorySegment.NULL);
        } else {
            var fn = Native.upcall(Commands.class, "permission", SoulSlots.Fn.PermissionFn);
            status = SoulSlots.permissions(Native.plugin, fn, MemorySegment.NULL);
        }
        if (status != SoulCore.STATUS_OK) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Another plugin provides permissions (" + status
                            + "): server commands do not see Bukkit permissions");
        }
        if (serverAnnouncesOperators()) {
            Api.subscribe(
                    SoulEvents.EVENT_PERMISSIONS_CHANGED,
                    SoulCore.PRIORITY_LOWEST,
                    0,
                    Native.upcall(Commands.class, "operatorChanged", SoulEvents.Fn.EventFn),
                    MemorySegment.NULL);
        }
    }

    /** Whether the server fires PERMISSIONS_CHANGED for changed operators itself (events 1.72). */
    static boolean serverAnnouncesOperators() {
        return SoulEvents.hostMinor() >= 72;
    }

    /**
     * PERMISSIONS_CHANGED, before the server's own plugins handle it: what they ask then is
     * already answered with the player's new operator state.
     */
    @SuppressWarnings("unused")
    private static int operatorChanged(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            MemorySegment event = header.reinterpret(SoulEvents.PermissionsEvent.SIZE);
            if (Layer.server.getPlayer(Events.uuid(event, SoulEvents.PermissionsEvent.player)) instanceof VPlayer p) {
                p.checkOp();
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A changed operator's permissions failed", t);
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    /**
     * Tells the server's own plugins that any permission of the player may have changed
     * (PERMISSIONS_CHANGED), once per tick however often it is called. The command tree goes out
     * only when a plugin calls {@code Player.updateCommands}, as on Paper. Servers before commands
     * 1.12 have no such call; without the provider's place (another plugin has it) the server
     * refuses it, as Bukkit's permissions do not count there.
     */
    static void permissionsChanged(UUID player) {
        if (SoulCommands.hostMinor() >= 12) {
            SoulCommands.permissions_changed(Native.plugin, Native.scratch().uuid(player), 0);
        }
    }

    private static int permission(MemorySegment user, MemorySegment uuid, MemorySegment node, MemorySegment out) {
        return permissionWithLocation(user, uuid, node, MemorySegment.NULL, out);
    }

    private static int permissionWithLocation(
            MemorySegment user, MemorySegment uuid, MemorySegment node, MemorySegment location, MemorySegment out) {
        int answer = SoulCommands.PERMISSION_UNDEFINED;
        try {
            VPlayer p = Layer.server.players.get(Native.uuid(uuid));
            if (p != null) {
                Location at = null;
                if (!location.equals(MemorySegment.NULL)) {
                    var loc = location.reinterpret(SoulCore.Location.SIZE);
                    VWorld world = Events.world(loc, SoulCore.Location.world);
                    if (world == null || world.handle != Native.handle(loc, SoulCore.Location.world)) {
                        throw new IllegalStateException("Command sender's world is unavailable");
                    }
                    at = Events.location(loc, 0);
                }
                answer = permissionFor(p, Native.string(node).toLowerCase(Locale.ROOT), at);
            }
        } catch (Throwable t) {
            // The host denies; `permission_state` reports the failure.
            Native.log(SoulCore.LOG_LEVEL_WARN, "Permission check failed: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        }
        out.reinterpret(4).set(JAVA_INT, 0, answer);
        return SoulCore.STATUS_OK;
    }

    static int permissionFor(VPlayer p, String name, Location at) {
        return source(p, at).call(() -> {
            Boolean required = name.startsWith(CommandTrees.REQUIREMENT) ? CommandTrees.requirement(p, name) : null;
            if (required != null) {
                return required ? SoulCommands.PERMISSION_ALLOW : SoulCommands.PERMISSION_DENY;
            }
            if (name.startsWith(NODE)) {
                return mayUse(p, name.substring(NODE.length()))
                        ? SoulCommands.PERMISSION_ALLOW
                        : SoulCommands.PERMISSION_DENY;
            }
            boolean set = PermissionOrigin.isSet(p.permissible(), name);
            if (set || Layer.server.pluginManager.getPermission(name) != null || p.isPermissionSet(name)) {
                // A registered permission's default counts too.
                return PermissionOrigin.answer(p.hasPermission(name), set, SoulCommands.hostMinor());
            }
            return SoulCommands.PERMISSION_UNDEFINED;
        });
    }

    /** Paper's {@code canUse} of a Bukkit command tree: known, its plugin enabled, permitted. */
    private static boolean mayUse(VPlayer p, String label) {
        Command c = Layer.server.commandMap.getCommand(label);
        if (c == null
                || c instanceof org.bukkit.command.PluginIdentifiableCommand pc
                        && !pc.getPlugin().isEnabled()) {
            return false;
        }
        return c.testPermissionSilent(p);
    }

    /**
     * Whether a program may run a command now. The server hides a tree from players who may not use
     * it, but not from programs, so this checks what {@link #mayUse} does; without the command's
     * permission the program gets Bukkit's message. A closed program has no node any more.
     */
    static boolean mayRun(VProgram program, String label) {
        Command c = command(label);
        return c != null
                && !(c instanceof org.bukkit.command.PluginIdentifiableCommand pc
                        && !pc.getPlugin().isEnabled())
                && VProgram.asks(program.id(), "soulshale.program." + label)
                && c.testPermission(program);
    }

    /** The command a label names, if Bukkit has one. */
    static Command command(String label) {
        return Layer.server.commandMap.getCommand(label.toLowerCase(Locale.ROOT));
    }
}
