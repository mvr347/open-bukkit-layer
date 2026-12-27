// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulHosting;
import org.openbukkit.abi.SoulInterop;
import org.openbukkit.abi.SoulServices;
import org.openbukkit.jvm.Native;

/**
 * Calls between plugins of every kind ({@code soulshale.interop}) and questions to protection plugins
 * ({@code soulshale.services}) for the library Java plugins
 * bring along ({@code plugin-apis/}, {@code org.openbukkit.apis.PluginApis}). The library finds this
 * class by its name and calls these methods, so they take and give only the JDK's and Bukkit's
 * types, and none may change once a layer with it is released; new ones may come.
 *
 * <p>A result is {@code {Integer status, Object value}}: the status of {@code SoulCore} or {@code
 * SoulInterop}, and with {@code STATUS_OK} the value the method names, else the reason as text.
 * Requests, answers and events are bytes; what is in them is between the library and the other
 * plugins.
 *
 * <p>The server knows the layer as one plugin. Each Java plugin that uses the library gets an
 * identity of its own ({@code hosting.open_identity}) at its first offer, call or event, until it
 * is disabled ({@link #closed}). Nothing here runs or is loaded for the others.
 */
public final class PluginCalls {
    private PluginCalls() {}

    private static final int EVENTS_WITH_PUBLISH = 65;
    private static final int HOSTING_WITH_IDENTITIES = 5;
    private static final int INTEROP_WITH_NO_WAIT = 2;
    private static final int SERVICES_WITH_SUBJECTS = 3;

    /** A plugin's identity; {@code number} 0 when another plugin has its id. */
    private record Identity(int number, String id) {}

    /**
     * An API a Java plugin offers.
     *
     * @param concurrent which of its functions run on every thread
     */
    private record Offer(
            Plugin plugin,
            String name,
            int major,
            List<String> functions,
            boolean[] concurrent,
            Function<Object[], Object[]> run) {}

    private record Reply(Plugin plugin, Consumer<Object[]> run) {}

    private record Listener(long id, Plugin plugin, BiPredicate<byte[], Boolean> handler) {}

    /** The listeners of a plugin event, behind the layer's one handler for it. */
    private record Event(String name, long handler, CopyOnWriteArrayList<Listener> listeners) {}

    /** By the plugin object: two loads of a plugin are equal to each other. Also the lock of {@link #CLOSED}. */
    private static final Map<Plugin, Identity> IDENTITIES = new IdentityHashMap<>();
    /** The class loaders of disabled plugins: a thread they left behind opens no new identity. */
    private static final Set<ClassLoader> CLOSED = Collections.newSetFromMap(new WeakHashMap<>());

    private static final AtomicLong IDS = new AtomicLong();
    private static final Map<Long, Offer> OFFERS = new ConcurrentHashMap<>();
    /** The server's handles of {@link #OFFERS}. */
    private static final Map<Long, Long> HANDLES = new ConcurrentHashMap<>();
    /** The functions of Java plugins that were found and run only on the main thread, by their numbers. */
    private static final Map<Long, Offer> MAIN_ONLY = new ConcurrentHashMap<>();

    private static final Map<Long, Reply> REPLIES = new ConcurrentHashMap<>();
    /** By the kind of the event; changed under its own lock. */
    private static final Map<Integer, Event> EVENTS = new ConcurrentHashMap<>();

    private static final Map<String, Integer> KINDS = new ConcurrentHashMap<>();

    /** The answers of the calls this thread makes; a function it runs may make calls of its own. */
    private static final ThreadLocal<ArrayDeque<ByteArrayOutputStream>> ANSWERS =
            ThreadLocal.withInitial(ArrayDeque::new);

    /** What this thread's {@code interop.no_wait} is about to run. */
    private static final ThreadLocal<Runnable> NO_WAIT = new ThreadLocal<>();

    /** The callbacks, made at the first use. */
    private static final class Stubs {
        static final MemorySegment FUNCTION = stub("function", SoulInterop.Fn.FunctionFn);
        static final MemorySegment REPLY = stub("reply", SoulInterop.Fn.ReplyFn);
        static final MemorySegment EVENT = stub("event", SoulEvents.Fn.EventFn);
        static final MemorySegment NO_WAIT = stub("noWait", SoulInterop.Fn.NoWaitFn);
        static final MemorySegment ANSWER =
                stub("answerBytes", FunctionDescriptor.ofVoid(ADDRESS, SoulCore.Bytes.LAYOUT));

        private static MemorySegment stub(String method, FunctionDescriptor type) {
            return Native.upcall(PluginCalls.class, method, type);
        }
    }

    /** Whether the server connects plugins of every kind. */
    public static boolean available() {
        return SoulInterop.available()
                && SoulHosting.hostMinor() >= HOSTING_WITH_IDENTITIES
                && SoulEvents.hostMinor() >= EVENTS_WITH_PUBLISH;
    }

