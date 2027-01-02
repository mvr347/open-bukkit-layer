// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.openbukkit.abi.SoulCore;

/**
 * Access to the host: the function table, the plugin id, linking of downcalls and upcalls, and
 * helpers for the ABI's strings and UUIDs.
 */
public final class Native {
    private Native() {}

    public static final Linker LINKER = Linker.nativeLinker();
    /** The host's root table ({@code HostRoot}); empty without a host (tests). */
    public static MemorySegment host = MemorySegment.NULL;
    /** This plugin's id. */
    public static int plugin;
    /** How often the Java plugin was loaded: 1 at the start, more after the server reloaded it. */
    public static int loads;
    /**
     * The read epoch: advanced by every host call that may change a world or call back into
     * plugins (all but the read-only ones) and by every callback into the plugin.
     * A value read from the host stays valid while the epoch is unchanged (one call into the
     * plugin at a time). Only the {@linkplain #owns owning} thread advances it and may rely on it.
     */
    public static long epoch;
    /**
     * The id of the thread running the plugin's current serialized callback, 0 outside one ({@link
     * #own}). Threads that run code of the plugin outside its lock (concurrent packet listeners,
     * async tasks) neither advance nor use {@link #epoch}. An id, not the thread: every callback
     * writes it twice, and an object in a static field costs the collector's write barrier.
     */
    private static volatile long owner;

    private static final VarHandle OWNER;

