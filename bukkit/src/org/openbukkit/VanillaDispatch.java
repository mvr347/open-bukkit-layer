// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.jvm.ServerCommands;

/** Runs once on the sender's world owner, preserving the sender's permissions. */
final class VanillaDispatch {
    private VanillaDispatch() {}

    private static final Logger LOG = Logger.getLogger("Open Bukkit Layer");

    /** Runs a line of the layer itself as the console, always the server's own command ({@link ServerCommands}). */
    static boolean execute(String line) {
        return run(Layer.server.getConsoleSender(), ServerCommands.line(line), true);
    }

    static void apply(String line, String what) {
        apply(0, line, what);
    }

    /** {@link #execute} on a world; fails when the command does. */
    static void apply(int world, String line, String what) {
        String own = ServerCommands.line(line);
        if (!dispatch(world, SoulCommands.SENDER_CONSOLE, null, 0, 0, 0, 0, own, true)) {
            throw new IllegalStateException(what + " could not be applied");
        }
    }

    /** The names of the server's commands when a plugin last asked for one that was not among them. */
    private static volatile java.util.Set<String> names = java.util.Set.of();

    /** Those of them the server lets nobody run ({@code commands.blocked}), with their namespaces. */
    private static volatile java.util.Set<String> blocked = java.util.Set.of();

    /** The permission level of a blocked command; only the control socket's {@code admin} source has it. */
    private static final int BLOCKED_LEVEL = 5;

    /** Whether the server has a command of this name; true from a server that does not list them. */
    static boolean knows(String label) {
        String name = (label.startsWith("/") ? label.substring(1) : label).replaceFirst("^minecraft:", "");
        if (names.contains(name)) {
            return true;
        }
        var now = new java.util.HashSet<String>();
        var refused = new java.util.HashSet<String>();
        try {
            Native.forEach(sink -> SoulCommands.server_commands(Native.plugin, sink), rec -> {
                String full = Native.string(rec.asSlice(SoulCommands.ServerCommand.name, SoulCore.Str.SIZE));
                now.add(full.replaceFirst("^minecraft:", ""));
                if (rec.get(JAVA_INT, SoulCommands.ServerCommand.level) >= BLOCKED_LEVEL) {
                    refused.add(full);
                }
            });
        } catch (UnsupportedOperationException e) {
            return true;
        }
        blocked = refused;
        names = now;
        return now.contains(name);
    }

    /**
     * The label under which the server blocks the Bukkit command {@code label} names ({@code commands.blocked}: an
     * entry covers every label of its command), or null. A line of such a command goes to the server with that label
     * ({@link #relabel}), which refuses it or lets the control socket's {@code admin} source run it.
     */
    static String blockedLabel(String label) {
        String typed = label.toLowerCase(java.util.Locale.ROOT);
        var command = Layer.server.commandMap.getCommand(typed);
        if (command == null) {
            return null;
        }
        knows(typed);
        var refused = blocked;
        if (refused.contains(typed)) {
            return typed;
        }
        for (String name : refused) {
            if (Layer.server.commandMap.getCommand(name) == command) {
                return name;
            }
        }
        return null;
    }

    /** {@code line} (without its slash) with {@code label} instead of its first word. */
    static String relabel(String line, String label) {
        int end = line.indexOf(' ');
        return end < 0 ? label : label + line.substring(end);
    }

