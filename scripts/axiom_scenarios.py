# SPDX-License-Identifier: Apache-2.0
"""The scenarios of the Axiom client mod (scripts/scenarios.py): the load bot sends the packets of
the mod's builder and editor mode (scripts/axiom_client.py), and the world, the entities and the
plugin's answers are compared with Paper's."""
import struct

from axiom_client import packet as P

# The switches the plugin ships turned off are on.
CONFIG = """\
max-chunk-sends-per-tick: 0
max-chunk-relights-per-tick: 0
max-chunk-load-distance: 256
allow-teleport-between-worlds: true
blueprint-sharing: true
log-large-block-buffer-changes: true
send-markers: true
allow-annotations: true
infinite-reach-limit: 256
"""
# Restrictions of a server owner: blocks, entities and a world the editor may not touch.
LIMITS = """\
max-chunk-load-distance: 0
allow-teleport-between-worlds: false
blacklist-world-regex: '.*nether.*'
block-buffer-rate-limit: 2
blacklist-entities: ['minecraft:interaction']
disallowed-blocks: ['tnt']
"""
# No random ticks: water a scenario places in a cold biome would freeze now and then.
START = [
    "con gamerule random_tick_speed 0", "con gamerule spawn_mobs false", "con gamerule send_command_feedback false", "con gamerule show_advancement_messages false",
    "a !axiom log", "until a axiom:.enabled 30", "a !fly", "axiom a received _start", "chat _start"]


def U(n):
    return f"00000000-0000-4000-8000-0000000000{n:02x}"


def block(**args):
    return P("a", "set_block", **args)


def paste(who="a", **args):
    return P(who, "set_buffer", **args)


def annotations(*actions):
    return P("a", "annotation_update", actions=list(actions))


def text(words, at):
    """The data of a text annotation."""
    raw = words.encode()
    return (bytes([1, len(raw)]) + raw + struct.pack(">fff", *at) + struct.pack(">ffff", 0, 0, 0, 1) + b"\1"
            + struct.pack(">ff", 0, 1.0) + b"\0" + struct.pack(">i", -1) + b"\1").hex()


