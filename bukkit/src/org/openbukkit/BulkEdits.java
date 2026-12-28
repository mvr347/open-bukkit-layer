// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulChunks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Tells a logging plugin's adapter ({@code compat/coreprotect}) what native plugins change in bulk
 * ({@code BLOCKS_EDITED}), for which there is no Bukkit event. The event is subscribed only while an
 * adapter listens. Its handler only takes the chunks before and after the edit; one thread of this
 * class compares them and calls the adapter, in the order of the edits. What the layer itself writes
 * is left out: those are edits of Paper plugins (also a rollback of the logging plugin), which
 * nobody hears of on Paper either.
 */
public final class BulkEdits {
    private BulkEdits() {}

    /** {@code BLOCKS_EDITED} and the captures it lends. */
    private static final int EVENTS = 88;

    private static final int CHUNKS = 14;

    private static final int BLOCKS = 4096;

    /** Hears of bulk edits, on a thread that is not the main one. */
    public interface Log {
        /** The changes of one edit in one chunk. */
        void edited(Edit edit);
    }

    /** Where a log is told of edits; {@code last} is each world's last event number. */
    private record Listening(Log log, ExecutorService worker, AtomicLong done, Map<Integer, Long> last) {}

    private static volatile Listening listening;
    private static long subscription;
    private static long warned;

