// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.ChunkCoordIntPair;
import com.comphenix.protocol.wrappers.MinecraftKey;
import com.comphenix.protocol.wrappers.MovingObjectPositionBlock;
import com.comphenix.protocol.wrappers.WrappedBlockData;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * The fields of the play packets for ProtocolLib: for each packet the fields of its Vanilla 26.4
 * class in declaration order ({@link Slot}: the field's type as ProtocolLib's accessors pick
 * fields, and how the layer holds its value) and its wire format as consecutive {@link Part}s.
 * A packet is decoded part by part as far as its fields are read; a field the layer has no
 * format for is kept as its bytes ({@link Raw}), and so is everything after a part the layer
 * cannot measure. The tables are in {@link PlayPackets}.
 */
public final class Codecs {
    private Codecs() {}

    /**
     * One field of the packet class: its type (the class's simple name with its type arguments,
     * nested classes as {@code Outer$Inner}), the kind of its value, the value of a new packet
     * and, for an enum, its constants in wire order.
     */
    public record Slot(String type, Kind kind, Supplier<Object> initial, String[] constants) {
        Slot(String type, Kind kind, Supplier<Object> initial) {
            this(type, kind, initial, null);
        }
    }

    /** Reads the fields of a part into {@code v} from index {@code at} on. */
    interface Reader {
        void read(Wire.In in, Object[] v, int at);
    }

    /** Writes the fields of a part from {@code v} (index {@code at} on). */
    interface Writer {
        void write(Wire.Out out, Object[] v, int at);
    }

    /** Reads one field; {@code v} holds the fields read before. */
    interface Read {
        Object read(Wire.In in, Object[] v);
    }

    /** Writes one field; {@code v} holds all fields. */
    interface Write {
        void write(Wire.Out out, Object value, Object[] v);
    }

    /**
     * Consecutive fields of the class and their part of the wire format. {@code raw}: the part
     * keeps its bytes as they are; {@code rawDefault} are the bytes of a new packet (null: the
     * layer cannot build one).
     */
    record Part(Slot[] slots, Reader reader, Writer writer, boolean raw, byte[] rawDefault) {}

    /** Bytes the layer keeps as they are, in the first field of their part (the others hold {@link #KEPT}). */
    public record Raw(byte[] bytes) {}

    /** The fields after the first of a kept part. */
    public static final Raw KEPT = new Raw(new byte[0]);

    /** The fields and wire format of one packet. */
    public static final class Codec {
        private final Slot[] slots;
        private final Part[] parts;
        private final int[] partOf;
        private final int[] start;

        Codec(Part... parts) {
            List<Slot> all = new ArrayList<>();
            this.parts = parts;
            this.start = new int[parts.length];
            List<Integer> owner = new ArrayList<>();
            for (int p = 0; p < parts.length; p++) {
                start[p] = all.size();
                for (Slot s : parts[p].slots()) {
                    all.add(s);
                    owner.add(p);
                }
            }
            this.slots = all.toArray(Slot[]::new);
            this.partOf = owner.stream().mapToInt(Integer::intValue).toArray();
        }

        public int size() {
            return slots.length;
        }

        public Slot slot(int i) {
            return slots[i];
        }

        public Kind[] kinds() {
            Kind[] out = new Kind[slots.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = slots[i].kind();
            }
            return out;
        }

        public int parts() {
            return parts.length;
        }

        /** The part a field is in. */
        public int partOf(int slot) {
            return partOf[slot];
        }

        /** The fields of a new packet. */
        public Object[] initial() {
            Object[] out = new Object[slots.length];
            for (int p = 0; p < parts.length; p++) {
                Part part = parts[p];
                for (int i = 0; i < part.slots().length; i++) {
                    out[start[p] + i] = part.raw()
                            ? (i == 0 ? new Raw(part.rawDefault()) : KEPT)
                            : part.slots()[i].initial().get();
                }
            }
            return out;
        }

        /** Reads part {@code p} into {@code v}. */
        public void read(int p, Wire.In in, Object[] v) {
            parts[p].reader().read(in, v, start[p]);
        }

        /** Writes part {@code p} from {@code v}. */
        public void write(int p, Wire.Out out, Object[] v) {
            parts[p].writer().write(out, v, start[p]);
        }
    }

