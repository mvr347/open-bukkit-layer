// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;

/**
 * What the console and the RCON sender share: messages go to the log (the RCON sender's to its
 * client, {@link VRemoteConsole}), an operator's permissions changed by attachments. Each is its own kind of sender, as on Paper: the RCON sender is no
 * {@code ConsoleCommandSender}.
 */
public abstract class VServerSender implements CommandSender {
    @Override
    public void sendMessage(String message) {
        // Through the logging back end, as on Paper: console appenders (e.g. DiscordSRV's) see it.
        // Section-sign codes stay: the server log shows them as colours where the console can.
        LOG.info(message);
    }

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger("Minecraft");

    @Override
    public void sendMessage(String... messages) {
        for (String m : messages) {
            sendMessage(m);
        }
    }

    @Override
    public void sendMessage(Component message) {
        if (message == null) {
            // as Paper's console: nothing for no message
            return;
        }
        sendMessage(Texts.console(message));
    }

    @Override
    public Component name() {
        return Component.text(getName());
    }

    @Override
    public org.bukkit.Server getServer() {
        return Layer.server;
    }

    @Override
    public void sendMessage(java.util.UUID sender, String message) {
        sendMessage(message);
    }

    @Override
    public void sendMessage(java.util.UUID sender, String... messages) {
        sendMessage(messages);
    }

    /** The console's permissions as Bukkit's: an operator's, changed by attachments (made on first use). */
    private volatile org.bukkit.permissions.PermissibleBase perm;

    final org.bukkit.permissions.PermissibleBase perm() {
        org.bukkit.permissions.PermissibleBase p = perm;
        if (p == null) {
            synchronized (this) {
                p = perm;
                if (p == null) {
                    p = new org.bukkit.permissions.PermissibleBase(this);
                    perm = p;
                }
            }
        }
        return p;
    }

    @Override
    public boolean hasPermission(String node) {
        return perm().hasPermission(node);
    }

    @Override
    public boolean isOp() {
        return true;
    }

    @Override
    public void setOp(boolean value) {
        throw new UnsupportedOperationException("Cannot change operator status of server console");
    }

    @Override
    public boolean isPermissionSet(String name) {
        return perm().isPermissionSet(name);
    }

    @Override
    public boolean hasPermission(org.bukkit.permissions.Permission p) {
        return perm().hasPermission(p);
    }

    @Override
    public boolean isPermissionSet(org.bukkit.permissions.Permission p) {
        return perm().isPermissionSet(p);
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

    void sendBungee(net.md_5.bungee.api.chat.BaseComponent... components) {
        sendMessage(Texts.bungee(components));
    }

    private final CommandSender.Spigot spigot = new CommandSender.Spigot() {
        @Override
        public void sendMessage(net.md_5.bungee.api.chat.BaseComponent component) {
            sendBungee(component);
        }

        @Override
        public void sendMessage(net.md_5.bungee.api.chat.BaseComponent... components) {
            sendBungee(components);
        }

        @Override
        public void sendMessage(java.util.UUID sender, net.md_5.bungee.api.chat.BaseComponent component) {
            sendBungee(component);
        }

        @Override
        public void sendMessage(java.util.UUID sender, net.md_5.bungee.api.chat.BaseComponent... components) {
            sendBungee(components);
        }
    };

    @Override
    public CommandSender.Spigot spigot() {
        return spigot;
    }
}
