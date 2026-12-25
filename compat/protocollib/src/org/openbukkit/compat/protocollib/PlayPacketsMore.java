// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import static org.openbukkit.compat.protocollib.Codecs.*;
import static org.openbukkit.compat.protocollib.PlayPackets.*;

import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.MinecraftKey;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * The play packets of {@link PlayPackets} whose wire format nests, reorders or leaves out fields
 * of their class (spawn info, entity moves, scoreboard and structure block packets).
 */
final class PlayPacketsMore {
    private PlayPacketsMore() {}

    static void init() {
        clientbound();
        serverbound();
    }

    static final String[] SIGN_SIDES = {"BACK", "FRONT"};
    static final String[] ANCHORS = {"FEET", "EYES"};
    static final String ANCHOR = "EntityAnchorArgument$Anchor";

    /** {@code ChatTypeDecoration}: translation key, parameters, style. */
    static final Skip CHAT_DECORATION = seq(STRING, list(VARINT), NBT);

    /** {@code ChatType.Bound}: the chat type (id + 1, or 0 and an inline type), name and target name. */
    static final Skip CHAT_TYPE_BOUND = in -> {
        if (in.varInt() == 0) {
            CHAT_DECORATION.skip(in);
            CHAT_DECORATION.skip(in);
        }
        in.nbt();
        optional(NBT).skip(in);
    };

    /** {@code FilterMask}: its type and, when partly filtered, its bits. */
    static final Skip FILTER_MASK = in -> {
        if (in.varInt() == 2) {
            BYTES.skip(in);
        }
    };

    /** {@code SignedMessageBody.Packed}: content, time, salt and the last seen signatures. */
    static final Skip SIGNED_BODY = seq(STRING, bytes(16), list(PACKED_SIGNATURE));

    /** {@code ClientboundSetPlayerTeamPacket.Parameters}: name, prefix, suffix, visibility, collision, colour, options. */
    static final Skip TEAM_PARAMETERS = seq(NBT, NBT, NBT, VARINT, VARINT, optional(VARINT), bytes(1));

    private static void clientbound() {
        cb(
                "login",
                int32(),
                bool(),
                kept("Set<ResourceKey<Level>>", list(STRING), ZERO),
                varInt(),
                varInt(),
                varInt(),
                bool(),
                bool(),
                bool(),
                kept("CommonPlayerSpawnInfo", SPAWN_INFO, null),
                bool(),
                bool());
        cb("respawn", kept("CommonPlayerSpawnInfo", SPAWN_INFO, null), i8());
        cb("move_entity_pos", moveEntity(true, false));
        cb("move_entity_pos_rot", moveEntity(true, true));
        cb("move_entity_rot", moveEntity(false, true));
        cb("open_sign_editor", blockPos(), enumVarInt("SignTextSlot", SIGN_SIDES));
        cb(
                "player_chat",
                varInt(),
                uuid(),
                varInt(),
                kept("Optional<MessageSignature>", optional(bytes(256)), ZERO),
                kept("SignedMessageBody$Packed", SIGNED_BODY, null),
                optComponent(),
                kept("FilterMask", FILTER_MASK, ZERO),
                kept("ChatType$Bound", CHAT_TYPE_BOUND, null));
        cb("player_look_at", lookAt());
        cb("player_rotation", f32(), bool(), f32(), bool());
        cb(
                "player_position",
                varInt(),
                kept("PositionMoveRotation", POSITION_MOVE_ROTATION, new byte[56]),
                kept("Set<Relative>", bytes(4), new byte[4]));
        cb(
                "teleport_entity",
                varInt(),
                kept("PositionMoveRotation", POSITION_MOVE_ROTATION, new byte[56]),
                kept("Set<Relative>", bytes(4), new byte[4]),
                bool());
        cb("set_objective", string(), objective());
        cb("set_player_team", team());
        cb("swing_animation", varInt(), hand(), kept("SwingAnimation", seq(VARINT, VARINT), new byte[2]));
        cb("stop_sound", stopSound());
        cb("transfer", string(), varInt(), kept("Map<String,String>", list(seq(STRING, STRING)), ZERO));
        cb(
                "test_instance_block_status",
                component(),
                kept("Optional<Vec3i>", optional(seq(VARINT, VARINT, VARINT)), ZERO));
        // The particle options come first and have a format per particle type: the layer keeps the packet as it is.
        cb(
                "level_particles",
                rest(
                        null,
                        rawSlot("ParticleOptions"),
                        boolSlot(),
                        boolSlot(),
                        doubleSlot(),
                        doubleSlot(),
                        doubleSlot(),
                        floatSlot(),
                        floatSlot(),
                        floatSlot(),
                        floatSlot(),
                        floatSlot(),
                        floatSlot(),
                        intSlot(),
                        rawSlot("ClientboundLevelParticlesPacket$RandomizationType")));
    }