    private static final Map<String, Codec> CLIENTBOUND = new HashMap<>();
    private static final Map<String, Codec> SERVERBOUND = new HashMap<>();

    /** The codec of a play packet; null for a packet without one. */
    public static Codec of(boolean clientbound, String name) {
        PlayPackets.init();
        return (clientbound ? CLIENTBOUND : SERVERBOUND).get(name);
    }

    /** All codecs of one direction, by packet name. */
    public static Map<String, Codec> all(boolean clientbound) {
        PlayPackets.init();
        return Map.copyOf(clientbound ? CLIENTBOUND : SERVERBOUND);
    }

    static void put(boolean clientbound, String name, Part... parts) {
        (clientbound ? CLIENTBOUND : SERVERBOUND).put(name, new Codec(parts));
    }

    // ----- Building parts

    /** One field with its own wire format. */
    static Part one(String type, Kind kind, Supplier<Object> initial, Read r, Write w) {
        return new Part(
                new Slot[] {new Slot(type, kind, initial)},
                (in, v, at) -> v[at] = r.read(in, v),
                (out, v, at) -> w.write(out, v[at], v),
                false,
                null);
    }

    /** Several fields that share their wire format (flags, reordered or conditional fields). */
    static Part part(Slot[] slots, Reader r, Writer w) {
        return new Part(slots, r, w, false, null);
    }

    static Slot slot(String type, Kind kind, Supplier<Object> initial) {
        return new Slot(type, kind, initial);
    }

    static Slot slot(String type, Kind kind, Object initial) {
        return new Slot(type, kind, () -> initial);
    }

    /** A slot of an enum field (its value a {@link Constant}). */
    static Slot enumSlot(String type, String... names) {
        return new Slot(type, Kind.ENUM, () -> new Constant(type, names[0], 0), names);
    }

    /** A field read and written by a skip function: its bytes are kept ({@code empty}: a new packet's). */
    static Part kept(String type, Kind kind, Skip skip, byte[] empty) {
        return keptAll(new Slot[] {new Slot(type, kind, () -> null)}, skip, empty);
    }

    /** Fields kept as their bytes, measured by {@code skip}. */
    static Part keptAll(Slot[] slots, Skip skip, byte[] empty) {
        return new Part(
                slots,
                (in, v, at) -> {
                    int s = in.position();
                    skip.skip(in);
                    v[at] = new Raw(in.range(s, in.position()));
                    for (int i = 1; i < slots.length; i++) {
                        v[at + i] = KEPT;
                    }
                },
                (out, v, at) -> writeRaw(out, v[at]),
                true,
                empty);
    }

    /** The fields from here to the end of the packet, kept as their bytes. */
    static Part rest(byte[] empty, Slot... slots) {
        return new Part(
                slots,
                (in, v, at) -> {
                    v[at] = new Raw(in.rest());
                    for (int i = 1; i < slots.length; i++) {
                        v[at + i] = KEPT;
                    }
                },
                (out, v, at) -> writeRaw(out, v[at]),
                true,
                empty);
    }

    private static void writeRaw(Wire.Out out, Object v) {
        byte[] b = v instanceof Raw r ? r.bytes() : null;
        if (b == null) {
            throw new UnsupportedOperationException(
                    "The Open Bukkit Layer cannot build this packet: it maps no value of one of its fields");
        }
        out.raw(b);
    }

    /** Advances a reader past one value. */
    interface Skip {
        void skip(Wire.In in);
    }

    static final byte[] NONE = new byte[0];
    static final byte[] ZERO = {0};

    // ----- Skips of nested formats

    static Skip bytes(int n) {
        return in -> in.skip(n);
    }

    static final Skip VARINT = Wire.In::varInt;
    static final Skip STRING = Wire.In::string;
    static final Skip NBT = Wire.In::nbt;
    static final Skip BLOCK_POS = bytes(8);

    static Skip seq(Skip... parts) {
        return in -> {
            for (Skip p : parts) {
                p.skip(in);
            }
        };
    }

    static Skip list(Skip element) {
        return in -> {
            int n = in.varInt();
            for (int i = 0; i < n; i++) {
                element.skip(in);
            }
        };
    }

