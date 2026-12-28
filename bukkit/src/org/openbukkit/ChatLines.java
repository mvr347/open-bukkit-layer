// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * The lines of a chat message that not everybody sees, or not alike. The server sends them as the
 * player's message, so they keep its signature and {@code deleteMessage} removes them, as on Paper.
 */
final class ChatLines {
    private ChatLines() {}

    /** The viewer the server renders the line of its console for. */
    private static final UUID CONSOLE = new UUID(0, 0);
    /** The server renders right after the event; lines this old belong to a message somebody cancelled. */
    private static final long KEPT_NANOS = 60_000_000_000L;

    private record Lines(long made, Map<UUID, String> json) {}

    /** The lines of the messages being sent, by the number their renderer gets; guarded by itself. */
    private static final Map<Long, Lines> PENDING = new LinkedHashMap<>();

    private static long last;

    /** Whether the server's chat event has the signature (soulshale.events 1.93). */
    static boolean signed() {
        return SoulEvents.hostMinor() >= 93;
    }

    /**
     * Lets the server send the message without a line in its log, for the console is no viewer; false
     * where it always logs (before soulshale.events 1.101).
     */
    static boolean unlogged(MemorySegment e) {
        if (SoulEvents.hostMinor() < 101) {
            return false;
        }
        e.set(JAVA_INT, SoulEvents.PlayerTextEvent.unlogged, 1);
        return true;
    }

    /** What {@code player} wrote, with its signature unless it is unsigned or the server is older. */
    static PlayerSignedMessage message(MemorySegment e, UUID player, String text, Component decorated) {
        long at = SoulEvents.PlayerTextEvent.signature;
        long len = signed() ? e.get(JAVA_LONG, at + SoulCore.Bytes.len) : 0;
        if (len == 0) {
            return PlayerSignedMessage.unsigned(player, text, decorated);
        }
        return PlayerSignedMessage.signed(
                player,
                text,
                decorated,
                e.get(ADDRESS, at + SoulCore.Bytes.ptr).reinterpret(len).toArray(JAVA_BYTE),
                Instant.ofEpochMilli(e.get(JAVA_LONG, SoulEvents.PlayerTextEvent.timestamp)),
                e.get(JAVA_LONG, SoulEvents.PlayerTextEvent.salt));
    }

    /** Hides the message from every player who is not one of {@code viewers}. */
    static void only(MemorySegment e, Collection<? extends Audience> viewers) {
        Set<UUID> seeing = new HashSet<>();
        for (Audience viewer : viewers) {
            if (viewer instanceof VPlayer p) {
                seeing.add(p.getUniqueId());
            }
        }
        long count = e.get(JAVA_LONG, SoulEvents.PlayerTextEvent.recipients + SoulCore.Items.len);
        MemorySegment ids = e.get(ADDRESS, SoulEvents.PlayerTextEvent.recipients + SoulCore.Items.ptr)
                .reinterpret(count * SoulCore.Uuid.SIZE);
        MemorySegment receives = e.get(ADDRESS, SoulEvents.PlayerTextEvent.receives + SoulCore.Items.ptr)
                .reinterpret(count * JAVA_INT.byteSize());
        for (long i = 0; i < count; i++) {
            if (!seeing.contains(Events.uuid(ids, i * SoulCore.Uuid.SIZE))) {
                receives.setAtIndex(JAVA_INT, i, 0);
            }
        }
    }

    /** Sends the lines from here, as system messages. */
    static void sendSystem(Map<Audience, Component> lines) {
        for (Map.Entry<Audience, Component> e : lines.entrySet()) {
            Audience viewer = e.getKey();
            Component line = e.getValue();
            if (viewer instanceof VConsole) {
                Native.log(SoulCore.LOG_LEVEL_INFO, Texts.console(line));
            } else {
                viewer.sendMessage(line);
            }
        }
    }

    /** Lets the server send each viewer (players and the console) its own line. */
    static void render(MemorySegment e, Map<Audience, Component> lines) {
        Map<UUID, String> json = new HashMap<>();
        lines.forEach((viewer, line) -> {
            if (viewer instanceof VPlayer p) {
                json.put(p.getUniqueId(), Texts.json(Texts.translated(line, p.locale())));
            } else {
                json.put(CONSOLE, Texts.json(line));
            }
        });
        long now = System.nanoTime();
        long number;
        synchronized (PENDING) {
            PENDING.values().removeIf(l -> now - l.made > KEPT_NANOS);
            number = ++last;
            PENDING.put(number, new Lines(now, json));
        }
        MemorySegment out =
                e.get(ADDRESS, SoulEvents.PlayerTextEvent.renderer_out).reinterpret(SoulEvents.ChatRendererOut.SIZE);
        MethodHandle set = Native.LINKER.downcallHandle(
                out.get(ADDRESS, SoulEvents.ChatRendererOut.set), SoulEvents.Fn.ChatRendererSetFn);
        try {
            set.invokeExact(
                    out.get(ADDRESS, SoulEvents.ChatRendererOut.state),
                    Ctx.current(),
                    Native.upcall(ChatLines.class, "line", SoulEvents.Fn.ChatRenderFn),
                    MemorySegment.ofAddress(number));
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The upcall: the server asks for the line of one viewer. */
    @SuppressWarnings("unused")
    private static int line(MemorySegment user, MemorySegment ctx, MemorySegment request, MemorySegment out) {
        try {
            Lines lines;
            synchronized (PENDING) {
                lines = PENDING.get(user.address());
            }
            UUID viewer = Events.uuid(
                    request.reinterpret(SoulEvents.ChatRenderRequest.SIZE), SoulEvents.ChatRenderRequest.viewer);
            String json = lines == null ? null : lines.json.get(viewer);
            if (json != null) {
                Events.setText(out, json, SoulCore.TEXT_FORMAT_JSON);
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Chat line failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }
}