    // ----- Results

    private static Object[] ok(Object value) {
        return new Object[] {SoulCore.STATUS_OK, value};
    }

    private static Object[] failed(int status, String why) {
        return new Object[] {status, why};
    }

    /** The failure of the host call that just answered {@code status}. */
    private static Object[] hostFailed(int status) {
        String why = Native.lastError();
        return failed(status, why == null || why.isEmpty() ? "the server refused it (status " + status + ")" : why);
    }

    // ----- Identities

    /** The plugin's identity, opened at the first use; null for a plugin that was disabled. */
    private static Identity identity(Plugin plugin) {
        synchronized (IDENTITIES) {
            Identity known = IDENTITIES.get(plugin);
            if (known != null) {
                return known;
            }
            ClassLoader loader = plugin.getClass().getClassLoader();
            if (!plugin.isEnabled() && CLOSED.contains(loader)) {
                return null;
            }
            CLOSED.remove(loader);
            var s = Native.scratch();
            MemorySegment name = s.str(plugin.getName());
            MemorySegment out = s.alloc(4);
            int status = SoulHosting.open_identity(Native.plugin, name, out);
            // A refusal (another plugin has the id) stays: the server's console told it once.
            Identity opened =
                    new Identity(status == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : 0, id(plugin.getName()));
            IDENTITIES.put(plugin, opened);
            return opened;
        }
    }

    /** Why {@code identity} cannot be used, null when it can. */
    private static Object[] unusable(Plugin plugin, Identity identity) {
        if (identity == null) {
            return failed(SoulCore.STATUS_DISABLED, plugin.getName() + " is disabled");
        }
        return identity.number != 0
                ? null
                : failed(
                        SoulCore.STATUS_UNSUPPORTED,
                        "another plugin of this server has the id " + identity.id + ", so " + plugin.getName()
                                + " cannot use functions and events of other plugins");
    }

    /** The id of a plugin of that name, as {@code hosting.open_identity} makes it. */
    static String id(String name) {
        StringBuilder out = new StringBuilder();
        name.codePoints().forEach(c -> {
            int lower = c >= 'A' && c <= 'Z' ? c + 32 : c;
            boolean kept = lower >= 'a' && lower <= 'z' || lower >= '0' && lower <= '9' || lower == '-';
            out.append(kept ? (char) lower : '_');
        });
        return out.toString();
    }

    /**
     * A plugin was disabled or is loaded anew: what it offered is gone, its listeners are off and
     * its open calls end, also for a thread that waits for one.
     */
    static void closed(Plugin plugin) {
        Identity identity;
        synchronized (IDENTITIES) {
            CLOSED.add(plugin.getClass().getClassLoader());
            identity = IDENTITIES.remove(plugin);
        }
        // Listeners need no identity.
        EVENTS.forEach((kind, event) -> forget(kind, event, l -> l.plugin == plugin));
        if (identity == null) {
            return;
        }
        if (identity.number != 0) {
            SoulHosting.close_identity(Native.plugin, identity.number);
        }
        dropOffers(o -> o.plugin == plugin);
        REPLIES.forEach((id, reply) -> {
            if (reply.plugin == plugin && REPLIES.remove(id, reply)) {
                deliver(
                        reply,
                        failed(
                                SoulInterop.INTEROP_STATUS_UNCLEAR,
                                plugin.getName() + " was disabled before the answer came"));
            }
        });
    }

    // ----- Offering