    private static Slot doubleSlot() {
        return slot("double", Kind.DOUBLE, 0.0);
    }

    private static Slot floatSlot() {
        return slot("float", Kind.FLOAT, 0f);
    }

    /**
     * A {@code move_entity_*} packet: entity, delta, yRot, xRot, onGround, hasRot, hasPos. The
     * delta (kept as its step count and bytes) and onGround share a VarInt on the wire.
     */
    private static Part[] moveEntity(boolean pos, boolean rot) {
        Slot[] slots = {
            slot("VecDelta", Kind.RAW, () -> new Raw(new byte[7])),
            slot("byte", Kind.BYTE, (byte) 0),
            slot("byte", Kind.BYTE, (byte) 0),
            boolSlot()
        };
        Part body = part(
                slots,
                (in, v, at) -> {
                    if (pos) {
                        int properties = in.varInt();
                        v[at + 3] = (properties & 1) != 0;
                        v[at] = new Raw(vecDelta(in, properties >>> 1));
                    } else {
                        v[at] = new Raw(new byte[7]);
                        v[at + 3] = in.bool();
                    }
                    v[at + 1] = rot ? in.i8() : (byte) 0;
                    v[at + 2] = rot ? in.i8() : (byte) 0;
                },
                (out, v, at) -> {
                    boolean onGround = (Boolean) v[at + 3];
                    if (pos) {
                        Wire.In delta = new Wire.In(((Raw) v[at]).bytes(), 0);
                        out.varInt(delta.varInt() << 1 | (onGround ? 1 : 0)).raw(delta.rest());
                    } else {
                        out.bool(onGround);
                    }
                    if (rot) {
                        out.u8((Byte) v[at + 1]).u8((Byte) v[at + 2]);
                    }
                });
        return new Part[] {
            varInt(), body, absent("boolean", Kind.BOOLEAN, () -> rot), absent("boolean", Kind.BOOLEAN, () -> pos)
        };
    }

    /** A {@code VecDelta}: three shorts, or (with steps) a start flag and per step its ticks and shorts. */
    private static byte[] vecDelta(Wire.In in, int steps) {
        int start = in.position();
        if (steps == 0) {
            in.skip(6);
        } else {
            in.skip(1);
            for (int i = 0; i < steps; i++) {
                in.varInt();
                in.skip(6);
            }
        }
        return new Wire.Out().varInt(steps).raw(in.range(start, in.position())).bytes();
    }

    /** x, y, z, entity, from anchor, to anchor, atEntity: the from anchor comes first on the wire. */
    private static Part lookAt() {
        Slot[] slots = {
            slot("double", Kind.DOUBLE, 0.0),
            slot("double", Kind.DOUBLE, 0.0),
            slot("double", Kind.DOUBLE, 0.0),
            intSlot(),
            enumSlot(ANCHOR, ANCHORS),
            enumSlot(ANCHOR, ANCHORS),
            boolSlot()
        };
        return part(
                slots,
                (in, v, at) -> {
                    v[at + 4] = constant(ANCHOR, ANCHORS, in.varInt());
                    v[at] = in.f64();
                    v[at + 1] = in.f64();
                    v[at + 2] = in.f64();
                    boolean entity = in.bool();
                    v[at + 6] = entity;
                    v[at + 3] = entity ? in.varInt() : 0;
                    v[at + 5] = entity ? constant(ANCHOR, ANCHORS, in.varInt()) : null;
                },
                (out, v, at) -> {
                    out.varInt(((Constant) v[at + 4]).id());
                    out.f64((Double) v[at]).f64((Double) v[at + 1]).f64((Double) v[at + 2]);
                    boolean entity = (Boolean) v[at + 6];
                    out.bool(entity);
                    if (entity) {
                        out.varInt((Integer) v[at + 3]);
                        out.varInt(v[at + 5] == null ? 0 : ((Constant) v[at + 5]).id());
                    }
                });
    }

