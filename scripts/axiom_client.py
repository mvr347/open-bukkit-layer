# SPDX-License-Identifier: Apache-2.0
"""The packets of the Axiom client mod for the scenario test: what the mod sends to the server's
Axiom plugin (version 10 of its messages), built from readable arguments, and the plugin's answers
read back. The load bot answers the handshake (`!axiom log`) and carries the bytes.

Steps (scripts/scenario_test.py; build them with packet() in scripts/scenarios.py):
  axiom <a|b> <packet> <arguments as JSON>   the bot sends the packet
  axiom <a|b> received <label>               records what the plugin sent the bot since the last
                                             time (paletted containers as counts per block,
                                             block entities decompressed, map orders sorted)
Block states are named as Vanilla writes them (minecraft:oak_stairs[facing=east,...]); the probe
turns them into the ids of the server's version. NBT values are Python values: int, float
(double), str, list, dict, bool (byte); ["byte"|"short"|"int"|"long"|"float"|"double", n] for
another number type."""

import collections
import ctypes
import ctypes.util
import json
import struct
import time
import uuid
import zipfile
import zlib

import snbt

NUMBER_TAGS = {"byte": (1, ">b"), "short": (2, ">h"), "int": (3, ">i"), "long": (4, ">q"),
               "float": (5, ">f"), "double": (6, ">d")}
VOID_AIR = "minecraft:void_air"
SPLIT = 31000


def pack_pos(x, y, z):
    """BlockPos.asLong."""
    v = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | (y & 0xFFF)
    return v - (1 << 64) if v >= 1 << 63 else v


def unpack_pos(v):
    def signed(n, bits):
        n &= (1 << bits) - 1
        return n - (1 << bits) if n >> (bits - 1) else n
    return [signed(v >> 38, 26), signed(v, 12), signed(v >> 12, 26)]


# AxiomConstants.MIN_POSITION_LONG, the end of a list of sections.
NO_SECTION = pack_pos(-33554432, -2048, -33554432)


# ---------------------------------------------------------------- writing

class Out(bytearray):
    def u8(self, v):
        self.append(v & 0xFF)

    def pack(self, fmt, *v):
        self.extend(struct.pack(">" + fmt, *v))

    def varint(self, v):
        v &= 0xFFFFFFFF
        while v >= 0x80:
            self.append(v & 0x7F | 0x80)
            v >>= 7
        self.append(v)

    def text(self, s):
        b = s.encode()
        self.varint(len(b))
        self.extend(b)

    def uuid(self, s):
        self.extend(uuid.UUID(s).bytes)

    def data(self, b):
        self.varint(len(b))
        self.extend(b)


def tag_of(v):
    if isinstance(v, bool):
        return 1, struct.pack(">b", v)
    if isinstance(v, int):
        return 3, struct.pack(">i", v)
    if isinstance(v, float):
        return 6, struct.pack(">d", v)
    if isinstance(v, str):
        b = v.encode()
        return 8, struct.pack(">H", len(b)) + b
    if isinstance(v, dict):
        out = b""
        for k, x in v.items():
            t, b = tag_of(x)
            key = k.encode()
            out += struct.pack(">BH", t, len(key)) + key + b
        return 10, out + b"\0"
    if len(v) == 2 and v[0] in NUMBER_TAGS:
        t, fmt = NUMBER_TAGS[v[0]]
        return t, struct.pack(fmt, v[1])
    items = [tag_of(x) for x in v]
    t = items[0][0] if items else 0
    return 9, struct.pack(">Bi", t, len(items)) + b"".join(b for _, b in items)


def network_nbt(v):
    """NBT as packets carry it: the root's type, no name; an end tag for none."""
    if v is None:
        return b"\0"
    t, b = tag_of(v)
    return bytes([t]) + b


def zstd_stored(data):
    """A zstd frame that stores its data uncompressed (needs no compressor and no dictionary)."""
    out = struct.pack("<IBI", 0xFD2FB528, 0b10100000, len(data))
    blocks = [data[i:i + 65536] for i in range(0, len(data), 65536)] or [b""]
    for i, b in enumerate(blocks):
        out += struct.pack("<I", len(b) << 3 | (i == len(blocks) - 1))[:3] + b
    return out


