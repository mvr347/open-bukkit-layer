// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.reflect.Field;
import java.util.Map;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.openbukkit.abi.SoulCommands;

/**
 * Whether a permission was given or taken on purpose or comes from a registered permission's
 * default. Bukkit's own {@link PermissibleBase} holds both and calls both set; only what comes
 * from an attachment (also through a parent permission) names it.
 */
final class PermissionOrigin {
    private PermissionOrigin() {}

    private static final Field PERMISSIONS;

    static {
        try {
            PERMISSIONS = PermissibleBase.class.getDeclaredField("permissions");
            PERMISSIONS.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Whether a permissible's class answers {@code isPermissionSet} itself, as LuckPerms' does. */
    private static final ClassValue<Boolean> OWN_ANSWER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("isPermissionSet", String.class).getDeclaringClass() != PermissibleBase.class;
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException(e);
            }
        }
    };

    /** Whether somebody set the node (in lower case); a permission plugin's own permissible knows. */
    static boolean isSet(PermissibleBase permissible, String name) {
        if (OWN_ANSWER.get(permissible.getClass())) {
            return permissible.isPermissionSet(name);
        }
        try {
            return ((Map<?, ?>) PERMISSIONS.get(permissible)).get(name) instanceof PermissionAttachmentInfo info
                    && info.getAttachment() != null;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The provider's answer for a decided node. A host before commands 1.10 knows no defaults. */
    static int answer(boolean granted, boolean set, int hostMinor) {
        if (set || hostMinor < 10) {
            return granted ? SoulCommands.PERMISSION_ALLOW : SoulCommands.PERMISSION_DENY;
        }
        return granted ? SoulCommands.PERMISSION_ALLOW_BY_DEFAULT : SoulCommands.PERMISSION_DENY_BY_DEFAULT;
    }
}