# Builder mode: one block at a time, with and without updates, with the data of the held item.
PLACE = "area world 1 200 1 6 203 3"
PLACING = [
    "con gamemode creative pt00000",
    # builder mode: one block with updates, against the floor
    block(blocks={"1 200 1": "minecraft:oak_fence"}, hit=[1, 199, 1, 1], sequence=5),
    block(blocks={"2 200 1": "minecraft:oak_fence"}, hit=[2, 199, 1, 1], sequence=6), "probe fences " + PLACE,
    block(blocks={"1 201 1": "minecraft:sand", "2 203 1": "minecraft:sand"}, hit=[1, 200, 1, 1]), "wait 2",
    "probe sand " + PLACE,
    # prevented updates
    block(blocks={"4 200 1": "minecraft:oak_fence", "5 200 1": "minecraft:oak_fence"}, prevent=[[4, 200, 1]],
        hit=[4, 199, 1, 1]),
    "probe prevent " + PLACE,
    # no updates
    block(blocks={"6 200 1": "minecraft:oak_fence", "6 203 3": "minecraft:sand", "3 201 2": "minecraft:torch",
        "1 200 3": "minecraft:redstone_wire"}, updates=False, hit=[6, 199, 1, 1]),
    "wait 1", "probe noupdate " + PLACE,
    # breaking
    block(blocks={"2 200 1": "minecraft:air"}, breaking=True, hit=[2, 200, 1, 1]), "probe broke " + PLACE,
    block(blocks={"6 200 1": "minecraft:air"}, updates=False, breaking=True, hit=[6, 200, 1, 1]),
    "probe broke_noupdate " + PLACE,
    # the held item's data goes to the block: a chest with a name and items, a shulker box, a sign, a head
    "con item replace entity pt00000 weapon.mainhand with chest[custom_name=\"Crate\",container=[{slot:3,item:{id:\"minecraft:diamond\",count:7}}]]",
    block(blocks={"2 200 2":"minecraft:chest[facing=north,type=single,waterlogged=false]"},hit=[2,199,2,1]),
    "data chest block 2 200 2",
    "con item replace entity pt00000 weapon.mainhand with shulker_box[container=[{slot:0,item:{id:\"minecraft:emerald\",count:5}}]]",
    block(blocks={"3 200 2":"minecraft:shulker_box[facing=up]"},hit=[3,199,2,1]),
        "data shulker block 3 200 2",
    "con item replace entity pt00000 weapon.mainhand with oak_sign[block_entity_data={id:\"minecraft:sign\",front_text:{messages:[\"a\",\"b\",\"\",\"\"]}}]",
    block(blocks={"4 200 2":"minecraft:oak_sign[rotation=8,waterlogged=false]"},hit=[4,199,2,1]),
    "data sign block 4 200 2", "con item replace entity pt00000 weapon.mainhand with player_head[profile=\"Notch\"]",
    block(blocks={"5 200 2":"minecraft:player_head[powered=false,rotation=4]"},hit=[5,199,2,1]),
    "data head block 5 200 2", "con item replace entity pt00000 weapon.mainhand with wither_skeleton_skull",
    "con item replace entity pt00000 weapon.mainhand with chest",
    block(blocks={"6 200 2":"minecraft:chest[facing=north,type=single,waterlogged=false]"},updates=False,hit=[6,199,2,1]),
    "data chest2 block 6 200 2",
    # replace a filled chest without updates: no drops, no contents left
    "con data merge block 2 200 2 {Items:[{Slot:0b,id:\"minecraft:gold_ingot\",count:9}]}",
    block(blocks={"2 200 2":"minecraft:barrel[facing=up,open=false]"},updates=False,reason=1,hit=[2,199,2,1]),
    "data barrel block 2 200 2",
    block(blocks={"3 200 2":"minecraft:air"},updates=False,reason=1,breaking=True,hit=[3,199,2,1]),
    "data gone block 3 200 2",
    block(blocks={"2 200 2":"minecraft:air"},updates=True,reason=1,breaking=True,hit=[3,199,2,1]), "wait 1",
    "probe drops entities world 3 200 2 12", "probe end " + PLACE, "chat place", "axiom a received place",
    # far and unloaded
    block(blocks={"4000 200 4000":"minecraft:stone","1 500 1":"minecraft:stone","1 -65 1":"minecraft:stone"},updates=False,hit=[6,199,2,1]),
    block(blocks={"4000 200 4000":"minecraft:stone","1 500 1":"minecraft:stone"},hit=[6,199,2,1]), "chat far",
]