    static Skip optional(Skip value) {
        return in -> {
            if (in.bool()) {
                value.skip(in);
            }
        };
    }

    /** A byte array with its length. */
    static final Skip BYTES = in -> in.skip(in.varInt());

    /** A component on the wire (network NBT). */
    static final Skip COMPONENT = NBT;

    /** A stack as the server sends it (measured by the server for stacks with components). */
    static final Skip ITEM = Items::read;

    // ----- Numbers and text

    static Part varInt() {
        return one("int", Kind.INT, () -> 0, (in, v) -> in.varInt(), (out, x, v) -> out.varInt((Integer) x));
    }

    static Part int32() {
        return one("int", Kind.INT, () -> 0, (in, v) -> in.i32(), (out, x, v) -> out.i32((Integer) x));
    }

    /** An int field sent as an unsigned byte. */
    static Part u8Int() {
        return one("int", Kind.INT, () -> 0, (in, v) -> in.u8(), (out, x, v) -> out.u8((Integer) x));
    }

    /** An int field sent as a short. */
    static Part i16Int() {
        return one("int", Kind.INT, () -> 0, (in, v) -> (int) in.i16(), (out, x, v) -> out.i16((Integer) x));
    }

    static Part bool() {
        return one("boolean", Kind.BOOLEAN, () -> false, (in, v) -> in.bool(), (out, x, v) -> out.bool((Boolean) x));
    }

    static Part i8() {
        return one("byte", Kind.BYTE, () -> (byte) 0, (in, v) -> in.i8(), (out, x, v) -> out.u8((Byte) x));
    }

    static Part i16() {
        return one("short", Kind.SHORT, () -> (short) 0, (in, v) -> in.i16(), (out, x, v) -> out.i16((Short) x));
    }

    static Part i64() {
        return one("long", Kind.LONG, () -> 0L, (in, v) -> in.i64(), (out, x, v) -> out.i64((Long) x));
    }

    static Part varLong() {
        return one("long", Kind.LONG, () -> 0L, (in, v) -> in.varLong(), (out, x, v) -> out.varLong((Long) x));
    }

    static Part f32() {
        return one("float", Kind.FLOAT, () -> 0f, (in, v) -> in.f32(), (out, x, v) -> out.f32((Float) x));
    }

    static Part f64() {
        return one("double", Kind.DOUBLE, () -> 0.0, (in, v) -> in.f64(), (out, x, v) -> out.f64((Double) x));
    }

    static Part string() {
        return one("String", Kind.STRING, () -> "", (in, v) -> in.string(), (out, x, v) -> out.string((String) x));
    }

    /** A string field that may be absent (a flag before it); null when it is. */
    static Part optString() {
        return one("String", Kind.STRING, () -> null, (in, v) -> in.bool() ? in.string() : null, (out, x, v) -> {
            out.bool(x != null);
            if (x != null) {
                out.string((String) x);
            }
        });
    }

    static Part uuid() {
        return one("UUID", Kind.UUID, () -> new UUID(0, 0), (in, v) -> in.uuid(), (out, x, v) -> out.uuid((UUID) x));
    }

    static Part instant() {
        return one(
                "Instant",
                Kind.INSTANT,
                Instant::now,
                (in, v) -> Instant.ofEpochMilli(in.i64()),
                (out, x, v) -> out.i64(((Instant) x).toEpochMilli()));
    }

    static Part component() {
        return one(
                "Component",
                Kind.COMPONENT,
                () -> WrappedChatComponent.fromText(""),
                (in, v) -> WrappedChatComponent.fromNbt(in.nbt()),
                (out, x, v) -> out.raw(component(x).toNbt()));
    }

    static WrappedChatComponent component(Object v) {
        return WrappedChatComponent.fromHandle(v);
    }

    /** An optional component ({@code Optional<Component>}). */
    static Part optComponent() {
        return optional(
                "Optional<Component>",
                in -> WrappedChatComponent.fromNbt(in.nbt()),
                (out, x) -> out.raw(component(x).toNbt()));
    }

