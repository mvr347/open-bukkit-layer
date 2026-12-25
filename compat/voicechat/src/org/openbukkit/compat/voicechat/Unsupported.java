// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;

/** Parts of the API the server's voice chat has no form for: each warns once and does nothing. */
final class Unsupported {
    private Unsupported() {}

    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    static void once(String what) {
        if (WARNED.add(what)) {
            Bukkit.getLogger()
                    .warning("[voicechat] " + what + " is not supported on the server's voice chat (Soulshale"
                            + " Voice): ignored");
        }
    }
}