# The editor: boxes, block entities, copying, blocks villagers know, chunks that are not loaded.
PASTE = "area world 8 199 -6 13 206 -1"
PASTING = [
    paste(boxes=[[8, 200, -6, 13, 200, -1, "minecraft:stone"],
        [9, 201, -5, 12, 203, -2, "minecraft:glowstone"],
        [10, 204, -4, 10, 204, -4,
        "minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"]]),
    "wait 3", "probe small " + PASTE, "axiom a received small",
    paste(boxes=[[9, 201, -5, 12, 203, -2, "minecraft:air"],
        [9, 202, -5, 9, 202, -5, "minecraft:water[level=0]"]]),
    "wait 3",
    "probe cleared " + PASTE,
    paste(boxes=[[11, 202, -3, 11, 202, -3, "minecraft:chest[facing=north,type=single,waterlogged=false]"],
        [12, 202, -3, 12, 202, -3, "minecraft:oak_sign[rotation=3,waterlogged=false]"],
        [12, 203, -3, 12, 203, -3, "minecraft:furnace[facing=north,lit=false]"]],
        entities={"11 202 -3": {"Items": [{"Slot": ["byte", 4], "id": "minecraft:diamond", "count": 3}],
        "CustomName": "Trunk"}, "12 202 -3": {"front_text": {"messages": ["one", "two", "", ""],
        "color": "red"}}}),
    "wait 2", "data chest block 11 202 -3", "data sign block 12 202 -3", "data furnace block 12 203 -3",
    # the same chest state again without data: contents stay; other block: contents gone without drops
    paste(boxes=[[11, 202, -3, 11, 202, -3, "minecraft:chest[facing=south,type=single,waterlogged=false]"]]),
        "wait 1",
    "data kept block 11 202 -3",
    paste(boxes=[[11, 202, -3, 11, 202, -3,
        "minecraft:trapped_chest[facing=south,type=single,waterlogged=false]"]]),
    "wait 1", "data other block 11 202 -3", "probe drops entities world 11 202 -3 6",
    # copy and paste as the editor does it: request, then paste
    P("a", "request_chunk_data", id=7,
        sections=[[0, 12, -1], [0, 13, -1], [0, -4, -1], [1, 12, 0], [0, 30, 0]],
        entities=[[12, 202, -3], [11, 202, -3], [0, 0, 0]]),
    "wait 2", "axiom a received copy",
        P("a", "request_chunk_data", id=8, with_entities=False, sections=[[0, 12, -1]]),
    "wait 2", "axiom a received copy2",
    # poi: bed and lectern
    paste(boxes=[[8, 205, -6, 8, 205, -6, "minecraft:lectern[facing=north,has_book=false,powered=false]"],
        [9, 205, -6, 9, 205, -6, "minecraft:beehive[facing=north,honey_level=2]"],
        [10, 205, -6, 10, 205, -6, "minecraft:bell[attachment=floor,facing=north,powered=false]"]]),
    "wait 1", "probe poi " + PASTE,
    # unloaded far chunk is loaded
    paste(boxes=[[320, 100, 320, 325, 103, 325, "minecraft:diamond_block"]]), "wait 6",
        "axiom a received far0",
    P("a", "request_chunk_data", id=9, sections=[[20, 6, 20]]), "wait 4", "axiom a received far",
    paste(boxes=[[8, 100, -6, 9, 100, -5, "minecraft:stone"], [8, 400, -6, 9, 400, -5, "minecraft:stone"],
        [8, -80, -6, 9, -80, -5, "minecraft:stone"]]),
    "wait 1", "chat edges", "probe low area world 8 99 -6 9 101 -5",
    # a section full of chests and away again: each must cost its own block, not the chunk's
    paste(boxes=[[0, 112, 0, 15, 127, 15, "minecraft:chest[facing=north,type=single,waterlogged=false]"]]),
    "wait 4", "probe chests area world 0 112 0 7 127 7", "data full block 7 120 7",
    paste(boxes=[[0, 112, 0, 15, 127, 15, "minecraft:air"]]),
    "wait 4", "probe nochests area world 0 112 0 7 127 7", "probe spilled entities world 8 112 8 20",
]

