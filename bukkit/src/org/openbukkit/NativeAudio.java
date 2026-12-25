// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.World;
import org.openbukkit.abi.SoulAudio;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulServices;
import org.openbukkit.jvm.Native;

/**
 * The server's audio interface ({@code soulshale.audio}) for the layer's plugin adapters: channels
 * that play Opus or PCM frames to the players of the server's voice chat, its Opus codecs and
 * volume categories. Every call goes straight to the host and works from any thread; a status
 * other than {@link SoulCore#STATUS_OK} is returned, never thrown.
 */
public final class NativeAudio {
    private NativeAudio() {}

    /** Whether a native plugin (the voice chat) provides audio. */
    public static boolean provided() {
        return SoulAudio.available() && NativeServices.foreignPriority(SoulServices.CONTRACT_AUDIO, null) >= 0;
    }

    /** The voice chat's distance in blocks, {@code fallback} without one. */
    public static double distance(double fallback) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        return SoulAudio.distance(Native.plugin, out) == SoulCore.STATUS_OK ? out.get(JAVA_DOUBLE, 0) : fallback;
    }

    /**
     * Where a channel is heard: {@code kind} of {@code SoulAudio.AUDIO_CHANNEL_*}, its world and
     * point (also the place of a non-player entity), the entity, the distance (0: the voice
     * chat's) and category (null: none).
     */
    public record Spec(
            int kind,
            UUID id,
            World world,
            double x,
            double y,
            double z,
            UUID entity,
            float distance,
            boolean whisper,
            String category) {}

    private static MemorySegment spec(Native.Scratch s, Spec spec) {
        MemorySegment rec = s.alloc(SoulAudio.AudioChannelSpec.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulAudio.AudioChannelSpec.size, (int) SoulAudio.AudioChannelSpec.SIZE);
        rec.set(JAVA_INT, SoulAudio.AudioChannelSpec.kind, spec.kind);
        uuid(rec, SoulAudio.AudioChannelSpec.id, spec.id);
        if (spec.world instanceof VWorld w) {
            long handle = Api.handle(w.id);
            rec.set(JAVA_INT, SoulAudio.AudioChannelSpec.world + SoulCore.WorldHandle.index, (int) handle);
            rec.set(JAVA_INT, SoulAudio.AudioChannelSpec.world + SoulCore.WorldHandle.generation, (int)
                    (handle >>> 32));
        }
        rec.set(JAVA_DOUBLE, SoulAudio.AudioChannelSpec.pos + SoulCore.Vec3.x, spec.x);
        rec.set(JAVA_DOUBLE, SoulAudio.AudioChannelSpec.pos + SoulCore.Vec3.y, spec.y);
        rec.set(JAVA_DOUBLE, SoulAudio.AudioChannelSpec.pos + SoulCore.Vec3.z, spec.z);
        uuid(rec, SoulAudio.AudioChannelSpec.entity, spec.entity);
        rec.set(JAVA_FLOAT, SoulAudio.AudioChannelSpec.distance, spec.distance);
        rec.set(JAVA_INT, SoulAudio.AudioChannelSpec.flags, spec.whisper ? SoulAudio.AUDIO_CHANNEL_FLAG_WHISPER : 0);
        MemorySegment category = s.str(spec.category == null ? "" : spec.category);
        MemorySegment.copy(category, 0, rec, SoulAudio.AudioChannelSpec.category, SoulCore.Str.SIZE);
        return rec;
    }

    private static void uuid(MemorySegment rec, long at, UUID id) {
        if (id != null) {
            rec.set(JAVA_LONG, at + SoulCore.Uuid.hi, id.getMostSignificantBits());
            rec.set(JAVA_LONG, at + SoulCore.Uuid.lo, id.getLeastSignificantBits());
        }
    }

    private static MemorySegment bytes(Native.Scratch s, byte[] data) {
        MemorySegment buf = s.alloc(Math.max(data.length, 1));
        MemorySegment.copy(data, 0, buf, JAVA_BYTE, 0, data.length);
        MemorySegment rec = s.alloc(SoulCore.Bytes.SIZE);
        rec.set(ADDRESS, SoulCore.Bytes.ptr, buf);
        rec.set(JAVA_LONG, SoulCore.Bytes.len, data.length);
        return rec;
    }

    /** Statuses of refused channels logged so far: each once. */
    private static final java.util.Set<Integer> REFUSED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Opens a channel: its handle, 0 when the voice chat refused it (logged once per status). */
    public static long open(Spec spec) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        out.set(JAVA_LONG, 0, 0);
        int status = SoulAudio.open(Native.plugin, spec(s, spec), out);
        if (status == SoulCore.STATUS_OK) {
            return out.get(JAVA_LONG, 0);
        }
        if (REFUSED.add(status)) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "The voice chat refused an audio channel (status " + status + "): " + Native.lastError());
        }
        return 0;
    }

    /** Moves a channel or changes its distance or category. */
    public static int update(long channel, Spec spec) {
        var s = Native.scratch();
        return SoulAudio.update(Native.plugin, channel, spec(s, spec));
    }

    /** Adds or removes a player who hears a static channel. */
    public static int target(long channel, UUID player, boolean add) {
        var s = Native.scratch();
        return SoulAudio.target(Native.plugin, channel, s.uuid(player), add ? 1 : 0);
    }

    /**
     * Sends a frame: one Opus packet, or 960 samples of 16-bit little-endian PCM ({@code pcm});
     * {@code queue} lets the voice chat play it after the frames before it, one every 20 ms
     * ({@link SoulCore#STATUS_LIMIT}: a minute is queued already).
     */
    public static int frame(long channel, byte[] data, boolean pcm, boolean queue) {
        var s = Native.scratch();
        return SoulAudio.frame(
                Native.plugin,
                channel,
                pcm ? SoulAudio.AUDIO_FORMAT_PCM16 : SoulAudio.AUDIO_FORMAT_OPUS,
                bytes(s, data),
                queue ? SoulAudio.AUDIO_FRAME_FLAG_QUEUE : 0);
    }

    /** Closes a channel or codec. */
    public static void close(long handle) {
        SoulAudio.close(Native.plugin, handle);
    }

    /** Opens an Opus encoder or decoder ({@code mode}: {@code SoulAudio.AUDIO_MODE_*}); 0 when refused. */
    public static long codecOpen(boolean encoder, int mode) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        out.set(JAVA_LONG, 0, 0);
        int kind = encoder ? SoulAudio.AUDIO_CODEC_ENCODER : SoulAudio.AUDIO_CODEC_DECODER;
        return SoulAudio.codec_open(Native.plugin, kind, mode, out) == SoulCore.STATUS_OK ? out.get(JAVA_LONG, 0) : 0;
    }

    /** Runs a codec on one frame: PCM (16-bit little-endian) to Opus or back; null when refused. */
    public static byte[] codec(long codec, byte[] data) {
        var s = Native.scratch();
        MemorySegment in = bytes(s, data);
        MemorySegment sink = Native.sink(s);
        return SoulAudio.codec(Native.plugin, codec, in, sink) == SoulCore.STATUS_OK ? Native.sunkBytes() : null;
    }

    /**
     * Adds a volume category players turn up or down: id of 1 to 16 of {@code a}-{@code z} and
     * {@code _}; icon of 256 ARGB pixels row by row, or null.
     */
    public static int category(String id, String name, String description, int[] icon) {
        var s = Native.scratch();
        byte[] pixels = new byte[icon != null && icon.length == 256 ? 1024 : 0];
        for (int i = 0; i < pixels.length / 4; i++) {
            pixels[i * 4] = (byte) (icon[i] >>> 24);
            pixels[i * 4 + 1] = (byte) (icon[i] >>> 16);
            pixels[i * 4 + 2] = (byte) (icon[i] >>> 8);
            pixels[i * 4 + 3] = (byte) icon[i];
        }
        MemorySegment rec = s.alloc(SoulAudio.AudioCategorySpec.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulAudio.AudioCategorySpec.size, (int) SoulAudio.AudioCategorySpec.SIZE);
        MemorySegment.copy(s.str(id), 0, rec, SoulAudio.AudioCategorySpec.id, SoulCore.Str.SIZE);
        MemorySegment.copy(s.str(name), 0, rec, SoulAudio.AudioCategorySpec.name, SoulCore.Str.SIZE);
        MemorySegment.copy(
                s.str(description == null ? "" : description),
                0,
                rec,
                SoulAudio.AudioCategorySpec.description,
                SoulCore.Str.SIZE);
        MemorySegment.copy(bytes(s, pixels), 0, rec, SoulAudio.AudioCategorySpec.icon, SoulCore.Bytes.SIZE);
        return SoulAudio.category(Native.plugin, rec);
    }

    /** Removes a volume category the layer added. */
    public static int removeCategory(String id) {
        var s = Native.scratch();
        return SoulAudio.category_remove(Native.plugin, s.str(id));
    }

    /**
     * A player's voice chat: flags of {@code SoulAudio.AUDIO_STATE_*} and its group (null for
     * none); null when the player is not on the server.
     */
    public record State(int flags, UUID group) {}

    /** The voice chat state of {@code player}, null when the voice chat does not know it. */
    public static State state(UUID player) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulAudio.AudioVoiceState.SIZE);
        out.fill((byte) 0);
        out.set(JAVA_INT, SoulAudio.AudioVoiceState.size, (int) SoulAudio.AudioVoiceState.SIZE);
        if (SoulAudio.voice_state(Native.plugin, s.uuid(player), out) != SoulCore.STATUS_OK) {
            return null;
        }
        UUID group = Native.uuid(out.asSlice(SoulAudio.AudioVoiceState.group, SoulCore.Uuid.SIZE));
        boolean none = group.getMostSignificantBits() == 0 && group.getLeastSignificantBits() == 0;
        return new State(out.get(JAVA_INT, SoulAudio.AudioVoiceState.flags), none ? null : group);
    }

    /** What a voice chat event does; true cancels it (only {@code VOICE_SPEAK} can be). */
    public interface VoiceHandler {
        boolean handle(UUID player, boolean whispering);
    }

    private static final java.util.Map<Integer, VoiceHandler> VOICE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Listens to a voice chat event ({@code SoulEvents.EVENT_VOICE_*}); false when the server has
     * none. The handler runs on the voice chat's threads, about 50 times a second for each player
     * who speaks, and not for a frame another plugin cancelled.
     */
    public static synchronized boolean onVoice(int kind, VoiceHandler handler) {
        if (Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 13).equals(MemorySegment.NULL)) {
            return false;
        }
        if (VOICE.put(kind, handler) != null) {
            return true;
        }
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, kind);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_NORMAL);
            spec.set(
                    JAVA_INT,
                    SoulEvents.SubscribeSpec.flags,
                    SoulEvents.SUBSCRIBE_FLAG_CONCURRENT | SoulEvents.SUBSCRIBE_FLAG_IGNORE_CANCELLED);
            spec.set(
                    ADDRESS,
                    SoulEvents.SubscribeSpec.run,
                    Native.upcall(NativeAudio.class, "voice", SoulEvents.Fn.EventFn));
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, MemorySegment.NULL);
            if (SoulEvents.subscribe(Native.plugin, spec, arena.allocate(JAVA_LONG)) == SoulCore.STATUS_OK) {
                return true;
            }
        }
        VOICE.remove(kind);
        return false;
    }

    private static int voice(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        try {
            MemorySegment e = header.reinterpret(SoulEvents.VoiceEvent.SIZE);
            VoiceHandler handler = VOICE.get(e.get(JAVA_INT, SoulCore.EventHeader.kind));
            if (handler != null
                    && handler.handle(
                            Native.uuid(e.asSlice(SoulEvents.VoiceEvent.player, SoulCore.Uuid.SIZE)),
                            e.get(JAVA_INT, SoulEvents.VoiceEvent.whispering) != 0)) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A voice chat event failed", t);
        }
        return SoulCore.STATUS_OK;
    }
}
