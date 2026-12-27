// SPDX-License-Identifier: GPL-3.0-only
package com.comphenix.protocol.events;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.reflect.FieldAccessException;
import com.comphenix.protocol.reflect.StructureModifier;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.openbukkit.compat.protocollib.Codecs;
import org.openbukkit.compat.protocollib.Constant;
import org.openbukkit.compat.protocollib.Kind;
import org.openbukkit.compat.protocollib.Wire;

/**
 * A packet: its type and fields. On Soulshale a packet is its wire body (the server's protocol),
 * decoded on the first field access into the fields Soulshale maps for its type and encoded again
 * when a field changed. Bytes after the mapped fields are kept as they are.
 */
public class PacketContainer extends AbstractStructure implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Set<Kind> MUTABLE = EnumSet.of(
            Kind.COMPONENT,
            Kind.DATA_VALUES,
            Kind.INT_LIST,
            Kind.UUID_LIST,
            Kind.STRING_LIST,
            Kind.KEY_LIST,
            Kind.ITEM_LIST,
            Kind.ITEM,
            Kind.INFO_ACTIONS,
            Kind.INFO_DATA,
            Kind.MOVING_BLOCK,
            Kind.VECTOR,
            Kind.SHORT_ARRAY,
            Kind.BYTE_ARRAY,
            Kind.INT_ARRAY,
            Kind.LONG_ARRAY,
            Kind.BLOCK_DATA_ARRAY);

    private final PacketType type;
    private final transient Codecs.Codec codec;
    /** The packet as read; null for a new one. */
    private transient byte[] body;

    private transient Object[] values;
    /** Parts of the codec decoded so far; the reader is after them. */
    private transient int decoded;

    private transient Wire.In in;
    /** Why the next part could not be decoded; null while it can. */
    private transient RuntimeException failure;

    private transient boolean dirty;
    /** Mojang's packet object {@link #getHandle} gave out; null before. */
    private transient Object packet;
    /** The wire body {@link #packet} was decoded from. */
    private transient byte[] packetSource;
    /** {@link #packet}'s own wire body: another one later means a plugin changed the object. */
    private transient byte[] packetBody;

    private final transient Map<String, Object> meta = new ConcurrentHashMap<>();

    private final transient StructureModifier.Fields fields = new StructureModifier.Fields() {
        @Override
        public Object get(int slot) {
            Object v = value(slot);
            if (v instanceof Codecs.Raw) {
                throw new FieldAccessException("The Open Bukkit Layer keeps field " + slot + " ("
                        + codec.slot(slot).type() + ") of " + type.name() + " as its bytes: it maps no value of it");
            }
            if (MUTABLE.contains(codec.slot(slot).kind())) {
                dirty = true;
            }
            return v;
        }

        @Override
        public void set(int slot, Object value) {
            Object old = value(slot);
            if (old instanceof Codecs.Raw) {
                throw new FieldAccessException("The Open Bukkit Layer keeps field " + slot + " ("
                        + codec.slot(slot).type() + ") of " + type.name() + " as its bytes: it cannot be written");
            }
            Codecs.Slot s = codec.slot(slot);
            if (value == null && !nullable(s)) {
                throw new FieldAccessException(
                        "Open Bukkit Layer: field " + slot + " of " + type.name() + " cannot be null");
            }
            values[slot] = s.kind() == Kind.ENUM && value != null ? Constant.of(s.type(), s.constants(), value) : value;
            dirty = true;
        }

        @Override
        public int[] slots(Class<?> wanted) {
            return slotsOf(s -> s.kind().matches(wanted) && enumMatches(s, wanted));
        }

        @Override
        public String describe() {
            return "packet " + type.name() + " (" + type.vanillaName() + ")";
        }

        @Override
        public Object target() {
            return getHandle();
        }

        @Override
        public Kind kind(int slot) {
            return codec.slot(slot).kind();
        }

        @Override
        public String type(int slot) {
            return codec.slot(slot).type();
        }
    };

    /** Fields that hold null when absent (a flag before them on the wire). */
    private static boolean nullable(Codecs.Slot s) {
        return s.initial().get() == null;
    }

    /** An enum field matches a requested enum class only when it is that enum's field. */
    private static boolean enumMatches(Codecs.Slot s, Class<?> wanted) {
        if (s.kind() != Kind.ENUM || wanted == null || !wanted.isEnum()) {
            return true;
        }
        Class<?> w = Constant.wrapper(s.type());
        String simple = s.type().substring(s.type().lastIndexOf('$') + 1);
        return wanted == w || (w == null && wanted.getSimpleName().equals(simple));
    }

    /** A new packet of {@code type} with default field values. */
    public PacketContainer(PacketType type) {
        this.type = type;
        this.codec = codecOf(type);
        this.values = codec != null ? codec.initial() : new Object[0];
        this.decoded = codec != null ? codec.parts() : 0;
        dirty = true;
    }

    public PacketContainer(PacketType type, Object handle) {
        this(type, handle, null);
    }

    public PacketContainer(PacketType type, Object handle, StructureModifier<Object> structure) {
        this.type = type;
        this.codec = codecOf(type);
        if (handle instanceof PacketContainer other) {
            other.adopt();
            other.decodeAll();
            this.body = other.body;
            this.values = other.values.clone();
            this.decoded = other.decoded;
            this.in = other.in == null ? null : new Wire.In(other.body, other.in.position());
            this.failure = other.failure;
            this.dirty = other.dirty;
            return;
        }
        this.body = handle instanceof byte[] b ? b : wire(handle).body();
        this.values = new Object[codec != null ? codec.size() : 0];
    }

    protected PacketContainer() {
        this.type = null;
        this.codec = null;
        this.values = new Object[0];
    }

    private static Codecs.Codec codecOf(PacketType type) {
        return type.getProtocol() == PacketType.Protocol.PLAY ? Codecs.of(type.isServer(), type.vanillaName()) : null;
    }

    /** A packet read from the wire: {@code body} is the packet id and its fields. */
    public static PacketContainer fromBody(PacketType type, byte[] body) {
        return new PacketContainer(type, body);
    }

    /** A packet container of a Mojang play packet object (NMS mode): the packet as wire bytes. */
    public static PacketContainer fromPacket(Object packet) {
        if (packet instanceof PacketContainer p) {
            return p;
        }
        org.openbukkit.NmsMode.WirePacket w = wire(packet);
        return new PacketContainer(
                PacketType.byVanillaName(
                        PacketType.Protocol.PLAY,
                        w.clientbound() ? PacketType.Sender.SERVER : PacketType.Sender.CLIENT,
                        w.name()),
                w.body());
    }

    private static org.openbukkit.NmsMode.WirePacket wire(Object packet) {
        org.openbukkit.NmsMode.WirePacket w = org.openbukkit.NmsMode.wire(packet);
        if (w == null) {
            throw new IllegalArgumentException("Open Bukkit Layer: "
                    + (packet == null ? "null" : packet.getClass().getName())
                    + " is no Minecraft play packet the Open Bukkit Layer can encode");
        }
        return w;
    }

    /** The value of a field, decoding the packet up to its part. */
    private Object value(int slot) {
        adopt();
        decodeTo(codec.partOf(slot));
        return values[slot];
    }

    /** Decodes the parts up to {@code part}; fails when one of them cannot be decoded. */
    private void decodeTo(int part) {
        while (decoded <= part) {
            if (failure != null) {
                throw new FieldAccessException(
                        "The Open Bukkit Layer could not decode " + type + ": " + failure.getMessage(), failure);
            }
            if (in == null) {
                in = new Wire.In(body, 0);
                in.varInt();
            }
            int start = in.position();
            try {
                codec.read(decoded, in, values);
                decoded++;
            } catch (RuntimeException e) {
                in.seek(start);
                failure = e;
            }
        }
    }

    /** Decodes every part it can. */
    private void decodeAll() {
        if (codec == null) {
            return;
        }
        try {
            decodeTo(codec.parts() - 1);
        } catch (FieldAccessException e) {
            // the parts after one that cannot be decoded stay bytes
        }
    }

    /** Whether a field may have changed since the packet was read. */
    public boolean isChanged() {
        adopt();
        return dirty;
    }

    /**
     * The wire body (id and fields): the packet as read when no field changed, else the decoded
     * parts encoded again and the bytes after them as they were.
     */
    public byte[] encode() {
        adopt();
        if (!dirty && body != null) {
            return body;
        }
        if (codec == null) {
            if (body != null) {
                return body;
            }
            throw new UnsupportedOperationException("The Open Bukkit Layer cannot build packets of type " + type
                    + ": ProtocolLib's fields of this packet are not mapped");
        }
        int id = type.getCurrentId();
        if (id < 0) {
            throw new UnsupportedOperationException(
                    "Minecraft " + org.bukkit.Bukkit.getMinecraftVersion() + " has no packet " + type);
        }
        Wire.Out out = new Wire.Out().varInt(id);
        for (int p = 0; p < decoded; p++) {
            codec.write(p, out, values);
        }
        if (in != null) {
            out.raw(in.peekRest());
        }
        return out.bytes();
    }

    @Override
    StructureModifier.Fields fields() {
        return fields;
    }

    @Override
    int[] slotsOf(java.util.function.Predicate<Codecs.Slot> p) {
        if (codec == null) {
            return new int[0];
        }
        int[] out = new int[codec.size()];
        int n = 0;
        for (int i = 0; i < codec.size(); i++) {
            if (p.test(codec.slot(i))) {
                out[n++] = i;
            }
        }
        return Arrays.copyOf(out, n);
    }

    /**
     * Mojang's packet object in NMS mode, as ProtocolLib's; what a plugin changes in it goes into
     * this packet. The same object until a field changes. Without NMS mode, and for a packet
     * Mojang's play protocol does not decode, this container.
     */
    @Override
    public Object getHandle() {
        if (type == null || type.getProtocol() != PacketType.Protocol.PLAY || !org.openbukkit.NmsMode.attached()) {
            return this;
        }
        byte[] source;
        try {
            source = encode();
        } catch (RuntimeException e) {
            return this; // a new packet whose fields are not mapped or not filled in yet
        }
        if (packet == null || !Arrays.equals(source, packetSource)) {
            Object decoded = org.openbukkit.NmsMode.packet(type.isServer(), source);
            org.openbukkit.NmsMode.WirePacket own = org.openbukkit.NmsMode.wire(decoded);
            if (own == null) {
                return this;
            }
            packet = decoded;
            packetSource = source;
            packetBody = own.body();
        }
        return packet;
    }

    /** Takes over what a plugin changed in Mojang's packet object ({@link #getHandle}). */
    private void adopt() {
        if (packet == null) {
            return;
        }
        org.openbukkit.NmsMode.WirePacket now = org.openbukkit.NmsMode.wire(packet);
        if (now == null || Arrays.equals(now.body(), packetBody)) {
            return;
        }
        body = packetSource = packetBody = now.body();
        in = new Wire.In(body, 0);
        in.varInt();
        values = new Object[codec != null ? codec.size() : 0];
        decoded = 0;
        failure = null;
        dirty = true;
    }

    @Override
    public StructureModifier<Object> getModifier() {
        return super.getModifier();
    }

    @Deprecated
    public int getId() {
        return type.getCurrentId();
    }

    public PacketType getType() {
        return type;
    }

    public PacketContainer shallowClone() {
        return new PacketContainer(type, this);
    }

    public PacketContainer deepClone() {
        PacketContainer copy = new PacketContainer(type, this);
        if (copy.values.length == 0) {
            return copy;
        }
        for (int i = 0; i < copy.values.length; i++) {
            if (copy.values[i] instanceof List<?> l) {
                copy.values[i] = new ArrayList<>(l);
            } else if (copy.values[i] instanceof com.comphenix.protocol.wrappers.WrappedChatComponent c) {
                copy.values[i] = c.deepClone();
            } else if (copy.values[i] instanceof org.bukkit.inventory.ItemStack item) {
                copy.values[i] = item.clone();
            } else if (copy.values[i] instanceof Set<?> s) {
                copy.values[i] = s.isEmpty()
                        ? EnumSet.noneOf(com.comphenix.protocol.wrappers.EnumWrappers.PlayerInfoAction.class)
                        : EnumSet.copyOf(cast(s));
            }
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Set<com.comphenix.protocol.wrappers.EnumWrappers.PlayerInfoAction> cast(Set<?> s) {
        return (Set<com.comphenix.protocol.wrappers.EnumWrappers.PlayerInfoAction>) s;
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<T> getMeta(String key) {
        return Optional.ofNullable((T) meta.get(key));
    }

    public <T> void setMeta(String key, T value) {
        meta.put(key, value);
    }

    public void removeMeta(String key) {
        meta.remove(key);
    }

    @Override
    public String toString() {
        return "PacketContainer[type=" + type + ", structureModifier=" + getModifier() + "]";
    }
}
