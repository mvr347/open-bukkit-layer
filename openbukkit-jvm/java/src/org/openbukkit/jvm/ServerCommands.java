// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCommands.ServerCommand;
import org.openbukkit.abi.SoulCore;

/**
 * The command lines the layer runs itself. A plugin may have the name of a server command
 * ({@code tick}, {@code stop}); the server's is {@code minecraft:<name>} then. That name is not
 * always there: without Bukkit's commands the server has it only while a plugin has the bare one.
 */
public final class ServerCommands {
    private ServerCommands() {}

    /** {@code line} (without a slash) with the name its server command has now as the first word. */
    public static String line(String line) {
        int end = line.indexOf(' ');
        String bare = end < 0 ? line : line.substring(0, end);
        String full = "minecraft:" + bare;
        boolean[] servers = new boolean[2];
        try {
            Native.forEach(sink -> SoulCommands.server_commands(Native.plugin, sink), rec -> {
                // Most names differ in length already: only the others are read.
                long length = rec.get(JAVA_LONG, ServerCommand.name + SoulCore.Str.len);
                if (length != bare.length() && length != full.length() || owned(rec)) {
                    return;
                }
                String name = Native.string(rec.asSlice(ServerCommand.name, SoulCore.Str.SIZE));
                servers[0] |= name.equals(bare);
                servers[1] |= name.equals(full);
            });
        } catch (UnsupportedOperationException e) {
            return line; // a server that lists no commands gives no plugin their names
        }
        return servers[0] && !servers[1] ? line : "minecraft:" + line;
    }

    /** Whether a plugin has the command; before commands 1.11 the server does not tell. */
    private static boolean owned(MemorySegment rec) {
        return rec.get(JAVA_INT, ServerCommand.size) >= ServerCommand.owner + SoulCore.Str.SIZE
                && rec.get(JAVA_LONG, ServerCommand.owner + SoulCore.Str.len) != 0;
    }
}
