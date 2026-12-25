// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * What a plugin's object keeps here of which the server holds a part (an NPC's slots, whose held
 * one is its hand on the server; a merchant's offers, which an open menu runs), used by several
 * threads. A call to the server may wait for the world's owner, and that owner may be in a
 * listener that uses the same object: so no lock is held during one. Instead every change is
 * written down first and counts once the server took it:
 *
 * <ul>
 *   <li>A refused change is taken out again and leaves nothing behind.
 *   <li>Writes of two threads may reach the server in the other order. A writer therefore looks
 *       after its write whether something changed meanwhile and then writes again what the server
 *       has to hold now; the last write to arrive is always the current state.
 *   <li>A read's answer only counts when nothing changed while it was asked for.
 *   <li>What a callback writes in an event the server may apply only later, and another thread can
 *       reach the world before that: until the callback ends, such a thread gets the state here.
 * </ul>
 *
 * The state is immutable: a change is a function of the state before, without calls to the server.
 */
final class ServerState<S> {
    /** The server's part of a state. */
    interface Server<S> {
        /** What the server's part says now, as a change of the state; null when the server cannot answer. */
        UnaryOperator<S> read(S known);

        /** Makes the server hold its part of {@code state}; throws when it refuses. */
        void write(S state);
    }

    private final Server<S> server;
    private S state;
    /** The changes the server has not taken yet, in order. */
    private final List<UnaryOperator<S>> pending = new ArrayList<>(2);
    /** Counts the changes of {@link #state} and {@link #pending}. */
    private long version;
    /** The threads that write now. One whose write was overtaken may lay an older state over the current one for a moment. */
    private int writers;
    /** The server may hold an older part than {@link #state}: its last write was refused after the change counted. */
    private boolean behind;
    /** A callback that changed the state still runs: the server may not have applied its writes yet. */
    private boolean unsettled;
    /** Another thread changed the state meanwhile: the callback's own writes are not the newest. */
    private boolean contested;

    ServerState(S state, Server<S> server) {
        this.state = state;
        this.server = server;
    }

    /** The state as last known, without a call to the server. */
    synchronized S known() {
        return state;
    }

    /** The state with the server's part as it is now; as last known when the server cannot answer. */
    S read() {
        return ask(null);
    }

    /** Changes the state here only, when {@code here} finds that the server's part has nothing to do with it; else false. */
    synchronized boolean changeHere(Predicate<S> here, UnaryOperator<S> change) {
        S s = state;
        for (int i = 0; ; i++) {
            if (!here.test(s)) return false;
            if (i == pending.size()) break;
            s = pending.get(i).apply(s);
        }
        state = change.apply(state);
        version++;
        contested |= unsettled && !Ctx.mine();
        return true;
    }

    /** Changes the state and the server's part of it; {@code fresh}: from the server's part as it is now. */
    void change(UnaryOperator<S> change, boolean fresh) {
        if (fresh) ask(change);
        else add(change);
        write(change);
    }

    /** Writes until the server has the current state; {@code change} is this thread's own, null for none. */
    private void write(UnaryOperator<S> change) {
        synchronized (this) {
            writers++;
        }
        try {
            boolean older = change == null;
            while (true) {
                S wanted;
                List<UnaryOperator<S>> seen;
                long at;
                synchronized (this) {
                    wanted = wanted();
                    seen = List.copyOf(pending);
                    at = version;
                }
                try {
                    server.write(wanted);
                } catch (RuntimeException | Error e) {
                    synchronized (this) {
                        if (forget(change)) {
                            version++;
                            throw e;
                        }
                        // Another thread's write brought this change already; what this one wrote may lie over it.
                        behind |= older;
                        return;
                    }
                }
                if (written(seen, at)) return;
                older = true;
            }
        } finally {
            synchronized (this) {
                writers--;
            }
        }
    }

    /** The server took the state with the changes {@code seen}; whether that is still the current one. */
    private synchronized boolean written(List<UnaryOperator<S>> seen, long at) {
        for (UnaryOperator<S> taken : seen) {
            if (forget(taken)) state = taken.apply(state);
        }
        if (Ctx.mine()) {
            if (!unsettled) Ctx.atEnd(this::settle);
            unsettled = true;
        } else {
            contested |= unsettled;
        }
        if (version != at) return false;
        behind = false;
        return true;
    }

    private synchronized void settle() {
        unsettled = false;
        contested = false;
    }

    private synchronized void add(UnaryOperator<S> change) {
        // Fails here, before anything is written down, for a change that does not fit the state.
        var _ = change.apply(wanted());
        pending.add(change);
        version++;
    }

    private S wanted() {
        S s = state;
        for (UnaryOperator<S> change : pending) s = change.apply(s);
        return s;
    }

    private boolean forget(UnaryOperator<S> change) {
        for (int i = 0; i < pending.size(); i++) {
            if (pending.get(i) == change) {
                pending.remove(i);
                return true;
            }
        }
        return false;
    }

    /** Takes over the server's part, then writes {@code change} down in the same moment (null: none). */
    private S ask(UnaryOperator<S> change) {
        while (true) {
            S known;
            long at;
            boolean late;
            synchronized (this) {
                late = behind && writers == 0;
                if (!late && (writers > 0 || !pending.isEmpty() || unsettled && (contested || !Ctx.mine()))) {
                    // The server's part is being written: what it said now may be older.
                    if (change != null) add(change);
                    return state;
                }
                known = state;
                at = version;
            }
            if (late) {
                write(null);
                synchronized (this) {
                    if (behind) {
                        // It still cannot take it.
                        if (change != null) add(change);
                        return state;
                    }
                }
                continue;
            }
            UnaryOperator<S> now = null;
            RuntimeException failed = null;
            try {
                now = server.read(known);
            } catch (RuntimeException e) {
                failed = e;
            }
            synchronized (this) {
                if (version != at || writers > 0) continue;
                if (failed != null) throw failed;
                if (now != null) {
                    state = now.apply(state);
                    version++;
                }
                if (change != null) add(change);
                return state;
            }
        }
    }
}
