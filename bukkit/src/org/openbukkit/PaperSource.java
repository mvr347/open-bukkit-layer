// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.kyori.adventure.text.ComponentLike;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * The source of a Paper Brigadier command in NMS mode: Mojang's {@code CommandSourceStack} that
 * is also Paper's ({@code PaperCommandSourceStack}), as on Paper, where Mojang's class implements
 * Paper's interface. Command
 * libraries such as Lamp or Commodore take the source a node's requirement gets for Mojang's
 * and call CraftBukkit's {@code getBukkitSender()} on it.
 */
final class PaperSource extends CommandSourceStack
        implements io.papermc.paper.command.brigadier.PaperCommandSourceStack {
    private final CommandSender sender;
    private final Location location;
    private final Entity executor;

    private PaperSource(CommandSourceStack base, CommandSender sender, Location location, Entity executor) {
        super(
                source(base),
                base.getPosition(),
                base.getRotation(),
                base.getLevel(),
                base.permissions(),
                base.getServer(),
                base.getEntity());
        this.sender = sender;
        this.location = location;
        this.executor = executor;
    }

    private static final java.lang.reflect.Field SOURCE;

    static {
        try {
            SOURCE = CommandSourceStack.class.getDeclaredField("source");
            SOURCE.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static net.minecraft.commands.CommandSource source(CommandSourceStack base) {
        try {
            return (net.minecraft.commands.CommandSource) SOURCE.get(base);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The source of {@code sender} at {@code location}, executed by {@code executor}, on Mojang's {@code base}. */
    static PaperSource of(Object base, CommandSender sender, Location location, Entity executor) {
        return new PaperSource((CommandSourceStack) base, sender, location, executor);
    }

    /**
     * The Mojang side of a sender that is no console: every source made from it keeps that sender.
     */
    private record Output(CommandSender sender, boolean shouldInformAdmins)
            implements net.minecraft.commands.CommandSource {
        @Override
        public void sendSystemMessage(net.minecraft.network.chat.Component message) {
            sender.sendMessage(io.papermc.paper.adventure.PaperAdventure.asAdventure(message));
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }
    }

    /** The source of a sender without a body: the console's {@code base} or, for one that is not the console, its own. */
    static CommandSourceStack of(CommandSender sender, CommandSourceStack base) {
        return switch (sender) {
            case VSenders.Feedback feedback -> of(feedback, base);
            case VProgram program -> of(program, base);
            case null, default -> base;
        };
    }

    /**
     * The source of a program, on the console's {@code base} but with its own output and rights: the
     * lowest operator level when the program is an operator and else none, as the server tells no
     * plugin a program's level.
     */
    private static CommandSourceStack of(VProgram program, CommandSourceStack base) {
        var rights = program.isOp()
                ? net.minecraft.server.permissions.LevelBasedPermissionSet.MODERATOR
                : net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS;
        return of(program, true, base, rights);
    }

    /** The source of a sender of {@code Bukkit.createCommandSender}, with the console's rights as on Paper. */
    private static CommandSourceStack of(VSenders.Feedback sender, CommandSourceStack base) {
        return of(sender, false, base, net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER);
    }

    private static CommandSourceStack of(
            CommandSender sender,
            boolean informAdmins,
            CommandSourceStack base,
            net.minecraft.server.permissions.PermissionSet rights) {
        return new CommandSourceStack(
                new Output(sender, informAdmins),
                base.getPosition(),
                base.getRotation(),
                base.getLevel(),
                rights,
                net.minecraft.network.chat.Component.literal(sender.getName()),
                base.getServer());
    }

    /** The Bukkit sender a source was made for; null for the console's and an entity's own. */
    static CommandSender sender(CommandSourceStack stack) {
        if (stack instanceof PaperSource source) {
            return source.sender;
        }
        return source(stack) instanceof Output output ? output.sender() : null;
    }

    @Override
    public CommandSourceStack getHandle() {
        return this;
    }

    @Override
    public Location getLocation() {
        return location == null ? null : location.clone();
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
        throw ERROR_NOT_PLAYER.create();
    }

    @Override
    public Entity getEntityOrThrow() throws CommandSyntaxException {
        if (executor != null) {
            return executor;
        }
        throw ERROR_NOT_ENTITY.create();
    }

    @Override
    public io.papermc.paper.command.brigadier.CommandSourceStack withLocation(Location at) {
        return new PaperSource(this, sender, at, executor);
    }

    @Override
    public io.papermc.paper.command.brigadier.CommandSourceStack withExecutor(Entity entity) {
        return new PaperSource(this, sender, location, entity);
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
        sender.sendMessage(net.kyori.adventure.text.Component.empty()
                .color(net.kyori.adventure.text.format.NamedTextColor.RED)
                .append(message));
    }
}