    /** Tells {@code log} of every bulk edit from now on; replaces an earlier one. False on a server without them. */
    public static synchronized boolean listen(Log log) {
        stop();
        if (SoulEvents.hostMinor() < EVENTS || SoulChunks.hostMinor() < CHUNKS) {
            return false;
        }
        listening = new Listening(
                log,
                Executors.newSingleThreadExecutor(Thread.ofPlatform()
                        .daemon()
                        .name("Open Bukkit bulk edits")
                        .factory()),
                new AtomicLong(),
                new HashMap<>());
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            MemorySegment out = arena.allocate(JAVA_LONG);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, SoulEvents.EVENT_BLOCKS_EDITED);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_MONITOR);
            // The layer's own edits come too, so a gap in the numbers is one that was missed.
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_NESTED);
            spec.set(
                    ADDRESS,
                    SoulEvents.SubscribeSpec.run,
                    Native.upcall(BulkEdits.class, "event", SoulEvents.Fn.EventFn));
            if (SoulEvents.subscribe(Native.plugin, spec, out) != SoulCore.STATUS_OK) {
                stop();
                return false;
            }
            subscription = out.get(JAVA_LONG, 0);
            return true;
        }
    }

    /** Ends {@link #listen}, once the log has heard of every edit so far. */
    public static synchronized void stop() {
        Listening l = listening;
        if (l == null) {
            return;
        }
        listening = null;
        if (subscription != 0) {
            SoulEvents.unsubscribe(Native.plugin, subscription);
            subscription = 0;
        }
        l.worker.shutdown();
        try {
            long before;
            do {
                before = l.done.get();
                if (l.worker.awaitTermination(10, TimeUnit.SECONDS)) {
                    return;
                }
            } while (l.done.get() != before);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Native.log(
                SoulCore.LOG_LEVEL_WARN, "The last changes of native plugins are not logged: the log does not answer");
    }

    @SuppressWarnings("unused")
    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        Listening l = listening;
        if (l == null) {
            return SoulCore.STATUS_OK;
        }
        try {
            MemorySegment e = header.reinterpret(SoulEvents.BlocksEditedEvent.SIZE);
            VWorld world = Events.world(e, SoulEvents.BlocksEditedEvent.world);
            String plugin = Events.str(e, SoulEvents.BlocksEditedEvent.plugin);
            if (world == null) {
                return SoulCore.STATUS_OK;
            }
            missed(l, world, e.get(JAVA_LONG, SoulEvents.BlocksEditedEvent.number));
            if (plugin.equals(Native.ID)) {
                return SoulCore.STATUS_OK;
            }
            UUID player = Events.uuid(e, SoulEvents.BlocksEditedEvent.claimed_player);
            if (player != null && player.getMostSignificantBits() == 0 && player.getLeastSignificantBits() == 0) {
                player = null;
            }
            Player online = player == null ? null : Layer.server.players.get(player);
            String name = online == null ? null : online.getName();
            long list = SoulEvents.BlocksEditedEvent.chunks;
            long count = e.get(JAVA_LONG, list + SoulCore.Items.len);
            MemorySegment chunks =
                    e.get(ADDRESS, list + SoulCore.Items.ptr).reinterpret(count * SoulEvents.EditedChunk.SIZE);
            MemorySegment handle = e.asSlice(SoulEvents.BlocksEditedEvent.world, SoulCore.WorldHandle.SIZE);
            for (long i = 0; i < count; i++) {
                Taken taken = Taken.of(
                        ctx,
                        handle,
                        world,
                        chunks.asSlice(i * SoulEvents.EditedChunk.SIZE, SoulEvents.EditedChunk.SIZE));
                UUID by = player;
                l.worker.execute(() -> tell(l, taken, plugin, by, name));
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Changes of a native plugin are not logged: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    /** Says when events of a world did not arrive (at most once a minute): their changes are in no log. */
    private static void missed(Listening l, VWorld world, long number) {
        Long last = l.last.put(world.id, number);
        long now = System.nanoTime();
        // A smaller number: the world was loaded again.
        if (last != null && number > last + 1 && (warned == 0 || now - warned > 60_000_000_000L)) {
            warned = now;
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    (number - last - 1) + " changes of native plugins in " + world.getName() + " are not logged");
        }
    }

    private static void tell(Listening l, Taken taken, String plugin, UUID player, String name) {
        try {
            Sections before = taken.before();
            Sections after = taken.after();
            String who = name != null || player == null
                    ? name
                    : Bukkit.getOfflinePlayer(player).getName();
            l.log.edited(new Edit(taken.world, plugin, player, who, taken.written, before, after));
        } catch (Throwable t) {
            Native.log(
                    SoulCore.LOG_LEVEL_ERROR,
                    "Changes of " + plugin + " in chunk " + taken.x + ", " + taken.z + " are not logged: "
                            + Native.trace(t));
        } finally {
            taken.release();
            l.done.incrementAndGet();
        }
    }

    /** A chunk as it was before and after an edit: captures, or their blocks when there are too many captures. */
    private static final class Taken {
        final VWorld world;
        final int x;
        final int z;
        /** The Ys of the sections the edit wrote. */
        final int[] written;
        /** Those and the ones below them, for the lower halves of blocks. */
        private final int[] read;

        private long beforeHandle;
        private long afterHandle;
        private Sections before;
        private Sections after;

        private Taken(VWorld world, int x, int z, int[] written) {
            this.world = world;
            this.x = x;
            this.z = z;
            this.written = written;
            var ys = new TreeSet<Integer>();
            for (int y : written) {
                ys.add(y);
                if (y > world.getMinHeight() >> 4) {
                    ys.add(y - 1);
                }
            }
            this.read = ys.stream().mapToInt(Integer::intValue).toArray();
        }

        static Taken of(MemorySegment ctx, MemorySegment handle, VWorld world, MemorySegment chunk) {
            long len = chunk.get(JAVA_LONG, SoulEvents.EditedChunk.sections + SoulCore.Items.len);
            int[] written = chunk.get(ADDRESS, SoulEvents.EditedChunk.sections + SoulCore.Items.ptr)
                    .reinterpret(len * Integer.BYTES)
                    .toArray(JAVA_INT);
            Taken t = new Taken(
                    world,
                    chunk.get(JAVA_INT, SoulEvents.EditedChunk.x),
                    chunk.get(JAVA_INT, SoulEvents.EditedChunk.z),
                    written);
            long lent = chunk.get(JAVA_LONG, SoulEvents.EditedChunk.before);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment out = arena.allocate(JAVA_LONG);
                if (SoulChunks.capture_share(Native.plugin, lent, out) == SoulCore.STATUS_OK) {
                    t.beforeHandle = out.get(JAVA_LONG, 0);
                } else {
                    t.before = t.sections(data -> SoulChunks.capture_read(Native.plugin, lent, data));
                }
                if (t.beforeHandle != 0 && SoulChunks.capture(ctx, handle, t.x, t.z, out) == SoulCore.STATUS_OK) {
                    t.afterHandle = out.get(JAVA_LONG, 0);
                } else {
                    t.after = t.sections(data -> SoulChunks.read(ctx, handle, data));
                }
                return t;
            } catch (Throwable e) {
                t.release();
                throw e;
            }
        }

        Sections before() {
            return before != null
                    ? before
                    : sections(data -> SoulChunks.capture_read(Native.plugin, beforeHandle, data));
        }

        Sections after() {
            return after != null ? after : sections(data -> SoulChunks.capture_read(Native.plugin, afterHandle, data));
        }

        void release() {
            for (long handle : new long[] {beforeHandle, afterHandle}) {
                if (handle != 0) {
                    SoulChunks.release_capture(Native.plugin, handle);
                }
            }
        }

        private Sections sections(ToIntFunction<MemorySegment> call) {
            try (Arena arena = Arena.ofConfined()) {
                int count = read.length;
                MemorySegment sections = arena.allocate(SoulChunks.ChunkSection.SIZE * count, 8);
                MemorySegment[] palettes = new MemorySegment[count];
                MemorySegment[] indices = new MemorySegment[count];
                for (int i = 0; i < count; i++) {
                    palettes[i] = arena.allocate((long) Integer.BYTES * BLOCKS, 4);
                    indices[i] = arena.allocate((long) Short.BYTES * BLOCKS, 2);
                    WorldApi.section(
                            sections.asSlice(SoulChunks.ChunkSection.SIZE * i, SoulChunks.ChunkSection.SIZE),
                            read[i],
                            palettes[i],
                            indices[i],
                            MemorySegment.NULL);
                }
                MemorySegment data = arena.allocate(SoulChunks.ChunkData.SIZE, 8);
                WorldApi.chunkData(data, x, z, 0);
                WorldApi.items(data, SoulChunks.ChunkData.sections, sections, count);
                data.set(ADDRESS, SoulChunks.ChunkData.block_entities_out, Native.sink(Native.scratchKept()));
                Ctx.check(call.applyAsInt(data), "Read a changed chunk");
                Map<Integer, int[]> states = new HashMap<>();
                for (int i = 0; i < count; i++) {
                    long len = sections.get(
                            JAVA_INT, SoulChunks.ChunkSection.SIZE * i + SoulChunks.ChunkSection.palette_len);
                    int[] palette = palettes[i].asSlice(0, Integer.BYTES * len).toArray(JAVA_INT);
                    int[] blocks = new int[BLOCKS];
                    if (len == 1) {
                        Arrays.fill(blocks, palette[0]);
                    } else {
                        for (int b = 0; b < BLOCKS; b++) {
                            blocks[b] = palette[Short.toUnsignedInt(indices[i].getAtIndex(JAVA_SHORT, b))];
                        }
                    }
                    states.put(read[i], blocks);
                }
                return new Sections(world, x, z, states, blockEntities(Native.sunkBytes()));
            }
        }

        private static Map<List<Integer>, Map<String, Object>> blockEntities(byte[] nbt) {
            Map<List<Integer>, Map<String, Object>> out = new HashMap<>();
            if (nbt.length != 0 && BinaryNbt.read(nbt).get("block_entities") instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m
                            && m.get("x") instanceof Number x
                            && m.get("y") instanceof Number y
                            && m.get("z") instanceof Number z) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> data = (Map<String, Object>) m;
                        out.put(List.of(x.intValue(), y.intValue(), z.intValue()), data);
                    }
                }
            }
            return out;
        }
    }

    /** Block state ids of a chunk by section Y, and its block entities by place. */
    private record Sections(
            VWorld world,
            int x,
            int z,
            Map<Integer, int[]> states,
            Map<List<Integer>, Map<String, Object>> blockEntities) {
        BlockState state(int bx, int by, int bz) {
            int[] blocks = states.get(by >> 4);
            if (blocks == null) {
                return null;
            }
            int state = blocks[((by & 15) * 16 + (bz & 15)) * 16 + (bx & 15)];
            Material type = Materials.of(state);
            if (type.asBlockType() instanceof org.openbukkit.registry.VBlockType t && t.hasBlockEntity()) {
                Map<String, Object> data = blockEntities.get(List.of(bx, by, bz));
                if (data == null) {
                    data = new HashMap<>();
                    data.put("id", VTileKinds.blockEntityId(type, Map.of()));
                }
                return VTileKinds.of(world, bx, by, bz, state, data);
            }
            return VBlockState.plain(world, bx, by, bz, state);
        }
    }

    /** What one bulk edit changed in one chunk. */
    public static final class Edit {
        private final VWorld world;
        private final String plugin;
        private final UUID player;
        private final String playerName;
        private final int[] written;
        private final Sections before;
        private final Sections after;

        private Edit(
                VWorld world,
                String plugin,
                UUID player,
                String playerName,
                int[] written,
                Sections before,
                Sections after) {
            this.world = world;
            this.plugin = plugin;
            this.player = player;
            this.playerName = playerName;
            this.written = written;
            this.before = before;
            this.after = after;
        }

        public World world() {
            return world;
        }

        /** The id of the native plugin that made the edit. */
        public String plugin() {
            return plugin;
        }

        /** The player the plugin says it is made for, null for none. */
        public UUID player() {
            return player;
        }

        /** That player's name; null without a player and for one nobody knows. */
        public String playerName() {
            return playerName;
        }

        /** The block at a place in or right below the changed sections before the edit; null elsewhere. */
        public BlockState before(int x, int y, int z) {
            return x >> 4 == before.x && z >> 4 == before.z ? before.state(x, y, z) : null;
        }

        /** The block there after the edit, as {@link #before}. */
        public BlockState after(int x, int y, int z) {
            return x >> 4 == after.x && z >> 4 == after.z ? after.state(x, y, z) : null;
        }

        /** Each block whose state changed. */
        public void forEach(Consumer<Change> each) {
            for (int section : written) {
                int[] old = before.states.get(section);
                int[] now = after.states.get(section);
                for (int i = 0; i < BLOCKS; i++) {
                    if (old[i] != now[i]) {
                        each.accept(new Change(
                                this,
                                before.x * 16 + (i & 15),
                                section * 16 + (i >> 8),
                                before.z * 16 + (i >> 4 & 15)));
                    }
                }
            }
        }
    }

    /** A block whose state an edit changed; {@link #before} and {@link #after} are detached snapshots. */
    public record Change(Edit edit, int x, int y, int z) {
        public BlockState before() {
            return edit.before.state(x, y, z);
        }

        public BlockState after() {
            return edit.after.state(x, y, z);
        }
    }
}
