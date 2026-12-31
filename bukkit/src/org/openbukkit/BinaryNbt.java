// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UTFDataFormatException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads and writes Vanilla's binary NBT (uncompressed, a named root compound) as the values {@link Snbt} uses. */
final class BinaryNbt {
    private BinaryNbt() {}

    /** Vanilla's deepest nesting of tags. */
    private static final int MAX_DEPTH = 512;

    /**
     * The bytes read and what is still allowed: a length is checked against the bytes that are left
     * before anything is allocated for it; the size of the values and the nesting are counted as
     * Vanilla's {@code NbtAccounter} counts them.
     */
    private static final class In extends DataInputStream {
        private long left;
        private int depth;

        In(byte[] bytes, long quota, int depth) {
            super(new ByteArrayInputStream(bytes));
            this.left = quota;
            this.depth = depth;
        }

        void account(long bytes) throws IOException {
            left -= bytes;
            if (left < 0) {
                throw new IOException("The NBT tag is too big");
            }
        }

        void push() throws IOException {
            if (--depth < 0) {
                throw new IOException("The NBT tag is nested too deep");
            }
        }

        void pop() {
            depth++;
        }

        /** The length of an array or list whose elements take at least {@code size} bytes each. */
        int length(int size) throws IOException {
            int n = readInt();
            if (n < 0 || (long) n * size > available()) {
                throw new IOException("Bad NBT length " + n);
            }
            return n;
        }

        String string() throws IOException {
            String s = readUTF();
            account(2L * s.length());
            return s;
        }
    }

    private static In in(byte[] bytes) {
        return new In(bytes, Long.MAX_VALUE, MAX_DEPTH);
    }

    /** The root compound; empty for no bytes. */
    static Map<String, Object> read(byte[] bytes) {
        return read(bytes, true);
    }