def block_entity(out, nbt):
    # NbtIo.write: the root with an empty name.
    raw = b"\x0a\0\0" + tag_of(nbt)[1]
    out.varint(len(raw))
    out.u8(0)
    out.data(zstd_stored(raw))


class States:
    """Block state ids of the server a side runs, asked of the probe once each."""

    def __init__(self, side):
        self.side, self.ids, self.names = side, {}, {}

    def load(self, names):
        missing = sorted(set(names) - self.ids.keys())
        for i in range(0, len(missing), 8):
            got = self.side.probe("state_ids " + ";".join(missing[i:i + 8]))
            if not isinstance(got, list):
                raise RuntimeError(f"no block state ids: {got}")
            self.ids.update(zip(missing[i:i + 8], got))
        return self.ids

    def name(self, sid):
        if sid not in self.names:
            name = self.side.probe(f"state_name {sid}")
            if not isinstance(name, str):
                return f"state {sid} ({name})"
            self.names[sid] = name
        return self.names[sid]


def container(out, cells, ids):
    """A paletted container of block states: 4096 names in y, z, x order, as a linear palette
    (up to 256 entries) or direct (15 bits, the global palette)."""
    palette = list(dict.fromkeys(cells))
    if len(palette) == 1:
        out.u8(0)
        out.varint(ids[palette[0]])
        return
    if len(palette) > 256:
        raise ValueError("too many different blocks in a section")
    bits = max(4, (len(palette) - 1).bit_length())
    out.u8(bits)
    out.varint(len(palette))
    for name in palette:
        out.varint(ids[name])
    index = {n: i for i, n in enumerate(palette)}
    per = 64 // bits
    for i in range(0, len(cells), per):
        word = 0
        for j, c in enumerate(cells[i:i + per]):
            word |= index[c] << (j * bits)
        out.pack("Q", word)


def cells(boxes):
    """{(sx, sy, sz): 4096 names or None} of a list of [x1, y1, z1, x2, y2, z2, name]; later boxes win."""
    sections = {}
    for x1, y1, z1, x2, y2, z2, name in boxes:
        for sx in range(x1 >> 4, (x2 >> 4) + 1):
            for sy in range(y1 >> 4, (y2 >> 4) + 1):
                for sz in range(z1 >> 4, (z2 >> 4) + 1):
                    c = sections.setdefault((sx, sy, sz), [None] * 4096)
                    x0, xe = max(x1 - sx * 16, 0), min(x2 - sx * 16, 15) + 1
                    for y in range(max(y1 - sy * 16, 0), min(y2 - sy * 16, 15) + 1):
                        for z in range(max(z1 - sz * 16, 0), min(z2 - sz * 16, 15) + 1):
                            base = (y * 16 + z) * 16
                            c[base + x0:base + xe] = [name] * (xe - x0)
    return sections


# ---------------------------------------------------------------- the packets

def hit(out, h):
    """NetworkHelper.readBlockHitResult: [x, y, z, face (0 down .. 5 east)]."""
    x, y, z, face = h
    out.pack("qBfffBB", pack_pos(x, y, z), face, 0.5, 0.5, 0.5, 0, 0)


def set_block(out, a, st):
    names = st.load(a["blocks"].values())
    out.varint(len(a["blocks"]))
    for pos, name in a["blocks"].items():
        out.pack("q", pack_pos(*map(int, pos.split())))
        out.varint(names[name])
    updates = a.get("updates", True)
    out.u8(updates)
    if updates:
        prevent = a.get("prevent", [])
        out.varint(len(prevent))
        for pos in prevent:
            out.pack("q", pack_pos(*pos))
    out.varint(a.get("reason", 0))
    out.u8(a.get("breaking", False))
    hit(out, a["hit"])
    out.varint(a.get("hand", 0))
    out.varint(a.get("sequence", -1))