# Undo and redo are pastes of what was there; doors, beds and pistons; a player without the permission.
UNDO = "area world 8 199 8 13 206 13"
UNDOING = [
    "fill 8 199 8 13 206 13 air", "fill 8 199 8 13 199 13 stone", "con setblock 9 200 9 chest[facing=west]",
    "con data merge block 9 200 9 {Items:[{Slot:2b,id:\"minecraft:diamond\",count:5}]}",
    "con setblock 11 200 11 oak_fence", "con setblock 12 200 11 oak_fence",
    "con setblock 10 200 12 redstone_lamp[lit=true]", "probe u0 " + UNDO,
    # edit, undo (the old blocks and the old data), redo, undo
    paste(boxes=[[8, 199, 8, 13, 203, 13, "minecraft:gold_block"]]), "wait 2", "probe u1 " + UNDO,
    "probe udrops entities world 11 200 11 6",
    paste(boxes=[[8, 199, 8, 13, 199, 13, "minecraft:stone"], [8, 200, 8, 13, 203, 13, "minecraft:air"],
        [9, 200, 9, 9, 200, 9, "minecraft:chest[facing=west,type=single,waterlogged=false]"],
        [11, 200, 11, 11, 200, 11,
        "minecraft:oak_fence[east=true,north=false,south=false,waterlogged=false,west=false]"],
        [12, 200, 11, 12, 200, 11,
        "minecraft:oak_fence[east=false,north=false,south=false,waterlogged=false,west=true]"],
        [10, 200, 12, 10, 200, 12, "minecraft:redstone_lamp[lit=true]"],
        [13, 200, 13, 13, 200, 13, "minecraft:cactus[age=0]"]],
        entities={"9 200 9": {"Items": [{"Slot": ["byte", 2], "id": "minecraft:diamond", "count": 5}]}}),
    "wait 2", "probe u2 " + UNDO, "data uchest block 9 200 9",
    paste(boxes=[[8, 199, 8, 13, 203, 13, "minecraft:gold_block"]]),
    "wait 2", "probe u3 " + UNDO, "data ugone block 9 200 9", "probe udrops2 entities world 11 200 11 6",
    # two big ones at once, last one wins
    paste(boxes=[[8, 199, 8, 13, 203, 13, "minecraft:dirt"]]),
    paste(boxes=[[8, 199, 8, 13, 203, 13, "minecraft:glass"]]), "wait 2",
    "probe u4 " + UNDO,
    # doors, beds, pistons and redstone placed by builder mode
    "fill 8 199 8 13 206 13 air", "fill 8 199 8 13 199 13 stone",
    "con item replace entity pt00000 weapon.mainhand with oak_door",
    block(blocks={"9 200 9": "minecraft:oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]"},
        hit=[9, 199, 9, 1]),
    "con item replace entity pt00000 weapon.mainhand with red_bed",
    block(blocks={"11 200 9": "minecraft:red_bed[facing=east,part=foot,occupied=false]"},
        hit=[11, 199, 9, 1]),
    "con item replace entity pt00000 weapon.mainhand with piston",
    block(blocks={"9 200 12": "minecraft:redstone_block",
        "10 200 12": "minecraft:sticky_piston[facing=up,extended=false]"}, hit=[9, 199, 12, 1]),
    "con item replace entity pt00000 weapon.mainhand with water_bucket",
    block(blocks={"13 203 13": "minecraft:water[level=0]"}, hit=[13, 202, 13, 1]), "wait 3",
        "probe v1 " + UNDO,
    "probe vdrops entities world 11 200 11 6", "fill 8 199 8 13 206 13 air",
    # a player without the permission
    "b !axiom log", "wait 1", "axiom b received b0",
    P("b", "set_block", blocks={"9 200 9": "minecraft:stone"}, hit=[9, 199, 9, 1]),
    paste(who="b", boxes=[[8, 200, 8, 9, 201, 9, "minecraft:stone"]]),
    P("b", "spawn_entity", entities=[{"uuid": U(20), "at": [9.5, 201, 9.5], "nbt": {"id": "minecraft:pig"}}]),
    P("b", "set_world_time", time=1000), P("b", "set_gamemode", mode="spectator"),
    P("b", "teleport", at=[3.5, 205, 0.5]),
    P("b", "set_fly_speed", speed=0.3), P("b", "request_chunk_data", id=70, sections=[[0, 12, 0]]),
    P("b", "request_entity_data", id=71, entities=[U(20)]), "wait 2", "probe p1 " + UNDO,
        "probe p2 player pt00001",
    "axiom b received b1", "chat perm",
]