    /**
     * Offers an API; the value is its id for {@link #withdraw}. {@code access} and {@code flags}
     * are {@code FUNCTION_ACCESS} and {@code FUNCTION_FLAG} of each function. {@code run} gets
     * {@code {Integer function, String caller, Integer callerKind, byte[] request, Long call}}
     * ({@code call} 0 for a call that waits) and gives {@code {Integer status, byte[] answer or
     * String error, Throwable to log or null}}.
     */
    public static Object[] offer(
            Plugin plugin,
            String name,
            int major,
            int minor,
            String[] functions,
            int[] access,
            int[] flags,
            Function<Object[], Object[]> run) {
        Identity identity = identity(plugin);
        Object[] unusable = unusable(plugin, identity);
        if (unusable != null) {
            return unusable;
        }
        boolean[] concurrent = new boolean[functions.length];
        for (int i = 0; i < functions.length; i++) {
            concurrent[i] = (flags[i] & SoulInterop.FUNCTION_FLAG_CONCURRENT) != 0;
        }
        Offer offer = new Offer(plugin, name, major, List.of(functions), concurrent, run);
        var s = Native.scratch();
        MemorySegment records = s.alloc(Math.max(1, functions.length) * SoulInterop.FunctionSpec.SIZE);
        for (int i = 0; i < functions.length; i++) {
            MemorySegment r = records.asSlice(i * SoulInterop.FunctionSpec.SIZE, SoulInterop.FunctionSpec.SIZE);
            r.set(JAVA_INT, SoulInterop.FunctionSpec.size, (int) SoulInterop.FunctionSpec.SIZE);
            r.set(JAVA_INT, SoulInterop.FunctionSpec.access, access[i]);
            r.set(JAVA_INT, SoulInterop.FunctionSpec.flags, flags[i]);
            r.asSlice(SoulInterop.FunctionSpec.name, SoulCore.Str.SIZE).copyFrom(s.str(functions[i]));
        }
        long id = IDS.incrementAndGet();
        MemorySegment spec = s.alloc(SoulInterop.ApiSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.size, (int) SoulInterop.ApiSpec.SIZE);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.identity, identity.number);
        spec.asSlice(SoulInterop.ApiSpec.name, SoulCore.Str.SIZE).copyFrom(s.str(name));
        spec.set(JAVA_INT, SoulInterop.ApiSpec.major, major);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.minor, minor);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.later, SoulCore.OWNER_EXCLUSIVE);
        spec.asSlice(SoulInterop.ApiSpec.functions, SoulCore.Items.SIZE).copyFrom(s.items(records, functions.length));
        spec.set(ADDRESS, SoulInterop.ApiSpec.run, Stubs.FUNCTION);
        spec.set(ADDRESS, SoulInterop.ApiSpec.user, MemorySegment.ofAddress(id));
        MemorySegment out = s.alloc(8);
        // Known before the server tells the others of it: one may call at once.
        OFFERS.put(id, offer);
        int status = SoulInterop.offer(Native.plugin, spec, out);
        if (status != SoulCore.STATUS_OK) {
            OFFERS.remove(id);
            return hostFailed(status);
        }
        HANDLES.put(id, out.get(JAVA_LONG, 0));
        // The server replaced the plugin's earlier one.
        dropOffers(o -> o != offer && o.plugin == plugin && o.major == major && o.name.equals(name));
        return ok(id);
    }

    /** Withdraws an API by the id {@link #offer} gave; no value. */
    public static Object[] withdraw(Plugin plugin, long id) {
        Offer offer = OFFERS.get(id);
        Long handle = offer != null && offer.plugin == plugin ? HANDLES.get(id) : null;
        if (handle == null) {
            return failed(SoulCore.STATUS_NOT_FOUND, "it is not offered any more");
        }
        int status = SoulInterop.withdraw(Native.plugin, handle);
        Object[] result = status == SoulCore.STATUS_OK ? ok(null) : hostFailed(status);
        dropOffers(o -> o == offer);
        return result;
    }

    private static void dropOffers(java.util.function.Predicate<Offer> which) {
        OFFERS.forEach((id, offer) -> {
            if (which.test(offer)) {
                OFFERS.remove(id);
                HANDLES.remove(id);
            }
        });
        MAIN_ONLY.values().removeIf(which);
    }

    /** The upcall: another plugin calls a function of a Java plugin. */
    @SuppressWarnings("unused")
    private static int function(MemorySegment user, MemorySegment ctx, MemorySegment call, MemorySegment answer) {
        MemorySegment c = call.reinterpret(SoulInterop.FunctionCall.SIZE);
        Offer offer = OFFERS.get(user.address());
        int function = c.get(JAVA_INT, SoulInterop.FunctionCall.function);
        boolean later = (c.get(JAVA_INT, SoulInterop.FunctionCall.flags) & SoulInterop.CALL_FLAG_LATER) != 0;
        // Without the layer's lock, on a thread of the caller's: as the plugin's own async thread.
        boolean outside = offer != null && offer.concurrent[function] && !later && !Ctx.mine();
        MemorySegment previous = outside ? null : Ctx.callback();
        if (!outside) {
            Ctx.set(ctx);
        }
        try {
            if (offer == null || !offer.plugin.isEnabled()) {
                NativeServices.write(answer, data("the plugin of this function is not enabled"));
                return SoulCore.STATUS_DISABLED;
            }
            Object[] result = offer.run.apply(new Object[] {
                function,
                Native.string(c.asSlice(SoulInterop.FunctionCall.caller, SoulCore.Str.SIZE)),
                c.get(JAVA_INT, SoulInterop.FunctionCall.caller_kind),
                bytes(c, SoulInterop.FunctionCall.data),
                later ? c.get(JAVA_LONG, SoulInterop.FunctionCall.call) : 0L
            });
            if (result[2] != null) {
                RepeatedErrors.log(
                        SoulCore.LOG_LEVEL_ERROR,
                        "The function " + offer.functions.get(function) + " of " + offer.name + " failed ("
                                + offer.plugin.getName() + ")",
                        (Throwable) result[2]);
            }
            NativeServices.write(answer, data(result[1]));
            return (int) result[0];
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A call of a function of a plugin failed", t);
            return SoulInterop.INTEROP_STATUS_UNCLEAR;
        } finally {
            if (!outside) {
                Ctx.set(previous);
            }
        }
    }

    /** Answers a call a function left open; the value tells whether somebody still waited for it. */
    public static Object[] answer(long call, int status, Object answer) {
        var s = Native.scratch();
        int answered = SoulInterop.answer(Native.plugin, call, status, bytes(s, data(answer)));
        return answered == SoulCore.STATUS_OK || answered == SoulCore.STATUS_NOT_FOUND
                ? ok(answered == SoulCore.STATUS_OK)
                : hostFailed(answered);
    }

    // ----- Calling

    /** Finds a function; the value is its number, a {@code Long}. */
    public static Object[] find(Plugin plugin, String api, int major, int minor, String function) {
        var s = Native.scratch();
        MemorySegment name = s.str(api);
        MemorySegment fn = s.str(function);
        MemorySegment out = s.alloc(8);
        int status = SoulInterop.find(Native.plugin, name, major, minor, fn, out);
        if (status != SoulCore.STATUS_OK) {
            return hostFailed(status);
        }
        long number = out.get(JAVA_LONG, 0);
        // The newest one of that name: an older one is about to be dropped.
        OFFERS.entrySet().stream()
                .filter(e -> e.getValue().major == major && e.getValue().name.equals(api))
                .max(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .ifPresent(offer -> {
                    int i = offer.functions.indexOf(function);
                    if (i >= 0 && !offer.concurrent[i]) {
                        MAIN_ONLY.put(number, offer);
                    }
                });
        return ok(number);
    }

    /**
     * Calls a function at once; the value is its answer, a {@code byte[]}. Off the main thread the
     * call waits for no plugin, on the whole way: the main thread may be waiting for this one, which
     * the server does not see. {@code INTEROP_STATUS_BUSY} then, and the function did not run.
     */
    public static Object[] call(Plugin plugin, long function, byte[] request) {
        Offer mainOnly = Ctx.mine() ? null : MAIN_ONLY.get(function);
        if (mainOnly != null && Ctx.primary()) {
            return failed(SoulCore.STATUS_WRONG_PHASE, "functions of other plugins are called from onEnable on");
        }
        if (mainOnly != null) {
            // Waiting for the main thread would hang the server when that one waits for this thread.
            return failed(
                    SoulInterop.INTEROP_STATUS_BUSY,
                    mainOnly.name + " of " + mainOnly.plugin.getName()
                            + " runs on the main thread only, so it did not run; callLater works from every thread");
        }
        Identity identity = identity(plugin);
        Object[] unusable = unusable(plugin, identity);
        if (unusable != null) {
            return unusable;
        }
        MemorySegment ctx = Ctx.callback();
        var s = Native.scratch();
        MemorySegment record = request(s, identity, function, request);
        record.set(JAVA_INT, SoulInterop.CallRequest.flags, Ctx.mine() ? 0 : SoulInterop.CALL_FLAG_NO_WAIT);
        MemorySegment sink = s.alloc(SoulCore.ByteSink.SIZE);
        sink.set(JAVA_INT, SoulCore.ByteSink.size, (int) SoulCore.ByteSink.SIZE);
        sink.set(ADDRESS, SoulCore.ByteSink.state, MemorySegment.NULL);
        sink.set(ADDRESS, SoulCore.ByteSink.write, Stubs.ANSWER);
        ArrayDeque<ByteArrayOutputStream> answers = ANSWERS.get();
        ByteArrayOutputStream answer = new ByteArrayOutputStream();
        answers.push(answer);
        try {
            int status = SoulInterop.call(Native.plugin, ctx, record, sink);
            return status == SoulCore.STATUS_OK ? ok(answer.toByteArray()) : hostFailed(status);
        } finally {
            answers.pop();
        }
    }

    @SuppressWarnings("unused")
    private static void answerBytes(MemorySegment state, MemorySegment bytes) {
        ByteArrayOutputStream answer = ANSWERS.get().peek();
        if (answer != null) {
            answer.writeBytes(bytes(bytes, 0));
        }
    }

    /**
     * Calls a function as a task of its plugin; no value. {@code reply} gets the result, as of
     * {@link #call}, once on the main thread; not when this one is a failure.
     */
    public static Object[] callLater(Plugin plugin, long function, byte[] request, Consumer<Object[]> reply) {
        Identity identity = identity(plugin);
        Object[] unusable = unusable(plugin, identity);
        if (unusable != null) {
            return unusable;
        }
        long id = IDS.incrementAndGet();
        var s = Native.scratch();
        MemorySegment record = request(s, identity, function, request);
        MemorySegment spec = s.alloc(SoulInterop.ReplySpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulInterop.ReplySpec.size, (int) SoulInterop.ReplySpec.SIZE);
        spec.set(JAVA_INT, SoulInterop.ReplySpec.owner + SoulCore.Owner.kind, SoulCore.OWNER_EXCLUSIVE);
        spec.set(ADDRESS, SoulInterop.ReplySpec.run, Stubs.REPLY);
        spec.set(ADDRESS, SoulInterop.ReplySpec.user, MemorySegment.ofAddress(id));
        MemorySegment out = s.alloc(8);
        Reply waiting = new Reply(plugin, reply);
        REPLIES.put(id, waiting);
        int status = SoulInterop.call_later(Native.plugin, record, spec, out);
        if (status != SoulCore.STATUS_OK) {
            // Without it in the map, the plugin was disabled meanwhile and the reply ran.
            return REPLIES.remove(id, waiting) ? hostFailed(status) : ok(null);
        }
        return ok(null);
    }

    private static MemorySegment request(Native.Scratch s, Identity identity, long function, byte[] request) {
        MemorySegment data = bytes(s, request);
        MemorySegment record = s.alloc(SoulInterop.CallRequest.SIZE);
        record.set(JAVA_INT, SoulInterop.CallRequest.size, (int) SoulInterop.CallRequest.SIZE);
        record.set(JAVA_INT, SoulInterop.CallRequest.identity, identity.number);
        record.set(JAVA_LONG, SoulInterop.CallRequest.function, function);
        record.set(JAVA_INT, SoulInterop.CallRequest.flags, 0);
        record.asSlice(SoulInterop.CallRequest.data, SoulCore.Bytes.SIZE).copyFrom(data);
        return record;
    }

    /** The upcall: the answer to a {@link #callLater}. */
    @SuppressWarnings("unused")
    private static int reply(MemorySegment user, MemorySegment ctx, MemorySegment record) {
        Reply reply = REPLIES.remove(user.address());
        if (reply == null) {
            return SoulCore.STATUS_OK;
        }
        MemorySegment r = record.reinterpret(SoulInterop.CallReply.SIZE);
        int status = r.get(JAVA_INT, SoulInterop.CallReply.status);
        Object[] result = status == SoulCore.STATUS_OK
                ? ok(bytes(r, SoulInterop.CallReply.data))
                : failed(status, Native.string(r.asSlice(SoulInterop.CallReply.error, SoulCore.Str.SIZE)));
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            deliver(reply, result);
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    private static void deliver(Reply reply, Object[] result) {
        try {
            reply.run.accept(result);
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "A reply of " + reply.plugin.getName() + " failed", t);
        }
    }

    // ----- Events

    /** The kind of a plugin event; negative: the failure's status. */
    private static int kind(String event) {
        Integer known = KINDS.get(event);
        if (known != null) {
            return known;
        }
        var s = Native.scratch();
        MemorySegment name = s.str(event);
        MemorySegment out = s.alloc(4);
        int status = SoulEvents.kind_of(Native.plugin, name, out);
        if (status != SoulCore.STATUS_OK) {
            return -status;
        }
        int kind = out.get(JAVA_INT, 0);
        KINDS.put(event, kind);
        return kind;
    }

    /** Publishes an event of the plugin; the value tells whether a listener cancelled it. */
    public static Object[] publish(Plugin plugin, String event, byte[] data) {
        if (!Ctx.mine()) {
            return Ctx.primary()
                    ? failed(SoulCore.STATUS_WRONG_PHASE, "events are published from onEnable on")
                    : failed(
                            SoulInterop.INTEROP_STATUS_BUSY,
                            "events are published on the main thread, so " + event + " was not");
        }
        Identity identity = identity(plugin);
        Object[] unusable = unusable(plugin, identity);
        if (unusable != null) {
            return unusable;
        }
        int kind = kind(event);
        if (kind < 0) {
            return hostFailed(-kind);
        }
        MemorySegment ctx = Ctx.callback();
        var s = Native.scratch();
        MemorySegment bytes = bytes(s, data);
        MemorySegment out = s.alloc(4);
        int status = SoulEvents.publish(Native.plugin, ctx, identity.number, kind, bytes, out);
        return status == SoulCore.STATUS_OK ? ok(out.get(JAVA_INT, 0) != 0) : hostFailed(status);
    }

    /**
     * Listens to a plugin event the plugin it is named after really published; the value is the
     * listener's id for {@link #unlisten}. {@code handler} gets the event's bytes and whether it is
     * cancelled, and gives whether it is now. A plugin does not hear its own events.
     */
    public static Object[] listen(Plugin plugin, String event, BiPredicate<byte[], Boolean> handler) {
        int kind = kind(event);
        if (kind < 0) {
            return hostFailed(-kind);
        }
        Listener listener = new Listener(IDS.incrementAndGet(), plugin, handler);
        synchronized (EVENTS) {
            Event known = EVENTS.get(kind);
            if (known == null) {
                Native.scratch();
                long id;
                try {
                    id = Api.subscribe(
                            kind,
                            SoulCore.PRIORITY_NORMAL,
                            SoulEvents.SUBSCRIBE_FLAG_GENUINE | SoulEvents.SUBSCRIBE_FLAG_NESTED,
                            Stubs.EVENT,
                            MemorySegment.ofAddress(kind));
                } catch (IllegalStateException e) {
                    return failed(SoulCore.STATUS_WRONG_PHASE, e.getMessage());
                }
                known = new Event(event, id, new CopyOnWriteArrayList<>());
                EVENTS.put(kind, known);
            } else if (known.listeners.isEmpty()) {
                SoulEvents.set_armed(Native.plugin, known.handler, 1);
            }
            known.listeners.add(listener);
        }
        return ok(listener.id);
    }

    /** Removes a listener by the id {@link #listen} gave; no value. */
    public static Object[] unlisten(Plugin plugin, long id) {
        EVENTS.forEach((kind, event) -> forget(kind, event, l -> l.id == id && l.plugin == plugin));
        return ok(null);
    }

    /** Removes listeners; without any left, the layer's handler rests. */
    private static void forget(int kind, Event event, java.util.function.Predicate<Listener> which) {
        synchronized (EVENTS) {
            if (event.listeners.removeIf(which) && event.listeners.isEmpty()) {
                SoulEvents.set_armed(Native.plugin, event.handler, 0);
            }
        }
    }

    /** The upcall: a plugin published an event Java plugins listen to. */
    @SuppressWarnings("unused")
    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        Event event = EVENTS.get((int) user.address());
        if (event == null || event.listeners.isEmpty()) {
            return SoulCore.STATUS_OK;
        }
        MemorySegment e = header.reinterpret(SoulEvents.CustomEvent.SIZE);
        String source = Native.string(e.asSlice(SoulEvents.CustomEvent.source, SoulCore.Str.SIZE));
        byte[] data = bytes(e, SoulEvents.CustomEvent.data);
        long flag = SoulEvents.CustomEvent.header + SoulCore.EventHeader.cancelled;
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            for (Listener listener : event.listeners) {
                if (!listener.plugin.isEnabled()
                        || id(listener.plugin.getName()).equals(source)) {
                    continue;
                }
                try {
                    boolean cancelled = listener.handler.test(data, e.get(JAVA_INT, flag) != 0);
                    e.set(JAVA_INT, flag, cancelled ? 1 : 0);
                } catch (Throwable t) {
                    RepeatedErrors.log(
                            SoulCore.LOG_LEVEL_ERROR,
                            "Could not pass the plugin event " + event.name + " to " + listener.plugin.getName(),
                            t);
                }
            }
        } finally {
            Ctx.set(previous);
        }
        return SoulCore.STATUS_OK;
    }

    // ----- Protection

    /** Whether the server's protection plugins of every kind can be asked. */
    public static boolean protection() {
        return available()
                && SoulInterop.hostMinor() >= INTEROP_WITH_NO_WAIT
                && SoulServices.hostMinor() >= SERVICES_WITH_SUBJECTS;
    }

    /**
     * Whether a player (null: none) may do {@code action} ({@code SoulServices.protection_action})
     * at a block, a {@code Boolean}. {@code block}, {@code type} and {@code entity} name what it is
     * about, each null when it is not known.
     */
    public static Object[] may(
            Plugin plugin,
            UUID player,
            int action,
            World world,
            int x,
            int y,
            int z,
            BlockData block,
            EntityType type,
            UUID entity) {
        return ask(plugin, world, handle -> {
            int state = block == null ? SoulCore.BLOCK_STATE_NONE : VLimitedRegion.stateId(block);
            int kind = type == null || type == EntityType.UNKNOWN
                    ? 0
                    : Api.key(type.getKey().toString());
            var s = Native.scratch();
            MemorySegment query = s.alloc(SoulServices.ProtectionQuery.SIZE);
            query.fill((byte) 0);
            query.set(JAVA_INT, SoulServices.ProtectionQuery.size, (int) SoulServices.ProtectionQuery.SIZE);
            query.set(JAVA_INT, SoulServices.ProtectionQuery.action, action);
            put(query, SoulServices.ProtectionQuery.player, player);
            query.asSlice(SoulServices.ProtectionQuery.world, SoulCore.WorldHandle.SIZE)
                    .copyFrom(s.world(handle));
            query.asSlice(SoulServices.ProtectionQuery.pos, SoulCore.BlockPos.SIZE)
                    .copyFrom(s.pos(x, y, z));
            put(query, SoulServices.ProtectionQuery.target, entity);
            query.set(JAVA_INT, SoulServices.ProtectionQuery.state, state);
            query.set(JAVA_INT, SoulServices.ProtectionQuery.entity_type, kind);
            MemorySegment out = s.alloc(4);
            int status = SoulServices.may(Native.plugin, query, out);
            return status == SoulCore.STATUS_OK ? ok(out.get(JAVA_INT, 0) != 0) : hostFailed(status);
        });
    }

    /**
     * The same for a box, both corners inclusive; the value is {@code {Integer answer, long[]
     * refused}}: one of {@code SoulServices.protection_answer} for the whole box, and one bit per
     * block, the lowest of the first word first, x before z before y.
     */
    public static Object[] mayArea(
            Plugin plugin,
            UUID player,
            int action,
            World world,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ) {
        return ask(plugin, world, handle -> {
            double volume = (maxX - (double) minX + 1) * (maxY - (double) minY + 1) * (maxZ - (double) minZ + 1);
            // One word for a box that cannot have a mask: the server says why.
            int words = volume >= 1 && volume <= SoulServices.PROTECTION_LIMITS_MAX_MASK_VOLUME
                    ? ((int) volume + Long.SIZE - 1) / Long.SIZE
                    : 1;
            var s = Native.scratch();
            MemorySegment query = s.alloc(SoulServices.ProtectionAreaQuery.SIZE);
            query.fill((byte) 0);
            query.set(JAVA_INT, SoulServices.ProtectionAreaQuery.size, (int) SoulServices.ProtectionAreaQuery.SIZE);
            query.set(JAVA_INT, SoulServices.ProtectionAreaQuery.action, action);
            put(query, SoulServices.ProtectionAreaQuery.player, player);
            query.asSlice(SoulServices.ProtectionAreaQuery.world, SoulCore.WorldHandle.SIZE)
                    .copyFrom(s.world(handle));
            MemorySegment box = query.asSlice(SoulServices.ProtectionAreaQuery.area, SoulCore.BlockBox.SIZE);
            box.asSlice(SoulCore.BlockBox.min, SoulCore.BlockPos.SIZE).copyFrom(s.pos(minX, minY, minZ));
            box.asSlice(SoulCore.BlockBox.max, SoulCore.BlockPos.SIZE).copyFrom(s.pos(maxX, maxY, maxZ));
            MemorySegment refused = s.alloc((long) words * Long.BYTES);
            refused.fill((byte) 0);
            MemorySegment out = s.alloc(4);
            int status = SoulServices.may_area(Native.plugin, query, s.items(refused, words), out);
            return status == SoulCore.STATUS_OK
                    ? ok(new Object[] {out.get(JAVA_INT, 0), refused.toArray(JAVA_LONG)})
                    : hostFailed(status);
        });
    }

    /**
     * Asks the protection plugins about {@code world}; {@code question} gets its handle. Off the main
     * thread none of them waits for another thread, as in {@link #call}: {@code
     * INTEROP_STATUS_BUSY} instead.
     */
    private static Object[] ask(Plugin plugin, World world, LongFunction<Object[]> question) {
        if (!Ctx.mine() && Ctx.primary()) {
            return failed(SoulCore.STATUS_WRONG_PHASE, "protection plugins are asked from onEnable on");
        }
        synchronized (IDENTITIES) {
            if (!plugin.isEnabled() && CLOSED.contains(plugin.getClass().getClassLoader())) {
                return failed(SoulCore.STATUS_DISABLED, plugin.getName() + " is disabled");
            }
        }
        if (!(world instanceof VWorld known)) {
            return failed(SoulCore.STATUS_INVALID_ARGUMENT, "the place is in no world of this server");
        }
        long handle;
        try {
            handle = Api.handle(known.id);
        } catch (IllegalStateException e) {
            return failed(SoulCore.STATUS_INVALID_ARGUMENT, "the world " + known.getName() + " is not loaded");
        }
        if (Ctx.mine()) {
            // Writes that wait are made first: a protection plugin may look at the world.
            Ctx.callback();
            return question.apply(handle);
        }
        Object[][] result = new Object[1][];
        Throwable[] thrown = new Throwable[1];
        int status = withoutWaiting(() -> {
            try {
                result[0] = question.apply(handle);
            } catch (Throwable t) {
                thrown[0] = t;
            }
        });
        if (thrown[0] != null) {
            throw Native.rethrow(thrown[0]);
        }
        if (result[0] != null) {
            return result[0];
        }
        return status != SoulCore.STATUS_OK
                ? hostFailed(status)
                : failed(SoulCore.STATUS_DISABLED, "the Open Bukkit Layer is being reloaded");
    }

    /** Runs {@code ask} on this thread in {@code interop.no_wait}; the status. {@code ask} must not throw. */
    private static int withoutWaiting(Runnable ask) {
        var s = Native.scratch();
        MemorySegment call = s.alloc(SoulInterop.NoWaitCall.SIZE);
        call.fill((byte) 0);
        call.set(JAVA_INT, SoulInterop.NoWaitCall.size, (int) SoulInterop.NoWaitCall.SIZE);
        call.set(ADDRESS, SoulInterop.NoWaitCall.run, Stubs.NO_WAIT);
        NO_WAIT.set(ask);
        try {
            return SoulInterop.no_wait(Native.plugin, call);
        } finally {
            NO_WAIT.remove();
        }
    }

    /** The upcall: what {@link #withoutWaiting} runs. */
    @SuppressWarnings("unused")
    private static void noWait(MemorySegment user) {
        Runnable ask = NO_WAIT.get();
        NO_WAIT.remove();
        ask.run();
    }

    /** Whether another thread may be waiting for this one, so that it must not wait for a world. */
    static boolean mustNotWait() {
        if (SoulInterop.hostMinor() < INTEROP_WITH_NO_WAIT) {
            return false;
        }
        MemorySegment out = Native.scratch().alloc(4);
        return SoulInterop.must_not_wait(Native.plugin, out) == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0;
    }

    /** Writes a UUID into a record of zeros; null: none. */
    private static void put(MemorySegment record, long offset, UUID id) {
        if (id != null) {
            record.set(JAVA_LONG, offset + SoulCore.Uuid.hi, id.getMostSignificantBits());
            record.set(JAVA_LONG, offset + SoulCore.Uuid.lo, id.getLeastSignificantBits());
        }
    }

    // ----- What there is

    /**
     * What the plugins of the server offer now; the value is a {@code List<Object[]>} of {@code
     * {String name, Integer major, Integer minor, String plugin, Integer kind, List<Object[]>
     * functions}}, a function {@code {String name, Boolean open}}.
     */
    public static Object[] apis() {
        List<Object[]> found = new ArrayList<>();
        Native.scratch();
        int status = Native.forEach(out -> SoulInterop.apis(Native.plugin, out), api -> {
            List<Object[]> functions = new ArrayList<>();
            long count = api.get(JAVA_LONG, SoulInterop.ApiInfo.functions + SoulCore.Items.len);
            MemorySegment records = api.get(ADDRESS, SoulInterop.ApiInfo.functions + SoulCore.Items.ptr)
                    .reinterpret(Long.MAX_VALUE);
            long at = 0;
            for (long i = 0; i < count; i++) {
                functions.add(new Object[] {
                    Native.string(records.asSlice(at + SoulInterop.FunctionInfo.name, SoulCore.Str.SIZE)),
                    records.get(JAVA_INT, at + SoulInterop.FunctionInfo.access) == SoulInterop.FUNCTION_ACCESS_OPEN
                });
                at += Integer.toUnsignedLong(records.get(JAVA_INT, at + SoulInterop.FunctionInfo.size));
            }
            found.add(new Object[] {
                Native.string(api.asSlice(SoulInterop.ApiInfo.name, SoulCore.Str.SIZE)),
                api.get(JAVA_INT, SoulInterop.ApiInfo.major),
                api.get(JAVA_INT, SoulInterop.ApiInfo.minor),
                Native.string(api.asSlice(SoulInterop.ApiInfo.plugin, SoulCore.Str.SIZE)),
                api.get(JAVA_INT, SoulInterop.ApiInfo.kind),
                functions
            });
        });
        return status == SoulCore.STATUS_OK ? ok(found) : hostFailed(status);
    }

    // ----- Bytes

    /** An answer or an error's text as bytes. */
    private static byte[] data(Object answer) {
        return answer instanceof byte[] bytes ? bytes : String.valueOf(answer).getBytes(StandardCharsets.UTF_8);
    }

    /** Reads the {@code Bytes} record at {@code offset}. */
    private static byte[] bytes(MemorySegment record, long offset) {
        long len = record.get(JAVA_LONG, offset + SoulCore.Bytes.len);
        return len == 0
                ? new byte[0]
                : record.get(ADDRESS, offset + SoulCore.Bytes.ptr)
                        .reinterpret(len)
                        .toArray(JAVA_BYTE);
    }

    /** A {@code Bytes} record by value. */
    private static MemorySegment bytes(Native.Scratch s, byte[] bytes) {
        MemorySegment data = s.alloc(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
        MemorySegment record = s.alloc(SoulCore.Bytes.SIZE);
        record.set(ADDRESS, SoulCore.Bytes.ptr, data);
        record.set(JAVA_LONG, SoulCore.Bytes.len, bytes.length);
        return record;
    }
}
