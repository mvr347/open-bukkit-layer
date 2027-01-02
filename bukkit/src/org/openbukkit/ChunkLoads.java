// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.world.chunk.ChunkGenerationState;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The chunk loads of {@code World.getChunkAtAsync} in one world, without blocking it: a chunk
 * request lets the server load or generate the chunk in its parallel chunk pipeline, like the
 * chunks of its players. When it ended, a task on the global owner runs the callback as soon as
 * the server is between ticks, as Paper's main thread does while it waits for the next tick, and
 * the plugin's next loads start at once, too. So chunk pregenerators such as Chunky use every core
 * and are not bound to the tick rate. The request holds its chunk until the callback returned:
 * the callback finds it loaded and can keep it with a plugin ticket.
 *
 * <p>Where the server refuses a request (it has none that hold, or the layer has all its holds
 * in use), a chunk ticket loads the chunk and the loaded ones are looked for once per tick. A
 * server without chunk tickets loads each chunk synchronously instead.
 *
 * <p>Requests may come from any thread; everything else runs on the global owner (the server
 * thread between the worlds' ticks, with every world lent), which also runs while an empty
 * server pauses: a new request or ticket resumes it, and waiting loads keep it from pausing. The
 * layer holds one server ticket per chunk for all its plugins, so the plugin tickets of
 * {@link VChunk#addPluginChunkTicket} are counted here too: a load never removes a ticket a
 * plugin holds, and a plugin removing its ticket never ends a load.
 */
final class ChunkLoads {
    /** By world handle: a world that is loaded again, or another one in its place, starts without tickets. */
    private static final Map<Long, ChunkLoads> WORLDS = new ConcurrentHashMap<>();
    /** Completes chunk captures off the worlds' owners (the host may wait for storage there). */
    static final java.util.concurrent.Executor CHUNK_READS = java.util.concurrent.Executors.newFixedThreadPool(
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)), r -> {
                Thread t = new Thread(r, "Open Bukkit Layer chunk reads");
                t.setDaemon(true);
                return t;
            });

    private record Request(VWorld world, int x, int z, boolean generate, CompletableFuture<org.bukkit.Chunk> result) {
        void loaded() {
            result.complete(VChunk.create(world, x, z));
        }
    }

    /** A load the server was asked for with a chunk request. */
    private static final class Load {
        final ChunkLoads loads;
        final Request request;
        /** Asked for again after the server ended it without the chunk. */
        final boolean again;
        /** The server's id of the chunk request (the global owner). */
        long id;

        Load(ChunkLoads loads, Request request, boolean again) {
            this.loads = loads;
            this.request = request;
            this.again = again;
        }
    }

    /** Runs when a chunk request ended: on its world's owner, for an unloaded world on the global one. */
    private static final MemorySegment ENDED = Native.upcall(ChunkLoads.class, "ended", SoulScheduler.Fn.TaskFn);
    /** The open chunk requests of every world by the token the server hands back. */
    private static final Map<Long, Load> OPEN = new ConcurrentHashMap<>();

    private static final AtomicLong TOKENS = new AtomicLong();

    private record StateCheck(VWorld world, int x, int z, CompletableFuture<ChunkGenerationState> result) {}

    private final int world;
    private final long handle;
    private final ConcurrentLinkedQueue<Request> inbox = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<StateCheck> checks = new ConcurrentLinkedQueue<>();
    /** The loads whose chunk requests ended, for the global owner. */
    private final ConcurrentLinkedQueue<Load> ended = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean scheduled = new AtomicBoolean();
    /** Whether {@link #poll} runs in the next tick (the global owner). */
    private boolean polling;
    /** Chunks waiting for their ticket's load with the callbacks to run (the global owner, or the world while it ticks). */
    private final Map<Long, List<Request>> waiting = new HashMap<>();
    /** Chunks with plugin tickets and the plugins holding them (the global owner, or the world while it ticks). */
    private final Map<Long, Set<org.bukkit.plugin.Plugin>> pluginTickets = new HashMap<>();

    private ChunkLoads(VWorld world) {
        this.world = world.id;
        this.handle = world.handle;
    }

    private static ChunkLoads of(VWorld world) {
        return WORLDS.computeIfAbsent(world.handle, h -> new ChunkLoads(world));
    }

    /** The server unloaded a world: its tickets went with it. */
    static void forget(VWorld world) {
        WORLDS.remove(world.handle);
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    static CompletableFuture<org.bukkit.Chunk> request(VWorld world, int x, int z, boolean generate) {
        var result = new CompletableFuture<org.bukkit.Chunk>();
        enqueue(world, x, z, generate, result);
        return result;
    }

    static void callback(
            VWorld world,
            int x,
            int z,
            boolean generate,
            java.util.function.Consumer<? super org.bukkit.Chunk> callback) {
        var result = new CompletableFuture<org.bukkit.Chunk>();
        result.thenAccept(callback).exceptionally(e -> {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "Chunk load or callback failed at " + x + ", " + z, e);
            return null;
        });
        enqueue(world, x, z, generate, result);
    }

    static void enqueue(VWorld world, int x, int z, boolean generate, CompletableFuture<org.bukkit.Chunk> result) {
        ChunkLoads loads = of(world);
        loads.inbox.add(new Request(world, x, z, generate, result));
        loads.schedule();
    }

    /**
     * A plugin adds (or removes) its ticket on a chunk: true when the plugin's ticket was added
     * (removed), false when it already held one (held none) or the server refuses it. The
     * layer's server ticket stays while any plugin holds one.
     */
    static boolean pluginTicket(VWorld world, int x, int z, org.bukkit.plugin.Plugin plugin, boolean add) {
        // as Paper: adding checks its argument, removing dereferences it
        if (plugin == null && add) {
            throw new IllegalArgumentException("null plugin");
        }
        java.util.Objects.requireNonNull(plugin, "plugin");
        ChunkLoads loads = of(world);
        long key = key(x, z);
        Set<org.bukkit.plugin.Plugin> holders = loads.pluginTickets.get(key);
        if (add) {
            if (holders != null) {
                return holders.add(plugin);
            }
            if (!loads.waiting.containsKey(key) && ticket(world.id, x, z, true) != SoulCore.STATUS_OK) {
                return false;
            }
            holders = new HashSet<>(2);
            holders.add(plugin);
            loads.pluginTickets.put(key, holders);
            // As on Paper the chunk is there when the call returns; where an event cannot wait for
            // it, the ticket loads it.
            if (!world.isChunkLoaded(x, z)) NativeAccess.loadChunk(world.id, x, z);
            return true;
        }
        if (!loads.release(key, holders, plugin)) return false;
        if (holders.isEmpty()) loads.pluginTickets.remove(key);
        return true;
    }

    private boolean release(long key, Set<org.bukkit.plugin.Plugin> holders, org.bukkit.plugin.Plugin plugin) {
        if (holders == null || !holders.contains(plugin)) return false;
        if (holders.size() == 1
                && !waiting.containsKey(key)
                && ticket(world, (int) (key >> 32), (int) key, false) != SoulCore.STATUS_OK) {
            return false;
        }
        return holders.remove(plugin);
    }

    /** The plugins holding a ticket on a chunk. */
    static Set<org.bukkit.plugin.Plugin> pluginTickets(VWorld world, int x, int z) {
        Set<org.bukkit.plugin.Plugin> holders = of(world).pluginTickets.get(key(x, z));
        return holders == null ? Set.of() : Set.copyOf(holders);
    }

    /** The chunks of a world each plugin holds a ticket on, as Paper's {@code World.getPluginChunkTickets}. */
    static Map<org.bukkit.plugin.Plugin, java.util.Collection<org.bukkit.Chunk>> pluginTickets(VWorld world) {
        Map<org.bukkit.plugin.Plugin, java.util.Collection<org.bukkit.Chunk>> out = new HashMap<>();
        for (var e : of(world).pluginTickets.entrySet()) {
            org.bukkit.Chunk chunk = VChunk.create(world, (int) (e.getKey() >> 32), (int) (long) e.getKey());
            for (org.bukkit.plugin.Plugin p : e.getValue()) {
                out.computeIfAbsent(p, k -> new ArrayList<>()).add(chunk);
            }
        }
        return out;
    }

    /** Removes every ticket a plugin holds in a world (all worlds for {@code world == null}), as when it is disabled. */
    static void dropPlugin(VWorld world, org.bukkit.plugin.Plugin plugin) {
        for (ChunkLoads loads : WORLDS.values()) {
            // Tickets of an unloaded world went with it.
            if ((world != null && loads.handle != world.handle) || WorldApi.gone(loads.handle)) {
                continue;
            }
            for (Iterator<Map.Entry<Long, Set<org.bukkit.plugin.Plugin>>> it =
                            loads.pluginTickets.entrySet().iterator();
                    it.hasNext(); ) {
                var e = it.next();
                if (e.getValue().contains(plugin)) {
                    if (!loads.release(e.getKey(), e.getValue(), plugin)) {
                        throw new IllegalStateException("Cannot release plugin chunk ticket");
                    }
                    if (e.getValue().isEmpty()) it.remove();
                }
            }
        }
    }

    /** The ticks a chunk stays loaded after a plugin loaded it: Paper's {@code plugin-loaded-chunk-timeout}. */
    private static final int KEPT_TICKS = 600;

    /** A plugin loaded the chunk ({@code World.loadChunk}): nothing else has to keep it for a while. */
    static void keep(VWorld world, int x, int z) {
        if (SoulChunks.hostMinor() < 13 || !Ctx.mine()) return;
        Native.scratch();
        int status = SoulChunks.keep_loaded(Ctx.current(), Api.world(world.id), x, z, KEPT_TICKS);
        if (status == SoulCore.STATUS_WRONG_OWNER) {
            // An event that only reads its world: once it is over.
            Layer.server.scheduler.onMain(() -> {
                Native.scratch();
                SoulChunks.keep_loaded(Ctx.current(), Api.world(world.id), x, z, KEPT_TICKS);
            });
        }
    }

    private static int ticket(int world, int x, int z, boolean add) {
        Native.scratch();
        return SoulChunks.set_ticket(Ctx.current(), Api.world(world), x, z, add ? 1 : 0);
    }

    /** Asks for {@link #pump} as soon as the server is between ticks. */
    private void schedule() {
        if (scheduled.compareAndSet(false, true)) {
            try {
                ((VServer) org.bukkit.Bukkit.getServer()).scheduler.betweenTicks(this::pump);
            } catch (RuntimeException e) {
                scheduled.set(false);
                failNew(e);
            }
        }
    }

    /** Looks for the chunks loaded by tickets in the next tick. */
    private void schedulePoll() {
        if (polling || waiting.isEmpty()) return;
        try {
            ((VServer) org.bukkit.Bukkit.getServer()).scheduler.onMain(this::poll);
            polling = true;
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void failNew(RuntimeException e) {
        for (Request r; (r = inbox.poll()) != null; ) r.result.completeExceptionally(e);
        for (StateCheck c; (c = checks.poll()) != null; ) c.result.completeExceptionally(e);
    }

    /** Ends every load that waits. */
    private void fail(RuntimeException e) {
        List<List<Request>> ended = new ArrayList<>(waiting.values());
        waiting.clear();
        for (List<Request> requests : ended) {
            for (Request r : requests) r.result.completeExceptionally(e);
        }
        for (Load l; (l = this.ended.poll()) != null; ) l.request.result.completeExceptionally(e);
        failNew(e);
    }

    /** Whether the world is still loaded; ends every load that waits when it is not. */
    private boolean present() {
        if (!WorldApi.gone(handle)) return true;
        fail(new IllegalStateException("The world was unloaded"));
        return false;
    }

    /**
     * Runs on the global owner between ticks after loads were asked for or ended: the callbacks
     * of the ended ones, then the start of the new ones.
     */
    private void pump() {
        scheduled.set(false);
        if (!present()) return;
        for (Load l; (l = ended.poll()) != null; ) finish(l);
        for (StateCheck c; (c = checks.poll()) != null; ) {
            try {
                check(c);
            } catch (RuntimeException e) {
                c.result.completeExceptionally(e);
            }
        }
        for (Request r; (r = inbox.poll()) != null; ) {
            if (r.result.isDone()) continue;
            try {
                start(r);
            } catch (RuntimeException e) {
                r.result.completeExceptionally(e);
            }
        }
        schedulePoll();
    }

    /** Runs on the global owner once per tick while tickets load chunks. */
    private void poll() {
        polling = false;
        if (!present()) return;
        finishLoaded();
        if (!waiting.isEmpty()) {
            // Asking again for a chunk this layer already holds changes nothing but tells an
            // empty server that chunk work is going on, so it does not pause meanwhile.
            long key = waiting.keySet().iterator().next();
            ticket(world, (int) (key >> 32), (int) key, true);
        }
        schedulePoll();
    }

    /** Starts a load; done at once for a loaded chunk. */
    private void start(Request r) {
        if (loaded(r.x, r.z)) {
            r.loaded();
        } else if (!ask(r, false)) {
            startWithTicket(r);
        }
    }

    /** Asks the server for a chunk and holds it from its load on; false when it refuses. */
    private boolean ask(Request r, boolean again) {
        if (SoulChunks.hostMinor() < 8 || SoulScheduler.hostMinor() < 1) return false;
        Load load = new Load(this, r, again);
        long token = TOKENS.incrementAndGet();
        OPEN.put(token, load);
        int status = SoulCore.STATUS_UNSUPPORTED;
        try {
            var s = Native.scratch();
            MemorySegment spec = s.alloc(SoulChunks.ChunkRequestSpec.SIZE);
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulChunks.ChunkRequestSpec.size, (int) SoulChunks.ChunkRequestSpec.SIZE);
            spec.set(ADDRESS, SoulChunks.ChunkRequestSpec.run, ENDED);
            spec.set(ADDRESS, SoulChunks.ChunkRequestSpec.user, MemorySegment.ofAddress(token));
            MemorySegment out = s.alloc(8);
            int flags = SoulChunks.CHUNK_REQUEST_FLAG_HOLD | (r.generate ? SoulChunks.CHUNK_REQUEST_FLAG_GENERATE : 0);
            status = SoulChunks.request(Native.plugin, s.world(handle), r.x, r.z, flags, spec, out);
            load.id = out.get(JAVA_LONG, 0);
        } finally {
            if (status != SoulCore.STATUS_OK) OPEN.remove(token);
        }
        return status == SoulCore.STATUS_OK;
    }

    /** A chunk request ended: {@link #pump} goes on with its load. */
    private static int ended(MemorySegment user, MemorySegment ctx) {
        Load load = OPEN.remove(user.address());
        if (load != null) {
            load.loads.ended.add(load);
            load.loads.schedule();
        }
        return SoulCore.STATUS_OK;
    }

    /**
     * Runs the callback of a load whose chunk request ended, then lets go of the chunk. A chunk
     * that is not there was never generated, unless the load would have done that: then the
     * server could not load it, or took its world out and had to keep it, so it is asked for once
     * more.
     */
    private void finish(Load l) {
        Request r = l.request;
        try {
            if (loaded(r.x, r.z)) {
                r.loaded();
            } else if (!r.generate) {
                r.result.complete(null);
            } else if (l.again || !ask(r, true)) {
                throw new IllegalStateException("Chunk load failed at " + r.x + ", " + r.z);
            }
        } catch (RuntimeException e) {
            r.result.completeExceptionally(e);
        } finally {
            SoulChunks.release(Native.plugin, l.id, 0);
        }
    }

    /** Starts a load with a ticket; done at once on a server without tickets. */
    private void startWithTicket(Request r) {
        long key = key(r.x, r.z);
        if (!r.generate && !r.world.isChunkGenerated(r.x, r.z)) {
            r.result.complete(null);
            return;
        }
        List<Request> callbacks = waiting.get(key);
        if (callbacks != null) {
            callbacks.add(r);
            return;
        }
        boolean ticketed;
        try {
            ticketed = pluginTickets.containsKey(key) || ticket(world, r.x, r.z, true) == SoulCore.STATUS_OK;
        } catch (UnsupportedOperationException e) {
            ticketed = false;
        }
        if (!ticketed) {
            if (!NativeAccess.loadChunk(world, r.x, r.z) || !loaded(r.x, r.z)) {
                throw new IllegalStateException("Chunk load failed at " + r.x + ", " + r.z);
            }
            r.loaded();
            return;
        }
        callbacks = new ArrayList<>(1);
        callbacks.add(r);
        waiting.put(key, callbacks);
    }

    /** Runs the callbacks of the chunks that are loaded now and lets their tickets go. */
    private void finishLoaded() {
        for (Iterator<Map.Entry<Long, List<Request>>> it = waiting.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            long key = entry.getKey();
            int x = (int) (key >> 32);
            int z = (int) key;
            List<Request> requests = entry.getValue();
            try {
                if (!requests.isEmpty() && !loaded(x, z)) continue;
                for (Request r : requests) r.loaded();
            } catch (RuntimeException e) {
                for (Request r : requests) r.result.completeExceptionally(e);
            }
            requests.clear();
            if (pluginTickets.containsKey(key) || ticket(world, x, z, false) == SoulCore.STATUS_OK) it.remove();
        }
    }

    private boolean loaded(int x, int z) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulChunks.state(Ctx.current(), Api.world(world), x, z, out), "Chunk state");
        return out.get(JAVA_INT, 0) != SoulChunks.CHUNK_STATE_UNLOADED;
    }

    /**
     * Paper's chunk generation state: generated for a full chunk (loaded, or saved full),
     * partial for one saved during its generation, not generated for one never saved. Read from
     * the chunk's saved record off the world's thread, in either world format.
     */
    static CompletableFuture<ChunkGenerationState> generationState(VWorld world, int x, int z) {
        var result = new CompletableFuture<ChunkGenerationState>();
        ChunkLoads loads = of(world);
        loads.checks.add(new StateCheck(world, x, z, result));
        loads.schedule();
        return result;
    }

    private void check(StateCheck c) {
        if (loaded(c.x, c.z)) {
            c.result.complete(ChunkGenerationState.GENERATED);
            return;
        }
        read(c.world, c.x, c.z, ChunkLoads::state, c.result);
    }

    static <T> void read(
            VWorld world, int x, int z, java.util.function.Function<byte[], T> decode, CompletableFuture<T> result) {
        try {
            long handle = NativeAccess.chunkCapture(world, x, z);
            CHUNK_READS.execute(() -> {
                try {
                    result.complete(decode.apply(NativeAccess.chunkCaptureNbt(handle)));
                } catch (RuntimeException | Error e) {
                    result.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
    }

    /** {@link #generationState} for a caller that waits: on the world's owner it reads the record itself. */
    static ChunkGenerationState generationStateNow(VWorld world, int x, int z) {
        if (world.isChunkLoaded(x, z)) return ChunkGenerationState.GENERATED;
        var result = new CompletableFuture<ChunkGenerationState>();
        read(world, x, z, ChunkLoads::state, result);
        return result.join();
    }

    static long inhabitedTime(VWorld world, int x, int z) {
        var result = new CompletableFuture<Long>();
        read(world, x, z, ChunkLoads::inhabitedTime, result);
        return result.join();
    }

    private static long inhabitedTime(byte[] nbt) {
        if (nbt == null) return 0L;
        try {
            return topLevelLong(new DataInputStream(new ByteArrayInputStream(nbt)), "InhabitedTime");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The required long entry of the root compound. */
    private static long topLevelLong(DataInputStream in, String name) throws IOException {
        if (in.readByte() != 10) {
            throw new IOException("Invalid chunk root");
        }
        in.skipNBytes(in.readUnsignedShort());
        for (int type; (type = in.readByte()) != 0; ) {
            String key = in.readUTF();
            if (type == 4 && key.equals(name)) {
                return in.readLong();
            }
            skip(in, type);
        }
        throw new IOException("Missing " + name);
    }

    /** The state of a saved chunk record (Vanilla's chunk NBT; null when never saved). */
    private static ChunkGenerationState state(byte[] nbt) {
        if (nbt == null) {
            return ChunkGenerationState.NOT_GENERATED;
        }
        String status;
        try {
            status = chunkStatus(new DataInputStream(new ByteArrayInputStream(nbt)));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return switch (status.startsWith("minecraft:") ? status.substring(10) : status) {
            case "full" -> ChunkGenerationState.GENERATED;
            case "empty",
                    "structure_starts",
                    "structure_references",
                    "noise_biomes",
                    "biomes",
                    "terrain",
                    "features",
                    "initialize_light",
                    "light",
                    "spawn" -> ChunkGenerationState.PARTIAL;
            default -> throw new IllegalStateException("Unknown chunk status " + status);
        };
    }

    private static String chunkStatus(DataInputStream in) throws IOException {
        if (in.readByte() != 10) throw new IOException("Invalid chunk root");
        in.skipNBytes(in.readUnsignedShort());
        String legacy = null;
        for (int type; (type = in.readByte()) != 0; ) {
            String key = in.readUTF();
            if (key.equals("status")) {
                if (type != 8) throw new IOException("Invalid chunk status");
                return in.readUTF();
            }
            if (type == 8 && key.equals("Status")) legacy = in.readUTF();
            else skip(in, type);
        }
        if (legacy == null) throw new IOException("Missing chunk status");
        return legacy;
    }

    /** Skips the payload of a binary NBT tag. */
    private static void skip(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1 -> in.skipNBytes(1);
            case 2 -> in.skipNBytes(2);
            case 3, 5 -> in.skipNBytes(4);
            case 4, 6 -> in.skipNBytes(8);
            case 7 -> in.skipNBytes(in.readInt());
            case 8 -> in.skipNBytes(in.readUnsignedShort());
            case 9 -> {
                int element = in.readByte();
                for (int i = in.readInt(); i > 0; i--) {
                    skip(in, element);
                }
            }
            case 10 -> {
                for (int t; (t = in.readByte()) != 0; ) {
                    in.skipNBytes(in.readUnsignedShort());
                    skip(in, t);
                }
            }
            case 11 -> in.skipNBytes(4L * in.readInt());
            case 12 -> in.skipNBytes(8L * in.readInt());
            default -> throw new IOException("Unknown NBT tag " + type);
        }
    }
}
