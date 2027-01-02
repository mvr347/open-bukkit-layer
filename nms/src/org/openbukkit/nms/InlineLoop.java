// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.channel.AbstractEventLoop;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.ImmediateEventExecutor;
import io.netty.util.concurrent.ScheduledFuture;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * The event loop of one tapped channel: it has no thread of its own. Whoever holds its lock is
 * the loop's thread, so Soulshale's network thread runs a packet through the pipeline
 * synchronously ({@link #call}) and gets the result in the same call; a task from another
 * thread runs at once when the loop is free and otherwise after the running one, by the thread
 * that holds the lock. Tasks run one at a time and in order, as on a Netty loop. Scheduled tasks
 * wait on the mirrors' shared loop and then run here.
 *
 * <p>On Paper the loop is never the server thread, and a plugin's handler may rely on that (an
 * asynchronous event is refused on the server thread). What the server thread queues is therefore
 * handed to a few shared threads when plugins' code may notice it: closing a channel ({@link
 * #handOver}) and plugins' own tasks. Netty's and Mojang's tasks, above all writes, still run at
 * once on the server thread, so that packets stay in order with those the server thread sends past
 * the loop; behind a task that was handed over they wait for it.
 */
public final class InlineLoop extends AbstractEventLoop {
    private static final class Owner extends ReentrantLock {
        Thread owner() {
            return getOwner();
        }
    }

    private final Owner lock = new Owner();
    /** The thread that holds the lock passes a packet of the client ({@link #receive}); under the lock. */
    private boolean receiving;

    private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
    /**
     * While the player's join listeners run ({@link #hold}): a plugin's task (not one of Netty's
     * own, such as a write) waits for their end, as on Paper, where the loop's thread runs it after
     * the server thread's join. PacketEvents releases the packets it held since the configuration
     * that way: run at once, its listeners (GrimAC's) saw the join's teleport before the join
     * listeners gave the player its permissions. 0 when nothing waits.
     */
    private volatile long heldSince;

    /** Guards itself and the changes of {@link #heldSince}: what waited stays ahead of what comes later. */
    private final java.util.ArrayDeque<Runnable> held = new java.util.ArrayDeque<>();
    /** At most this long tasks wait for a join's end (one whose end got lost does not hold them). */
    private static final long HOLD_NANOS = TimeUnit.SECONDS.toNanos(2);

    /** Threads for what the server thread hands over; a plugin's handler that blocks holds up one of them. */
    private static final int THREADS = 4;

    private static ThreadPoolExecutor threads;

    /** A task that never runs on the server thread. */
    private record HandedOver(Runnable task) implements Runnable {
        @Override
        public void run() {
            task.run();
        }
    }

    private final Future<?> termination = ImmediateEventExecutor.INSTANCE.newPromise();

    InlineLoop() {
        super(null);
    }

    /**
     * Runs {@code task} on the calling thread as this loop's thread (after the queued tasks; the
     * server thread leaves those it must not run to another thread).
     */
    <T> T call(Supplier<T> task) {
        try {
            return run(task, false);
        } finally {
            drain();
        }
    }

    /**
     * {@link #call} for a packet of the client. Soulshale writes what this thread sends meanwhile
     * ahead of the packets that wait for the connection, as the handlers' answer to that packet.
     * What others queued is none: it sees {@link #receiving}, and what is left of it runs on
     * another thread.
     */
    <T> T receive(Supplier<T> task) {
        try {
            return run(task, true);
        } finally {
            if (!queue.isEmpty()) {
                onThreads(this::drain);
            }
        }
    }

    /** Whether a packet of the client passes on this loop now ({@link #receive}); on the loop only. */
    boolean receiving() {
        return receiving;
    }

    private <T> T run(Supplier<T> task, boolean received) {
        long since = heldSince;
        if (since != 0 && System.nanoTime() - since > HOLD_NANOS) {
            release();
        }
        lock.lock();
        boolean before = receiving;
        receiving |= received;
        try {
            runQueued();
            try {
                return task.get();
            } finally {
                runQueued();
            }
        } finally {
            receiving = before;
            lock.unlock();
        }
    }

    /** Runs the queued tasks in order; true when the server thread stopped at one it must not run. */
    private boolean runQueued() {
        Runnable r = queue.peek();
        if (r == null) {
            return false;
        }
        boolean server = Nms.host().isServerThread();
        for (; r != null; r = queue.peek()) {
            if (server && notOnServerThread(r)) {
                return true;
            }
            queue.poll();
            safeExecute(r);
        }
        return false;
    }

    /**
     * Whether Paper's loop thread runs this task and plugins' code may notice the server thread. A
     * submitted task is not: the server thread may wait for its result.
     */
    private static boolean notOnServerThread(Runnable task) {
        if (task instanceof HandedOver) {
            return true;
        }
        String name = task.getClass().getName();
        return !name.startsWith("io.netty.")
                && !name.startsWith("net.minecraft.")
                && !name.startsWith("org.openbukkit.");
    }

    /**
     * Runs the queued tasks unless another thread is the loop's thread now (it runs them then). The
     * server thread hands the rest over from the first task on that it must not run.
     */
    private void drain() {
        while (!queue.isEmpty() && lock.tryLock()) {
            boolean left;
            try {
                left = runQueued();
            } finally {
                lock.unlock();
            }
            if (left) {
                onThreads(this::drain);
                return;
            }
        }
    }

    /** Queues {@code task} for a thread that is not the server thread, in the loop's order; never waits. */
    void handOver(Runnable task) {
        queue.add(new HandedOver(task));
        if (!lock.isHeldByCurrentThread()) {
            onThreads(this::drain);
        }
    }

    static synchronized void onThreads(Runnable task) {
        if (threads == null) {
            threads = new ThreadPoolExecutor(THREADS, THREADS, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "Open Bukkit Layer NMS handlers");
                t.setDaemon(true);
                return t;
            });
            threads.allowCoreThreadTimeOut(true);
        }
        threads.execute(task);
    }

    /** Ends the shared threads once what was handed over ran; false when it did not within {@code millis}. */
    static boolean shutdownThreads(long millis) {
        ThreadPoolExecutor ending;
        synchronized (InlineLoop.class) {
            ending = threads;
            threads = null;
        }
        if (ending == null) {
            return true;
        }
        ending.shutdown();
        try {
            return ending.awaitTermination(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The player's join listeners start: plugins' tasks wait for {@link #release}. */
    void hold() {
        synchronized (held) {
            heldSince = System.nanoTime() | 1;
        }
    }

    /** The join listeners ran: the tasks that waited run, in order. */
    void release() {
        synchronized (held) {
            queue.addAll(held);
            held.clear();
            heldSince = 0;
        }
        if (!lock.isHeldByCurrentThread()) {
            drain();
        }
    }

    @Override
    public void execute(Runnable task) {
        if (heldSince != 0 && !task.getClass().getName().startsWith("io.netty.")) {
            synchronized (held) {
                long since = heldSince;
                if (since != 0 && System.nanoTime() - since <= HOLD_NANOS) {
                    held.add(task);
                    return;
                }
            }
            release();
        }
        queue.add(task);
        if (!lock.isHeldByCurrentThread()) {
            drain();
        }
    }

    @Override
    public boolean inEventLoop(Thread thread) {
        return lock.owner() == thread;
    }

    /**
     * A due task as {@link #execute}d: the timer thread never blocks on the lock, because the
     * network thread holding it may wait for the layer's lock, whose holder may wait for the
     * timer thread.
     */
    private Runnable locked(Runnable task) {
        return () -> execute(task);
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
        return VirtualChannel.timers().schedule(locked(command), delay, unit);
    }

    @Override
    public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
        return VirtualChannel.timers()
                .schedule(
                        () -> call(() -> {
                            try {
                                return callable.call();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }),
                        delay,
                        unit);
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
        return VirtualChannel.timers().scheduleAtFixedRate(locked(command), initialDelay, period, unit);
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
        return VirtualChannel.timers().scheduleWithFixedDelay(locked(command), initialDelay, delay, unit);
    }

    @Override
    public ChannelFuture register(Channel channel) {
        return register(new DefaultChannelPromise(channel, this));
    }

    @Override
    public ChannelFuture register(ChannelPromise promise) {
        promise.channel().unsafe().register(this, promise);
        return promise;
    }

    @Override
    @Deprecated
    public ChannelFuture register(Channel channel, ChannelPromise promise) {
        channel.unsafe().register(this, promise);
        return promise;
    }

    @Override
    public boolean isShuttingDown() {
        return false;
    }

    @Override
    public Future<?> shutdownGracefully(long quietPeriod, long timeout, TimeUnit unit) {
        return termination;
    }

    @Override
    public Future<?> terminationFuture() {
        return termination;
    }

    @Override
    @Deprecated
    public void shutdown() {}

    @Override
    public boolean isShutdown() {
        return false;
    }

    @Override
    public boolean isTerminated() {
        return false;
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) {
        return false;
    }
}