# Biomes, updating and ticking blocks, annotations, blueprints, pressure plates.
EDITING = [
    P("a", "set_biomes", boxes=[[0, 200, -8, 7, 203, -5, "minecraft:desert"],
        [2, 201, -7, 2, 201, -7, "minecraft:plains"]]),
    "wait 2", "probe biomes area world 0 199 -8 8 204 -4",
    # tick blocks
    "fill -4 200 8 4 204 12 air", "fill -4 199 8 4 199 12 smooth_stone",
    P("a", "set_buffer", boxes=[[-3, 200, 9, -3, 200, 9, "minecraft:oak_fence"],
        [-2, 200, 9, -2, 200, 9, "minecraft:oak_fence"], [0, 203, 10, 0, 203, 10, "minecraft:torch"],
        [2, 202, 10, 2, 202, 10, "minecraft:water[level=0]"], [3, 203, 9, 3, 203, 9, "minecraft:sand"]]),
    # unlit: after the pastes Paper's light may stop at a chunk's border here
    "wait 4", "probe before area world -4 200 8 4 204 12 unlit",
        P("a", "tick_blocks", box=[-4, 200, 8, 4, 204, 12]),
    "wait 3",
    "probe ticked area world -4 200 8 4 204 12", P("a", "tick_blocks", positions=[[-3, 200, 9], [3, 203, 9]]),
        "wait 1",
    # annotations: a text one
    annotations({"create": U(40), "data": text("Hallo", [1, 201, 1])},
        {"create": U(41), "data": text("Zwei", [2, 201, 1])}), "wait 1",
    "axiom a received ann1", "chat ann1",
    annotations({"move": U(40), "to": [3, 202, 1]}, {"rotate": U(41), "to": [0, 1, 0, 0]}, {"delete": U(42)}),
        "wait 1",
    "axiom a received ann2", P("a", "teleport", world="minecraft:the_nether", at=[2.5, 100, 2.5]), "wait 4",
    "axiom a received ann3", P("a", "teleport", at=[0.5, 200, 0.5]), "wait 3", "axiom a received ann4",
    "data annpdc storage x:y", annotations({"clear": True}), "wait 1", "axiom a received ann5",
    # blueprint
    P("a", "upload_blueprint", path="/haus.bp", name="Haus",
        boxes=[[0, 0, 0, 3, 3, 3, "minecraft:oak_planks"],
        [1, 1, 1, 1, 1, 1, "minecraft:chest[facing=north,type=single,waterlogged=false]"]],
        entities={"1 1 1": {"Items": [{"Slot": ["byte", 0], "id": "minecraft:apple", "count": 2}]}}),
    "wait 2", "axiom a received manifest", "files blueprints plugins/AxiomPaper/blueprints",
    P("a", "request_blueprint", path="/haus"), "wait 1", "axiom a received blueprint",
    P("a", "set_no_physical_trigger", on=True), "con setblock 0 200 1 stone_pressure_plate",
        "a !move 0.5 200 1.5",
    "wait 1", "probe plate blocks world 0 200 1 0 200 1", P("a", "set_no_physical_trigger", on=False),
    "a !move 0.5 200 0.5", "a !move 0.5 200 1.5", "wait 1", "probe plate2 blocks world 0 200 1 0 200 1",
    "con setblock 0 200 1 air", "a /axiompaperdebug canUseAxiom", "a /axiompaperdebug getRestrictions",
    "a /axiompaperdebug canModifyWorld", "a /axiompaperdebug canBreakBlockAtCurrentPosition",
    "a /axiompaperdebug isPlotWorld", "a /axiompaperdebug hasPermission axiom.all",
        "a /axiompapermigrateconfig",
    "chat debug",
]

