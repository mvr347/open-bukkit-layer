// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The server's announcements of its extra worlds, whoever creates or unloads them: {@code
 * WORLD_INIT} (events 1.47), a built world before its first chunk, where the {@code WorldInitEvent}
 * of a world a Java plugin creates belongs ({@link VServerWorlds#initCreated}), {@code WORLD_LOAD}
 * ({@link VServerWorlds#loaded}) and {@code WORLD_UNLOAD} ({@link VServerWorlds#unloading}).
 */
final class WorldInit {
    private WorldInit() {}

    /** Whether the server announces built worlds. */
    static final boolean ANNOUNCED = NativeProps.hasEvents47();

    static void subscribe() {
        if (ANNOUNCED) {
            subscribe(SoulEvents.EVENT_WORLD_INIT, SoulCore.PRIORITY_NORMAL);
        }
        // Before the Java listeners, whose dispatch skips the layer's later handlers (Events.take).
        subscribe(SoulEvents.EVENT_WORLD_LOAD, SoulCore.PRIORITY_LOWEST);
        subscribe(SoulEvents.EVENT_WORLD_UNLOAD, SoulCore.PRIORITY_LOWEST);
        if (NmsMode.attached()) {
            subscribe(SoulEvents.EVENT_WORLD_SAVE, SoulCore.PRIORITY_LOWEST);
        }
    }

    private static void subscribe(int kind, int priority) {
        // Nested: they may fire inside a plugin's own call.
        Api.subscribe(
                kind,
                priority,
                SoulEvents.SUBSCRIBE_FLAG_NESTED,
                Native.upcall(WorldInit.class, "run", SoulEvents.Fn.EventFn),
                MemorySegment.NULL);
    }

    @SuppressWarnings("unused")
    private static int run(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            if (header.reinterpret(SoulCore.EventHeader.SIZE).get(JAVA_INT, SoulCore.EventHeader.kind)
                    == SoulEvents.EVENT_WORLD_SAVE) {
                Layer.server.saving(
                        Native.handle(header.reinterpret(SoulEvents.WorldEvent.SIZE), SoulEvents.WorldEvent.world));
                return SoulCore.STATUS_OK;
            }
            MemorySegment world = header.reinterpret(SoulEvents.WorldLoadEvent.SIZE);
            String key = Events.str(world, SoulEvents.WorldLoadEvent.dimension);
            long handle = Native.handle(world, SoulEvents.WorldLoadEvent.world);
            switch (world.get(JAVA_INT, SoulCore.EventHeader.kind)) {
                case SoulEvents.EVENT_WORLD_LOAD -> Layer.server.loaded(handle, key);
                case SoulEvents.EVENT_WORLD_UNLOAD -> Layer.server.unloading(handle);
                default -> Layer.server.initCreated(key, true);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A world's announcement failed", t);
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }
}