def buffer_head(out, a, kind):
    out.text(a.get("world", "minecraft:overworld"))
    out.uuid("00000000-0000-0000-0000-0000000000aa")
    out.u8(kind)


def set_buffer(out, a, st):
    """boxes: see cells(); entities: {"x y z": block entity NBT}."""
    buffer_head(out, a, 0)
    sections = cells(a["boxes"])
    names = st.load({c for s in sections.values() for c in s if c} | {VOID_AIR})
    entities = collections.defaultdict(list)
    for pos, nbt in a.get("entities", {}).items():
        x, y, z = map(int, pos.split())
        entities[(x >> 4, y >> 4, z >> 4)].append((x & 15 | (y & 15) << 4 | (z & 15) << 8, nbt))
    for key, c in sections.items():
        out.pack("q", pack_pos(*key))
        container(out, [n or VOID_AIR for n in c], names)
        out.varint(len(entities[key]))
        for offset, nbt in entities[key]:
            out.pack("H", offset)
            block_entity(out, nbt)
    out.pack("q", NO_SECTION)
    out.varint(a.get("sends", 1024))


def set_biomes(out, a, st):
    """boxes in blocks: [x1, y1, z1, x2, y2, z2, biome]."""
    buffer_head(out, a, 1)
    palette = list(dict.fromkeys(b[6] for b in a["boxes"]))
    out.u8(len(palette))
    for name in palette:
        out.text(name)
    out.u8(0)  # the default value: none
    sections = {}
    for x1, y1, z1, x2, y2, z2, name in a["boxes"]:
        for x in range(x1, x2 + 1):
            for y in range(y1, y2 + 1):
                for z in range(z1, z2 + 1):
                    c = sections.setdefault((x >> 4, y >> 4, z >> 4), bytearray(4096))
                    c[(x & 15) | (y & 15) << 4 | (z & 15) << 8] = palette.index(name) + 1
    for key, c in sections.items():
        out.pack("q", pack_pos(*key))
        out.extend(c)
    out.pack("q", NO_SECTION)
    out.varint(a.get("sends", 1024))


def tick_blocks(out, a, st):
    """box: two corners, or positions: a list of [x, y, z]."""
    out.text(a.get("world", "minecraft:overworld"))
    if "box" in a:
        out.u8(1)
        out.pack("qq", pack_pos(*a["box"][:3]), pack_pos(*a["box"][3:]))
        return
    out.u8(0)
    sections = {}
    for x, y, z in a["positions"]:
        s = sections.setdefault((x >> 4, y >> 4, z >> 4), [0] * 256)
        s[(z & 15) * 16 + (y & 15)] |= 1 << (x & 15)
    out.varint(len(sections))
    for key, rows in sections.items():
        out.pack("q", pack_pos(*key))
        out.pack("256H", *rows)


def request_chunk_data(out, a, st):
    out.pack("q", a.get("id", 1))
    out.text(a.get("world", "minecraft:overworld"))
    out.u8(a.get("with_entities", True))
    for what in ("entities", "sections"):
        out.varint(len(a.get(what, [])))
        for pos in a.get(what, []):
            out.pack("q", pack_pos(*pos))


def spawn_entity(out, a, st):
    out.varint(len(a["entities"]))
    for e in a["entities"]:
        out.uuid(e["uuid"])
        out.pack("dddff", *e["at"], *e.get("rotation", [0, 0]))
        out.u8("copy" in e)
        if "copy" in e:
            out.uuid(e["copy"])
        out.extend(network_nbt(e.get("nbt")))


PASSENGERS = {"none": 0, "remove_all": 1, "add": 2, "remove": 3}


def manipulate_entity(out, a, st):
    """relative: a list of "x", "y", "z", "yaw", "pitch"."""
    out.varint(len(a["entities"]))
    for e in a["entities"]:
        out.uuid(e["uuid"])
        if "at" in e:
            out.u8(sum(1 << ["x", "y", "z", "yaw", "pitch"].index(r) for r in e.get("relative", [])))
            out.pack("dddff", *e["at"], *e.get("rotation", [0, 0]))
        else:
            out.u8(-1)
        out.extend(network_nbt(e.get("nbt")))
        out.varint(PASSENGERS[e.get("riders", "none")])
        if e.get("riders") in ("add", "remove"):
            uuids(out, e["who"])