    /** Display name, render type, number format and method: the method comes first on the wire. */
    private static Part objective() {
        String type = "ObjectiveCriteria$RenderType";
        String[] types = {"INTEGER", "HEARTS"};
        Slot[] slots = {
            slot("Component", Kind.COMPONENT, () -> WrappedChatComponent.fromText("")),
            enumSlot(type, types),
            slot("Optional<NumberFormat>", Kind.RAW, Optional::empty),
            intSlot()
        };
        return part(
                slots,
                (in, v, at) -> {
                    int method = in.i8();
                    v[at + 3] = method;
                    boolean details = method == 0 || method == 2;
                    v[at] = details ? WrappedChatComponent.fromNbt(in.nbt()) : WrappedChatComponent.fromText("");
                    v[at + 1] = constant(type, types, details ? in.varInt() : 0);
                    v[at + 2] = details ? numberFormat(in) : Optional.empty();
                },
                (out, v, at) -> {
                    int method = (Integer) v[at + 3];
                    out.u8(method);
                    if (method == 0 || method == 2) {
                        out.raw(component(v[at]).toNbt());
                        out.varInt(((Constant) v[at + 1]).id());
                        writeKept(out, v[at + 2]);
                    }
                });
    }

    /** An optional {@code NumberFormat}: empty, or kept as its bytes. */
    private static Object numberFormat(Wire.In in) {
        int start = in.position();
        if (!in.bool()) {
            return Optional.empty();
        }
        NUMBER_FORMAT.skip(in);
        return new Raw(in.range(start, in.position()));
    }

    /** An optional value the layer keeps as its bytes when present. */
    private static void writeKept(Wire.Out out, Object x) {
        if (x instanceof Raw r) {
            out.raw(r.bytes());
        } else if (x instanceof Optional<?> o && o.isEmpty()) {
            out.bool(false);
        } else {
            throw new IllegalArgumentException("Open Bukkit Layer: cannot write " + x + ": it maps no such value");
        }
    }

    /** Method, name, players, parameters: name and method first on the wire, each part only for some methods. */
    private static Part team() {
        Slot[] slots = {
            intSlot(),
            slot("String", Kind.STRING, ""),
            slot("List<String>", Kind.STRING_LIST, ArrayList::new),
            slot("Optional<ClientboundSetPlayerTeamPacket$Parameters>", Kind.RAW, Optional::empty)
        };
        return part(
                slots,
                (in, v, at) -> {
                    v[at + 1] = in.string();
                    int method = in.i8();
                    v[at] = method;
                    if (method == 0 || method == 2) {
                        int start = in.position();
                        TEAM_PARAMETERS.skip(in);
                        v[at + 3] = new Raw(in.range(start, in.position()));
                    } else {
                        v[at + 3] = Optional.empty();
                    }
                    List<String> players = new ArrayList<>();
                    if (method == 0 || method == 3 || method == 4) {
                        int n = in.varInt();
                        for (int i = 0; i < n; i++) {
                            players.add(in.string());
                        }
                    }
                    v[at + 2] = players;
                },
                (out, v, at) -> {
                    int method = (Integer) v[at];
                    out.string((String) v[at + 1]).u8(method);
                    if (method == 0 || method == 2) {
                        if (!(v[at + 3] instanceof Raw r)) {
                            throw new IllegalArgumentException(
                                    "Open Bukkit Layer: a team packet of method " + method + " needs its parameters");
                        }
                        out.raw(r.bytes());
                    }
                    if (method == 0 || method == 3 || method == 4) {
                        List<?> players = (List<?>) v[at + 2];
                        out.varInt(players.size());
                        for (Object p : players) {
                            out.string((String) p);
                        }
                    }
                });
    }