# Spawning, reading, moving, changing, seating, copying and deleting entities.
ENTITIES = [
    P("a", "spawn_entity", entities=[{"uuid": U(1), "at": [2.5, 200, 2.5], "rotation": [90, 10],
        "nbt": {"id": "minecraft:armor_stand", "CustomName": "Puppe", "Small": True, "ShowArms": True,
        "NoGravity": True}}, {"uuid": U(2), "at": [3.5, 201, 2.5], "rotation": [45, 0],
        "nbt": {"id": "minecraft:block_display", "block_state": {"Name": "minecraft:oak_stairs",
        "Properties": {"facing": "east"}}, "transformation": {"translation": [["float", 0.5], ["float", 0.0],
        ["float", 0.0]], "scale": [["float", 2.0], ["float", 1.0], ["float", 1.0]],
        "left_rotation": [["float", 0.0], ["float", 0.0], ["float", 0.0], ["float", 1.0]],
        "right_rotation": [["float", 0.0], ["float", 0.0], ["float", 0.0], ["float", 1.0]]}}},
        {"uuid": U(3), "at": [4.5, 201, 2.5], "nbt": {"id": "minecraft:text_display", "text": "Hallo"}},
        {"uuid": U(4), "at": [5.5, 201, 2.5], "nbt": {"id": "minecraft:marker",
    "data": {"name": "Punkt", "min": [1.0, 200.0, 1.0], "max": [3.0, 202.0, 3.0], "line_argb": -65536}}},
        {"uuid": U(5), "at": [1.5, 200, 2.5],
        "nbt": {"id": "minecraft:interaction", "width": ["float", 2.0]}}]),
    "wait 2", "probe spawned entities world 3 200 2 8", "data s1 entity " + U(1), "data s2 entity " + U(2),
    "data s3 entity " + U(3),
    "data s4 entity " + U(4), "data s5 entity " + U(5), "axiom a received spawn",
    P("a", "request_entity_data", id=3, entities=[U(1), U(2), U(3), U(4), U(9)]), "wait 1",
        "axiom a received data",
    P("a", "marker_nbt_request", entity=U(4)), "wait 1", "axiom a received marker",
    P("a", "manipulate_entity", entities=[{"uuid": U(1), "at": [0.0, 1.0, 0.0], "relative": ["x", "y", "z"],
        "rotation": [180, 0]}, {"uuid": U(2), "at": [3.5, 203, 2.5], "rotation": [0, 0]}]),
    "wait 1", "data m1 entity " + U(1), "data m2 entity " + U(2),
    P("a", "manipulate_entity", entities=[{"uuid": U(1),
        "nbt": {"CustomName": "Neu", "Pose": {"Head": [["float", 20.0], ["float", 0.0], ["float", 0.0]]}}},
        {"uuid": U(3), "nbt": {"text": "Welt", "background": 255}},
        {"uuid": U(2), "nbt": {"transformation": {"translation": [["float", 1.0], ["float", 2.0],
        ["float", 0.0]],
    "axiom:modify": True, "scale": [["float", 1.0], ["float", 1.0], ["float", 1.0]],
        "left_rotation": [["float", 0.0], ["float", 0.0], ["float", 0.0], ["float", 1.0]],
        "right_rotation": [["float", 0.0], ["float", 0.0], ["float", 0.0], ["float", 1.0]]}}}]),
    "wait 1", "data n1 entity " + U(1), "data n2 entity " + U(2), "data n3 entity " + U(3),
    P("a", "manipulate_entity", entities=[{"uuid": U(4), "at": [1.0, 0.0, 0.0], "relative": ["x", "y", "z"],
        "nbt": {"data": {"name": "Zwei"}}}]),
    "wait 1", "data n4 entity " + U(4), "axiom a received moved",
    P("a", "manipulate_entity", entities=[{"uuid": U(2), "riders": "add", "who": [U(3)]}]), "wait 1",
    "data r1 entity " + U(2),
    P("a", "manipulate_entity", entities=[{"uuid": U(2), "at": [3.5, 204, 3.5]}]), "wait 1",
        "data r2 entity " + U(2),
    P("a", "manipulate_entity", entities=[{"uuid": U(2), "riders": "remove", "who": [U(3)]}]), "wait 1",
    "data r3 entity " + U(2),
    "data r4 entity " + U(3),
    P("a", "manipulate_entity", entities=[{"uuid": U(2), "riders": "add", "who": [U(3)]},
        {"uuid": U(2), "riders": "remove_all"}]),
    "wait 1", "data r5 entity " + U(2),
    # copies
    P("a", "spawn_entity", entities=[{"uuid": U(6), "at": [6.5, 201, 2.5], "rotation": [10, 0],
        "copy": U(1)}]),
    "wait 1",
    "data c1 entity " + U(6),
    # a UUID that is taken, an entity with a rider, an item
    P("a", "spawn_entity", entities=[{"uuid": U(6), "at": [6.5, 205, 2.5], "nbt": {"id": "minecraft:pig"}},
        {"uuid": U(7), "at": [6.5, 205, 1.5], "nbt": {"id": "minecraft:item_display",
        "item": {"id": "minecraft:diamond", "count": 1},
        "Passengers": [{"id": "minecraft:text_display", "text": "oben"}]}},
        {"uuid": U(8), "at": [2.5, 205, 1.5], "nbt": {"id": "minecraft:item",
        "Item": {"id": "minecraft:diamond", "count": 64}}}]),
    "wait 1", "data c2 entity " + U(7) + " Passengers[0].text", "data c3 entity " + U(8),
    "probe all entities world 3 200 2 8",
    # an item frame on a wall and one on the floor, a painting: another block, another direction
    "con setblock 1 201 4 stone", "con setblock 0 201 4 stone", "con setblock 0 202 4 stone",
    "con setblock 2 202 5 stone",
    # the first frame ends up under these; without them it drops at its next check, whenever that is
    "con setblock 1 202 3 stone", "con setblock 1 202 5 stone",
    P("a", "spawn_entity", entities=[
        {"uuid": U(10), "at": [1.5, 201.5, 3.97], "rotation": [180, 0], "nbt": {
            "id": "minecraft:item_frame", "Facing": ["byte", 2],
        "Item": {"id": "minecraft:stick", "count": 1}}},
        {"uuid": U(11), "at": [6.5, 200.03, 3.5], "rotation": [0, -90], "nbt": {
            "id": "minecraft:item_frame", "Facing": ["byte", 1],
        "Item": {"id": "minecraft:arrow", "count": 1}}},
        {"uuid": U(12), "at": [0.5, 201.5, 3.97], "rotation": [180, 0], "nbt": {
            "id": "minecraft:painting", "facing": ["byte", 2], "variant": "minecraft:kebab"}}]),
    "wait 1", "data f1 entity " + U(10), "data f2 entity " + U(11), "data f3 entity " + U(12),
    P("a", "manipulate_entity", entities=[
        {"uuid": U(10), "at": [1.5, 201.5, 5.03], "rotation": [0, 0]},
        {"uuid": U(11), "at": [5.5, 200.03, 3.5], "rotation": [90, -90]},
        {"uuid": U(12), "at": [0.0, 1.0, 0.0], "relative": ["x", "y", "z", "yaw", "pitch"]}]),
    "wait 1", "data f4 entity " + U(10), "data f5 entity " + U(11), "data f6 entity " + U(12),
    "wait 6", "probe frames entities world 3 200 2 8",
    # delete
    P("a", "delete_entity", entities=[U(n) for n in range(1, 13)]), "wait 1",
        "probe left entities world 3 200 2 8",
    "axiom a received gone", "chat entities",
]