def uuids(out, ids):
    out.varint(len(ids))
    for i in ids:
        out.uuid(i)


def delete_entity(out, a, st):
    uuids(out, a["entities"])


def request_entity_data(out, a, st):
    out.pack("q", a.get("id", 1))
    uuids(out, a["entities"])


def marker_nbt_request(out, a, st):
    out.uuid(a["entity"])
    out.varint(0)


def teleport(out, a, st):
    out.text(a.get("world", "minecraft:overworld"))
    out.pack("dddff", *a["at"], *a.get("rotation", [0, 0]))


def set_gamemode(out, a, st):
    out.u8(["survival", "creative", "adventure", "spectator"].index(a["mode"]))


def set_fly_speed(out, a, st):
    out.pack("f", a["speed"])


def set_world_time(out, a, st):
    out.text(a.get("world", "minecraft:overworld"))
    for key, fmt in (("time", "i"), ("freeze", "?")):
        out.u8(key in a)
        if key in a:
            out.pack(fmt, a[key])


def set_no_physical_trigger(out, a, st):
    out.u8(a["on"])


def set_world_property(out, a, st):
    out.text(a["property"])
    value = Out()
    if isinstance(a["value"], bool):
        out.varint(0)
        value.u8(a["value"])
    else:
        out.varint(1)
        value.varint(a["value"])
    out.data(value)
    out.varint(a.get("update", 1))


def annotation_update(out, a, st):
    """actions: {"create": uuid, "line": [[x, y, z], [dx, dy, dz], ...]}, {"text": ..}, {"delete": uuid},
    {"move": uuid, "to": [x, y, z]}, {"rotate": uuid, "to": [x, y, z, w]}, {"clear": true}."""
    out.varint(len(a["actions"]))
    for act in a["actions"]:
        if "create" in act:
            out.u8(0)
            out.uuid(act["create"])
            out.extend(bytes.fromhex(act["data"]))
        elif "delete" in act:
            out.u8(1)
            out.uuid(act["delete"])
        elif "move" in act:
            out.u8(2)
            out.uuid(act["move"])
            out.pack("fff", *act["to"])
        elif "rotate" in act:
            out.u8(4)
            out.uuid(act["rotate"])
            out.pack("ffff", *act["to"])
        else:
            out.u8(3)


def upload_blueprint(out, a, st):
    out.text(a["path"])
    out.varint(2)
    out.text(a["name"])
    out.text("scenario")
    out.varint(0)
    sections = cells(a["boxes"])
    out.pack("i?", sum(1 for s in sections.values() for c in s if c), False)
    out.data(b"")
    names = st.load({c for s in sections.values() for c in s if c} | {VOID_AIR})
    out.varint(len(sections))
    for key, c in sections.items():
        out.pack("q", pack_pos(*key))
        container(out, [n or VOID_AIR for n in c], names)
    entities = a.get("entities", {})
    out.varint(len(entities))
    for pos, nbt in entities.items():
        out.pack("q", pack_pos(*map(int, pos.split())))
        block_entity(out, nbt)
    out.varint(0)


def request_blueprint(out, a, st):
    out.text(a["path"])


def raw(out, a, st):
    out.extend(bytes.fromhex(a["hex"]))


CHANNEL = {"set_biomes": "set_buffer"}


def packet(who, kind, **args):
    """The step that has bot `who` send a packet."""
    return f"axiom {who} {kind} {json.dumps(args)}"


# ---------------------------------------------------------------- reading

class In:
    def __init__(self, b):
        self.b, self.i = b, 0

    def take(self, n):
        if self.i + n > len(self.b):
            raise ValueError("packet too short")
        self.i += n
        return self.b[self.i - n:self.i]

    def u8(self):
        return self.take(1)[0]

    def un(self, fmt):
        v = struct.unpack(">" + fmt, self.take(struct.calcsize(">" + fmt)))
        return v[0] if len(v) == 1 else list(v)

    def varint(self):
        v = shift = 0
        while True:
            b = self.u8()
            v |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                return v - (1 << 32) if v >= 1 << 31 else v

    def text(self):
        return self.take(self.varint()).decode()

    def uuid(self):
        return str(uuid.UUID(bytes=bytes(self.take(16))))

    def left(self):
        return len(self.b) - self.i