    /** Name and source, both optional: a flags byte, then the source before the name. */
    private static Part stopSound() {
        Slot[] slots = {
            slot("Identifier", Kind.KEY, () -> null), new Slot("SoundSource", Kind.ENUM, () -> null, SOUND_SOURCES)
        };
        return part(
                slots,
                (in, v, at) -> {
                    int flags = in.u8();
                    v[at + 1] = (flags & 1) != 0 ? constant("SoundSource", SOUND_SOURCES, in.varInt()) : null;
                    v[at] = (flags & 2) != 0 ? MinecraftKey.fromHandle(in.string()) : null;
                },
                (out, v, at) -> {
                    out.u8((v[at + 1] != null ? 1 : 0) | (v[at] != null ? 2 : 0));
                    if (v[at + 1] != null) {
                        out.varInt(((Constant) v[at + 1]).id());
                    }
                    if (v[at] != null) {
                        out.string(key(v[at]));
                    }
                });
    }

    private static void serverbound() {
        sb("accept_teleportation", varInt(), f64(), f64(), f64(), f32(), f32());
        sb(
                "client_information",
                kept(
                        "ClientInformation",
                        seq(STRING, bytes(1), VARINT, bytes(2), VARINT, bytes(2), VARINT),
                        new byte[9]));
        sb("set_command_block", blockPos(), string(), commandBlock());
        sb("sign_update", blockPos(), signLines(), enumVarInt("SignTextSlot", SIGN_SIDES));
        sb(
                "spectator_action",
                one(
                        "OptionalInt",
                        Kind.RAW,
                        OptionalInt::empty,
                        (in, v) -> {
                            int n = in.varInt();
                            return n == 0 ? OptionalInt.empty() : OptionalInt.of(n - 1);
                        },
                        (out, x, v) -> {
                            OptionalInt o = (OptionalInt) x;
                            out.varInt(o.isPresent() ? o.getAsInt() + 1 : 0);
                        }));
        sb("set_game_rule", kept("List<ServerboundSetGameRulePacket$Entry>", list(seq(VARINT, STRING)), ZERO));
        sb(
                "set_structure_block",
                blockPos(),
                enumVarInt("StructureBlockEntity$UpdateType", "UPDATE_DATA", "SAVE_AREA", "LOAD_AREA", "SCAN_AREA"),
                enumVarInt("StructureMode", "SAVE", "LOAD", "CORNER", "DATA"),
                string(),
                structureOffset(),
                kept("Vec3i", bytes(3), new byte[3]),
                enumVarInt("Mirror", "NONE", "LEFT_RIGHT", "FRONT_BACK"),
                enumWrap("Rotation", "NONE", "CLOCKWISE_90", "CLOCKWISE_180", "COUNTERCLOCKWISE_90"),
                string(),
                structureFlags());
        sb(
                "set_jigsaw_block",
                blockPos(),
                identifier(),
                identifier(),
                identifier(),
                string(),
                jointType(),
                varInt(),
                varInt());
        sb(
                "test_instance_block_action",
                blockPos(),
                enumWrap(
                        "ServerboundTestInstanceBlockActionPacket$Action",
                        "INIT",
                        "QUERY",
                        "SET",
                        "RESET",
                        "SAVE",
                        "EXPORT",
                        "RUN"),
                kept(
                        "TestInstanceBlockEntity$Data",
                        seq(optional(STRING), VARINT, VARINT, VARINT, VARINT, bytes(1), VARINT, optional(NBT)),
                        new byte[8]));
        sb("custom_click_action", identifier(), kept("Optional<Tag>", BYTES, new byte[] {1, 0}));
        sb("punch");
        sb("player_action", playerAction());
    }

    /** An enum by its index; an index out of range wraps around, as Vanilla decodes it. */
    private static Part enumWrap(String type, String... names) {
        return part(
                new Slot[] {enumSlot(type, names)},
                (in, v, at) -> v[at] = constant(type, names, Math.floorMod(in.varInt(), names.length)),
                (out, v, at) -> out.varInt(((Constant) v[at]).id()));
    }

    /** Track output, conditional, automatic and the mode: the mode first, then the flags. */
    private static Part commandBlock() {
        String type = "CommandBlockEntity$Mode";
        String[] modes = {"SEQUENCE", "AUTO", "REDSTONE"};
        return part(
                new Slot[] {boolSlot(), boolSlot(), boolSlot(), enumSlot(type, modes)},
                (in, v, at) -> {
                    v[at + 3] = constant(type, modes, in.varInt());
                    int flags = in.u8();
                    v[at] = (flags & 1) != 0;
                    v[at + 1] = (flags & 2) != 0;
                    v[at + 2] = (flags & 4) != 0;
                },
                (out, v, at) -> out.varInt(((Constant) v[at + 3]).id()).u8(bits(v, at, 1, 2, 4)));
    }

