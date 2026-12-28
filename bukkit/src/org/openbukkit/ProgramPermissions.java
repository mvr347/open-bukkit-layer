// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.permissions.ServerOperator;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The permissions of a program ({@link VProgram}). The plugin that runs commands for it decides
 * each node; what it leaves open has the default a Java plugin gave the node, which the server is
 * told before it is asked. Attachments only take permissions away: no plugin gives a program more
 * than its own plugin does.
 */
final class ProgramPermissions extends PermissibleBase {
    /**
     * Whoever has it is an operator for Bukkit plugins. Many let an operator do everything, also what
     * the program's plugin denies, so only that plugin itself gives it: a program's level does not.
     */
    static final String OPERATOR = "openbukkit.operator";

    /** What everybody and what operators have by default, as Bukkit works it out. */
    private record Defaults(PermissibleBase everybody, PermissibleBase operators) {
        static final Defaults ALL = new Defaults(of(false), of(true));

        private static PermissibleBase of(boolean operator) {
            return new PermissibleBase(new ServerOperator() {
                @Override
                public boolean isOp() {
                    return operator;
                }

                @Override
                public void setOp(boolean value) {
                    throw new UnsupportedOperationException("Cannot change the defaults of permissions");
                }
            });
        }
    }

    /** The defaults the server was told; a node without one is the operators'. */
    private static final Map<String, Integer> TOLD = new HashMap<>();

    private final long id;

    ProgramPermissions(long id) {
        super(new ServerOperator() {
            @Override
            public boolean isOp() {
                // Told each time: without this default every program with a level would have it.
                return tell(OPERATOR, SoulCommands.PERMISSION_DEFAULT_FALSE) && VProgram.asks(id, OPERATOR);
            }

            @Override
            public void setOp(boolean value) {
                throw new UnsupportedOperationException("Cannot change operator status of a program");
            }
        });
        this.id = id;
    }

    private volatile boolean attachments;

    @Override
    public synchronized org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin plugin) {
        attachments = true;
        return super.addAttachment(plugin);
    }

    /** One of the server's {@code permission_default}s for a node. */
    static int fallback(String node) {
        if (node.equals(OPERATOR)) {
            return SoulCommands.PERMISSION_DEFAULT_FALSE;
        }
        boolean everybody = Defaults.ALL.everybody.hasPermission(node);
        boolean operators = Defaults.ALL.operators.hasPermission(node);
        if (everybody == operators) {
            return everybody ? SoulCommands.PERMISSION_DEFAULT_TRUE : SoulCommands.PERMISSION_DEFAULT_FALSE;
        }
        return operators ? SoulCommands.PERMISSION_DEFAULT_OP : SoulCommands.PERMISSION_DEFAULT_NOT_OP;
    }

    private static boolean tellDefault(String node) {
        int fallback = fallback(node);
        synchronized (TOLD) {
            if (TOLD.getOrDefault(node, SoulCommands.PERMISSION_DEFAULT_OP) == fallback) {
                return true;
            }
            if (!tell(node, fallback)) {
                return false;
            }
            TOLD.put(node, fallback);
            return true;
        }
    }

    private static boolean tell(String node, int fallback) {
        return VProgram.withText(
                        node.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        text -> SoulCommands.register_permission(Native.plugin, text, fallback))
                == SoulCore.STATUS_OK;
    }

    @Override
    public boolean hasPermission(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        String node = name.toLowerCase(Locale.ROOT);
        return !Boolean.FALSE.equals(attached(node)) && tellDefault(node) && VProgram.asks(id, node);
    }

    @Override
    public boolean hasPermission(Permission permission) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return hasPermission(permission.getName());
    }

    /** As Bukkit's: set are the defaults of registered permissions, attachments and what differs from the default. */
    @Override
    public boolean isPermissionSet(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        String node = name.toLowerCase(Locale.ROOT);
        PermissibleBase defaults = isOp() ? Defaults.ALL.operators : Defaults.ALL.everybody;
        return defaults.isPermissionSet(node)
                || attached(node) != null
                || hasPermission(node) != defaults.hasPermission(node);
    }

    @Override
    public boolean isPermissionSet(Permission permission) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return isPermissionSet(permission.getName());
    }

    /** The value an attachment gives the node, also through a parent; null without one. */
    private Boolean attached(String node) {
        if (!attachments) {
            return null;
        }
        for (PermissionAttachmentInfo info : super.getEffectivePermissions()) {
            if (info.getAttachment() != null && info.getPermission().equalsIgnoreCase(node)) {
                return info.getValue();
            }
        }
        return null;
    }

    /** The nodes the layer knows of, each with the program's real answer. */
    @Override
    public Set<PermissionAttachmentInfo> getEffectivePermissions() {
        var nodes = new LinkedHashMap<String, PermissionAttachmentInfo>();
        for (PermissionAttachmentInfo info : Defaults.ALL.operators.getEffectivePermissions()) {
            // Its level gives a program these defaults too, without making it an operator.
            if (hasPermission(info.getPermission())) {
                nodes.put(info.getPermission(), info);
            }
        }
        PermissibleBase defaults = isOp() ? Defaults.ALL.operators : Defaults.ALL.everybody;
        for (PermissionAttachmentInfo info : defaults.getEffectivePermissions()) {
            nodes.put(info.getPermission(), info);
        }
        for (PermissionAttachmentInfo info : super.getEffectivePermissions()) {
            if (info.getAttachment() != null) {
                nodes.put(info.getPermission(), info);
            }
        }
        var out = new java.util.HashSet<PermissionAttachmentInfo>();
        nodes.forEach((node, info) ->
                out.add(new PermissionAttachmentInfo(this, node, info.getAttachment(), hasPermission(node))));
        return out;
    }
}
