// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.openbukkit.abi.SoulCommands;

/** Self test part: the host learns which permissions somebody set and which are only defaults. */
final class SelfTestPermissions {
    private SelfTestPermissions() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** A permission plugin's permissible: everything below {@code own.} is given by a wildcard. */
    private static final class Own extends PermissibleBase {
        Own(VPlayer player) {
            super(player);
        }

        @Override
        public boolean isPermissionSet(String name) {
            return name.startsWith("own.");
        }

        @Override
        public boolean hasPermission(String name) {
            return isPermissionSet(name) || super.hasPermission(name);
        }
    }

    static void run(VPlayer player) {
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestPermissions.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName", "toString" -> "selftest";
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
        var pm = Layer.server.getPluginManager();
        var kit = new Permission("perm.kit", PermissionDefault.TRUE, Map.of("perm.kit.child", true));
        var off = new Permission("perm.off", PermissionDefault.FALSE);
        var pack =
                new Permission("perm.pack", PermissionDefault.FALSE, Map.of("perm.pack.a", true, "perm.pack.b", false));
        pm.addPermission(kit);
        pm.addPermission(off);
        pm.addPermission(pack);
        var base = new PermissibleBase(player);
        try {
            check(
                    base.isPermissionSet("perm.kit")
                            && base.isPermissionSet("perm.kit.child")
                            && !PermissionOrigin.isSet(base, "perm.kit")
                            && !PermissionOrigin.isSet(base, "perm.kit.child")
                            && !PermissionOrigin.isSet(base, "perm.off")
                            && !PermissionOrigin.isSet(base, "perm.unknown"),
                    "defaults of registered permissions and their children are not set");
            var attachment = base.addAttachment(plugin);
            attachment.setPermission("perm.kit", true);
            attachment.setPermission("perm.off", false);
            attachment.setPermission("perm.pack", true);
            // The attachment recalculates the player's own permissible.
            base.recalculatePermissions();
            check(
                    PermissionOrigin.isSet(base, "perm.kit")
                            && PermissionOrigin.isSet(base, "perm.off")
                            && PermissionOrigin.isSet(base, "perm.pack.a")
                            && PermissionOrigin.isSet(base, "perm.pack.b")
                            && !base.hasPermission("perm.pack.b"),
                    "what an attachment gives or takes is set, also equal to the default and through a parent");
            var own = new Own(player);
            check(
                    PermissionOrigin.isSet(own, "own.anything") && !PermissionOrigin.isSet(own, "perm.kit"),
                    "a permission plugin's permissible says itself what is set");
            int minor = SoulCommands.hostMinor();
            check(
                    Commands.permissionFor(player, "perm.kit", null) == PermissionOrigin.answer(true, false, minor)
                            && Commands.permissionFor(player, "perm.off", null)
                                    == PermissionOrigin.answer(false, false, minor)
                            && Commands.permissionFor(player, "perm.unknown", null)
                                    == SoulCommands.PERMISSION_UNDEFINED,
                    "the provider marks defaults (commands 1." + minor + ")");
        } finally {
            pm.removePermission(kit);
            pm.removePermission(off);
            pm.removePermission(pack);
        }
        check(
                PermissionOrigin.answer(true, true, 10) == SoulCommands.PERMISSION_ALLOW
                        && PermissionOrigin.answer(false, true, 10) == SoulCommands.PERMISSION_DENY
                        && PermissionOrigin.answer(true, false, 10) == SoulCommands.PERMISSION_ALLOW_BY_DEFAULT
                        && PermissionOrigin.answer(false, false, 10) == SoulCommands.PERMISSION_DENY_BY_DEFAULT
                        && PermissionOrigin.answer(true, false, 9) == SoulCommands.PERMISSION_ALLOW
                        && PermissionOrigin.answer(false, false, 9) == SoulCommands.PERMISSION_DENY,
                "a host before commands 1.10 gets no defaults apart");
    }
}
