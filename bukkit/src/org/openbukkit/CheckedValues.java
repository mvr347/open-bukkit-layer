// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.AbstractCollection;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.Optional;
import java.util.Spliterator;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import java.util.stream.Collector;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * A view of a map's values whose {@code stream().allMatch(..)} is a plain loop: Bukkit's damage
 * event checks both of its modifier maps that way each time one is made, and a stream pipeline
 * over seven values costs more than the rest of the event. Everything else is the view's own.
 */
class CheckedValues<V> extends AbstractCollection<V> {
    private final Collection<V> values;

    CheckedValues(Collection<V> values) {
        this.values = values;
    }

    @Override
    public Iterator<V> iterator() {
        return values.iterator();
    }

    @Override
    public int size() {
        return values.size();
    }

    @Override
    public Stream<V> stream() {
        return new LoopStream<>(this);
    }

    /** What {@code stream().allMatch(p)} answers. */
    boolean all(Predicate<? super V> p) {
        for (V v : values) {
            if (!p.test(v)) {
                return false;
            }
        }
        return true;
    }

    /** The stream of a collection, answering {@code allMatch} itself; one use, as any stream. */
    private static final class LoopStream<T> implements Stream<T> {
        private final CheckedValues<T> source;
        private boolean used;

        LoopStream(CheckedValues<T> source) {
            this.source = source;
        }

        private void use() {
            if (used) {
                throw new IllegalStateException("stream has already been operated upon or closed");
            }
            used = true;
        }

        /** The collection's own stream, for every other operation. */
        private Stream<T> own() {
            use();
            return source.values.stream();
        }

        @Override
        public boolean allMatch(Predicate<? super T> p) {
            use();
            return source.all(p);
        }

        @Override
        public Stream<T> filter(Predicate<? super T> p) {
            return own().filter(p);
        }

        @Override
        public <R> Stream<R> map(Function<? super T, ? extends R> f) {
            return own().map(f);
        }

        @Override
        public IntStream mapToInt(ToIntFunction<? super T> f) {
            return own().mapToInt(f);
        }

        @Override
        public LongStream mapToLong(ToLongFunction<? super T> f) {
            return own().mapToLong(f);
        }

        @Override
        public DoubleStream mapToDouble(ToDoubleFunction<? super T> f) {
            return own().mapToDouble(f);
        }

        @Override
        public <R> Stream<R> flatMap(Function<? super T, ? extends Stream<? extends R>> f) {
            return own().flatMap(f);
        }

        @Override
        public IntStream flatMapToInt(Function<? super T, ? extends IntStream> f) {
            return own().flatMapToInt(f);
        }

        @Override
        public LongStream flatMapToLong(Function<? super T, ? extends LongStream> f) {
            return own().flatMapToLong(f);
        }

        @Override
        public DoubleStream flatMapToDouble(Function<? super T, ? extends DoubleStream> f) {
            return own().flatMapToDouble(f);
        }

        @Override
        public Stream<T> distinct() {
            return own().distinct();
        }

        @Override
        public Stream<T> sorted() {
            return own().sorted();
        }

        @Override
        public Stream<T> sorted(Comparator<? super T> c) {
            return own().sorted(c);
        }

        @Override
        public Stream<T> peek(Consumer<? super T> action) {
            return own().peek(action);
        }

        @Override
        public Stream<T> limit(long n) {
            return own().limit(n);
        }

        @Override
        public Stream<T> skip(long n) {
            return own().skip(n);
        }

        @Override
        public void forEach(Consumer<? super T> action) {
            own().forEach(action);
        }

        @Override
        public void forEachOrdered(Consumer<? super T> action) {
            own().forEachOrdered(action);
        }

        @Override
        public Object[] toArray() {
            return own().toArray();
        }

        @Override
        public <A> A[] toArray(IntFunction<A[]> make) {
            return own().toArray(make);
        }

        @Override
        public T reduce(T identity, BinaryOperator<T> op) {
            return own().reduce(identity, op);
        }

        @Override
        public Optional<T> reduce(BinaryOperator<T> op) {
            return own().reduce(op);
        }

        @Override
        public <U> U reduce(U identity, BiFunction<U, ? super T, U> op, BinaryOperator<U> combine) {
            return own().reduce(identity, op, combine);
        }

        @Override
        public <R> R collect(Supplier<R> make, BiConsumer<R, ? super T> add, BiConsumer<R, R> combine) {
            return own().collect(make, add, combine);
        }

        @Override
        public <R, A> R collect(Collector<? super T, A, R> collector) {
            return own().collect(collector);
        }

        @Override
        public Optional<T> min(Comparator<? super T> c) {
            return own().min(c);
        }

        @Override
        public Optional<T> max(Comparator<? super T> c) {
            return own().max(c);
        }

        @Override
        public long count() {
            return own().count();
        }

        @Override
        public boolean anyMatch(Predicate<? super T> p) {
            return own().anyMatch(p);
        }

        @Override
        public boolean noneMatch(Predicate<? super T> p) {
            return own().noneMatch(p);
        }

        @Override
        public Optional<T> findFirst() {
            return own().findFirst();
        }

        @Override
        public Optional<T> findAny() {
            return own().findAny();
        }

        @Override
        public Iterator<T> iterator() {
            return own().iterator();
        }

        @Override
        public Spliterator<T> spliterator() {
            return own().spliterator();
        }

        @Override
        public boolean isParallel() {
            return false;
        }

        @Override
        public Stream<T> sequential() {
            return own();
        }

        @Override
        public Stream<T> parallel() {
            return own().parallel();
        }

        @Override
        public Stream<T> unordered() {
            return own().unordered();
        }

        @Override
        public Stream<T> onClose(Runnable handler) {
            return own().onClose(handler);
        }

        @Override
        public void close() {
            used = true;
        }
    }
}
