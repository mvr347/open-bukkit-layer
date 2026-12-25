// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.Style;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Clientbound play packets the layer builds itself (the scoreboards of plugins, which only their
 * viewers' clients know): their fields in the server's protocol, sent through the server's packet
 * interface in order with its own packets.
 */
final class ClientPackets {
    private ClientPackets() {}

    private static final Map<String, Integer> IDS = new ConcurrentHashMap<>();

    /** The packet id of a clientbound play packet by name in the server's version; -1 when unknown. */
    private static int id(String name) {
        return IDS.computeIfAbsent(name, n -> {
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            return SoulNetwork.packet_id(
                                    Native.plugin,
                                    SoulNetwork.PACKET_STATE_PLAY,
                                    SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                                    s.str(n),
                                    out)
                            == SoulCore.STATUS_OK
                    ? out.get(JAVA_INT, 0)
                    : -1;
        });
    }

    /** A packet's id and fields, ready to send to any number of players. */
    record Packet(byte[] body) {}

    /** Encodes a packet once (its fields written by {@code fields}); null when the server does not know it. */
    static Packet of(String name, Buf fields) {
        int id = id(name);
        if (id < 0) {
            return null;
        }
        Buf b = new Buf();
        b.varInt(id);
        b.out.writeBytes(fields.out.toByteArray());
        return new Packet(b.out.toByteArray());
    }

    /** Sends a packet to a player; false when the player is not online. */
    static boolean send(UUID player, Packet packet) {
        return send(player, packet, 0);
    }

    /** Sends a packet to a player with {@code packet_send} flags; false when the player is not online. */
    static boolean send(UUID player, Packet packet, int flags) {
        if (packet == null) {
            return false;
        }
        var s = Native.scratch();
        byte[] b = packet.body;
        MemorySegment data = s.alloc(b.length);
        MemorySegment.copy(b, 0, data, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, b.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(java.lang.foreign.ValueLayout.ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulCore.Bytes.len, b.length);
        return SoulNetwork.send(Native.plugin, s.uuid(player), bytes, flags) == SoulCore.STATUS_OK;
    }

    /** Packet fields in the protocol's encoding. */
    static final class Buf {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final DataOutputStream data = new DataOutputStream(out);

        Buf varInt(int value) {
            while ((value & ~0x7F) != 0) {
                out.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            out.write(value);
            return this;
        }

        Buf varLong(long value) {
            while ((value & ~0x7FL) != 0) {
                out.write((int) ((value & 0x7F) | 0x80));
                value >>>= 7;
            }
            out.write((int) value);
            return this;
        }

        Buf bool(boolean b) {
            out.write(b ? 1 : 0);
            return this;
        }

        Buf i32(int v) {
            for (int shift = 24; shift >= 0; shift -= 8) {
                out.write(v >>> shift);
            }
            return this;
        }

        Buf i64(long v) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) (v >>> shift));
            }
            return this;
        }

        Buf f64(double d) {
            return i64(Double.doubleToLongBits(d));
        }

        Buf u8(int b) {
            out.write(b);
            return this;
        }

        Buf f32(float f) {
            int bits = Float.floatToIntBits(f);
            out.write(bits >>> 24);
            out.write(bits >>> 16);
            out.write(bits >>> 8);
            out.write(bits);
            return this;
        }

        Buf uuid(UUID id) {
            long[] halves = {id.getMostSignificantBits(), id.getLeastSignificantBits()};
            for (long l : halves) {
                for (int shift = 56; shift >= 0; shift -= 8) {
                    out.write((int) (l >>> shift));
                }
            }
            return this;
        }

        Buf string(String s) {
            byte[] utf = s.getBytes(StandardCharsets.UTF_8);
            varInt(utf.length);
            out.writeBytes(utf);
            return this;
        }

        /** A text component: its network NBT (a nameless root tag). */
        Buf component(Component c) {
            nbt(JsonParser.parseString(Texts.json(c == null ? Component.empty() : c)));
            return this;
        }

        /** A style as the compound of its fields (a styled number format). */
        Buf style(Style style) {
            JsonElement e = JsonParser.parseString(Texts.json(Component.text("", style)));
            JsonObject o = e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
            o.remove("text");
            nbt(o);
            return this;
        }

        /** A list of strings with its length. */
        Buf strings(java.util.Collection<String> list) {
            varInt(list.size());
            for (String s : list) {
                string(s);
            }
            return this;
        }

        /** A JSON value as network NBT, as Vanilla's NBT codec writes the same value. */
        private void nbt(JsonElement e) {
            try {
                data.writeByte(type(e));
                payload(e);
            } catch (IOException x) {
                throw new UncheckedIOException(x);
            }
        }

        private static int type(JsonElement e) {
            if (e.isJsonObject()) {
                return 10;
            }
            if (e.isJsonArray()) {
                return 9;
            }
            if (e.isJsonNull()) {
                return 10;
            }
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return 1;
            }
            if (p.isNumber()) {
                BigDecimal d = p.getAsBigDecimal();
                if (d.scale() <= 0 || d.stripTrailingZeros().scale() <= 0) {
                    try {
                        long l = d.longValueExact();
                        return l == (int) l ? 3 : 4;
                    } catch (ArithmeticException x) {
                        return 6;
                    }
                }
                return 6;
            }
            return 8;
        }

        private void payload(JsonElement e) throws IOException {
            if (e.isJsonNull()) {
                data.writeByte(0);
            } else if (e.isJsonObject()) {
                for (Map.Entry<String, JsonElement> m : e.getAsJsonObject().entrySet()) {
                    if (m.getValue().isJsonNull()) {
                        continue;
                    }
                    data.writeByte(type(m.getValue()));
                    data.writeUTF(m.getKey());
                    payload(m.getValue());
                }
                data.writeByte(0);
            } else if (e.isJsonArray()) {
                JsonArray a = e.getAsJsonArray();
                int t = a.isEmpty() ? 0 : type(a.get(0));
                boolean mixed = false;
                for (JsonElement x : a) {
                    mixed |= type(x) != t;
                }
                // Mixed lists as Vanilla writes them: every element a compound, others wrapped under "".
                data.writeByte(mixed ? 10 : t);
                data.writeInt(a.size());
                for (JsonElement x : a) {
                    if (mixed && type(x) != 10) {
                        JsonObject w = new JsonObject();
                        w.add("", x);
                        payload(w);
                    } else {
                        payload(x);
                    }
                }
            } else {
                JsonPrimitive p = e.getAsJsonPrimitive();
                switch (type(p)) {
                    case 1 -> data.writeByte(p.getAsBoolean() ? 1 : 0);
                    case 3 -> data.writeInt(p.getAsInt());
                    case 4 -> data.writeLong(p.getAsLong());
                    case 6 -> data.writeDouble(p.getAsDouble());
                    default -> data.writeUTF(p.getAsString());
                }
            }
        }
    }
}
