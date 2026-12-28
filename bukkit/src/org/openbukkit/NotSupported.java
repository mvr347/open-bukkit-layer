// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.plugin.InvalidPluginException;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * A plugin the layer does not load, in any version, because it needs something this server does
 * not have and would stop the server or leave it broken. None of its code runs, its files stay
 * as they are, and it is listed like a plugin that failed to load. README.md names these plugins.
 */
final class NotSupported extends InvalidPluginException {
    private static final long serialVersionUID = 1L;

    /** By the name in {@code plugin.yml} or {@code paper-plugin.yml}: why it cannot run here. */
    private static final Map<String, String> REASONS =
            Map.of("CraftEngine", "it adds its own blocks to Minecraft's Java code, which this server does not have");

    private NotSupported(String name) {
        super(name + " was not loaded: " + REASONS.get(name) + ".");
    }

    /** Why the plugin {@code name} is not loaded; null for every other plugin. */
    static String reason(String name) {
        return REASONS.get(name);
    }

    static void check(String name) throws NotSupported {
        if (REASONS.containsKey(name)) {
            throw new NotSupported(name);
        }
    }

    /** Takes these plugins out of {@code found}, with one console line each, and returns them. */
    static Map<String, Layer.Candidate> remove(Map<String, Layer.Candidate> found) {
        Map<String, Layer.Candidate> out = new LinkedHashMap<>();
        for (Layer.Candidate c : found.values()) {
            String name = c.description().getName();
            try {
                check(name);
            } catch (NotSupported e) {
                out.put(name, c);
                e.log();
            }
        }
        found.keySet().removeAll(out.keySet());
        return out;
    }

    void log() {
        Native.log(SoulCore.LOG_LEVEL_WARN, getMessage());
    }
}