    /** Network compounds omit the root name. */
    static Map<String, Object> read(byte[] bytes, boolean named) {
        if (bytes == null || bytes.length == 0) {
            return new LinkedHashMap<>();
        }
        try (In in = in(bytes)) {
            if (in.readByte() != 10) {
                throw new IllegalArgumentException("The NBT root is not a compound");
            }
            if (named) in.readUTF();
            return compound(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A root compound as {@code NbtIo.read} reads it: an {@link java.io.EOFException} for too
     * few bytes, an {@link IOException} for a root that is no compound or a broken tag.
     */
    static Map<String, Object> readRoot(byte[] bytes) throws IOException {
        try (In in = in(bytes)) {
            // as Vanilla's NbtIo.read: the root's name and payload first, then its type
            byte type = in.readByte();
            if (type != 0) {
                in.readUTF();
                if (type == 10) {
                    return compound(in);
                }
                value(in, type);
            }
            throw new IOException("Root tag must be a named compound tag");
        } catch (IllegalArgumentException e) {
            throw new IOException(e);
        }
    }

    private static Map<String, Object> compound(In in) throws IOException {
        in.push();
        in.account(48);
        Map<String, Object> out = new LinkedHashMap<>();
        for (byte type = in.readByte(); type != 0; type = in.readByte()) {
            in.account(28);
            String name = in.string();
            if (out.put(name, value(in, type)) == null) {
                in.account(36);
            }
        }
        in.pop();
        return out;
    }

    private static Object value(In in, byte type) throws IOException {
        // what Vanilla counts for the tag itself; the content follows
        in.account(
                switch (type) {
                    case 1 -> 9;
                    case 2 -> 10;
                    case 3, 5 -> 12;
                    case 4, 6 -> 16;
                    case 7, 11, 12 -> 24;
                    case 8, 9 -> 36;
                    default -> 0;
                });
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> {
                byte[] a = new byte[in.length(1)];
                in.account(a.length);
                in.readFully(a);
                yield a;
            }
            case 8 -> in.string();
            case 9 -> {
                in.push();
                byte element = in.readByte();
                // every element takes a byte at least
                int n = in.length(1);
                in.account(4L * n);
                List<Object> l = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    Object item = value(in, element);
                    l.add(item instanceof Map<?, ?> m && listWrapper(m) ? m.get("") : item);
                }
                in.pop();
                yield l;
            }
            case 10 -> compound(in);
            case 11 -> {
                int[] a = new int[in.length(4)];
                in.account(4L * a.length);
                for (int i = 0; i < a.length; i++) {
                    a[i] = in.readInt();
                }
                yield a;
            }
            case 12 -> {
                long[] a = new long[in.length(8)];
                in.account(8L * a.length);
                for (int i = 0; i < a.length; i++) {
                    a[i] = in.readLong();
                }
                yield a;
            }
            default -> throw new IllegalArgumentException("Unknown NBT tag type " + type);
        };
    }

    /**
     * A network tag (its type, then its value, no name; Vanilla's optional tag): null for none.
     * At most {@code quota} bytes as Vanilla counts them, nested {@code depth} deep.
     */
    static Object readNetwork(byte[] bytes, long quota, int depth) {
        if (bytes == null || bytes.length == 0 || bytes[0] == 0) {
            return null;
        }
        try (In in = new In(bytes, quota, depth)) {
            return value(in, in.readByte());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The bytes written, with {@link java.io.DataOutput}'s forms of the values. */
    private static final class Out {
        private byte[] buf = new byte[512];
        private int n;
        /** Whether a string had half a surrogate pair, which UTF-8 cannot express. */
        private boolean halfPair;
        /** Whether a string did not fit: it is written empty, as Vanilla saves it. */
        private boolean tooLong;

        private int room(int bytes) {
            int at = n;
            if (bytes > buf.length - at) {
                buf = Arrays.copyOf(
                        buf, Math.max(Math.addExact(at, bytes), (int) Math.min(2L * buf.length, MAX_ARRAY)));
            }
            n = at + bytes;
            return at;
        }

        private static final int MAX_ARRAY = Integer.MAX_VALUE - 8;

        private static final VarHandle SHORT =
                MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
        private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
        private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

        void writeByte(int v) {
            int at = room(1);
            buf[at] = (byte) v;
        }

        void writeShort(int v) {
            int at = room(2);
            SHORT.set(buf, at, (short) v);
        }

        void writeInt(int v) {
            int at = room(4);
            INT.set(buf, at, v);
        }

        void writeLong(long v) {
            int at = room(8);
            LONG.set(buf, at, v);
        }

        void write(byte[] a) {
            int at = room(a.length);
            System.arraycopy(a, 0, buf, at, a.length);
        }

        void writeUTF(String s) {
            int length = s.length();
            long bytes = length;
            for (int i = 0; i < length; i++) {
                char c = s.charAt(i);
                if (c >= 0x80 || c == 0) {
                    bytes += c >= 0x800 ? 2 : 1;
                    if (Character.isSurrogate(c)) {
                        halfPair |= Character.isHighSurrogate(c)
                                ? i + 1 == length || !Character.isLowSurrogate(s.charAt(i + 1))
                                : i == 0 || !Character.isHighSurrogate(s.charAt(i - 1));
                    }
                }
            }
            if (bytes > LONGEST_TEXT) {
                tooLong = true;
                writeShort(0);
                return;
            }
            writeShort((int) bytes);
            int at = room((int) bytes);
            byte[] b = buf;
            for (int i = 0; i < length; i++) {
                char c = s.charAt(i);
                if (c < 0x80 && c != 0) {
                    b[at++] = (byte) c;
                } else if (c < 0x800) {
                    b[at++] = (byte) (0xc0 | (c >> 6));
                    b[at++] = (byte) (0x80 | (c & 0x3f));
                } else {
                    b[at++] = (byte) (0xe0 | (c >> 12));
                    b[at++] = (byte) (0x80 | ((c >> 6) & 0x3f));
                    b[at++] = (byte) (0x80 | (c & 0x3f));
                }
            }
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, n);
        }
    }

    /** Any value as a network tag: its type, then its value, no name. */
    static byte[] writeNetwork(Object tag) {
        Out out = new Out();
        out.writeByte(type(tag));
        writeValue(out, tag);
        if (out.tooLong) {
            throw new UncheckedIOException(new UTFDataFormatException("An NBT string is too long"));
        }
        return out.toByteArray();
    }

    /** The most bytes of modified UTF-8 a string has in the format. */
    private static final int LONGEST_TEXT = 65_535;

    /** A string of at most this many characters always fits: each takes three bytes at most. */
    static final int ALWAYS_FITS = LONGEST_TEXT / 3;

    /** Whether a string fits into the format. */
    private static boolean fits(String s) {
        int length = s.length();
        if (length <= ALWAYS_FITS) return true;
        long bytes = length;
        for (int i = 0; i < length; i++) {
            char c = s.charAt(i);
            if (c >= 0x80 || c == 0) bytes += c >= 0x800 ? 2 : 1;
        }
        return bytes <= LONGEST_TEXT;
    }

    /**
     * A value as it is after it was saved: strings too long for the format are empty, all others
     * stay. The value itself when all fit.
     */
    static Object saved(Object v) {
        return switch (v) {
            case String s -> fits(s) ? s : "";
            case Map<?, ?> m -> {
                Map<Object, Object> out = null;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    Object key = saved(e.getKey());
                    Object value = e.getValue() == null ? null : saved(e.getValue());
                    if (out == null && (key != e.getKey() || value != e.getValue())) {
                        out = new java.util.LinkedHashMap<>(m);
                    }
                    if (out != null) {
                        if (key != e.getKey()) out.remove(e.getKey());
                        out.put(key, value);
                    }
                }
                yield out == null ? m : out;
            }
            case List<?> l -> {
                List<Object> out = null;
                for (int i = 0; i < l.size(); i++) {
                    Object value = l.get(i) == null ? null : saved(l.get(i));
                    if (value == l.get(i)) continue;
                    if (out == null) out = new java.util.ArrayList<>(l);
                    out.set(i, value);
                }
                yield out == null ? l : out;
            }
            default -> v;
        };
    }

    /** The root compound as binary NBT (an unnamed root); strings too long for it are empty, as Vanilla writes them. */
    static byte[] write(Map<String, Object> root) {
        Out out = new Out();
        out.writeByte(10);
        out.writeUTF("");
        writeCompound(out, root);
        return out.toByteArray();
    }

    /**
     * {@link #write} for a value the server also takes as SNBT text; null when it has no binary
     * form that means the same (a long or broken string, a value that is no NBT).
     */
    static byte[] writeOrNull(Map<String, Object> root) {
        Out out = new Out();
        try {
            out.writeByte(10);
            out.writeUTF("");
            writeCompound(out, root);
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
        return out.halfPair || out.tooLong ? null : out.toByteArray();
    }

    private static byte type(Object v) {
        return switch (v) {
            case Byte b -> 1;
            case Boolean b -> 1;
            case Short sh -> 2;
            case Integer i -> 3;
            case Long l -> 4;
            case Float f -> 5;
            case Double d -> 6;
            case byte[] a -> 7;
            case String str -> 8;
            case List<?> l -> 9;
            case Map<?, ?> m -> 10;
            case int[] a -> 11;
            case long[] a -> 12;
            default ->
                throw new IllegalArgumentException(
                        "No NBT value: " + v.getClass().getName());
        };
    }

    private static boolean listWrapper(Map<?, ?> m) {
        return m.size() == 1 && m.containsKey("");
    }

    private static byte elementType(List<?> list) {
        if (list.isEmpty()) return 0;
        byte first = type(list.getFirst());
        if (first != 10) {
            for (Object item : list) {
                if (type(item) != first) return 10;
            }
        }
        return first;
    }

    @SuppressWarnings("unchecked")
    private static void writeCompound(Out out, Map<String, Object> m) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            out.writeByte(type(e.getValue()));
            out.writeUTF(e.getKey());
            writeValue(out, e.getValue());
        }
        out.writeByte(0);
    }