def read_tag(r, t):
    if t == 0:
        return None
    if t <= 6:
        return r.un("bhiqfd"[t - 1])
    if t == 7:
        return ["bytes", r.take(r.un("i")).hex()]
    if t == 8:
        return r.take(r.un("H")).decode("utf-8", "replace")
    if t == 9:
        inner = r.u8()
        return [read_tag(r, inner) for _ in range(r.un("i"))]
    if t == 10:
        out = {}
        while (k := r.u8()) != 0:
            name = r.take(r.un("H")).decode()
            out[name] = read_tag(r, k)
        return out
    return ["ints" if t == 11 else "longs"] + [r.un("i" if t == 11 else "q") for _ in range(r.un("i"))]


def network_tag(r):
    return read_tag(r, r.u8())


class Dictionary:
    """Decompresses the plugin's block entities (libzstd, with the dictionary in its jar)."""

    def __init__(self, jar):
        with zipfile.ZipFile(jar) as z:
            self.dict = z.read("zstd_dictionaries/block_entities_v1.dict")
        self.lib = ctypes.CDLL(ctypes.util.find_library("zstd") or "libzstd.so.1")
        self.lib.ZSTD_createDCtx.restype = ctypes.c_void_p
        self.lib.ZSTD_decompress_usingDict.restype = ctypes.c_size_t
        self.lib.ZSTD_decompress_usingDict.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_size_t,
                                                       ctypes.c_char_p, ctypes.c_size_t, ctypes.c_char_p,
                                                       ctypes.c_size_t]
        self.ctx = self.lib.ZSTD_createDCtx()

    def nbt(self, r):
        size = r.varint()
        r.u8()
        data = bytes(r.take(r.varint()))
        out = ctypes.create_string_buffer(size)
        n = self.lib.ZSTD_decompress_usingDict(self.ctx, out, size, data, len(data), self.dict, len(self.dict))
        if n != size:
            raise ValueError("cannot decompress a block entity")
        inner = In(out.raw[:n])
        inner.u8()
        inner.un("H")
        return read_tag(inner, 10)


def world_data(tag):
    """Entity or block entity data without the keys Paper adds for itself."""
    return {k: v for k, v in tag.items() if not snbt.PAPER_KEYS.search(k)} if isinstance(tag, dict) else tag


def read_container(r, st):
    """A paletted container as [blocks per name, CRC of the 4096 names in order]."""
    bits = r.u8()
    if bits == 0:
        cells = [r.varint()] * 4096
    else:
        palette = [r.varint() for _ in range(r.varint())] if bits <= 8 else None
        per = 64 // bits
        cells = []
        while len(cells) < 4096:
            word = r.un("Q")
            cells += [(word >> (j * bits)) & ((1 << bits) - 1) for j in range(min(per, 4096 - len(cells)))]
        if palette is not None:
            cells = [palette[c] for c in cells]
    counts = collections.Counter(cells)
    names = {sid: st.name(sid) for sid in counts}
    order = zlib.crc32("\n".join(names[c] for c in cells).encode())
    return [{names[s]: n for s, n in counts.items()}, order]


def marker(r):
    out = {"uuid": r.uuid(), "at": r.un("ddd"), "name": r.text() if r.u8() else None}
    flags = r.u8()
    if flags:
        out["min"], out["max"] = r.un("ddd"), r.un("ddd")
        for bit, key, fmt in ((2, "line", "i"), (4, "thickness", "f"), (8, "face", "i")):
            if flags & bit:
                out[key] = r.un(fmt)
    return out


def widget(r):
    return r.b[r.i:].hex()


