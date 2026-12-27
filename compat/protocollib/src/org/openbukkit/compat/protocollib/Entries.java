// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.EnumWrappers;
import com.comphenix.protocol.wrappers.PlayerInfoData;
import com.comphenix.protocol.wrappers.WrappedBlockData;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedDataValue;
import com.comphenix.protocol.wrappers.WrappedDataWatcher;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData;
import com.comphenix.protocol.wrappers.WrappedSignedProperty;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/** The entity metadata values and player list entries of packets. */
final class Entries {
    private Entries() {}

    // ----- Entity metadata (SynchedEntityData.DataValue)

    /** The values Soulshale cannot decode, from the first such value to the end marker. */
    record RawValues(byte[] bytes) {}

    /** One value Soulshale cannot decode, with its index and type. */
    record RawValue(byte[] bytes) {}

    /** One value with its index and type. */
    static byte[] encode(WrappedDataValue d) {
        Wire.Out out = new Wire.Out();
        write(out, d);
        return out.bytes();
    }

    /** The value of {@link #encode}'s bytes. */
    static WrappedDataValue decode(byte[] one) {
        Wire.In in = new Wire.In(one, 0);
        int index = in.u8();
        int type = in.varInt();
        WrappedDataWatcher.Serializer s = WrappedDataWatcher.Registry.byId(type);
        Object value = s == null ? UNKNOWN : readValue(in, type);
        return value == UNKNOWN
                ? new WrappedDataValue(index, null, new RawValue(one))
                : new WrappedDataValue(index, s, value);
    }

    private static void write(Wire.Out out, WrappedDataValue d) {
        if (d.getValue() instanceof RawValue r) {
            out.raw(r.bytes());
            return;
        }
        if (d.getSerializer() == null) {
            throw new IllegalArgumentException(
                    "Open Bukkit Layer: metadata value " + d.getIndex() + " has no serializer");
        }
        out.u8(d.getIndex());
        int type = d.getSerializer().id();
        out.varInt(type);
        writeValue(out, type, d.getValue());
    }

    static Codecs.Part dataValues() {
        return Codecs.one(
                "List<SynchedEntityData$DataValue<?>>",
                Kind.DATA_VALUES,
                ArrayList::new,
                (in, b) -> {
                    List<WrappedDataValue> out = new ArrayList<>();
                    while (true) {
                        int start = in.position();
                        int index = in.u8();
                        if (index == 0xff) {
                            return out;
                        }
                        int type = in.varInt();
                        WrappedDataWatcher.Serializer s = WrappedDataWatcher.Registry.byId(type);
                        Object value = s == null ? null : readValue(in, type);
                        if (s == null || value == UNKNOWN) {
                            // Values after one Soulshale cannot decode are kept as bytes.
                            out.add(new WrappedDataValue(-1, null, new RawValues(in.restFrom(start))));
                            return out;
                        }
                        out.add(new WrappedDataValue(index, s, value));
                    }
                },
                (out, v, a) -> {
                    @SuppressWarnings("unchecked")
                    List<WrappedDataValue> list = (List<WrappedDataValue>) Handles.wrap(v);
                    byte[] raw = null;
                    for (WrappedDataValue d : list) {
                        if (d.getValue() instanceof RawValues r) {
                            raw = r.bytes();
                            continue;
                        }
                        write(out, d);
                    }
                    if (raw != null) {
                        out.raw(raw);
                    } else {
                        out.u8(0xff);
                    }
                });
    }

    private static final Object UNKNOWN = new Object();

    private static Object readValue(Wire.In in, int type) {
        return switch (type) {
            case 0 -> in.i8();
            case 1 -> in.varInt();
            case 2 -> in.varLong();
            case 3 -> in.f32();
            case 4 -> in.string();
            case 5 -> WrappedChatComponent.fromNbt(in.nbt());
            case 6 -> in.bool() ? Optional.of(WrappedChatComponent.fromNbt(in.nbt())) : Optional.empty();
            case 8 -> in.bool();
            case 9 -> new float[] {in.f32(), in.f32(), in.f32()};
            case 10 -> {
                int[] p = in.blockPos();
                yield new BlockPosition(p[0], p[1], p[2]);
            }
            case 11 -> {
                if (!in.bool()) {
                    yield Optional.empty();
                }
                int[] p = in.blockPos();
                yield Optional.of(new BlockPosition(p[0], p[1], p[2]));
            }
            case 12 -> EnumWrappers.Direction.values()[in.varInt()];
            case 13 -> in.bool() ? Optional.of(in.uuid()) : Optional.empty();
            case 14 -> WrappedBlockData.fromStateId(in.varInt());
            case 15 -> {
                int id = in.varInt();
                yield id == 0 ? Optional.empty() : Optional.of(WrappedBlockData.fromStateId(id));
            }
            case 19 -> {
                int v = in.varInt();
                yield v == 0 ? Optional.empty() : Optional.of(v - 1);
            }
            case 20 -> EnumWrappers.EntityPose.values()[in.varInt()];
            case 39 -> Joml.vector(in.f32(), in.f32(), in.f32());
            case 40 -> Joml.quaternion(in.f32(), in.f32(), in.f32(), in.f32());
            default -> UNKNOWN;
        };
    }