    static boolean run(CommandSender sender, String line, boolean requireSuccess) {
        String command = line.startsWith("/") ? line.substring(1) : line;
        int world = 0;
        int kind = SoulCommands.SENDER_CONSOLE;
        if (sender instanceof Entity e && !(e.getWorld() instanceof VWorld)
                || sender instanceof BlockCommandSender b && !(b.getBlock().getWorld() instanceof VWorld)) {
            return refuse(sender, command);
        }
        UUID entity = null;
        double x = 0;
        double y = 0;
        double z = 0;
        if (sender instanceof Entity e && e.getWorld() instanceof VWorld w) {
            world = w.id;
            kind = e instanceof Player ? SoulCommands.SENDER_PLAYER : SoulCommands.SENDER_ENTITY;
            entity = e.getUniqueId();
            Location at = e.getLocation();
            x = at.getX();
            y = at.getY();
            z = at.getZ();
        } else if (sender instanceof BlockCommandSender b && b.getBlock().getWorld() instanceof VWorld w) {
            Block block = b.getBlock();
            world = w.id;
            kind = SoulCommands.SENDER_COMMAND_BLOCK;
            x = block.getX() + 0.5;
            y = block.getY() + 0.5;
            z = block.getZ() + 0.5;
        } else if (sender instanceof VProgram p) {
            // With its own rights, as part of its line that runs; the server refuses it after that.
            p.answered();
            // The server takes one slash off (WorldEdit's commands begin with one).
            String own = command.startsWith("/") ? "/" + command : command;
            return dispatch(0, SoulCommands.SENDER_PROGRAM, null, 0, 0, 0, p.id(), own, requireSuccess);
        } else if (sender instanceof VSenders.Feedback f) {
            String own = command.startsWith("/") ? "/" + command : command;
            return Ctx.mine()
                    && FeedbackLines.run(
                            f, id -> dispatch(0, SoulCommands.SENDER_PROGRAM, null, 0, 0, 0, id, own, requireSuccess));
        } else if (!(sender instanceof org.bukkit.command.ConsoleCommandSender || sender instanceof VRemoteConsole)) {
            return false;
        }
        return dispatch(world, kind, entity, x, y, z, VRemoteConsole.answerOf(sender), command, requireSuccess);
    }

    private static boolean dispatch(
            int world,
            int kind,
            UUID entity,
            double x,
            double y,
            double z,
            long answer,
            String line,
            boolean requireSuccess) {
        return Ctx.mine() && runHere(world, kind, entity, x, y, z, answer, line, requireSuccess);
    }

    /** A line that cannot run as its sender does not run (never as the console instead). */
    private static boolean refuse(CommandSender sender, String line) {
        LOG.warning("Open Bukkit Layer: the command /" + line + " of " + sender.getName()
                + " did not run: the sender is not in a loaded world");
        return false;
    }

    /** Command callbacks reuse the thread's scratch, so arguments live in their own arena. */
    private static boolean runHere(
            int world,
            int kind,
            UUID entity,
            double x,
            double y,
            double z,
            long answer,
            String line,
            boolean requireSuccess) {
        try (Arena arena = Arena.ofConfined()) {
            long handleBits = Api.handle(world);
            MemorySegment handle = arena.allocate(SoulCore.WorldHandle.SIZE, 8);
            MemorySegment.copy(Native.scratch().world(handleBits), 0, handle, 0, SoulCore.WorldHandle.SIZE);
            MemorySegment sender = arena.allocate(SoulCommands.Sender.SIZE, 8);
            sender.set(JAVA_INT, SoulCommands.Sender.size, (int) SoulCommands.Sender.SIZE);
            sender.set(JAVA_INT, SoulCommands.Sender.kind, kind);
            if (entity != null) {
                sender.set(JAVA_LONG, SoulCommands.Sender.entity + SoulCore.Uuid.hi, entity.getMostSignificantBits());
                sender.set(JAVA_LONG, SoulCommands.Sender.entity + SoulCore.Uuid.lo, entity.getLeastSignificantBits());
            }
            MemorySegment.copy(handle, 0, sender, SoulCommands.Sender.world, SoulCore.WorldHandle.SIZE);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.x, x);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.y, y);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.z, z);
            sender.set(JAVA_LONG, SoulCommands.Sender.answer, answer);
            byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
            MemorySegment data = arena.allocate(Math.max(bytes.length, 1));
            MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
            MemorySegment str = arena.allocate(SoulCore.Str.SIZE, 8);
            str.set(ADDRESS, SoulCore.Str.ptr, data);
            str.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            MemorySegment out = arena.allocate(SoulCommands.CommandResult.SIZE, 8);
            int status = SoulCommands.run(Ctx.current(), handle, sender, str, out);
            if (status != SoulCore.STATUS_OK) {
                LOG.warning("Command failed with status " + status + ": " + Native.lastError());
                return false;
            }
            return requireSuccess
                    ? out.get(JAVA_INT, SoulCommands.CommandResult.successes) > 0
                    : out.get(JAVA_INT, SoulCommands.CommandResult.known) != 0;
        }
    }
}