    /** An optional value: a flag, then the value. */
    static Part optional(
            String type, Function<Wire.In, Object> read, java.util.function.BiConsumer<Wire.Out, Object> write) {
        return one(
                type,
                Kind.OPTIONAL,
                Optional::empty,
                (in, v) -> in.bool() ? Optional.of(read.apply(in)) : Optional.empty(),
                (out, x, v) -> {
                    Optional<?> o = x instanceof Optional<?> opt ? opt : Optional.ofNullable(x);
                    out.bool(o.isPresent());
                    o.ifPresent(value -> write.accept(out, value));
                });
    }

    static Part identifier() {
        return one(
                "Identifier",
                Kind.KEY,
                () -> new MinecraftKey("minecraft", "air"),
                (in, v) -> MinecraftKey.fromHandle(in.string()),
                (out, x, v) -> out.string(key(x)));
    }

    /** An identifier that may be absent (a flag before it); null when it is. */
    static Part optIdentifier() {
        return one(
                "Identifier",
                Kind.KEY,
                () -> null,
                (in, v) -> in.bool() ? MinecraftKey.fromHandle(in.string()) : null,
                (out, x, v) -> {
                    out.bool(x != null);
                    if (x != null) {
                        out.string(key(x));
                    }
                });
    }

    static String key(Object x) {
        return x instanceof MinecraftKey k ? k.getFullKey() : String.valueOf(x);
    }

    static Part byteArray() {
        return one("byte[]", Kind.BYTE_ARRAY, () -> new byte[0], (in, v) -> in.bytes(in.varInt()), (out, x, v) -> {
            byte[] b = (byte[]) x;
            out.varInt(b.length).raw(b);
        });
    }

    static Part intArray() {
        return one(
                "int[]",
                Kind.INT_ARRAY,
                () -> new int[0],
                (in, v) -> {
                    int[] a = new int[in.varInt()];
                    for (int i = 0; i < a.length; i++) {
                        a[i] = in.varInt();
                    }
                    return a;
                },
                (out, x, v) -> {
                    int[] a = (int[]) x;
                    out.varInt(a.length);
                    for (int i : a) {
                        out.varInt(i);
                    }
                });
    }

    static Part longArray() {
        return one(
                "long[]",
                Kind.LONG_ARRAY,
                () -> new long[0],
                (in, v) -> {
                    long[] a = new long[in.varInt()];
                    for (int i = 0; i < a.length; i++) {
                        a[i] = in.i64();
                    }
                    return a;
                },
                (out, x, v) -> {
                    long[] a = (long[]) x;
                    out.varInt(a.length);
                    for (long l : a) {
                        out.i64(l);
                    }
                });
    }

    /** A list of values of one format. */
    static <T> Part list(
            String type, Kind kind, Function<Wire.In, T> read, java.util.function.BiConsumer<Wire.Out, T> write) {
        return one(
                type,
                kind,
                ArrayList::new,
                (in, v) -> {
                    int n = in.varInt();
                    List<T> out = new ArrayList<>(Math.min(n, 1024));
                    for (int i = 0; i < n; i++) {
                        out.add(read.apply(in));
                    }
                    return out;
                },
                (out, x, v) -> {
                    @SuppressWarnings("unchecked")
                    List<T> l = (List<T>) x;
                    out.varInt(l.size());
                    for (T e : l) {
                        write.accept(out, e);
                    }
                });
    }

    static Part stringList() {
        return list("List<String>", Kind.STRING_LIST, Wire.In::string, Wire.Out::string);
    }

    static Part identifierList(String type) {
        return list(type, Kind.KEY_LIST, in -> MinecraftKey.fromHandle(in.string()), (out, k) -> out.string(key(k)));
    }

    static Part intList(String type) {
        return list(type, Kind.INT_LIST, Wire.In::varInt, Wire.Out::varInt);
    }

    static Part uuidList() {
        return list("List<UUID>", Kind.UUID_LIST, Wire.In::uuid, Wire.Out::uuid);
    }

    // ----- Positions

    static Part blockPos() {
        return one(
                "BlockPos",
                Kind.BLOCK_POS,
                () -> BlockPosition.ORIGIN,
                (in, v) -> readPos(in),
                (out, x, v) -> writePos(out, x));
    }

    static BlockPosition readPos(Wire.In in) {
        int[] p = in.blockPos();
        return new BlockPosition(p[0], p[1], p[2]);
    }