    private static void writeValue(Wire.Out out, int type, Object v) {
        switch (type) {
            case 0 -> out.u8(((Number) v).byteValue());
            case 1 -> out.varInt(((Number) v).intValue());
            case 2 -> out.varLong(((Number) v).longValue());
            case 3 -> out.f32(((Number) v).floatValue());
            case 4 -> out.string((String) v);
            case 5 -> out.raw(Codecs.component(v).toNbt());
            case 6 -> {
                Optional<?> o = optional(v);
                out.bool(o.isPresent());
                o.ifPresent(c -> out.raw(Codecs.component(c).toNbt()));
            }
            case 8 -> out.bool((Boolean) v);
            case 9 -> {
                float[] f = (float[]) v;
                out.f32(f[0]).f32(f[1]).f32(f[2]);
            }
            case 10 -> {
                BlockPosition p = (BlockPosition) v;
                out.blockPos(p.getX(), p.getY(), p.getZ());
            }
            case 11 -> {
                Optional<?> o = optional(v);
                out.bool(o.isPresent());
                o.ifPresent(p -> out.blockPos(
                        ((BlockPosition) p).getX(), ((BlockPosition) p).getY(), ((BlockPosition) p).getZ()));
            }
            case 12 -> out.varInt(((Enum<?>) v).ordinal());
            case 13 -> {
                Optional<?> o = optional(v);
                out.bool(o.isPresent());
                o.ifPresent(u -> out.uuid((UUID) u));
            }
            case 14 -> out.varInt(WrappedBlockData.createData(v).getStateId());
            case 15 -> {
                Optional<?> o = optional(v);
                out.varInt(o.isPresent() ? WrappedBlockData.createData(o.get()).getStateId() : 0);
            }
            case 19 -> {
                if (v instanceof OptionalInt oi) {
                    out.varInt(oi.isPresent() ? oi.getAsInt() + 1 : 0);
                } else {
                    Optional<?> o = optional(v);
                    out.varInt(o.isPresent() ? ((Number) o.get()).intValue() + 1 : 0);
                }
            }
            case 20 -> out.varInt(((Enum<?>) v).ordinal());
            case 39 -> {
                float[] f = Joml.floats(v, "x", "y", "z");
                out.f32(f[0]).f32(f[1]).f32(f[2]);
            }
            case 40 -> {
                float[] q = Joml.floats(v, "x", "y", "z", "w");
                out.f32(q[0]).f32(q[1]).f32(q[2]).f32(q[3]);
            }
            default ->
                throw new IllegalArgumentException(
                        "The Open Bukkit Layer cannot write metadata values of serializer " + type);
        }
    }

    private static Optional<?> optional(Object v) {
        return v instanceof Optional<?> o ? o : Optional.ofNullable(v);
    }

    // ----- Player info (ClientboundPlayerInfoUpdatePacket)

    private static final EnumWrappers.PlayerInfoAction[] ACTIONS = {
        EnumWrappers.PlayerInfoAction.ADD_PLAYER, EnumWrappers.PlayerInfoAction.INITIALIZE_CHAT,
        EnumWrappers.PlayerInfoAction.UPDATE_GAME_MODE, EnumWrappers.PlayerInfoAction.UPDATE_LISTED,
        EnumWrappers.PlayerInfoAction.UPDATE_LATENCY, EnumWrappers.PlayerInfoAction.UPDATE_DISPLAY_NAME,
        EnumWrappers.PlayerInfoAction.UPDATE_LIST_ORDER, EnumWrappers.PlayerInfoAction.UPDATE_HAT,
    };

    static Codecs.Part infoActions() {
        return Codecs.one(
                "EnumSet<ClientboundPlayerInfoUpdatePacket$Action>",
                Kind.INFO_ACTIONS,
                () -> EnumSet.noneOf(EnumWrappers.PlayerInfoAction.class),
                (in, b) -> {
                    int bits = in.u8();
                    Set<EnumWrappers.PlayerInfoAction> out = EnumSet.noneOf(EnumWrappers.PlayerInfoAction.class);
                    for (int i = 0; i < ACTIONS.length; i++) {
                        if ((bits & (1 << i)) != 0) {
                            out.add(ACTIONS[i]);
                        }
                    }
                    return out;
                },
                (out, v, a) -> out.u8(actionBits(v)));
    }

