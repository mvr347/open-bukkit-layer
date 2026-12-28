// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.command;

import java.util.Map;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.openbukkit.VProgram;

/**
 * Compatibility name of the server's command map, as on Paper: plugins that register commands
 * at run time reach {@code knownCommands} by reflection through its superclass
 * ({@code getClass().getSuperclass().getDeclaredField("knownCommands")}).
 */
public class CraftCommandMap extends SimpleCommandMap {
    public CraftCommandMap(Server server, Map<String, Command> knownCommands) {
        super(server, knownCommands);
    }

    public CraftCommandMap(Server server) {
        this(server, new java.util.HashMap<>());
    }

    /** As Bukkit's, but a program's line that a plugin brings here itself goes through the server. */
    @Override
    public boolean dispatch(CommandSender sender, String line) {
        return VProgram.unchecked(sender, line)
                ? sender.getServer().dispatchCommand(sender, line)
                : super.dispatch(sender, line);
    }
}