    static void writePos(Wire.Out out, Object x) {
        BlockPosition p = (BlockPosition) x;
        out.blockPos(p.getX(), p.getY(), p.getZ());
    }

    /** A Vec3 as three doubles. */
    static Part vec3() {
        return one(
                "Vec3", Kind.VECTOR, Vector::new, (in, v) -> new Vector(in.f64(), in.f64(), in.f64()), (out, x, v) -> {
                    Vector vec = (Vector) x;
                    out.f64(vec.getX()).f64(vec.getY()).f64(vec.getZ());
                });
    }

    /** A Vec3 in the low-precision form ({@code LpVec3}). */
    static Part lpVec3() {
        return one(
                "Vec3",
                Kind.VECTOR,
                Vector::new,
                (in, v) -> {
                    double[] d = Wire.lpVec3(in);
                    return new Vector(d[0], d[1], d[2]);
                },
                (out, x, v) -> {
                    Vector vec = (Vector) x;
                    Wire.lpVec3(out, vec.getX(), vec.getY(), vec.getZ());
                });
    }

    /** A chunk position packed into a long ({@code ChunkPos.pack}: x low, z high). */
    static Part chunkPos() {
        return one(
                "ChunkPos",
                Kind.CHUNK_COORD,
                () -> new ChunkCoordIntPair(0, 0),
                (in, v) -> {
                    long packed = in.i64();
                    return new ChunkCoordIntPair((int) packed, (int) (packed >> 32));
                },
                (out, x, v) -> {
                    ChunkCoordIntPair p = (ChunkCoordIntPair) x;
                    out.i64(p.getChunkX() & 0xFFFFFFFFL | (p.getChunkZ() & 0xFFFFFFFFL) << 32);
                });
    }

    /** A section position packed into a long ({@code SectionPos.asLong}: x, z, y). */
    static Part sectionPos() {
        return one(
                "SectionPos",
                Kind.SECTION_POS,
                () -> BlockPosition.ORIGIN,
                (in, v) -> {
                    long l = in.i64();
                    return new BlockPosition((int) (l >> 42), (int) (l << 44 >> 44), (int) (l << 22 >> 42));
                },
                (out, x, v) -> {
                    BlockPosition p = (BlockPosition) x;
                    out.i64(((long) (p.getX() & 0x3FFFFF) << 42)
                            | ((long) (p.getZ() & 0x3FFFFF) << 20)
                            | (p.getY() & 0xFFFFF));
                });
    }

    /**
     * The changed blocks of a section: one list of entries (state id and packed position) on the
     * wire, two fields of the class (the positions, then the states).
     */
    static Part sectionChanges() {
        return part(
                new Slot[] {
                    slot("short[]", Kind.SHORT_ARRAY, () -> new short[0]),
                    slot("BlockState[]", Kind.BLOCK_DATA_ARRAY, () -> new WrappedBlockData[0])
                },
                (in, v, at) -> {
                    int n = in.varInt();
                    short[] pos = new short[n];
                    WrappedBlockData[] states = new WrappedBlockData[n];
                    for (int i = 0; i < n; i++) {
                        long e = in.varLong();
                        pos[i] = (short) (e & 0xFFF);
                        states[i] = WrappedBlockData.fromStateId((int) (e >>> 12));
                    }
                    v[at] = pos;
                    v[at + 1] = states;
                },
                (out, v, at) -> {
                    short[] pos = (short[]) v[at];
                    WrappedBlockData[] states = (WrappedBlockData[]) v[at + 1];
                    out.varInt(pos.length);
                    for (int i = 0; i < pos.length; i++) {
                        long state = i < states.length
                                ? WrappedBlockData.createData(states[i]).getStateId()
                                : 0;
                        out.varLong(state << 12 | (pos[i] & 0xFFF));
                    }
                });
    }

