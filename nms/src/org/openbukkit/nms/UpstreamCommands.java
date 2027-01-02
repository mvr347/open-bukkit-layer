// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

/**
 * The root of Paper's {@code Commands.upstreamDispatcher}, the one tree of Vanilla's commands where
 * plugins register their own (CustomCrafting): a command added to it also becomes one of the
 * server's ({@link NmsHost#registerCommand}).
 */
public final class UpstreamCommands extends RootCommandNode<CommandSourceStack> {
    /** Whether Vanilla's commands are in it; the server has those itself. */
    private boolean filled;

    private UpstreamCommands() {}

    /** Mojang's commands with Paper's {@code upstreamDispatcher}. */
    static Commands create(CommandBuildContext context) {
        UpstreamCommands root = new UpstreamCommands();
        Commands commands = new Commands(vanilla -> {
            Commands.registerVanillaCommands(vanilla, Commands.CommandSelection.DEDICATED, context);
            vanilla.getRoot().getChildren().forEach(root::addChild);
        });
        root.filled = true;
        Fields.set(commands, Commands.class, "upstreamDispatcher", new CommandDispatcher<>(root));
        return commands;
    }

    @Override
    public void addChild(CommandNode<CommandSourceStack> node) {
        super.addChild(node);
        if (filled && node instanceof LiteralCommandNode<CommandSourceStack> command) {
            Nms.host().registerCommand(command);
        }
    }
}