    private static int actionBits(Object v) {
        int bits = 0;
        for (Object o : (Set<?>) v) {
            int i = java.util.Arrays.asList(ACTIONS).indexOf(o);
            if (i < 0) {
                throw new IllegalArgumentException("Open Bukkit Layer: " + o + " is not a player info update action");
            }
            bits |= 1 << i;
        }
        return bits;
    }

    static Codecs.Part infoData() {
        return Codecs.one(
                "List<ClientboundPlayerInfoUpdatePacket$Entry>",
                Kind.INFO_DATA,
                ArrayList::new,
                (in, before) -> {
                    int bits = actionBits(before[0]);
                    int n = in.varInt();
                    List<PlayerInfoData> out = new ArrayList<>(Math.min(n, 1024));
                    for (int i = 0; i < n; i++) {
                        out.add(readInfo(in, bits));
                    }
                    return out;
                },
                (out, v, all) -> {
                    int bits = actionBits(all[0]);
                    @SuppressWarnings("unchecked")
                    List<PlayerInfoData> list = (List<PlayerInfoData>) v;
                    out.varInt(list.size());
                    for (PlayerInfoData d : list) {
                        writeInfo(out, bits, d);
                    }
                });
    }

    private static PlayerInfoData readInfo(Wire.In in, int bits) {
        UUID id = in.uuid();
        WrappedGameProfile profile = null;
        WrappedRemoteChatSessionData chat = null;
        EnumWrappers.NativeGameMode mode = EnumWrappers.NativeGameMode.SURVIVAL;
        boolean listed = false;
        boolean hat = false;
        int latency = 0;
        int order = 0;
        WrappedChatComponent name = null;
        if ((bits & 1) != 0) {
            profile = new WrappedGameProfile(id, in.string());
            int n = in.varInt();
            for (int i = 0; i < n; i++) {
                String key = in.string();
                String value = in.string();
                String signature = in.bool() ? in.string() : null;
                profile.getProperties().put(key, new WrappedSignedProperty(key, value, signature));
            }
        }
        if ((bits & 2) != 0 && in.bool()) {
            int start = in.position();
            in.skipChatSession();
            chat = new WrappedRemoteChatSessionData(in.slice(start));
        }
        if ((bits & 4) != 0) {
            mode = EnumWrappers.NativeGameMode.byId(in.varInt());
        }
        if ((bits & 8) != 0) {
            listed = in.bool();
        }
        if ((bits & 16) != 0) {
            latency = in.varInt();
        }
        if ((bits & 32) != 0 && in.bool()) {
            name = WrappedChatComponent.fromNbt(in.nbt());
        }
        if ((bits & 64) != 0) {
            order = in.varInt();
        }
        if ((bits & 128) != 0) {
            hat = in.bool();
        }
        return new PlayerInfoData(id, latency, listed, mode, profile, name, hat, order, chat);
    }

    private static void writeInfo(Wire.Out out, int bits, PlayerInfoData d) {
        UUID id = d.getProfileId() != null ? d.getProfileId() : d.getProfile().getUUID();
        out.uuid(id);
        if ((bits & 1) != 0) {
            WrappedGameProfile p = d.getProfile();
            if (p == null) {
                throw new IllegalArgumentException("Open Bukkit Layer: ADD_PLAYER needs a game profile");
            }
            out.string(p.getName());
            out.varInt(p.getProperties().size());
            for (WrappedSignedProperty prop : p.getProperties().values()) {
                out.string(prop.getName()).string(prop.getValue()).bool(prop.hasSignature());
                if (prop.hasSignature()) {
                    out.string(prop.getSignature());
                }
            }
        }
        if ((bits & 2) != 0) {
            WrappedRemoteChatSessionData chat = d.getRemoteChatSessionData();
            out.bool(chat != null);
            if (chat != null) {
                out.raw(chat.bytes());
            }
        }
        if ((bits & 4) != 0) {
            EnumWrappers.NativeGameMode mode = d.getGameMode();
            out.varInt(mode == null ? 0 : Math.max(mode.id(), 0));
        }
        if ((bits & 8) != 0) {
            out.bool(d.isListed());
        }
        if ((bits & 16) != 0) {
            out.varInt(d.getLatency());
        }
        if ((bits & 32) != 0) {
            out.bool(d.getDisplayName() != null);
            if (d.getDisplayName() != null) {
                out.raw(d.getDisplayName().toNbt());
            }
        }
        if ((bits & 64) != 0) {
            out.varInt(d.getListOrder());
        }
        if ((bits & 128) != 0) {
            out.bool(d.isShowHat());
        }
    }
}