    static Part blockHit() {
        return one(
                "BlockHitResult",
                Kind.MOVING_BLOCK,
                () -> new MovingObjectPositionBlock(
                        BlockPosition.ORIGIN,
                        new Vector(),
                        com.comphenix.protocol.wrappers.EnumWrappers.Direction.UP,
                        false),
                (in, v) -> {
                    int[] p = in.blockPos();
                    var dir = com.comphenix.protocol.wrappers.EnumWrappers.Direction.values()[in.varInt()];
                    float x = in.f32();
                    float y = in.f32();
                    float z = in.f32();
                    boolean inside = in.bool();
                    boolean border = in.bool();
                    MovingObjectPositionBlock hit = new MovingObjectPositionBlock(
                            new BlockPosition(p[0], p[1], p[2]), new Vector(p[0] + x, p[1] + y, p[2] + z), dir, inside);
                    hit.setWorldBorderHit(border);
                    return hit;
                },
                (out, x, v) -> {
                    MovingObjectPositionBlock hit = (MovingObjectPositionBlock) x;
                    BlockPosition p = hit.getBlockPosition();
                    out.blockPos(p.getX(), p.getY(), p.getZ());
                    out.varInt(hit.getDirection().ordinal());
                    Vector at =
                            hit.getPosVector() == null ? new Vector(p.getX(), p.getY(), p.getZ()) : hit.getPosVector();
                    out.f32((float) (at.getX() - p.getX()))
                            .f32((float) (at.getY() - p.getY()))
                            .f32((float) (at.getZ() - p.getZ()));
                    out.bool(hit.isInsideBlock()).bool(hit.isWorldBorderHit());
                });
    }

    // ----- Registry entries and enums

    static Part blockState() {
        return one(
                "BlockState",
                Kind.BLOCK_DATA,
                () -> WrappedBlockData.fromStateId(0),
                (in, v) -> WrappedBlockData.fromStateId(in.varInt()),
                (out, x, v) -> out.varInt(WrappedBlockData.createData(x).getStateId()));
    }

    static Part entityType() {
        return one(
                "EntityType<?>",
                Kind.ENTITY_TYPE,
                () -> EntityType.ARMOR_STAND,
                (in, v) -> Registries.entityType(in.varInt()),
                (out, x, v) -> out.varInt(Registries.entityTypeId((EntityType) x)));
    }

    /** A block ({@code Block}) by its registry id, as its material. */
    static Part block() {
        return one(
                "Block",
                Kind.MATERIAL,
                () -> Material.AIR,
                (in, v) -> {
                    String name = Registries.table("minecraft:block").name(in.varInt());
                    Material m = name == null ? null : Material.matchMaterial(name);
                    return m == null ? Material.AIR : m;
                },
                (out, x, v) -> out.varInt(registryId("minecraft:block", ((Material) x).getKey())));
    }

    /** A mob effect ({@code Holder<MobEffect>}) by its registry id. */
    static Part effect() {
        return one(
                "Holder<MobEffect>",
                Kind.EFFECT,
                () -> PotionEffectType.SPEED,
                (in, v) -> effect(in.varInt()),
                (out, x, v) -> out.varInt(registryId("minecraft:mob_effect", ((PotionEffectType) x).getKey())));
    }

    static PotionEffectType effect(int id) {
        String name = Registries.table("minecraft:mob_effect").name(id);
        NamespacedKey key = name == null ? null : NamespacedKey.fromString(name);
        PotionEffectType t = key == null ? null : Registry.EFFECT.get(key);
        if (t == null) {
            throw new Wire.Malformed("unknown mob effect " + id);
        }
        return t;
    }

    static int registryId(String registry, NamespacedKey key) {
        int id = Registries.table(registry).id(key.toString());
        if (id < 0) {
            throw new IllegalArgumentException("Open Bukkit Layer: " + key + " is not in " + registry);
        }
        return id;
    }

    /** An enum sent as its index (a VarInt). */
    static Part enumVarInt(String type, String... names) {
        return enumField(type, names, Wire.In::varInt, Wire.Out::varInt);
    }

    /** An enum sent as its index in one byte. */
    static Part enumByte(String type, String... names) {
        return enumField(type, names, Wire.In::u8, Wire.Out::u8);
    }

    private static Part enumField(
            String type,
            String[] names,
            Function<Wire.In, Integer> read,
            java.util.function.BiConsumer<Wire.Out, Integer> write) {
        Slot s = enumSlot(type, names);
        return part(
                new Slot[] {s},
                (in, v, at) -> v[at] = constant(type, names, read.apply(in)),
                (out, v, at) -> write.accept(out, ((Constant) v[at]).id()));
    }