    static {
        try {
            OWNER = MethodHandles.lookup().findStaticVarHandle(Native.class, "owner", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * This thread runs the current callback, or with false, no thread does. A release store: a
     * thread only asks whether the owner is itself ({@link #owns}), and always sees its own writes.
     */
    public static void own(boolean on) {
        OWNER.setRelease(on ? Thread.currentThread().threadId() : 0L);
    }

    /** Whether this thread runs the current callback. */
    public static boolean owns() {
        return owns(Thread.currentThread());
    }

    /** Whether {@code thread} runs the current callback. */
    static boolean owns(Thread thread) {
        return owner == thread.threadId();
    }

    /** Address of a native function {@code int noop(int)} (measurements). */
    public static long noop;
    /** Address of {@code u64 upcall_loop(fn(int) -> int, u64 n)} (measurements). */
    public static long upcallLoop;
    /**
     * Address of {@code i64 resident(usize start, usize len)} (resident.rs): how many bytes of a
     * page-aligned address range are in memory, -1 when the system does not tell.
     */
    public static long resident;
    /**
     * {@code mark_native_thread()} of the native library (thread_exit.rs), called once per thread
     * on its first upcall: on Windows the thread then leaves the JVM before it ends, outside the
     * system's loader lock. Null before {@link Boot#load} linked it.
     */
    private static volatile MethodHandle markThread;

    /** Links {@link #markThread} to the native function at {@code fn}. */
    static void linkMarkThread(MemorySegment fn) {
        markThread = LINKER.downcallHandle(fn, FunctionDescriptor.ofVoid());
    }

    /** Advances {@link #epoch} on the {@linkplain #owns owning} thread (a host call starts or ended). */
    public static void bump() {
        if (owns()) {
            epoch++;
        }
    }

    static void init(long table, int id, long calls) {
        MemorySegment head = MemorySegment.ofAddress(table).reinterpret(4);
        long size = Integer.toUnsignedLong(head.get(JAVA_INT, 0));
        host = MemorySegment.ofAddress(table).reinterpret(size);
        plugin = id;
    }

    private static final class Root {
        static final MethodHandle INTERFACE = LINKER.downcallHandle(
                host.get(ADDRESS, SoulCore.HostRoot.interface_),
                FunctionDescriptor.of(ADDRESS, JAVA_INT, SoulCore.Str.LAYOUT, JAVA_SHORT, JAVA_SHORT, ADDRESS));
        static final MethodHandle LOG = LINKER.downcallHandle(
                host.get(ADDRESS, SoulCore.HostRoot.log),
                FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT));
        static final MethodHandle LAST_ERROR = LINKER.downcallHandle(
                host.get(ADDRESS, SoulCore.HostRoot.last_error), FunctionDescriptor.of(JAVA_INT, ADDRESS));
    }

    /**
     * The table of interface {@code name} with at least {@code minor}, sized by its {@code size}
     * field; {@link MemorySegment#NULL} when the server has none (or there is no host).
     */
    public static MemorySegment table(String name, int major, int minor) {
        return lookup(name, major, minor, null);
    }

    private static MemorySegment lookup(String name, int major, int minor, int[] minorOut) {
        if (host.byteSize() == 0) {
            return MemorySegment.NULL;
        }
        try (Arena arena = Arena.ofConfined()) {
            byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
            MemorySegment data = arena.allocate(bytes.length);
            MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
            MemorySegment str = arena.allocate(SoulCore.Str.LAYOUT);
            str.set(ADDRESS, SoulCore.Str.ptr, data);
            str.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            MemorySegment found = arena.allocate(JAVA_SHORT);
            MemorySegment table =
                    (MemorySegment) Root.INTERFACE.invokeExact(plugin, str, (short) major, (short) minor, found);
            if (table.equals(MemorySegment.NULL)) {
                return MemorySegment.NULL;
            }
            if (minorOut != null) {
                minorOut[0] = Short.toUnsignedInt(found.get(JAVA_SHORT, 0));
            }
            long size = Integer.toUnsignedLong(table.reinterpret(4).get(JAVA_INT, 0));
            return table.reinterpret(size);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** The server's minor version of interface {@code name}; -1 when it has none. */
    public static int minor(String name, int major) {
        int[] minor = {-1};
        lookup(name, major, 0, minor);
        return minor[0];
    }

    /**
     * Links the function {@code name} ({@code players.load_data}) at {@code offset} of an
     * interface table; a function the server's table does not have (or a missing table) throws
     * when it is called, naming it.
     */
    public static MethodHandle link(
            MemorySegment table, String name, long offset, FunctionDescriptor descriptor, boolean critical) {
        if (offset + 8 > table.byteSize()) {
            MethodHandle fail = MethodHandles.throwException(
                    descriptor.toMethodType().returnType(), UnsupportedOperationException.class);
            fail = MethodHandles.foldArguments(
                    fail,
                    MethodHandles.constant(
                            UnsupportedOperationException.class,
                            new UnsupportedOperationException("this server does not support " + name
                                    + " (its plugin API is older than the layer's)")));
            return MethodHandles.dropArguments(
                    fail, 0, descriptor.toMethodType().parameterList());
        }
        MemorySegment fn = table.get(ADDRESS, offset);
        return critical
                ? LINKER.downcallHandle(fn, descriptor, Linker.Option.critical(false))
                : LINKER.downcallHandle(fn, descriptor);
    }

    /** The message of this thread's last failed host call, or null. */
    public static String lastError() {
        if (host.byteSize() == 0) {
            return null;
        }
        return readString(buf -> {
            try {
                return (int) Root.LAST_ERROR.invokeExact(buf);
            } catch (Throwable t) {
                throw rethrow(t);
            }
        });
    }

    /** An upcall stub for {@code target}; it lives as long as the JVM. */
    public static MemorySegment upcall(MethodHandle target, FunctionDescriptor descriptor) {
        return LINKER.upcallStub(guarded(target), descriptor, Arena.global());
    }

    /**
     * {@code target} inside {@link Scratch#enter}/{@link Scratch#leave}: what the host's call in
     * progress still reads from the scratch memory (its arguments, a list sink) stays out of reach
     * of the scratch the upcall uses, also when it starts its own calls with {@link #scratch()}.
     */
    private static MethodHandle guarded(MethodHandle target) {
        try {
            var lookup = MethodHandles.lookup();
            MethodHandle enter = lookup.findStatic(Native.class, "enterUpcall", MethodType.methodType(long.class));
            MethodHandle leave =
                    lookup.findStatic(Native.class, "leaveUpcall", MethodType.methodType(void.class, long.class));
            Class<?> r = target.type().returnType();
            MethodHandle cleanup = r == void.class
                    ? MethodHandles.dropArguments(leave, 0, Throwable.class)
                    : MethodHandles.foldArguments(
                            MethodHandles.dropArguments(
                                    MethodHandles.dropArguments(MethodHandles.identity(r), 0, Throwable.class),
                                    2,
                                    long.class),
                            2,
                            leave);
            MethodHandle body = MethodHandles.tryFinally(MethodHandles.dropArguments(target, 0, long.class), cleanup);
            return MethodHandles.foldArguments(body, enter);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long enterUpcall() {
        Scratch scratch = mine();
        if (!scratch.marked) {
            markThread(scratch);
        }
        return scratch.enter();
    }

    /** The thread's first upcall: {@link #markThread}. */
    private static void markThread(Scratch scratch) {
        MethodHandle mark = markThread;
        if (mark == null) {
            return;
        }
        scratch.marked = true;
        try {
            mark.invokeExact();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Whether the calling thread is one of the host's (it called Java code), not one Java started. */
    public static boolean hostThread() {
        return mine().marked;
    }

    private static void leaveUpcall(long saved) {
        mine().leave(saved);
    }

    /**
     * Runs {@code body}, which makes host calls of its own, while the caller already prepared the
     * arguments of its call: they stay as they are.
     */
    public static void nested(Runnable body) {
        Scratch scratch = mine();
        long saved = scratch.enter();
        Consumer<MemorySegment> each = scratch.each;
        try {
            body.run();
        } finally {
            scratch.each = each;
            scratch.leave(saved);
            SINK.get().reset();
        }
    }

    /**
     * A stub of {@link #upcall(Class, String, FunctionDescriptor)} and the call site it calls;
     * {@code own}: of a class of this library, which is never loaded anew.
     */
    private record Site(MutableCallSite site, MemorySegment stub, boolean own) {}

    /** The stubs by owner class name, method name and type. */
    private static final Map<String, Site> SITES = new ConcurrentHashMap<>();

    /**
     * An upcall stub for the static method {@code name} of {@code owner}. The stub stays the same
     * for a class and method of that name: when the Java plugin is loaded anew it calls the new
     * class's method, so pointers the host still holds stay valid and the old classes can go.
     */
    public static MemorySegment upcall(Class<?> owner, String name, FunctionDescriptor descriptor) {
        MethodType type = descriptor.toMethodType();
        MethodHandle target;
        try {
            target =
                    MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findStatic(owner, name, type);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(e);
        }
        Site site = SITES.computeIfAbsent(owner.getName() + "#" + name + type.toMethodDescriptorString(), k -> {
            MutableCallSite cs = new MutableCallSite(MethodHandles.empty(type));
            return new Site(
                    cs,
                    LINKER.upcallStub(guarded(cs.dynamicInvoker()), descriptor, Arena.global()),
                    owner.getClassLoader() == Native.class.getClassLoader());
        });
        site.site.setTarget(target);
        MutableCallSite.syncAll(new MutableCallSite[] {site.site});
        return site.stub;
    }

    /**
     * Points every stub of {@link #upcall(Class, String, FunctionDescriptor)} at a method that
     * does nothing and returns zero, before the Java plugin's classes are dropped: a call the
     * host still makes then reaches none of them.
     */
    static void releaseUpcalls() {
        MutableCallSite[] sites =
                SITES.values().stream().filter(s -> !s.own).map(Site::site).toArray(MutableCallSite[]::new);
        for (MutableCallSite site : sites) {
            site.setTarget(MethodHandles.empty(site.type()));
        }
        MutableCallSite.syncAll(sites);
    }

    public static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) {
            return r;
        }
        if (t instanceof Error e) {
            throw e;
        }
        return new RuntimeException(t);
    }

    public static String trace(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        return w.toString();
    }

    // ----- Scratch memory: one reusable buffer per thread, reset by every call that uses it.

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    /** The scratch asked for last, to skip the thread-local lookup while one thread calls the host. */
    private static Scratch lastScratch;

    /**
     * The calling thread's scratch memory. A {@link java.util.concurrent.ForkJoinPool} worker (what
     * {@code CompletableFuture.supplyAsync} runs on) never comes from {@link #lastScratch}: the common
     * pool clears its thread-locals after each task, so the same call would get another scratch as soon
     * as another thread called the host in between, and a list result would lose its elements.
     */
    private static Scratch mine() {
        Scratch s = lastScratch;
        Thread t = Thread.currentThread();
        if (s == null || s.thread != t) {
            s = SCRATCH.get();
            // Not at every miss: the network's threads and the worlds' threads call at the same time, and
            // a field they all write costs each of them more than the thread-local lookup it saves.
            if ((++s.missed & 63) == 1 && !(t instanceof java.util.concurrent.ForkJoinWorkerThread)) {
                lastScratch = s;
            }
        }
        return s;
    }

    /**
     * Debug and test runs ({@code -ea} or {@code -Dopenbukkit.abi.checks=true}): every scratch
     * allocation is filled with {@link #POISON}, so a field read that the host did not write (past
     * the end of its record, #809) answers the same visible garbage every time instead of whatever
     * an earlier call left there.
     */
    public static final boolean CHECKS =
            Boolean.getBoolean("openbukkit.abi.checks") || Native.class.desiredAssertionStatus();
    /** The byte unwritten scratch memory holds in {@link #CHECKS} runs. */
    public static final byte POISON = (byte) 0xA5;

    private static final int LARGE = 1024 * 1024;

    /** Per-thread scratch memory for arguments and results of one host call. */
    public static final class Scratch {
        private static final int INITIAL = 64 * 1024;
        private final Thread thread = Thread.currentThread();
        /** Gets the elements of the list result in progress ({@link #forEach}). */
        private Consumer<MemorySegment> each;

        private MemorySegment buf = Arena.ofAuto().allocate(INITIAL, 16);
        // ABI records hold raw addresses. Keep earlier buffers alive through nested callbacks.
        private ArrayList<MemorySegment> retained;
        private boolean largeUsed;
        private long at;
        /** Where {@link #reset} starts: the end of what the host calls in progress still use. */
        private long floor;
        /** {@link #markThread} ran on this thread. */
        private boolean marked;
        /** How often {@link #mine} found another thread's scratch in {@link #lastScratch}. */
        private int missed;

        /** Starts a call: everything allocated by the previous one is reused. */
        public Scratch reset() {
            rewind();
            return this;
        }

        private void rewind() {
            at = floor;
            if (at == 0) {
                retained = null;
            }
        }

        /** An upcall starts: keeps everything allocated so far; returns what {@link #leave} needs. */
        long enter() {
            long saved = floor;
            floor = at;
            return saved;
        }

        /** The upcall ended: its allocations are free again. */
        void leave(long saved) {
            rewind();
            floor = saved;
        }

        public MemorySegment alloc(long size) {
            long start = (at + 15) & ~15L;
            if (start + size > buf.byteSize()) {
                if (at != 0) {
                    if (retained == null) {
                        retained = new ArrayList<>();
                    }
                    retained.add(buf);
                }
                buf = Arena.ofAuto().allocate(Math.max(buf.byteSize() * 2, start + size), 16);
                start = 0;
            }
            at = start + size;
            if (at > LARGE / 2) {
                largeUsed = true;
            }
            // abi-literal: a position in the scratch buffer, not in a record
            MemorySegment out = buf.asSlice(start, size);
            if (CHECKS) {
                out.fill(POISON);
            }
            return out;
        }

        /** A {@code Str} record by value. */
        public MemorySegment str(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            MemorySegment data = alloc(Math.max(bytes.length, 1));
            MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
            MemorySegment rec = alloc(SoulCore.Str.SIZE);
            rec.set(ADDRESS, SoulCore.Str.ptr, data);
            rec.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            return rec;
        }

        /** A {@code Uuid} record by value. */
        public MemorySegment uuid(UUID id) {
            MemorySegment rec = alloc(SoulCore.Uuid.SIZE);
            rec.set(JAVA_LONG, SoulCore.Uuid.hi, id.getMostSignificantBits());
            rec.set(JAVA_LONG, SoulCore.Uuid.lo, id.getLeastSignificantBits());
            return rec;
        }

        /** A {@code StrBuf} record with {@code cap} bytes. */
        public MemorySegment strBuf(long cap) {
            MemorySegment data = alloc(cap);
            MemorySegment rec = alloc(SoulCore.StrBuf.SIZE);
            rec.set(ADDRESS, SoulCore.StrBuf.ptr, data);
            rec.set(JAVA_LONG, SoulCore.StrBuf.cap, cap);
            rec.set(JAVA_LONG, SoulCore.StrBuf.len, 0);
            return rec;
        }

        /** A {@code Text} record: {@code text} in {@code format} ({@code SoulCore.text_format}). */
        public MemorySegment text(String text, int format) {
            MemorySegment str = str(text);
            MemorySegment rec = alloc(SoulCore.Text.SIZE);
            MemorySegment.copy(str, 0, rec, SoulCore.Text.text, SoulCore.Str.SIZE);
            rec.set(JAVA_INT, SoulCore.Text.format, format);
            return rec;
        }

        /** A {@code WorldHandle} record of a world handle packed by {@link Native#handle}. */
        public MemorySegment world(long handle) {
            MemorySegment rec = alloc(SoulCore.WorldHandle.SIZE);
            rec.set(JAVA_INT, SoulCore.WorldHandle.index, (int) handle);
            rec.set(JAVA_INT, SoulCore.WorldHandle.generation, (int) (handle >>> 32));
            return rec;
        }

        /** A {@code Vec3} record. */
        public MemorySegment vec3(double x, double y, double z) {
            MemorySegment rec = alloc(SoulCore.Vec3.SIZE);
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Vec3.x, x);
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Vec3.y, y);
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Vec3.z, z);
            return rec;
        }

        /** A {@code BlockPos} record. */
        public MemorySegment pos(int x, int y, int z) {
            MemorySegment rec = alloc(SoulCore.BlockPos.SIZE);
            // x and y in one write: a call that takes the position by value reads them as one,
            // which waits for two smaller writes to reach the memory (every platform is
            // little-endian).
            rec.set(JAVA_LONG, SoulCore.BlockPos.x, (long) y << 32 | x & 0xFFFFFFFFL);
            rec.set(JAVA_INT, SoulCore.BlockPos.z, z);
            return rec;
        }

        /** A {@code Location} record. */
        public MemorySegment location(long world, double x, double y, double z, float yaw, float pitch) {
            MemorySegment rec = alloc(SoulCore.Location.SIZE);
            rec.set(JAVA_INT, SoulCore.Location.world + SoulCore.WorldHandle.index, (int) world);
            rec.set(JAVA_INT, SoulCore.Location.world + SoulCore.WorldHandle.generation, (int) (world >>> 32));
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.x, x);
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.y, y);
            rec.set(ValueLayout.JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.z, z);
            rec.set(ValueLayout.JAVA_FLOAT, SoulCore.Location.yaw, yaw);
            rec.set(ValueLayout.JAVA_FLOAT, SoulCore.Location.pitch, pitch);
            return rec;
        }

        /** An {@code Items} record of {@code count} elements at {@code data}. */
        public MemorySegment items(MemorySegment data, long count) {
            MemorySegment rec = alloc(SoulCore.Items.SIZE);
            rec.set(ADDRESS, SoulCore.Items.ptr, data);
            rec.set(JAVA_LONG, SoulCore.Items.len, count);
            return rec;
        }
    }

    // ----- Byte sinks: the host writes results of unknown size through a callback.

    private static final class Sink extends ByteArrayOutputStream {
        boolean largeUsed;
        boolean read;

        void append(byte[] bytes) {
            write(bytes, 0, bytes.length);
            read = false;
            if (count > LARGE / 2) {
                largeUsed = true;
            }
        }

        void trim() {
            if (!largeUsed && (read || count == 0) && buf.length >= LARGE) {
                SINK.remove();
            }
            largeUsed = false;
        }
    }

    private static final ThreadLocal<Sink> SINK = ThreadLocal.withInitial(Sink::new);
    private static volatile MemorySegment sinkWrite;

    private static void sinkWrite(MemorySegment state, MemorySegment bytes) {
        long len = bytes.get(JAVA_LONG, SoulCore.Bytes.len);
        if (len > 0) {
            SINK.get()
                    .append(bytes.get(ADDRESS, SoulCore.Bytes.ptr)
                            .reinterpret(len)
                            .toArray(JAVA_BYTE));
        }
    }

    /** A {@code ByteSink} that collects into the calling thread's buffer ({@link #sunk}), emptied. */
    public static MemorySegment sink(Scratch s) {
        MemorySegment fn = sinkWrite;
        if (fn == null) {
            fn = upcall(Native.class, "sinkWrite", FunctionDescriptor.ofVoid(ADDRESS, SoulCore.Bytes.LAYOUT));
            sinkWrite = fn;
        }
        SINK.get().reset();
        MemorySegment rec = s.alloc(SoulCore.ByteSink.SIZE);
        rec.set(JAVA_INT, SoulCore.ByteSink.size, (int) SoulCore.ByteSink.SIZE);
        rec.set(ADDRESS, SoulCore.ByteSink.state, MemorySegment.NULL);
        rec.set(ADDRESS, SoulCore.ByteSink.write, fn);
        return rec;
    }

    /** What the host wrote into the calling thread's last {@link #sink}, as UTF-8 text. */
    public static String sunk() {
        Sink sink = SINK.get();
        sink.read = true;
        return sink.toString(StandardCharsets.UTF_8);
    }

    /** What the host wrote into the calling thread's last {@link #sink}, as bytes. */
    public static byte[] sunkBytes() {
        Sink sink = SINK.get();
        sink.read = true;
        return sink.toByteArray();
    }

    /** Between calls on the owner thread, after a whole idle interval without large requests. */
    public static void trimIdleBuffers() {
        Scratch s = mine();
        if (s.at != 0 || s.floor != 0) {
            return;
        }
        if (!s.largeUsed && s.buf.byteSize() >= LARGE) {
            s.buf = Arena.ofAuto().allocate(Scratch.INITIAL, 16);
        }
        s.largeUsed = false;
        SINK.get().trim();
    }

    /** The calling thread's scratch memory, reset. */
    public static Scratch scratch() {
        return mine().reset();
    }

    /**
     * The calling thread's scratch memory as it is: for a helper that may run while its caller's
     * arguments live in the scratch (its allocations come after theirs).
     */
    public static Scratch scratchKept() {
        return mine();
    }

    /** Reads a {@code Str} record. */
    public static String string(MemorySegment str) {
        long len = str.get(JAVA_LONG, SoulCore.Str.len);
        if (len == 0) {
            return "";
        }
        MemorySegment data = str.get(ADDRESS, SoulCore.Str.ptr).reinterpret(len);
        return new String(data.toArray(JAVA_BYTE), StandardCharsets.UTF_8);
    }

    /** Reads a {@code StrBuf} filled by the host; null when it was too small. */
    public static String string(MemorySegment strBuf, boolean exact) {
        long len = strBuf.get(JAVA_LONG, SoulCore.StrBuf.len);
        long cap = strBuf.get(JAVA_LONG, SoulCore.StrBuf.cap);
        if (len > cap) {
            return null;
        }
        MemorySegment data = strBuf.get(ADDRESS, SoulCore.StrBuf.ptr).reinterpret(len);
        return new String(data.toArray(JAVA_BYTE), StandardCharsets.UTF_8);
    }

    /** Reads a {@code Uuid} record. */
    public static UUID uuid(MemorySegment rec) {
        return new UUID(rec.get(JAVA_LONG, SoulCore.Uuid.hi), rec.get(JAVA_LONG, SoulCore.Uuid.lo));
    }

    /** The plugin id the layer's own lines carry ({@code [openbukkit] …}). */
    public static final String ID = "openbukkit";

    /**
     * Whether the host logs the messages as they are (ABI 1.3, {@code plugin_flag.NAMED_LOG}, set
     * in the plugin info): then the layer names every line's source itself; older hosts put
     * {@code [openbukkit] } in front of every message. Only with a host ({@link #host} set).
     */
    private static boolean namedLog() {
        return host.get(JAVA_SHORT, SoulCore.HostRoot.abi_minor) >= 3;
    }

    /** Logs one of the layer's own lines through the host ({@code [openbukkit] …}). */
    public static void log(int level, String message) {
        log(level, ID, message);
    }

    /**
     * Logs a line of {@code source} through the host, as Paper's console shows it: {@code [source]
     * message}, or the bare message for an empty source (Minecraft's and the console's lines).
     */
    public static void log(int level, String source, String message) {
        if (host.byteSize() == 0) {
            System.err.println(message);
            return;
        }
        String text;
        if (source.isEmpty() || (!namedLog() && source.equals(ID))) {
            text = message;
        } else {
            text = "[" + source + "] " + message;
        }
        try {
            Root.LOG.invokeExact(plugin, level, scratch().str(text));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Packs a world handle record into a long (index in the low half, generation in the high one). */
    public static long handle(MemorySegment rec, long offset) {
        return Integer.toUnsignedLong(rec.get(JAVA_INT, offset + SoulCore.WorldHandle.index))
                | (Integer.toUnsignedLong(rec.get(JAVA_INT, offset + SoulCore.WorldHandle.generation)) << 32);
    }

    /** The world index of a packed world handle. */
    public static int index(long handle) {
        return (int) handle;
    }

    /**
     * Reads a string result: {@code call} gets a {@code StrBuf} and returns a status; a buffer
     * that was too small grows to the size the host asks for. Null on failure.
     */
    public static String readString(Function<MemorySegment, Integer> call) {
        return readString(256, call);
    }

    /** {@link #readString(Function)} with a first buffer of {@code cap} bytes. */
    public static String readString(long cap, Function<MemorySegment, Integer> call) {
        Scratch s = scratchKept();
        MemorySegment buf = s.strBuf(cap);
        int status = call.apply(buf);
        // The value can grow between two calls of another thread than its world's.
        while (status == SoulCore.STATUS_BUFFER_TOO_SMALL
                && buf.get(JAVA_LONG, SoulCore.StrBuf.len) > buf.get(JAVA_LONG, SoulCore.StrBuf.cap)) {
            buf = s.strBuf(buf.get(JAVA_LONG, SoulCore.StrBuf.len) + 64);
            status = call.apply(buf);
        }
        return status == SoulCore.STATUS_OK ? string(buf, true) : null;
    }

    // ----- List sinks: the host pushes the elements of a list result one after another.

    private static volatile MemorySegment eachPush;

    private static void eachPush(MemorySegment state, MemorySegment item) {
        Consumer<MemorySegment> f = mine().each;
        if (f != null) {
            f.accept(item.reinterpret(Long.MAX_VALUE));
        }
    }

    /**
     * Runs a call with a list result: {@code call} gets a {@code ListSink} that hands each
     * element to {@code f} while the host pushes it (what the element borrows, such as its
     * strings, is valid only during {@code f}). Returns the call's status.
     */
    public static int forEach(Function<MemorySegment, Integer> call, Consumer<MemorySegment> f) {
        MemorySegment fn = eachPush;
        if (fn == null) {
            fn = upcall(Native.class, "eachPush", SoulCore.ListSink.PUSH);
            eachPush = fn;
        }
        Scratch scratch = mine();
        Consumer<MemorySegment> previous = scratch.each;
        scratch.each = f;
        try {
            MemorySegment rec = scratch.alloc(SoulCore.ListSink.SIZE);
            rec.set(JAVA_INT, SoulCore.ListSink.size, (int) SoulCore.ListSink.SIZE);
            rec.set(ADDRESS, SoulCore.ListSink.state, MemorySegment.NULL);
            rec.set(ADDRESS, SoulCore.ListSink.push, fn);
            return call.apply(rec);
        } finally {
            scratch.each = previous;
        }
    }

    /** The strings of a list result of {@code Str} elements. */
    public static java.util.List<String> strings(Function<MemorySegment, Integer> call) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int status = forEach(call, item -> out.add(string(item)));
        return status == SoulCore.STATUS_OK ? out : null;
    }

    /** The UUIDs of a list result of {@code Uuid} elements. */
    public static java.util.List<UUID> uuids(Function<MemorySegment, Integer> call) {
        java.util.List<UUID> out = new java.util.ArrayList<>();
        int status = forEach(call, item -> out.add(uuid(item)));
        return status == SoulCore.STATUS_OK ? out : null;
    }
}
