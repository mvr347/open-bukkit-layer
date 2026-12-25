// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.PluginApis.PluginKind;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * Functions you offer to other plugins ({@link PluginApis#offer}). Each one is open or restricted;
 * there is no way to add one without saying which. {@link PluginApis} tells what belongs where: asking
 * for a price is open, giving money is restricted.
 */
public final class ApiOffer {
    /** A function that answers at once. What it throws is a failure with that text for the caller. */
    @FunctionalInterface
    public interface Now {
        /** Answers the call. */
        Data run(Call call) throws Exception;
    }

    /** A function that answers later. What it throws is its answer. */
    @FunctionalInterface
    public interface Later {
        /** Takes the call; {@code answer} may be sent from any thread. */
        void run(Call call, Answer answer) throws Exception;
    }

    /**
     * A call of a function.
     *
     * @param request what it asks
     * @param caller the id of the plugin that calls. The server says it, so nobody can lie about it
     * @param callerKind what kind of plugin that is
     */
    public record Call(Data request, String caller, PluginKind callerKind) {}

    /**
     * The answer a function still owes. Without one within 30 seconds the caller gets {@link
     * Code#UNCLEAR}.
     */
    public static final class Answer {
        private final long call;
        private final AtomicBoolean done = new AtomicBoolean();

        private Answer(long call) {
            this.call = call;
        }

        /** Answers the call, from any thread; whether the caller still waited for it. */
        public boolean send(Data data) {
            byte[] bytes = data.encode();
            return end(Bridge.OK, bytes);
        }

        /** Answers with a failure; the caller gets the text. */
        public boolean fail(String why) {
            return end(Code.FAILED.status, String.valueOf(why));
        }

        private boolean end(int status, Object answer) {
            return !done.getAndSet(true) && Bridge.answer(call, status, answer);
        }
    }

    private static final int OPEN = 1;
    private static final int RESTRICTED = 2;
    /** It may run while its plugin is in a call: a plugin it called may call it back, as Bukkit's events do. */
    private static final int NESTED = 1;
    /** It runs on every thread. */
    private static final int CONCURRENT = 2;

    /** A function: {@code run} is a {@link Now} or a {@link Later}. */
    private record Function(String name, int access, int flags, Object run) {}

    private final Plugin plugin;
    private final String name;
    private final int major;
    private final int minor;
    private final List<Function> functions = new ArrayList<>();
    /** The number of the offer, 0 for none. */
    private long offered;

    ApiOffer(Plugin plugin, String name, int major, int minor) {
        this.plugin = plugin;
        this.name = name;
        this.major = major;
        this.minor = minor;
    }

    /**
     * A function every plugin may call. Only for what gives the caller no power: <i>asking for a
     * price</i>.
     */
    public ApiOffer open(String function, Now run) {
        return add(function, OPEN, NESTED, run);
    }

    /**
     * A function a WebAssembly plugin may call only after the server's owner allowed it. For everything
     * else: <i>giving money</i>.
     */
    public ApiOffer restricted(String function, Now run) {
        return add(function, RESTRICTED, NESTED, run);
    }

    /** {@link #open} for a function that answers later, for example after asking a database. */
    public ApiOffer openLater(String function, Later run) {
        return add(function, OPEN, NESTED, run);
    }

    /** {@link #restricted} for a function that answers later, for example after asking a database. */
    public ApiOffer restrictedLater(String function, Later run) {
        return add(function, RESTRICTED, NESTED, run);
    }

    /**
     * {@link #open} for a function that is safe on every thread. It runs on the thread of the caller, on
     * several at once, so it must not use the world. The others run on the main thread only.
     */
    public ApiOffer openAsync(String function, Now run) {
        return add(function, OPEN, NESTED | CONCURRENT, run);
    }

    /** {@link #restricted} for a function that is safe on every thread, as {@link #openAsync}. */
    public ApiOffer restrictedAsync(String function, Now run) {
        return add(function, RESTRICTED, NESTED | CONCURRENT, run);
    }

    private ApiOffer add(String function, int access, int flags, Object run) {
        functions.add(new Function(
                Objects.requireNonNull(function, "function"), access, flags, Objects.requireNonNull(run, "run")));
        return this;
    }

    /**
     * Offers the functions, in place of earlier ones of the same name and major version. False when that
     * is not possible here: on Paper, or when another plugin already has your id (the console says so).
     * Your plugin goes on without it.
     *
     * @throws PluginCallException when something is wrong with them, such as a name that does not begin
     *     with your id
     */
    public boolean register() {
        if (!PluginApis.available()) {
            return false;
        }
        List<Function> all = List.copyOf(functions);
        try {
            offered = Bridge.offer(
                    plugin,
                    name,
                    major,
                    minor,
                    all.stream().map(Function::name).toArray(String[]::new),
                    all.stream().mapToInt(Function::access).toArray(),
                    all.stream().mapToInt(Function::flags).toArray(),
                    call -> run(all, call));
            return true;
        } catch (PluginCallException e) {
            if (e.code() == Code.NOT_AVAILABLE) {
                return false;
            }
            throw e;
        }
    }

    /** Takes the functions back before your plugin is disabled, which does it too. */
    public void withdraw() {
        long id = offered;
        offered = 0;
        if (id == 0) {
            return;
        }
        try {
            Bridge.withdraw(plugin, id);
        } catch (PluginCallException e) {
            if (e.code() != Code.NOT_FOUND) {
                throw e;
            }
        }
    }

    /** What the layer takes as the result of a function: a status, the answer and what to log. */
    private static Object[] result(int status, Object answer, Throwable failure) {
        return new Object[] {status, answer, failure};
    }

    /**
     * The failure of a function that ran. It never tells the caller that nothing happened: the codes that
     * say so may come from anything the function did after something else.
     */
    private static Object[] failed(Throwable failure) {
        String text = failure.getMessage() != null
                ? failure.getMessage()
                : failure.getClass().getName();
        if (failure instanceof PluginCallException e) {
            return result(e.code() == Code.UNCLEAR ? Code.UNCLEAR.status : Code.FAILED.status, text, null);
        }
        return result(Code.FAILED.status, text, failure);
    }

    /** Runs a function: {@code raw} is its index, the caller, its kind, the request and the call's number. */
    private static Object[] run(List<Function> functions, Object[] raw) {
        Function function = functions.get((int) raw[0]);
        long number = (long) raw[4];
        Call call;
        try {
            call = new Call(Data.decode((byte[]) raw[3]), (String) raw[1], PluginKind.of((int) raw[2]));
        } catch (PluginCallException e) {
            return result(e.code().status, e.getMessage(), null);
        }
        if (function.run instanceof Now now) {
            try {
                return result(Bridge.OK, now.run(call).encode(), null);
            } catch (Throwable e) {
                return failed(e);
            }
        }
        if (number == 0) {
            return result(Code.BUSY.status, function.name + " answers later: call it with callLater", null);
        }
        Answer answer = new Answer(number);
        try {
            ((Later) function.run).run(call, answer);
        } catch (Throwable e) {
            Object[] failed = failed(e);
            // Without an answer so far, this is the answer; else only the console gets it.
            return answer.done.getAndSet(true) ? result(Bridge.PENDING, "", (Throwable) failed[2]) : failed;
        }
        return result(Bridge.PENDING, "", null);
    }
}