    @SuppressWarnings("unchecked")
    private static void writeValue(Out out, Object v) {
        switch (v) {
            case Byte b -> out.writeByte(b);
            case Boolean b -> out.writeByte(b ? 1 : 0);
            case Short sh -> out.writeShort(sh);
            case Integer i -> out.writeInt(i);
            case Long l -> out.writeLong(l);
            case Float f -> out.writeInt(Float.floatToIntBits(f));
            case Double d -> out.writeLong(Double.doubleToLongBits(d));
            case byte[] a -> {
                out.writeInt(a.length);
                out.write(a);
            }
            case String str -> out.writeUTF(str);
            case List<?> l -> {
                byte element = elementType(l);
                out.writeByte(element);
                out.writeInt(l.size());
                for (Object o : l) {
                    // Mixed lists use compounds. Escape actual wrapper-shaped compounds once too.
                    if (element == 10 && (!(o instanceof Map<?, ?> m) || listWrapper(m))) {
                        writeCompound(out, Map.of("", o));
                    } else {
                        writeValue(out, o);
                    }
                }
            }
            case Map<?, ?> m -> writeCompound(out, (Map<String, Object>) m);
            case int[] a -> {
                out.writeInt(a.length);
                for (int i : a) {
                    out.writeInt(i);
                }
            }
            case long[] a -> {
                out.writeInt(a.length);
                for (long l : a) {
                    out.writeLong(l);
                }
            }
            default ->
                throw new IllegalArgumentException(
                        "No NBT value: " + v.getClass().getName());
        }
    }
}
