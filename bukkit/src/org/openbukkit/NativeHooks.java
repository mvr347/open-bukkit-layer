// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Native events the layer's adapters ({@code compat/}) handle themselves, without a Bukkit
 * event: e.g. the answers to Bedrock forms for the Floodgate API. Adapters register in
 * {@code onLoad}; the kinds are subscribed once all plugins are loaded.
 */
public final class NativeHooks {
    private NativeHooks() {}

    /** Handles one native event; the call's context is {@link Ctx#current}. */
    public interface Hook {
        void handle(MemorySegment event);
    }

    private static final Map<Integer, Hook> HOOKS = new ConcurrentHashMap<>();

    /** Handles the native events of {@code kind} (from {@code onLoad}; one hook per kind). */
    public static void hook(int kind, Hook hook) {
        HOOKS.put(kind, hook);
    }

    /** Subscribes the hooked kinds (the layer's load). */
    static void subscribe() {
        if (HOOKS.isEmpty()) {
            return;
        }
        MemorySegment upcall = Native.upcall(NativeHooks.class, "run", SoulEvents.Fn.EventFn);
        for (int kind : HOOKS.keySet()) {
            Api.subscribe(kind, SoulCore.PRIORITY_NORMAL, 0, upcall, MemorySegment.ofAddress(kind));
        }
    }

    @SuppressWarnings("unused")
    private static int run(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            Hook hook = HOOKS.get((int) user.address());
            if (hook != null) {
                hook.handle(header);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "Native event hook failed", t);
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }
}
