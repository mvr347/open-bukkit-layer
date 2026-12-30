// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;

/**
 * Command senders other than players and the console: command blocks (an operator's permissions,
 * shared by all of them) and Paper's feedback-forwarding sender of {@code Server.createCommandSender}
 * (the console's permissions).
 */
final class VSenders {
    private VSenders() {}

    /** The sender of a command block at a block. */
    static BlockCommandSender block(Block block) {
        CommandBlock s = Impl.create(CommandBlock.class);
        s.block = block;
        return s;
    }

    /** Paper's feedback-forwarding sender: the console's permissions, messages to {@code feedback}. */
    static CommandSender feedback(Consumer<? super Component> feedback) {
        Feedback s = Impl.create(Feedback.class);
        s.feedback = feedback;
        return s;
    }

    /**
     * A command run as another entity ({@code /execute as}), as Paper's proxied sender: messages
     * and permissions are the caller's, the name is the callee's.
     */
    static org.bukkit.command.ProxiedCommandSender proxied(CommandSender caller, CommandSender callee) {
        Proxied s = Impl.create(Proxied.class);
        s.caller = caller;
        s.callee = callee;
        return s;
    }

    /**
     * Server-side senders with an operator's permissions (but {@link VProgram}) as Bukkit's {@code PermissibleBase} gives
     * them (permissions whose default is false or not-op are not granted, attachments count).
     */
    abstract static class Trusted implements CommandSender {
        /** The permissions this sender answers with. */
        abstract org.bukkit.permissions.PermissibleBase perm();

        @Override
        public boolean hasPermission(String node) {
            return perm().hasPermission(node);
        }

        @Override
        public boolean hasPermission(Permission perm) {
            return perm().hasPermission(perm);
        }

        @Override
        public boolean isPermissionSet(String name) {
            return perm().isPermissionSet(name);
        }

        @Override
        public boolean isPermissionSet(Permission perm) {
            return perm().isPermissionSet(perm);
        }

        @Override
        public org.bukkit.permissions.PermissionAttachment addAttachment(
                org.bukkit.plugin.Plugin plugin, String name, boolean value) {
            return perm().addAttachment(plugin, name, value);
        }

        @Override
        public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin plugin) {
            return perm().addAttachment(plugin);
        }

        @Override
        public org.bukkit.permissions.PermissionAttachment addAttachment(
                org.bukkit.plugin.Plugin plugin, String name, boolean value, int ticks) {
            return perm().addAttachment(plugin, name, value, ticks);
        }

