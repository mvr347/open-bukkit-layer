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

/** Runs once on the sender's world owner, preserving the sender's permissions. */
final class VanillaDispatch {
    private VanillaDispatch() {}

    private static final Logger LOG = Logger.getLogger("Open Bukkit Layer");

    static boolean execute(String line) {
        return run(Layer.server.getConsoleSender(), line, true);
    }

    static void apply(String line, String what) {
        apply(0, line, what);
    }

    static void apply(int world, String line, String what) {
        if (!dispatch(world, SoulCommands.sender.CONSOLE, null, 0, 0, 0, line, true)) {
            throw new IllegalStateException(what + " could not be applied");
        }
    }

    static boolean run(CommandSender sender, String line, boolean requireSuccess) {
        String command = line.startsWith("/") ? line.substring(1) : line;
        int world = 0;
        int kind = SoulCommands.sender.CONSOLE;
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
            kind = e instanceof Player ? SoulCommands.sender.PLAYER : SoulCommands.sender.ENTITY;
            entity = e.getUniqueId();
            Location at = e.getLocation();
            x = at.getX();
            y = at.getY();
            z = at.getZ();
        } else if (sender instanceof BlockCommandSender b && b.getBlock().getWorld() instanceof VWorld w) {
            Block block = b.getBlock();
            world = w.id;
            kind = SoulCommands.sender.COMMAND_BLOCK;
            x = block.getX() + 0.5;
            y = block.getY() + 0.5;
            z = block.getZ() + 0.5;
        } else if (!(sender instanceof org.bukkit.command.ConsoleCommandSender)) {
            return false;
        }
        return dispatch(world, kind, entity, x, y, z, command, requireSuccess);
    }

    private static boolean dispatch(
            int world, int kind, UUID entity, double x, double y, double z, String line, boolean requireSuccess) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(
                    world, () -> runHere(world, kind, entity, x, y, z, line, requireSuccess));
        }
        return Ctx.current().address() != 0 && runHere(world, kind, entity, x, y, z, line, requireSuccess);
    }

    /** A line that cannot run as its sender does not run (never as the console instead). */
    private static boolean refuse(CommandSender sender, String line) {
        LOG.warning("Open Bukkit Layer: the command /" + line + " of " + sender.getName()
                + " did not run: the sender is not in a loaded world");
        return false;
    }

    /** Command callbacks reuse the thread's scratch, so arguments live in their own arena. */
    private static boolean runHere(
            int world, int kind, UUID entity, double x, double y, double z, String line, boolean requireSuccess) {
        try (Arena arena = Arena.ofConfined()) {
            long handleBits = Api.handle(world);
            MemorySegment handle = arena.allocate(SoulCore.WorldHandle.SIZE, 8);
            MemorySegment.copy(Native.scratch().world(handleBits), 0, handle, 0, SoulCore.WorldHandle.SIZE);
            MemorySegment sender = arena.allocate(SoulCommands.Sender.SIZE, 8);
            if (Commands.LEGACY_COMMANDS) {
                sender.set(JAVA_INT, 0L, kind);
            } else {
                sender.set(JAVA_INT, SoulCommands.Sender.size, (int) SoulCommands.Sender.SIZE);
                sender.set(JAVA_INT, SoulCommands.Sender.kind, kind);
            }
            if (entity != null) {
                sender.set(JAVA_LONG, SoulCommands.Sender.entity + SoulCore.Uuid.hi, entity.getMostSignificantBits());
                sender.set(JAVA_LONG, SoulCommands.Sender.entity + SoulCore.Uuid.lo, entity.getLeastSignificantBits());
            }
            MemorySegment.copy(handle, 0, sender, SoulCommands.Sender.world, SoulCore.WorldHandle.SIZE);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.x, x);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.y, y);
            sender.set(JAVA_DOUBLE, SoulCommands.Sender.pos + SoulCore.Vec3.z, z);
            byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
            MemorySegment data = arena.allocate(Math.max(bytes.length, 1));
            MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
            MemorySegment str = arena.allocate(SoulCore.Str.SIZE, 8);
            str.set(ADDRESS, SoulCore.Str.ptr, data);
            str.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            MemorySegment out = arena.allocate(SoulCommands.CommandResult.SIZE, 8);
            int status = SoulCommands.run(Ctx.current(), handle, sender, str, out);
            if (status != SoulCore.status.OK) {
                LOG.warning("Command failed with status " + status + ": " + Native.lastError());
                return false;
            }
            return requireSuccess
                    ? out.get(JAVA_INT, SoulCommands.CommandResult.successes) > 0
                    : out.get(JAVA_INT, SoulCommands.CommandResult.known) != 0;
        }
    }
}
