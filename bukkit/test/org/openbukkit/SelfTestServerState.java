// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * State the server holds a part of ({@link ServerState}): while one thread waits for the world,
 * the world's own thread uses the same state without waiting; its later change wins over the
 * waiting thread's older write, a refused change leaves nothing, and one that another thread's
 * write brought to the server is not taken back.
 */
final class SelfTestServerState {
    private SelfTestServerState() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** The server's part of a text: calls of other threads than the world's wait until the world is free. */
    private static final class World implements ServerState.Server<String> {
        final Thread owner = Thread.currentThread();
        final CountDownLatch waiting = new CountDownLatch(1);
        final CountDownLatch free = new CountDownLatch(1);
        volatile String has = "a";
        volatile String refuses = "";
        /** Runs once, right after the next write arrived. */
        volatile Runnable landed;
        /** What the owner wrote in an event, applied later; null for nothing. */
        volatile String queued;

        volatile boolean inEvent;

        private void enter() {
            if (Thread.currentThread() == owner) return;
            waiting.countDown();
            try {
                if (!free.await(20, TimeUnit.SECONDS)) throw new AssertionError("the world never came free");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public UnaryOperator<String> read(String known) {
            enter();
            String now = has;
            return s -> now;
        }

        @Override
        public void write(String state) {
            enter();
            if (refuses.contains(state)) throw new IllegalStateException("refused");
            if (inEvent && Thread.currentThread() == owner) {
                queued = state;
                return;
            }
            has = state;
            Runnable then = landed;
            landed = null;
            if (then != null) then.run();
        }
    }

    /** Starts {@code change} on a thread that then waits for the world; what it threw is in {@code thrown[0]}. */
    private static Thread waiting(World world, Runnable change, Throwable[] thrown) throws InterruptedException {
        Thread t = new Thread(() -> {
            try {
                change.run();
            } catch (Throwable e) {
                thrown[0] = e;
            }
        });
        t.setDaemon(true);
        t.start();
        check(world.waiting.await(20, TimeUnit.SECONDS), "the thread waits for the world");
        return t;
    }

    static void run() throws InterruptedException {
        World world = new World();
        ServerState<String> state = new ServerState<>("", world);
        Throwable[] thrown = new Throwable[1];
        Thread t = waiting(world, () -> state.change(s -> s + "b", true), thrown);
        check(state.read().equals("a"), "the world's thread reads while another one waits for the world");
        state.change(s -> "c", false);
        check(state.read().equals("c") && world.has.equals("c"), "it changes the state meanwhile");
        world.free.countDown();
        t.join(20_000);
        check(
                thrown[0] == null && state.read().equals("cb") && world.has.equals("cb"),
                "the waiting change then applies to the state as it is, not to the one it saw first");

        World late = new World();
        ServerState<String> written = new ServerState<>("a", late);
        t = waiting(late, () -> written.change(s -> "old", false), thrown);
        written.change(s -> "new", false);
        String[] between = new String[2];
        late.landed = () -> {
            between[0] = late.has;
            between[1] = written.read();
        };
        late.free.countDown();
        t.join(20_000);
        check(
                thrown[0] == null && late.has.equals("new") && written.read().equals("new"),
                "an older write that arrives last is written over with the current state");
        check(
                between[0].equals("old") && between[1].equals("new"),
                "nobody takes the older one for the state in between");

        World refusing = new World();
        refusing.refuses = "x";
        ServerState<String> kept = new ServerState<>("a", refusing);
        t = waiting(refusing, () -> kept.change(s -> "x", false), thrown);
        check(kept.read().equals("a"), "a change the server has not taken is not seen");
        refusing.free.countDown();
        t.join(20_000);
        check(
                thrown[0] instanceof IllegalStateException && kept.read().equals("a"),
                "a refused change throws and leaves nothing");

        thrown[0] = null;
        World brought = new World();
        ServerState<String> both = new ServerState<>("", brought);
        t = waiting(brought, () -> both.change(s -> s + "1", false), thrown);
        both.change(s -> s + "2", false);
        brought.refuses = "1 12";
        brought.free.countDown();
        t.join(20_000);
        check(
                thrown[0] == null && both.known().equals("12"),
                "a change that came with another thread's write stays when its own write is refused");
        event();
    }

    /** A thread that reaches the world after an event, but before the event's writes applied. */
    private static void event() throws InterruptedException {
        World world = new World();
        ServerState<String> state = new ServerState<>("a", world);
        Ctx.set(java.lang.foreign.MemorySegment.ofAddress(8));
        try {
            world.inEvent = true;
            state.change(s -> "b", false);
            world.inEvent = false;
            world.free.countDown();
            String[] saw = new String[1];
            Thread t = new Thread(() -> {
                saw[0] = state.read();
                state.change(s -> s + "c", true);
            });
            t.start();
            t.join(20_000);
            check("b".equals(saw[0]), "another thread sees what an event wrote before the server applied it");
            check(world.has.equals("bc"), "and changes that state, not the older one");
            world.has = "older";
            check(state.read().equals("bc"), "the callback then sees the other thread's change");
        } finally {
            Ctx.set(java.lang.foreign.MemorySegment.NULL);
        }
        world.has = "game";
        check(state.read().equals("game"), "after the callback the server answers again");
    }
}