# Time, weather, game mode, flying speed, teleports.
WORLD = [
    "run t0 time query daytime", P("a", "set_world_time", time=6000), "run t1 time query daytime",
    "probe w1 player pt00000", P("a", "set_world_time", time=13000, freeze=True), "wait 1",
        "run t2 time query daytime",
    "run g1 gamerule advance_time", P("a", "set_world_time", freeze=False), "run g2 gamerule advance_time",
    P("a", "set_world_time", world="minecraft:the_nether", time=1), "run t3 gamerule advance_time",
    P("a", "set_world_property", property="axiom:pause_weather", value=True, update=4),
    "run g3 gamerule advance_weather", "axiom a received weather1", "con gamerule advance_weather true",
        "wait 1",
    "axiom a received weather2",
        "wait 1", "view _world",
    P("a", "set_world_property", property="axiom:weather_type", value=1, update=5),
    "wait 1", "run r1 weather query", "view rain",
    P("a", "set_world_property", property="axiom:weather_type", value=2, update=6), "wait 1", "view thunder",
    P("a", "set_world_property", property="axiom:weather_type", value=0, update=7), "wait 1", "view clear",
    P("a", "set_world_property", property="axiom:time", value=100, update=8),
    P("a", "set_world_property", property="axiom:nothing", value=100, update=9), "wait 1",
        "axiom a received props",
    P("a", "set_gamemode", mode="spectator"), "probe gm1 player pt00000",
        P("a", "set_gamemode", mode="survival"),
    "probe gm2 player pt00000", P("a", "set_gamemode", mode="adventure"), "probe gm3 player pt00000",
    P("a", "set_gamemode", mode="creative"), "probe gm4 player pt00000", P("a", "set_fly_speed", speed=0.2),
    "data fs entity pt00000 abilities", "run fs1 execute as pt00000 run entity @s abilities.flySpeed",
        "a !fly",
    P("a", "teleport", at=[2.5, 210, 2.5], rotation=[45, 30]), "wait 1", "probe tp xz pt00000",
    "data tp1 entity pt00000 Pos", "data tp2 entity pt00000 Rotation",
    P("a", "teleport", world="minecraft:the_nether", at=[2.5, 100, 2.5]), "wait 5", "probe tpn world pt00000",
    "axiom a received nether", P("a", "teleport", at=[0.5, 200, 0.5]), "wait 4", "probe tpb world pt00000",
    "axiom a received back", P("a", "teleport", world="minecraft:nowhere", at=[0.5, 200, 0.5]), "chat world",
]

