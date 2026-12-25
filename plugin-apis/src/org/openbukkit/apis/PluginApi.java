// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongFunction;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.PluginCallException.Code;

/** The functions another plugin offers, to call them ({@link PluginApis#find(String, int)}). */
public final class PluginApi {
    private final Plugin plugin;
    private final String name;
    private final int major;
    private final int minor;
    /** The numbers of the functions found so far. */
    private final Map<String, Long> found = new ConcurrentHashMap<>();

    PluginApi(Plugin plugin, String name, int major, int minor) {
        this.plugin = plugin;
        this.name = name;
        this.major = major;
        this.minor = minor;
    }

    private long find(String function) {
        long number = Bridge.find(plugin, name, major, minor, function);
        found.put(function, number);
        return number;
    }

    /** Whether the other plugin is there and has the function. */
    public boolean has(String function) {
        if (!PluginApis.available()) {
            return false;
        }
        try {
            find(function);
            return true;
        } catch (PluginCallException e) {
            return false;
        }
    }

    /**
     * Runs a call with the number of a function. The number of a plugin that went away answers
     * NOT_FOUND: then the function is looked for anew and called if it has another number now. With the
     * same number the answer came from the function itself, which must not run twice.
     */
    private <T> T with(String function, LongFunction<T> call) {
        Long number = found.get(function);
        if (number == null) {
            return call.apply(find(function));
        }
        long again;
        try {
            return call.apply(number);
        } catch (PluginCallException e) {
            if (e.code() != Code.NOT_FOUND) {
                throw e;
            }
            again = find(function);
            if (again == number) {
                throw e;
            }
        }
        return call.apply(again);
    }

    private static Data answer(byte[] bytes) {
        try {
            return Data.decode(bytes);
        } catch (PluginCallException e) {
            throw new PluginCallException(Code.UNCLEAR, "the function ran, but its answer is lost: " + e.getMessage());
        }
    }

    /**
     * Calls a function now, on this thread, and gives its answer. On the main thread it may use the
     * world as you do. A function of a Paper plugin runs on the main thread only, unless its author says
     * otherwise: from another thread it answers {@link Code#BUSY}, use {@link #callLater} there. From
     * another thread the call never waits for a plugin that is at work, also not further on when the
     * function calls others: it answers {@link Code#BUSY} instead, because the main thread may be
     * waiting for your thread.
     *
     * @throws PluginCallException when it failed; never call again after {@link Code#UNCLEAR}
     */
    public Data call(String function, Data request) {
        byte[] bytes = request.encode();
        return answer(with(function, number -> Bridge.call(plugin, number, bytes)));
    }

    /**
     * Calls a function as a task of its plugin, from any thread. Nobody waits, and the function may take
     * its time. The answer comes on the main thread, after 30 seconds at the latest:
     *
     * <pre>{@code
     * shop.callLater("history", new Data()).whenComplete((answer, failure) -> ...);
     * }</pre>
     *
     * A failure is a {@link PluginCallException}. Waiting for the answer on the main thread
     * ({@code join}, {@code get}) would never end, so it throws an {@link IllegalStateException}.
     */
    public CompletableFuture<Data> callLater(String function, Data request) {
        Reply<Data> reply = new Reply<>();
        try {
            byte[] bytes = request.encode();
            with(function, number -> {
                Bridge.callLater(plugin, number, bytes, result -> {
                    try {
                        reply.complete(answer((byte[]) Bridge.value(result)));
                    } catch (PluginCallException e) {
                        reply.completeExceptionally(e);
                    }
                });
                return null;
            });
        } catch (PluginCallException e) {
            reply.completeExceptionally(e);
        }
        return reply;
    }

    /** An answer that comes on the main thread, so that thread cannot wait for it. */
    private static final class Reply<T> extends CompletableFuture<T> {
        @Override
        public <U> CompletableFuture<U> newIncompleteFuture() {
            return new Reply<>();
        }

        private void check() {
            if (!isDone() && Bukkit.isPrimaryThread()) {
                throw new IllegalStateException(
                        "the answer comes on the main thread, which cannot wait for it: use thenAccept or"
                                + " whenComplete");
            }
        }

        @Override
        public T get() throws InterruptedException, ExecutionException {
            check();
            return super.get();
        }

        @Override
        public T get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            check();
            return super.get(timeout, unit);
        }

        @Override
        public T join() {
            check();
            return super.join();
        }
    }
}