    static Constant constant(String type, String[] names, int id) {
        if (id < 0 || id >= names.length) {
            throw new Wire.Malformed(type + " has no constant " + id);
        }
        return new Constant(type, names[id], id);
    }

    static final String[] HANDS = {"MAIN_HAND", "OFF_HAND"};
    static final String[] DIRECTIONS = {"DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST"};
    static final String[] SOUND_SOURCES = {
        "MASTER", "MUSIC", "RECORDS", "WEATHER", "BLOCKS", "HOSTILE", "NEUTRAL", "PLAYERS", "AMBIENT", "VOICE", "UI"
    };
    static final String[] DIFFICULTIES = {"PEACEFUL", "EASY", "NORMAL", "HARD"};
    static final String[] GAME_TYPES = {"SURVIVAL", "CREATIVE", "ADVENTURE", "SPECTATOR"};

    static Part hand() {
        return enumVarInt("InteractionHand", HANDS);
    }

    static Part soundSource() {
        return enumVarInt("SoundSource", SOUND_SOURCES);
    }

    /** A sound holder: a registry id + 1, or 0 and an inline sound event. */
    static Part sound() {
        return one(
                "Holder<SoundEvent>",
                Kind.SOUND,
                () -> Sound.UI_BUTTON_CLICK,
                (in, v) -> readSound(in),
                (out, x, v) -> writeSound(out, x));
    }

    static Object readSound(Wire.In in) {
        int id = in.varInt();
        if (id != 0) {
            Sound s = Registries.sound(id - 1);
            return s != null ? s : new RawSound(id, null);
        }
        Wire.Out raw = new Wire.Out();
        String key = in.string();
        raw.string(key);
        boolean range = in.bool();
        raw.bool(range);
        if (range) {
            raw.f32(in.f32());
        }
        Sound s = Registries.sound(key);
        return s != null ? s : new RawSound(0, raw.bytes());
    }

    static void writeSound(Wire.Out out, Object x) {
        if (x instanceof RawSound r) {
            out.varInt(r.id());
            if (r.inline() != null) {
                out.raw(r.inline());
            }
            return;
        }
        Sound s = (Sound) x;
        int id = Registries.soundId(s);
        if (id >= 0) {
            out.varInt(id + 1);
        } else {
            out.varInt(0).string(s.getKey().toString()).bool(false);
        }
    }

    /** A sound Bukkit does not know, written back as it came. */
    record RawSound(int id, byte[] inline) {}

    /** The skip of a sound holder. */
    static final Skip SOUND = in -> readSound(in);

    // ----- Items

    static Part item() {
        return one(
                "ItemStack",
                Kind.ITEM,
                org.bukkit.inventory.ItemStack::empty,
                (in, v) -> Items.read(in),
                (out, x, v) -> Items.write(out, x));
    }

    static Part itemList() {
        return list("List<ItemStack>", Kind.ITEM_LIST, Items::read, Items::write);
    }

    // ----- Absent and flag fields

    /**
     * A field of the class that the packet does not send (the position's doubles of a
     * rotation-only move): reads {@code value}, writes nothing.
     */
    static Part absent(String type, Kind kind, Supplier<Object> value) {
        return one(type, kind, value, (in, v) -> value.get(), (out, x, v) -> {});
    }

    /** Booleans that share one flags byte, the bits {@code masks} in field order. */
    static Part flags(int... masks) {
        Slot[] slots = new Slot[masks.length];
        for (int i = 0; i < masks.length; i++) {
            slots[i] = slot("boolean", Kind.BOOLEAN, false);
        }
        return part(
                slots,
                (in, v, at) -> {
                    int bits = in.u8();
                    for (int i = 0; i < masks.length; i++) {
                        v[at + i] = (bits & masks[i]) != 0;
                    }
                },
                (out, v, at) -> out.u8(bits(v, at, masks)));
    }

    static int bits(Object[] v, int at, int... masks) {
        int bits = 0;
        for (int i = 0; i < masks.length; i++) {
            if (Boolean.TRUE.equals(v[at + i])) {
                bits |= masks[i];
            }
        }
        return bits;
    }

    static WrappedRemoteChatSessionData chatSession(Wire.In in) {
        int start = in.position();
        in.skipChatSession();
        return new WrappedRemoteChatSessionData(in.slice(start));
    }
}