        @Override
        public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin plugin, int ticks) {
            return perm().addAttachment(plugin, ticks);
        }

        @Override
        public void removeAttachment(org.bukkit.permissions.PermissionAttachment attachment) {
            perm().removeAttachment(attachment);
        }

        @Override
        public void recalculatePermissions() {
            perm().recalculatePermissions();
        }

        @Override
        public java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() {
            return perm().getEffectivePermissions();
        }

        @Override
        public boolean isOp() {
            return true;
        }

        @Override
        public void setOp(boolean value) {
            throw new UnsupportedOperationException(
                    "Cannot change operator status of " + getClass().getName());
        }

        @Override
        public void sendMessage(String message) {
            sendMessage(LegacyComponentSerializer.legacySection().deserialize(message));
        }

        @Override
        public void sendMessage(String... messages) {
            for (String m : messages) {
                sendMessage(m);
            }
        }

        @Override
        public void sendMessage(java.util.UUID sender, String message) {
            sendMessage(message);
        }

        @Override
        public void sendMessage(java.util.UUID sender, String... messages) {
            sendMessage(messages);
        }

        @Override
        public org.bukkit.Server getServer() {
            return Layer.server;
        }

        private final CommandSender.Spigot spigot = new CommandSender.Spigot() {
            @Override
            public void sendMessage(net.md_5.bungee.api.chat.BaseComponent component) {
                Trusted.this.sendMessage(Texts.bungee(component));
            }

            @Override
            public void sendMessage(net.md_5.bungee.api.chat.BaseComponent... components) {
                Trusted.this.sendMessage(Texts.bungee(components));
            }

            @Override
            public void sendMessage(java.util.UUID sender, net.md_5.bungee.api.chat.BaseComponent component) {
                sendMessage(component);
            }

            @Override
            public void sendMessage(java.util.UUID sender, net.md_5.bungee.api.chat.BaseComponent... components) {
                sendMessage(components);
            }
        };

        @Override
        public CommandSender.Spigot spigot() {
            return spigot;
        }
    }

    /** A command block: its output is not shown (Vanilla keeps it in the block). */
    abstract static class CommandBlock extends Trusted implements BlockCommandSender {
        Block block;

        /** One set of permissions for every command block, as on Paper: an operator that stays one. */
        private static volatile org.bukkit.permissions.PermissibleBase shared;

        @Override
        org.bukkit.permissions.PermissibleBase perm() {
            org.bukkit.permissions.PermissibleBase p = shared;
            if (p == null) {
                synchronized (CommandBlock.class) {
                    p = shared;
                    if (p == null) {
                        p = new org.bukkit.permissions.PermissibleBase(new org.bukkit.permissions.ServerOperator() {
                            @Override
                            public boolean isOp() {
                                return true;
                            }

                            @Override
                            public void setOp(boolean value) {
                                throw new UnsupportedOperationException("Cannot change operator status of a block");
                            }
                        });
                        shared = p;
                    }
                }
            }
            return p;
        }

        @Override
        public boolean isOp() {
            return perm().isOp();
        }

        @Override
        public void setOp(boolean value) {
            perm().setOp(value);
        }

        @Override
        public Block getBlock() {
            return block;
        }

        @Override
        public String getName() {
            return LegacyComponentSerializer.legacySection().serialize(name());
        }

        @Override
        public Component name() {
            return block != null && block.getState() instanceof org.bukkit.block.CommandBlock command
                    ? command.name()
                    : Component.text("@");
        }

        @Override
        public void sendMessage(String message) {
            sendMessage(Texts.fromText(message));
        }

        @Override
        public void sendMessage(Component message) {
            if (block != null
                    && block.getState() instanceof VTileMachines.VCommandBlock command
                    && command.getInt("TrackOutput", 1) != 0) {
                command.lastOutput(message);
                if (command.isPlaced()) {
                    if (!NativeAccess.mergeBlockEntityData(
                            block.getWorld(),
                            block.getX(),
                            block.getY(),
                            block.getZ(),
                            java.util.Map.of("LastOutput", command.get("LastOutput")))) {
                        throw new IllegalStateException("Cannot update command block output");
                    }
                }
            }
        }
    }

    /** Paper's {@code FeedbackForwardingSender}. */
    abstract static class Feedback extends Trusted {
        static final String NAME = "FeedbackForwardingSender";

        Consumer<? super Component> feedback;

        /** The console's permissions, attachments included, as Paper's. */
        @Override
        org.bukkit.permissions.PermissibleBase perm() {
            return Layer.server.console.perm();
        }

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public Component name() {
            return Component.text(getName());
        }

        @Override
        public void sendMessage(Component message) {
            feedback.accept(message);
        }
    }

    abstract static class Proxied implements org.bukkit.command.ProxiedCommandSender {
        CommandSender caller;
        CommandSender callee;

        @Override
        public CommandSender getCaller() {
            return caller;
        }

        @Override
        public CommandSender getCallee() {
            return callee;
        }

        @Override
        public String getName() {
            return callee.getName();
        }

        @Override
        public Component name() {
            return callee.name();
        }

        @Override
        public org.bukkit.Server getServer() {
            return caller.getServer();
        }

        @Override
        public void sendMessage(String message) {
            caller.sendMessage(message);
        }

        @Override
        public void sendMessage(String... messages) {
            caller.sendMessage(messages);
        }

        @Override
        public void sendMessage(Component message) {
            caller.sendMessage(message);
        }

        @Override
        public CommandSender.Spigot spigot() {
            return caller.spigot();
        }

        @Override
        public boolean hasPermission(String node) {
            return caller.hasPermission(node);
        }

        @Override
        public boolean hasPermission(Permission perm) {
            return caller.hasPermission(perm);
        }

        @Override
        public boolean isPermissionSet(String name) {
            return caller.isPermissionSet(name);
        }

        @Override
        public boolean isPermissionSet(Permission perm) {
            return caller.isPermissionSet(perm);
        }

        @Override
        public boolean isOp() {
            return caller.isOp();
        }
    }
}