# What the config forbids.
LIMITED = [
    # its message comes anywhere among those of the first teleport
    "con advancement grant pt00000 only story/enter_the_nether",
    "fill 8 199 8 13 206 13 air",
    P("a", "set_block", blocks={"9 200 9": "minecraft:tnt", "10 200 9": "minecraft:stone"},
        hit=[9, 199, 9, 1]),
    "wait 1",
    paste(boxes=[[8, 201, 8, 9, 202, 9, "minecraft:tnt"], [10, 201, 8, 11, 202, 9, "minecraft:stone"]]),
        "wait 2",
    "probe l1 " + UNDO,
    P("a", "spawn_entity", entities=[{"uuid": U(30), "at": [9.5, 204, 9.5],
        "nbt": {"id": "minecraft:interaction"}},
        {"uuid": U(31), "at": [10.5, 204, 9.5], "nbt": {"id": "minecraft:armor_stand", "NoGravity": True,
        "Passengers": [{"id": "minecraft:interaction"}]}}]), "wait 1", "probe l2 entities world 10 204 9 6",
    P("a", "request_entity_data", id=71, entities=[U(30), U(31)]), "wait 1", "axiom a received l3",
    paste(boxes=[[8, 205, 8, 9, 205, 9, "minecraft:stone"], [24, 205, 8, 24, 205, 8, "minecraft:stone"],
        [40, 205, 8, 40, 205, 8, "minecraft:stone"], [56, 205, 8, 56, 205, 8, "minecraft:stone"]]), "wait 1",
    "probe l4 area world 8 205 8 56 205 8", "axiom a received l5",
    P("a", "annotation_update", actions=[{"clear": True}]), P("a", "request_blueprint", path="/haus"),
    P("a", "request_chunk_data", id=9, sections=[[100, 6, 100]]), "wait 2", "axiom a received l6",
    P("a", "delete_entity", entities=[U(30), U(31)]), "wait 1", "probe l7 entities world 10 204 9 6",
    P("a", "teleport", world="minecraft:the_nether", at=[2.5, 100, 2.5]), "wait 3", "probe l8 world pt00000",
    paste(boxes=[[1, 100, 1, 1, 100, 1, "minecraft:stone"]], world="minecraft:the_nether"), "wait 1",
    "probe l9 area world_nether 1 100 1 1 100 1",
    # the player arrives before or after the command's message
    "chat limits", "con execute in minecraft:the_nether run tp pt00000 2.5 100 2.5", "wait 4", "chat _tp",
    paste(boxes=[[1, 100, 1, 1, 100, 1, "minecraft:stone"]], world="minecraft:the_nether"),
    P("a", "set_block", blocks={"2 100 1": "minecraft:stone"}, hit=[2, 99, 1, 1]), "wait 1",
    "probe l10 area world_nether 1 100 1 2 100 1",
    "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", "wait 3", "chat back"
]

FILE = "plugins/AxiomPaper/config.yml"
SCENARIOS = [
    {"name": "Axiom blocks", "plugins": ["Axiom Paper Plugin"], "files": {FILE: CONFIG},
     "steps": START + PLACING + PASTING + UNDOING + EDITING},
    {"name": "Axiom entities and world", "plugins": ["Axiom Paper Plugin"], "files": {FILE: CONFIG},
     "steps": START + ["con kill @e[type=!player]"] + ENTITIES + WORLD},
    {"name": "Axiom limits", "plugins": ["Axiom Paper Plugin"], "files": {FILE: LIMITS},
        "steps": START + LIMITED},
]
