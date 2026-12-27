// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;

/**
 * A text, a stack or a list of stacks of a native event that other plugins of the server set too:
 * what they set between two stages goes to the Bukkit event before the next one ({@link #read}),
 * and what the listeners changed goes back after each ({@link #write}). Without the first a
 * listener would bring back items another plugin took. Servers that keep the event's first value
 * for later handlers show no change here.
 */
final class Shared<T> {
    /** How the server's event has it and how the Bukkit event does. */
    record Ends<T>(Supplier<T> theirs, Supplier<T> ours, Consumer<T> set, Consumer<T> send) {}

    private final MemorySegment record;
    /** The stack handle, or where the text or list starts: another one after each change. */
    private final long at;

    private final Ends<T> ends;
    private final BiPredicate<T, T> same;
    private final UnaryOperator<T> copy;
    private long left;
    /** What the server's event holds, as far as this one knows. */
    private T known;

    private boolean sent;

    private Shared(
            MemorySegment record, long at, Ends<T> ends, T first, BiPredicate<T, T> same, UnaryOperator<T> copy) {
        this.record = record;
        this.at = at;
        this.ends = ends;
        this.same = same;
        this.copy = copy;
        known = copy.apply(first);
        keepNow();
    }

    /** A plain text; {@code out} its {@code TextOut}. */
    static Shared<String> text(
            MemorySegment e, long at, long out, Supplier<String> ours, Consumer<String> set, String first) {
        Consumer<String> send = s -> Events.setText(e.get(ADDRESS, out), s, SoulCore.TEXT_FORMAT_PLAIN);
        return new Shared<>(
                e,
                at,
                new Ends<>(() -> Events.str(e, at), ours, set, send),
                first,
                Objects::equals,
                UnaryOperator.identity());
    }

    /** A message; null and the server's empty text: none is shown. */
    static Shared<Component> message(
            MemorySegment e, long at, long out, Supplier<Component> ours, Consumer<Component> set, Component first) {
        Supplier<Component> theirs = () -> {
            String json = Events.str(e, at);
            return json.isEmpty() ? null : Events.fromJson(json);
        };
        Consumer<Component> send =
                c -> Events.setText(e.get(ADDRESS, out), c == null ? "" : Texts.json(c), SoulCore.TEXT_FORMAT_JSON);
        return new Shared<>(
                e, at, new Ends<>(theirs, ours, set, send), first, Objects::equals, UnaryOperator.identity());
    }

    /** Stacks that drop; {@code out} their {@code ItemsOut}. */
    static Shared<List<ItemStack>> stacks(
            MemorySegment e, long at, long out, Supplier<List<ItemStack>> ours, Consumer<List<ItemStack>> set) {
        return stacks(
                e,
                at,
                new Ends<>(
                        () -> WorldEvents.stacks(e, at),
                        ours,
                        set,
                        s -> WorldEvents.setStacks(e.get(ADDRESS, out), s)));
    }

    /** {@link #stacks(MemorySegment, long, long, Supplier, Consumer)} of an event whose list can be changed. */
    static Shared<List<ItemStack>> stacks(MemorySegment e, long at, long out, List<ItemStack> list) {
        return stacks(e, at, out, () -> list, now -> replace(list, now));
    }

    static Shared<List<ItemStack>> stacks(MemorySegment e, long at, Ends<List<ItemStack>> ends) {
        return new Shared<>(e, at, ends, ends.ours().get(), VItemStack::unchanged, WorldEvents::copies);
    }

    /** One stack, whose handle is in the record; null counts as an empty one. */
    static Shared<ItemStack> stack(
            MemorySegment e, long at, Supplier<ItemStack> ours, Consumer<ItemStack> set, ItemStack first) {
        Consumer<ItemStack> send = s -> e.set(JAVA_LONG, at, EventStacks.current.lend(s));
        return stack(e, at, ours, set, send, first);
    }

    /** {@link #stack(MemorySegment, long, Supplier, Consumer, ItemStack)} that goes back another way. */
    static Shared<ItemStack> stack(
            MemorySegment e,
            long at,
            Supplier<ItemStack> ours,
            Consumer<ItemStack> set,
            Consumer<ItemStack> send,
            ItemStack first) {
        Supplier<ItemStack> now = () -> Objects.requireNonNullElseGet(ours.get(), ItemStack::empty);
        return new Shared<>(
                e,
                at,
                new Ends<>(() -> WorldEvents.stack(e, at), now, set, send),
                first == null ? ItemStack.empty() : first,
                VItemStack::unchanged,
                ItemStack::clone);
    }

    static <E> void replace(List<E> list, List<E> now) {
        list.clear();
        list.addAll(now);
    }

    /** Before a stage: what another plugin set since the last one goes to the Bukkit event. */
    void read() {
        if (record.get(JAVA_LONG, at) == left) {
            return;
        }
        T theirs = ends.theirs().get();
        if (!same.test(theirs, known)) {
            try {
                ends.set().accept(theirs);
            } catch (IllegalArgumentException ex) {
                // no value of the Bukkit event, which keeps its own
            }
            // As the Bukkit event took it: only a listener's change goes back.
            known = copy.apply(ends.ours().get());
        }
    }

    /** After a stage: what is there now is no other plugin's change. */
    void keepNow() {
        left = record.get(JAVA_LONG, at);
    }

    /** Sends what the listeners changed. */
    void write() {
        T now = ends.ours().get();
        if (!same.test(now, known)) {
            send(now);
        }
    }

    /** Whether anything was sent: the server's event keeps that whatever else changes. */
    boolean sent() {
        return sent;
    }

    /** The server's event holds {@code now} by itself. */
    void assume(T now) {
        known = copy.apply(now);
    }

    /** Sends {@code now}, changed or not. */
    void send(T now) {
        sent = true;
        known = copy.apply(now);
        ends.send().accept(now);
    }
}