    /** The four lines of a sign, without a count. */
    private static Part signLines() {
        return one(
                "List<String>",
                Kind.STRING_LIST,
                ArrayList::new,
                (in, v) -> {
                    List<String> lines = new ArrayList<>(4);
                    for (int i = 0; i < 4; i++) {
                        lines.add(in.string());
                    }
                    return lines;
                },
                (out, x, v) -> {
                    List<?> lines = (List<?>) x;
                    if (lines.size() != 4) {
                        throw new IllegalArgumentException("A sign has 4 lines, not " + lines.size());
                    }
                    for (Object line : lines) {
                        out.string((String) line);
                    }
                });
    }

    /** A structure's offset: three bytes, each within -48..48. */
    private static Part structureOffset() {
        return one(
                "BlockPos",
                Kind.BLOCK_POS,
                () -> BlockPosition.ORIGIN,
                (in, v) -> new BlockPosition(clamp(in.i8()), clamp(in.i8()), clamp(in.i8())),
                (out, x, v) -> {
                    BlockPosition p = (BlockPosition) x;
                    out.u8(p.getX()).u8(p.getY()).u8(p.getZ());
                });
    }

    private static int clamp(int offset) {
        return Math.max(-48, Math.min(48, offset));
    }

    /** ignoreEntities, strict, showAir, showBoundingBox, integrity, seed: integrity and seed first, then the flags. */
    private static Part structureFlags() {
        return part(
                new Slot[] {
                    boolSlot(),
                    boolSlot(),
                    boolSlot(),
                    boolSlot(),
                    slot("float", Kind.FLOAT, 0f),
                    slot("long", Kind.LONG, 0L)
                },
                (in, v, at) -> {
                    v[at + 4] = Math.max(0f, Math.min(1f, in.f32()));
                    v[at + 5] = in.varLong();
                    int flags = in.u8();
                    v[at] = (flags & 1) != 0;
                    v[at + 1] = (flags & 8) != 0;
                    v[at + 2] = (flags & 2) != 0;
                    v[at + 3] = (flags & 4) != 0;
                },
                (out, v, at) ->
                        out.f32((Float) v[at + 4]).varLong((Long) v[at + 5]).u8(bits(v, at, 1, 8, 2, 4)));
    }

    /** A jigsaw joint, sent as its name; an unknown name is aligned. */
    private static Part jointType() {
        String type = "JigsawBlockEntity$JointType";
        String[] joints = {"ROLLABLE", "ALIGNED"};
        return part(
                new Slot[] {enumSlot(type, joints)},
                (in, v, at) -> v[at] = constant(type, joints, in.string().equals("rollable") ? 0 : 1),
                (out, v, at) -> out.string(((Constant) v[at]).name().toLowerCase(Locale.ROOT)));
    }

    /** Position, direction, action, sequence: the action first on the wire, the direction as a byte. */
    private static Part playerAction() {
        String type = "ServerboundPlayerActionPacket$Action";
        String[] actions = {
            "START_DESTROY_BLOCK",
            "CHANGE_DESTROY_DIRECTION",
            "ABORT_DESTROY_BLOCK",
            "STOP_DESTROY_BLOCK",
            "DROP_ALL_ITEMS",
            "DROP_ITEM",
            "RELEASE_USE_ITEM",
            "CANCEL_USE_ITEM",
            "SWAP_ITEM_WITH_OFFHAND",
            "STAB"
        };
        return part(
                new Slot[] {
                    slot("BlockPos", Kind.BLOCK_POS, () -> BlockPosition.ORIGIN),
                    enumSlot("Direction", DIRECTIONS),
                    enumSlot(type, actions),
                    intSlot()
                },
                (in, v, at) -> {
                    v[at + 2] = constant(type, actions, in.varInt());
                    v[at] = readPos(in);
                    v[at + 1] = constant("Direction", DIRECTIONS, Math.abs(in.u8() % 6));
                    v[at + 3] = in.varInt();
                },
                (out, v, at) -> {
                    out.varInt(((Constant) v[at + 2]).id());
                    writePos(out, v[at]);
                    out.u8(((Constant) v[at + 1]).id()).varInt((Integer) v[at + 3]);
                });
    }
}