def decode(channel, r, st, zstd):
    if channel == "response_chunk_data":
        out = {"id": r.un("q"), "entities": {}, "sections": {}}
        while (pos := r.un("q")) != NO_SECTION:
            out["entities"][str(unpack_pos(pos))] = world_data(zstd.nbt(r))
        while (pos := r.un("q")) != NO_SECTION:
            out["sections"][str(unpack_pos(pos))] = read_container(r, st) if r.u8() else "air"
        out["last"] = bool(r.u8())
        return out
    if channel == "response_entity_data":
        return {"id": r.un("q"), "last": bool(r.u8()), "entities": {r.uuid(): world_data(network_tag(r)) for _ in range(r.varint())}}
    if channel == "marker_data":
        return {"changed": sorted((marker(r) for _ in range(r.varint())), key=lambda m: m["uuid"]),
                "gone": sorted(r.uuid() for _ in range(r.varint()))}
    if channel == "marker_nbt_response":
        return {"uuid": r.uuid(), "nbt": network_tag(r)}
    if channel == "ack_world_properties":
        return r.varint()
    if channel == "set_world_property":
        return [r.text(), r.varint(), r.take(r.varint()).hex()]
    if channel == "enable":
        out = [bool(r.u8())]
        return out + [r.b[r.i:].hex()]
    if channel == "update_available_dispatch_sends":
        return [r.varint(), r.varint()]
    if channel == "response_blueprint":
        out = {"path": r.text(), "version": r.varint(), "name": r.text(), "author": r.text(),
               "tags": [r.text() for _ in range(r.varint())], "blocks": r.un("i"), "air": bool(r.u8()),
               "thumbnail": r.take(r.varint()).hex()}
        out["sections"] = {str(unpack_pos(r.un("q"))): read_container(r, st) for _ in range(r.varint())}
        out["entities"] = {str(unpack_pos(r.un("q"))): world_data(zstd.nbt(r)) for _ in range(r.varint())}
        out["spawned"] = [network_tag(r) for _ in range(r.varint())]
        return out
    return r.b[r.i:].hex()


# How many of these a client gets depends on the tick its packets arrive in.
TIMED = ("update_available_dispatch_sends",)


# ---------------------------------------------------------------- the step

def client(side):
    if not hasattr(side, "axiom_states"):
        side.axiom_states = States(side)
    return side.axiom_states


def send(side, bot, kind, args):
    st = client(side)
    out = Out()
    globals()[kind](out, args, st)
    channel = args.get("channel") or CHANNEL.get(kind, kind)
    if len(out) <= 32000:
        side.bots.send(f"say @{bot} !payload axiom:{channel} {out.hex()}")
        return
    # Longer packets go through the tunnel in parts, uncompressed.
    whole = Out()
    whole.text("axiom:" + channel)
    whole.pack("ib", len(out), 0)
    whole.extend(out)
    parts = [whole[i:i + SPLIT - 1] for i in range(0, len(whole), SPLIT - 1)]
    for i, part in enumerate(parts):
        flags = (i == 0) | (i == len(parts) - 1) << 1
        side.bots.send(f"say @{bot} !payload axiom:tunnel {flags:02x}{part.hex()}")
        time.sleep(0.15)  # the load bot keeps only the newest line until its next tick


def received(side, bot, jar):
    """The plugin's messages to the bot since the last call; the bot's other lines stay."""
    with side.bots.lock:
        mine = [l for l in side.bots.lines if l["bot"] == bot and l["kind"] == "axiom"
                and str(l.get("json", "")).startswith("received ")]
        side.bots.lines = [l for l in side.bots.lines if l not in mine]
    st = client(side)
    if not hasattr(side, "axiom_zstd"):
        side.axiom_zstd = Dictionary(jar)
    out = []
    for l in mine:
        _, channel, data = (l["json"] + " ").split(" ", 2)
        if channel in TIMED:
            continue
        r = In(bytes.fromhex(data.strip()))
        try:
            out.append([channel, decode(channel, r, st, side.axiom_zstd)])
        except (ValueError, IndexError, struct.error) as e:
            out.append([channel, f"unreadable ({e}): {data[:200]}"])
    return out
