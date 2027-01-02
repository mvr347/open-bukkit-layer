# SPDX-License-Identifier: Apache-2.0
"""Scenarios of the behaviour comparison (scripts/behave_test.py).

Every scenario starts from the same state (`bh reset`: the platform at y 199 around 0/0, bot a =
pt00000 at 0.5 200 0.5, op, creative; bot b = pt00001 at 3.5 200 0.5; a chest at 2 200 2, a sign
at -2 200 2, still mobs: pig, zombie, villager, armor stand, minecart, an item), records every
event while its steps run and then the state of the test area and the chat the bots got.

Steps (besides those of scenario_test.py: con, a, b, wait, chat):
  quick <bot> <text>  a bot step that waits only a few ticks
  bh <command ...>    an ssbehave command (call <target> <method> <args>, policy <event> <action>)
  @state:<x>,<y>,<z>  a new copy of the block state there, @live:<x>,<y>,<z> the one that writes through,
                      @last the one of these before
  @tile:<x>,<y>,<z>   as an argument: the inventory of the container block there
  {eid:<name>}        in a bot step: the entity id of a test entity (pig, zombie, villager, stand,
                      cart, item), of the entity with a tag (@tag:<tag>) or of a bot on that server
A scenario's "events" name the only events compared; "distinct" compares equal ones once.
Policies: cancel, uncancel, set:<setter>:<pool index or x,y,z[,world]>, fuzz:<seed>:<calls> (random API calls inside
the next handler of that event), call:<target>:<method>[:<arg>...] (one call inside the next handler;
several joined by "+", "cancel" among them cancels the event), result:<material> (what a crafting grid makes),
use:<block>:<item> (what a PlayerInteractEvent lets the block and the item in the hand do: DEFAULT, ALLOW, DENY).

Besides the fixed scenarios, stories(seed, count) makes seeded connected ones (story-<seed>-<n>).
"""

import hashlib
import random
import re
import uuid


def give(material, slot=0):
    return f"bh call playerInventory setItem {slot} {material}"


def survival(who="playerA"):
    return f"bh call {who} setGameMode SURVIVAL"


def inside(event, *calls, at=None):
    """The calls run inside the next handler of the event (about the block at "x,y,z", or about the player of that name)."""
    return f"bh policy {event} " + (f"at:{at}:" if at else "") + "call:" + "+".join(c.replace(" ", ":") for c in calls)


def removal_last(calls):
    """The calls of a listener that removes something first, with that removal after the others."""
    return tuple(sorted(calls, key=lambda c: 2 if c == "cancel" else c == calls[0]))


# What a listener hands out before or after it removes what its event is about: the order of its calls.
ORDERS = (("", tuple), ("first-", removal_last))

STEER_EVENTS = ("PlayerMoveEvent", "VehicleMoveEvent", "PlayerTeleportEvent", "EntityDismountEvent", "VehicleExitEvent")
# The look the bot sends after each teleport. Rider and vehicle start with it: a boat turns who looks back.
LOOK = -156.04
STEERABLE = (("horse", f'horse 4.5 200 7.0 {{Rotation:[{LOOK}f,0f],Tags:[steered],NoAI:1b,Tame:1b,'
                       'equipment:{saddle:{id:"saddle"}}}'),
             ("boat", f"oak_boat 4.5 200 7.0 {{Rotation:[{LOOK}f,0f],Tags:[steered]}}"))
STEER_AT = ("bh call playerA getLocation", "bh call playerA isInsideVehicle", "bh call @tag:steered getLocation")


def steer(x, turn=0.0, pitch=0, who="a"):
    """The rider puts the vehicle there, turned this far from where it looked first."""
    return f"{who} !steer {x} 200 7.0 {LOOK + turn:.2f} {pitch}"


def steered(name, entity, *steps, events=STEER_EVENTS):
    """Player A rides the entity (tag "steered"); after the steps it gets off and the entity goes."""
    # Where a listener takes the rider off, the server drops the step (behave-known.txt); the events tell the place.
    at = STEER_AT[1:2] if name.endswith(("-set-to", "-teleport", "-get-off", "-remove")) else STEER_AT
    return {"name": f"steer-{name}", "events": events, "steps": [
        f"con tp pt00000 0.5 200 0.5 {LOOK} 0", f"con summon {entity}", "wait 0.5",
        "con ride pt00000 mount @e[tag=steered,limit=1]", "wait 1", *steps,
        "wait 0.5", *at, "bh policy clear", "con ride pt00000 dismount", "con kill @e[tag=steered]",
        "bh call playerA teleport 0.5,200,0.5", "wait 0.5"]}


# What a player who steers a mount or a boat tells the listeners of PlayerMoveEvent, and what they do to the step.
STEERED = [
    *(steered(f"{kind}-{name}", entity, *steps) for kind, entity in STEERABLE for name, steps in (
        # Below the thresholds only the way since the last event counts.
        ("moves", (steer(5.0), steer(5.03), steer(5.06), steer(5.06, 5),
                   steer(5.06, 20, 10), steer(5.5, 20, 10))),
        ("reads", (inside("PlayerMoveEvent", "playerA getLocation", "@tag=steered getLocation", "playerA isInsideVehicle"),
                   steer(5.0, 30))),
        ("cancel", ("bh policy PlayerMoveEvent cancel", steer(5.0, 30), "wait 0.5", *STEER_AT,
                    steer(5.5, 60), "wait 0.5", "bh policy clear", steer(6.0, 60))),
        ("set-to", (steer(5.0), inside("PlayerMoveEvent", "event setTo 1.5,200,4.5"), steer(5.5))),
        ("teleport", (steer(5.0), inside("PlayerMoveEvent", "playerA teleport 1.5,200,4.5"),
                      steer(5.5))),
        ("get-off", (steer(5.0), inside("PlayerMoveEvent", "playerA leaveVehicle"), steer(5.5))),
        ("move-vehicle", (steer(5.0), inside("PlayerMoveEvent", "@tag=steered teleport 1.5,200,4.5"),
                          steer(5.5))),
        # As region plugins send a rider back.
        ("send-back", (steer(5.0), inside(
            "PlayerMoveEvent", "event setTo 4.5,200,7.0", "@tag=steered eject", "@tag=steered teleport 4.5,200,7.0",
            "playerA teleport 4.5,201,7.0"), steer(5.5))))),
    # A listener removes what carries items: they drop once.
    *(steered(f"{kind}-remove{also}", entity, steer(5.0),
              inside("PlayerMoveEvent", "@tag=steered remove", *calls), steer(5.5), "wait 0.5",
              f"bh call lying steer-{kind}-remove{also}")
      for kind, entity in (
          ("donkey", f'donkey 4.5 200 7.0 {{Rotation:[{LOOK}f,0f],Tags:[steered],NoAI:1b,Tame:1b,ChestedHorse:1b,'
                     'equipment:{saddle:{id:"saddle"}},Items:[{Slot:0b,id:"minecraft:diamond",count:3}]}'),
          ("chest-boat", f'oak_chest_boat 4.5 200 7.0 {{Rotation:[{LOOK}f,0f],Tags:[steered],'
                         'Items:[{Slot:0b,id:"minecraft:diamond",count:3}]}'))
      for also, calls in (("", ()), ("-cancel", ("cancel",)), ("-set-to", ("event setTo 1.5,200,4.5",)))),
    # Who only rides along tells nothing.
    steered("passenger", STEERABLE[1][1], "con ride pt00001 mount @e[tag=steered,limit=1]", "wait 0.5",
            steer(5.0), steer(5.5, who="b"), steer(5.5)),
]

OPEN_MENU = "playerA openInventory @inventory"
# Within a survival player's reach of the villager.
NEAR_NPC = ["con tp pt00000 4.5 200 -3.5", "wait 1"]

# What a plugin asks of a container that still has its loot table.
LOOT_ACCESS = ("getItem 0", "getItem 3", "getContents", "getStorageContents", "isEmpty", "firstEmpty", "first DIRT", "contains BREAD", "all BREAD",
               "addItem DIRTx2", "removeItem BREAD", "remove BREAD", "setItem 0 DIRTx2", "clear 0", "clear", "getViewers",
               "getMaxStackSize", "iterator")
# Without the number of lying items, which merge at random.
QUIET_ITEM_KILL = ["con gamerule send_command_feedback false", "con kill @e[type=item]", "con gamerule send_command_feedback true"]
# Nobody picks up what a scenario drops: which bot gets it is chance, and it brings an advancement and recipes with it.
NO_ONE_PICKS = [f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB")]
PICKS_AGAIN = [f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB")]
LOOT_BROKEN = ("BlockBreakEvent", "BlockDropItemEvent", "ItemSpawnEvent")
# What a listener put into a broken container drops with its loot.
LOOT_DROPPED = ["wait 0.1", 'con execute if entity @e[type=item,nbt={Item:{id:"minecraft:dirt",count:3}}] run say dropped',
                'con execute if entity @e[type=item,nbt={Item:{id:"minecraft:golden_horse_armor"}}] run say loot', *QUIET_ITEM_KILL]
# Every kind of container is measured with these, a chest and a chest minecart with all of them.
LOOT_ACCESS_SHORT = ("getItem 0", "getItem 3", "getContents", "isEmpty", "first DIRT", "setItem 0 DIRTx2", "clear")

# Filled slots of every part of the inventory: hotbar, storage, armour, off hand.
FILLED = [give("STONEx5"), give("DIRTx3", 8), give("OAK_LOGx2", 9), give("SNOWBALLx4", 35), give("IRON_BOOTS", 36),
          give("SHIELD", 40), "wait 0.5"]
WORN = [give("IRON_LEGGINGS", 37), give("IRON_CHESTPLATE", 38), give("DIAMOND_HELMET", 39)]
BED = ["con setblock 3 200 3 red_bed[part=head,facing=south]", "con setblock 3 200 2 red_bed[part=foot,facing=south]",
       "bh call playerA setRespawnLocation 3,200,3"]
# A platform in the Nether with a charged respawn anchor, the player on it and its respawn point there.
NETHER = "con execute in minecraft:the_nether run"
ANCHOR = ["con advancement grant pt00000 only minecraft:story/enter_the_nether", "bh call playerA setFlying true",
          f"{NETHER} tp pt00000 0.5 200 0.5", "wait 2", f"{NETHER} fill -3 199 -3 3 199 3 stone", f"{NETHER} fill -3 200 -3 3 203 3 air",
          f"{NETHER} setblock 2 200 2 respawn_anchor[charges=2]", survival(), f"{NETHER} tp pt00000 0.5 200 0.5", "wait 1",
          "bh call playerA setRespawnLocation 2,200,2,world_nether"]
ANCHOR_AFTER = ["bh call playerA getWorld", f"{NETHER} tp pt00000 0.5 200 0.5", "wait 2"] + [
    f"{NETHER} execute if block 2 200 2 respawn_anchor[charges={n}] run say charges {n}" for n in (1, 2)] + [
    "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", "wait 1",
    "con advancement revoke pt00000 only minecraft:story/enter_the_nether"]
# A brewing stand or furnace at 1 200 1 (the targets dug and dugItems): a brew and an item about to finish, one that
# starts, and what the block holds afterwards.
BREW_EVENTS = ("BrewEvent", "BrewingStartEvent", "BrewingStandFuelEvent")
WATER = '{id:"minecraft:potion",count:1,components:{"minecraft:potion_contents":{potion:"minecraft:water"}},Slot:%db}'
BREWER = ["con setblock 1 200 1 brewing_stand", "wait 0.2",
          "con data merge block 1 200 1 {Fuel:%d,BrewTime:%d,Items:[" + WATER % 0 + "," + WATER % 2
          + ',{id:"minecraft:nether_wart",count:3,Slot:3b},{id:"minecraft:blaze_powder",count:2,Slot:4b}]}']
FURNACE_EVENTS = ("FurnaceBurnEvent", "FurnaceStartSmeltEvent", "FurnaceSmeltEvent")
SMELTER = ["con setblock 1 200 1 furnace", "wait 0.2",
           "con data merge block 1 200 1 {cooking_time_spent:%d,cooking_total_time:200,lit_time_remaining:%d,lit_total_time:"
           '1600,Items:[{id:"minecraft:raw_iron",count:3,Slot:0b},{id:"minecraft:coal",count:2,Slot:1b}]}']
IN_BLOCK = ("dug getType", "dug getBlockData", "dug getState", "dugItems getItem 0", "dugItems getItem 1")


# What a crafter holds: slot, item and count.
LOGS = ((0, "oak_log", 2),)
LIGHTER = ((0, "iron_ingot", 1), (1, "flint", 1))
HONEY = tuple((slot, "honey_bottle", 2) for slot in (0, 1, 3, 4))


IN_FRONT = ("setblock 1 200 0 barrel",)
DROPPER_DOWN = 'setblock 1 200 1 dropper[facing=down]{Items:[{Slot:0b,id:"minecraft:stone",count:2}]}'
COMPOSTED = "setblock 1 200 1 composter[level=8]"
DROPS_ONE = ("con setblock 1 201 1 redstone_block",)


# A lectern at 1 200 1 with a book of three pages, and what is where afterwards.
LECTERN_EVENTS = ("PlayerTakeLecternBookEvent", "PlayerInsertLecternBookEvent", "PlayerLecternPageChangeEvent")
PAGES = '"minecraft:writable_book",components:{"minecraft:writable_book_content":{pages:["a","b","c"]}}'
LECTERN = [survival(), "con setblock 1 200 1 lectern[has_book=true]{Book:{id:" + PAGES + ",count:1},Page:1}", "wait 0.3"]
LECTERN_AFTER = ["wait 0.5", "bh call dug getBlockData", "bh call dugItems getItem 0", "con data get block 1 200 1 Page",
                 *(f"bh call playerInventory getItem {i}" for i in (0, 1)), "a !close",
                 "con data remove block 1 200 1 Book", "con setblock 1 200 1 air", "con kill @e[type=item]"]
# A chest at 1 200 1 with stones, a blast that breaks it, and the events of what goes with its contents.
GOES_EVENTS = ("EntityExplodeEvent", "LeavesDecayEvent", "BlockPistonExtendEvent", "VehicleDestroyEvent", "HangingBreakEvent", "ItemSpawnEvent")
FULL_CHEST = 'con setblock 1 200 1 chest{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}'
BLAST = "con summon tnt 1.5 201 1.5 {fuse:1s,explosion_power:1.5f,NoGravity:1b}"
IRON_USED = '"minecraft:iron_ingot_from_smelting_raw_iron":10'
STONE_TRADE = ('{VillagerData:{profession:"minecraft:farmer",level:1},Offers:{Recipes:[{buy:{id:"minecraft:stone",count:1},'
               'sell:{id:"minecraft:emerald",count:2},maxUses:9,uses:0,xp:0,rewardExp:0b}]}}')
# What a block entity holds when a plugin sets another block in its place.
HOLDING = {**{k: f'{k}{{Items:[{{Slot:0b,id:"minecraft:stone",count:3}}]}}' for k in ("chest", "barrel", "hopper", "shulker_box")},
           "furnace": 'furnace{Items:[{Slot:2b,id:"minecraft:stone",count:3}]}',
           "double": 'chest[type=left]{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',
           "lectern": 'lectern[has_book=true]{Book:{id:"minecraft:writable_book",count:1}}',
           "jukebox": 'jukebox[has_record=true]{RecordItem:{id:"minecraft:music_disc_cat",count:1}}'}
SET_FULL = {"set": ("bh call @block:1,200,1 setType AIR",), "quiet": ("bh call @block:1,200,1 setType BARREL false",),
            "update": ("bh call @state:1,200,1 setType AIR", "bh call @last update true"),
            "natural": ("bh call @block:1,200,1 breakNaturally",),
            "event": (inside("BlockBreakEvent", "@block=1,200,1 setType AIR", at="1,200,1"), "a !dig 1 200 1"),
            "cancel": (inside("BlockBreakEvent", "@block=1,200,1 setType AIR", "cancel", at="1,200,1"), "a !dig 1 200 1"),
            "restore": ("bh call @state:1,200,1 getType", "bh call @block:1,200,1 setType AIR", "bh call @last update true")}
# Entities that keep a fire of their own: the kind and the data that holds it still in the air.
BURNING = (("tnt", "fuse:200"), ("falling_block", 'BlockState:{Name:"minecraft:sand"},Time:1'), ("experience_orb", "Value:1"),
           ("fireball", "acceleration_power:0d"), ("small_fireball", "acceleration_power:0d"), ("wither_skull", "acceleration_power:0d"),
           ("dragon_fireball", "acceleration_power:0d"), ("wind_charge", "acceleration_power:0d"), ("snowball", ""), ("egg", ""),
           ("ender_pearl", ""), ("splash_potion", ""), ("trident", ""), ("arrow", ""), ("firework_rocket", "LifeTime:200"),
           ("eye_of_ender", ""), ("llama_spit", ""), ("shulker_bullet", ""), ("evoker_fangs", "Warmup:100"),
           ("end_crystal", ""), ("area_effect_cloud", "Duration:200"))
FIRE_LEFT = ["bh call @tag:bfire getFireTicks", "con execute as @e[tag=bfire] run data get entity @s Fire"]

# A pulse for the dispenser at 1 200 1 and the end of it.
PULSE = ["con setblock 0 200 1 redstone_block", "wait 0.5"]
PULSE_AFTER = ["con setblock 0 200 1 air", "con setblock 1 200 1 air", "con kill @e[type=item]"]
RAIL, RAIL_AFTER = ("con setblock 1 200 2 rail[shape=north_south]",), ("con setblock 1 200 2 air",)
POOL, POOL_AFTER = ("con setblock 1 200 2 water",), ("con setblock 1 200 2 air", "con fill -4 200 -4 8 200 4 air replace water")


def hopper_of(*stacks):
    return "{Items:[" + ",".join(f'{{Slot:{i}b,id:"minecraft:{item}",count:{count}}}' for i, (item, count) in enumerate(stacks)) + "]}"


def emptied(slots):
    """What the container at 1 200 1 holds, then it is gone without its drops."""
    return [*(f"bh call dugItems getItem {i}" for i in range(slots)), "con data merge block 1 200 1 {Items:[]}",
            "con setblock 1 200 1 air"]


# A right click on the block at 1 200 1 as a client sends it: on the block, then (with a look) with the item, whose ray
# meets the same block. What a listener lets the block and the item do, and what is left of both (Clicks.java).
USE_EVENTS = ("PlayerInteractEvent", "BlockPlaceEvent", "BlockMultiPlaceEvent", "PlayerBucketEmptyEvent", "InventoryOpenEvent",
                "PlayerItemConsumeEvent", "PlayerArmSwingEvent", "PlayerAnimationEvent")
RESULTS = ("DEFAULT", "ALLOW", "DENY")
CLICKED = ("oak_door", "chest", "stone")
CLICKED_WITH = {"food": "BREADx3", "block": "DIRTx3", "bucket": "LAVA_BUCKET", "nothing": "AIR"}


def use(block, item, policy, look=" -46 35", hand="main"):
    slot, hand = (40, " off") if hand == "off" else (0, " main")
    return [f"bh click set {block} {CLICKED_WITH[item]} {slot} {policy}", f"quick a !use 1 200 1 1{hand}{look}",
            f"bh click look {slot}"]


def uses(block, item):
    policies = [f"use:{b}:{i}" for b in RESULTS for i in RESULTS]
    some = ["use:DENY:DEFAULT", "use:ALLOW:DENY", "cancel"]
    return {"name": f"click-{block}-{item}", "events": USE_EVENTS, "steps": [
        survival(), "con effect give pt00000 fire_resistance infinite 0 true", "bh call playerA setFoodLevel 10", *sum((use(block, item, p) for p in [*policies, "cancel"]), []),
        *sum((use(block, item, p, look="") for p in some), []), *sum((use(block, item, p, hand="off") for p in some), []),
        "a !sneak", *sum((use(block, item, p) for p in some), []), "a !unsneak", "clients swing"]}


RESPAWN_EVENTS = ("PlayerDeathEvent", "PlayerRespawnEvent", "PlayerPostRespawnEvent", "PlayerChangedWorldEvent",
                  "PlayerTeleportEvent", "ArrowBodyCountChangeEvent", "PlayerPortalEvent", "PlayerQuitEvent")
DIE = ["bh call playerA setHealth 0", "wait 2", "bh call playerA getLocation"]
# A survival player with items and levels, too hungry to heal, and a listener that cancels its death (bh death ...).
MORTAL = [survival(), "bh call playerA setFoodLevel 10", give("STONEx5"), give("DIRTx3", 9), give("IRON_BOOTS", 36), give("BREADx2", 40),
          "bh call playerA setLevel 3", "bh call playerA giveExp 5"]
LIVES = ["wait 1", "bh death look", "bh death count", "bh death off", "con kill @e[type=item]", "con kill @e[type=experience_orb]"]
DEATH_EVENTS = ("PlayerDeathEvent", "PlayerRespawnEvent", "PlayerPostRespawnEvent", "PlayerLevelChangeEvent",
                "PlayerExpChangeEvent")
FIREPROOF = [survival(), "con effect give pt00000 fire_resistance 300"]
# The fire goes first: the player still stands in it.
AFTER_BOLT = ["con gamerule send_command_feedback false", "con fill -4 200 -4 4 202 4 air replace fire",
              "con gamerule send_command_feedback true", "bh call playerA setFireTicks 0", "con effect clear pt00000",
              "bh call playerA setHealth 20"]
# A place of its own above the test platform for what burns, grows or hurts: a stone floor from 12 229 -14 to 20 229 -6.
APART = ["con fill 12 229 -14 20 229 -6 smooth_stone", "con fill 12 230 -14 20 234 -6 air"]
# How much is left there to clear is random where something burnt, and what lies around of it.
APART_AFTER = ["con gamerule send_command_feedback false", "con fill 12 229 -14 20 234 -6 air", "con kill @e[type=item]", "con gamerule send_command_feedback true"]


def ticks(at, call="randomTick", times=5):
    """Many ticks of one block, so that what it does at random happens."""
    return [f"bh seq {';'.join([f'@block={at} {call}'] * 40)}"] * times


def grows(name, *built, at="16,230,-10", steps=(), event="BlockSpreadEvent", times=5):
    """Random ticks of a block that has only one place to spread to: the event is the same each time."""
    return {"name": f"source-{name}", "events": () if steps else (event,), "distinct": True, "steps": [
        *APART, *(f"con {b}" for b in built), f"bh trace {event}", *steps, *ticks(at, times=times), *APART_AFTER]}


def hurts(name, block, *before, mob="cow", y="230", still=",NoAI:1b", wait=2.5, events=("EntityDamageEvent", "EntityDamageByBlockEvent")):
    """A mob in or on a block that hurts it, until it was hurt."""
    return {"name": f"hurts-{name}", "events": events, "distinct": True, "steps": [
        *APART, *(f"con {b}" for b in before), *([f"con setblock 16 {block}"] if block else []),
        f'con summon {mob} 16.5 {y} -9.5 {{Tags:["bbolt"],Silent:1b{still},DeathLootTable:"minecraft:empty"}}', f"wait {wait}",
        *QUIET_BOLT_KILL, *APART_AFTER]}


# What a bolt hit, if it still lives, and its drops.
QUIET_BOLT_KILL = ["con gamerule send_command_feedback false", "con kill @e[tag=bbolt]", "con kill @e[type=item]",
                   "con gamerule send_command_feedback true"]


# The events of an explosion and of what it hurts.
BLASTS = ("EntityExplodeEvent", "BlockExplodeEvent", "EntityDamageEvent", "EntityDamageByEntityEvent", "EntityDamageByBlockEvent",
          "VehicleDamageEvent")
# On obsidian, so that nothing but the dirt and the chest goes, whatever the explosion's random says.
BLAST_PLACE = [*APART, "con fill 12 229 -14 20 229 -6 obsidian", "con setblock 18 230 -10 dirt",
               'con setblock 14 230 -10 chest{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',
               'con summon cow 16.5 230 -7.5 {Tags:["bbolt"],NoAI:1b,Silent:1b,Health:200f,attributes:[{id:"minecraft:max_health",base:200d}],'
               'DeathLootTable:"minecraft:empty"}', "wait 0.3"]
IN_BLAST = "summon {} 16.5 230.1 -9.5 {{Tags:[\"bboom\"]{}}}"


PUSHED = ("EntityKnockbackEvent", "EntityKnockbackByEntityEvent", "EntityKnockbackEvent(paper)", "EntityKnockbackByEntityEvent(paper)",
          "EntityPushedByEntityAttackEvent")
BROKEN = ("HangingBreakEvent", "HangingBreakByEntityEvent", "EntityBreakEvent", "EntityBreakByEntityEvent")
CUSHION = 'con summon cushion 16.5 230 -9.5 {Tags:["bbolt"]}'


def blast(name, *steps, before=(), wait=1, events=BLASTS):
    """An explosion beside a cow, some dirt and a chest, and what is left of them."""
    return {"name": f"blast-{name}", "events": events, "distinct": True, "steps": [
        *BLAST_PLACE, *before, *steps, f"wait {wait}", "bh policy clear", "con gamerule send_command_feedback false",
        "con fill 12 230 -14 20 234 -6 air replace fire", "con gamerule send_command_feedback true", *blocks("18,230,-10", "14,230,-10"),
        *(f'con execute if entity @e[type=item,nbt={{Item:{{id:"minecraft:{i}"}}}}] run say {i}' for i in ("dirt", "chest", "stone")),
        "con kill @e[tag=bboom]", *QUIET_BOLT_KILL, *APART_AFTER]}


def fertilized(name, block, *before, below="farmland", policy=(), read=("16,230,-10", "16,231,-10")):
    """A player's bone meal on a plant whose growth is the same each time."""
    return {"name": f"fertilized-{name}", "events": ("BlockGrowEvent", "BlockSpreadEvent"), "steps": [
        *APART, f"con setblock 16 229 -10 {below}", *(f"con {b}" for b in before), f"con setblock 16 230 -10 {block}",
        "bh call playerA setFlying true", "con tp pt00000 16.5 230 -12.5", "wait 0.5", give("BONE_MEALx5"),
        "bh trace BlockGrowEvent", "bh trace BlockSpreadEvent", *policy, "a !use 16 230 -10 1", "wait 0.5", "bh policy clear", *blocks(*read), "bh call playerInventory getItem 0",
        "con tp pt00000 0.5 200 0.5", *APART_AFTER, "wait 0.5"]}


def growth(name, *built, how="hear", by="apply", below="dirt", at="16 230 -10"):
    """What the events of a tree or of bone meal say, what a listener makes of them and what is there after (Growth.java)."""
    use = {
        "player": [survival(), "bh call playerA setAllowFlight true", "bh call playerA setFlying true", "con tp pt00000 16.5 230 -13.5", "wait 0.5",
                   give("BONE_MEALx64"), *([f"a !use {at} 1", "wait 0.15"] * 14), "bh call playerInventory clear", "con tp pt00000 0.5 200 0.5"],
        "dispenser": ['con setblock 15 230 -10 dispenser[facing=east]{Items:[{Slot:0b,id:"minecraft:bone_meal",count:64}]}',
                      *(["con setblock 14 230 -10 redstone_block", "wait 0.3", "con setblock 14 230 -10 air", "wait 0.2"] * 14),
                      # A refused one uses its bone meal up at each pulse.
                      *(["bh growth left 15 230 -10"] if how == "refuse" else []),
                      "con data merge block 15 230 -10 {Items:[]}", "con setblock 15 230 -10 air", "con setblock 14 230 -10 air"],
        "tick": ["con setblock 17 230 -9 light", "wait 0.5", f"bh growth tick {at}", "wait 0.2"],
    }.get(by, [f"bh growth {by}" if " " in by else f"bh growth {by} {at}", "wait 0.2"])
    return {"name": f"growth-{name}", "events": (), "steps": [
        *APART, f"con fill 14 229 -12 19 229 -7 {below}", *(f"con {b}" for b in built), f"bh growth hear {how}", *use, "wait 0.2",
        "bh growth told", "con gamerule send_command_feedback false", "con fill 9 224 -17 23 245 -3 air", "con kill @e[type=item]",
        "con gamerule send_command_feedback true", "wait 0.3"]}


BIRCH, WHEAT = "setblock 16 230 -10 birch_sapling[stage=1]", "setblock 16 230 -10 wheat[age=5]"
LOW = "fill 13 232 -13 20 232 -6 stone"  # no room for a tree

DAMAGED = ("EntityDamageEvent", "EntityDamageByEntityEvent", "VehicleDamageEvent")
# Without the totem's effects, whose order is random on Paper.
TOTEM_EVENTS = ("EntityDamageEvent", "EntityResurrectEvent", "PlayerDeathEvent", "PlayerStatisticIncrementEvent")
# Without the void's pushes, whose ticks differ by one, and without the change of the
# world, which comes after the event (decision 666).
MOVED_EVENTS = ("EntityDamageEvent", "EntityDamageByBlockEvent", "EntityResurrectEvent", "PlayerDeathEvent",
                "PlayerLevelChangeEvent", "PlayerRespawnEvent")
# Away from its drops after the death; a spectator keeps the chunks loaded and takes nothing.
AWAY = ["bh call playerB setGameMode SPECTATOR", "con setblock 0 230 0 glass",
        "bh policy PlayerRespawnEvent set:setRespawnLocation:0.5,231,0.5"]
# Mobs with items: what they are, wear and carry (tag "d").
CARRIERS = {
    "zombie": "zombie 5.5 200 5.5 {Tags:[d],NoAI:1b,equipment:{mainhand:{id:iron_sword},head:{id:iron_helmet}},"
              "drop_chances:{mainhand:2f,head:2f}}",
    "allay": "allay 5.5 201 5.5 {Tags:[d],NoAI:1b,Inventory:[{id:stone,count:5}],equipment:{mainhand:{id:glass}}}",
    "piglin": "piglin 5.5 200 5.5 {Tags:[d],NoAI:1b,IsImmuneToZombification:1b,Inventory:[{id:gold_ingot,count:5}]}",
    "donkey": "donkey 5.5 200 5.5 {Tags:[d],NoAI:1b,Tame:1b,ChestedHorse:1b,Items:[{Slot:0b,id:stone,count:5}]}",
    "stand": "armor_stand 5.5 200 5.5 {Tags:[d],equipment:{head:{id:iron_helmet}}}",
    "dragon": "ender_dragon 5.5 215 5.5 {Tags:[d],NoAI:1b}",
}
# Player state only plugins set: name, value, Vanilla's value.
KEPT_BY_DEATH = (("SaturatedRegenRate", "7", "10"), ("UnsaturatedRegenRate", "70", "80"), ("StarvationRate", "60", "80"),
                 ("MaximumAir", "200", "300"), ("Silent", "true", "false"), ("Invulnerable", "true", "false"),
                 ("CanPickupItems", "false", "true"), ("NoDamageTicks", "15", "0"), ("ArrowsInBody", "3", "0"),
                 ("PortalCooldown", "40", "0"), ("FireTicks", "50", "-20"), ("FreezeTicks", "30", "0"))
JOIN_EVENTS = ("PlayerJoinEvent", "PlayerInventorySlotChangeEvent", "PlayerArmorChangeEvent", "EntityEquipmentChangedEvent",
               "PlayerRespawnEvent", "PlayerPostRespawnEvent", "PlayerDeathEvent", "PlayerChangedWorldEvent")
# What a listener reads and writes of a player in an event of its connection, and what is left of it.
PLAYER_READS = tuple(f"eventPlayer {m}" for m in (
    "isOnline", "isValid", "isDead", "getWorld", "getLocation", "getHealth", "getFoodLevel", "getSaturation", "getLevel",
    "getGameMode", "getFireTicks", "hasPotionEffect #0", "getAllowFlight", "getMaxHealth", "getEyeLocation", "getItemOnCursor")) + (
    "eventInventory getContents", "eventInventory getHeldItemSlot", "eventInventory getHelmet")
PLAYER_WRITES = ("eventPlayer setFoodLevel 7", "eventPlayer setHealth 9", "eventPlayer setLevel 6", "eventPlayer setFireTicks 0",
                 "eventInventory setItem 3 BREADx2", "eventInventory setItem 0 AIR", "eventInventory setHeldItemSlot 4")
# Mojang's new player of the login events: turned at random, so its yaw does not count.
LOGIN_READS = tuple(c for c in PLAYER_READS if not c.endswith("Location")) + tuple(f"eventPlayer {m}" for m in (
    "getX", "getY", "getZ", "getPitch", "getEyeHeight", "getVelocity", "getRemainingAir", "getMaximumAir", "getNoDamageTicks",
    "getMaximumNoDamageTicks", "isCollidable", "getWidth", "getHeight", "getWalkSpeed", "getFlySpeed", "getExhaustion",
    "getTotalExperience", "getExp", "getSaturatedRegenRate", "getUnsaturatedRegenRate", "getStarvationRate", "getAffectsSpawning",
    "getFallDistance", "isOnGround", "getPose", "isGlowing", "hasGravity", "isInvulnerable", "getCanPickupItems", "getPortalCooldown",
    "getVehicle", "getPassengers", "isFlying", "isSleeping", "getAbsorptionAmount", "isSneaking", "isSprinting", "getFreezeTicks",
    "getNearbyEntities 1 1 1", "getTrackedBy", "getScoreboardTags", "getArrowsInBody", "isVisibleByDefault", "isSilent"))
LOGIN_WRITES = PLAYER_WRITES + ("eventPlayer setMaxHealth 30", "eventPlayer setHealth 25", "eventPlayer addPotionEffect #0",
                                "eventPlayer setWalkSpeed 0.3", "eventPlayer setAllowFlight true", "eventPlayer setExp 0.5",
                                "eventPlayer setGameMode ADVENTURE", "eventPlayer teleport 3.5,200,0.5", "eventPlayer setVelocity 0,0.4,0")
SET_UP = ("bh call playerA setFoodLevel 11", "bh call playerA setHealth 15", "bh call playerA setLevel 4", "bh call playerA addPotionEffect #0")
KEPT = [f"bh call playerA {m}" for m in ("getWorld", "getLocation", "getHealth", "getFoodLevel", "getLevel", "hasPotionEffect #0")] + [
    "bh call playerInventory getContents", "bh call playerInventory getHeldItemSlot"]
KEPT_OF_LOGIN = [c for c in KEPT if not c.endswith("getLocation")] + [
    f"bh call playerA {m}" for m in ("getMaxHealth", "getWalkSpeed", "getAllowFlight", "getExp", "getGameMode")]
# The first x and z of a chunk far from the players, which unloads alone.
LONE = 3200
UNLOAD_READS = (*(f"@block={LONE + i},200,{LONE} getBlockData" for i in range(3)), f"@block={LONE},200,{LONE} getLightFromSky",
                f"@block={LONE},200,{LONE} getBiome", f"@tile={LONE + 1},200,{LONE} getContents")
TOP_READS = ("getType", "getSize", "getContents", "getStorageContents", "getItem 0", "getLocation", "getViewers")
VIEW_SLOTS = (0, 1, 2, 3, 4, 5, 8, 9, 10, 17, 18, 26, 27, 30, 31, 32, 34, 35, 36, 37, 38, 39, 40, 44, 45, 46, 50, 53, 54, 55, 56, 62)
CRAFTER_API = ["bh call playerA openInventory @tile:1,200,1", "wait 0.5", "a !close"]
MENU_EVENTS = ("BlockLockCheckEvent", "PrepareItemCraftEvent", "InventoryOpenEvent", "InventoryCloseEvent")
# A player that may not pick up items, three stones at its feet and what is left of them and of its inventory.
PICKUP_EVENTS = ("PlayerAttemptPickupItemEvent", "PlayerPickupItemEvent", "EntityPickupItemEvent", "PlayerPickupArrowEvent",
                 "PlayerPickupExperienceEvent", "PlayerExpChangeEvent")
NO_PICKUP = [survival(), "con kill @e[type=item]", "bh call playerA setCanPickupItems false"]
AT_FEET = ('con execute at pt00000 run summon item ~ ~ ~ {Tags:["bpick"],Item:{id:"minecraft:stone",count:3},Motion:[0.0,0.0,0.0]}', "wait 1")
# A mob that picks up loot, and a villager with room for four more bread.
MOB = '{} 5.5 200 5.5 {{Tags:["bmob"],NoAI:1b,Silent:1b,CanPickUpLoot:1b{}}}'
VILLAGER_FULL = ',Inventory:[{id:"minecraft:bread",count:60},' + ",".join(['{id:"minecraft:stone",count:64}'] * 7) + "]"
PICKUP_LEFT = ("con execute if entity @e[tag=bpick] run say lies there", 'con execute as @e[tag=bpick] run data get entity @s Item',
               "con execute as @e[tag=bpick] run data get entity @s PickupDelay",
               "bh call playerA getCanPickupItems", "bh call playerInventory getContents")
STONES_LEFT = (*PICKUP_LEFT, *(f"con execute if items entity @e[tag=bpick] contents *[count={n}] run say {n} lie there" for n in (1, 2, 3, 5)))
PICKUP_STAGES = (("attempt", "PlayerAttemptPickupItemEvent"), ("player-event", "PlayerPickupItemEvent"), ("entity-event", "EntityPickupItemEvent"))
# No room for a stone, room for two of three, and one slot free again.
FULL = ("con item replace entity pt00000 container.0 with stone 64", "con give pt00000 dirt 2240")
PART = ("con item replace entity pt00000 container.0 with stone 62", FULL[1])
FREED = ("con item replace entity pt00000 container.5 with air",)
PLAYER_A = uuid.UUID(bytes=hashlib.md5(b"OfflinePlayer:pt00000").digest(), version=3)
# The three stones of somebody else, and of nobody again.
FOREIGN = AT_FEET[0].replace("Item:", "Owner:[I;1,2,3,4],Item:")
DISOWN = ("con execute as @e[tag=bpick] run data remove entity @s Owner",)

# A delay below 0, as earlier versions of Paper saved it for an item that found no room.
NEGATIVE = AT_FEET[0].replace("Item:", "PickupDelay:-1s,Item:")
FOREIGN_NEGATIVE = FOREIGN.replace("Item:", "PickupDelay:-1s,Item:")
# Setters that take null (or false) for "none": the entity with a value, its getters, the call and the saved key.
SOMEBODY = "[I;1,2,3,4]"
CLEARED = (
    ("item-owner", f"item {{0}} {{{{Item:{{{{id:stone}}}},PickupDelay:2000s,Owner:{SOMEBODY},Thrower:{SOMEBODY}}}}}", ("getOwner", "getThrower"), "setOwner", PLAYER_A, "Owner"),
    ("item-thrower", f"item {{0}} {{{{Item:{{{{id:stone}}}},PickupDelay:2000s,Owner:{SOMEBODY},Thrower:{SOMEBODY}}}}}", ("getOwner", "getThrower"), "setThrower", PLAYER_A, "Thrower"),
    ("breed-cause", f"cow {{0}} {{{{NoAI:1b,InLove:600,LoveCause:{SOMEBODY}}}}}", ("getBreedCause", "isLoveMode"), "setBreedCause", PLAYER_A, "LoveCause"),
    ("pet", f"wolf {{0}} {{{{NoAI:1b,Owner:{SOMEBODY},Sitting:1b}}}}", ("getOwnerUniqueId", "isTamed", "isSitting"), "setOwner", "@playerA", "Owner"),
    ("horse-wild", "donkey {0} {{NoAI:1b}}", ("getOwnerUniqueId", "isTamed"), "setOwner", "@playerA", "Owner"),
    ("horse", f"horse {{0}} {{{{NoAI:1b,Tame:1b,Owner:{SOMEBODY}}}}}", ("getOwnerUniqueId", "isTamed"), "setOwner", "@playerA", "Owner"),
    ("conversion", f"zombie_villager {{0}} {{{{NoAI:1b,ConversionTime:9000,ConversionPlayer:{SOMEBODY}}}}}", ("getConversionPlayer", "isConverting"), "setConversionPlayer", "@playerA", "ConversionPlayer"),
    ("brightness", "item_display {0} {{brightness:{{block:5,sky:6}},item:{{id:stone}}}}", ("getBrightness",), "setBrightness", None, "brightness"),
    ("tnt", "tnt {0} {{fuse:2000s,NoGravity:1b}}", ("getSource",), "setSource", "@playerA", "owner"),
    ("beam", "end_crystal {0} {{beam_target:[I;0,210,0]}}", ("getBeamTarget",), "setBeamTarget", "4,210,4", "beam_target"),
    ("fangs", "evoker_fangs {0} {{Warmup:2000}}", ("getOwner",), "setOwner", "@playerA", "Owner"),
    ("cart-block", 'minecart {0} {{DisplayState:"stone",NoGravity:1b}}', ("getDisplayBlockData",), "setDisplayBlockData", "oak_log", "DisplayState"),
    ("cart-chest", 'chest_minecart {0} {{DisplayState:"stone",NoGravity:1b}}', ("getDisplayBlockData",), "setDisplayBlockData", "oak_log", "DisplayState"),
    ("bullet-direction", "shulker_bullet {0} {{Dir:1,Steps:9,NoGravity:1b}}", ("getCurrentMovementDirection",), "setCurrentMovementDirection", "UP", "Dir"),
    ("bullet-target", "shulker_bullet {0} {{Dir:1,Steps:9,NoGravity:1b}}", ("getTarget",), "setTarget", "@playerA", "Target"),
    ("bullet-shooter", "shulker_bullet {0} {{Dir:1,Steps:9,NoGravity:1b}}", ("getShooter",), "setShooter", "@playerA", "Owner"),
    ("arrow", f"arrow {{0}} {{{{NoGravity:1b,Owner:{SOMEBODY}}}}}", ("getShooter", "getOwnerUniqueId"), "setShooter", "@playerA", "Owner"),
    ("snowball", f"snowball {{0}} {{{{NoGravity:1b,Owner:{SOMEBODY}}}}}", ("getShooter", "getOwnerUniqueId"), "setShooter", "@playerA", "Owner"),
    ("cloud", f"area_effect_cloud {{0}} {{{{Duration:2000,Radius:1f,Owner:{SOMEBODY}}}}}", ("getOwnerUniqueId", "getSource"), "setOwnerUniqueId", PLAYER_A, "Owner"),
    ("cloud-source", f"area_effect_cloud {{0}} {{{{Duration:2000,Radius:1f,Owner:{SOMEBODY}}}}}", ("getOwnerUniqueId", "getSource"), "setSource", "@playerA", "Owner"),
    ("enderman", 'enderman {0} {{NoAI:1b,carriedBlockState:"stone"}}', ("getCarriedBlock",), "setCarriedBlock", "dirt", "carriedBlockState"),
    ("vex", "vex {0} {{NoAI:1b,life_ticks:2000}}", ("hasLimitedLifetime",), "setLimitedLifetime", "true", "life_ticks"),
    ("vex-bound", "vex {0} {{NoAI:1b,bound_pos:[I;0,210,0]}}", ("getBound",), "setBound", "4,210,4", "bound_pos"),
    ("trader", "wandering_trader {0} {{NoAI:1b,wander_target:[I;0,210,0]}}", ("getWanderingTowards",), "setWanderingTowards", "4,210,4", "wander_target"),
    ("bee-hive", "bee {0} {{NoAI:1b,hive_pos:[I;0,210,0]}}", ("getHive",), "setHive", "4,210,4", "hive_pos"),
    ("bee-flower", "bee {0} {{NoAI:1b,flower_pos:[I;0,210,0]}}", ("getFlower",), "setFlower", "4,210,4", "flower_pos"),
    ("patrol", "pillager {0} {{NoAI:1b,patrol_target:[I;0,210,0]}}", ("getPatrolTarget",), "setPatrolTarget", None, "patrol_target"),
)


def cleared(summon, getters, setter, value, key, now=False):
    """Clears a value the entity came with, sets another and clears it again."""
    reads = (*(f"bh call @tag:bnull {g}" for g in getters), f"con data get entity @e[tag=bnull,limit=1] {key}")
    none = "false" if value == "true" else "null"
    if now:  # A bee soon forgets a hive that is not there, and a bullet flies to its target.
        calls = (*getters, f"{setter} {none}", *getters, f"{setter} {value}", *getters, f"{setter} {none}", *getters)
        return ["con kill @e[tag=bnull]", "con summon " + summon.format("8.5 204 8.5").replace("{", '{Tags:["bnull"],', 1), "wait 0.2",
                "bh seq " + ";".join(f"@tag:bnull {c}" for c in calls), "con kill @e[tag=bnull]"]
    return ["bh call playerA setGameMode CREATIVE", "con kill @e[tag=bnull]", "con summon " + summon.format("8.5 204 8.5").replace("{", '{Tags:["bnull"],', 1), "wait 0.2", *reads,
            f"bh call @tag:bnull {setter} {none}", *reads, *([f"bh call @tag:bnull {setter} {value}", *reads,
            f"bh call @tag:bnull {setter} {none}", *reads] if value else []), "con kill @e[tag=bnull]"]


def holding(mob, hand, head=None, more=""):
    """A mob (MOB) that drops what it wears when it takes something else."""
    head = f',head:{{id:"{head}"}}' if head else ""
    return MOB.format(mob, f',equipment:{{mainhand:{{id:"{hand}"}}{head}}},drop_chances:{{mainhand:2.0f,head:2.0f}}{more}')


CLICK_EVENTS = ("InventoryClickEvent", "InventoryDragEvent", "PlayerDropItemEvent", "ItemSpawnEvent", "EntityPickupItemEvent")
RESULT_EVENTS = (*MENU_EVENTS, "InventoryClickEvent", "InventoryDragEvent", "CraftItemEvent")
CRAFTS = ("ItemCraftedEvent", "CraftItemEvent", "SmithItemEvent", "InventoryClickEvent", "PrepareItemCraftEvent",
          "PlayerStatisticIncrementEvent", "PlayerRecipeDiscoverEvent", "PlayerAdvancementDoneEvent", "PlayerDropItemEvent",
          "CrafterCraftEvent")
# A survival player with nothing but room for a part of one craft, and what it has after a craft.
FULL = [survival(), "bh call playerInventory clear", *(give("DIRTx64", i) for i in range(1, 36)), give("OAK_PLANKSx62")]
CRAFTED = ["wait 0.3", "bh call top getContents", "bh call playerInventory getContents", "bh call playerA getItemOnCursor"]
BLOCK_EXP = ("BlockExpEvent", "FurnaceExtractEvent", "PlayerExpChangeEvent", "InventoryClickEvent", "PlayerRecipeDiscoverEvent")
HOPPER_EVENTS = ("HopperInventorySearchEvent", "InventoryMoveItemEvent", "InventoryPickupItemEvent")
BEACON_EVENTS = ("BeaconActivatedEvent", "BeaconDeactivatedEvent", "BlockBreakEvent")
SHOTS = ("EntityShootBowEvent",)
LOADS = ("EntityLoadCrossbowEvent",)
SHOT_EVENTS = SHOTS + ("ProjectileLaunchEvent", "EntityRemoveEvent", "EntityAddToWorldEvent", "EntityRemoveFromWorldEvent",
                       "PlayerItemDamageEvent")
AMMO_LEFT = [f"bh call playerInventory getItem {slot}" for slot in (0, 9, 20, 40)]
LOADED = 'con execute {} data entity pt00000 SelectedItem.components."minecraft:charged_projectiles"[0] run say {}'
BOW_SHOT = ["wait 0.3", "a !useitem", "wait 2", "a !release", "wait 0.5"]
VOLLEY = ("con item replace entity pt00000 weapon.mainhand with crossbow[enchantments={multishot:1},charged_projectiles=["
          + ",".join(['{id:"minecraft:arrow",count:1}'] * 3) + "]]")
SHOT_LEFT = [f"con execute if entity @e[{which}] run say {what}" for which, what in (
    ("type=arrow", "an arrow"), ("tag=bswap", "the other"),
    ("tag=bshot,nbt={NoGravity:1b,Glowing:1b,Motion:[0.0d,0.0d,0.0d]}", "as written"))] + [
    "bh call playerInventory getItem 0", "con kill @e[type=arrow]", "con kill @e[tag=bswap]"]
# How many arrows mobs left is random: the feedback does not name it.
QUIET_ARROW_KILL = ["con gamerule send_command_feedback false", "con kill @e[type=arrow]",
                    "con gamerule send_command_feedback true"]
GONE_ZOMBIE = ('con summon zombie 3.5 200 5.5 {Tags:["bgone"],NoAI:1b,Silent:1b,PersistenceRequired:1b,'
               'DeathLootTable:"minecraft:empty"}')
GONE_SAND = 'con summon falling_block 3.5 202 5.5 {Tags:["bgone"],BlockState:{Name:"minecraft:sand"},Time:1}'
DAMAGE_EVENTS = ("EntityDamageEvent", "EntityDamageByEntityEvent", "EntityDamageByBlockEvent")
# Without loot: whether a bot nearby picks it up is random.
DAMAGED = 'con summon iron_golem 5.5 200 5.5 {Tags:["bhurt"],NoAI:1b,Silent:1b,DeathLootTable:"minecraft:empty"}'
KILL_EVENTS = ("EntityRemoveEvent", "VehicleDestroyEvent", "EntityDeathEvent", "ItemSpawnEvent")
GONE_BLAZE = 'con summon blaze 4.5 200 5.5 {Tags:["bgone"],NoAI:1b,Silent:1b,PersistenceRequired:1b}'
POTION_EVENTS = ("PotionSplashEvent", "WaterBottleSplashEvent", "LingeringPotionSplashEvent", "ExpBottleEvent", "ProjectileHitEvent",
                 "EntityPotionEffectEvent", "EntityDamageEvent", "EntitySpawnEvent", "EntityChangeBlockEvent", "EntityRemoveEvent")

# How much experience a bottle holds is random.
NO_EXPERIENCE = "bh policy ExpBottleEvent set:setExperience:1"


def potion(name):
    return ',components:{"minecraft:potion_contents":{potion:"minecraft:' + name + '"}}'


KILL_DATA = {"item": '{Tags:["bkill"],Item:{id:"minecraft:stone",count:1}}', "item_frame": '{Tags:["bkill"],Fixed:1b}',
             "falling_block": '{Tags:["bkill"],BlockState:{Name:"minecraft:sand"},NoGravity:1b}',
             "chest_minecart": '{Tags:["bkill"],Items:[{Slot:0b,id:"minecraft:stone",count:2}]}',
             "oak_chest_boat": '{Tags:["bkill"],Items:[{Slot:0b,id:"minecraft:stone",count:2}]}'}
# The living data of a player, read (and written) by the handlers of the events of its own actions.
LIVING_READS = tuple(f"playerA {m}" for m in (
    "getHealth", "getMaxHealth", "getAttribute max_health", "getAbsorptionAmount", "getFoodLevel", "getSaturation",
    "getExhaustion", "getRemainingAir", "getExp", "getLevel", "getTotalExperience", "getAllowFlight", "isFlying",
    "getWalkSpeed"))
LIVING_WRITES = tuple(f"playerA {m}" for m in (
    "setHealth 15", "getHealth", "setFoodLevel 17", "getFoodLevel", "setLevel 7", "getLevel", "giveExp 3", "getExp",
    "getTotalExperience", "setGameMode ADVENTURE", "getGameMode", "getAllowFlight", "setGameMode CREATIVE",
    "getGameMode", "getAllowFlight", "addPotionEffect #0", "teleport 0.5,200,0.75", "getLocation"))
MENU_ACTIONS = ("InventoryOpenEvent", "InventoryClickEvent", "InventoryDragEvent", "InventoryCloseEvent")


def living(calls, slot, open_step=None):
    """Each event of a menu (the player's own without `open_step`) makes the calls: opened, a stack of 8
    taken from `slot`, dragged over the next two slots, closed."""
    events = MENU_ACTIONS if open_step else MENU_ACTIONS[1:]
    return [give("DIRTx8"), "wait 0.3", *(inside(e, *calls) for e in events), *([open_step, "wait 0.5"] if open_step else []),
            f"a !click {slot}", "wait 0.3", f"a !drag {slot + 1} {slot + 2}", "wait 0.3", "a !close", "wait 0.5"]


# An enchanting table with a sword and lapis lazuli in it, its first offer taken, everything back in the inventory.
def enchant(*handler):
    return ["con setblock 1 200 1 enchanting_table", survival(), "bh call playerInventory clear", "bh call playerA setLevel 30",
            "bh call playerA setEnchantmentSeed 42", give("DIAMOND_SWORD"), give("LAPIS_LAZULIx10", 1), *handler, "wait 0.3",
            "a !use 1 200 1 1", "wait 0.5", "a !shift 29", "wait 0.3", "a !shift 30", "wait 0.5", "a !button 0", "wait 0.5",
            "a !close", "wait 0.5", "bh call playerInventory getContents", "bh call playerA getLevel"]


# The same in a menu a plugin opens, its slots filled by the player or (`filled`) by the plugin.
PLUGIN_TABLES = {
    "api": "bh call playerA openEnchanting null true", "far": "bh call playerA openEnchanting 5,200,5 true",
    "table": "bh call playerA openEnchanting 1,200,1 false", "type": "bh shop show enchantment"}
TABLE_EVENTS = ("PrepareItemEnchantEvent", "EnchantItemEvent", "PlayerLevelChangeEvent")


def enchant_menu(how, *handler, filled=False, reads=True):
    return [
        "con setblock 1 200 1 enchanting_table", survival(), "bh call playerInventory clear", "bh call playerA setLevel 30",
        "bh call playerA setEnchantmentSeed 42", *(() if filled else (give("DIAMOND_SWORD"), give("LAPIS_LAZULIx10", 1))), *handler,
        "wait 0.3", PLUGIN_TABLES[how], "wait 0.5",
        *(("bh call top setItem 0 DIAMOND_SWORD", "bh call top setItem 1 LAPIS_LAZULIx10") if filled else ("a !shift 29", "wait 0.3", "a !shift 30")),
        "wait 0.5", "a !button 0", "wait 0.5", *(("bh call top getContents",) if reads else ()), "a !close", "wait 0.5",
        # Known differences show in the player's state, not in calls every scenario shares.
        *(("bh call playerInventory getContents", "bh call playerA getLevel") if reads else ()), "con setblock 1 200 1 air"]


# The first entry of a stonecutter's or loom's list picked in a menu a plugin opens, and its result taken.
PICKS = {"stonecutter": ("openStonecutter", "PlayerStonecutterRecipeSelectEvent", 0, 1, ("STONEx4",)),
         "loom": ("openLoom", "PlayerLoomPatternSelectEvent", 1, 3, ("WHITE_BANNERx3", "RED_DYEx2"))}


# Inventories of a workstation's type a plugin creates: a stack a player may put in, one it shift-clicks, a slot
# for the first, the slots before the player's own.
CREATED = {
    "workbench": ("OAK_LOGx5", "OAK_LOGx3", 1, 10), "anvil": ("DIRTx4", "STONEx3", 0, 3), "smithing": ("DIRTx4", "NETHERITE_INGOTx3", 2, 4),
    "smithing_new": ("DIRTx4", "NETHERITE_INGOTx3", 2, 4), "stonecutter": ("DIRTx4", "STONEx3", 0, 2),
    "enchanting": ("DIAMOND_SWORD", "LAPIS_LAZULIx3", 0, 2), "loom": ("WHITE_BANNERx4", "RED_DYEx3", 0, 4),
    "cartography": ("PAPERx4", "PAPERx3", 1, 3), "grindstone": ("IRON_SWORD", "IRON_SWORD", 0, 3),
    "beacon": ("IRON_INGOT", "GOLD_INGOTx3", 0, 1), "player": ("DIRTx4", "STONEx3", 1, 36)}


def created(kind):
    # What Paper loses shows in the player's state, not in calls every scenario shares.
    reads = kind in ("smithing", "smithing_new", "stonecutter", "player")
    first, second, slot, own = CREATED[kind]
    return [survival(), "bh call playerInventory clear", give(first), give(second, 1), f"bh shop {'create' if reads else 'make'} {kind}", "wait 0.5",
            "bh call view getType", "bh call view getMenuType", "bh call view countSlots", "bh call top setItem 0 null",
            f"a !click {own + 27}", "wait 0.2", f"a !click {slot}", "wait 0.3", "bh call playerA getItemOnCursor",
            f"a !shift {own + 28}", "wait 0.3", *(("bh call top getContents",) if reads else ()), f"a !shift {slot}", "wait 0.3",
            "a !button 0", "wait 0.3", *(("bh call top getContents",) if reads else ()), "a !close", "wait 0.5",
            *(("bh call playerInventory getContents", "bh shop sold") if reads else ())]


# What a grindstone or loom of a plugin's inventory works out, taken in every way (the inputs in the hotbar's first slots).
def works():
    sharp = "iron_sword[enchantments={sharpness:3}]"
    held = "bh call playerA getItemOnCursor"

    def put(own, count):
        return [s for i in range(count) for s in (f"a !click {own + 27 + i}", f"a !click {i}")] + ["wait 0.3"]
    grind, loom = put(3, 2), put(4, 3)
    swords, banner = ("IRON_SWORD", "IRON_SWORD"), ("WHITE_BANNERx3", "RED_DYEx2", "CREEPER_BANNER_PATTERN")
    take = ["a !click 2", "wait 0.3", held, "a !click 35", "wait 0.2"]
    yield "grind-take", "grindstone", "", swords, (), [*grind, *take, *(f"a !click {i}" for i in (0,)), held]
    yield "grind-one", "grindstone", "", (sharp,), (), [*put(3, 1), *take]
    yield "grind-shift", "grindstone", "", swords, (), [*grind, "a !shift 2", "wait 0.3", "a !click 0", held]
    yield "grind-key", "grindstone", "", swords, (), [*grind, "a !number 2 5", "wait 0.3", "a !click 0", held]
    yield "grind-none", "grindstone", "", ("DIRTx3", "STONEx2"), (), [*grind, "a !click 2", held, "a !click 0", held, "a !click 35", "a !click 1", "a !click 34"]
    yield "grind-left", "grindstone", "", swords, (), [*grind, "bh call view getItem 0", "bh call view getItem 2", "bh call top getContents"]
    yield "grind-filled", "grindstone", " IRON_SWORD", (), (), ["bh call view getItem 0", "a !click 0", "wait 0.3", held, "a !click 35"]
    yield "grind-write", "grindstone", "", swords, (), ["bh seq top setItem 0 IRON_SWORD;top setItem 1 IRON_SWORD", "wait 0.3", "a !click 2", "wait 0.3", held, "a !click 35"]
    yield "grind-event", "grindstone", "", swords, (inside("PrepareGrindstoneEvent", "event getInventory", "event getResult", "event setResult DIAMOND"),), [*grind, *take]
    yield "grind-cancel", "grindstone", "", swords, (), [*grind, "bh policy InventoryClickEvent cancel", *take]
    yield "loom-pattern", "loom", "", banner, (), [*loom, "a !click 3", "wait 0.3", held, "a !click 36", "a !click 0", held, "a !click 35", "a !click 1", held, "a !click 34", "a !click 2", held]
    yield "loom-shift", "loom", "", banner, (), [*loom, "a !shift 3", "wait 0.3", "a !click 0", held]
    yield "loom-button", "loom", "", banner[:2], (), [*put(4, 2), "a !button 0", "wait 0.3", "a !click 3", "wait 0.3", held]
    yield "loom-left", "loom", "", banner, (), [*loom, "bh call top getContents", "bh call view getItem 3"]


# The buttons of a lectern's menu a plugin opens over a book of its own: the next page, then the book.
def lectern_menu(how, *handler):
    return [survival(), "bh call playerInventory clear", *handler, "wait 0.3", f"bh shop {how} lectern WRITABLE_BOOK", "wait 0.5",
            "bh call view getType", "a !button 2", "wait 0.3", "a !button 3", "wait 0.5", "bh call view getType", "a !close", "wait 0.5", "bh call playerInventory getContents", "bh shop sold"]


def held(pos, *stacks):
    """Says which of the stacks (`slot item count`) a container holds."""
    return [f"con execute if items block {pos} container.{slot} {item}[count={count}] run say {slot} {item} {count}"
            for slot, item, count in stacks]


# A stack of 10 on the cursor over a chest, dragged over `slots`, then closed.
def dragged(slots, *handler):
    return [survival(), "bh call playerInventory clear", give("DIRTx10"), give("DIRTx62", 2), *handler, "wait 0.3",
            "a !use 2 200 2 1", "wait 0.5", "a !click 54", "wait 0.3", f"a !drag {slots}", "wait 0.5", "a !close", "wait 0.5",
            "bh call playerInventory getContents"]


STATIONS = ("crafting_table", "furnace", "brewing_stand", "shulker_box", "enchanting_table", "anvil", "loom", "stonecutter",
            "smithing_table", "grindstone[face=floor]", "cartography_table", "dispenser", "beacon")
# Workstations whose result is no part of their contents: the inputs, a stack for the result slot.
RESULT_STATIONS = {
    "anvil": ("DIAMOND_SWORDx1", "DIAMONDx2"), "stonecutter": ("STONEx7",), "loom": ("WHITE_BANNERx3", "RED_DYEx2", "null"),
    "smithing_table": ("NETHERITE_UPGRADE_SMITHING_TEMPLATEx2", "DIAMOND_SWORDx1", "NETHERITE_INGOTx2"),
    "grindstone[face=floor]": ("IRON_SWORDx1", "IRON_SWORDx1"), "cartography_table": ("PAPERx8", "PAPERx4")}
# Menus a plugin opens: the item a player puts in, its slot, the slots before the player's own.
SHOP_MENUS = {
    "create": (("furnace", "GOLD_INGOTx3", 0, 3), ("smoker", "GOLD_INGOTx4", 0, 3), ("blast_furnace", "GOLD_INGOTx5", 0, 3),
               ("brewing", "NETHER_WARTx6", 3, 5), ("crafter", "GOLD_INGOTx7", 4, 9), ("dispenser", "GOLD_INGOTx8", 4, 9),
               ("hopper", "GOLD_INGOTx9", 2, 5), ("shulker_box", "GOLD_INGOTx10", 13, 27), ("chest", "GOLD_INGOTx11", 13, 27)),
    "menu": (("furnace", "EMERALDx3", 0, 3), ("smoker", "EMERALDx4", 0, 3), ("blast_furnace", "EMERALDx5", 0, 3),
             ("brewing_stand", "NETHER_WARTx6", 3, 5), ("crafter_3x3", "EMERALDx7", 4, 9), ("generic_3x3", "EMERALDx8", 4, 9),
             ("hopper", "EMERALDx9", 2, 5), ("shulker_box", "EMERALDx10", 13, 27), ("generic_9x1", "EMERALDx11", 4, 9),
             ("generic_9x3", "EMERALDx12", 13, 27), ("generic_9x6", "EMERALDx13", 13, 54)),
    "station": (("crafting", "GOLD_INGOTx3", 1, 10), ("anvil", "GOLD_INGOTx4", 0, 3), ("enchantment", "GOLD_INGOTx5", 0, 2),
                ("smithing", "GOLD_INGOTx6", 2, 4), ("stonecutter", "STONEx7", 0, 2), ("cartography_table", "PAPERx8", 1, 3),
                ("loom", "WHITE_BANNERx9", 0, 4), ("grindstone", "IRON_SWORD", 0, 3), ("merchant", "EMERALDx10", 0, 3))}


def station_writes(menu, inputs, result=None):
    """Every way to write a workstation's top inventory, each with what all its slots hold right after and later."""
    n = len(inputs)
    reads = ("top getContents", f"top getItem {n}", "top firstEmpty", f"view getItem {result or n}")

    def seq(*calls):
        return "bh seq " + ";".join((*calls, *reads))
    full = ",".join(inputs)
    return [
        "bh call playerInventory clear", give("DIRTx3", 9), *menu, "wait 0.5", *(s for call in (
            f"top setContents {full}", f"top setContents {full},BREADx5", "top setStorageContents null", f"top setStorageContents {full},BREADx5",
            f"top setContents {full},BREADx5,BREADx6", f"top setStorageContents {full},BREADx5,BREADx6", f"top setItem {n} APPLEx2",
            "top contains APPLE", "top contains APPLE 1", "top first APPLE", "top all APPLE", "top removeItem APPLEx1", "top removeItemAnySlot APPLEx1",
            "top remove APPLE", "top clear 0", "top addItem COBBLESTONEx70", "top addItem APPLEx3", "top addItem DIRTx64,BREADx64,GLASSx64",
            f"top iterator {n}", "top iterator -1", "top isEmpty", "top clear", "top isEmpty", f"top setItem {n} APPLEx2", "top isEmpty",
            f"top setContents {full},BREADx5") for s in (seq(call), "wait 0.1", seq())),
        "a !close", "wait 0.5", "bh call playerInventory getContents"]


def station_clicks(menu, item, slot, own):
    """Clicks on every kind of slot of a menu, then a drag whose handler asks for the types of the slots."""
    asked = "bh policy InventoryDragEvent call:" + "+".join(f"view:getSlotType:{s}" for s in (0, 1, 2, 3, own, own + 27, own + 35))
    return ["bh call playerInventory clear", give(item), give("DIRTx6", 1), menu, "wait 0.5",
            *(f"a !click {n}" for n in (own + 27, slot, *(i for i in range(min(own, 5)) if i != slot), own, own + 29)), "wait 0.2",
            asked, f"a !click {own + 28}", f"a !drag {own} {own + 1}", "wait 0.3", "a !close", "wait 0.3", "bh call playerInventory getContents"]


# Inventories a plugin opens for playerA whose view is of the inventories, not of the menu: its own and playerB's (the
# view counts all slots of a player's inventory, the menu shows the first 36), its ender chest and a plugin's chest.
LOOKED_AT = {"own": "@playerInventory", "other": "@tag:looked", "ender": "@enderChest", "custom": "@inventory"}
LOOKED = ["bh call playerB addScoreboardTag looked", *(f"con item replace entity pt00001 {slot} with {item}" for slot, item in (
    ("hotbar.0", "gold_ingot 7"), ("hotbar.8", "coal 6"), ("inventory.0", "emerald 5"), ("inventory.26", "brick 4"),
    ("armor.feet", "golden_boots"), ("armor.head", "golden_helmet"), ("weapon.offhand", "bread 3")))]
LOOKED_SLOTS = (0, 8, 9, 17, 26, 27, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 52, 53, 54, 61, 62, 63, 69, 70, 71, 72, 77, 78, 79, 83, 85, 86,
                -1, -2, -999)
LOOKED_VIEW = ("countSlots", "getType", "getMenuType", "getPlayer", "getTopInventory", "getBottomInventory")
BOTH_HOLD = ("bh call playerInventory getContents", "bh call playerB getInventory", "bh call playerA getItemOnCursor")
# A handler that reads and writes the clicked slot and one of the armour or off hand as the view numbers them.
IN_LOOK = "bh policy InventoryClickEvent call:event:getCurrentItem+event:setCurrentItem:APPLEx2+view:getItem:40+view:setItem:40:COOKIEx3+view:getItem:40"
# A stack stays apart from the same slot in the menu's other part: Paper doubles or loses the ones a shift-click or a
# drag brings together there. Neither does a drag over the slots below run: it would fill the slots the view names.
CLICKS = ("!click 0", "!click 5", "!click 36", "!click 1", "!click 45", "!click 63", "!click 2", "!click 71", "!click 35", "!click 62", "!click 17",
          "!number 1 3", "!number 5 40", "!number 40 5", "!number 71 40")
SHIFTS = ("!shift 5", "!shift 63", "!shift 36", "!shift 71", "!shift 35", "!shift 0")


def looks_at(whose, *steps, end=("a !close", "wait 0.5"), before=()):
    return [survival(), *LOOKED, *FILLED, *before, f"bh call playerA openInventory {LOOKED_AT[whose]}", "wait 0.5", *steps, *end, *BOTH_HOLD,
            "bh call playerB removeScoreboardTag looked"]


def clicks_in(whose, before=()):
    clicks = CLICKS + SHIFTS if whose == "other" else CLICKS
    return looks_at(
        whose, *(s for c in clicks for s in (f"a {c}", "wait 0.1")), *BOTH_HOLD, IN_LOOK, "a !click 3", "wait 0.3", *BOTH_HOLD[:2],
        IN_LOOK, "a !click 38", "wait 0.3", *BOTH_HOLD, "bh call playerA setItemOnCursor DIRTx8", "wait 0.2", "a !drag 20 21 22", "wait 0.3",
        *BOTH_HOLD, "bh policy InventoryDragEvent cancel", "bh call playerA setItemOnCursor DIRTx9", "wait 0.2", "a !drag 23 48 52 70",
        "wait 0.3", *BOTH_HOLD, before=before)


# playerB in another world before playerA opens its inventory.
FAR = ["con advancement grant pt00001 only minecraft:story/enter_the_nether", f"{NETHER} forceload add 0 0", "wait 1",
       f"{NETHER} fill -1 199 -1 4 199 1 glass", "bh call playerB teleport 0.5,200,0.5,world_nether", "wait 1"]
HOME_AGAIN = ["bh call playerB teleport 3.5,200,0.5,world", "wait 1", f"{NETHER} forceload remove 0 0",
              "con advancement revoke pt00001 only minecraft:story/enter_the_nether"]
# playerA holds one of the stacks of playerB on the cursor, then this happens. Nobody picks up what falls: when a player
# that joins again does is timing.
LOOK_ENDS = {
    "leaves": ("b !leave", "wait 1"),
    "comes": ("bh call playerB teleport 3.5,200,0.5,world", "wait 1"),
    "follows": ("con forceload add 0 0", "bh call playerA teleport 2.5,200,0.5,world_nether", "wait 1"),
    "viewer-dies": ("bh call playerA setHealth 0", "wait 2"),
    # Nothing on the cursor: on Paper it is chance whether a leaving player keeps or drops it (cursor-leave-menu).
    "viewer-leaves": ("a !click 0", "wait 0.3", "a !leave", "wait 1"),
}


def look_ends(how, steps):
    return [*(f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB")), *QUIET_ITEM_KILL,
            *looks_at("other", "a !click 0", "wait 0.3", *steps, "a !click 8", "wait 0.3", "bh call view getType",
                      "bh call playerInventory getViewers", before=FAR,
                      # Who joins again picks items up, so they are counted before.
                      end=("a !close", "wait 0.3", *([f"bh call lying look-far-{how}", *QUIET_ITEM_KILL, "rejoin", "wait 1"]
                                                     if "leaves" in how else []))),
            "bh death count", *QUIET_ITEM_KILL, *HOME_AGAIN, *(["con forceload remove 0 0"] if how == "follows" else []),
            *(f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB"))]


def look_dies(before=(), after=()):
    """playerB dies and respawns while playerA looks into its inventory; only events and the state after it. What
    falls is removed at once, and nobody picks it up before: which of it lies in reach is chance."""
    return [*(f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB")), survival(), *LOOKED, *FILLED, *before,
            "bh call playerA openInventory @tag:looked", "wait 0.5", "a !click 0", "wait 0.3",
            QUIET_ITEM_KILL[0], "bh call playerB setHealth 0", QUIET_ITEM_KILL[1], "wait 2", QUIET_ITEM_KILL[2], "a !click 8", "wait 0.3", "a !close", "wait 0.5",
            "bh call playerB removeScoreboardTag looked", *QUIET_ITEM_KILL, *after,
            *(f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB"))]


# Every click a client can send beside the slots: outside the window and on its border, with and without a stack on the
# cursor. A number key there, a creative copy or a double click are not in Vanilla's screens, but a client may send them.
PRESSES = ("pickup {} 0", "pickup {} 1", "pickup {} 2", "quick_move {} 0", "quick_move {} 1", "quick_move {} 2", "swap {} 0", "swap {} 40",
           "swap {} 20", "clone {} 0", "clone {} 2", "clone {} 1", "throw {} 0", "throw {} 1", "throw {} 2", "pickup_all {} 0")


def beside(menu, mode):
    asked = "event:getClickedInventory+event:getSlotType+event:isLeftClick+event:isRightClick+event:isShiftClick+event:getCurrentItem"
    return [f"bh call playerA setGameMode {mode}", *FILLED, *menu, "wait 0.5",
            *(s for slot in (-999, -1) for press in PRESSES for held in ("DIRTx5", "null") for s in (
        f"bh call playerA setItemOnCursor {held}", f"a !press {press.format(slot)}", "wait 0.15", "bh call playerA getItemOnCursor")),
            *(s for calls in ("cancel", asked, "event:setCursor:APPLEx3") for s in (
                "bh call playerA setItemOnCursor DIRTx5", f"bh policy InventoryClickEvent call:{calls}", "a !press pickup -999 1", "wait 0.3",
                "bh call playerA getItemOnCursor")),
            "bh call playerA setItemOnCursor null", "a !close", "wait 0.3", "bh call playerInventory getContents", *QUIET_ITEM_KILL]


# What a click on a slot is called: (the slot's stack, the cursor's), with a left and a right click each.
STACKED = (("DIRTx60", "DIRTx10"), ("DIRTx64", "DIRTx10"), ("DIRTx63", "DIRTx10"), ("DIRTx10", "DIRTx5"), ("DIRTx10", "DIRTx1"),
           ("null", "DIRTx1"), ("null", "DIRTx5"), ("DIRTx5", "null"), ("DIRTx1", "null"), ("DIRTx5", "STONEx3"),
           ("DIAMOND_SWORD", "DIAMOND_SWORD"), ("DIAMOND_SWORD", "IRON_SWORD"), ("null", "null"))


def bundle(*counts):
    return "bundle[bundle_contents=[" + ",".join("{id:stone,count:%d}" % n for n in counts) + "]]"


BUNDLED = (("BUNDLE", "null"), (bundle(40), "null"), ("null", "BUNDLE"), ("null", bundle(40)), ("DIRTx5", "BUNDLE"), ("DIRTx40", bundle(40)),
           ("DIRTx5", bundle(64)), ("ENDER_PEARLx3", bundle(60)), ("BUNDLE", "DIRTx5"), (bundle(40), "DIRTx40"), (bundle(64), "DIRTx5"),
           (bundle(40), "STONEx3"), (bundle(8), bundle(40)), ("BUNDLE", "BUNDLE"), ("SHULKER_BOX", "BUNDLE"), ("BUNDLE", "SHULKER_BOX"))
# Every other click: (the slot's stack, the cursor's, the clicks).
KEYED = (("DIRTx5", "null", ("quick_move {} 0", "quick_move {} 1", "quick_move {} 2", "swap {} 3", "swap {} 4", "swap {} 40", "swap {} 20",
                             "clone {} 0", "clone {} 1", "clone {} 2", "throw {} 0", "throw {} 1", "throw {} 2", "pickup_all {} 0", "pickup {} 2")),
         ("null", "null", ("quick_move {} 0", "quick_move {} 1", "swap {} 3", "swap {} 4", "swap {} 40", "clone {} 2", "throw {} 0",
                           "throw {} 1", "pickup_all {} 0")),
         ("DIRTx5", "DIRTx3", ("quick_move {} 0", "swap {} 3", "clone {} 2", "throw {} 0", "pickup_all {} 0")),
         ("null", "DIRTx3", ("quick_move {} 0", "swap {} 3", "clone {} 2", "throw {} 1", "pickup_all {} 0")),
         ("null", "APPLEx3", ("pickup_all {} 0", "pickup_all {} 1")))
KEYS = [give("STONEx4", 3), give("null", 4), give("DIRTx30", 5), give("BREADx2", 40)]


def pressed(slot, *cases, keys=()):
    """The clicks on one slot of the open menu, each from the same stacks: the slot, the cursor, the clicks."""
    return [s for on, held, clicks in cases for click in clicks for s in (
        "bh seq " + ";".join([*(k.removeprefix("bh call ") for k in keys), f"view setItem {slot} {on}", f"playerA setItemOnCursor {held}"]),
        f"a !press {click.format(slot)}", "wait 0.1", f"bh seq view getItem {slot};playerA getItemOnCursor")]


def both(pairs):
    return [(on, held, ("pickup {} 0", "pickup {} 1")) for on, held in pairs]


def clicks_on(menu, *steps, mode="SURVIVAL"):
    return [f"bh call playerA setGameMode {mode}", "bh call playerA setLevel 0", *menu, "wait 0.5", *steps,
            "bh call playerA setItemOnCursor null", "bh policy InventoryClickEvent none", "a !close", "wait 0.3",
            "bh call playerInventory getContents", *QUIET_ITEM_KILL]


# The clicks on a slot of an inventory that takes 16 of a stack, with less, as much and more in it.
OVER_LIMIT = [*both((("DIRTx10", "DIRTx3"), ("DIRTx10", "DIRTx10"), ("DIRTx15", "DIRTx10"), ("DIRTx16", "DIRTx10"), ("DIRTx20", "DIRTx10"),
                     ("null", "DIRTx20"), ("STONEx3", "DIRTx20"), ("STONEx3", "DIRTx10"), ("null", "ENDER_PEARLx16"))),
              ("null", "null", ("swap {} 5",)), ("DIRTx3", "null", ("swap {} 5",)), ("STONEx3", "null", ("swap {} 5",))]


CURSED = "iron_boots[enchantments={binding_curse:1}]"
# Slots that take or give only some stacks: (the menu, the slot, the clicks).
PICKY = {
    "armor": ([], [
        (8, [*both((("null", "IRON_BOOTS"), ("IRON_BOOTS", "GOLDEN_BOOTS"), ("IRON_BOOTS", "DIRTx3"), (CURSED, "null"), (CURSED, "GOLDEN_BOOTS"))),
             ("null", "DIRTx3", ("pickup {} 1",)), ("IRON_BOOTS", "null", ("swap {} 3", "swap {} 4", "quick_move {} 0", "throw {} 0")),
             (CURSED, "null", ("swap {} 4", "quick_move {} 0", "throw {} 0", "throw {} 1"))]),
        (45, both((("SHIELD", "null"), ("DIRTx5", "DIRTx5"))))]),
    "furnace": (["con setblock 1 200 1 furnace", "a !use 1 200 1 1"], [
        (2, [*both((("IRON_INGOTx5", "IRON_INGOTx3"), ("IRON_INGOTx62", "IRON_INGOTx3"), ("IRON_INGOTx5", "DIRTx3"), ("IRON_INGOTx5", "null"))),
             ("IRON_INGOTx5", "null", ("swap {} 3", "swap {} 4")), ("null", "null", ("swap {} 3",))]),
        (1, both((("COALx3", "COALx5"), ("COALx3", "DIRTx5"), ("BUCKET", "BUCKETx3"))))]),
    "brewing": (["con setblock 1 200 1 brewing_stand", "a !use 1 200 1 1"], [
        (0, both((("null", "GLASS_BOTTLEx3"), ("GLASS_BOTTLE", "GLASS_BOTTLEx3"), ("GLASS_BOTTLE", "POTION"), ("GLASS_BOTTLE", "DIRT")))),
        (4, both((("BLAZE_POWDERx3", "BLAZE_POWDERx2"), ("BLAZE_POWDERx3", "DIRT"))))]),
    "anvil": (["con setblock 1 200 1 anvil", "a !use 1 200 1 1", "wait 0.3", "bh seq view setItem 0 DIAMOND_SWORD;view setItem 1 DIAMONDx2",
               "bh call playerA setItemOnCursor null", "wait 0.3"], [
        (2, [("DIAMOND_SWORD", "null", ("pickup {} 0", "quick_move {} 0", "swap {} 4", "throw {} 0")),
             ("DIAMOND_SWORD", "DIRTx2", ("pickup {} 0",))])]),
    "enchanting": (["con setblock 1 200 1 enchanting_table", "a !use 1 200 1 1"], [
        (0, both((("null", "BOOKx3"), ("BOOK", "BOOKx3"), ("BOOK", "DIRTx3"), ("BOOK", "DIRT")))),
        (1, both((("LAPIS_LAZULIx3", "LAPIS_LAZULIx2"), ("LAPIS_LAZULIx3", "DIRT"))))]),
    "crafting": (["con setblock 1 200 1 crafting_table", "a !use 1 200 1 1"], [
        (0, [("null", "null", ("pickup {} 0", "swap {} 3")), ("null", "DIRTx2", ("pickup {} 0", "pickup {} 1"))])]),
    "limit": (["con setblock 1 200 1 chest", "a !use 1 200 1 1", "wait 0.3", "bh call top setMaxStackSize 16"], [
        (3, both((("DIRTx10", "DIRTx3"), ("DIRTx10", "DIRTx10"), ("DIRTx15", "DIRTx10"), ("DIRTx16", "DIRTx10"), ("DIRTx20", "DIRTx10"),
                  ("DIRTx17", "DIRTx10"), ("null", "DIRTx20"), ("STONEx3", "DIRTx20"), ("STONEx3", "DIRTx10"))))]),
    "limit-double": (["con setblock 1 200 1 chest[type=left]", "con setblock 2 200 1 chest[type=right]", "a !use 1 200 1 1", "wait 0.3",
                      "bh call top setMaxStackSize 16", "bh call top getMaxStackSize"], [
        (30, both((("DIRTx10", "DIRTx3"), ("DIRTx15", "DIRTx10"), ("DIRTx20", "DIRTx10"), ("null", "DIRTx20"))))]),
    "limit-plugin": (["bh call inventory setMaxStackSize 16", f"bh call {OPEN_MENU}"], [(3, OVER_LIMIT)]),
    "limit-hopper": (["bh shop create hopper", "bh call top setMaxStackSize 16"], [(3, OVER_LIMIT)]),
    "shulker": (["con setblock 1 200 1 shulker_box", "a !use 1 200 1 1"], [
        (3, both((("DIRTx3", "SHULKER_BOX"), ("null", "SHULKER_BOX"), ("SHULKER_BOX", "SHULKER_BOX"))))]),
}


def picky(name):
    menu, slots = PICKY[name]
    return clicks_on(menu, *(s for slot, cases in slots for s in pressed(slot, *cases, keys=KEYS)))


# The result of a crafting table as each click takes it.
def crafted():
    grid = "bh seq " + ";".join(["view setItem 1 OAK_LOGx20", *(k.removeprefix("bh call ") for k in KEYS)])
    return clicks_on(["con setblock 1 200 1 crafting_table", "a !use 1 200 1 1"], *(
        s for held in ("null", "OAK_PLANKSx5", "OAK_PLANKSx62", "DIRTx3") for click in (
            "pickup 0 0", "pickup 0 1", *(("swap 0 3", "swap 0 4", "throw 0 0", "throw 0 1", "quick_move 0 0", "clone 0 2") if held == "null" else ()))
        for s in (grid, "wait 0.1", f"bh call playerA setItemOnCursor {held}", f"a !press {click}", "wait 0.1",
                  "bh seq view getItem 1;playerA getItemOnCursor")))


# playerB lies dead and playerA has its inventory open: it puts one of the stacks back, takes another, and goes on after
# the respawn. Every stack exists once, on the players or on the ground.
VIEWED = "bh seq view getType;top getContents;top getViewers;playerA getItemOnCursor;playerB isDead"


def look_death(*between, rule="false", before=(), after=(), end=(VIEWED, "a !click 63", "wait 0.3", "a !close", "wait 0.3"), policy=()):
    # The villager would take the bread when it lands beside it.
    return [*(f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB", "villager")), *QUIET_ITEM_KILL,
            f"con gamerule keep_inventory {rule}", survival(), survival("playerB"), *LOOKED, *FILLED, *before,
            "bh call playerA openInventory @tag:looked", "wait 0.5", "a !click 0", "wait 0.3", "b !lie", *policy,
            "bh call playerB setHealth 0", "wait 0.3", VIEWED, "a !click 8", "wait 0.3", VIEWED, "wait 1.5", "a !click 54", "wait 0.2",
            "a !click 3", "wait 0.3", VIEWED, *between, *end, "bh policy clear", *BOTH_HOLD, "bh call lying look-death",
            "con gamerule keep_inventory false", "bh call playerB removeScoreboardTag looked", *QUIET_ITEM_KILL, *after,
            *(f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB"))]


BACK = ("b !respawn", "wait 1.5", VIEWED, "a !click 3", "wait 0.3", "a !click 2", "wait 0.3")
DEAD_READS = ("playerB isDead", "playerB getHealth", "playerB getFoodLevel", "playerB getInventory", "top getContents", "top setItem 6 COOKIEx2",
              "top getItem 6")
OPPOSITE = [*FAR, "con forceload add 0 0", "bh call playerA teleport 2.5,200,0.5,world_nether", "bh call playerB teleport 3.5,200,0.5,world", "wait 1"]
BOTH_FAR = [*FAR, "bh call playerA teleport 2.5,200,0.5,world_nether", "wait 1"]
A_HOME = ["bh call playerA teleport 0.5,200,0.5,world", "wait 1", "con forceload remove 0 0", *HOME_AGAIN]
LOOK_DEATHS = {
    "back": look_death(*BACK), "back-keep": look_death(*BACK, rule="true"),
    "far": look_death(*BACK, before=FAR, after=HOME_AGAIN), "far-keep": look_death(*BACK, rule="true", before=FAR, after=HOME_AGAIN),
    "viewer-far": look_death(*BACK, before=OPPOSITE, after=A_HOME),
    "both-far": look_death(*BACK, before=BOTH_FAR, after=A_HOME),
    "both-far-keep": look_death(*BACK, rule="true", before=BOTH_FAR, after=A_HOME),
    "closes": look_death(end=("a !close", "wait 0.3", "b !respawn", "wait 1.5"), policy=(inside("InventoryCloseEvent", *DEAD_READS),)),
    "clicks": look_death(*BACK, policy=(inside("InventoryClickEvent", *DEAD_READS),)),
    "closes-back": look_death(*BACK, policy=(inside("InventoryCloseEvent", *DEAD_READS),)),
    # Who joins again picks items up, so they are counted before.
    "leaves": look_death("bh call lying look-death-leaves", *QUIET_ITEM_KILL, "b !leave", "wait 1", end=("a !close", "wait 0.3", "rejoin", "wait 1")),
    "at-once": look_death("bh policy PlayerPostRespawnEvent call:" + "+".join(c.replace(" ", ":") for c in ("top getContents", "view getType")),
                          "b !respawn", "a !click 2", "a !click 5", "a !click 3", "wait 1", VIEWED),
    "close-at-once": look_death("b !respawn", "a !close", "wait 1", VIEWED),
}


# A command of the console that changes what a player in another world holds: its events reach both worlds.
REMOTE_CALLS = ("world getBlockAt 0 199 0", "playerB getInventory", "playerB getLocation", "chestInventory getItem 0", "world getEntityCount")
REMOTE_COMMANDS = {
    "replace": tuple("item replace entity pt00001 {} with {}".format(*c) for c in (
        ("hotbar.2", "apple 3"), ("armor.head", "iron_helmet"), ("weapon.offhand", "shield"), ("weapon.mainhand", "stick"))),
    "give": ("give pt00001 apple 2", "loot give pt00001 loot minecraft:blocks/stone"),
    "modify": ("item replace entity pt00001 hotbar.4 with apple 3",
               "item modify entity pt00001 hotbar.4 {function:\"minecraft:set_count\",count:5}",
               "loot replace entity pt00001 hotbar.5 loot minecraft:blocks/stone"),
    "clear": ("item replace entity pt00001 hotbar.4 with apple 3", "clear pt00001 apple"),
    "xp": ("xp add pt00001 40 points", "xp set pt00001 3 levels"),
    "effect": ("effect give pt00001 speed 5 0", "effect clear pt00001"),
    "enchant": ("item replace entity pt00001 weapon.mainhand with iron_sword", "enchant pt00001 sharpness 2"),
    "recipe": ("recipe give pt00001 minecraft:stick", "recipe take pt00001 minecraft:stick"),
}
REMOTE_EVENTS = ("PlayerInventorySlotChangeEvent", "PlayerArmorChangeEvent", "EntityEquipmentChangedEvent", "PlayerExpChangeEvent",
                 "PlayerLevelChangeEvent", "EntityPotionEffectEvent", "PlayerRecipeDiscoverEvent")


def remotely(commands):
    """Console commands on a player in the Nether, whose handlers read the overworld. Mobs change their equipment too: no
    reads in that event."""
    return [survival("playerB"), "bh call playerB getInventory", *FAR, "bh call playerInventory clear",
            *(s for c in commands for s in (*(inside(e, *REMOTE_CALLS) for e in REMOTE_EVENTS if e != "EntityEquipmentChangedEvent"), f"con {c}", "wait 0.4")),
            "bh policy clear", "bh call playerB getInventory", *HOME_AGAIN]


def shop(how, kind, item, slot, own, end=("a !close",)):
    """A player puts `item` into a menu of a plugin that keeps what is in it; the menu ends with `end`."""
    return [give(item), f"bh shop {how} {kind}", "wait 0.5", f"a !click {own + 27}", "wait 0.2", f"a !click {slot}",
            "wait 0.2", *end, "wait 0.5", "bh call playerInventory getContents"]


# The first player leaves and joins again; the second one before it, as two that leave at once leave in any order.
DRAFTS = ("ZOMBIE", "COW", "VILLAGER", "ARMOR_STAND", "MANNEQUIN", "SLIME", "HORSE", "WOLF", "ENDER_DRAGON", "ITEM_DISPLAY", "ITEM_FRAME",
          "ARROW", "MINECART")
LEAVE = ("bh call playerB kickPlayer bye", "wait 0.3", "rejoin", "wait 1")
# The plugin has forgotten the inventories: what players put in does not come back.
FORGOTTEN = ["bh shop sold", "bh shop forget", "wait 5", "bh shop forget", "wait 5", "bh call playerInventory getContents"]
# In an open event: a slot filled, another one emptied.
GIVEN = ("playerInventory setItem 3 BREADx2", "playerInventory setItem 8 null")

# What tree-felling and vein-mining plugins ask in the events of a dig: of the digging player, of
# another one, of the block dug and of another block.
DIG_READS = ["dug getBreakSpeed @playerA", "dug getBreakSpeed @playerB", "floor getBreakSpeed @playerA",
             "floor getBreakSpeed @playerB", "dug getDrops DIAMOND_PICKAXE @playerA",
             "dug getDrops WOODEN_HOE @playerB", "dug isPreferredTool WOODEN_HOE", "dug isValidTool DIAMOND_PICKAXE"]

DROP_READS = [f"drop {m}" for m in ("isValid", "isDead", "getItemStack", "isGlowing", "getPickupDelay", "getCustomName",
                                    "getNearbyEntities 2 2 2", "getTrackedBy", "getVehicle", "getPassengers",
                                    "getFireTicks", "getThrower", "getOwner", "getType")]


def dig(block, *steps, tool="diamond_pickaxe[enchantments={efficiency:3}]"):
    """Bot a (with the tool) and b (stone axe, slowed) in survival, too far from the block at
    1 200 1 to pick up its drops."""
    return [survival(), survival("playerB"), "bh call playerA teleport -2.5,200,1.5",
            "bh call playerB teleport 5.5,200,-3.5", f"bh call world setType 1 200 1 {block}",
            f"con item replace entity pt00000 weapon.mainhand with {tool}",
            "con item replace entity pt00001 weapon.mainhand with stone_axe",
            "con effect give pt00001 mining_fatigue infinite 0", "wait 0.5", *steps]


def fell(*steps):
    """Bot a breaks an oak log with an iron axe."""
    return dig("OAK_LOG", *steps, "a !dig 1 200 1", "wait 0.7", "a !finish 1 200 1", "wait 0.5", tool="iron_axe")


SET_ON_ARRIVAL = ("setHealth 15", "setFoodLevel 17", "setSaturation 3", "setExhaustion 1", "setLevel 4", "setExp 0.5",
                  "setTotalExperience 77", "setFireTicks -5", "setRemainingAir 250", "setFreezeTicks 0",
                  "setAllowFlight true", "setFlying false", "setFlySpeed 0.2", "setWalkSpeed 0.3", "setNoDamageTicks 0",
                  "setArrowsInBody 2", "setPortalCooldown 500", "setAbsorptionAmount 0", "setGlowing true",
                  "setVelocity 0,0.4,0", "addPotionEffect #0")
# A world change of playerA: what a listener reads and writes in its events, and what is left after it.
CHANGE_EVENTS = ("PlayerTeleportEvent", "PlayerChangedWorldEvent", "PlayerQuitEvent", "PlayerDeathEvent", "PlayerRespawnEvent",
                 "PlayerPostRespawnEvent", "InventoryCloseEvent")
# A listener of the arrival also shows its place among the join and the change of world.
ARRIVAL_EVENTS = {"EntityAddToWorldEvent": ("PlayerJoinEvent", "EntityAddToWorldEvent")}
ON_ARRIVAL = ("event getEntity", "playerA getWorld", "playerA isOnline", "playerA isValid", "playerB getWorld")
GO_NETHER, GO_HOME = "bh call playerA teleport 0.5,200,0.5,world_nether", "bh call playerA teleport 0.5,200,0.5,world"
TO_NETHER_READY = ("con advancement grant pt00000 only minecraft:story/enter_the_nether", f"{NETHER} forceload add 0 0", "wait 1",
                   f"{NETHER} fill -1 199 -1 4 199 1 glass")
HOME_FROM_NETHER = ("bh policy clear", f"{NETHER} gamerule keep_inventory false", f"{NETHER} kill @e[type=item]", GO_HOME, "wait 1", f"{NETHER} forceload remove 0 0",
                    "con advancement revoke pt00000 only minecraft:story/enter_the_nether")
IN_CHANGE = ("playerA getHealth", "playerA getFoodLevel", "playerA getLevel", "playerInventory getContents", "dug getType",
             "playerA setFoodLevel 7", "playerA getFoodLevel", "playerInventory setItem 3 BREADx2", "playerInventory getItem 3")
AFTER_CHANGE = ("bh call playerA getWorld", "bh call playerA getFoodLevel", "bh call playerInventory getContents")
MOVED_VALUE_EVENTS = ("PlayerTeleportEvent", "PlayerChangedWorldEvent", "PlayerLevelChangeEvent", "PlayerVelocityEvent",
                      "PlayerInventorySlotChangeEvent", "EntityPotionEffectEvent", "FoodLevelChangeEvent",
                      "EntityEquipmentChangedEvent")
GOT_ON_ARRIVAL = [f"playerA {m}" for m in (
    "getHealth", "getFoodLevel", "getSaturation", "getExhaustion", "getLevel", "getExp", "getTotalExperience",
    "getRemainingAir", "getAllowFlight", "isFlying", "getFlySpeed", "getWalkSpeed", "getArrowsInBody", "isGlowing",
    "getGameMode", "getWorld")]

# What a listener removes and drops itself, a hopper and a hopper minecart below it with what they hold, and what lies on the ground after it.
GONE, PICKED_GONE, DROP = "@tag=bgone remove", "eentity remove", "world dropItem 4.5,201,-3.5"
HOPPERS = {"block": ("con setblock 0 200 -5 hopper{Items:[%s]}", "@tile:0,200,-5"),
           "cart": ('con summon hopper_minecart 0.5 200 -4.5 {Tags:["bhop"],NoGravity:1b,Items:[%s]}', "@taginv:bhop")}
# The blocks around 1 200 1: with glass there only the fire above it burns it.
BESIDE = ("0 200 1", "2 200 1", "1 200 0", "1 200 2")
OWN_MORE = "@tile=0,200,-5 addItem EMERALDx6"
ALMOST_FULL = ",".join(['{Slot:0b,id:"minecraft:emerald",count:61}', *('{Slot:%db,id:"minecraft:dirt",count:64}' % i for i in range(1, 5))])
NAMED = ',components:{"minecraft:custom_name":{text:"Kept",color:"red"},"minecraft:enchantments":{"minecraft:unbreaking":2}}'
FRAME = ("con setblock -4 202 -4 stone", 'con summon item_frame -4 202 -3 {Tags:["bgone"],Facing:3b,Item:{id:"minecraft:diamond",count:1}}', "wait 0.5")
UNHUNG = ("con setblock -4 202 -4 air", "wait 6")

def physics(name, before, *steps, wait="wait 0.5", also=(), after=()):
    """Every BlockPhysicsEvent of the steps, in order, with the blocks it names."""
    return {"name": f"physics-{name}", "events": ("BlockPhysicsEvent", *also),
            "steps": [*before, "bh trace BlockPhysicsEvent", *steps, wait, *QUIET_ITEM_KILL, *after]}


def blocks(*at):
    return [f"bh call @block:{p} getBlockData" for p in at]


def retract(name, front, *then, wait="wait 1", piston="sticky_piston"):
    """The event of a piston at 5 210 5 facing east that extends into the blocks and loses its power."""
    return {"name": f"piston-retract-{name}", "events": ("BlockPistonRetractEvent",),
            "steps": [f"con setblock 5 210 5 {piston}[facing=east]", *(f"con setblock {at} {block}" for at, block in front),
                      "con setblock 5 210 4 redstone_block", wait, *then, "con setblock 5 210 4 air", "wait 1",
                      *blocks("5,210,5", "6,210,5", "7,210,5"), "con fill 5 210 4 9 212 6 air", *QUIET_ITEM_KILL]}


# What a retracting piston pulls, and where Paper has no event for it.
RETRACTS = [
    retract("pull", [("6 210 5", "stone")]),
    retract("slime", [("6 210 5", "slime_block"), ("6 211 5", "stone"), ("6 210 6", "oak_planks")]),
    retract("nothing", []),
    retract("blocked", [], "con setblock 7 210 5 obsidian"),
    retract("glazed", [], "con setblock 7 210 5 white_glazed_terracotta"),
    retract("plain", [("6 210 5", "stone")], piston="piston"),
]


def dragon(name, *before):
    """A gold block and a chest in a hovering ender dragon: the phase without attacks, a sitting one breathes on the fixtures."""
    return {"name": f"dragon-blocks-{name}", "events": ("EntityExplodeEvent",),
            "steps": ["con setblock 5 216 5 gold_block", 'con setblock 6 216 5 chest{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',
                      "con setblock 5 216 6 obsidian", *before, "con summon ender_dragon 5.5 215 5.5 {Tags:[bdragon]}", "wait 0.5",
                      "bh policy clear", "con execute as @e[tag=bdragon] run data merge entity @s {NoAI:1b}",
                      *blocks("5,216,5", "6,216,5", "5,216,6"),
                      *(f'con execute if entity @e[type=item,nbt={{Item:{{id:"minecraft:{i}"}}}}] run say {i}' for i in ("gold_block", "chest", "stone")),
                      "con tp @e[tag=bdragon] 5 -500 5", "con kill @e[tag=bdragon]", "con fill 5 216 5 6 216 6 air", *QUIET_ITEM_KILL]}


# The blocks a dragon flies through: gone without drops, with the yield a plugin sets, or kept.
DRAGON_BLOCKS = [dragon("pass"), dragon("yield", "bh policy EntityExplodeEvent set:setYield:1")]


WIRES = ["con setblock 4 200 1 redstone_wire", "con setblock 5 200 1 redstone_wire", "con setblock 6 200 1 redstone_wire", "con setblock 7 200 1 redstone_lamp"]
CANCEL_AT = "bh policy BlockPhysicsEvent at:{}:call:cancel"
DROPPED = [f'con execute if entity @e[type=item,nbt={{Item:{{id:"minecraft:{i}",count:{n}}}}}] run say {i} {n}'
           for i in ("oak_fence", "redstone_lamp", "poppy", "oak_door", "stone", "redstone", "sunflower", "cobblestone") for n in (1, 2)]
# Where BlockPhysicsEvents fire: for the neighbours of a change and for the changed block itself.
PHYSICS = [
    physics("setblock", ["con setblock 5 200 5 redstone_lamp"], "con setblock 5 201 5 redstone_block"),
    physics("setblock-plain", [], "con setblock 5 201 5 stone", "con setblock 5 201 5 stone", "con setblock 5 201 5 air"),
    physics("fill", [], "con fill 5 201 5 6 201 5 stone"),
    physics("place", [give("STONEx4")], "a !use 1 199 1 1"),
    physics("place-cancelled", [give("STONEx4"), "bh policy BlockPlaceEvent cancel"], "a !use 1 199 1 1"),
    physics("place-lamp", ["con setblock 1 200 2 redstone_lamp", give("REDSTONE_BLOCKx4")], "a !use 1 199 1 1"),
    physics("place-wire", ["con setblock 1 200 2 redstone_wire", "con setblock 2 200 1 redstone_torch", give("REDSTONEx4")], "a !use 1 199 1 1"),
    physics("place-door", [give("OAK_DOORx4")], "a !use 1 199 1 1"),
    physics("place-container", [give("HOPPERx4"), "con setblock 1 200 2 comparator[facing=north]"], "a !use 1 199 1 1"),
    physics("dig", ["con setblock 1 200 1 stone", "con setblock 1 200 2 redstone_lamp"], "a !dig 1 200 1"),
    physics("dig-door", ["con setblock 1 200 1 oak_door[half=lower]", "con setblock 1 201 1 oak_door[half=upper]"], "a !dig 1 200 1"),
    physics("open-door", ["con setblock 1 200 1 oak_door[half=lower]", "con setblock 1 201 1 oak_door[half=upper]"], "a !use 1 200 1 1"),
    physics("lever", ["con setblock 1 200 1 lever[face=floor]", "con setblock 1 200 2 redstone_lamp"], "a !use 1 200 1 1"),
    physics("set-type", ["con setblock 5 200 5 redstone_lamp"], "bh call world setType 5 201 5 REDSTONE_BLOCK", "bh call world setType 5 201 5 REDSTONE_BLOCK"),
    physics("set-type-off", ["con setblock 5 200 5 redstone_lamp"], "bh call @block:5,201,5 setType REDSTONE_BLOCK false", "bh call @block:5,201,5 setType AIR true"),
    physics("fence", ["con setblock 5 200 5 oak_fence"], "con setblock 6 200 5 oak_fence"),
    physics("piston", ["con setblock 5 200 5 piston[facing=east]", "con setblock 6 200 5 stone"], "con setblock 5 201 5 redstone_block", wait="wait 1"),
    physics("piston-sticky", ["con setblock 5 200 5 sticky_piston[facing=east]", "con setblock 6 200 5 stone", "con setblock 5 200 4 redstone_block", "wait 1"],
            "con setblock 5 200 4 air", wait="wait 1"),
    physics("piston-destroys", ["con setblock 5 200 5 piston[facing=east]", "con setblock 6 200 5 stone", "con setblock 7 200 5 poppy"],
            "con setblock 5 201 5 redstone_block", wait="wait 1"),
    physics("water", ["con fill 4 200 4 7 200 6 stone", "con fill 5 200 5 6 200 5 air"], "con setblock 5 200 5 water", "wait 1", "con setblock 5 200 5 air", wait="wait 2"),
    physics("lava-water", ["con fill 4 200 4 8 200 6 stone", "con fill 5 200 5 7 200 5 air", "con setblock 7 200 5 lava"], "con setblock 5 200 5 water", wait="wait 2"),
    physics("wires", WIRES, "con setblock 3 200 1 redstone_block", "wait 0.5", "con setblock 3 200 1 air"),
    physics("wire-stairs", ["con setblock 5 200 5 stone", "con setblock 4 200 5 redstone_wire", "con setblock 5 201 5 redstone_wire", "con setblock 6 201 5 stone"],
            "con setblock 3 200 5 redstone_block", "wait 0.5", "con setblock 4 200 5 air"),
    physics("repeater", ["con setblock 4 200 1 repeater[facing=west]", "con setblock 5 200 1 redstone_wire", "con setblock 6 200 1 redstone_lamp"],
            "con setblock 3 200 1 redstone_block", "wait 0.5", "con setblock 3 200 1 air", wait="wait 1"),
    physics("torch", ["con setblock 5 200 5 stone", "con setblock 5 201 5 redstone_torch"], "con setblock 4 200 5 redstone_block", wait="wait 1"),
    physics("sand", [], "con setblock 5 202 5 sand", wait="wait 1.5"),
    physics("flower", ["con setblock 5 200 5 dirt", "con setblock 5 201 5 poppy"], "con setblock 5 200 5 stone", *DROPPED),
    physics("tall-flower", ["con setblock 5 200 5 dirt", "con setblock 5 201 5 sunflower[half=lower]", "con setblock 5 202 5 sunflower[half=upper]"],
            "con setblock 5 200 5 stone"),
    physics("tall-flower-dig", ["con setblock 1 199 1 dirt", "con setblock 1 200 1 sunflower[half=lower]", "con setblock 1 201 1 sunflower[half=upper]"],
            "a !dig 1 201 1"),
    physics("torch-support", ["con setblock 5 200 5 stone", "con setblock 5 201 5 torch"], "con setblock 5 200 5 air"),
    # A cancelled event: a neighbour does not react, a changed block leaves its neighbours' shapes alone.
    *(physics(f"cancel-{name}", before, CANCEL_AT.format(at), *steps, *DROPPED, *blocks(*look))
      for name, before, at, steps, look in (
          ("fence", ["con setblock 5 200 5 oak_fence"], "6,200,5", ["con setblock 6 200 5 oak_fence"], ("5,200,5", "6,200,5")),
          ("fence-support", ["con setblock 5 200 5 stone", "con setblock 5 201 5 torch"], "5,200,5", ["con setblock 5 200 5 air"], ("5,200,5", "5,201,5")),
          ("lamp", ["con setblock 5 200 5 redstone_lamp"], "5,200,5", ["con setblock 5 201 5 redstone_block"], ("5,200,5", "5,201,5")),
          ("wire", WIRES, "5,200,1", ["con setblock 3 200 1 redstone_block"], ("4,200,1", "5,200,1", "6,200,1", "7,200,1")),
          ("place", ["con setblock 1 200 2 oak_fence", give("OAK_FENCEx4")], "1,200,1", ["a !use 1 199 1 1"], ("1,200,1", "1,200,2")),
          ("door", [give("OAK_DOORx4")], "1,200,1", ["a !use 1 199 1 1"], ("1,200,1", "1,201,1")),
          ("flower", ["con setblock 5 200 5 dirt", "con setblock 5 201 5 poppy"], "5,201,5", ["con setblock 5 200 5 stone"], ("5,200,5", "5,201,5")),
          ("tall-flower-dig", ["con setblock 1 199 1 dirt", "con setblock 1 200 1 sunflower[half=lower]", "con setblock 1 201 1 sunflower[half=upper]"],
           "1,201,1", ["a !dig 1 201 1"], ("1,200,1", "1,201,1")))),
    # A listener that changes the block of the event in it.
    *(physics(f"own-{name}", [*NO_ONE_PICKS, *before], inside("BlockPhysicsEvent", f"@block={at} {call}", f"world getType {at.replace(',', ' ')}", at=at), *steps,
              *DROPPED, *blocks(*look), also=("BlockPlaceEvent",), after=PICKS_AGAIN)
      for name, before, at, call, steps, look in (
          ("break-lamp", ["con setblock 5 200 5 redstone_lamp"], "5,200,5", "breakNaturally", ["con setblock 5 201 5 redstone_block"], ("5,200,5", "5,201,5")),
          ("break-set", [], "5,200,5", "breakNaturally", ["con setblock 5 200 5 stone"], ("5,200,5",)),
          ("break-set-fence", ["con setblock 6 200 5 oak_fence"], "5,200,5", "breakNaturally", ["con setblock 5 200 5 oak_fence"], ("5,200,5", "6,200,5")),
          ("set-set", [], "5,200,5", "setType:DIRT", ["con setblock 5 200 5 stone"], ("5,200,5",)),
          ("break-place", [survival(), give("STONEx4")], "1,200,1", "breakNaturally", ["a !use 1 199 1 1"], ("1,200,1",)),
          ("break-door", [survival(), give("OAK_DOORx4")], "1,200,1", "breakNaturally", ["a !use 1 199 1 1"], ("1,200,1", "1,201,1")),
          ("break-wire", WIRES, "5,200,1", "breakNaturally", ["con setblock 3 200 1 redstone_block"], ("4,200,1", "5,200,1", "6,200,1", "7,200,1")),
          ("break-flower", ["con setblock 5 200 5 dirt", "con setblock 5 201 5 poppy"], "5,201,5", "breakNaturally", ["con setblock 5 200 5 stone"],
           ("5,200,5", "5,201,5")),
          ("break-torch", ["con setblock 5 200 5 redstone_block", "con setblock 5 200 4 redstone_wire"], "5,200,4", "breakNaturally", ["con setblock 5 200 5 air"],
           ("5,200,4",)),
          ("break-door-half", ["con setblock 5 200 5 oak_door[half=lower]", "con setblock 5 201 5 oak_door[half=upper]"], "5,200,5", "breakNaturally",
           ["con setblock 5 200 4 redstone_block"], ("5,200,5", "5,201,5")))),
]

# Why an entity left the world, by itself: below it, above it, too old, in Peaceful.
REMOVED = (
    *(("void-" + kind, f"{kind} 8.5 -150 8.5 {data}", 1) for kind, data in (
        ("item", "{Item:{id:stone}}"), ("experience_orb", ""), ("arrow", ""), ("spectral_arrow", ""), ("trident", ""), ("snowball", ""),
        ("egg", ""), ("ender_pearl", ""), ("experience_bottle", ""), ("splash_potion", ""), ("fireball", ""), ("small_fireball", ""),
        ("dragon_fireball", ""), ("wither_skull", ""), ("wind_charge", ""), ("breeze_wind_charge", ""), ("shulker_bullet", ""), ("llama_spit", ""),
        ("firework_rocket", "{LifeTime:900}"), ("eye_of_ender", ""), ("tnt", "{fuse:900s}"), ("falling_block", '{BlockState:"stone",Time:1}'),
        ("minecart", ""), ("chest_minecart", ""), ("tnt_minecart", ""), ("oak_boat", ""), ("oak_chest_boat", ""), ("armor_stand", ""),
        ("end_crystal", ""), ("area_effect_cloud", "{Duration:900}"), ("evoker_fangs", "{Warmup:900}"), ("lightning_bolt", ""),
        ("item_frame", "{Facing:1b,Fixed:1b}"), ("leash_knot", ""), ("marker", ""), ("interaction", ""), ("item_display", ""), ("cushion", ""))),
    ("above-falling_block", 'falling_block 8.5 400 8.5 {BlockState:"stone",Time:99,NoGravity:1b}', 1),
    ("above-wind_charge", "wind_charge 8.5 400 8.5", 1), ("above-breeze_wind_charge", "breeze_wind_charge 8.5 400 8.5", 1),
    ("above-snowball", "snowball 8.5 2100 8.5", 1), ("above-fireball", "fireball 8.5 2100 8.5", 1),
    ("old-item", "item 8.5 204 8.5 {Item:{id:stone},Age:5990s,NoGravity:1b}", 1), ("old-experience_orb", "experience_orb 8.5 230 8.5 {Age:5990s,NoGravity:1b}", 1),
    ("old-arrow", "arrow 8.5 200 8.5 {life:1195s,Motion:[0.0,-0.5,0.0]}", 2), ("old-trident", "trident 8.5 200 8.5 {life:1195s,Motion:[0.0,-0.5,0.0]}", 2),
    ("old-falling_block", 'falling_block 8.5 230 8.5 {BlockState:"stone",Time:598,NoGravity:1b}', 1),
    ("old-falling_block-item", 'falling_block 8.5 230 8.5 {BlockState:"stone",Time:598,NoGravity:1b,DropItem:0b}', 1),
    ("old-area_effect_cloud", "area_effect_cloud 8.5 204 8.5 {Duration:5,WaitTime:0}", 1), ("old-evoker_fangs", "evoker_fangs 8.5 200 8.5 {Warmup:0}", 3),
    ("old-eye_of_ender", "eye_of_ender 8.5 204 8.5", 6), ("old-firework_rocket", "firework_rocket 8.5 204 8.5 {LifeTime:3,Life:0}", 1),
    ("old-endermite", "endermite 8.5 200 8.5 {Lifetime:2395,Silent:1b}", 1), ("old-lightning_bolt", "lightning_bolt 8.5 230 8.5", 2),
    ("old-trader", "wandering_trader 8.5 200 8.5 {DespawnDelay:3,NoAI:1b,Silent:1b}", 1), ("old-trader_llama", "trader_llama 8.5 200 8.5 {DespawnDelay:3,Silent:1b}", 1),
    ("lost-leash_knot", "leash_knot 8.5 230 8.5", 6), ("lost-painting", "painting 8.5 230 8.5 {facing:0b}", 6),
    ("lost-item_frame", "item_frame 8.5 230 8.5 {Facing:3b}", 6),
    ("spit-in-water", "llama_spit 6.5 200.5 6.5", 1),
    *((f"{kind}-in-water", f"{kind} 6.5 200.5 6.5 {data}", 1) for kind, data in (
        ("fireball", ""), ("small_fireball", ""), ("dragon_fireball", ""), ("wither_skull", ""), ("wind_charge", ""), ("shulker_bullet", ""))),
    # It lives 80 ticks: well before its end.
    ("eye_of_ender-in-water", "eye_of_ender 6.5 200.5 6.5", 0.5),
    ("spit-in-stone", "llama_spit 6.5 199.5 6.5", 1),
    ("ominous-spawner", "ominous_item_spawner 8.5 204 8.5 {spawn_item_after_ticks:3l,item:{id:stone}}", 1),
)
PEACEFUL = ("zombie", "skeleton", "slime", "ghast", "shulker", "shulker_bullet", "wither", "piglin", "hoglin", "warden", "creeper", "vex",
            "zombie_villager", "evoker", "phantom", "pig")
LIFE = ("hasLimitedLifetime", "getLimitedLifetimeTicks")
VEX_CALLS = (("setLimitedLifetimeTicks 500", "setLimitedLifetime true", "setLimitedLifetime false", "setLimitedLifetime true"),
             ("setLifeTicks 300", "setLimitedLifetime false", "setLimitedLifetimeTicks 700", "setLimitedLifetime true"),
             ("setLifeTicks -5", "setLimitedLifetime true"), ("setLimitedLifetime true", "setLifeTicks 0", "setLimitedLifetimeTicks -3"))
VEX_LIFE = "con data get entity @e[tag=bvex,limit=1] life_ticks"
WEAK = 'active_effects:[{id:"minecraft:weakness",duration:9000,amplifier:0}]'
BULLET = ("getTarget", "getCurrentMovementDirection", "getTargetDelta")
MOB_DETAILS = [
    *[{"name": f"removed-by-{name}", "distinct": True, "events": ("EntityRemoveEvent",), "steps": [
        "bh call playerA setGameMode CREATIVE", *(["con setblock 6 200 6 water"] if "water" in name else []),
        "con summon " + (summon.replace("{", '{Tags:["bold"],', 1) if "{" in summon else summon + ' {Tags:["bold"]}'), f"wait {wait}",
        "con execute if entity @e[tag=bold] run say still there", "con kill @e[tag=bold]", *(["con setblock 6 200 6 air"] if "water" in name else []), *QUIET_ITEM_KILL]}
      for name, summon, wait in REMOVED],
    *[{"name": f"removed-by-peaceful-{kind}", "distinct": True, "events": ("EntityRemoveEvent",), "steps": [
        "bh call playerA setGameMode CREATIVE", "bh call playerA setSaturation 20", "bh call playerB setSaturation 20", "con difficulty normal",
        f'con summon {kind} 8.5 204 8.5 {{Tags:["bold"],NoAI:1b,NoGravity:1b,Silent:1b,PersistenceRequired:1b}}', "wait 0.3", "con difficulty peaceful", "wait 0.5",
        "con execute if entity @e[tag=bold] run say still there", "con kill @e[tag=bold]", "con difficulty normal", *QUIET_ITEM_KILL]} for kind in PEACEFUL],
    # One of them turns into a statue and stands in the way of the others.
    {"name": "removed-by-statue", "distinct": True, "events": ("EntityRemoveEvent", "EntityRemoveFromWorldEvent", "EntityChangeBlockEvent"), "steps": [
        "bh call playerA setGameMode CREATIVE", *(['con summon copper_golem 8.5 204 8.5 {Tags:["bold"],NoAI:1b,NoGravity:1b,Silent:1b,'
                                                   'weather_state:"oxidized",next_weather_age:0L}'] * 40),
        "wait 2.5", "con execute if block 8 204 8 oxidized_copper_golem_statue run say a statue",
        "con kill @e[tag=bold]", "con setblock 8 204 8 air", *QUIET_ITEM_KILL]},
    *[{"name": f"vex-life-{i}-{how}", "events": ("EntityRemoveEvent", "EntityDamageEvent"), "steps": [
        "bh call playerA setGameMode CREATIVE", f'con summon vex 8.5 204 8.5 {{Tags:["bvex"],NoAI:1b,Silent:1b{data}}}', "wait 0.2",
        "bh seq " + ";".join(f"@tag:bvex {c}" for c in ("hasLimitedLifetime", *(x for call in calls for x in (call, *LIFE)))), "wait 0.3",
        "bh call @tag:bvex hasLimitedLifetime", "con execute if entity @e[tag=bvex] run say alive", "con kill @e[tag=bvex]"]}
      for i, calls in enumerate(VEX_CALLS) for how, data in (("none", ""), ("limited", ",life_ticks:2000")) if (i, how) != (3, "limited")],
    # The time left stands still while the lifetime is off.
    {"name": "vex-life-keeps", "events": ("EntityRemoveEvent", "EntityDamageEvent"), "steps": [
        "bh call playerA setGameMode CREATIVE", 'con summon vex 8.5 204 8.5 {Tags:["bvex"],NoAI:1b,Silent:1b}', "wait 0.2",
        "bh seq @tag:bvex setLifeTicks 700;@tag:bvex setLimitedLifetime false", "wait 0.5", "bh call @tag:bvex getLimitedLifetimeTicks", VEX_LIFE,
        "bh seq @tag:bvex setLimitedLifetime true;@tag:bvex getLimitedLifetimeTicks", "bh call @tag:bvex setLimitedLifetime false",
        "con data merge entity @e[tag=bvex,limit=1] {Silent:1b}", "bh call @tag:bvex hasLimitedLifetime", "con kill @e[tag=bvex]"]},
    *[{"name": f"cure-loaded-{name}", "events": ("EntityPotionEffectEvent", "EntityTransformEvent"), "steps": [
        "bh call playerA setGameMode CREATIVE", f"con difficulty {level}",
        f'con summon zombie_villager 8.5 200 8.5 {{Tags:["bcure"],NoAI:1b,Silent:1b,PersistenceRequired:1b,{data}}}',
        "bh call @tag:bcure isConverting", "bh call @tag:bcure hasPotionEffect STRENGTH", "bh call @tag:bcure hasPotionEffect WEAKNESS",
        "con execute as @e[tag=bcure] run attribute @s attack_damage get", *more, "con kill @e[tag=bcure]", "con difficulty normal", *QUIET_ITEM_KILL]}
      for name, level, data, more in (
          ("plain", "normal", "ConversionTime:9000", ()), ("easy", "easy", "ConversionTime:9000", ()), ("hard", "hard", "ConversionTime:9000", ()),
          ("weak", "normal", "ConversionTime:9000," + WEAK, ()), ("none", "normal", "ConversionTime:-1," + WEAK, ()),
          ("strong", "normal", 'ConversionTime:900,active_effects:[{id:"minecraft:strength",duration:9000,amplifier:0}]', ()),
          ("merge", "normal", WEAK, ("con data merge entity @e[tag=bcure,limit=1] {ConversionTime:8000}", "bh call @tag:bcure isConverting",
                                     "bh call @tag:bcure hasPotionEffect STRENGTH", "bh call @tag:bcure hasPotionEffect WEAKNESS",
                                     "con data merge entity @e[tag=bcure,limit=1] {ConversionTime:-1}", "bh call @tag:bcure isConverting",
                                     "bh call @tag:bcure hasPotionEffect STRENGTH")),
          ("api", "normal", WEAK, ("bh call @tag:bcure setConversionTime 7000", "bh call @tag:bcure hasPotionEffect STRENGTH",
                                   "bh call @tag:bcure hasPotionEffect WEAKNESS", "bh call @tag:bcure setConversionTime -1",
                                   "bh call @tag:bcure isConverting", "bh call @tag:bcure hasPotionEffect STRENGTH")))],
    # A converting one whose chunk was saved and loaded again.
    {"name": "cure-reload", "events": ("EntityPotionEffectEvent",), "steps": [
        "bh call playerA setGameMode CREATIVE", "con forceload add 3200 3200", "wait 1",
        'con summon zombie_villager 3200.5 230 3200.5 {Tags:["bcure"],NoAI:1b,NoGravity:1b,Silent:1b,PersistenceRequired:1b,ConversionTime:9000}', "wait 0.5",
        "con forceload remove 3200 3200", "wait 3", "con execute unless entity @e[tag=bcure] run say unloaded", "con forceload add 3200 3200", "wait 1.5",
        "bh call @tag:bcure isConverting", "bh call @tag:bcure hasPotionEffect STRENGTH", "con kill @e[tag=bcure]", "con forceload remove 3200 3200"]},
    # The target straight ahead leaves one direction to choose from; none means down, too close to choose.
    *[{"name": f"bullet-target-{name}", "steps": [
        "bh call playerA setGameMode CREATIVE", f'con summon item_display {target} {{Tags:["baim"]}}',
        'con summon shulker_bullet 8.5 230.5 8.5 {Tags:["bshot"],NoGravity:1b,Dir:0,Steps:7,TXD:0.1d}',
        "bh seq " + ";".join(f"@tag:bshot {c}" for c in ("getFlightSteps", *BULLET, "setTarget @tag:baim", *BULLET, "setTarget null", *BULLET)),
        "con kill @e[tag=bshot]", "con kill @e[tag=baim]"]}
      for name, target in (("south", "8.5 230.5 18.5"), ("north", "8.5 230.5 -1.5"), ("up", "8.5 240.5 8.5"), ("down", "8.5 220.5 8.5"), ("near", "8.5 230.5 9.5"))],
]

SCENARIOS = [
    # ---------------------------------------------------------------- chat and commands
    {"name": "chat", "steps": ["a hello world", "b second message"]},
    {"name": "chat-cancel", "steps": ["bh policy AsyncChatEvent cancel", "a hello cancelled"]},
    {"name": "chat-modify", "steps": ["bh policy AsyncChatEvent set:message:3", "a hello modified"]},
    {"name": "chat-legacy-cancel", "steps": ["bh policy AsyncPlayerChatEvent cancel", "a hello legacy"]},
    {"name": "command-plugin", "steps": ["a /bcmd one two", "a /bcmdalias x", "a /bcmd usage", "b /bcmd"]},
    {"name": "command-unknown", "steps": ["a /nosuchcommand", "b /nosuchcommand arg"]},
    {"name": "command-vanilla", "steps": ["a /me waves", "a /tp pt00000 1.5 200 1.5", "b /gamemode survival"]},
    # A plugin's command line in the player's name goes through the same event as one the player typed.
    {"name": "command-api", "events": ("PlayerCommandPreprocessEvent",), "steps": [
        "bh call playerA chat /bcmd", "wait 0.5", "bh policy PlayerCommandPreprocessEvent cancel",
        "bh call playerA chat /bcmd", "wait 0.5"]},
    {"name": "command-cancel", "steps": ["bh policy PlayerCommandPreprocessEvent cancel", "a /bcmd x", "a /me hi"]},
    {"name": "command-console", "steps": ["con say from console", "con bcmd console", "con nosuchcommand"]},
    {"name": "command-console-cancel", "steps": ["bh policy ServerCommandEvent cancel", "con say cancelled"]},
    # ---------------------------------------------------------------- plugin world generators
    {"name": "generator-switches", "steps": ["bh genworld plots 914 6", "bh genworld void 914 2",
                                             "bh genworld terrain 914 2", "bh genworld flat 914 2",
                                             "bh genworld desert 914 4", "bh genworld nether 914 2",
                                             "bh genworld netherflat 914 2", "bh genworld endflat 914 2"]},
    # ---------------------------------------------------------------- blocks
    # Enclosed: a chorus plant replaces its first block and answers true, another tree does not grow.
    {"name": "generate-tree", "steps": ["con fill 4 200 4 6 203 6 stone", "bh call world generateTree 5.5,201,5.5 CHORUS_PLANT",
                                        "bh call world generateTree 5.5,202,5.5 TREE"]},
    # In a chunk nobody loaded yet: the tree loads it and those around it.
    {"name": "generate-tree-unloaded", "events": [], "steps": ["bh call world generateTree 2008.5,201,2008.5 TREE"]},
    {"name": "place", "steps": [give("STONEx16"), "a !slot 0", "a !use 1 199 1 1", "a !use 1 200 1 1"]},
    {"name": "place-cancel", "steps": [give("STONEx16"), "bh policy BlockPlaceEvent cancel", "a !use 1 199 1 1"]},
    {"name": "place-survival", "steps": [survival(), give("OAK_LOGx4"), "a !use 1 199 1 1", "a !use -1 199 1 2"]},
    {"name": "place-inside-player", "steps": [give("STONEx4"), "a !use 0 199 0 1"]},
    {"name": "place-canbuild", "steps": [give("STONEx4"), "bh policy BlockCanBuildEvent set:setBuildable:1",
                                         "a !use 1 199 1 1"]},
    {"name": "break-creative", "steps": ["bh call world setType 1 200 1 STONE", "a !dig 1 200 1"]},
    {"name": "break-cancel", "steps": ["bh call world setType 1 200 1 STONE", "bh policy BlockBreakEvent cancel",
                                       "a !dig 1 200 1"]},
    {"name": "break-survival", "steps": [*NO_ONE_PICKS, survival(), "bh call world setType 1 200 1 DIRT", "a !dig 1 200 1",
                                         "wait 1.5", "a !finish 1 200 1", "wait 2", *QUIET_ITEM_KILL, *PICKS_AGAIN]},
    {"name": "break-survival-nodrops", "steps": [survival(), "bh call world setType 1 200 1 DIRT",
                                                 "bh policy BlockBreakEvent set:setDropItems:1", "a !dig 1 200 1",
                                                 "wait 1.5", "a !finish 1 200 1", "wait 2"]},
    {"name": "break-survival-exp", "steps": [*NO_ONE_PICKS, survival(), "bh call world setType 1 200 1 STONE",
                                             "bh policy BlockBreakEvent set:setExpToDrop:3", give("DIAMOND_PICKAXE"),
                                             "a !dig 1 200 1", "wait 1", "a !finish 1 200 1", "wait 2", *QUIET_ITEM_KILL, *PICKS_AGAIN]},
    {"name": "damage-block", "steps": [survival(), "bh call world setType 1 200 1 STONE", "a !dig 1 200 1",
                                       "a !dig 1 200 1"]},
    # The acting player's data is out of its world in these events: calls that need it answer all the same.
    {"name": "dig-reads-damage", "steps": dig("STONE", inside("BlockDamageEvent", *DIG_READS), "a !dig 1 200 1")},
    {"name": "dig-reads-damage-changed", "steps": dig(
        "STONE", "con effect give pt00000 haste infinite 1",
        "con attribute pt00000 block_break_speed modifier add behave:dig -0.5 add_value",
        inside("BlockDamageEvent", *DIG_READS, "playerInventory setItem 0 IRON_PICKAXE", "dug getBreakSpeed @playerA"),
        "a !dig 1 200 1", "con attribute pt00000 block_break_speed modifier remove behave:dig")},
    {"name": "dig-reads-interact", "steps": dig("STONE", inside("PlayerInteractEvent", *DIG_READS), "a !dig 1 200 1")},
    {"name": "dig-reads-progress", "steps": dig(
        "OBSIDIAN", inside("BlockBreakProgressUpdateEvent", *DIG_READS), "a !dig 1 200 1", "wait 2")},
    {"name": "dig-reads-break", "steps": fell(
        inside("BlockBreakEvent", *DIG_READS), inside("BlockDropItemEvent", *DIG_READS),
        inside("PlayerItemDamageEvent", *DIG_READS))},
    # The items of a block drop event are entities that join the world after it, as the handlers left them.
    {"name": "drops-changed", "steps": fell(inside(
        "BlockDropItemEvent", *DROP_READS, "drop setGlowing true", "drop setPickupDelay 200", "drop setCustomName named",
        "drop setItemStack OAK_LOGx3", *DROP_READS)) + ["bh call drop isValid", *(
            f"bh call {r}" for r in DROP_READS if "PickupDelay" not in r)]},
    {"name": "drops-removed", "steps": fell(inside("BlockDropItemEvent", "drop remove", "drop isValid", "drop isDead")) + [
        "bh call drop isValid"]},
    {"name": "drops-cleared", "steps": fell(inside("BlockDropItemEvent", "drops clear", "drop isValid")) + [
        "bh call drop isValid"]},
    {"name": "drops-cancelled", "steps": fell(inside("BlockDropItemEvent", "cancel")) + ["bh call drop isValid"]},
    # Finished too early: the server breaks the block in the player's own tick.
    {"name": "dig-reads-break-delayed", "steps": dig(
        "OAK_LOG", inside("BlockBreakEvent", *DIG_READS), "a !dig 1 200 1", "a !finish 1 200 1", "wait 0.8", tool="iron_axe")},
    {"name": "dig-reads-place", "steps": dig(
        "STONE", give("STONEx4"), inside("BlockPlaceEvent", *DIG_READS), "a !use -1 199 1 1")},
    {"name": "dig-reads-click", "steps": dig(
        "STONE", "bh call playerA openInventory @inventory", "wait 1",
        inside("InventoryClickEvent", *DIG_READS), "a !click 0", "a !close")},
    # A block of another world than the players'.
    {"name": "dig-reads-other-world", "steps": dig(
        "STONE", "con execute in minecraft:the_nether run forceload add 0 0",
        "con execute in minecraft:the_nether run setblock 0 120 0 stone",
        inside("BlockDamageEvent", "far getBreakSpeed @playerA", "far getBreakSpeed @playerB",
               "far getDrops DIAMOND_PICKAXE @playerA"), "a !dig 1 200 1",
        "con execute in minecraft:the_nether run setblock 0 120 0 air",
        "con execute in minecraft:the_nether run forceload remove 0 0")},
    # Calls that break blocks inside the events: every block drops once.
    {"name": "dig-breaks-other", "steps": ["con setblock 1 200 -3 oak_log"] + fell(
        inside("BlockBreakEvent", "playerA breakBlock @dug2"))},
    {"name": "dig-breaks-own-naturally", "steps": fell(inside("BlockBreakEvent", "dug breakNaturally IRON_AXE"))},
    {"name": "dig-breaks-own-in-damage", "steps": fell(inside("BlockDamageEvent", "playerA breakBlock @dug"))},
    {"name": "dig-breaks-own-in-break", "steps": fell(inside("BlockBreakEvent", "playerA breakBlock @dug"))},
    {"name": "dig-breaks-by-other-player", "steps": fell(inside("BlockDamageEvent", "playerB breakBlock @dug"))},
    {"name": "dig-breaks-by-other-player-in-break", "steps": fell(
        inside("BlockBreakEvent", "playerB breakBlock @dug"))},
    {"name": "ignite", "steps": [give("FLINT_AND_STEEL"), "a !use 1 199 1 1", "wait 1"]},
    {"name": "ignite-cancel", "steps": [give("FLINT_AND_STEEL"), "bh policy BlockIgniteEvent cancel",
                                        "a !use 1 199 1 1"]},
    {"name": "bucket-empty", "steps": [give("WATER_BUCKET"), "a !use 1 199 1 1", "wait 1"]},
    {"name": "bucket-empty-cancel", "steps": [give("LAVA_BUCKET"), "bh policy PlayerBucketEmptyEvent cancel",
                                              "a !use 1 199 1 1"]},
    # The source block right in front of the bot's eyes: a click into the air fills the bucket.
    {"name": "bucket-fill", "steps": ["con setblock 0 201 1 water", give("BUCKET"), "a !useitem", "wait 1"]},
    {"name": "lever", "steps": ["con setblock -6 200 -6 lever[face=floor]", "con setblock -6 200 -5 redstone_lamp",
                                "a !use -6 200 -6 1", "wait 1", "a !use -6 200 -6 1"]},
    {"name": "piston", "steps": ["con setblock -6 200 4 piston[facing=up]", "con setblock -6 201 4 stone",
                                 "con setblock -5 200 4 redstone_block", "wait 1", "con setblock -5 200 4 air",
                                 "wait 1"]},
    {"name": "falling-block", "steps": ["con setblock 6 204 6 sand", "wait 3"]},
    {"name": "coral-fade", "steps": [give("TUBE_CORAL_BLOCK"), "a !use 1 199 1 1", "wait 6"]},
    {"name": "inside-plate", "steps": ["con setblock 0 200 0 stone_pressure_plate", "wait 1"]},
    {"name": "plate-mob", "steps": ["con setblock -4 200 -4 stone_pressure_plate", "wait 1"]},
    {"name": "bat-wake", "steps": ["con setblock 1 202 -2 stone", "con summon bat 1.5 201 -1.5 {BatFlags:1b}",
                                   "wait 1"]},
    {"name": "pig-collide", "steps": ["con setblock -2 200 3 stone",
                                      "con summon pig -3.5 200 3.5 {Motion:[0.8d,0.0d,0.0d]}", "wait 0.5"]},
    {"name": "fluid", "steps": ["con setblock 6 200 -2 water", "wait 3"]},
    {"name": "grow-cane", "steps": ["con setblock 0 200 0 sugar_cane[age=15]", "bh call air randomTick"]},
    {"name": "spread-grass", "steps": ["con setblock 0 199 0 grass_block", "con fill -1 199 -1 1 199 1 dirt replace smooth_stone",
                                       "bh call floor randomTick", "bh call floor randomTick", "bh call floor randomTick",
                                       "bh call floor randomTick", "bh call floor randomTick", "bh call floor randomTick"]},
    {"name": "slime", "steps": ["con summon slime 1.5 200 -1.5 {Size:0}", "wait 2"]},
    {"name": "sign-open", "steps": ["a !use -2 200 2 3", "wait 1"]},
    {"name": "air-regen", "steps": ["bh call pig setRemainingAir 296", "bh call zombie setRemainingAir 296",
                                    "bh call playerA setRemainingAir 296", "wait 1"]},
    {"name": "riptide-api", "steps": ["con summon zombie 0.5 200 0.5 {NoAI:1b}",
                                      "bh call playerA startRiptideAttack 20 1.0 TRIDENTx1", "wait 1"]},
    {"name": "arrow-body-api", "steps": ["bh call playerA setArrowsInBody 32 false", "bh call pig setArrowsInBody 31 false",
                                         "wait 0.5", "bh call playerA setArrowsInBody 0 false",
                                         "bh call pig setArrowsInBody 0 false"]},
    {"name": "arrow-body-hit", "steps": ["con summon arrow -3.5 200.5 -1.5 {Motion:[0.0d,0.0d,-1.5d]}", "wait 1",
                                         "bh call pig setArrowsInBody 0 false"]},
    {"name": "pose-riptide-api", "steps": ["bh call playerA setRiptiding true", "wait 0.5",
                                           "bh call playerA setRiptiding false", "wait 0.5"]},
    {"name": "pose-swim-api", "steps": ["bh call playerA setSwimming true", "wait 0.5"]},
    {"name": "craft-grid-api", "steps": ["bh call view setItem 1 OAK_LOGx1", "wait 1", "bh call view setItem 1 null",
                                         "wait 1"]},
    {"name": "api-block-settype", "steps": ["bh call air setType STONE", "bh call air setType CHEST true",
                                            "bh call air breakNaturally", "bh call floor getDrops"]},
    # ---------------------------------------------------------------- items and inventories
    {"name": "drop", "steps": [give("STONEx10"), "a !drop", "a !drop all", "wait 1"]},
    {"name": "drop-cancel", "steps": [give("STONEx10"), "bh policy PlayerDropItemEvent cancel", "a !drop", "wait 1"]},
    {"name": "swap-hands", "steps": [give("DIAMOND_SWORD"), "a !swap", "a !swap"]},
    {"name": "swap-hands-cancel", "steps": [give("DIAMOND_SWORD"), "bh policy PlayerSwapHandItemsEvent cancel",
                                            "a !swap"]},
    {"name": "held-slot", "steps": ["a !slot 4", "a !slot 8", "a !slot 0"]},
    {"name": "held-slot-cancel", "steps": ["bh policy PlayerItemHeldEvent cancel", "a !slot 4"]},
    {"name": "chest-open", "steps": ["a !use 2 200 2 1", "wait 1", "a !click 0", "a !click 40", "a !close"]},
    # Workstations a player opens by a click (the prepare events of their result slot).
    {"name": "station-open", "steps": ["con setblock 1 200 1 anvil", "a !use 1 200 1 1", "wait 1", "a !close",
                                       "con setblock 1 200 1 smithing_table", "a !use 1 200 1 1", "wait 1", "a !close",
                                       "con setblock 1 200 1 stonecutter", "a !use 1 200 1 1", "wait 1", "a !close",
                                       "con setblock 1 200 1 grindstone[face=floor]", "a !use 1 200 1 1", "wait 1", "a !close",
                                       "con setblock 1 200 1 cartography_table", "a !use 1 200 1 1", "wait 1", "a !close",
                                       "con setblock 1 200 1 loom", "a !use 1 200 1 1", "wait 1", "a !close"]},
    # A plugin opens menus for a player who just died: each is open, and gives way to the next one without its
    # close event.
    *[{"name": f"menus-dead-{name}", "events": MENU_EVENTS, "steps": [survival(), inside("ServerCommandEvent", "playerA setHealth 0", *[
        c for m in menus for c in (f"playerA {m}", "playerA getOpenInventory")]), "con say dies", "wait 1",
        "bh call playerA getOpenInventory"]}
      for name, menus in (
          ("stations", ("openWorkbench null true", "openAnvil null true", "openInventory @inventory", "openInventory @chestInventory",
                        "closeInventory")),
          ("trade", ("openMerchant @merchant true", "openWorkbench null true", "openMerchant @merchant true", "closeInventory",
                     "openInventory @inventory")))],
    # A plugin opens or closes a menu inside an event of the player: it is open at once, the stacks of the old one went
    # back, and a click moves nothing any more. A menu opened inside a close closes with it.
    *({"name": f"menus-in-{name}", "events": MENU_EVENTS + (event,), "steps": [
        survival(), "con setblock 1 200 1 barrel", "bh call playerInventory clear", give("GOLD_INGOTx5"), give("DIRTx3", 9), "wait 0.3",
        *before, inside(event, *(c for call in calls for c in (
            f"playerA {call}", "playerA getOpenInventory", "playerA getItemOnCursor", "playerInventory getContents"))),
        action, "wait 0.5", "bh call playerA getOpenInventory", "bh call playerA getItemOnCursor", "bh call playerInventory getContents",
        "a !close", "wait 0.3", "bh call playerInventory getContents", "bh call playerInventory clear", "con setblock 1 200 1 air"]}
      for where, before, click in (("block", ("a !use 1 200 1 1", "wait 0.5", "a !click 54", "wait 0.3"), "a !click 27"),
                                   ("own", ("a !click 36", "wait 0.3"), "a !click 9"))
      for how, calls in (("open", ("openInventory @chestInventory",)), ("close", ("closeInventory",)),
                         ("twice", ("openInventory @inventory", "openInventory @chestInventory")))
      for name, event, action in ((f"click-{where}-{how}", "InventoryClickEvent", click),
                                  (f"close-{where}-{how}", "InventoryCloseEvent", "a !close"))),
    # In a drag and in the opening of another menu the new one opens after the event (behave-known.txt says why).
    {"name": "menus-in-drag", "events": MENU_EVENTS + ("InventoryDragEvent",), "steps": [
        survival(), "bh call playerInventory clear", give("GOLD_INGOTx5"), "wait 0.3", "a !click 36", "wait 0.3",
        inside("InventoryDragEvent", "playerA openInventory @chestInventory", "playerA getOpenInventory"), "a !drag 9 10", "wait 0.5",
        "bh call playerA getOpenInventory", "a !close", "wait 0.3", "bh call playerInventory getContents", "bh call playerInventory clear"]},
    {"name": "menus-in-open", "events": MENU_EVENTS, "steps": [
        survival(), "con setblock 1 200 1 barrel", "wait 0.3",
        inside("InventoryOpenEvent", "playerA openInventory @chestInventory", "playerA getOpenInventory"), "a !use 1 200 1 1",
        "wait 0.5", "bh call playerA getOpenInventory", "a !close", "wait 0.3", "con setblock 1 200 1 air"]},
    # Why an open menu closes: its player dies, its block goes, its player moves away or opens another block's.
    {"name": "menus-close-death", "events": MENU_EVENTS, "steps": [
        survival(), "bh call playerA openInventory @inventory", "wait 0.5", "bh call playerA setHealth 0", "wait 1"]},
    {"name": "menus-close-death-block", "events": MENU_EVENTS, "steps": [
        survival(), "a !use 2 200 2 1", "wait 0.5", "bh call playerA setHealth 0", "wait 1"]},
    {"name": "menus-close-gone", "events": MENU_EVENTS, "steps": [
        "con setblock 1 200 1 barrel", "a !use 1 200 1 1", "wait 0.5", "con setblock 1 200 1 air", "wait 0.5",
        "con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5", "con tp pt00000 12 200 12", "wait 0.5"]},
    # A player who leaves with a menu open: a plugin's, a block's, a workstation, its own.
    {"name": "menus-close-quit", "events": MENU_EVENTS + ("PlayerQuitEvent",), "steps": [
        s for first in ((f"bh call {OPEN_MENU}",), ("a !use 2 200 2 1",), ("bh call playerA openWorkbench null true",), ())
        for s in (give("STONEx5"), *first, "wait 0.5", *LEAVE)]
        + [f"bh call {OPEN_MENU}", "wait 0.5", "bh call playerA kickPlayer bye", "wait 0.5", *LEAVE]},
    # `setHealth(0)` of the acting player: it is dead and its items lie there before the event is over.
    *({"name": f"dies-inside-{how}", "events": ("PlayerDeathEvent", "InventoryCloseEvent", event), "steps": [
        "bh call playerA setCanPickupItems false",
        survival(), "bh call playerB teleport 0.5,120,0.5,world_nether", "con kill @e[type=item]", "bh call playerInventory clear",
        give("GOLD_INGOTx5", 3), *first, "wait 0.5",
        inside(event, "playerA setHealth 0", "playerA isDead", "playerInventory getItem 3", *more,
               # not the damage of the world's own mobs, which comes first by chance
               at="pt00000" if how == "damage" else None), does, "wait 1", "bh death count",
        "con kill @e[type=item]", "bh call playerInventory clear",
        "bh call playerA setCanPickupItems true"]}
      for how, event, first, does, more in (
        ("sneak", "PlayerToggleSneakEvent", (), "a !sneak", ()), ("held", "PlayerItemHeldEvent", (), "a !slot 4", ("cancel",)),
        ("click", "InventoryClickEvent", ("a !use 2 200 2 1",), "a !shift 57", ()),
        ("damage", "EntityDamageEvent", (), "bh call playerA damage 2", ()))),
    # A player who leaves or is kicked with a stack on the cursor, over a block's menu or its own: the stack exists once.
    *({"name": f"cursor-{how}-{menu}", "events": ("InventoryCloseEvent",), "steps": [
        survival(), "bh call playerB teleport 0.5,120,0.5,world_nether", "con setblock 1 200 1 barrel", "wait 0.5",
        "con kill @e[type=item]", "bh call playerInventory clear", give("GOLD_INGOTx5"), "wait 0.3", *use, "wait 0.5", *leave,
        "wait 0.5", "bh death count", "con kill @e[type=item]", "bh call playerInventory clear"]}
      for menu, use in (("menu", ("a !use 1 200 1 1", "wait 0.5", "a !click 54")), ("own", ("a !click 36",)))
      for how, leave in (("leave", ("rejoin",)), ("kick", ("bh call playerA kickPlayer bye", "wait 0.5", "rejoin")))),
    *({"name": f"enchant-{name}", "events": ("EnchantItemEvent",), "steps": enchant(
        *([inside("EnchantItemEvent", *calls)] if calls else ()))} for name, calls in (
        ("plain", ()), ("adds", ("enchants sharpness 3",)), ("replaces", ("enchants clear", "enchants knockback 2")),
        ("none", ("enchants clear",)), ("cost-high", ("event setExpLevelCost 40",)), ("cost-low", ("event setExpLevelCost 1",)),
        ("item", ("event setItem IRON_SWORD",)), ("item-cancel", ("event setItem IRON_SWORD", "cancel")),
        ("item-type", ("eitem setType GOLDEN_SWORD",)), ("item-type-cancel", ("eitem setType GOLDEN_SWORD", "cancel")))),
    *({"name": f"enchant-menu-{name}", "events": TABLE_EVENTS, "steps": enchant_menu(how, *handler, **more)}
      for name, how, handler, more in (
        *((how, how, (), {}) for how in PLUGIN_TABLES), ("filled", "type", (), {"filled": True}),
        ("cancel", "type", ("bh policy EnchantItemEvent cancel",), {}), ("no-offers", "type", ("bh policy PrepareItemEnchantEvent cancel",), {}),
        ("takes", "type", (inside("EnchantItemEvent", "top setItem 0 AIR"),), {"reads": False}),
        ("closes", "type", (inside("EnchantItemEvent", "playerA closeInventory"),), {"reads": False}),
        ("replaces", "type", (inside("EnchantItemEvent", "enchants clear", "enchants knockback 2"),), {}))),
    *({"name": f"station-create-{kind}", "events": MENU_EVENTS, "steps": created(kind)} for kind in CREATED),
    *({"name": f"station-works-{name}", "events": (*MENU_EVENTS, "PrepareGrindstoneEvent", "PrepareResultEvent", "InventoryClickEvent", "PlayerLoomPatternSelectEvent",
                                                "BlockExpEvent", "PlayerExpChangeEvent"), "steps": [
        "bh call playerA setGameMode SURVIVAL", "bh call playerInventory clear", "bh call playerA setLevel 0", *(f"bh call playerInventory setItem {i} {item}" for i, item in enumerate(items)), *before,
        f"bh shop make {kind}{first}", "wait 0.5", *steps, "bh policy PrepareGrindstoneEvent none", "bh policy InventoryClickEvent none", "a !close", "wait 0.5",
        "bh call playerA getTotalExperience", "bh call lying station-works", *QUIET_ITEM_KILL]}
      for name, kind, first, items, before, steps in works()),
    *({"name": f"lectern-menu-{how}{end}", "events": (*LECTERN_EVENTS, "InventoryCloseEvent"), "steps": lectern_menu(how, *handler)}
      for how in ("create", "menu") for end, handler in (
        ("", ()), ("-cancel", ("bh policy PlayerTakeLecternBookEvent cancel",)),
        ("-reads", (inside("PlayerTakeLecternBookEvent", "event getBook", "event getLectern", "top getItem 0"),)),
        ("-takes", (inside("PlayerTakeLecternBookEvent", "top setItem 0 AIR"),)),
        ("-replaces", (inside("PlayerTakeLecternBookEvent", "top setItem 0 WRITTEN_BOOK"),)),
        ("-closes", (inside("PlayerTakeLecternBookEvent", "playerA closeInventory"),)))),
    *({"name": f"pick-menu-{menu}{end}", "events": (event,), "steps": [
        survival(), "bh call playerInventory clear", *(give(item, 9 + i) for i, item in enumerate(items)), *policy,
        f"bh call playerA {opens} null true", "wait 0.5", *(f"a !shift {result + 1 + i}" for i in range(len(items))), "wait 0.3",
        f"a !button {button}", "wait 0.5", "bh call top getContents", f"a !click {result}", "wait 0.3", "bh call playerA getItemOnCursor",
        "a !close", "wait 0.5", "bh call playerInventory getContents"]}
      for menu, (opens, event, button, result, items) in PICKS.items()
      for end, policy in (("", ()), ("-cancel", (f"bh policy {event} cancel",)))),
    *({"name": f"trade-menu-{name}", "events": ("TradeSelectEvent", "PlayerPurchaseEvent", "PlayerTradeEvent"), "steps": [
        survival(), "bh call playerInventory clear", give("STONEx3"), *policy, "bh shop trade", "wait 0.5", "a !click 30", "a !click 0",
        "wait 0.3", *take, "wait 0.5", "bh call playerA getItemOnCursor", "bh call view getItem 0", "bh call view getItem 2", "a !close",
        "wait 0.5", *(() if name == "closes" else ("bh call playerInventory getContents",))]}
      for name, policy, take in (
        ("click", (), ("a !click 2",)), ("shift", (), ("a !shift 2",)),
        ("click-cancel", ("bh policy PlayerPurchaseEvent cancel",), ("a !click 2",)),
        ("shift-cancel", ("bh policy PlayerPurchaseEvent cancel",), ("a !shift 2",)),
        ("closes", (inside("PlayerPurchaseEvent", "playerA closeInventory"),), ("a !click 2",)))),
    # A plugin gives a hopper or a dropper another stack to move.
    *({"name": f"move-hopper-{name}", "events": ("InventoryMoveItemEvent",), "steps": [
        "con setblock 0 200 -5 stone", inside("InventoryMoveItemEvent", *calls), "con setblock 0 201 -5 hopper[facing=down]",
        'con setblock 0 202 -5 chest{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}', "wait 2.5",
        *held("0 201 -5", (0, "diamond", 2), (0, "stone", 2), (1, "stone", 2), (0, "stone", 3), (0, "stone", 5)),
        *held("0 202 -5", *((0, "stone", n) for n in (1, 2, 3)))]}
      for name, calls in (("item", ("event setItem DIAMONDx2",)), ("amount", ("event setItem STONEx3",)),
                          ("empty", ("event setItem AIR",)))),
    *({"name": f"move-dropper-{name}", "events": ("InventoryMoveItemEvent",), "steps": [
        "con setblock 0 201 -5 barrel", 'con setblock 0 200 -5 dropper[facing=up]{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',
        inside("InventoryMoveItemEvent", *calls), "con setblock 1 200 -5 redstone_block", "wait 1",
        *held("0 201 -5", (0, "diamond", 2), (0, "stone", 1)), *held("0 200 -5", *((0, "stone", n) for n in (1, 2, 3)))]}
      for name, calls in (("item", ("event setItem DIAMONDx2",)), ("plain", ("event getItem",)))),
    *({"name": f"drag-{name}", "events": MENU_ACTIONS, "steps": dragged(slots, *(
        [inside("InventoryDragEvent", *calls)] if calls else ()))} for name, slots, calls in (
        ("reads", "55 57 58", ("event getCursor", "event getOldCursor", "event getNewItems", "playerA getItemOnCursor")),
        ("filled", "55 56", ()), ("one-slot", "55", ()), ("cursor", "55 57 58", ("event setCursor GOLD_INGOTx2",)),
        ("cursor-empty", "55 57 58", ("event setCursor null",)),
        ("cursor-cancel", "55 57 58", ("event setCursor GOLD_INGOTx2", "cancel")),
        ("player-cursor", "55 57 58", ("playerA setItemOnCursor EMERALDx7", "playerA getItemOnCursor")))),
    # A menu closed or replaced inside a click: the clicks the client sent with it no longer meet the old menu.
    *({"name": f"click-then-{name}", "events": MENU_ACTIONS, "steps": [
        survival(), "bh call playerInventory clear", give("STONEx5"), give("DIRTx7", 1), inside("InventoryClickEvent", call), "wait 0.3",
        "a !use 2 200 2 1", "wait 0.5", "a !clicks 54 55 56 57", "wait 1", "a !close", "wait 0.5",
        "bh call playerInventory getContents"]} for name, call in (("close", "playerA closeInventory"), ("open", OPEN_MENU))),
    # The item a plugin puts into the drop event drops, also for Player.dropItem.
    *({"name": f"drop-changed-{name}", "events": ("PlayerDropItemEvent",), "steps": [
        "con kill @e[type=item]", survival(), "bh call playerInventory clear", give("STONEx10"),
        inside("PlayerDropItemEvent", "drop setItemStack OAK_LOGx3"), step, "wait 0.5", "bh call playerInventory getItem 0", *(
            f'con execute if entity @e[type=item,nbt={{Item:{{id:"minecraft:{item}",count:{count}}}}}] run say {item} {count}'
            for item, count in (("oak_log", 3), ("stone", 1), ("stone", 10))), "con kill @e[type=item]"]}
      for name, step in (("key", "a !drop"), ("api", "bh call playerA dropItem true"), ("api-one", "bh call playerA dropItem false"))),
    *({"name": f"model-data-{name}", "steps": [
        f"con item replace entity pt00000 weapon.mainhand with stick[custom_model_data={{{data}}}]", "wait 0.3", "bh model"]}
      for name, data in (("one", "floats:[1f]"), ("floats", "floats:[1f,2f]"), ("strings", 'strings:["a"]'),
                         ("all", 'floats:[1f],flags:[true],strings:["a"],colors:[255]'), ("empty", ""))),
    {"name": "menus-close-next", "events": MENU_EVENTS, "steps": [
        "con setblock 1 200 1 barrel", "a !use 1 200 1 1", "wait 0.5", "a !use 2 200 2 1", "wait 0.5",
        "bh call playerA openWorkbench null true", "wait 0.5", "a !use 1 200 1 1", "wait 0.5",
        "bh call playerA teleport 0.5,120,0.5,world_nether", "wait 2"]},
    # Workstations and a merchant a plugin opens by API (their prepare and trade result events).
    {"name": "station-open-api", "steps": [s for m in ("openAnvil null", "openCartographyTable null", "openGrindstone null",
                                                          "openSmithingTable null", "openStonecutter null",
                                                          "openMerchant @merchant")
                                           for s in (f"bh call playerA {m} true", "wait 1", "a !close")]},
    # What a player puts into a plugin's menu is the plugin's once it closes, workstations give it back once.
    *({"name": f"menu-shop-{how}", "events": MENU_EVENTS, "steps": [
        *(s for menu in menus for s in shop("menu" if how == "station" else how, *menu)), *FORGOTTEN]}
      for how, menus in SHOP_MENUS.items()),
    {"name": "menu-shop-ends", "events": MENU_EVENTS, "steps": [
        *(s for how in ("create", "menu") for end in (LEAVE, ("bh call playerA setHealth 0", "wait 2"))
          for s in (survival(), *shop(how, "furnace", "DIAMONDx3", 0, 3, end))), *FORGOTTEN]},
    # The result a plugin's crafter shows: no click takes it, writes and the end of the menu keep every stack once.
    *({"name": f"menu-shop-result-{how}", "events": RESULT_EVENTS, "steps": [
        *(s for end in (("a !close",), ("bh call playerA closeInventory",), ("a !click 9", "wait 0.3", *LEAVE)) for s in (
            survival(), "bh call playerInventory clear", give("OAK_LOGx5"), give("DIRTx3", 9), f"bh shop {how} {kind}", "wait 0.5",
            "a !click 36", "wait 0.3", "a !click 0 1", "wait 0.3", "bh call top getSize", "bh call top getContents", "bh call view getItem 45",
            "a !click 45", "wait 0.3", "a !click 36", "wait 0.3", "a !click 45", "wait 0.3", "a !shift 45", "wait 0.3",
            "bh call playerInventory getContents", "bh call top setItem 9 DIAMOND", "wait 0.3", "bh call view getItem 45", "a !shift 0", "wait 0.3",
            "bh call top addItem #0", "wait 0.3", "a !click 9", "wait 0.3", "a !click 1 1", "wait 0.3", "bh call view getItem 45",
            "bh call top getContents", *end, "wait 0.5", "bh call playerInventory getContents")), *FORGOTTEN]}
      for how, kind in (("create", "crafter"), ("menu", "crafter_3x3"))),
    *({"name": f"menu-shop-drag-{how}", "events": RESULT_EVENTS, "steps": [
        "bh call playerInventory clear", give("DIRTx5"), f"bh shop {how} {kind}", "wait 0.5", "a !click 36", "wait 0.3", "a !drag 1 2",
        "wait 0.3", "bh call top getContents", "a !close", "wait 0.5", "bh call playerInventory getContents", "bh shop sold"]}
      for how, kind in (("create", "crafter"), ("menu", "crafter_3x3"))),
    # A plugin's crafting table: its result is taken once per ingredient, unless the craft event is cancelled.
    {"name": "menu-shop-craft", "events": RESULT_EVENTS, "steps": [
        "bh call playerInventory clear", give("OAK_LOGx5"), "bh shop menu crafting", "wait 0.5", "bh call top getContents",
        "bh call top firstEmpty", "bh call top addItem #0", "a !click 37", "wait 0.3", "a !click 1", "wait 0.3", "bh call top getContents",
        "bh call top firstEmpty", "a !click 0", "wait 0.3", "a !click 38", "wait 0.3", "bh policy CraftItemEvent cancel", "a !click 0", "wait 0.3",
        "bh policy CraftItemEvent none", "a !shift 0", "wait 0.5", "a !close", "wait 0.5", "bh call playerInventory getContents"]},
    # Every way to take what a crafting table or the player's own grid makes: one event per craft, in the order of the
    # statistics, and every item once.
    *({"name": f"crafted-{kind}-{way}", "events": CRAFTS, "steps": [
        "con kill @e[type=item]", "con recipe take pt00000 *", *first, "bh call playerInventory clear", survival(), *open_grid,
        *steps, *CRAFTED, "a !close", "wait 0.5", "bh call playerInventory getContents", "con kill @e[type=item]"]}
      for kind, first, open_grid in (("table", ["con setblock 1 200 1 crafting_table"], ["a !use 1 200 1 1", "wait 0.5"]), ("own", [], []))
      for way, steps in (
          ("shift", ["bh call view setItem 1 OAK_LOGx5", "wait 0.3", "a !shift 0"]),
          ("click", ["bh call view setItem 1 OAK_LOGx5", "wait 0.3", "a !click 0", "wait 0.3", "a !click 0"]),
          ("key", ["bh call view setItem 1 OAK_LOGx5", "wait 0.3", "a !number 0 3", "wait 0.3", "a !number 0 3", "wait 0.3", "a !number 0 40"]),
          ("throw", ["bh call view setItem 1 OAK_LOGx5", "wait 0.3", "a !press throw 0 0", "wait 0.3", "a !press throw 0 1"]),
          ("rest", [*(f"bh call view setItem {i} HONEY_BOTTLEx3" for i in ((1, 2, 4, 5) if kind == "table" else (1, 2, 3, 4))),
                    "wait 0.3", "a !shift 0"]),
          ("full", [*FULL, "bh call view setItem 1 OAK_LOGx5", "wait 0.3", "a !shift 0", *CRAFTED, "a !shift 0"]))),
    {"name": "crafted-table-buckets", "events": CRAFTS, "steps": [
        survival(), "bh call playerInventory clear", "con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5",
        *(f"bh call view setItem {i} {m}" for i, m in enumerate(("MILK_BUCKET",) * 3 + ("SUGAR", "EGG", "SUGAR") + ("WHEAT",) * 3, 1)),
        "wait 0.3", "a !shift 0", *CRAFTED, "a !close", "wait 0.5", "bh call playerInventory getContents"]},
    # Paper counts the result of trade-menu-closes as crafted air, so the count of air starts anew.
    {"name": "crafted-stations", "events": CRAFTS, "steps": [
        "bh call playerA setStatistic CRAFT_ITEM AIR 0", "con recipe take pt00000 *", survival(), "bh call playerInventory clear", give("STONEx4"), "con setblock 1 200 1 stonecutter",
        "a !use 1 200 1 1", "wait 0.5", "a !shift 29", "wait 0.3", "a !button 0", "wait 0.3", "a !shift 1", *CRAFTED, "a !close",
        "bh call playerInventory clear", give("NETHERITE_UPGRADE_SMITHING_TEMPLATEx2"), give("DIAMOND_SWORD", 1), give("NETHERITE_INGOTx2", 2),
        "con setblock 1 200 1 smithing_table", "a !use 1 200 1 1", "wait 0.5", "a !shift 31", "a !shift 32", "a !shift 33", "wait 0.3",
        "a !shift 3", *CRAFTED, "a !close", "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:3}]}",
        "a !use 1 200 1 1", "wait 0.5", "a !shift 45", *CRAFTED, "a !close", "con setblock 1 200 2 redstone_block", "wait 1",
        "con setblock 1 200 2 air", *emptied(1), "con kill @e[type=item]"]},
    # What listeners do to the cursor, the inventory and the grid during a craft holds, and no item comes back.
    *({"name": f"crafted-{kind}-{way}-writes", "events": CRAFTS, "steps": [
        survival(), "bh call playerInventory clear", *open_grid, "bh call view setItem 1 OAK_LOGx3", "wait 0.3",
        inside("ItemCraftedEvent", *calls), *steps, *CRAFTED, "a !close", "wait 0.5", "bh call playerInventory getContents"]}
      for kind, open_grid in (("table", ["con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5"]), ("own", []))
      for way, calls, steps in (
          ("cursor", ("playerA setItemOnCursor DIAMONDx2",), ["a !click 0"]),
          ("merge", ("playerA setItemOnCursor DIAMONDx2",), ["bh call playerA setItemOnCursor OAK_PLANKSx3", "wait 0.3", "a !click 0"]),
          ("key", ("playerInventory setItem 3 DIAMONDx2",), ["a !number 0 3"]),
          ("shift", ("playerInventory setItem 8 DIAMONDx2",), ["a !shift 0"]),
          ("grid", ("view setItem 1 OAK_LOGx1",), ["a !shift 0"]))),
    # Ctrl+Q over a result: every stack falls before the next is made, and what listeners do in between holds. A
    # cancelled drop ends it, but for the first one.
    *({"name": f"crafted-{kind}-throw-{way}", "events": CRAFTS, "steps": [
        "con kill @e[type=item]", survival(), "bh call playerInventory clear", *open_grid,
        "bh call view setItem 1 OAK_LOGx" + ("2" if way == "close" else "5"), "wait 0.3", policy, "a !press throw 0 1",
        # What a closed menu gives back differs (scripts/behave-known.txt); the scenario's end state has it.
        *([] if way == "close" else CRAFTED), "bh policy PlayerDropItemEvent none", "a !close", "wait 0.5",
        *([] if way == "close" else ["bh call playerInventory getContents"]), "con kill @e[type=item]"]}
      for kind, open_grid in (("table", ["con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5"]), ("own", []))
      for way, policy in (
          ("cancel", "bh policy PlayerDropItemEvent cancel"),
          ("other", inside("PlayerDropItemEvent", "view setItem 1 BIRCH_LOGx2")),
          ("empty", inside("PlayerDropItemEvent", "view setItem 1 AIR")),
          ("close", inside("PlayerDropItemEvent", "playerA closeInventory")))
      # The statistics of the scenarios after it would differ too.
      if (kind, way) != ("own", "close")),
    # A craft unlocks its recipe before the rest of the click; a cancelled unlock is asked again at the next craft.
    *({"name": f"crafted-{kind}-unlock-{how}", "events": CRAFTS, "steps": [
        "con recipe take pt00000 *", survival(), "bh call playerInventory clear", *open_grid, "bh call view setItem 1 OAK_LOGx3", "wait 0.3",
        policy, click, *CRAFTED, "bh policy PlayerRecipeDiscoverEvent none", "bh call playerA hasDiscoveredRecipe minecraft:oak_planks",
        "a !close", "wait 0.5", "bh call playerInventory getContents", "con kill @e[type=item]"]}
      for kind, open_grid in (("table", ["con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5"]), ("own", []))
      for how, policy, click in (
          ("cancel", "bh policy PlayerRecipeDiscoverEvent cancel", "a !shift 0"),
          ("click-cancel", "bh policy PlayerRecipeDiscoverEvent cancel", "a !click 0"),
          ("grid", inside("PlayerRecipeDiscoverEvent", "view setItem 1 AIR"), "a !shift 0"))),
    # An open crafter asks for its result as its slots change, whoever changed them: its listeners read the player.
    {"name": "crafter-prepare-reads", "events": CRAFTS, "steps": [
        "con setblock 1 200 1 crafter", survival(), "a !use 1 200 1 1", "wait 0.5",
        inside("PrepareItemCraftEvent", "playerA getFoodLevel", "playerA getHealth", "playerA setFoodLevel 17", "playerB getFoodLevel"),
        "con item replace block 1 200 1 container.0 with oak_log 3", "wait 0.5", "bh call playerA getFoodLevel", "bh call top getContents",
        "a !close", "bh call playerA setFoodLevel 20", *emptied(1)]},
    # The same in the open menu of a block that is gone.
    {"name": "menu-shop-gone", "events": MENU_EVENTS, "steps": [
        *(s for block, own in (("barrel", 27), ("furnace", 3)) for s in (
            f"con setblock 1 200 1 {block}", give("DIAMONDx5"), "bh call playerA openInventory @tile:1,200,1", "wait 0.5",
            "con setblock 1 200 1 air", "wait 0.5", f"a !click {own + 27}", "wait 0.2", "a !click 0", "wait 0.2", "a !close",
            "wait 0.5", "bh call playerInventory getContents")), *FORGOTTEN]},
    # The living data of the acting player in every event of a menu: a block's, its own, a plugin's opened in
    # another event; the writes hold, and the stack on the cursor exists once.
    *({"name": f"living-{kind}-{what}", "steps": [*first, *living(calls, slot, step)]}
      for what, calls in (("reads", LIVING_READS), ("writes", LIVING_WRITES))
      for kind, first, slot, step in (
          ("chest", (), 54, "a !use 2 200 2 1"),
          ("own", (), 36, None),
          ("workbench", ("con setblock 1 200 1 crafting_table",), 37, "a !use 1 200 1 1"),
          ("furnace", ("con setblock 1 200 1 furnace",), 30, "a !use 1 200 1 1"),
          ("nested", (inside("PlayerArmSwingEvent", OPEN_MENU, *LIVING_READS),), 54, "a !swing"))),
    # The same data in the other events of a player's own action.
    {"name": "living-lock", "steps": [
        inside("BlockLockCheckEvent", *LIVING_READS), inside("GenericGameEvent", *LIVING_READS), "a !use 2 200 2 1",
        "wait 0.5", "a !close"]},
    {"name": "living-sign", "steps": [
        inside("PlayerOpenSignEvent", *LIVING_READS), inside("PlayerSignOpenEvent", *LIVING_READS), "a !use -2 200 2 3",
        "wait 0.5"]},
    {"name": "living-hanging", "steps": [
        survival(), "con setblock 1 200 -2 stone", give("ITEM_FRAME"), inside("HangingPlaceEvent", *LIVING_READS), "a !use 1 200 -2 3",
        "wait 0.5"]},
    {"name": "living-bucket", "events": ("PlayerBucketFillEvent",), "steps": [
        "con setblock 0 201 1 water", give("BUCKET"), inside("PlayerBucketFillEvent", *LIVING_READS), "a !useitem", "wait 0.5"]},
    {"name": "living-potion", "steps": [
        inside("EntityPotionEffectEvent", *LIVING_READS, "playerA getItemOnCursor"), "con effect give pt00000 minecraft:speed 5 0",
        "wait 0.3", inside("EntityPotionEffectEvent", *LIVING_READS), inside("InventoryClickEvent", "playerA addPotionEffect #0"),
        "a !use 2 200 2 1", "wait 0.5", "a !click 54", "wait 0.3", "a !close"]},
    {"name": "living-orb", "events": (
        "PlayerPickupExperienceEvent", "PlayerExpCooldownChangeEvent", "PlayerItemMendEvent", "PlayerExpChangeEvent"), "steps": [
        survival(), "con give pt00000 minecraft:iron_pickaxe[damage=10,enchantments={mending:1}] 1", "wait 0.3",
        *(inside(e, *LIVING_READS) for e in ("PlayerPickupExperienceEvent", "PlayerExpCooldownChangeEvent", "PlayerExpChangeEvent")),
        inside("PlayerItemMendEvent", *LIVING_READS, "playerInventory getItem 0"),
        "con execute at pt00000 run summon experience_orb ~ ~ ~ {Value:20}", "wait 1.5"]},
    # A menu that opens reports every filled slot of the player's inventory it shows (PlayerInventorySlotChangeEvent).
    {"name": "menu-slots-plugin", "steps": [*FILLED, f"bh call {OPEN_MENU}", "wait 0.5", "a !close", "wait 0.5",
                                    f"bh call {OPEN_MENU}", "wait 0.5", "bh call playerA closeInventory"]},
    {"name": "menu-slots-chest", "steps": [*FILLED, "a !use 2 200 2 1", "wait 0.5", "a !close", "wait 0.5",
                                           "a !use 2 200 2 1", "wait 0.5", "a !close"]},
    {"name": "menu-slots-stations", "steps": [*FILLED] + [s for b in STATIONS for s in (
        "con setblock 1 200 1 air", f"con setblock 1 200 1 {b}", "a !use 1 200 1 1", "wait 0.5", "a !close")]},
    {"name": "menu-slots-api", "steps": [*FILLED] + [s for m in (
        "openWorkbench null true", "openEnchanting null true", "openAnvil null true", "openMerchant @merchant true",
        "openInventory @chestInventory") for s in (f"bh call playerA {m}", "wait 0.5", "a !close")]},
    # The menu of a grindstone inventory a plugin created reports them, one at a block does not.
    {"name": "menu-slots-grindstone-inventory", "steps": [*FILLED, "bh shop make grindstone", "wait 0.5", "a !close", "wait 0.5"]},
    {"name": "menu-slots-minecart", "steps": [
        *FILLED, "con summon chest_minecart 1.5 200 -1.5 {Tags:[\"binv\"]}", "bh call playerA openInventory @tag:binv",
        "wait 0.5", "a !close"]},
    {"name": "menu-slots-mount", "steps": [
        *FILLED, "con summon donkey 1.5 200 -1.5 {Tags:[\"binv\"],NoAI:1b,ChestedHorse:1b}",
        "bh call playerA openInventory @tag:binv", "wait 0.5", "a !close"]},
    {"name": "menu-slots-cancel", "steps": [
        *FILLED, "bh policy InventoryOpenEvent cancel", "a !use 2 200 2 1", "wait 0.5",
        "bh policy InventoryOpenEvent cancel", f"bh call {OPEN_MENU}", "wait 0.5"]},
    {"name": "menu-slots-ender-chest", "steps": [*FILLED, "con setblock 1 200 1 ender_chest", "a !use 1 200 1 1", "wait 0.5",
                                                 "a !close"]},
    {"name": "menu-slots-crafter", "steps": [*FILLED, "con setblock 1 200 1 crafter", "a !use 1 200 1 1", "wait 0.5", "a !close"]},
    {"name": "ender-chest-menu", "steps": [
        "con setblock 1 200 1 ender_chest", give("STONEx5"), "a !use 1 200 1 1", "wait 0.5", "a !click 54", "wait 0.3", "a !click 3",
        "wait 0.5", "a !close", "wait 0.5", "bh call playerA openInventory @enderChest", "wait 0.5", "a !click 3", "wait 0.3",
        "a !click 54", "wait 0.3", "a !close"]},
    # The crafter's menu works out its result for every filled slot as it opens, then with each change.
    {"name": "crafter-menu", "steps": [
        "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}", "a !use 1 200 1 1", "wait 0.5",
        "a !click 45", "a !click 0", "wait 0.5", "a !click 4", "wait 0.5", "a !close"]},
    {"name": "crafter-menu-recipe", "steps": [
        "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_planks\",count:2},{Slot:1b,id:\"minecraft:oak_planks\",count:2},"
        "{Slot:3b,id:\"minecraft:oak_planks\",count:2},{Slot:4b,id:\"minecraft:oak_planks\",count:2}],disabled_slots:[I;8]}",
        give("STONEx5"), "a !use 1 200 1 1", "wait 0.5", "bh call playerA getOpenInventory", "a !click 36", "wait 0.3", "a !click 2",
        "wait 0.5", "a !close"]},
    {"name": "crafter-menu-result", "steps": [
        "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}",
        "bh policy PrepareItemCraftEvent result:DIAMOND", "a !use 1 200 1 1", "wait 0.5", "bh call view getItem 45", "a !click 45",
        "wait 0.5", "a !click 0", "wait 0.5", "bh call view getItem 45", "a !close", *CRAFTER_API[:2], "bh call view getItem 45", "a !close"]},
    {"name": "crafter-menu-api", "steps": [
        "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}", *CRAFTER_API]},
    # A container a plugin opens for a player asks the block's lock first.
    {"name": "open-locked", "steps": ["bh policy BlockLockCheckEvent set:setResult:0"] + [s for call in (
        "bh call playerA openInventory @chestInventory", "a !use 2 200 2 1") for s in (call, "wait 0.5", "a !close")]},
    {"name": "open-locked-key", "steps": ["con data merge block 2 200 2 {lock:{items:\"minecraft:diamond\"}}"] + [s for call in (
        "bh call playerA openInventory @chestInventory", "a !use 2 200 2 1", survival(), "bh call playerA openInventory @chestInventory",
        "a !use 2 200 2 1", "bh policy BlockLockCheckEvent set:setResult:2", "bh call playerA openInventory @chestInventory",
        "a !use 2 200 2 1") for s in (call, "wait 0.5", "a !close")]},
    # What a view and its top inventory say about every slot, the ones past the menu's end too.
    *[{"name": f"view-slots-{name}", "events": MENU_EVENTS, "steps": [give("STONEx5"), give("DIRTx3", 9)] + [s for o in opens for s in (
        *o, "wait 0.5", "bh seq " + ";".join(["view countSlots", *(f"top {m}" for m in TOP_READS)]),
        *("bh seq " + ";".join(f"view {m} {n}" for n in VIEW_SLOTS) for m in ("getSlotType", *more)), "a !close")]}
      for name, more, opens in (
        ("menus", ("convertSlot", "getItem", "getInventory"), (
            ["con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}", "a !use 1 200 1 1"], CRAFTER_API[:1],
            ["a !use 2 200 2 1"], ["bh call playerA openInventory @enderChest"], ["con setblock 1 200 1 ender_chest", "a !use 1 200 1 1"],
            ["con setblock 1 200 1 hopper", "a !use 1 200 1 1"], [f"bh call {OPEN_MENU}"])),
        ("stations", (), [["con setblock 1 200 1 air", f"con setblock 1 200 1 {b}", "a !use 1 200 1 1"] for b in STATIONS]))],
    *({"name": f"station-writes-{b.split('[')[0]}", "events": MENU_EVENTS, "steps": station_writes([f"con setblock 1 200 1 {b}", "a !use 1 200 1 1"], inputs)}
      for b, inputs in RESULT_STATIONS.items()),
    *({"name": f"crafter-writes-{how}", "events": MENU_EVENTS, "steps": station_writes(
        ["con setblock 1 200 1 crafter", menu], ("OAK_LOGx4", *["null"] * 7, "OAK_PLANKSx2"), 45)}
      for how, menu in (("used", "a !use 1 200 1 1"), ("tile", "bh call playerA openInventory @tile:1,200,1"), ("create", "bh shop create crafter"))),
    *({"name": f"view-slots-clicks-{how}", "events": CLICK_EVENTS, "steps": [
        s for kind, item, slot, own in SHOP_MENUS[how] if kind not in ("smoker", "blast_furnace", "generic_9x1", "generic_9x6")
        for s in station_clicks(f"bh shop {'menu' if how == 'station' else how} {kind}", item, slot, own)]}
      for how in SHOP_MENUS),
    *(sc for whose in LOOKED_AT for sc in (
        {"name": f"look-view-{whose}", "events": MENU_EVENTS, "steps": looks_at(
            whose, "bh seq " + ";".join([*(f"view {m}" for m in LOOKED_VIEW), "top getViewers", "top getSize"]),
            *("bh seq " + ";".join(f"view {m} {n}" for n in LOOKED_SLOTS) for m in ("getSlotType", "convertSlot", "getItem", "getInventory")))},
        {"name": f"look-writes-{whose}", "events": CLICK_EVENTS, "steps": looks_at(
            whose, *(s for i, n in enumerate((4, 26, 36, 40, 41, 43, 45, 62, 63, 69, 70, 71, 78, 79, 85, 86, -2)) for s in (
        f"bh seq view setItem {n} DIAMONDx{i + 1};view getItem {n}", *BOTH_HOLD[:2])),
            "bh seq view setItem -1 EMERALD;view setItem -999 EMERALD", "wait 0.5")})),
    *({"name": f"look-clicks-{whose}", "events": CLICK_EVENTS, "steps": clicks_in(whose)} for whose in ("own", "other")),
    {"name": "look-leaves", "events": MENU_EVENTS, "steps": looks_at(
        "other", "a !click 0", "wait 0.3", "b !leave", "wait 1", "a !click 8", "wait 0.3", "bh call view getType",
        end=("a !close", "wait 0.3", "rejoin", "wait 1"))},
    {"name": "look-world", "events": CLICK_EVENTS + MENU_EVENTS, "steps": looks_at(
        "other", "a !click 0", "wait 0.3", "con advancement grant pt00001 only minecraft:story/enter_the_nether", "wait 0.3",
        "con execute in minecraft:the_nether run tp pt00001 0.5 120 0.5", "wait 1", "a !click 8", "wait 0.3",
        "a !click 40", "wait 0.3", "bh call view getType",
        end=("a !close", "wait 0.5", "con execute in minecraft:overworld run tp pt00001 0.5 200 0.5", "wait 1",
             "con advancement revoke pt00001 only minecraft:story/enter_the_nether"))},
    {"name": "look-dies", "events": ("InventoryClickEvent", "PlayerDeathEvent", *MENU_EVENTS), "steps": look_dies()},
    {"name": "look-far-dies", "events": ("InventoryClickEvent", *MENU_EVENTS), "steps": look_dies(FAR, HOME_AGAIN)},
    {"name": "look-far-view", "events": MENU_EVENTS, "steps": [*looks_at(
        "other", "bh seq " + ";".join([*(f"view {m}" for m in LOOKED_VIEW), "top getViewers", "top getSize", "top getLocation"]),
        *("bh seq " + ";".join(f"view {m} {n}" for n in LOOKED_SLOTS) for m in ("getItem", "getInventory")), before=FAR), *HOME_AGAIN]},
    {"name": "look-far-clicks", "events": CLICK_EVENTS, "steps": [*clicks_in("other", FAR), *HOME_AGAIN]},
    *({"name": f"look-far-{how}", "events": ("InventoryClickEvent", *MENU_EVENTS), "steps": look_ends(how, steps)}
      for how, steps in LOOK_ENDS.items()),
    *({"name": f"clicks-beside-{name}", "events": ("InventoryClickEvent", "PlayerDropItemEvent"), "steps": beside(menu, mode)}
      for name, menu, mode in (("own", [], "SURVIVAL"), ("chest", ["a !use 2 200 2 1"], "SURVIVAL"),
                               ("plugin", [f"bh call {OPEN_MENU}"], "CREATIVE"))),
    {"name": "clicks-on-stacks", "events": CLICK_EVENTS, "steps": clicks_on(["a !use 2 200 2 1"], *pressed(4, *both(STACKED)))},
    {"name": "clicks-on-bundles", "events": CLICK_EVENTS, "steps": clicks_on(["a !use 2 200 2 1"], *pressed(4, *both(BUNDLED)))},
    *({"name": f"clicks-on-keys-{mode.lower()}", "events": CLICK_EVENTS, "steps": clicks_on(
        ["a !use 2 200 2 1"], *pressed(4, *KEYED, keys=KEYS), mode=mode)} for mode in ("SURVIVAL", "CREATIVE")),
    {"name": "clicks-on-plugin", "events": CLICK_EVENTS, "steps": clicks_on(
        [f"bh call {OPEN_MENU}"], *pressed(4, *both(STACKED[:5] + BUNDLED[1:8]), *KEYED[2:], keys=KEYS), "bh call playerA setItemOnCursor DIRTx5",
        "a !drag 5", "wait 0.2")},
    *({"name": f"clicks-on-{name}", "events": CLICK_EVENTS, "steps": picky(name)} for name in PICKY),
    {"name": "clicks-on-result", "events": (*CLICK_EVENTS, "CraftItemEvent"), "steps": crafted()},
    *({"name": f"look-death-{how}", "events": ("InventoryClickEvent", "PlayerRespawnEvent", "PlayerPostRespawnEvent", *MENU_EVENTS), "steps": steps}
      for how, steps in LOOK_DEATHS.items()),
    *({"name": f"remote-{name}", "events": REMOTE_EVENTS, "steps": remotely(commands)} for name, commands in REMOTE_COMMANDS.items()),
    {"name": "crafter-menu-writes", "steps": [
        "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}", "a !use 1 200 1 1", "wait 0.5",
        "bh call top setItem 9 DIAMOND", "bh call top getItem 9", "bh call view getItem 45", "wait 0.3", "bh call top getItem 9",
        "bh call view setItem 45 BREAD", "bh call view getItem 45", "wait 0.3", "bh call view getItem 45", "bh call top setItem 1 BREAD",
        "bh call top getItem 1", "bh call top addItem STONEx3", "bh call top getContents", "bh call top getItem 10", "bh call top clear",
        "bh call top getContents", "bh call top getItem 9", "bh call top first OAK_PLANKS", "bh call top iterator", "a !close"]},
    {"name": "open-locked-double", "steps": [
        "con setblock 1 200 1 chest[type=left]", "con setblock 2 200 1 chest[type=right]", "a !use 1 200 1 1", "wait 0.5", "a !close",
        "bh call playerA openInventory @tile:2,200,1", "wait 0.5", "a !close",
        "con data merge block 1 200 1 {lock:{items:\"minecraft:diamond\"}}",
        "a !use 1 200 1 1", "wait 0.5", "a !close", "a !use 2 200 1 1", "wait 0.5", "a !close",
        "con data merge block 1 200 1 {lock:{}}", "con data merge block 2 200 1 {lock:{items:\"minecraft:diamond\"}}",
        "a !use 1 200 1 1", "wait 0.5", "a !close",
        "bh policy BlockLockCheckEvent set:setResult:0", "a !use 1 200 1 1", "wait 0.5",
        "bh call playerA openInventory @tile:1,200,1", "wait 0.5", "bh policy BlockLockCheckEvent set:setResult:2", "a !use 1 200 1 1",
        "wait 0.5"]},
    {"name": "open-locked-over-menu", "steps": ["con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:2}]}",
        "con setblock 1 200 2 barrel", "a !use 1 200 2 1", "wait 0.5", *CRAFTER_API[:1], "wait 0.5", "bh call playerA openInventory @chestInventory",
        "wait 0.5", *CRAFTER_API[:1], "wait 0.5", "bh policy BlockLockCheckEvent set:setResult:0", "bh call playerA openInventory @chestInventory",
        "wait 0.5", "a !close", "bh policy InventoryOpenEvent cancel", "bh policy BlockLockCheckEvent none", *CRAFTER_API[:1], "wait 0.5",
        "bh policy PlayerInteractEvent call:playerA:openInventory:@chestInventory", "a !use 1 200 2 1", "wait 0.5"]},
    {"name": "open-locked-spectator", "steps": ["bh call playerA setGameMode SPECTATOR", "a !use 2 200 2 1", "wait 0.5", "a !close",
        "bh call playerA openInventory @chestInventory", "wait 0.5", "a !close", "con data merge block 2 200 2 {lock:{items:\"minecraft:diamond\"}}",
        "a !use 2 200 2 1", "wait 0.5", "a !close", "bh policy BlockLockCheckEvent set:setResult:0", "a !use 2 200 2 1", "wait 0.5", "a !close",
        "con setblock 2 200 2 beacon", "a !use 2 200 2 1", "wait 0.5", "a !close"]},
    {"name": "open-locked-own-key", "steps": ["con data merge block 2 200 2 {lock:{items:\"minecraft:diamond\"}}", give("DIAMOND"),
        "a !use 2 200 2 1", "wait 0.5", "a !close", "bh call playerA openInventory @chestInventory", "wait 0.5", "a !close",
        "bh policy BlockLockCheckEvent set:setKeyItem:0", "a !use 2 200 2 1", "wait 0.5", "a !close",
        "bh call playerA openInventory @chestInventory", "wait 0.5", "a !close", "con setblock 1 200 1 beacon", "a !use 1 200 1 1", "wait 0.5", "a !close",
        "con setblock 1 200 1 shulker_box", "a !use 1 200 1 1", "wait 0.5", "a !close", "con setblock 1 200 1 barrel", "a !use 1 200 1 1",
        "wait 0.5", "bh call playerA openInventory @chestInventory", "wait 0.5", "bh policy BlockLockCheckEvent set:setResult:0",
        "bh call playerA openInventory @tile:1,200,1", "wait 0.5"]},
    {"name": "hopper-cart-raised", "distinct": True, "events": HOPPER_EVENTS, "steps": ["con kill @e[type=item]",
        "con setblock 0 202 -5 chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}",
        "con summon hopper_minecart 0.5 200.7 -4.5 {Tags:[\"bhop\"],NoGravity:1b}", "wait 2"]},
    # A container entity a plugin removes leaves its contents behind.
    {"name": "remove-container-api", "events": KILL_EVENTS, "steps": [s for kind in ("chest_minecart", "hopper_minecart", "oak_chest_boat") for s in (
        f"con summon {kind} 5 201 5 " + KILL_DATA["chest_minecart"], "bh call @tag:bkill remove", "con kill @e[type=item]")]},
    {"name": "open-furnace-api", "steps": ["bh call playerA openInventory @tile:7,200,-7", "wait 0.5", "a !close"]},
    # A listener removes the lying item a hopper or a hopper minecart is about to take, without cancelling the event:
    # it is in the hopper then, once.
    *[{"name": f"hopper-pickup-removed-{name}", "distinct": True, "events": ("InventoryPickupItemEvent", "EntityRemoveEvent"), "steps": [
        "con kill @e[type=item]", hopper, "bh policy InventoryPickupItemEvent call:@tag=bdrop:remove",
        "con summon item 0.5 201 -4.5 {Tags:[\"bdrop\"],Item:{id:\"minecraft:stone\",count:3},Motion:[0.0,0.0,0.0]}",
        "wait 2", f"bh call playerA openInventory {holder}", "wait 0.5", "bh call top getContents", "a !close"]}
      for name, hopper, holder in (
        ("block", "con setblock 0 200 -5 hopper", "@tile:0,200,-5"),
        ("cart", "con summon hopper_minecart 0.5 200 -4.5 {Tags:[\"bhop\"],NoGravity:1b}", "@tag:bhop"))],
    # A listener removes the entity its event is about: the listeners of the removal read where it was, and nothing of it stays.
    # What the same listener does after the removal (it drops diamonds) stays.
    *[{"name": f"removed-{then}in-{name}", "distinct": True, "events": (event, "EntityRemoveEvent", "EntityRemoveFromWorldEvent"), "steps": [
        "con kill @e[type=item]", inside(event, "eentity remove", *calls), *steps, "wait 1", "con kill @e[tag=bgone]", *check]}
      for then, calls, check in (
        ("", (), ()),
        ("drop-", ("world dropItem 4.5,201,-3.5 DIAMONDx3",), (
            'con execute if entity @e[type=item,nbt={Item:{id:"minecraft:diamond",count:3}}] run say three diamonds', "con kill @e[type=item]")))
      for name, event, steps in (
        ("damage", "EntityDamageEvent", (GONE_ZOMBIE, "con damage @e[tag=bgone,limit=1] 2 minecraft:generic")),
        ("death", "EntityDeathEvent", (GONE_ZOMBIE, "con damage @e[tag=bgone,limit=1] 900 minecraft:generic")),
        ("summon", "CreatureSpawnEvent", (GONE_ZOMBIE,)),
        ("item-spawn", "ItemSpawnEvent", ("bh call world dropItem 4.5,201,6.5 STONEx3",)),
        ("vehicle-create", "VehicleCreateEvent", ('con summon minecart 3.5 200 5.5 {Tags:["bgone"]}',)),
        ("other-spawn", "EntitySpawnEvent", ('con summon tnt 3.5 200 5.5 {Tags:["bgone"],fuse:100}',)),
        ("projectile-hit", "ProjectileHitEvent", ('con summon arrow 3.5 203 5.5 {Tags:["bgone"],Motion:[0.0d,-1.0d,0.0d]}',)),
        ("projectile-hit-entity", "ProjectileHitEvent", (
            GONE_ZOMBIE, 'con summon arrow 3.5 204 5.5 {Tags:["bgone"],Motion:[0.0d,-1.0d,0.0d]}')),
        ("potion-splash", "PotionSplashEvent", (
            'con summon splash_potion 3.5 203 5.5 {Tags:["bgone"],Item:{id:"minecraft:splash_potion",count:1,'
            'components:{"minecraft:potion_contents":{potion:"minecraft:strong_harming"}}},Motion:[0.0d,-1.0d,0.0d]}',)),
        ("explode", "EntityExplodeEvent", ('con summon tnt 6 212 -6 {Tags:["bgone"],fuse:2}',)),
        ("prime", "ExplosionPrimeEvent", ('con summon tnt 6 212 -6 {Tags:["bgone"],fuse:2}',)),
        ("landing", "EntityChangeBlockEvent", (GONE_SAND,)),
        ("teleport", "EntityTeleportEvent", (GONE_ZOMBIE, "bh call @tag:bgone teleport 1.5,200,5.5")),
        ("vehicle-damage", "VehicleDamageEvent", ("a !attack {eid:cart}",)),
        ("vehicle-destroy", "VehicleDestroyEvent", ("a !attack {eid:cart}",)),
      ) if not (then and event == "ItemSpawnEvent")],
    # A removed mob keeps the reason it spawned for.
    {"name": "removed-spawn-reason", "events": ("EntityDamageEvent",), "steps": [
        inside("EntityDamageEvent", "eentity getEntitySpawnReason", "eentity remove", "eentity getEntitySpawnReason", "eentity fromMobSpawner"),
        GONE_ZOMBIE, "con damage @e[tag=bgone,limit=1] 2 minecraft:generic", "wait 1", "con kill @e[tag=bgone]"]},
    # What the listener drops after the removal is what the entity was: it stays where the game made nothing of the entity (a landing
    # the listener cancels, an arrow that hit). Of a block that landed and a vehicle that broke it is dropped (behave-known.txt).
    *[{"name": f"removed-copy-{first}in-{name}", "distinct": True, "events": (event, "EntityRemoveEvent"), "steps": [
        "con kill @e[type=item]", *before, inside(event, *order((
            "@tag=bgone remove" if name == "hopper" else "eentity remove", f"world dropItem 4.5,201,-3.5 {item}x3", *calls))), *steps, "wait 1",
        "con execute if entity @e[type=item,nbt={Item:{id:\"minecraft:" + item.lower() + "\",count:3}}] run say three of it",
        "con kill @e[type=item]", "con kill @e[tag=bgone]"]}
      for first, order in ORDERS for name, event, item, calls, before, steps in (
        ("landing-cancel", "EntityChangeBlockEvent", "SAND", ("cancel",), (), (GONE_SAND,)),
        ("landing", "EntityChangeBlockEvent", "SAND", (), (), (GONE_SAND,)),
        ("arrow", "ProjectileHitEvent", "ARROW", (), (GONE_ZOMBIE,), ('con summon arrow 3.5 204 5.5 {Tags:["bgone"],Motion:[0.0d,-1.0d,0.0d]}',)),
        ("vehicle-destroy", "VehicleDestroyEvent", "MINECART", (), (), ("a !attack {eid:cart}",)),
        ("chest-boat", "VehicleDestroyEvent", "GOLD_INGOT", (), (
            'con summon oak_chest_boat 2.5 200 5.5 {Tags:["bgone"],Items:[{Slot:0b,id:"minecraft:gold_ingot",count:5}]}',),
         ("con damage @e[tag=bgone,limit=1] 100 minecraft:generic",)),
        ("hopper", "InventoryPickupItemEvent", "EMERALD", (), ("con setblock 0 200 -5 hopper",), (
            'con summon item 0.5 201 -4.5 {Tags:["bgone"],Item:{id:"minecraft:emerald",count:2},Motion:[0.0,0.0,0.0]}', "wait 1")))],
    # A listener copies the entity its event is about to add, before and after it cancels the event or removes the entity:
    # every copy is there once (or not, where its own event is cancelled too), and what the entity says of itself until then.
    *[{"name": f"spawn-copy-{name}", "events": ("PlayerRespawnEvent",), "steps": [*QUIET_ITEM_KILL, *first, *(
        step for acts in ("look,found,snapshot,task,copy,copyto", "cancel,look,found,snapshot,task,copy,copyto", "remove,look,found,snapshot,copy,copyto",
                          "copyto,cancel", "copyto,remove", "cancelcopy,cancel,copyto", "cancel,later", "remove,later",
                          *(("stack", "cancel,stack", "cancelcopy,cancel,stack", "nostack") if kind == "ITEM" else ()))
        for step in (*before, f"bh spawncopy {event} {kind} {acts}", *steps, "wait 0.5", "bh spawncopy count"))]}
      for name, event, kind, first, before, steps in (
        ("item", "ItemSpawnEvent", "ITEM", (), (), ("bh call world dropItem 4.5,201,6.5 STONEx3",)),
        ("block-item", "ItemSpawnEvent", "ITEM", (), ("con setblock 1 200 5 oak_log",), ("con setblock 1 200 5 air destroy",)),
        ("block-drop", "BlockDropItemEvent", "ITEM", (survival(), "con effect give pt00000 haste infinite 100 true"),
         ("con setblock 1 200 3 dirt",), ("a !dig 1 200 3", "wait 0.3", "a !finish 1 200 3")),
        ("player-drop", "PlayerDropItemEvent", "ITEM", (), ("con tp pt00000 0.5 200 0.5 0 0", give("STONEx4")),
         ("a !drop", "con tp pt00000 0.5 200 -6.5")),
        ("creature", "CreatureSpawnEvent", "COW", (), (), ("con summon cow 3.5 200 5.5 {NoAI:1b}",)),
        ("creature-api", "CreatureSpawnEvent", "COW", (), (), ("bh call world spawnEntity 3.5,200,5.5 COW",)),
        ("projectile", "ProjectileLaunchEvent", "SNOWBALL", ("con tp pt00000 0.5 200 0.5 0 -90",), (give("SNOWBALLx4"),), ("a !useitem",)),
        ("arrow", "EntityShootBowEvent", "ARROW", (survival(), give("BOW"), "con tp pt00000 0.5 200 0.5 0 -60"), (give("ARROWx8", 9),),
         ("wait 0.2", "a !useitem", "wait 0.5", "a !release")),
        ("vehicle", "VehicleCreateEvent", "MINECART", (), (), ("con summon minecart 3.5 200 5.5",)),
        ("orb", "EntitySpawnEvent", "EXPERIENCE_ORB", (), (), ("con summon experience_orb 10.5 200 10.5 {Value:3s}",)),
        ("falling", "EntitySpawnEvent", "FALLING_BLOCK", (), (),
         ('con summon falling_block 3.5 230 5.5 {BlockState:{Name:"minecraft:sand"},Time:1,NoGravity:1b}',)),
        ("hanging", "HangingPlaceEvent", "ITEM_FRAME", ("con setblock 1 200 4 stone",), (give("ITEM_FRAMEx2"),), ("a !use 1 200 4 2",)))],
    # A mob spawner's mob whose spawn is cancelled, copied in the event and a tick later.
    *[{"name": f"spawn-copy-spawner{name}", "events": ("PlayerRespawnEvent",), "steps": [
        "con tp pt00000 0.5 200 0.5", f"bh spawncopy CreatureSpawnEvent COW {acts}",
            'con setblock 5 201 5 spawner{SpawnData:{entity:{id:"minecraft:cow",NoAI:1b},custom_spawn_rules:{sky_light_limit:[0,15],'
            'block_light_limit:[0,15]}},Delay:1s,SpawnCount:1s,MinSpawnDelay:400s,MaxSpawnDelay:400s,SpawnRange:1s}',
            "wait 2", "con setblock 5 201 5 air", "bh spawncopy count"]}
      for name, acts in (("", "cancel,look,found,snapshot,copy"), ("-later", "cancel,later"))],
    # Whether an entity is valid and dead while it ends, on the main thread and on another one.
    *[{"name": f"valid-{kind.lower()}-{how}", "events": (), "steps": [
        f"bh valid mob {kind} {how}", "wait 1.5", "bh valid said"]}
      for kind, how in (("ZOMBIE", "kill"), ("ZOMBIE", "health"), ("ZOMBIE", "remove"), ("COW", "kill"), ("ARMOR_STAND", "kill"))],
    {"name": "valid-player-dies", "events": (), "steps": [
        survival(), "bh valid player pt00000", "bh call playerA setHealth 0", "wait 2.5", "bh valid said"]},
    {"name": "valid-player-quits", "events": (), "steps": [
        "bh valid player pt00000", "a !leave", "wait 1.5", "bh valid said", "rejoin", "wait 1"]},
    # Which spawn events and reasons the mobs of new chunks have, and those of structures a command places.
    {"name": "spawns-of-new-chunks", "events": (), "steps": [
        *(step for what in ("3 5", "place minecraft:swamp_hut", "place minecraft:village_plains")
          for step in (f"bh chunkspawns {what}", "wait 2", "bh chunkspawns said"))]},
    # What plugins find in the events of a chunk that loads and unloads, what they may do there, and that nothing doubles or gets lost.
    {"name": "chunk-events", "events": (), "steps": [
        "bh chunkevents start", "wait 1", "bh chunkevents unload", "wait 12", "bh chunkevents said unload",
        "bh chunkevents load", "wait 1", "bh chunkevents said load", "bh chunkevents unload", "wait 12", "bh chunkevents said again",
        # Chunk 10 is loaded below full next to the ticket of chunk 13 when it becomes full.
        "bh chunkevents raise 13", "wait 1", "bh chunkevents said near", "bh chunkevents raise 10", "wait 1", "bh chunkevents said raise",
        "bh chunkevents moved", "con execute in minecraft:bh_chunkevents run summon pig 168 100 8 {NoGravity:1b,Motion:[0.0,0.05,0.0]}", "wait 2", "bh chunkevents said moved",
        "bh chunkevents load", "wait 1", "bh chunkevents said back", "bh chunkevents unload", "wait 12", "bh chunkevents said left",
        "bh chunkevents flush", "wait 1", "bh chunkevents said flush",
        "bh chunkevents reopen", "bh chunkevents load", "wait 1", "bh chunkevents said reopened", "bh chunkevents end"]},
    # Entities a plugin removes stay removed: in a chunk only World.loadChunk keeps, and in one that is not loaded any more.
    {"name": "chunk-removes", "events": (), "steps": [
        "bh chunkevents open", "bh chunkevents removes", "wait 8", "bh chunkevents removes-kept", "bh chunkevents said removed", "wait 12",
        "bh chunkevents removes-back", "bh chunkevents said back", "bh chunkevents end"]},
    # What a plugin changes in entities of a chunk that is not loaded any more is saved with it, once.
    {"name": "chunk-changes", "events": (), "steps": [
        "bh chunkevents open", "bh chunkevents changes", "wait 1", "bh chunkevents said changed", "wait 12",
        "bh chunkevents changes-back", "bh chunkevents said back", "bh chunkevents end"]},
    # Paper refuses to teleport such entities; they ride and get off; changes after the world unloaded do no harm.
    {"name": "chunk-moves", "events": (), "steps": [
        "bh chunkevents open", "bh chunkevents moves", "wait 1", "bh chunkevents said moved-away", "wait 12",
        "bh chunkevents moves-back", "bh chunkevents said moved-back", "bh chunkevents end"]},
    # What an entity a plugin made and did not add yet answers, takes, and is once it is added.
    *[{"name": f"draft-{kind.lower()}", "events": (), "steps": [f"bh draft {what} {kind}" for what in ("reads", "writes", "adds")]}
      for kind in DRAFTS],
    # OneBlock 1.6.4 cancels every item that spawns in its block and spawns a copy 0.8 higher, again while that one is still in the block.
    {"name": "spawn-copy-toss", "events": ("PlayerRespawnEvent",), "steps": [
        *QUIET_ITEM_KILL, "con fill 4 200 4 8 200 8 dirt", "bh spawncopy toss 200", "con fill 4 200 4 8 200 8 air destroy", "wait 0.5",
        "bh spawncopy count", "bh spawncopy toss 200", "bh spawncopy drop 40", "wait 0.5", "bh spawncopy count", survival(),
        "con effect give pt00000 haste infinite 100 true", "con setblock 1 200 3 dirt", "bh spawncopy toss 200", "a !dig 1 200 3",
        "wait 0.3", "a !finish 1 200 3", "wait 0.5", "bh spawncopy count"]},
    # MobGoals: the keys of every mob's Vanilla goals, asking and removing them, goals of a plugin.
    *[{"name": f"mob-goals-{what}", "events": (), "steps": [f"bh goals {what}", *more, "wait 0.2"]}
      for what, more in (("kinds", ()), ("keys", ()), ("spawn", ()), ("back", ("wait 3", "bh goals returned")), ("weapon", ()), ("own", ("wait 0.5", "bh goals ran")))],
    # The live stack of an item entity (also while it merges or is picked up, and from another thread), a mob that eats, an arrow's weapon.
    *[{"name": f"live-item-{what.replace(' ', '-')}", "events": (), "steps": [
        *QUIET_ITEM_KILL, survival(), f"bh live {what}", f"wait {wait}", f"bh live {then}", "wait 0.2"]}
      for what, wait, then in (("item", 0.5, "count"), ("async", 0.5, "count"), ("merge", 3, "count"), ("parts", 0.1, "count"), ("use", 2.5, "used"), ("hand", 0.1, "count"),
                               *((f"pickup {how}", 0.8, "count") for how in ("look", "amount", "zero", "enchant", "replace", "cancel", "attempt", "attempt-cancel")))],
    # An entity that is not saved has no snapshot, but copies.
    {"name": "snapshot-unsaved", "events": ("PlayerRespawnEvent",), "steps": [GONE_ZOMBIE, "bh call @tag:bgone createSnapshot",
        "bh call @tag:bgone setPersistent false", "bh call @tag:bgone createSnapshot", "bh call @tag:bgone copy", "con kill @e[tag=bgone]"]},
    # A listener removes the item a hopper or hopper minecart takes and drops items: each is there once, in the hopper or on the ground.
    # copy-*: what it drops is the item again, which Paper has twice (behave-known.txt). other-*: everything it drops stays.
    *[{"name": f"hopper-{name}-{first}{into}", "distinct": True, "events": ("InventoryPickupItemEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", HOPPERS[into][0] % slots, inside("InventoryPickupItemEvent", *order(calls)),
        'con summon item 0.5 201 -4.5 {Tags:["bgone"],Item:{id:"minecraft:emerald",count:6%s},Motion:[0.0,0.0,0.0]}' % data, "wait 1",
        f"bh call {HOPPERS[into][1]} getContents", f"bh call lying hopper-{name}-{first}{into}" + (" 7,200,-7" if name == "copy-chest" else ""), "bh call @tile:7,200,-7 setItem 0 null",
        "con kill @e[tag=bhop]", "con kill @e[type=item]"]}
      for first, order in ORDERS for into in HOPPERS for name, slots, data, calls in (
        ("copy-same", "", "", (PICKED_GONE, f"{DROP} EMERALDx6")),
        ("copy-more", "", "", (PICKED_GONE, f"{DROP} EMERALDx10")),
        ("copy-parts", "", "", (PICKED_GONE, f"{DROP} EMERALDx2", f"{DROP} DIAMONDx2", f"{DROP} EMERALDx4")),
        ("copy-listeners", "", "", (PICKED_GONE, f"{DROP} EMERALDx6", PICKED_GONE, f"{DROP} EMERALDx6")),
        ("copy-data", "", NAMED, (PICKED_GONE, f"{DROP} @picked")),
        ("copy-partial", ALMOST_FULL, "", (PICKED_GONE, f"{DROP} EMERALDx6")),
        ("copy-chest", "", "", (PICKED_GONE, "@tile=7,200,-7 setItem 0 EMERALDx6", "@tile=7,200,-7 getItem 0")),
        ("other-partial", ALMOST_FULL, "", (PICKED_GONE, f"{DROP} DIAMONDx6")),
        ("other-kind", "", "", (PICKED_GONE, f"{DROP} DIAMONDx6", f"{DROP} GOLD_INGOTx2")),
        ("other-data", "", NAMED, (PICKED_GONE, f"{DROP} EMERALDx6")),
        ("other-cancel", "", "", (PICKED_GONE, f"{DROP} EMERALDx6", "cancel")),
        ("other-cancel-partial", ALMOST_FULL, "", (PICKED_GONE, f"{DROP} EMERALDx6", "cancel")))],
    # The listener drops the same kind and leaves the item: both are there.
    *[{"name": f"hopper-other-kept-{into}", "distinct": True, "events": ("InventoryPickupItemEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", hopper % "", inside("InventoryPickupItemEvent", f"{DROP} EMERALDx6"),
        'con summon item 0.5 201 -4.5 {Tags:["bgone"],Item:{id:"minecraft:emerald",count:6},Motion:[0.0,0.0,0.0]}', "wait 1",
        f"bh call {inventory} getContents", f"bh call lying hopper-other-kept-{into}", "con kill @e[tag=bhop]", "con kill @e[type=item]"]}
      for into, (hopper, inventory) in HOPPERS.items()],
    # The listener puts the same kind into the hopper itself: beside the item it leaves, or for the one it removes.
    *[{"name": f"hopper-{name}-block", "distinct": True, "events": ("InventoryPickupItemEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", HOPPERS["block"][0] % '{Slot:0b,id:"minecraft:emerald",count:1}',
        inside("InventoryPickupItemEvent", *calls),
        'con summon item 0.5 201 -4.5 {Tags:["bgone"],Item:{id:"minecraft:emerald",count:6},Motion:[0.0,0.0,0.0]}', "wait 1",
        f"bh call lying hopper-{name}-block 0,200,-5", "con kill @e[type=item]"]}
      for name, calls in (("other-more", (OWN_MORE,)), ("copy-own", (PICKED_GONE, OWN_MORE)), ("copy-own-first", (OWN_MORE, PICKED_GONE)))],
    # The listener puts every item into the hopper itself, removes it and cancels: two items of one search are there once each.
    *[{"name": f"hopper-other-own-{first}{into}", "distinct": True, "events": ("InventoryPickupItemEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", *([own] if into == "block" else []),
        *(f'con summon item 0.5 201 -4.5 {{Tags:["bgone"],Item:{{id:"minecraft:{item}",count:{n}}},Motion:[0.0,0.0,0.0]}}'
          for item, n in (("emerald", 6), ("diamond", 2))),
        inside("InventoryPickupItemEvent", *order((PICKED_GONE, f"{inventory.replace(':', '=')} addItem @picked", "cancel"))), *([own] if into == "cart" else []), "wait 3",
        f"bh call {inventory} getContents", f"bh call lying hopper-other-own-{first}{into}", "con kill @e[tag=bhop]", "con kill @e[type=item]"]}
      for first, order in ORDERS for into, own, inventory in (
        ("block", "con setblock 0 200 -5 hopper{TransferCooldown:40}", HOPPERS["block"][1]), ("cart", HOPPERS["cart"][0] % "", HOPPERS["cart"][1]))],
    # A listener takes what its event is about out of the world and drops it itself.
    *[{"name": f"taken-drop-{first}{name}", "distinct": True, "events": (event,), "steps": [
        survival(), "bh call playerInventory clear", "con kill @e[type=item]",
        *([] if name in ("extract", "lectern", "pickup", "pickup-cancel", "trade", "burn") else ["con gamemode spectator @a"]), *before, inside(event, *order(calls), at="1,200,1" if name == "physics" else None), *steps, "wait 1", f"bh call lying taken-drop-{first}{name}" + (" 1,200,1" if slots else ""),
        "bh call dug getType", *([] if name == "trade" else ["bh call playerInventory getContents"]), *after,
        *(["con data merge block 1 200 1 {Items:[]}"] if slots else []), "con setblock 1 200 1 air", "con kill @e[type=item]", "con kill @e[tag=bgone]"]}
      for first, order in ORDERS for name, event, slots, calls, before, steps, after in (
        ("search", "HopperInventorySearchEvent", 1, ("dugItems setItem 0 AIR", f"{DROP} STONEx3"),
         ('con setblock 1 200 1 hopper{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',), ("con setblock 1 199 1 barrel", "wait 1"),
         ("bh call @tile:1,199,1 getContents", "con setblock 1 199 1 stone")),
        ("crafter", "CrafterCraftEvent", 1, ("dugItems setItem 0 AIR", f"{DROP} OAK_LOGx2"),
         ('con setblock 1 200 1 crafter{Items:[{Slot:0b,id:"minecraft:oak_log",count:2}]}',), ("con setblock 1 201 1 redstone_block", "wait 1"),
         ("con setblock 1 201 1 air",)),
        ("dispense", "BlockDispenseEvent", 1, ("dugItems setItem 0 AIR", f"{DROP} STONEx3"),
         ('con setblock 1 200 1 dispenser[facing=up]{Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',), ("con setblock 0 200 1 redstone_block", "wait 1"),
         ("con setblock 0 200 1 air",)),
        ("campfire", "BlockCookEvent", 0, ("dug setType AIR", f"{DROP} BEEF"), (), (
            'con setblock 1 200 1 campfire{Items:[{Slot:0b,id:"minecraft:beef",count:1}],CookingTotalTimes:[I;20,0,0,0]}', "wait 1.5"), ()),
        ("furnace", "FurnaceSmeltEvent", 1, ("dugItems setItem 0 AIR", f"{DROP} RAW_IRONx3"), (SMELTER[0], SMELTER[1]),
         (SMELTER[2] % (190, 1000), "wait 1.5"), ()),
        ("extract", "FurnaceExtractEvent", 1, ("dugItems setItem 2 AIR", f"{DROP} IRON_INGOTx3"),
         ('con setblock 1 200 1 furnace{Items:[{Slot:2b,id:"minecraft:iron_ingot",count:3}],RecipesUsed:{' + IRON_USED + "}}", "wait 0.3",
          "a !use 1 200 1 1", "wait 0.5"), ("a !shift 2", "wait 0.5", "a !close"), ()),
        ("lectern", "PlayerTakeLecternBookEvent", 0, ("dugItems setItem 0 AIR", f"{DROP} WRITABLE_BOOK"),
         ('con setblock 1 200 1 lectern[has_book=true]{Book:{id:"minecraft:writable_book",count:1}}', "wait 0.3", "a !use 1 200 1 1", "wait 0.5"),
         ("a !button 3", "wait 0.3", "a !close"), ()),
        # The other chest goes with the explosion or not, by its random strength.
        ("explosion", "EntityExplodeEvent", 0, ("dugItems setItem 0 AIR", f"{DROP} STONEx3"), ("con setblock 2 200 2 air", FULL_CHEST), (BLAST, "wait 1"), ()),
        ("explosion-block", "EntityExplodeEvent", 0, ("dug setType AIR", f"{DROP} SAND"), ("con setblock 2 200 2 air", "con setblock 1 200 1 sand"),
         (BLAST, "wait 1"), ()),
        ("leaves", "LeavesDecayEvent", 0, ("dug setType AIR", f"{DROP} OAK_LEAVES"), ("con setblock 1 200 1 oak_leaves[distance=7]",),
         ("bh call dug randomTick",), ()),
        ("piston", "BlockPistonExtendEvent", 0, ("dug setType AIR", f"{DROP} STONE"), ("con setblock 1 200 1 stone",),
         ("con setblock 1 200 0 piston[facing=south]", "con setblock 1 200 -1 redstone_block", "wait 0.5"),
         ("con execute if block 1 200 2 stone run say it moved", "con setblock 1 200 -1 air", "wait 0.5", "con setblock 1 200 0 air", "con fill 1 200 2 1 200 2 air replace stone")),
        ("piston-breaks", "BlockPistonExtendEvent", 0, ("dug setType AIR", f"{DROP} PUMPKIN"), ("con setblock 1 200 1 pumpkin",),
         ("con setblock 1 200 0 piston[facing=south]", "con setblock 1 200 -1 redstone_block", "wait 0.5"),
         ("con setblock 1 200 -1 air", "wait 0.5", "con setblock 1 200 0 air")),
        ("physics", "BlockPhysicsEvent", 0, ("dug setType AIR", f"{DROP} TORCH"), ("con setblock 1 200 1 torch",),
         ("bh call @state:1,199,1 setType AIR", "bh call @last update true", "wait 0.5"), ("con setblock 1 199 1 stone",)),
        ("burn", "BlockBurnEvent", 0, ("dug setType AIR", f"{DROP} OAK_LEAVES"), (*(f"con setblock {p} glass" for p in BESIDE), "con setblock 1 200 1 oak_leaves[persistent=true]"),
         ("con setblock 1 201 1 fire", "con tick sprint 1200", "wait 5"), ("con setblock 1 201 1 air", *(f"con setblock {p} air" for p in BESIDE))),
        ("cart-slot", "VehicleDestroyEvent", 0, ("@taginv=bgone setItem 0 AIR", f"{DROP} STONEx3"),
         ('con summon chest_minecart 5 201 5 {Tags:["bgone"],Items:[{Slot:0b,id:"minecraft:stone",count:3}]}',),
         ("con damage @e[tag=bgone,limit=1] 50 minecraft:generic",), ()),
        ("frame-slot", "HangingBreakEvent", 0, ("@tag=bgone setItem AIR", f"{DROP} DIAMOND"), FRAME, UNHUNG, ()),
        ("frame", "HangingBreakEvent", 0, (GONE, f"{DROP} ITEM_FRAME", f"{DROP} DIAMOND"), FRAME, UNHUNG, ()),
        ("pickup", "EntityPickupItemEvent", 0, (GONE, f"{DROP} EMERALDx6"), (),
         ('con execute at pt00000 run summon item ~ ~ ~ {Tags:["bgone"],Item:{id:"minecraft:emerald",count:6},Motion:[0.0,0.0,0.0]}', "wait 1"), ()),
        ("pickup-cancel", "EntityPickupItemEvent", 0, (GONE, f"{DROP} EMERALDx6", "cancel"), (),
         ('con execute at pt00000 run summon item ~ ~ ~ {Tags:["bgone"],Item:{id:"minecraft:emerald",count:6},Motion:[0.0,0.0,0.0]}', "wait 1"), ()),
        ("trade", "PlayerTradeEvent", 0, ("view setItem 0 AIR", f"{DROP} STONEx3"),
         (*NEAR_NPC, give("STONEx3"), "con data merge entity @e[type=villager,limit=1] " + STONE_TRADE, "a !interact {eid:villager}", "wait 1", "a !click 30",
          "a !click 0", "wait 0.3"), ("a !click 2", "wait 0.5", "a !close"),
         ('con data merge entity @e[type=villager,limit=1] {VillagerData:{profession:"minecraft:none",level:1},Offers:{Recipes:[]}}',)))],
    # A listener changes what a crafter crafts from. gone-*: an ingredient is missing afterwards, Paper crafts all the same (behave-known.txt).
    # kept-*: the ingredients are still there, also fewer, moved, equal or with something beside them.
    *[{"name": f"crafter-{name}", "events": ("CrafterCraftEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", "con setblock 1 200 0 " + front,
        "con setblock 1 200 1 crafter{Items:[" + ",".join(f'{{Slot:{i}b,id:"minecraft:{item}",count:{n}}}' for i, item, n in slots) + "]}",
        inside("CrafterCraftEvent", *calls), "con setblock 1 201 1 redstone_block", "wait 1",
        *(f"bh call lying crafter-{name} {at}" for at in ("1,200,1", "1,200,0")[:1 + (front == "barrel")]), "con setblock 1 201 1 air",
        "con data merge block 1 200 1 {Items:[]}", "con setblock 1 200 1 air", "con setblock 1 200 0 air", "con kill @e[type=item]"]}
      for name, front, slots, calls in (
        ("gone-part", "air", LIGHTER, ("dugItems setItem 1 AIR", f"{DROP} FLINT")),
        ("gone-part-first", "air", LIGHTER, (f"{DROP} FLINT", "dugItems setItem 1 AIR")),
        ("gone-chest", "barrel", LOGS, ("dugItems setItem 0 AIR", f"{DROP} OAK_LOGx2")),
        ("gone-listeners", "air", LOGS, ("dugItems setItem 0 OAK_LOG", f"{DROP} OAK_LOG", "dugItems setItem 0 AIR", f"{DROP} OAK_LOG")),
        ("gone-swapped", "air", LOGS, ("dugItems setItem 0 STONEx2", f"{DROP} OAK_LOGx2")),
        ("kept-fewer", "barrel", LOGS, ("dugItems setItem 0 OAK_LOG", f"{DROP} OAK_LOG")),
        ("kept-moved", "air", LOGS, ("dugItems setItem 0 AIR", "dugItems setItem 4 OAK_LOGx2")),
        ("kept-added", "air", HONEY, ("dugItems setItem 8 DIRTx2",)),
        ("kept-rest", "barrel", HONEY, ("dugItems getItem 0",)))],
    # What a crafter puts into the container in front, once per stack (result, then each remainder), and what a listener makes of it.
    # out-gone-*: it takes the ingredients meanwhile, Paper ejects the result all the same (behave-known.txt).
    *[{"name": f"crafter-out-{name}", "distinct": True, "events": ("CrafterCraftEvent", "InventoryMoveItemEvent"), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", *("con " + c for c in front), "con setblock 1 200 1 crafter[orientation=" + (
            "down_east" if below else "north_up") + "]{Items:[" + ",".join(f'{{Slot:{i}b,id:"minecraft:{item}",count:{n}}}' for i, item, n in slots) + "]}",
        *([inside(event, *calls)] if calls else []), "con setblock 1 201 1 redstone_block", "wait 1",
        *(f"bh call lying crafter-out-{name} {at}" for at in ("1,200,1", "1,199,1" if below else "1,200,0")), "con setblock 1 201 1 air",
        "con data merge block 1 200 1 {Items:[]}", "con setblock 1 200 1 air", "con setblock 1 200 0 air", "con setblock 1 199 1 stone",
        "con kill @e[tag=bgone]", "con kill @e[type=item]"]}
      for name, front, below, slots, event, calls in (
        ("plain", IN_FRONT, 0, LOGS, "", ()), ("rest", IN_FRONT, 0, HONEY, "", ()),
        ("hopper", ("setblock 1 200 0 hopper",), 0, LOGS, "", ()), ("crafter", ("setblock 1 200 0 crafter",), 0, LOGS, "", ()),
        ("double", ("setblock 1 200 0 chest[type=left]", "setblock 2 200 0 chest[type=right]"), 0, LOGS, "", ()),
        ("cart", ('summon chest_minecart 1.5 200 0.5 {Tags:["bgone"],NoGravity:1b}',), 0, LOGS, "", ()),
        ("composter", ("setblock 1 199 1 composter",), 1, ((0, "hay_block", 2),), "", ()),
        ("full", ('setblock 1 200 0 dropper{Items:[' + ",".join(f'{{Slot:{i}b,id:"minecraft:oak_planks",count:{62 if i == 4 else 64}}}' for i in range(9)) + "]}",), 0, LOGS, "", ()),
        *((f"{name}", IN_FRONT, 0, slots, "InventoryMoveItemEvent", calls) for name, slots, calls in (
            ("cancel", LOGS, ("cancel",)), ("item", LOGS, ("event setItem DIAMONDx2",)), ("empty", LOGS, ("event setItem AIR",)),
            ("item-cancel", LOGS, ("event setItem DIAMONDx2", "cancel")), ("cancel-rest", HONEY, ("cancel",)),
            ("reads", LOGS, ("dugItems getItem 0", "event getItem", "event getInitiator")),
            ("no-container", LOGS, ("@block=1,200,0 setType AIR",)),
            ("gone", LOGS, ("dugItems setItem 0 AIR", f"{DROP} OAK_LOGx2")), ("gone-first", LOGS, (f"{DROP} OAK_LOGx2", "dugItems setItem 0 AIR")),
            ("gone-cancel", LOGS, ("dugItems setItem 0 AIR", f"{DROP} OAK_LOGx2", "cancel")),
            ("gone-part", HONEY, ("dugItems setItem 4 AIR", f"{DROP} HONEY_BOTTLEx2")),
            ("kept-fewer", LOGS, ("dugItems setItem 0 OAK_LOG", f"{DROP} OAK_LOG")))),
        ("spawn-reads", ("setblock 1 200 0 air",), 0, LOGS, "ItemSpawnEvent", ("dugItems getItem 0",)))],
    # Who moves the item, and into or out of what: droppers, hoppers and carts.
    *[{"name": f"move-by-{name}", "distinct": True, "events": ("InventoryMoveItemEvent",), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", *("con " + c for c in blocks),
        *([inside("InventoryMoveItemEvent", *calls)] if calls else []), *step, "wait 1", *(f"bh call lying move-by-{name} {at}" for at in ("1,200,1", "1,199,1", "1,200,0")),
        "con setblock 1 201 1 air", "con kill @e[tag=bgone]", *(f"con data merge block 1 {y} 1 {{Items:[]}}" for y in (199, 200)),
        "con setblock 1 200 1 air", "con setblock 1 200 0 air", "con setblock 1 199 1 stone", "con kill @e[type=item]"]}
      for name, blocks, calls, step in (
        ("dropper", ("setblock 1 199 1 barrel", DROPPER_DOWN), (), DROPS_ONE),
        ("dropper-cancel", ("setblock 1 199 1 barrel", DROPPER_DOWN), ("cancel",), DROPS_ONE),
        ("dropper-gone", ("setblock 1 199 1 barrel", DROPPER_DOWN), ("dugItems setItem 0 AIR", f"{DROP} STONEx2"), DROPS_ONE),
        ("dropper-hopper", ("setblock 1 200 0 hopper", DROPPER_DOWN.replace("down", "north")), (), DROPS_ONE),
        ("dropper-cart", ("setblock 1 199 1 air", 'summon chest_minecart 1.5 199 1.5 {Tags:["bgone"],NoGravity:1b}', DROPPER_DOWN), (), DROPS_ONE),
        ("hopper-dropper", (DROPPER_DOWN,), (), ("con setblock 1 199 1 hopper",)),
        ("hopper-hopper", ("setblock 1 200 0 hopper",), (), ('con setblock 1 200 1 hopper[facing=north]{Items:[{Slot:0b,id:"minecraft:stone",count:2}]}',)))],
    # A hopper (or hopper minecart) takes the bone meal out of a composter, or puts items into one.
    *[{"name": f"composter-{name}", "distinct": True, "events": ("InventoryMoveItemEvent", "PrepareHopperTransferEvent", "CompostItemEvent"), "steps": [
        "con gamemode spectator @a", "con kill @e[type=item]", *("con " + c for c in blocks), *([inside(event, *calls)] if calls else []), "con " + step, "wait 1.5",
        *(f"bh call lying composter-{name} {at}" for at in ("1,200,1", "1,199,1")),
        *(f"con execute if block 1 {199 if name.startswith('in') else 200} 1 composter[level={n}] run say level {n}" for n in range(9)),
        *(["con data get entity @e[tag=bgone,limit=1] Items"] if "cart" in name else ()), "con kill @e[tag=bgone]",
        *(f"con data merge block 1 {y} 1 {{Items:[]}}" for y in (199, 200)), "con setblock 1 200 1 air", "con setblock 1 199 1 stone", "con kill @e[type=item]"]}
      for name, blocks, event, calls, step in (
        *((f"out{how}", (COMPOSTED,), event, calls, f"setblock 1 199 1 hopper{more}") for how, event, calls, more in (
            ("", "InventoryMoveItemEvent", ("@block=1,200,1 getBlockData", "event getSource", "event getItem"), ""),
            ("-cancel", "InventoryMoveItemEvent", ("cancel",), ""), ("-item", "InventoryMoveItemEvent", ("event setItem DIAMONDx2",), ""),
            ("-amount", "InventoryMoveItemEvent", ("event setItem BONE_MEALx3",), ""), ("-empty", "InventoryMoveItemEvent", ("event setItem AIR",), ""),
            ("-item-cancel", "InventoryMoveItemEvent", ("event setItem DIAMONDx2", "cancel"), ""),
            ("-gone", "InventoryMoveItemEvent", ("@block=1,200,1 setType AIR",), ""),
            ("-prepare", "PrepareHopperTransferEvent", ("event getSource", "event getDestination"), ""),
            ("-refused", "PrepareHopperTransferEvent", ("event setSlotAllowed 0 false",), ""),
            ("-full", "InventoryMoveItemEvent", (), hopper_of(*(("dirt", 1),) * 5)),
            ("-part", "InventoryMoveItemEvent", ("event setItem BONE_MEALx3",), hopper_of(*(("dirt", 1),) * 4, ("bone_meal", 63))),
            ("-item-full", "InventoryMoveItemEvent", ("event setItem DIAMONDx2",), hopper_of(*(("dirt", 1),) * 4, ("bone_meal", 5))))),
        ("out-cart", (COMPOSTED, "setblock 1 199 1 rail"), "InventoryMoveItemEvent", (), 'summon hopper_minecart 1.5 199.06 1.5 {Tags:["bgone"]}'),
        ("out-cart-cancel", (COMPOSTED, "setblock 1 199 1 rail"), "InventoryMoveItemEvent", ("cancel",), 'summon hopper_minecart 1.5 199.06 1.5 {Tags:["bgone"]}'),
        *((f"in{how}", ("setblock 1 199 1 composter",), "InventoryMoveItemEvent", calls, "setblock 1 200 1 hopper[facing=down]" + hopper_of(("pumpkin_pie", 3)))
          for how, calls in (("", ()), ("-cancel", ("cancel",)), ("-item", ("event setItem DIAMONDx2",)), ("-amount", ("event setItem PUMPKIN_PIEx2",)),
                             ("-many", ("event setItem PUMPKIN_PIEx5",)), ("-empty", ("event setItem AIR",)), ("-gone", ("@block=1,199,1 setType AIR",)))))],
    # A listener takes the ingredients of what a player takes out of a crafting table or stonecutter and drops them.
    *[{"name": f"taken-{kind}-{how}{first}", "events": ("CraftItemEvent", "InventoryClickEvent"), "steps": [
        "con kill @e[type=item]", survival(), "bh call playerInventory clear", f"con setblock 1 200 1 {block}", "a !use 1 200 1 1", "wait 0.5",
        f"bh call view setItem {slot} {item}x2", "wait 0.3", *pick, inside(event, *order((f"view setItem {slot} AIR", f"{DROP} {item}x2"))), f"a !{how} {result}", "wait 0.5",
        "bh call view getItem 0", "bh call view getItem 1", "bh call playerA getItemOnCursor", "a !close", "wait 0.5",
        "bh call playerInventory getContents", f"bh call lying taken-{kind}-{how}{first}", "con setblock 1 200 1 air", "con kill @e[type=item]"]}
      for first, order in (("", tuple), ("-first", removal_last)) for how in ("click", "shift") for kind, block, slot, item, pick, event, result in (
        ("craft", "crafting_table", 1, "OAK_LOG", (), "CraftItemEvent", 0),
        ("cut", "stonecutter", 0, "STONE", ("a !button 0", "wait 0.3"), "InventoryClickEvent", 1))],
    # Potions of every contents break: the events, the block or entity hit, what the water and a cancelled event do.
    *[{"name": f"potion-break-{name}", "events": POTION_EVENTS, "steps": [
        "con kill @e[type=item]", *before, f"con summon {kind} 3.5 203 5.5 {{Item:{{id:\"minecraft:{kind}\",count:1{contents}}},Motion:[0.0d,-1.0d,0.0d]}}",
        "wait 1.5", "con execute if block 3 200 5 fire run say it burns", "con execute if entity @e[type=area_effect_cloud] run say a cloud", "con kill @e[tag=bgone]",
        "con kill @e[type=area_effect_cloud]", "con setblock 3 200 5 air"]}
      for name, kind, contents, before in (
        ("empty", "splash_potion", "", ()),
        ("empty-entity", "splash_potion", "", (GONE_ZOMBIE,)),
        ("empty-cancel", "splash_potion", "", ("bh policy PotionSplashEvent cancel",)),
        ("effect", "splash_potion", potion("swiftness"), (GONE_ZOMBIE,)),
        ("effect-cancel", "splash_potion", potion("swiftness"), (GONE_ZOMBIE, "bh policy PotionSplashEvent cancel")),
        ("water", "splash_potion", potion("water"), ("con setblock 3 200 5 fire", GONE_BLAZE)),
        ("water-cancel", "splash_potion", potion("water"), (
            "con setblock 3 200 5 fire", GONE_BLAZE, "bh policy WaterBottleSplashEvent cancel", "bh policy PotionSplashEvent cancel")),
        ("water-axolotl", "splash_potion", potion("water"), ('con summon axolotl 4.5 200 5.5 {Tags:["bgone"],NoAI:1b,Air:100s}',)),
        ("lingering-empty", "lingering_potion", "", ()),
        ("lingering-kept", "lingering_potion", "", ("bh policy LingeringPotionSplashEvent set:allowsEmptyCreation:0",)),
        ("lingering-water", "lingering_potion", potion("water"), ("con setblock 3 200 5 fire",)),
        ("lingering-effect", "lingering_potion", potion("swiftness"), ()),
        ("lingering-entity", "lingering_potion", potion("swiftness"), (GONE_ZOMBIE,)),
        ("lingering-cancel", "lingering_potion", potion("swiftness"), ("bh policy LingeringPotionSplashEvent cancel",)),
        ("bottle", "experience_bottle", "", (NO_EXPERIENCE,)),
        ("bottle-entity", "experience_bottle", "", (GONE_ZOMBIE, NO_EXPERIENCE)))],
    # The names of the entities whose type's name says more: a falling block its block, a villager its profession.
    {"name": "type-names", "steps": [survival(),
        'con summon falling_block 5 203 5 {UUID:[I;1,2,3,4],Tags:["bkill"],BlockState:{Name:"minecraft:sand"},NoGravity:1b,Time:1}',
        "bh call @tag:bkill getName", "bh call @tag:bkill name", "con say @e[tag=bkill]",
        "con damage pt00000 100 minecraft:falling_anvil by @e[tag=bkill,limit=1]", "con kill @e[tag=bkill]", "wait 2",
        'con summon villager 5 200 5 {UUID:[I;1,2,3,5],Tags:["bkill"],NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:2,type:"minecraft:plains"}}',
        "bh call @tag:bkill getName", "bh call @tag:bkill name", "con say @e[tag=bkill]",
        "con damage pt00000 100 minecraft:mob_attack by @e[tag=bkill,limit=1]", "con kill @e[tag=bkill]", "wait 2"]},
    # Every search of a hopper and of a hopper minecart: how often depends on the harness, so only the different ones count.
    {"name": "hopper-search", "distinct": True, "events": HOPPER_EVENTS, "steps": ["con kill @e[type=item]",
        "con setblock 0 201 -5 chest", "con setblock 0 202 -5 hopper[facing=down]",
        "con setblock 0 203 -5 chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}", "wait 2"]},
    # What a listener puts into the container a hopper is about to fill, and into a crafter that crafts.
    {"name": "hopper-search-write", "distinct": True, "events": HOPPER_EVENTS, "steps": [
        "con kill @e[type=item]", "con setblock 1 200 1 chest", "wait 0.5",
        inside("HopperInventorySearchEvent", "dugItems setItem 0 DIAMONDx2", "dugItems getItem 0"),
        "con setblock 1 201 1 hopper[facing=down]{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}", "wait 1",
        "con setblock 1 201 1 air", *emptied(2)]},
    *({"name": f"crafter-craft-{name}", "events": ("CrafterCraftEvent",), "steps": [
        "con kill @e[type=item]", "con setblock 1 200 1 crafter{Items:[{Slot:0b,id:\"minecraft:oak_log\",count:5}]}", "wait 0.5",
        policy, "con setblock 1 200 2 redstone_block", "wait 1", "con setblock 1 200 2 air", *emptied(1), "con kill @e[type=item]"]}
      for name, policy in (("write", inside("CrafterCraftEvent", "dugItems setItem 0 OAK_LOGx3", "dugItems getItem 0")),
                           ("cancel", "bh policy CrafterCraftEvent cancel"))),
    *[{"name": f"hopper-cart-{name}", "distinct": True, "events": HOPPER_EVENTS, "steps": ["con kill @e[type=item]",
        "con setblock 0 200 -5 rail", *before, "con summon hopper_minecart 0.5 200.0625 -4.5 {Tags:[\"bhop\"]}", "wait 2"]}
      for name, before in (
        ("chest", ["con setblock 0 201 -5 chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}"]),
        ("none", []),
        ("item", ["con summon item 0.5 201 -4.5 {Item:{id:\"minecraft:stone\",count:3},Motion:[0.0,0.0,0.0]}"]),
        ("cleared", ["con setblock 0 201 -5 chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}",
                     "bh policy HopperInventorySearchEvent set:setInventory:4"]),
        ("redirected", ["bh policy HopperInventorySearchEvent set:setInventory:2"]),
        ("cart-above", ["con summon chest_minecart 0.5 201.2 -4.5 {NoGravity:1b,Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}"]))],
    {"name": "beacon-removed", "events": BEACON_EVENTS, "steps": [
        "con setblock 5 201 5 beacon", "wait 1", "con setblock 5 201 5 stone", "wait 0.5", "con fill 4 200 4 6 200 6 iron_block",
        "con setblock 5 201 5 beacon", "wait 6", "con setblock 5 201 5 air", "wait 1", "con setblock 5 201 5 beacon", "wait 6",
        "con setblock 4 200 4 air", "wait 6", "con setblock 5 201 5 air", "wait 1"]},
    {"name": "beacon-dug", "events": BEACON_EVENTS, "steps": [
        "con fill 1 200 -2 3 200 0 iron_block", "con setblock 2 201 -1 beacon", "wait 6", "a !dig 2 201 -1", "wait 1"]},
    # /kill dies, for every kind of entity.
    {"name": "kill-command", "events": KILL_EVENTS,
     "steps": ["con kill @e[type=item]", "wait 0.5"] + [s for kind in (
         "minecart", "chest_minecart", "hopper_minecart", "tnt_minecart", "oak_boat", "oak_chest_boat", "item_frame",
         "armor_stand", "arrow", "falling_block", "tnt", "experience_orb", "item", "end_crystal", "interaction", "area_effect_cloud",
         "snowball", "leash_knot", "pig") for s in (
             # A knot stays on a fence only.
             *(["con setblock 5 203 5 oak_fence"] if kind == "leash_knot" else []),
             f"con summon {kind} 5 203 5 " + KILL_DATA.get(kind, "{Tags:[\"bkill\"],NoGravity:1b}"), "con kill @e[tag=bkill]",
             "con kill @e[type=item]",
             # The fence pushes what the pig drops towards the player.
             *(["con setblock 5 203 5 air"] if kind == "leash_knot" else []))]},
    # A menu that opens hands its slots to the inventory_changed criterion too.
    {"name": "menu-slots-criterion", "events": ("PlayerAdvancementDoneEvent", "PlayerAdvancementCriterionGrantEvent"), "steps": [
        give("COBBLESTONEx5"), "wait 0.5", "con advancement revoke pt00000 only minecraft:story/mine_stone", "wait 0.5",
        "a !use 2 200 2 1", "wait 0.5", "a !close", "wait 0.5"]},
    {"name": "menu-slots-lectern", "steps": [
        *FILLED, "con setblock 1 200 1 lectern[has_book=true]{Book:{id:\"minecraft:writable_book\"}}", "a !use 1 200 1 1",
        "wait 0.5", give("BREADx2", 4), "wait 0.5", "a !close", "wait 0.5"]},
    {"name": "menu-slots-over-same", "steps": [
        *FILLED, f"bh call {OPEN_MENU}", "wait 0.5", f"bh call {OPEN_MENU}", "wait 0.5",
        "bh call playerA openInventory @view", "wait 0.5", "a !close"]},
    {"name": "menu-slots-over-cancel", "steps": [
        *FILLED, "a !use 2 200 2 1", "wait 0.5", "bh policy InventoryOpenEvent cancel", f"bh call {OPEN_MENU}", "wait 0.5",
        "a !click 0", "wait 0.5", "a !close"]},
    {"name": "menu-slots-over-interact", "steps": [
        *FILLED, "a !use 2 200 2 1", "wait 0.5", inside("PlayerArmSwingEvent", OPEN_MENU), "a !swing", "wait 0.5",
        "a !click 0", "a !close"]},
    {"name": "menu-slots-over", "steps": [
        *FILLED, "a !use 2 200 2 1", "wait 0.5", f"bh call {OPEN_MENU}", "wait 0.5",
        "bh call playerA openWorkbench null true", "wait 0.5", "a !close"]},
    {"name": "menu-slots-over-click", "steps": [
        *FILLED, "a !use 2 200 2 1", "wait 0.5", inside("InventoryClickEvent", OPEN_MENU, "cancel"), "a !click 0",
        "wait 0.5", "a !close"]},
    # An item given in the tick a menu opens is reported by the menu only.
    {"name": "menu-slots-given", "steps": [
        *FILLED, inside("PlayerInteractEvent", "playerInventory setItem 3 BREADx2", "playerInventory setItem 8 null",
                        "playerInventory setItem 37 IRON_LEGGINGS", OPEN_MENU), "a !swing", "wait 0.5", "a !close"]},
    {"name": "menu-slots-given-in-open", "steps": [
        *FILLED, inside("InventoryOpenEvent", "playerInventory setItem 3 BREADx2", "playerInventory setItem 8 null"),
        "a !use 2 200 2 1", "wait 0.5", "a !close",
        inside("InventoryOpenEvent", "playerInventory setItem 3 null", "playerInventory setItem 8 BREADx2"),
        f"bh call {OPEN_MENU}", "wait 0.5", "a !close"]},
    # These menus broadcast once while they are built: they report only what changed since.
    {"name": "menu-slots-given-in-open-stations", "steps": [*FILLED] + [s for b in ("anvil", "stonecutter", "crafting_table") for s in (
        give("DIRTx3", 8), give("null", 3), "wait 0.5", f"con setblock 1 200 1 {b}", inside("InventoryOpenEvent", *GIVEN),
        "a !use 1 200 1 1", "wait 0.5", "a !close", "wait 0.5")]},
    {"name": "menu-slots-given-anvil", "steps": [
        *FILLED, inside("PlayerInteractEvent", *GIVEN, "playerA openAnvil null true"), "a !swing", "wait 0.5", "a !close",
        "wait 0.5"]},
    # Of a player's inventory only removeItemAnySlot and getContents reach the armour and the off hand.
    {"name": "player-storage-slots", "steps": [
        "bh call playerInventory clear", give("SHIELD", 40), give("IRON_BOOTS", 36), "wait 0.3",
        *(f"bh call playerInventory {c}" for c in (
            "contains SHIELD", "contains SHIELD 1", "containsAtLeast SHIELD 1", "first SHIELD", "first IRON_BOOTS", "all SHIELD",
            "removeItem SHIELDx1", "remove IRON_BOOTS", "getContents")),
        give("SHIELD", 5), "wait 0.3",
        *(f"bh call playerInventory {c}" for c in ("first SHIELD", "all SHIELD", "removeItem SHIELDx2", "getContents", "removeItemAnySlot SHIELDx1", "getContents"))]},
    # Changes while a menu shows and with its close.
    {"name": "menu-slots-changed", "steps": [
        *FILLED, f"bh call {OPEN_MENU}", "wait 0.5", give("BREADx2", 4), "wait 0.5", give("IRON_LEGGINGS", 37), "wait 0.5",
        give("BREADx3", 40), "wait 0.5", "a !close", "wait 0.5", f"bh call {OPEN_MENU}", "wait 0.5",
        inside("InventoryCloseEvent", "playerInventory setItem 5 BREADx7"), "a !close", "wait 0.5"]},
    {"name": "menu-slots-close-own", "steps": [*FILLED, "a !close", "wait 0.5"]},
    {"name": "menu-slots-respawn", "steps": [
        survival(), *FILLED, "con gamerule keep_inventory true", "bh call playerA setHealth 0", "wait 2",
        "con gamerule keep_inventory false"]},
    # What a player joins with: the slots, then the worn equipment (PlayerArmorChangeEvent, EntityEquipmentChangedEvent)
    # around PlayerJoinEvent. The other events of a join come by timing.
    {"name": "join-worn", "events": JOIN_EVENTS, "steps": [*FILLED, *WORN, "wait 0.5", "rejoin", "wait 1"]},
    {"name": "join-worn-changed", "events": JOIN_EVENTS, "steps": [
        *FILLED, *WORN, "wait 0.5", inside("PlayerJoinEvent", "playerInventory setItem 39 null", "playerInventory setItem 36 GOLDEN_BOOTS",
                                           "playerInventory setItem 3 BREADx2"), "rejoin", "wait 1"]},
    {"name": "join-empty", "events": JOIN_EVENTS, "steps": ["rejoin", "wait 1"]},
    # What a listener reads of the player while it logs in, leaves and changes its world, and what becomes of its writes.
    *({"name": f"player-in-{name}", "events": (event,), "steps": [
        survival(), *FILLED, *WORN, *SET_UP, *before, "wait 0.5", inside(event, *PLAYER_READS), *does, "wait 0.5", *KEPT,
        *SET_UP, "wait 0.5", inside(event, *PLAYER_WRITES, *moves, *PLAYER_READS), *does, "wait 0.5", *KEPT, *after]}
      for name, event, before, does, moves, after in (
        ("join", "PlayerJoinEvent", (), ("rejoin", "wait 1"), ("eventPlayer teleport 3.5,200,0.5",), ()),
        ("quit", "PlayerQuitEvent", (), ("rejoin", "wait 1"), ("eventPlayer teleport 3.5,200,0.5",), ()),
        ("world-change", "PlayerChangedWorldEvent", ("con advancement grant pt00000 only minecraft:story/enter_the_nether",),
         ("bh call playerA teleport 0.5,200,0.5,world_nether", "wait 1", "bh call playerA teleport 0.5,200,0.5,world", "wait 1"),
         ("eventPlayer teleport 3.5,200,0.5,world_nether",), ("bh call playerA teleport 0.5,200,0.5,world", "wait 1",
                                                             "con advancement revoke pt00000 only minecraft:story/enter_the_nether")))),
    *({"name": f"player-in-{name}{'-new' if new else ''}", "events": (event,), "steps": [
        survival(), *FILLED, *WORN, *SET_UP, "wait 0.5", inside(event, *LOGIN_READS), rejoin, "wait 1.5", *KEPT_OF_LOGIN,
        inside(event, *LOGIN_WRITES, *LOGIN_READS), rejoin, "wait 1.5", *KEPT_OF_LOGIN,
        "bh call playerA setMaxHealth 20", "bh call playerA setWalkSpeed 0.2"]}
      for name, event in (("login", "PlayerLoginEvent"), ("spawn-location", "PlayerSpawnLocationEvent"))
      for new, rejoin in ((False, "rejoin"), (True, "rejoin new"))),
    # What a listener reads of the blocks of a chunk that unloads and what becomes of its writes.
    *({"name": f"chunk-unload-{name}", "steps": [
        f"con forceload add {LONE} {LONE}", "wait 1", f"con setblock {LONE} 200 {LONE} oak_stairs[facing=east]",
        f'con setblock {LONE + 1} 200 {LONE} chest{{Items:[{{Slot:0b,id:"minecraft:stone",count:5}}]}}', f"con setblock {LONE + 2} 200 {LONE} air",
        "wait 0.5", inside("ChunkUnloadEvent", *calls, at=f"{LONE},200,{LONE}"), f"con forceload remove {LONE} {LONE}", "wait 14",
        f"con execute if loaded {LONE} 200 {LONE} run say loaded", f"con forceload add {LONE} {LONE}", "wait 1.5",
        *(f"bh call @block:{LONE + i},200,{LONE} getBlockData" for i in range(3)), f"bh call @tile:{LONE + 1},200,{LONE} getContents",
        *(f"con setblock {LONE + i} 200 {LONE} air" for i in (1, 0, 2)), "con kill @e[type=item]", f"con forceload remove {LONE} {LONE}"]}
      for name, calls in (
        ("reads", ("eventChunk isLoaded", *UNLOAD_READS)),
        ("writes", (f"@block={LONE},200,{LONE} setType GOLD_BLOCK", f"@tile={LONE + 1},200,{LONE} setItem 0 STONEx2",
                    f"@tile={LONE + 1},200,{LONE} setItem 1 DIRTx3", f"@block={LONE + 2},200,{LONE} setType IRON_BLOCK",
                    # not the light: when it follows a block set in the same tick is chance on Paper
                    *(c for c in UNLOAD_READS if "Light" not in c))))),
    # The worn equipment after a respawn and in another world.
    {"name": "worn-respawn", "events": JOIN_EVENTS, "steps": [
        survival(), *FILLED, *WORN, "wait 0.5", "con kill pt00000", "con kill @e[type=item]", "wait 2"]},
    {"name": "worn-respawn-keep", "events": JOIN_EVENTS, "steps": [
        survival(), *FILLED, *WORN, "wait 0.5", "con gamerule keep_inventory true", "con kill pt00000", "wait 2",
        "con gamerule keep_inventory false"]},
    {"name": "worn-other-world", "events": JOIN_EVENTS, "steps": [
        *FILLED, *WORN, "con advancement grant pt00000 only minecraft:story/enter_the_nether", "wait 0.5",
        "con execute in minecraft:the_nether run tp pt00000 0.5 200 0.5", "wait 2", "bh call playerA getLocation",
        "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", "wait 1", "bh call playerA getLocation",
        "bh call playerA getWorld", "con advancement revoke pt00000 only minecraft:story/enter_the_nether"]},
    {"name": "chest-open-cancel", "steps": ["bh policy InventoryOpenEvent cancel", "a !use 2 200 2 1", "wait 1"]},
    # A plugin's inventory with a stack limit of its own: what plugins put in is cut to it, what players put in stays with
    # them where it does not fit. Every item exists once.
    *({"name": f"custom-limit-calls-{name}", "steps": [
        *opened, *(s for limit in (16, 0, 1, 100) for s in (
            "bh call top clear", "bh call top setItem 1 DIRTx40", f"bh call top setMaxStackSize {limit}", "bh call top getMaxStackSize",
            "bh call top getItem 1", "bh call top setItem 0 STONEx20", "bh call top getItem 0", "bh call top setItem 0 ENDER_PEARLx20",
            "bh call view setItem 2 STONEx20", *(("bh call top addItem DIRTx50", "bh call top addItem STONEx3") if limit else ()),
            "bh call top getContents", "wait 0.2", "bh call top getContents")),
        "a !close", "wait 0.3"]} for name, opened in (("chest", [f"bh call {OPEN_MENU}", "wait 0.5"]), ("hopper", ["bh shop create hopper", "wait 0.5"]))),
    {"name": "custom-limit-closed", "steps": [
        "bh call inventory setMaxStackSize 16", "bh call inventory setItem 1 STONEx20", "bh call inventory addItem DIRTx50", "bh call inventory getContents",
        f"bh call {OPEN_MENU}", "wait 0.5", "bh call top getMaxStackSize", "bh call playerA setItemOnCursor DIRTx40", "a !click 20", "wait 0.2", "a !close",
        "wait 0.3", "bh call inventory getContents", "bh call playerInventory getContents"]},
    *({"name": f"custom-limit-{name}", "events": ("InventoryClickEvent", "InventoryDragEvent", "InventoryCloseEvent"), "steps": [
        survival(), "bh call playerInventory clear", give("DIRTx40"), give("ENDER_PEARLx16", 1), give("DIAMOND_SWORD", 2), *opened, "wait 0.5",
        "bh call top clear", f"bh call top setMaxStackSize {limit}", "wait 0.2",
        *(s for step in (f"a !shift {own + 27}", f"a !shift {own + 28}", f"a !shift {own + 29}", "a !shift 0", f"a !number {last} 0", f"a !number 0 {last}",
                         f"a !click {own + 27}", f"a !drag 0 1 {last}", "a !click 1 1", "a !click 1", "a !press pickup_all 1 0")
          for s in (step, "wait 0.2", "bh seq top getContents;playerInventory getContents;playerA getItemOnCursor")),
        "a !close", "wait 0.5", "bh call playerInventory getContents", *QUIET_ITEM_KILL]}
      for name, opened, own, last, limit in (
          ("players", [f"bh call {OPEN_MENU}"], 27, 26, 4), ("players-one", [f"bh call {OPEN_MENU}"], 27, 26, 1),
          ("players-hopper", ["bh shop create hopper"], 5, 4, 4), ("players-dispenser", ["bh shop create dispenser"], 9, 8, 4))),
    {"name": "custom-inventory", "steps": ["bh call playerA openInventory @inventory", "wait 1", "a !click 0",
                                           "a !click 0", "a !click 4", "a !click 30", "a !close"]},
    {"name": "custom-inventory-cancel", "steps": ["bh policy InventoryClickEvent cancel",
                                                  "bh call playerA openInventory @inventory", "wait 1",
                                                  "a !click 0", "a !click 30", "a !close"]},
    # Entity inventories a plugin opens: a chest minecart and an untamed donkey on their own slots, a mob's.
    {"name": "open-entity-inventory", "steps": [
        "con summon chest_minecart 1.5 200 -1.5 {Tags:[\"binv\"],Items:[{Slot:0b,id:\"minecraft:diamond\",count:2}]}",
        "bh call playerA openInventory @tag:binv", "wait 1", "a !click 0", "a !click 1", "a !close",
        "bh call playerA openInventory @tag:binv", "wait 1", "a !click 1", "a !close"]},
    # A chest minecart in the nether, the player in the overworld: Paper opens it across worlds.
    {"name": "open-entity-inventory-other-world", "steps": [
        "con execute in minecraft:the_nether run forceload add 1 -2",
        "con execute in minecraft:the_nether run summon chest_minecart 1.5 140 -1.5 "
        "{Tags:[\"binvn\"],NoGravity:1b,Items:[{Slot:0b,id:\"minecraft:diamond\",count:2}]}",
        "bh call playerA openInventory @tag:binvn", "wait 1", "a !click 0", "a !click 1", "a !close",
        "con execute in minecraft:the_nether run kill @e[tag=binvn]",
        "con execute in minecraft:the_nether run forceload remove 1 -2"]},
    # What a click there changes of the player, who is in another world than the slots.
    {"name": "open-entity-inventory-other-world-write", "steps": [
        survival(), "con execute in minecraft:the_nether run forceload add 1 -2",
        "con execute in minecraft:the_nether run summon chest_minecart 1.5 140 -1.5 "
        "{Tags:[\"binvn\"],NoGravity:1b,Items:[{Slot:0b,id:\"minecraft:diamond\",count:2}]}",
        "bh call playerA openInventory @tag:binvn", "wait 1", inside("InventoryClickEvent", "playerA setFoodLevel 7",
                                                                     "playerA getFoodLevel", "playerA setLevel 4"),
        "a !click 0", "wait 0.5", "bh call playerA getFoodLevel", "bh call playerA getLevel", "a !click 0", "a !close",
        "con execute in minecraft:the_nether run kill @e[tag=binvn]",
        "con execute in minecraft:the_nether run forceload remove 1 -2"]},
    {"name": "open-mount-inventory", "steps": [
        give("STONEx4"), "con summon donkey 1.5 200 -1.5 {Tags:[\"binv\"],NoAI:1b,ChestedHorse:1b}",
        "bh call playerA openInventory @tag:binv", "wait 1", "a !click 44", "a !click 3", "a !close",
        "bh call playerA openInventory @tag:binv", "wait 1", "a !click 3", "a !close"]},
    {"name": "open-mob-inventory", "steps": [
        "con summon villager 1.5 200 -1.5 {Tags:[\"binv\"],NoAI:1b}",
        "bh call playerA openInventory @tag:binv", "wait 1", "a !close"]},
    # An item larger than any packet, written and read back on every way items take.
    {"name": "inventory-large-items", "events": [], "steps": [
        "con setblock -4 202 -4 stone", "con summon item_frame -4 202 -3 {Facing:3b}", "wait 1",
        *(f"bh large {way}" for way in (
        "player", "enderchest", "custom", "chest", "blockstate", "equipment", "entities", "bytes"))]},
    # A shulker box full of full books that a plugin changes in the event of its drop: it exists once, with every page.
    *({"name": f"drops-large-{how}", "events": ("PlayerRespawnEvent",), "steps": [
        survival(), "bh call playerB teleport 0.5,120,0.5,world_nether", "bh call playerA teleport 0.5,200,-0.5", "wait 0.5",
        *(s for event, first, step in (
            ("BlockDropItemEvent", ("bh large place", "wait 0.5"), ("a !dig 1 200 1", "wait 5", "a !finish 1 200 1")),
            ("ItemSpawnEvent", ("bh large chest-place", "wait 0.5"), ("con setblock 1 200 1 air destroy",)),
            ("PlayerDropItemEvent", ("bh large hold", "wait 0.5"), ("a !drop all",)),
            ("EntityPickupItemEvent", ("bh large lay",), ()),
            *([] if how == "cancel" else [("PlayerDeathEvent", ("bh large hold", "wait 0.5"), ("bh call playerA setHealth 0",))]),
        ) for s in ("bh large clear", f"bh large {event}={how}", *first, *step, "wait 1", "bh large count", "wait 4",
                    "bh call playerA teleport 1.5,200,1.5", "wait 2", "bh large count")),
        "bh large clear"]} for how in ("twice", "cancel")),
    # Stacks with data in a slot are copies: what a plugin changes of its own or a read one stays apart.
    {"name": "inventory-item-copies", "events": [], "steps": [
        f"bh copies {way}" for way in ("player", "custom", "values", "open", "chest")]},
    {"name": "inventory-close-api", "steps": ["bh call playerA openInventory @inventory", "wait 1",
                                              "bh call playerA closeInventory"]},
    {"name": "item-use-and-repair", "events": [], "steps": ["bh itemfacts"]},
    # A raised shield blocks once its block delay is over (the item's use duration counts the ticks).
    {"name": "use-shield-blocking", "events": [], "steps": [
        give("SHIELD"), "wait 0.3", "bh call playerA isBlocking", "a !useitem", "wait 1.5",
        "bh call playerA isBlocking", "bh call playerA hasActiveItem", "a !release", "wait 0.5",
        "bh call playerA isBlocking"]},
    {"name": "use-snowball", "steps": [give("SNOWBALLx4"), "a !useitem", "wait 2"]},
    {"name": "use-snowball-cancel", "steps": [give("SNOWBALLx4"), "bh policy ProjectileLaunchEvent cancel",
                                              "a !useitem", "wait 1"]},
    # The force of a shot: a bow's draw (fully drawn: how many ticks a shorter one takes is the harness's timing), 1 of
    # every projectile of a crossbow.
    {"name": "shoot-bow", "events": SHOTS, "steps": [
        give("BOW"), give("ARROWx8", 9), "wait 0.3", "a !useitem", "wait 2", "a !release", "wait 0.5"]},
    {"name": "shoot-crossbow", "events": SHOTS, "steps": [s for ammo in ("arrow", "firework_rocket") for s in (
        "con item replace entity pt00000 weapon.mainhand with crossbow[enchantments={multishot:1},charged_projectiles=["
        + ",".join([f'{{id:"minecraft:{ammo}",count:1}}'] * 3) + "]]", "wait 0.3", "a !useitem", "wait 2")]},
    # Glass stops an arrow that misses the player from hitting the armor stand; the weapon does not wear, as how many
    # shots fall into the time is random.
    {"name": "shoot-mobs", "distinct": True, "events": SHOTS, "steps": [s for mob, weapon in (
        ("skeleton", "bow"), ("pillager", "crossbow")) for s in (
        survival(), "con effect give pt00000 resistance infinite 4 true", "con fill -1 200 -2 2 203 -2 glass",
        f'con summon {mob} 0.5 200 6.5 {{Tags:["bshot"],DeathLootTable:"minecraft:empty",drop_chances:{{mainhand:0f,head:0f}},'
        f'equipment:{{mainhand:{{id:"minecraft:{weapon}",count:1,components:{{"minecraft:unbreakable":{{}}}}}},'
        f'head:{{id:"minecraft:iron_helmet",count:1}}}}}}',
        "wait 6", "con kill @e[tag=bshot]", *QUIET_ARROW_KILL, "con fill -1 200 -2 2 203 -2 air", "con effect clear pt00000")]},
    # What a listener does to the projectile of a shot: writes that fly on (it hangs in the air), another entity in its
    # place, its removal, the shot cancelled (also with another entity in place), its launch cancelled; then what is left
    # of the ammunition, the weapon and the entities.
    *({"name": name, "events": SHOT_EVENTS, "steps": [
        survival(), "con summon armor_stand 0.5 200 -5.5 {Tags:[\"bswap\"]}", give("BOW"), give("ARROWx8", 9), policy,
        *BOW_SHOT, *SHOT_LEFT]}
      for name, policy in (
          ("shoot-bow-write", inside("EntityShootBowEvent", "shot addScoreboardTag bshot", "shot setGravity false",
                                     "shot setVelocity 0,0,0", "shot setGlowing true", "shot setFireTicks 2000",
                                     "shot getVelocity", "shot getFireTicks", "shot isValid")),
          ("shoot-bow-replace", inside("EntityShootBowEvent", "event setProjectile @tag=bswap", "event getProjectile")),
          ("shoot-bow-remove", inside("EntityShootBowEvent", "shot remove", "shot isValid", "shot isDead")),
          ("shoot-bow-cancel", "bh policy EntityShootBowEvent cancel"),
          ("shoot-bow-replace-cancel", inside("EntityShootBowEvent", "event setProjectile @tag=bswap", "cancel")),
          ("shoot-bow-launch-cancel", "bh policy ProjectileLaunchEvent cancel"))),
    # The same for the first of a volley of three: whether the others fly.
    *({"name": name, "events": SHOT_EVENTS, "steps": [
        survival(), "con summon armor_stand 0.5 200 -5.5 {Tags:[\"bswap\"]}", VOLLEY, "wait 0.3", policy, "a !useitem",
        "wait 0.5", *SHOT_LEFT]}
      for name, policy in (
          ("shoot-volley-replace", inside("EntityShootBowEvent", "event setProjectile @tag=bswap")),
          ("shoot-volley-remove", inside("EntityShootBowEvent", "shot remove")),
          ("shoot-volley-launch-cancel", "bh policy ProjectileLaunchEvent cancel"))),
    # A cancelled shot costs the ammunition: a listener that gives it back itself makes none, and what costs none
    # (creative, Infinity) stays. setConsumeArrow changes nothing.
    {"name": "shoot-cancel-give-back", "events": SHOT_EVENTS, "steps": [
        survival(), *(s for arrows in (8, 1) for s in (
            give("BOW"), give(f"ARROWx{arrows}", 9),
            inside("EntityShootBowEvent", "cancel", "playerInventory setItem 20 ARROWx1"), *BOW_SHOT,
            *AMMO_LEFT))]},
    {"name": "shoot-cancel-ammo", "events": SHOT_EVENTS, "steps": [s for mode, bow, ammo in (
        ("survival", "bow", "arrow 8"), ("survival", "bow", "spectral_arrow 8"),
        ("survival", "bow", 'tipped_arrow[potion_contents={potion:"minecraft:poison"}] 1'),
        ("survival", "bow[enchantments={infinity:1}]", "arrow 8"),
        ("survival", "bow[enchantments={infinity:1}]", "spectral_arrow 8"), ("creative", "bow", "arrow 8")) for s in (
            f"con gamemode {mode} pt00000", f"con item replace entity pt00000 weapon.mainhand with {bow}",
            f"con item replace entity pt00000 weapon.offhand with {ammo}", "bh policy EntityShootBowEvent cancel",
            *BOW_SHOT, *AMMO_LEFT)]},
    {"name": "shoot-no-consume", "events": SHOT_EVENTS, "steps": [
        survival(), give("BOW"), give("ARROWx8", 9), inside("EntityShootBowEvent", "event setConsumeArrow false"),
        *BOW_SHOT, *AMMO_LEFT, inside("EntityShootBowEvent", "event setConsumeArrow false", "cancel"), *BOW_SHOT,
        *AMMO_LEFT, "con kill @e[type=arrow]"]},
    {"name": "shoot-cancel-crossbow", "events": SHOT_EVENTS, "steps": [
        s for mode in ("survival", "creative") for ammo in ("arrow", "firework_rocket") for s in (
            f"con gamemode {mode} pt00000", VOLLEY.replace("minecraft:arrow", f"minecraft:{ammo}"), "wait 0.3",
            LOADED.format("if", "loaded"), "bh policy EntityShootBowEvent cancel", "a !useitem", "wait 0.5",
            LOADED.format("if", "still loaded"), LOADED.format("unless", "empty"), *AMMO_LEFT)]},
    # A crossbow about to load: what it takes when a listener lets it, makes it free or cancels it (then it is asked
    # again every tick, how often is the harness's timing), and whether it is loaded.
    *({"name": f"load-crossbow-{how}", "distinct": True, "events": LOADS, "steps": [
        s for mode, ammo in (("survival", "arrow"), ("survival", "firework_rocket"), ("creative", "arrow")) for s in (
            "con clear pt00000", f"con gamemode {mode} pt00000",
            "con item replace entity pt00000 weapon.mainhand with crossbow[enchantments={multishot:1}]",
            f"con item replace entity pt00000 weapon.offhand with {ammo} 8", policy, "wait 0.3", "a !useitem", "wait 2",
            "a !release", "wait 0.3", LOADED.format("if", "loaded"), LOADED.format("unless", "empty"),
            "bh call playerInventory getItem 0", *AMMO_LEFT)]}
      for how, policy in (
          ("pass", inside("EntityLoadCrossbowEvent", "event getHand", "event getCrossbow", "event shouldConsumeItem")),
          ("free", inside("EntityLoadCrossbowEvent", "event setConsumeItem false")),
          ("cancel", "bh policy EntityLoadCrossbowEvent cancel"))),
    {"name": "load-crossbow-mob", "distinct": True, "events": LOADS, "steps": [
        survival(), "con effect give pt00000 resistance infinite 4 true", "con fill -1 200 -2 2 203 -2 glass",
        'con summon pillager 0.5 200 6.5 {Tags:["bload"],DeathLootTable:"minecraft:empty",equipment:{mainhand:'
        '{id:"minecraft:crossbow",count:1,components:{"minecraft:unbreakable":{}}}}}',
        "wait 5", "con kill @e[tag=bload]", *QUIET_ARROW_KILL, "con fill -1 200 -2 2 203 -2 air", "con effect clear pt00000"]},
    # A player's item in a composter: who, how many levels, and what a listener makes of it. A cake always counts.
    *({"name": f"compost-{how}", "events": ("CompostItemEvent", "EntityCompostItemEvent", "EntityChangeBlockEvent"), "steps": [
        survival(), "con setblock 1 200 1 composter", give("CAKEx1"), "wait 0.3", policy, "a !use 1 200 1 1", "wait 0.5",
        *(f"con execute if block 1 200 1 composter[level={n}] run say level {n}" for n in range(5)),
        "bh call playerInventory getItem 0", "con setblock 1 200 1 air"]}
      for how, policy in (
          ("pass", inside("EntityCompostItemEvent", "event getEntity", "event getItem", "event willRaiseLevel")),
          ("levels", inside("EntityCompostItemEvent", "event setLevelsToRaise 3")),
          ("none", inside("EntityCompostItemEvent", "event setLevelsToRaise 0")),
          ("cancel", "bh policy EntityCompostItemEvent cancel"),
          ("block-cancel", "bh policy EntityChangeBlockEvent cancel"))),
    # A brew that finishes: what its listener reads, cancels and makes of the results.
    *({"name": f"brew-{how}", "events": BREW_EVENTS, "steps": [
        BREWER[0], BREWER[1], policy, BREWER[2] % (5, 10), "wait 1.5", *emptied(5)]}
      for how, policy in (
          ("done", inside("BrewEvent", *IN_BLOCK, "dugItems getItem 3", "event getFuelLevel")),
          ("cancel", "bh policy BrewEvent cancel"),
          ("results", inside("BrewEvent", "brewed 0 GOLD_INGOTx3", "brewed 2 AIR")),
          ("write-cancel", inside("BrewEvent", "dugItems setItem 0 DIAMOND", "dugItems setItem 3 GUNPOWDERx4",
                                  "dugItems getItem 3", "cancel")))),
    {"name": "brew-start", "events": BREW_EVENTS, "steps": [
        BREWER[0], BREWER[1], inside("BrewingStandFuelEvent", *IN_BLOCK), inside("BrewingStartEvent", *IN_BLOCK),
        BREWER[2] % (0, 0), "wait 1", *emptied(5)]},
    # A furnace that lights, starts an item and finishes one.
    {"name": "furnace-lights", "events": FURNACE_EVENTS, "steps": [
        SMELTER[0], SMELTER[1], inside("FurnaceBurnEvent", *IN_BLOCK), inside("FurnaceStartSmeltEvent", *IN_BLOCK),
        SMELTER[2] % (0, 0), "wait 1", *emptied(3)]},
    {"name": "furnace-burn-cancel", "distinct": True, "events": FURNACE_EVENTS, "steps": [
        SMELTER[0], SMELTER[1], "bh policy FurnaceBurnEvent cancel", SMELTER[2] % (0, 0), "wait 1", "bh call dug getBlockData",
        *emptied(3)]},
    *({"name": f"furnace-{how}", "events": FURNACE_EVENTS, "steps": [
        SMELTER[0], SMELTER[1], policy, SMELTER[2] % (190, 1000), "wait 1.5", *emptied(3)]}
      for how, policy in (
          ("smelt", inside("FurnaceSmeltEvent", *IN_BLOCK, "event getSource", "event getRecipe")),
          ("smelt-cancel", "bh policy FurnaceSmeltEvent cancel"),
          ("smelt-result", inside("FurnaceSmeltEvent", "event setResult GOLD_INGOTx2")),
          ("smelt-write", inside("FurnaceSmeltEvent", "dugItems setItem 1 CHARCOALx5")))),
    # What a listener takes out of a finished brew or smelt stays out; getContents is read here only, so that the
    # registered difference covers no other scenario.
    {"name": "brew-taken", "events": BREW_EVENTS, "steps": [
        BREWER[0], BREWER[1], inside("BrewEvent", "dugItems setItem 0 AIR"), BREWER[2] % (5, 10), "wait 1.5",
        "bh call dugItems getContents", *emptied(0)]},
    {"name": "furnace-smelt-taken", "events": FURNACE_EVENTS, "steps": [
        SMELTER[0], SMELTER[1], inside("FurnaceSmeltEvent", "dugItems setItem 0 AIR"), SMELTER[2] % (190, 1000), "wait 1.5",
        "bh call dugItems getContents", *emptied(0)]},
    # What a listener of a lectern's events reads, cancels and changes of the lectern and the inventory.
    *({"name": f"lectern-take-{how}", "events": LECTERN_EVENTS, "steps": [
        *LECTERN, "a !use 1 200 1 1", "wait 0.5", policy, "a !button 3", *LECTERN_AFTER]}
      for how, policy in (
          ("pass", inside("PlayerTakeLecternBookEvent", "dug getBlockData", "dugItems getItem 0")),
          ("cancel", "bh policy PlayerTakeLecternBookEvent cancel"),
          ("removed", inside("PlayerTakeLecternBookEvent", "dugItems setItem 0 AIR", "dugItems getItem 0")),
          ("replaced", inside("PlayerTakeLecternBookEvent", "dugItems setItem 0 WRITTEN_BOOK", "dugItems getItem 0")),
          ("write-cancel", inside("PlayerTakeLecternBookEvent", "dugItems setItem 0 AIR", "playerInventory setItem 1 WRITABLE_BOOK",
                                  "cancel")),
          ("inventory", inside("PlayerTakeLecternBookEvent", "playerInventory setItem 0 STONEx5", "playerInventory getItem 0")))),
    *({"name": f"lectern-insert-{how}", "events": LECTERN_EVENTS, "steps": [
        survival(), "con setblock 1 200 1 lectern", give("WRITABLE_BOOKx2"), "wait 0.3", policy, "a !use 1 200 1 1", *LECTERN_AFTER]}
      for how, policy in (
          ("pass", inside("PlayerInsertLecternBookEvent", "dug getBlockData", "dugItems getItem 0", "event getBook")),
          ("cancel", "bh policy PlayerInsertLecternBookEvent cancel"),
          ("book", inside("PlayerInsertLecternBookEvent", "event setBook WRITTEN_BOOK")),
          ("write", inside("PlayerInsertLecternBookEvent", "dugItems setItem 0 WRITTEN_BOOK", "dugItems getItem 0")),
          ("write-cancel", inside("PlayerInsertLecternBookEvent", "dugItems setItem 0 WRITTEN_BOOK", "cancel")),
          ("hand", inside("PlayerInsertLecternBookEvent", "playerInventory setItem 1 STONEx5", "playerInventory getItem 1")))),
    *({"name": f"lectern-page-{how}", "events": LECTERN_EVENTS, "steps": [
        *LECTERN, "a !use 1 200 1 1", "wait 0.5", policy, "a !button 2", *LECTERN_AFTER]}
      for how, policy in (
          ("pass", inside("PlayerLecternPageChangeEvent", "dug getBlockData", "event getNewPage")),
          ("cancel", "bh policy PlayerLecternPageChangeEvent cancel"),
          ("other", inside("PlayerLecternPageChangeEvent", "event setNewPage 0")),
          ("removed", inside("PlayerLecternPageChangeEvent", "dugItems setItem 0 AIR", "dugItems getItem 0")))),
    # The contents of a replaced block entity drop once, whatever replaces it.
    *({"name": f"set-full-{kind}", "events": ("ItemSpawnEvent", "BlockDropItemEvent"), "steps": [
        *(f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB")),
        "con setblock 2 200 1 chest[type=right]" if kind == "double" else "con setblock 2 200 1 air",
        *(step for steps in SET_FULL.values() for step in (
            f"con setblock 1 200 1 {block}", *steps, "wait 0.3", "con data get block 1 200 1", *QUIET_ITEM_KILL,
            "con setblock 1 200 1 air strict")),
        *(f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB"))]} for kind, block in HOLDING.items()),
    # What a listener takes out of a block or an entity that is about to go is not dropped as well.
    *({"name": f"goes-{how}", "events": GOES_EVENTS, "steps": [
        # The other chest stands at the edge of the explosion, whose random strength decides whether it goes with it.
        "con setblock 2 200 2 air", "con gamemode spectator @a", "con kill @e[type=item]", *steps, "bh call dug getType",
        "bh call dugItems getItem 0", "con setblock 1 200 1 air",
        "con kill @e[type=item]"]}
      for how, steps in (
          ("explosion", [FULL_CHEST, inside("EntityExplodeEvent", "dugItems setItem 0 AIR"), BLAST, "wait 0.3"]),
          ("explosion-block", [FULL_CHEST, inside("EntityExplodeEvent", "dugItems setItem 0 AIR", "dug setType GLASS"), BLAST, "wait 0.3"]),
          ("explosion-pass", [FULL_CHEST, inside("EntityExplodeEvent", "dugItems getItem 0"), BLAST, "wait 0.3"]),
          ("leaves", ["con setblock 1 200 1 oak_leaves[distance=7]", inside("LeavesDecayEvent", "dug setType STONE"),
                      "bh call dug randomTick", "wait 0.3"]),
          ("piston", ["con setblock 1 200 1 pumpkin", inside("BlockPistonExtendEvent", "dug setType AIR"),
                      "con setblock 1 200 0 piston[facing=south]", "con setblock 1 200 -1 redstone_block", "wait 0.5",
                      "con setblock 1 200 -1 air", "wait 0.5", "con setblock 1 200 0 air"]))),
    *({"name": f"goes-{kind}-{how}", "events": GOES_EVENTS, "steps": [
        "con kill @e[type=item]", f"con summon {kind} 5 201 5 " + KILL_DATA["chest_minecart"], policy,
        "con damage @e[tag=bkill,limit=1] 50 minecraft:generic", "wait 0.5", "con kill @e[tag=bkill]", "con kill @e[type=item]"]}
      for kind in ("chest_minecart", "oak_chest_boat")
      for how, policy in (
          ("pass", inside("VehicleDestroyEvent", "bkillItems getItem 0")),
          ("cleared", inside("VehicleDestroyEvent", "bkillItems setItem 0 AIR")))),
    {"name": "goes-item-frame", "events": GOES_EVENTS, "steps": [
        "con setblock -4 202 -4 stone", 'con summon item_frame -4 202 -3 {Tags:["bkill"],Facing:3b,Item:{id:"minecraft:diamond",count:1}}',
        "wait 0.5", inside("HangingBreakEvent", "@tag=bkill setItem AIR"), "con setblock -4 202 -4 air", "wait 6",
        "con kill @e[tag=bkill]", "con kill @e[type=item]"]},
    # The stacks a listener changes while a result is taken: every used recipe has its own extract event.
    *({"name": f"furnace-extract-{how}", "events": ("FurnaceExtractEvent",), "steps": [
        survival(), "bh call playerInventory clear", "con setblock 1 200 1 furnace{Items:[{Slot:2b,id:\"minecraft:iron_ingot\",count:3}]"
        + f",RecipesUsed:{{{used}}}}}", "wait 0.3", "a !use 1 200 1 1", "wait 0.5",
        inside("FurnaceExtractEvent", *calls, "playerInventory getItem 8", "dugItems getItem 2", "playerA getItemOnCursor"),
        click, "wait 0.5", "bh call playerA getItemOnCursor", "a !close", "wait 0.3", "bh call playerInventory getContents",
        "con kill @e[type=experience_orb]", *emptied(3)]}
      for how, click, used, calls in (
          ("none", "a !shift 2", "", ()),
          ("one", "a !shift 2", IRON_USED, ("playerInventory setItem 8 STONEx5",)),
          ("two", "a !shift 2", IRON_USED + ',"minecraft:iron_ingot_from_smelting_iron_ore":10', ("playerInventory setItem 0 STONEx5",)),
          ("fuel", "a !click 2", IRON_USED, ("dugItems setItem 1 COALx5", "playerInventory setItem 0 STONEx5")),
          ("cursor", "a !click 2", IRON_USED, ("playerA setItemOnCursor STONEx5",)),
          ("half", "a !click 2 1", IRON_USED, ("dugItems setItem 2 AIR",)),
          ("result", "a !shift 2", IRON_USED, ("dugItems setItem 2 STONEx5",)))),
    # The experience of a furnace comes with a FurnaceExtractEvent when the click counts what it took, else (a number
    # key, a broken furnace, a grindstone) with a BlockExpEvent.
    *({"name": f"block-exp-{how}", "events": BLOCK_EXP, "steps": [
        survival(), "con experience set pt00000 0 points", "con experience set pt00000 0 levels", "bh call playerInventory clear",
        "con kill @e[type=experience_orb]",
        "con setblock 1 200 1 furnace{Items:[{Slot:2b,id:\"minecraft:iron_ingot\",count:3}]," + f"RecipesUsed:{{{IRON_USED}}}}}", "wait 0.3",
        "a !use 1 200 1 1", "wait 0.5", policy, *click, "wait 1", "bh call playerInventory getContents", "bh call playerA getTotalExperience",
        "a !close", "bh policy BlockExpEvent none", "bh call playerInventory clear", "con kill @e[type=experience_orb]", "con kill @e[type=item]",
        *emptied(3)]}
      for how, policy, click in (
          ("shift", "wait 0", ["a !shift 2"]),
          ("key", "wait 0", ["a !number 2 3"]),
          ("key-more", inside("BlockExpEvent", "event getExpToDrop", "event setExpToDrop 30"), ["a !number 2 3"]),
          ("key-none", inside("BlockExpEvent", "event setExpToDrop 0"), ["a !number 2 3"]),
          ("key-writes", inside("BlockExpEvent", "dugItems setItem 1 COALx5", "playerInventory setItem 0 STONEx5"), ["a !number 2 3"]),
          ("throw", "wait 0", ["a !press throw 2 1"]),
          ("broken", inside("BlockExpEvent", "event getExpToDrop", "dug getType", "event setExpToDrop 30"), [
              *(f"bh call {p} setCanPickupItems false" for p in ("playerA", "playerB")), "con setblock 1 200 1 air destroy", "con kill @e[type=item]",
              *(f"bh call {p} setCanPickupItems true" for p in ("playerA", "playerB"))]))),
    {"name": "block-exp-grindstone", "events": BLOCK_EXP, "steps": [
        survival(), "bh call playerInventory clear", "con kill @e[type=experience_orb]", "con setblock 1 200 1 grindstone[face=floor]",
        "a !use 1 200 1 1", "wait 0.5", 'con item replace entity pt00000 hotbar.0 with diamond_sword[enchantments={"minecraft:sharpness":5}]',
        "wait 0.3", "a !shift 30", "wait 0.3", inside("BlockExpEvent", "dug getType", "event setExpToDrop 7"), "a !shift 2", *CRAFTED, "a !close",
        "con setblock 1 200 1 air", "con kill @e[type=experience_orb]", "bh call playerInventory clear"]},
    # An empty dispenser or dropper: its click and its game event, unless a plugin turns the effect off.
    *({"name": f"dispense-failed-{kind}-{name}", "distinct": True, "events": ("BlockFailedDispenseEvent", "GenericGameEvent"), "steps": [
        "con kill @e[type=item]", f"con setblock 1 200 1 {kind}[facing=up]", "wait 0.5", "clients forget", "bh trace GenericGameEvent", *policy,
        *PULSE, "clients level_event 1001", *PULSE_AFTER[:2]]}
      for kind in ("dispenser", "dropper") for name, policy in (
          ("default", ()), ("on", ("bh policy BlockFailedDispenseEvent set:shouldPlayEffect:0",)),
          ("off", ("bh policy BlockFailedDispenseEvent set:shouldPlayEffect:1",)))),
    # The velocity a plugin gives what is dispensed: an item's movement, a projectile's direction, the place of TNT and vehicles.
    *({"name": f"dispense-velocity-{name}", "events": ("BlockDispenseEvent",), "steps": [
        "con kill @e[type=item]", *before, f'con setblock 1 200 1 {kind}[facing={facing}]{{Items:[{{Slot:0b,id:"minecraft:{item}",count:2}}]}}',
        "wait 0.5", *([f"bh policy BlockDispenseEvent set:setVelocity:{velocity}"] if velocity else []),
        *([inside("ItemSpawnEvent", "eentity getVelocity")] if item == "stone" and velocity else []), *PULSE,
        # Whether it is where it should be: else the first finds none. At once, before the TNT explodes.
        f"con kill @e[type={entity},{where}]", f"con kill @e[type={entity}]",
        *emptied(1), PULSE_AFTER[0], "con kill @e[type=item]", *after]}
      for name, kind, facing, item, entity, velocity, where, before, after in (
          ("item", "dispenser", "up", "stone", "item", "0,0.1,0", "x=1.5,y=202,z=1.5,distance=..9", (), ()),
          ("item-dropper", "dropper", "up", "stone", "item", "0,0.1,0", "x=1.5,y=202,z=1.5,distance=..9", (), ()),
          ("arrow-default", "dispenser", "up", "arrow", "arrow", "", "x=1.5,y=212,z=1.5,distance=..10", (), ()),
          ("arrow", "dispenser", "up", "arrow", "arrow", "1,1,0", "x=6,y=200,z=-3,dx=60,dy=60,dz=9", (), ()),
          ("firework", "dispenser", "up", "firework_rocket", "firework_rocket", "1,0,0", "x=3,y=200,z=-3,dx=60,dy=60,dz=9", (), ()),
          ("tnt-default", "dispenser", "up", "tnt", "tnt", "", "x=1.5,y=201,z=1.5,distance=..1.5", (), ()),
          ("tnt", "dispenser", "up", "tnt", "tnt", "4.5,200,-2.5", "x=4.5,y=200,z=-2.5,distance=..1.5", (), ()),
          ("minecart-default", "dispenser", "south", "minecart", "minecart", "", "x=1.5,y=200,z=2.5,distance=..1", RAIL, RAIL_AFTER),
          ("minecart", "dispenser", "south", "minecart", "minecart", "4.5,200,-2.5", "x=4.5,y=200,z=-2.5,distance=..1", RAIL, RAIL_AFTER),
          ("boat-default", "dispenser", "south", "oak_boat", "oak_boat", "", "x=1.5,y=201,z=2.9,distance=..1.5", POOL, POOL_AFTER),
          ("boat", "dispenser", "south", "oak_boat", "oak_boat", "4.5,200,-2.5", "x=4.5,y=200,z=-2.5,distance=..1", POOL, POOL_AFTER))),
    # Another item a plugin puts on the armor stand in front instead: the slot keeps its own; one nobody can wear is dispensed.
    *({"name": f"dispense-armor-{name}", "events": ("BlockDispenseEvent", "BlockDispenseArmorEvent"), "steps": [
        "con kill @e[type=item]", 'con summon armor_stand 1.5 200 2.5 {Tags:["bworn"]}',
        'con setblock 1 200 1 dispenser[facing=south]{Items:[{Slot:0b,id:"minecraft:iron_helmet",count:1}]}', "wait 0.5",
        *([inside("BlockDispenseArmorEvent", call)] if call else []), *PULSE, "bh call dugItems getItem 0",
        "con data get entity @e[tag=bworn,limit=1] equipment.head.id", f"bh call lying dispense-armor-{name}",
        *PULSE_AFTER, "con kill @e[tag=bworn]"]}
      for name, call in (("default", ""), ("other", "event setItem DIAMOND_HELMET"), ("stone", "event setItem STONE"), ("cancel", "cancel"))),
    # What a listener drops is in the world at once: its spawn event comes inside, and an explosion spares it.
    *({"name": f"drops-now-{how}", "distinct": True, "events": (event, "ItemSpawnEvent", "EntityDamageEvent"), "steps": [
        "con kill @e[type=item]", "con gamemode spectator pt00000", "con gamemode spectator pt00001", *before, inside(event, "world dropItem 2.5,201,1.5 EMERALDx3"), *steps,
        "wait 0.5", 'con execute if entity @e[type=item,nbt={Item:{id:"minecraft:emerald",count:3}}] run say it lies there',
        *after, "con setblock 1 200 1 air", "con kill @e[type=item]"]}
      for how, event, before, steps, after in (
          ("explosion", "EntityExplodeEvent", (), ("con summon tnt 1.5 201 1.5 {fuse:2,explosion_power:1.5f,NoGravity:1b}", "wait 0.5"), ()),
          ("dispense", "BlockPreDispenseEvent", ("con setblock 1 200 1 dropper[facing=up]{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}",),
           ("con setblock 0 200 1 redstone_block", "wait 0.5"), ("con setblock 0 200 1 air",)))),
    *({"name": f"goes-trade-{how}", "events": ("PlayerTradeEvent",), "steps": [
        *NEAR_NPC, survival(), "bh call playerInventory clear", give("STONEx3"),
        "con data merge entity @e[type=villager,limit=1] " + STONE_TRADE, "a !interact {eid:villager}", "wait 1",
        "a !click 30", "a !click 0", "wait 0.3", inside("PlayerTradeEvent", *calls), click, "wait 0.5",
        # Without the payment Paper hands out the result (behave-known.txt): the player's state shows it, not calls every scenario shares.
        *([] if how == "payment" else ["bh call playerA getItemOnCursor"]), "bh call view getItem 0", "bh call view getItem 2", "a !close", "wait 0.3",
        *([] if how == "payment" else ["bh call playerInventory getContents"]),
        "con kill @e[type=item]", "con kill @e[type=experience_orb]", "con data merge entity @e[type=villager,limit=1] "
        '{VillagerData:{profession:"minecraft:none",level:1},Offers:{Recipes:[]}}']}
      for how, click, calls in (
          ("pass", "a !click 2", ("playerInventory getItem 8",)),
          ("set", "a !click 2", ("playerInventory setItem 8 DIRTx5",)),
          ("cursor", "a !click 2", ("playerA setItemOnCursor DIRTx5",)),
          ("payment", "a !click 2", ("view setItem 0 AIR",)),
          ("shift", "a !shift 2", ("playerInventory setItem 8 DIRTx5",)))),
    # How long entities burn that a plugin sets on fire: the ticks are stepped, so every count is exact.
    *({"name": f"fire-{kind}", "events": ("EntityRemoveEvent",), "steps": [
        "con tick freeze", "wait 0.3", f"con summon {kind} 5.5 215 5.5 {{Tags:[bfire],NoGravity:1b{',' if data else ''}{data}}}",
        "bh seq @tag:bfire setFireTicks 50;@tag:bfire getFireTicks;@tag:bfire getMaxFireTicks", FIRE_LEFT[1],
        *(s for ticks in (1, 1, 5) for s in (f"con tick step {ticks}", "wait 0.6", *FIRE_LEFT)),
        "bh seq @tag:bfire setFireTicks 0;@tag:bfire getFireTicks", "con tick step 1", "wait 0.3", *FIRE_LEFT,
        "bh seq @tag:bfire setFireTicks -5;@tag:bfire getFireTicks", "con tick step 1", "wait 0.3", *FIRE_LEFT,
        "con kill @e[tag=bfire]", "con kill @e[type=experience_orb]", "con tick unfreeze", "wait 0.3"]}
      for kind, data in BURNING),
    # Water puts them out.
    *({"name": f"fire-water-{kind}", "events": ("EntityRemoveEvent",), "steps": [
        "con tick freeze", "wait 0.3", "con setblock 5 215 5 water",
        f"con summon {kind} 5.5 215.2 5.5 {{Tags:[bfire],NoGravity:1b{',' if data else ''}{data}}}",
        "bh call @tag:bfire setFireTicks 50", "con tick step 1", "wait 0.4", *FIRE_LEFT, "con tick step 1", "wait 0.4", *FIRE_LEFT,
        "con setblock 5 215 5 air", "con kill @e[tag=bfire]", "con tick unfreeze", "wait 0.3"]}
      for kind, data in BURNING if kind in ("falling_block", "experience_orb", "fireball", "snowball", "firework_rocket")),
    # What a listener reads of the world as a player picks a recipe and gets into bed.
    {"name": "stonecutter-pick", "events": ("PlayerStonecutterRecipeSelectEvent",), "steps": [
        survival(), "con setblock 1 200 1 stonecutter", give("STONEx4", 9), "wait 0.3", "a !use 1 200 1 1", "wait 0.5",
        "a !shift 2", "wait 0.3", inside("PlayerStonecutterRecipeSelectEvent", "dug getType", "playerA getFoodLevel",
                                         "top getItem 0", "event getStonecutterInventory"),
        "a !button 0", "wait 0.5", "bh call top getItem 1", "a !close", "wait 0.3", "con setblock 1 200 1 air"]},
    {"name": "bed-enter", "events": ("PlayerBedEnterEvent", "PlayerBedLeaveEvent", "PlayerSpawnChangeEvent"), "steps": [
        "con advancement grant pt00000 only minecraft:adventure/sleep_in_bed",
        "con setblock 1 200 2 red_bed[part=head,facing=south]", "con setblock 1 200 1 red_bed[part=foot,facing=south]", "wait 0.5",
        *(inside(e, "dug getType", "playerA getFoodLevel") for e in (
            "PlayerBedEnterEvent", "PlayerBedLeaveEvent", "PlayerSpawnChangeEvent")),
        "a !use 1 200 1 1", "wait 1", "bh call playerA wakeup true", "wait 0.5",
        "con setblock 1 200 2 air", "con setblock 1 200 1 air"]},
    # Who hurts a vehicle an arrow hits: the arrow, its shooter the cause.
    {"name": "shoot-vehicles", "events": ("VehicleDamageEvent", "VehicleDestroyEvent"), "steps": [
        s for kind in ("oak_boat", "minecart") for s in (
            survival(), give("BOW"), give("ARROWx8", 9), "con tp pt00000 0.5 200 0.5 0 0",
            f'con summon {kind} 0.5 201.3 4.5 {{Tags:["bveh"],NoGravity:1b}}', *BOW_SHOT, "wait 0.5",
            "con kill @e[tag=bveh]")]},
    # Who hurts an entity: the arrow, the snowball or the TNT, the player behind it the cause.
    {"name": "damage-by-shot", "events": ("EntityDamageEvent", "EntityDamageByEntityEvent"), "steps": [
        survival(), "con tp pt00000 0.5 200 0.5 0 0",
        'con summon zombie 0.5 200 4.5 {Tags:["bshot"],NoAI:1b,Silent:1b,PersistenceRequired:1b,'
        'DeathLootTable:"minecraft:empty"}',
        give("SNOWBALLx4"), "wait 0.3", "a !useitem", "wait 1",
        give("BOW"), give("ARROWx8", 9), *BOW_SHOT, "wait 0.5", "con kill @e[tag=bshot]"]},
    {"name": "damage-by-tnt", "events": ("EntityDamageEvent", "EntityDamageByEntityEvent"), "steps": [
        'con summon zombie 6 212 -8 {Tags:["bshot"],NoAI:1b,NoGravity:1b,Silent:1b,PersistenceRequired:1b,Health:900f,'
        'DeathLootTable:"minecraft:empty",attributes:[{id:"minecraft:max_health",base:900.0}]}', "wait 0.3",
        "con summon tnt 6 212 -6 {fuse:2,owner:[I;1402143059,-1647299399,-1673088660,-367525169]}", "wait 1.5",
        # with an owner a kill within 5 s would still be the player's: its orbs fly off at random
        "con summon tnt 6 212 -6 {fuse:2}", "wait 5", "con kill @e[tag=bshot]"]},
    *(uses(block, item) for block in CLICKED for item in CLICKED_WITH),
    # A swing at a block and at nothing (the player looks down at the platform, then up).
    {"name": "swing-looking", "events": USE_EVENTS, "steps": [
        "a !move 0.5 200 0.5 0 80", "wait 0.3", "quick a !swing", "a !move 0.5 200 0.5 0 -80", "wait 0.3", "quick a !swing"]},
    {"name": "interact-air-cancel", "steps": [give("SNOWBALLx4"), "bh policy PlayerInteractEvent cancel",
                                              "a !useitem", "wait 1"]},
    # A menu a plugin opens for the click itself shows, also when it cancels the click.
    {"name": "interact-open-menu", "steps": [
        give("SHULKER_BOX"), "bh policy PlayerInteractEvent call:playerA:openInventory:@inventory", "a !useitem",
        "wait 1", "a !click 0", "a !click 30", "a !close"]},
    {"name": "interact-open-menu-block", "steps": [
        "bh policy PlayerInteractEvent call:playerA:openInventory:@inventory", "a !use 1 199 1 1", "wait 1",
        "a !click 0", "a !close"]},
    {"name": "interact-open-menu-left", "steps": [
        inside("PlayerInteractEvent", OPEN_MENU), "a !swing", "wait 1", "a !click 0", "a !close"]},
    {"name": "interact-open-menu-left-block", "steps": [
        survival(), "bh call world setType 1 200 1 STONE", inside("PlayerInteractEvent", OPEN_MENU), "a !dig 1 200 1",
        "wait 0.3", "a !abort 1 200 1", "wait 1", "a !click 0", "a !close"]},
    # As NPC plugins do: the menu opens for the click on or the hit against the NPC, which they cancel or not.
    # A click on an entity is one PlayerInteractAtEntityEvent, also for listeners of PlayerInteractEntityEvent.
    {"name": "npc-open-menu", "steps": [
        *NEAR_NPC, inside("PlayerInteractAtEntityEvent", OPEN_MENU), "a !interact {eid:villager}", "wait 1",
        "a !click 0", "a !close"]},
    {"name": "npc-open-menu-cancel", "steps": [
        *NEAR_NPC, give("SNOWBALLx4"), inside("PlayerInteractAtEntityEvent", OPEN_MENU, "cancel"),
        "a !interact {eid:villager}", "wait 1", "a !click 0", "a !click 30", "a !close"]},
    {"name": "npc-open-menu-attack", "steps": [
        *NEAR_NPC, inside("EntityDamageByEntityEvent", OPEN_MENU), "a !attack {eid:villager}", "wait 1",
        "a !click 0", "a !close"]},
    {"name": "npc-open-menu-attack-cancel", "steps": [
        *NEAR_NPC, inside("EntityDamageByEntityEvent", OPEN_MENU, "cancel"), "a !attack {eid:villager}", "wait 1",
        "a !click 0", "a !close"]},
    {"name": "eat", "steps": [survival(), "bh call playerA setFoodLevel 10", give("BREADx3"), "a !useitem",
                              "wait 2.5", "a !release"]},
    {"name": "eat-cancel", "steps": [survival(), "bh call playerA setFoodLevel 10", give("BREADx3"),
                                     "bh policy PlayerItemConsumeEvent cancel", "a !useitem", "wait 2.5"]},
    # A listener stops the use: nothing is eaten.
    {"name": "eat-stop", "steps": [survival(), "bh call playerA setFoodLevel 10", give("BREADx3"),
                                   inside("PlayerItemConsumeEvent", "playerA clearActiveItem"), "a !useitem", "wait 1.8",
                                   "bh call playerInventory getItem 0", "bh call playerA getFoodLevel"]},
    {"name": "api-give", "steps": ["bh call playerInventory addItem #0", "bh call playerInventory addItem #2",
                                   "bh call playerA giveExp 100", "bh call playerA giveExpLevels 3"]},
    # ---------------------------------------------------------------- player
    {"name": "sneak-sprint", "steps": ["a !sneak", "a !unsneak", "a !sprint", "a !unsprint"]},
    {"name": "sneak-cancel", "steps": ["bh policy PlayerToggleSneakEvent cancel", "a !sneak", "a !unsneak"]},
    {"name": "move", "steps": ["a !move 1.5 200 0.5 90 0", "wait 1", "a !move 2.5 200 0.5 90 0", "wait 1"]},
    {"name": "move-cancel", "steps": ["bh policy PlayerMoveEvent cancel", "a !move 1.5 200 0.5 90 0", "wait 1"]},
    {"name": "swing", "steps": ["a !swing", "a !swing"]},
    # The respawned player is the same Player object on Paper: reads and writes of it answer live.
    {"name": "death", "steps": [survival(), give("STONEx5"), "bh call playerA damage 100", "wait 2",
                                "bh call playerA getHeight", "bh call playerA getWidth",
                                "bh call playerA setHealth 10", "bh call playerA getHealth"]},
    {"name": "death-keep", "steps": [survival(), give("STONEx5"), "bh policy PlayerDeathEvent set:setKeepInventory:0",
                                     "bh call playerA setHealth 0", "wait 2"]},
    # The items of a death that a plugin changes in the stacks themselves, takes and gives back, or keeps: each exists once.
    *({"name": f"death-items-{how}", "events": ("PlayerRespawnEvent",), "steps": [
        survival(), "bh call playerB teleport 0.5,120,0.5,world_nether", "wait 2", give("STONEx5"), give("DIRTx3", 9),
        give("IRON_BOOTS", 36), give("STONEx2", 40), "bh call playerA setLevel 3", f"bh death {how}", "wait 0.5",
        "bh call playerA setHealth 0", "wait 1", "bh death count", "rejoin", "wait 1", "bh death total",
        "con summon pig 5.5 200 5.5 {Tags:[\"dpig\"],NoAI:1b}",
        "wait 0.5", "bh call playerA teleport 5.5,200,5.5", "con kill @e[tag=dpig]", "wait 2", "bh death total", "bh death off",
        "con kill @e[type=item]", "bh call playerInventory clear"]}
      for how in ("amounts", "again", "keep")),
    {"name": "death-message", "steps": [survival(), "bh policy PlayerDeathEvent set:deathMessage:0",
                                        "bh call playerA setHealth 0", "wait 2"]},
    # A cancelled death leaves the player as it was, however it dies and whatever listeners changed before.
    *({"name": f"death-cancel-{name}", **({"events": TOTEM_EVENTS} if name == "totem" else {}), "steps": [*MORTAL, f"bh death {how}", *kill, *LIVES]}
      for name, how, kill in (
          ("health", "cancel", ["bh call playerA setHealth 0"]),
          ("damage", "cancel", ["bh call playerA damage 100"]),
          ("kill", "cancel", ["con kill pt00000"]),
          ("command", "cancel", ["con damage pt00000 100 minecraft:magic"]),
          ("changed", "clear+cancel", ["bh call playerA damage 100"]),
          ("rule", "cancel", ["con gamerule keep_inventory true", "bh call playerA damage 100"]),
          # The totem's regeneration heals at once and again after 25 ticks: its end comes well before that.
          ("totem", "cancel", [give("TOTEM_OF_UNDYING", 40), inside("EntityResurrectEvent", "cancel"),
                               "bh call playerA damage 100", "wait 1", "bh death look", "bh call playerA setNoDamageTicks 0",
                               "bh call playerA damage 100", "wait 0.1", "bh call playerA clearActivePotionEffects"]))),
    {"name": "death-cancel-void", "events": MOVED_EVENTS, "steps": [
        *MORTAL, inside("PlayerDeathEvent", "playerA setHealth 7", "cancel", "playerA teleport 0.5,200,0.5"),
        "bh call playerA setHealth 1", "con tp pt00000 0.5 -200 0.5", "wait 1", *LIVES]},
    {"name": "death-cancel-healed", "steps": [
        *MORTAL, inside("PlayerDeathEvent", "event setReviveHealth 7", "playerA setHealth 12", "cancel"),
        "bh call playerA damage 100", *LIVES]},
    {"name": "death-cancel-world", "events": MOVED_EVENTS, "steps": [
        *MORTAL, inside("PlayerDeathEvent", "playerA setHealth 7", "cancel", "playerA teleport 0.5,200,0.5,world_nether"),
        "bh call playerA setGravity false", "bh call playerA damage 100", "wait 1", "bh call playerA getWorld", *LIVES,
        "bh call playerA setGravity true"]},
    # Items, levels and experience of a death, with and without the game rule; new values count without kept levels.
    *({"name": f"death-level-{rule}-{inventory}-{level}", "events": DEATH_EVENTS, "steps": [
        *MORTAL, *AWAY, f"con gamerule keep_inventory {rule}", inside(
            "PlayerDeathEvent", f"event setKeepInventory {inventory}", f"event setKeepLevel {level}", "event setNewLevel 4",
            "event setNewExp 40", "event setNewTotalExp 77", "event setDroppedExp 33"),
        "bh call playerA setHealth 0", "wait 4", *LIVES]}
      for rule in ("false", "true") for inventory in ("false", "true") for level in ("false", "true")),
    {"name": "death-level-no-drop", "events": DEATH_EVENTS, "steps": [
        *MORTAL, *AWAY, inside("PlayerDeathEvent", "event setShouldDropExperience false", "event setNewExp 3"),
        "bh call playerA setHealth 0", "wait 4", *LIVES]},
    *({"name": f"death-keep-items-{rule}", "events": DEATH_EVENTS, "steps": [
        *MORTAL, *AWAY, f"con gamerule keep_inventory {rule}", "bh death keep", inside("PlayerDeathEvent", "event setKeepInventory false"),
        "bh call playerA setHealth 0", "wait 4", *LIVES]} for rule in ("false", "true")),
    {"name": "death-screen", "events": DEATH_EVENTS, "steps": [
        *MORTAL, *AWAY, "con gamerule immediate_respawn false", inside(
            "PlayerDeathEvent", "event deathScreenMessageOverride only_you", "event setShouldPlayDeathSound false"),
        "bh call playerA setHealth 0", "wait 1", *LIVES]},
    # Mobs: a cancelled death keeps them with all they have, else each item exists once.
    *({"name": f"mob-death-cancel-{mob}-{kill}", "steps": [
        "con kill @e[type=item]", f"con summon {CARRIERS[mob]}",
        *(["con summon chicken 5.5 200 5.5 {Tags:[r],NoAI:1b}", "con ride @e[tag=r,limit=1] mount @e[tag=d,limit=1]"]
          if mob == "zombie" else []),
        "wait 0.5", "bh death look d", "bh death cancel", f"bh death {kill} d" if kill != "command" else "con kill @e[tag=d]", "wait 1",
        "bh death look d", "bh death total", "bh death off"]}
      for mob, kill in (("zombie", "health"), ("zombie", "damage"), ("zombie", "kill"), ("zombie", "command"), ("allay", "damage"),
                        ("piglin", "damage"), ("donkey", "damage"), ("stand", "damage"), ("stand", "command"), ("dragon", "command"))),
    *({"name": f"mob-death-{'-'.join(how.split('+'))}-{mob}", "events": ("EntityDeathEvent",), "steps": [
        "con kill @e[type=item]", f"con summon {CARRIERS[mob]}", "wait 0.5",
        f"bh death {how}", "bh death damage d", "wait 2", "bh death look d", "bh death total", "bh death off"]}
      for mob in ("allay", "piglin") for how in ("inventory", "inventory+cancel")),
    # Where a player respawns: what PlayerRespawnEvent knows and sees, and what a listener makes of it.
    {"name": "respawn-moved", "events": RESPAWN_EVENTS, "steps": [
        survival(), "bh policy PlayerRespawnEvent set:setRespawnLocation:5.5,200,5.5", *DIE]},
    {"name": "respawn-moved-world", "events": RESPAWN_EVENTS, "steps": [
        *ANCHOR, "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", "wait 1",
        "bh call playerA setRespawnLocation null", "bh policy PlayerRespawnEvent set:setRespawnLocation:-1.5,200,-1.5,world_nether",
        *DIE, *ANCHOR_AFTER]},
    {"name": "respawn-inside", "events": RESPAWN_EVENTS, "steps": [
        survival(), give("STONEx5"), inside(
            "PlayerRespawnEvent", "playerA getLocation", "playerA isDead", "playerA getHealth", "playerInventory getItem 0",
            "playerInventory setItem 3 BREADx2", "playerA teleport 5.5,200,5.5"),
        "bh call playerA setHealth 0", "con kill @e[type=item]", "wait 2", "bh call playerA getLocation",
        "bh call playerInventory getItem 3", "bh call playerInventory getItem 0"]},
    {"name": "respawn-inside-keep", "events": RESPAWN_EVENTS, "steps": [
        survival(), give("STONEx5"), "con gamerule keep_inventory true", inside(
            "PlayerRespawnEvent", "playerInventory getItem 0", "playerInventory setItem 3 BREADx2"),
        *DIE, "bh call playerInventory getItem 3", "bh call playerInventory getItem 0", "con gamerule keep_inventory false"]},
    {"name": "respawn-bed", "events": RESPAWN_EVENTS, "steps": [survival(), *BED, *DIE]},
    {"name": "respawn-bed-missing", "events": RESPAWN_EVENTS, "steps": [
        survival(), *BED, "con fill 3 200 2 3 200 3 air", *DIE, "bh call playerA getRespawnLocation false"]},
    {"name": "respawn-bed-missing-moved", "events": RESPAWN_EVENTS, "steps": [
        survival(), *BED, "con fill 3 200 2 3 200 3 air", "bh policy PlayerRespawnEvent set:setRespawnLocation:5.5,200,5.5",
        *DIE, "bh call playerA getRespawnLocation false"]},
    {"name": "respawn-anchor", "events": RESPAWN_EVENTS, "steps": [*ANCHOR, *DIE, *ANCHOR_AFTER]},
    {"name": "respawn-anchor-missing", "events": RESPAWN_EVENTS, "steps": [
        *ANCHOR, f"{NETHER} setblock 2 200 2 air", *DIE, *ANCHOR_AFTER]},
    {"name": "respawn-anchor-moved", "events": RESPAWN_EVENTS, "steps": [
        *ANCHOR, "bh policy PlayerRespawnEvent set:setRespawnLocation:5.5,200,5.5", *DIE, *ANCHOR_AFTER]},
    {"name": "respawn-end-portal", "events": RESPAWN_EVENTS, "steps": [
        "con advancement grant pt00000 only minecraft:story/enter_the_end", "bh call playerA setHasSeenWinScreen true",
        "bh call playerA setFlying true",
        "con execute in minecraft:the_end run tp pt00000 2.5 200 2.5", "wait 4",
        "bh policy PlayerRespawnEvent set:setRespawnLocation:5.5,200,5.5",
        "con execute in minecraft:the_end run setblock 2 200 2 end_portal", "wait 2", "bh call playerA getLocation",
        "con execute in minecraft:the_end run tp pt00000 0.5 200 6.5", "wait 2",
        "con execute in minecraft:the_end run setblock 2 200 2 air", "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5",
        "wait 1",
        "con advancement revoke pt00000 only minecraft:story/enter_the_end"]},
    {"name": "respawn-kick", "events": RESPAWN_EVENTS, "steps": [
        survival(), give("STONEx5"), "con gamerule keep_inventory true",
        inside("PlayerRespawnEvent", "playerA kickPlayer bye"), "bh call playerA setHealth 0", "wait 1", "rejoin", "wait 2",
        "bh call playerA getHealth", "bh call playerInventory getItem 0", "con gamerule keep_inventory false"]},
    # A hit within the cool-down of the last fires only when it is stronger. The cool-down is long, as the console's
    # commands can come more than a second apart; no regeneration in between.
    {"name": "hurt-cooldown", "events": ("EntityDamageEvent",), "steps": [
        survival(), "bh call playerA setFoodLevel 10", "bh call playerA setMaximumNoDamageTicks 400",
        "con damage pt00000 3 minecraft:in_wall", "con damage pt00000 3 minecraft:in_wall",
        "con damage pt00000 5 minecraft:in_wall", "wait 0.2",
        "bh call playerA setMaximumNoDamageTicks 20", "bh call playerA setNoDamageTicks 0"]},
    # Damage by a block (the void has none) names the same modifiers as any other.
    {"name": "hurt-cooldown-void", "events": ("EntityDamageEvent", "EntityDamageByBlockEvent"), "steps": [
        survival(), "bh call playerA setFoodLevel 10", "bh call playerA setMaximumNoDamageTicks 400",
        "con damage pt00000 3 minecraft:out_of_world", "con damage pt00000 5 minecraft:out_of_world", "wait 0.2",
        "bh call playerA setMaximumNoDamageTicks 20", "bh call playerA setNoDamageTicks 0"]},
    {"name": "hurt-cooldown-mob", "events": ("EntityDamageEvent", "EntityDamageByEntityEvent"), "steps": [
        "bh call villager setMaximumNoDamageTicks 400",
        "con damage @e[type=villager,limit=1] 3 minecraft:in_wall", "con damage @e[type=villager,limit=1] 3 minecraft:in_wall",
        "bh policy EntityDamageEvent set:setDamage:7", "con damage @e[type=villager,limit=1] 5 minecraft:in_wall", "wait 0.2",
        "bh call villager setMaximumNoDamageTicks 20", "bh call villager setNoDamageTicks 0"]},
    # The causes of damage nobody dealt, of a mob's own damage (poison, dry out, melting) and of blows that reach others.
    {"name": "damage-causes", "events": DAMAGE_EVENTS, "steps": [
        DAMAGED, "bh call @tag:bhurt setMaximumNoDamageTicks 0",
        *(step for kind in ("thrown", "arrow", "mob_attack", "indirect_magic", "in_fire") for step in (
            f"con damage @e[tag=bhurt,limit=1] 1 minecraft:{kind}", "bh call @tag:bhurt getLastDamageCause")),
        "con effect give @e[tag=bhurt] minecraft:poison 2 1", "wait 3", "con kill @e[tag=bhurt]"]},
    {"name": "damage-causes-dry-out", "events": DAMAGE_EVENTS, "distinct": True, "steps": [
        'con summon cod 5.5 200 5.5 {Tags:["bhurt"],NoAI:1b,Silent:1b,Air:-15s}', "wait 1", "con kill @e[tag=bhurt]"]},
    # High above the platform, whose biome stays.
    {"name": "damage-causes-melting", "events": DAMAGE_EVENTS, "distinct": True, "steps": [
        "con fillbiome 0 232 0 15 248 15 minecraft:desert",
        'con summon snow_golem 7.5 240 7.5 {Tags:["bhurt"],NoAI:1b,NoGravity:1b,Silent:1b}', "wait 1", "con kill @e[tag=bhurt]"]},
    {"name": "damage-causes-fangs", "events": DAMAGE_EVENTS, "steps": [
        DAMAGED, 'con summon zombie 9.5 200 9.5 {UUID:[I;1,2,3,9],Tags:["bhurt2"],NoAI:1b,Silent:1b}',
        "con summon evoker_fangs 5.5 200 5.5 {Warmup:0,Owner:[I;1,2,3,9]}", "wait 2", "bh call @tag:bhurt getLastDamageCause",
        "con kill @e[tag=bhurt]", "con kill @e[tag=bhurt2]"]},
    # A piglet: a grown pig a player hit drops one to three experience by chance.
    {"name": "damage-causes-sweep", "events": DAMAGE_EVENTS, "steps": [
        survival(), give("DIAMOND_SWORD"), "con tp pt00000 4.5 200 3.5", DAMAGED,
        'con summon pig 6.3 200 5.5 {Tags:["bhurt2"],NoAI:1b,Silent:1b,Age:-24000}', "wait 1.5",
        "a !attack {eid:@tag:bhurt}", "wait 1",
        "bh call @tag:bhurt2 getLastDamageCause", "con kill @e[tag=bhurt]", "con kill @e[tag=bhurt2]"]},
    # What a plugin set stays in another world and after `loadData`; the last reads show what a death keeps.
    {"name": "hurt-cooldown-api", "events": ("PlayerRespawnEvent",), "steps": [
        survival(), "bh call playerA setMaximumNoDamageTicks 4", "bh call playerA teleport 0.5,200,0.5,world_nether",
        "wait 0.1", "bh call playerA teleport 0.5,200,0.5,world", "wait 1", "bh call playerA getMaximumNoDamageTicks",
        "bh call playerA saveData", "bh call playerA loadData", "bh call playerA getMaximumNoDamageTicks",
        *DIE, "bh call playerA getMaximumNoDamageTicks", "bh call playerA setMaximumNoDamageTicks 20"]},
    {"name": "death-keeps-api", "events": ("PlayerRespawnEvent",), "steps": [
        survival(), *(f"bh call playerA set{name} {value}" for name, value, _ in KEPT_BY_DEATH), *DIE,
        *(f"bh call playerA {'is' if value == 'true' else 'get'}{name}" for name, value, _ in KEPT_BY_DEATH),
        *(f"bh call playerA set{name} {reset}" for name, _, reset in KEPT_BY_DEATH)]},
    {"name": "teleport-api", "steps": ["bh call playerA teleport 5.5,200,5.5", "bh call playerA teleport @pig"]},
    {"name": "teleport-cancel", "steps": ["bh policy PlayerTeleportEvent cancel", "bh call playerA teleport 5.5,200,5.5",
                                          "con tp pt00000 4 200 4"]},
    # The client loads the new world after each change of world (PlayerClientLoadedWorldEvent, at the latest
    # after Paper's 60 ticks of waiting for it).
    {"name": "teleport-nether-loaded", "steps": ["bh call playerA teleport 0.5,120,0.5,world_nether", "wait 4",
                                                 "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-command", "steps": ["con tp pt00000 4.5 200 4.5", "con tp pt00001 pt00000"]},
    {"name": "teleport-nether", "steps": ["bh call playerA teleport 0.5,120,0.5,world_nether", "wait 2",
                                          "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-nether-in-event", "steps": [
        "bh policy PlayerCommandPreprocessEvent call:playerA:teleport:0.5,120,0.5,world_nether", "a /me goes",
        "wait 4", "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-nether-in-swing", "steps": [
        "bh policy PlayerArmSwingEvent call:playerA:teleport:0.5,120,0.5,world_nether", "a !swing", "wait 4",
        "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-nether-async", "steps": ["bh call playerA teleportAsync 0.5,120,0.5,world_nether", "wait 2",
                                                "bh call playerA teleportAsync 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-nether-async-in-event", "steps": [
        "bh policy PlayerCommandPreprocessEvent call:playerA:teleportAsync:0.5,120,0.5,world_nether", "a /me goes",
        "wait 4", "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    {"name": "teleport-nether-async-in-swing", "steps": [
        "bh policy PlayerArmSwingEvent call:playerA:teleportAsync:0.5,120,0.5,world_nether", "a !swing", "wait 4",
        "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    # What a plugin sets of a player in the tick it moves it to another world arrives there, also while the
    # listeners of the world it left read it and write back what they read (the probe).
    *({"name": f"values-after-world-change-{mode}", "events": MOVED_VALUE_EVENTS, "steps": [
        "bh seq " + ";".join(["playerA teleport 0.5,200,0.5,world_nether", f"playerA setGameMode {mode.upper()}",
                              "playerA setAllowFlight true", "playerA setFlying true", "playerA setFoodLevel 10"]),
        "wait 4", "bh seq " + ";".join(["playerA teleport 0.5,200,0.5,world", *(f"playerA {c}" for c in SET_ON_ARRIVAL),
                                        "playerInventory setItem 5 STONEx5", "playerInventory setHeldItemSlot 5", *GOT_ON_ARRIVAL]),
        "wait 4", "bh seq " + ";".join(GOT_ON_ARRIVAL)]} for mode in ("creative", "survival")),
    # A player that changes worlds has its real health, levels and items in every event of the change, and what a
    # listener writes there reaches its one inventory. Also one that is kicked in the middle of it.
    *({"name": f"change-world-{name}", "events": CHANGE_EVENTS + ARRIVAL_EVENTS.get(event, ()), "steps": [
        survival(), "bh call playerA setFoodLevel 10", "bh call playerA setLevel 3", *FILLED, *TO_NETHER_READY,
        # The player's own: chunks around the platform bring entities of the generated world at any time.
        inside(event, *(ON_ARRIVAL if event in ARRIVAL_EVENTS else ()), *IN_CHANGE, at="pt00000" if name in ("leaves", "arrives", "joins") else None), *step, "wait 2", *AFTER_CHANGE,
        *(() if back is None else (inside(event, *IN_CHANGE), *back, "wait 2", *AFTER_CHANGE)), *HOME_FROM_NETHER]}
      for name, event, step, back in (
          ("teleport", "PlayerTeleportEvent", (GO_NETHER,), (GO_HOME,)),
          ("changed", "PlayerChangedWorldEvent", (GO_NETHER,), (GO_HOME,)),
          ("async", "PlayerChangedWorldEvent", ("bh call playerA teleportAsync 0.5,200,0.5,world_nether",), None),
          ("menu", "InventoryCloseEvent", ("bh call playerA openInventory @inventory", "wait 0.3", GO_NETHER), None),
          ("leaves", "EntityRemoveFromWorldEvent", (GO_NETHER,), None),
          ("arrives", "EntityAddToWorldEvent", (GO_NETHER,), None),
          ("joins", "EntityAddToWorldEvent", ("con forceload add -16 -16 15 15", "rejoin", "con forceload remove all"), None),
          ("respawn", "PlayerPostRespawnEvent", (GO_NETHER, "wait 1", f"{NETHER} gamerule keep_inventory true", "bh call playerA setHealth 0"), None))),
    # What a listener takes out of the inventory and hands out as the player joins is there once, also after the next join.
    {"name": "change-world-joins-takes", "events": ("PlayerJoinEvent",), "steps": [
        survival(), *FILLED, "con kill @e[type=item]", inside("EntityAddToWorldEvent", "playerInventory setItem 0 AIR",
        "world dropItem 4.5,201,-3.5 STONEx5", "playerInventory setItem 3 BREADx2", at="pt00000"), "rejoin", "wait 2",
        "bh call playerInventory getContents", "bh call lying change-world-joins-takes", "rejoin", "wait 2",
        "bh call playerInventory getContents", "con kill @e[type=item]"]},
    {"name": "change-world-kick", "events": CHANGE_EVENTS, "steps": [
        survival(), "bh call playerA setFoodLevel 10", *FILLED, *TO_NETHER_READY,
        inside("PlayerChangedWorldEvent", "playerInventory setItem 3 BREADx2", "playerA kickPlayer bye"), GO_NETHER, "wait 1", "bh policy clear", "rejoin", "wait 2",
        *AFTER_CHANGE, *HOME_FROM_NETHER]},
    *({"name": f"change-world-portal-{event}", "events": CHANGE_EVENTS + ("PlayerPortalEvent", "PortalCreateEvent"), "steps": [
        "bh call playerA setFoodLevel 10", *FILLED, *TO_NETHER_READY, "con fill -7 199 -6 -4 203 -6 obsidian",
        "con fill -6 200 -6 -5 202 -6 nether_portal[axis=x]", inside(event, *IN_CHANGE), "bh call playerA teleport -5.5,200,-5.5", "wait 4",
        *AFTER_CHANGE, *HOME_FROM_NETHER, "wait 3"]} for event in ("PlayerPortalEvent", "PortalCreateEvent", "EntityPortalEnterEvent")),
    # The viewer of a chest in another world: the events of that world read and write the player that looks into it.
    *({"name": f"far-chest-viewer-{event}", "events": MENU_EVENTS, "steps": [
        survival(), "bh call playerA setFoodLevel 10", *FILLED, *FAR,
        f'{NETHER} setblock 1 200 1 barrel{{Items:[{{Slot:0b,id:"minecraft:stone",count:8}}]}}', "bh hand open", "wait 0.5",
        inside(event, *IN_CHANGE), "a !click 0", "wait 0.3", "a !click 1", "wait 0.3", "a !close", "wait 0.5", "bh policy clear",
        *AFTER_CHANGE, "con kill @e[type=item]", *HOME_AGAIN]} for event in ("InventoryClickEvent", "InventoryCloseEvent", "GenericGameEvent")),
    {"name": "read-other-world-in-event", "steps": [
        "bh call playerB teleport 0.5,120,0.5,world_nether", survival(), "bh call playerA setFoodLevel 10",
        give("BREADx3"), "wait 1", "bh policy PlayerItemConsumeEvent call:playerB:getLocation", "a !useitem",
        "wait 2.5", "bh policy PlayerItemConsumeEvent call:playerB:getFoodLevel", "a !useitem", "wait 2.5",
        # Until the 60 ticks the client has to load the world are over.
        "bh call playerB teleport 3.5,200,0.5,world", "wait 4"]},
    {"name": "gamemode", "steps": ["bh call playerA setGameMode SURVIVAL", "con gamemode adventure pt00000",
                                   "bh call playerA setGameMode SPECTATOR", "bh call playerA setGameMode CREATIVE"]},
    {"name": "gamemode-cancel", "steps": ["bh policy PlayerGameModeChangeEvent cancel",
                                          "bh call playerA setGameMode SURVIVAL", "con gamemode adventure pt00000"]},
    {"name": "food-health", "steps": [survival(), "bh call playerA setFoodLevel 5", "bh call playerA setHealth 10",
                                      "bh call playerA setSaturation 0", "bh call playerA setExhaustion 3.9"]},
    {"name": "exp-level", "steps": ["bh call playerA giveExp 50", "bh call playerA setLevel 5", "bh call playerA setExp 0.5"]},
    {"name": "potion", "steps": ["bh call playerA addPotionEffect #0", "con effect give pt00000 minecraft:poison 5 1",
                                 "con effect clear pt00000"]},
    {"name": "potion-cancel", "steps": ["bh policy EntityPotionEffectEvent cancel", "bh call playerA addPotionEffect #0"]},
    {"name": "advancement", "steps": ["con advancement grant pt00000 only minecraft:story/mine_stone",
                                      "con advancement revoke pt00000 only minecraft:story/mine_stone"]},
    {"name": "fly", "steps": ["bh call playerA setFlying true", "bh call playerA setFlying false",
                              "bh call playerA setAllowFlight false", "bh call playerA setFlying true"]},
    {"name": "visibility", "steps": ["bh call playerA hidePlayer #0 @playerB", "wait 1",
                                     "bh call playerA showPlayer #0 @playerB"]},
    {"name": "display-names", "steps": ["bh call playerA displayName Shown", "bh call playerA playerListName Listed",
                                        "a hi with display name"]},
    # The probe's other paths (examples/behave Probe.java): a plugin message (its listener, then an
    # asynchronous task), the console with each scheduler and an own thread, a plugin command of a
    # player and of a command block, a world of a plugin generator created inside a listener.
    {"name": "probe-plugin-message", "steps": ["a !payload behave:probe 01", "wait 1"]},
    {"name": "probe-paths", "steps": ["bh probe-paths", "wait 1"]},
    {"name": "probe-commands", "steps": ["a /bcmd probe", 'con setblock 4 200 -4 command_block{Command:"bcmd probe"}',
                                         "con setblock 4 200 -3 redstone_block", "wait 1"]},
    {"name": "probe-world-in-event", "steps": ["a /bcmd probe-world", "wait 2"]},
    # Taking writes inside events (a plugin removes, empties or gives where the event's own code
    # still holds the object): nothing may be copied or lost.
    {"name": "take-interact-remove-give", "steps": [inside("PlayerInteractAtEntityEvent", "pig remove",
                                                           "playerInventory setItem 5 STONEx1"),
                                                    "a !interact {eid:pig}", "wait 1"]},
    {"name": "take-pickup-remove", "steps": [survival(), "bh policy EntityPickupItemEvent call:item:remove",
                                             "bh call item setPickupDelay 0", "bh call playerA teleport 5.5,200,5.5",
                                             "wait 2"]},
    {"name": "take-place-empty-slot", "steps": [survival(), give("OAK_LOGx4"),
                                                "bh policy BlockPlaceEvent call:playerInventory:setItem:0:null",
                                                "a !use 1 199 1 1", "wait 1"]},
    {"name": "take-drop-empty-slot", "steps": [survival(), give("STONEx10"),
                                               "bh policy PlayerDropItemEvent call:playerInventory:setItem:0:null",
                                               "a !drop", "wait 1"]},
    {"name": "messages", "steps": ["bh call playerA sendMessage hello_message", "bh call playerA sendActionBar bar_text",
                                   "bh call server broadcast server_text", "wait 1"]},
    # ---------------------------------------------------------------- entities
    {"name": "attack-pig", "steps": ["a !attack {eid:pig}", "wait 0.6", "a !attack {eid:pig}", "wait 1"]},
    {"name": "attack-cancel", "steps": ["bh policy EntityDamageByEntityEvent cancel", "a !attack {eid:pig}", "wait 1"]},
    {"name": "attack-survival", "steps": [survival(), give("DIAMOND_SWORD"), "a !attack {eid:zombie}", "wait 1"]},
    # The victim's natural regeneration heals it 10 and 20 ticks after the hit (back to full health):
    # the wait covers both, else where the window ends decides about the second one.
    {"name": "attack-player", "steps": [survival(), survival("playerB"), "a !attack {eid:pt00001}", "wait 1.5"]},
    {"name": "interact-villager", "steps": ["a !interact {eid:villager}", "wait 1", "a !close"]},
    {"name": "interact-cancel", "steps": ["bh policy PlayerInteractAtEntityEvent cancel", "a !interact {eid:villager}",
                                          "wait 1"]},
    {"name": "interact-stand", "steps": [give("DIAMOND_SWORD"), "a !interact {eid:stand}", "wait 1"]},
    {"name": "ride-cart", "steps": ["a !interact {eid:cart}", "wait 1", "a !sneak", "wait 1", "a !unsneak"]},
    {"name": "ride-cancel", "steps": ["bh policy VehicleEnterEvent cancel", "a !interact {eid:cart}", "wait 1"]},
    *STEERED,
    {"name": "break-cart", "steps": ["a !attack {eid:cart}", "wait 1"]},
    {"name": "entity-death", "steps": ["bh call pig setHealth 0", "wait 1.5"]},
    {"name": "entity-remove", "steps": ["bh call pig remove", "bh call zombie remove", "wait 1"]},
    # Half a second apart, the second hit would land right where the first one's damage cooldown ends
    # (10 ticks): the reset keeps the outcome out of the harness's timing.
    {"name": "entity-damage-api", "steps": ["bh call zombie damage 3", "bh call zombie setNoDamageTicks 0",
                                            "bh call zombie damage 2 @playerA",
                                            "bh call pig setFireTicks 40", "wait 1"]},
    {"name": "spawn-api", "steps": ["bh call world spawnEntity 0.5,200,6.5 COW", "bh call world spawnEntity 2.5,200,6.5 ZOMBIE",
                                    "bh call world dropItem 4.5,201,6.5 STONEx3", "wait 1"]},
    {"name": "spawn-cancel", "steps": ["bh policy CreatureSpawnEvent cancel", "bh call world spawnEntity 0.5,200,6.5 COW",
                                       "con summon pig 1 200 6"]},
    {"name": "summon", "steps": ["con summon cow 1 200 6", "con summon zombie 3 200 6 {NoAI:1b}", "wait 1"]},
    {"name": "tnt", "steps": ["con summon tnt 6 212 -6 {fuse:2}", "wait 2"]},
    {"name": "tnt-cancel", "steps": ["bh policy ExplosionPrimeEvent cancel", "con summon tnt 6 212 -6 {fuse:2}", "wait 2"]},
    {"name": "lightning", "steps": ["bh call world strikeLightningEffect 6.5,200,6.5", "bh call world strikeLightning 6.5,200,6.5",
                                    "wait 1"]},
    # The bolt is the damager of whatever it hits, without a direct entity in the damage source. How often it
    # flashes is random, and so is the fire around it, whose damage is left out.
    {"name": "lightning-damage", "events": ("EntityDamageByEntityEvent", "VehicleDamageEvent"), "distinct": True, "steps": [
        *FIREPROOF, "con tp pt00000 4.5 200 -8.5", "wait 0.5", "con summon lightning_bolt 4.5 200 -8.5", "wait 1",
        "con tp pt00000 0.5 200 0.5", *(s for i, kind in enumerate((
            "cow", "turtle", "oak_boat", "minecart", 'item {Item:{id:"minecraft:stone",count:1},PickupDelay:200}')) for s in (
            f"con summon {kind.split(' ')[0]} {i * 10 - 20}.5 230 -12.5 " + (kind.split(" ", 1)[1] if " " in kind else "{")[:-1 if " " in kind else None]
            + (',' if " " in kind else "") + 'Tags:["bbolt"],NoGravity:1b,NoAI:1b,Silent:1b,DeathLootTable:"minecraft:empty"}',
            f"con summon lightning_bolt {i * 10 - 20}.5 230 -12.5", "wait 1", *QUIET_BOLT_KILL)),
        *AFTER_BOLT]},
    {"name": "lightning-damage-cancel", "events": ("EntityDamageByEntityEvent",), "distinct": True, "steps": [
        *FIREPROOF, "bh policy EntityDamageByEntityEvent cancel", "con summon lightning_bolt 0.5 200 0.5", "wait 1",
        "bh call playerA getHealth", *AFTER_BOLT]},
    {"name": "lightning-cause", "events": ("EntityDamageByEntityEvent",), "distinct": True, "steps": [
        *FIREPROOF, inside("EntityDamageByEntityEvent", "damager getCausingPlayer", "damager setCausingPlayer @playerA",
                            "damager getCausingPlayer", "damager getCausingEntity"),
        "bh call world strikeLightning 0.5,200,0.5", "wait 1", *AFTER_BOLT]},
    {"name": "pearl-damage", "events": DAMAGED, "steps": [
        survival(), "con tp pt00000 0.5 200 0.5 0 0", "con fill -1 200 4 1 203 4 stone", give("ENDER_PEARLx2"), "wait 0.3",
        "a !useitem", "wait 1.5", "bh call playerA getHealth", "con fill -1 200 4 1 203 4 air",
        # where a thrown pearl lands is random by a few hundredths
        "con tp pt00000 0.5 200 0.5"]},
    *({"name": f"interaction-hit{how}", "events": DAMAGED, "steps": [
        'con summon interaction 0.5 201 2.5 {Tags:["bhit"],width:1f,height:1f}', "wait 0.5",
        *([] if not how else ["bh policy EntityDamageByEntityEvent cancel"]), "a !attack {eid:@tag:bhit}", "wait 0.5",
        "con execute if data entity @e[tag=bhit,limit=1] attack run say remembered", "con kill @e[tag=bhit]"]} for how in ("", "-cancel")),
    # The fire an end crystal keeps below it where a dragon fight is.
    *({"name": f"crystal-fire{how}", "events": (), "steps": [
        "con advancement grant pt00000 only minecraft:story/enter_the_end", "bh call playerA setFlying true",
        "con execute in minecraft:the_end run tp pt00000 2.5 200 2.5", "wait 4",
        "con execute in minecraft:the_end run setblock 2 199 6 obsidian",
        inside("BlockIgniteEvent", "event getCause", "event getIgnitingEntity", "event getIgnitingBlock", "event getPlayer",
               *(["cancel"] if how else [])),
        'con execute in minecraft:the_end run summon end_crystal 2.5 200 6.5 {Tags:["bfire"]}', "wait 1",
        "con execute in minecraft:the_end if block 2 200 6 fire run say burns",
        "con execute in minecraft:the_end run kill @e[tag=bfire]", "con execute in minecraft:the_end run setblock 2 200 6 air",
        "con execute in minecraft:the_end run setblock 2 199 6 air", "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5",
        "wait 1", "con advancement revoke pt00000 only minecraft:story/enter_the_end"]} for how in ("", "-cancel")),
    # The fire of a dispenser.
    *({"name": f"dispenser-fire{how}", "events": ("BlockIgniteEvent",), "steps": [
        'con setblock 1 200 1 dispenser[facing=up]{Items:[{Slot:0b,id:"minecraft:flint_and_steel",count:1}]}',
        *([] if not how else ["bh policy BlockIgniteEvent cancel"]), "con setblock 0 200 1 redstone_block", "wait 0.5",
        "bh call dugItems getItem 0", "con execute if block 1 201 1 fire run say burns", "con setblock 1 201 1 air",
        "con setblock 0 200 1 air", "con setblock 1 200 1 air"]} for how in ("", "-cancel")),
    # The block a spread, a fire and a damage come from. Everything that spreads has one free place.
    grows("grass", "setblock 16 229 -10 grass_block", "setblock 17 229 -10 dirt", at="16,229,-10"),
    grows("kelp", "fill 15 230 -11 17 232 -9 glass", "fill 16 230 -10 16 231 -10 water", "setblock 16 230 -10 kelp[age=0]"),
    grows("twisting-vines", "setblock 16 230 -10 twisting_vines[age=0]", "setblock 16 232 -10 stone"),
    grows("weeping-vines", "setblock 16 233 -10 stone", "setblock 16 232 -10 weeping_vines[age=0]", "setblock 16 230 -10 stone", at="16,232,-10"),
    grows("bamboo", "setblock 16 229 -10 dirt", "setblock 16 230 -10 bamboo_sapling", "setblock 16 232 -10 glass"),
    grows("amethyst", "setblock 16 230 -10 budding_amethyst", "fill 15 230 -11 17 230 -9 stone replace air"),
    grows("vine", "fill 15 230 -11 17 232 -9 stone", "fill 16 230 -10 16 231 -10 air", "setblock 16 231 -10 vine[north=true]", at="16,231,-10",
          steps=(inside("BlockSpreadEvent", "event getBlock", "event getSource"),)),
    *({"name": f"source-{name}", "events": (), "steps": [
        *APART, *(f"con {b}" for b in built), "bh trace BlockSpreadEvent", inside(
            event, "event getBlock", "event getSource" if event == "BlockSpreadEvent" else "event getIgnitingBlock", "cancel"),
        *ticks("16,230,-10", call, 20), *APART_AFTER]} for name, event, call, built in (
            ("lava-fire", "BlockIgniteEvent", "randomTick", (
                "fill 15 230 -11 17 230 -9 stone", "setblock 16 230 -10 lava", "setblock 17 230 -10 oak_planks")),
            # Fire on a block that keeps it, next to one free place above something that burns.
            *((f"fire-{how}", event, "tick", (
                "setblock 16 229 -10 netherrack", "setblock 17 229 -10 oak_leaves[persistent=true]", "setblock 16 230 -10 fire"))
              for how, event in (("ignites", "BlockIgniteEvent"), ("spreads", "BlockSpreadEvent"))))),
    # Which of the places around it an explosion lights is random; the first event stands for all.
    # It takes no blocks: no BlockExplodeEvent.
    {"name": "source-explosion", "events": ("BlockExplodeEvent",), "steps": [
        *APART, inside("BlockIgniteEvent", "event getCause", "event getIgnitingEntity", "event getIgnitingBlock", "event getPlayer"),
        "bh call world createExplosion 16.5,230,-9.5 3 true false", "wait 0.3", *APART_AFTER]},
    hurts("cactus", "230 -10 cactus", "setblock 16 229 -10 sand", still="", wait=1),
    hurts("bush", "230 -10 sweet_berry_bush[age=3]", still=",Motion:[0.3d,0d,0d]", wait=1),
    hurts("campfire", "230 -10 campfire[lit=true]", y="230.5"),
    hurts("magma", "229 -10 magma_block", still="", wait=1),
    hurts("lava", "230 -10 lava", "fill 15 230 -11 17 230 -9 stone"),
    hurts("fire", "230 -10 fire", "setblock 16 229 -10 netherrack"),
    hurts("stalagmite", "229 -10 smooth_stone", "setblock 16 230 -10 pointed_dripstone[vertical_direction=up,thickness=tip]", y="234", still=""),
    # A conduit's frame around it; the zombie stands in the water beside it.
    hurts("conduit", None, "fill 14 230 -12 18 234 -8 water", "fill 14 230 -10 18 234 -10 prismarine",
          "fill 15 231 -10 17 233 -10 water", "fill 16 230 -12 16 234 -8 prismarine", "fill 16 231 -11 16 233 -9 water",
          "fill 14 232 -12 18 232 -8 prismarine", "fill 15 232 -11 17 232 -9 water", "setblock 16 232 -10 conduit[waterlogged=true]",
          "fill 13 230 -13 19 234 -13 glass", "fill 13 230 -7 19 234 -7 glass", "fill 13 230 -13 13 234 -7 glass",
          "fill 19 230 -13 19 234 -7 glass", mob="drowned", y="231"),
    {"name": "hurts-anchor", "events": ("EntityDamageEvent", "EntityDamageByBlockEvent", "BlockExplodeEvent"), "distinct": True, "steps": [
        *APART, "con setblock 16 230 -10 respawn_anchor[charges=1]",
        'con summon cow 18.5 230 -9.5 {Tags:["bbolt"],NoAI:1b,Silent:1b,DeathLootTable:"minecraft:empty"}',
        "bh call playerA setCanPickupItems false",
        "bh call playerA setFlying true", "con tp pt00000 16.5 230 -12.5", "wait 1", give("AIR"), "a !use 16 230 -10 2", "wait 0.2",
        "con tp pt00000 0.5 200 0.5", *QUIET_BOLT_KILL, *APART_AFTER, "wait 1", "bh call playerA setCanPickupItems true"]},
    # Explosions: the damage comes first, then the event, only where blocks are touched.
    blast("tnt", "con " + IN_BLAST.format("tnt", ",fuse:1")),
    blast("tnt-inside", inside("EntityExplodeEvent", "@tag=bbolt getHealth", "event getYield"), "con " + IN_BLAST.format("tnt", ",fuse:1")),
    blast("tnt-cancel", "con " + IN_BLAST.format("tnt", ",fuse:1"), before=("bh policy EntityExplodeEvent cancel",)),
    blast("tnt-yield", "con " + IN_BLAST.format("tnt", ",fuse:1"), before=("bh policy EntityExplodeEvent set:setYield:1",)),
    blast("creeper", "con " + IN_BLAST.format("creeper", ",ignited:1b,Fuse:1s"), wait=2),
    blast("creeper-no-griefing", "con gamerule mob_griefing false", "con " + IN_BLAST.format("creeper", ",ignited:1b,Fuse:1s"), "wait 2",
          "con gamerule mob_griefing true"),
    blast("fireball", "con " + IN_BLAST.format("fireball", ",Motion:[0d,-0.5d,0d],ExplosionPower:3b"),
          # Its fire is random.
          events=("EntityExplodeEvent", "EntityDamageByEntityEvent")),
    blast("wither-skull", "con " + IN_BLAST.format("wither_skull", ",Motion:[0d,-0.5d,0d]")),
    blast("wind-charge", "con " + IN_BLAST.format("wind_charge", ",Motion:[0d,-0.5d,0d]")),
    blast("tnt-cart", "con " + IN_BLAST.format("tnt_minecart", ",fuse:1")),
    blast("crystal", "con " + IN_BLAST.format("end_crystal", ""), "wait 0.2", "con damage @e[tag=bboom,limit=1] 1"),
    blast("api", "bh call world createExplosion 16.5,230,-9.5 3 false true"),
    blast("api-cancel", "bh call world createExplosion 16.5,230,-9.5 3 false true", before=("bh policy BlockExplodeEvent cancel",)),
    blast("api-harmless", "bh call world createExplosion 16.5,230,-9.5 3 false false"),
    blast("api-source", "bh call world createExplosion 16.5,230,-9.5 3 false true @playerB"),
    blast("api-source-harmless", "bh call world createExplosion 16.5,230,-9.5 3 false false @playerB"),
    # What an explosion pushes (Bukkit's and Paper's event of it), and who is behind it.
    blast("push-tnt", "con " + IN_BLAST.format("tnt", ",fuse:1"), events=PUSHED),
    blast("push-tnt-owner", "con " + IN_BLAST.format("tnt", ",fuse:60"), "bh call @tag:bboom setSource @playerA", wait=4, events=PUSHED),
    blast("push-creeper", "con " + IN_BLAST.format("creeper", ",ignited:1b,Fuse:1s"), wait=2, events=PUSHED),
    blast("push-api", "bh call world createExplosion 16.5,230,-9.5 3 false true", events=PUSHED),
    blast("push-api-source", "bh call world createExplosion 16.5,230,-9.5 3 false true @playerB", events=PUSHED),
    blast("push-crystal", "con " + IN_BLAST.format("end_crystal", ""), "wait 0.2", "con damage @e[tag=bboom,limit=1] 1", events=PUSHED),
    # An item, an orb and a cart are pushed too, without an event.
    blast("push-others", 'con summon item 15.5 230 -8.5 {Tags:["bbolt"],Item:{id:"minecraft:netherite_ingot",count:1},Health:500s,PickupDelay:200}',
          'con summon minecart 17.5 230 -7.5 {Tags:["bbolt"]}', "con " + IN_BLAST.format("tnt", ",fuse:1"), events=PUSHED),
    # Whether the pushed cow moved: cancelled, or pushed by what the listener sets (0,1,0).
    *(blast(f"push-{how}", 'con summon cow 18.5 230 -8.5 {Tags:["bbolt"],Silent:1b,Health:200f,attributes:[{id:"minecraft:max_health",base:200d},'
            '{id:"minecraft:movement_speed",base:0d}],DeathLootTable:"minecraft:empty"}', policy,
            "con " + IN_BLAST.format("tnt", ",fuse:1"), "wait 0.2",
            "con execute positioned 18.5 230 -8.5 if entity @e[tag=bbolt,distance=..0.05] run say stayed",
            "con execute positioned 18.5 231.2 -8.5 if entity @e[tag=bbolt,dx=0,dy=3,dz=0] run say rose", events=PUSHED)
      for how, policy in (("cancel", "bh policy EntityKnockbackEvent cancel"), ("up", "bh policy EntityKnockbackByEntityEvent(paper) set:setKnockback:0"))),
    # The smash of a mace pushes what is around its target.
    *({"name": f"mace-smash{how}", "events": PUSHED, "distinct": True, "steps": [
        *APART, survival(), give("MACE"),
        *(f'con summon cow {x}.5 230 {z}.5 {{Tags:["bbolt"],Silent:1b,NoAI:1b,Health:900f,attributes:[{{id:"minecraft:max_health",base:900d}}]}}'
          for x, z in ((16, -10), (18, -10), (16, -8))),
        "con tp pt00000 15.5 236 -9.5", "wait 0.55", "a !attack {eid:@tag:bbolt}", *policy, "wait 1", "bh policy clear",
        *QUIET_BOLT_KILL, *APART_AFTER, "con tp pt00000 0.5 200 0.5"]} for how, policy in (("", ()),)),
    # What sets off TNT: another TNT, a burning arrow without a shooter, the API's explosion.
    *({"name": f"lit-{how}", "events": ("TNTPrimeEvent", "TNTPrimeEvent(paper)", "EntityChangeBlockEvent", "EntityIgniteEvent", "CreeperIgniteEvent"), "distinct": True,
       "steps": [*APART, "con setblock 16 230 -10 tnt", *steps, "wait 1", *blocks("16,230,-10"), "con kill @e[type=tnt]", *QUIET_BOLT_KILL,
                 *APART_AFTER]} for how, steps in (
        ("chain", ("con summon tnt 17.5 230 -9.5 {fuse:1}",)),
        ("chain-owner", ('con summon tnt 17.5 230 -9.5 {fuse:60,Tags:["bboom"]}', "bh call @tag:bboom setSource @playerA", "wait 3")),
        ("chain-api", ("bh call world createExplosion 17.5,230,-9.5 2 false true",)),
        ("arrow", ('con summon arrow 16.5 232 -9.5 {Fire:200s,Motion:[0.0d,-1.0d,0.0d]}',)),
        ("arrow-cancel", ("bh policy TNTPrimeEvent cancel", 'con summon arrow 16.5 232 -9.5 {Fire:200s,Motion:[0.0d,-1.0d,0.0d]}')),
        ("redstone", ("con setblock 16 231 -10 redstone_block",)),
        ("creeper", ('con summon creeper 18.5 230 -9.5 {Tags:["bbolt"],NoAI:1b,Fuse:200s}', give("FLINT_AND_STEEL"),
                     "con tp pt00000 16.5 230 -12.5", "wait 0.3", "a !interact {eid:@tag:bbolt}", "wait 0.3", "con tp pt00000 0.5 200 0.5")))),
    # The TNT a sulfur cube swallowed: its fuse is lit, or not.
    *({"name": f"lit-cube{how}", "events": ("TNTPrimeEvent", "EntityIgniteEvent"), "distinct": True, "steps": [
        *APART, 'con summon sulfur_cube 16.5 230 -9.5 {Tags:["bbolt"],NoAI:1b,Silent:1b,Size:1,equipment:{body:{id:"minecraft:tnt",count:1}}}',
        give("FLINT_AND_STEEL"), *policy, "con tp pt00000 16.5 230 -12.5", "wait 0.5", "a !interact {eid:@tag:bbolt}", "wait 0.5",
        "con execute if entity @e[tag=bbolt,nbt={fuse:-1}] run say not lit", *QUIET_BOLT_KILL, *APART_AFTER, "con tp pt00000 0.5 200 0.5"]}
      for how, policy in (("", ()), ("-cancel", ("bh policy EntityIgniteEvent cancel",)))),
    # The bolt that turns a mob into another one, and what it is called when it was asked for.
    *({"name": f"zap-{mob}", "events": ("PigZapEvent", "EntityZapEvent", "EntityTransformEvent", "CreeperPowerEvent"), "distinct": True, "steps": [
        *APART, f'con summon {mob} 16.5 230 -9.5 {{Tags:["bbolt"],NoAI:1b,Silent:1b}}', "con summon lightning_bolt 16.5 230 -9.5", "wait 1",
        "con kill @e[type=witch]", "con kill @e[type=zombified_piglin]", *QUIET_BOLT_KILL, *APART_AFTER]} for mob in ("pig", "villager", "creeper")),
    # A dragon egg: where it goes is random.
    *({"name": f"egg-{how}", "events": (), "distinct": True, "steps": [
        *APART, "con setblock 16 230 -10 dragon_egg", "con tp pt00000 16.5 230 -12.5", "wait 0.3",
        inside("BlockFromToEvent", "event getBlock", "event getFace", *then, at="16,230,-10"), do, "wait 0.5", *blocks("16,230,-10"),
        "con fill 0 222 -26 32 238 6 air replace dragon_egg", *APART_AFTER, "con tp pt00000 0.5 200 0.5"]}
      for how, do, then in (("use", "a !use 16 230 -10 2", ()), ("cancel", "a !use 16 230 -10 2", ("cancel",)))),
    # A cushion is placed, and breaks: no events of hanging entities.
    *({"name": f"cushion-{how}", "events": ("EntityPlaceEvent", "HangingPlaceEvent", *BROKEN), "distinct": True, "steps": [
        *APART, "con tp pt00000 16.5 230 -12.5", *before, "wait 0.3", *steps, "wait 0.5",
        "con execute if entity @e[type=cushion] run say there", "bh policy clear", "con kill @e[type=cushion]", *APART_AFTER,
        "con tp pt00000 0.5 200 0.5"]} for how, before, steps in (
        ("place", (give("RED_CUSHIONx2"),), ("a !use 16 229 -10 1",)),
        ("place-cancel", (give("RED_CUSHIONx2"), "bh policy EntityPlaceEvent cancel"), ("a !use 16 229 -10 1", "bh call playerInventory getItem 0")),
        *((name, (CUSHION, *policy), steps) for name, policy, steps in (
            ("hit", (), ("a !attack {eid:@tag:bbolt}",)),
            ("hit-cancel", ("bh policy EntityBreakByEntityEvent cancel",), ("a !attack {eid:@tag:bbolt}",)),
            ("blast", (), ("con summon tnt 17.5 230 -8.5 {fuse:1}",)),
            ("arrow", (), ('con summon arrow 16.5 232 -9.5 {Motion:[0.0d,-1.0d,0.0d]}',)),
            ("bolt", (), ("con summon lightning_bolt 16.5 230 -9.5", "wait 0.5")),
            ("falls", (), ("con setblock 16 229 -10 air", "wait 6")))))),
    # The same for an item frame, which has both.
    *({"name": f"frame-{how}", "events": BROKEN, "distinct": True, "steps": [
        *APART, "con setblock 16 230 -10 stone", 'con summon item_frame 16 231 -10 {Tags:["bbolt"],Facing:1b}', "con tp pt00000 16.5 230 -12.5",
        "wait 0.3", *steps, "wait 0.5", "con execute if entity @e[type=item_frame] run say there", "bh policy clear", *QUIET_BOLT_KILL, *APART_AFTER,
        "con tp pt00000 0.5 200 0.5"]} for how, steps in (
        ("hit", ("a !attack {eid:@tag:bbolt}",)),
        ("hit-cancel", ("bh policy HangingBreakByEntityEvent cancel", "a !attack {eid:@tag:bbolt}")),
        ("hit-uncancel", ("bh policy HangingBreakByEntityEvent cancel", "bh policy EntityBreakByEntityEvent uncancel", "a !attack {eid:@tag:bbolt}")),
        ("arrow", ('con summon arrow 16.5 233 -9.5 {Motion:[0.0d,-1.0d,0.0d]}',)),
        ("falls", ("con setblock 16 230 -10 air", "wait 6")))),
    # Mobs that carry an egg instead of a child; the experience is random.
    *({"name": f"egg-of-{mob}{how}", "events": ("EntityBreedEvent",), "steps": [
        *APART, *(f'con summon {mob} {x}.5 230 -9.5 {{Tags:["bbolt","{tag}"],Silent:1b,InLove:600,Age:0}}' for x, tag in ((15, "bone"), (17, "btwo"))),
        inside("EntityFertilizeEggEvent", "event getBreeder", "event getBredWith", "event isCancelled", *then), "wait 5",
        "con execute if entity @e[tag=bbolt,nbt={InLove:0}] run say done", "con execute if entity @e[tag=bbolt,nbt={has_egg:1b}] run say an egg",
        "con execute if entity @e[type=experience_orb] run say experience", "con kill @e[type=experience_orb]", *QUIET_BOLT_KILL, *APART_AFTER]}
      for mob, how, then in (("turtle", "", ()), ("turtle", "-cancel", ("cancel",)), ("frog", "", ()), ("sniffer", "", ()))),
    # A copper golem carries from a copper chest into a chest without an event.
    {"name": "golem-carries", "events": ("InventoryMoveItemEvent", "PrepareHopperTransferEvent"), "steps": [
        *APART, 'con setblock 14 230 -12 copper_chest{Items:[{Slot:0b,id:"minecraft:stone",count:16}]}', "con setblock 14 230 -8 chest",
        'con summon copper_golem 16.5 230 -9.5 {Tags:["bbolt"],Silent:1b,PersistenceRequired:1b}', "wait 25",
        "con execute if data block 14 230 -8 Items[0] run say carried", *QUIET_BOLT_KILL, *APART_AFTER]},
    # A chorus fruit asks as a teleport; cancelled, the fruit is eaten and the player stays.
    *({"name": f"chorus{how}", "events": (), "steps": [
        survival(), "bh call playerA setFoodLevel 10", give("CHORUS_FRUITx2"), "wait 0.3",
        inside("PlayerTeleportEvent", "event getCause", "event getFrom", *then), "a !useitem", "wait 2.5", "bh policy clear",
        "bh call playerInventory getItem 0", *(["bh call playerA getLocation"] if how else []), "con tp pt00000 0.5 200 0.5"]}
      for how, then in (("", ()), ("-cancel", ("cancel",)))),
    # Honeycomb out of a dispenser: only the dispense has an event.
    {"name": "dispense-honeycomb", "events": ("BlockDispenseEvent", "EntityChangeBlockEvent"), "steps": [
        "con setblock 1 200 2 copper_block", 'con setblock 1 200 1 dispenser[facing=south]{Items:[{Slot:0b,id:"minecraft:honeycomb",count:2}]}',
        "con setblock 1 201 1 redstone_block", "wait 0.5", *blocks("1,200,2"), "bh call dugItems getItem 0"]},
    # A burning mob that empties a cauldron.
    {"name": "cauldron-extinguish", "events": ("CauldronLevelChangeEvent",), "steps": [
        *APART, "con setblock 16 230 -10 water_cauldron[level=3]",
        'con summon cow 16.5 230.5 -9.5 {Tags:["bbolt"],NoAI:1b,Silent:1b,Fire:200s,Invulnerable:1b}', "wait 1", *blocks("16,230,-10"),
        *QUIET_BOLT_KILL, *APART_AFTER]},
    # Damage of a block to what is no living thing.
    *(hurts(f"{block}-{what}", at, *before, mob=mob, still=still, events=BLASTS,
              # What falls onto a cactus touches it, what is pushed out of one does by chance.
              y="231.5" if block == "cactus" else "230") for what, mob, still in (
        ("item", "item", ',Item:{id:"minecraft:stone",count:1}'), ("orb", "experience_orb", ",Value:1"), ("cart", "minecart", ""))
      for block, at, before in (("cactus", "230 -10 cactus", ("setblock 16 228 -10 stone", "setblock 16 229 -10 sand")), ("fire", "230 -10 fire", ("setblock 16 229 -10 netherrack",)),
                                ("lava", "230 -10 lava", ("fill 15 230 -11 17 230 -9 stone",)))),
    {"name": "hurts-anchor-things", "events": BLASTS, "distinct": True, "steps": [
        *APART, "con setblock 16 230 -10 respawn_anchor[charges=1]",
        'con summon item 18.5 230 -9.5 {Tags:["bbolt"],Item:{id:"minecraft:stone",count:1}}',
        'con summon minecart 16.5 230 -7.5 {Tags:["bbolt"]}', "bh call playerA setFlying true", "con tp pt00000 16.5 230 -12.5", "wait 1",
        give("AIR"), "a !use 16 230 -10 2", "wait 0.2",  # before the drops can be picked up
        "con tp pt00000 0.5 200 0.5", *QUIET_BOLT_KILL, *APART_AFTER, "wait 1"]},
    *({"name": f"skeleton-trap{how}", "events": ("LightningStrikeEvent",), "distinct": True, "steps": [
        *APART, "bh call playerA setFlying true", "con tp pt00000 14.5 230 -12.5", "wait 0.5",
        *policy, 'con summon skeleton_horse 17.5 230 -8.5 {Tags:["btrap"],SkeletonTrap:1b,Tame:1b}', "wait 0.7",
        "con execute if entity @e[type=lightning_bolt] run say bolt", "con execute if entity @e[type=skeleton] run say skeletons",
        "bh policy clear", "con tp pt00000 0.5 200 0.5", "con gamerule send_command_feedback false", "con kill @e[type=skeleton]",
        "con kill @e[type=skeleton_horse]", "con gamerule send_command_feedback true", *APART_AFTER]}
      for how, policy in (("", ()), ("-cancel", ("bh policy LightningStrikeEvent cancel",)))),
    # Bone meal: what grows by an event and what does not.
    fertilized("wheat", "wheat[age=5]"),
    fertilized("wheat-cancel", "wheat[age=5]", policy=(survival(), "bh policy BlockGrowEvent cancel")),
    fertilized("potatoes", "potatoes[age=5]"),
    fertilized("torchflower", "torchflower_crop[age=0]"),
    fertilized("stem", "melon_stem[age=5]"),
    fertilized("cocoa", "cocoa[age=0,facing=south]", "setblock 16 230 -9 jungle_log"),
    fertilized("pitcher", "pitcher_crop[age=2,half=lower]", "setblock 16 232 -10 light"),
    fertilized("berries", "sweet_berry_bush[age=1]", below="dirt"),
    fertilized("cave-vines", "cave_vines[age=0]", "setblock 16 231 -10 stone"),
    fertilized("kelp", "kelp[age=0]", "fill 15 230 -11 17 232 -9 glass", "fill 16 230 -10 16 231 -10 water", below="stone"),
    # Paper leaves the sapling below the new bamboo; here it becomes bamboo, as Vanilla's does.
    fertilized("bamboo-sapling", "bamboo_sapling", below="dirt", read=("16,231,-10",)),
    # The lists of blocks of trees and bone meal.
    *(growth(f"birch-{by}{'-' + how if how != 'hear' else ''}", BIRCH, how=how, by=by) for by, hows in (
        ("player", ("hear", "cancel", "uncancel", "refuse", "trunk", "clear")),
        ("apply", ("hear", "cancel", "uncancel", "refuse", "trunk", "clear", "glass", "late", "swap", "chest", "more")),
        ("dispenser", ("hear", "cancel")), ("tick", ("hear", "cancel", "trunk"))) for how in hows),
    *(growth(f"low-birch-{by}{'-' + how if how != 'hear' else ''}", BIRCH, LOW, how=how, by=by) for by, how in (
        ("player", "hear"), ("player", "cancel"), ("apply", "hear"), ("apply", "cancel"), ("apply", "swap"), ("tick", "hear"))),
    growth("young-birch", "setblock 16 230 -10 birch_sapling"),
    growth("four", "fill 16 230 -10 17 230 -9 dark_oak_sapling[stage=1]", by="player"),
    growth("low-four", "fill 16 230 -10 17 230 -9 dark_oak_sapling[stage=1]", LOW),
    growth("mushroom", "setblock 16 230 -10 brown_mushroom"),
    growth("low-mushroom", "setblock 16 230 -10 red_mushroom", LOW),
    growth("fungus", "setblock 16 230 -10 crimson_fungus", below="crimson_nylium"),
    *(growth(f"wheat-{by}{'-' + how if how != 'hear' else ''}", WHEAT, how=how, by=by, below="farmland") for by, how in (
        ("player", "hear"), ("player", "refuse"), ("player", "clear"), ("dispenser", "hear"), ("dispenser", "refuse"), ("apply", "cancel"))),
    *(growth(f"water-{how}", "fill 15 230 -11 17 231 -9 glass", "setblock 16 230 -10 water", how=how, by="player", below="stone", at="16 229 -10")
      for how in ("hear", "refuse")),
    growth("generated", by="tree 16 230 -10 BIRCH"),
    # What else spreads or grows at random ticks.
    *(grows(name, *built, at=at, steps=(inside(event, "event getBlock", *(["event getSource"] if event == "BlockSpreadEvent" else [])),),
            event=event, times=times) for name, event, at, times, built in (
        ("cave-vines", "BlockSpreadEvent", "16,232,-10", 5,
         ("setblock 16 233 -10 stone", "setblock 16 232 -10 cave_vines[age=0]", "setblock 16 230 -10 stone")),
        ("mushroom", "BlockSpreadEvent", "16,230,-10", 60,
         ("fill 14 230 -12 18 232 -8 stone", "setblock 17 230 -10 air", "setblock 16 230 -10 brown_mushroom")),
        ("chorus", "BlockSpreadEvent", "16,230,-10", 1, ("setblock 16 229 -10 end_stone", "setblock 16 230 -10 chorus_flower[age=0]")),
        ("chorus-dead", "BlockGrowEvent", "16,230,-10", 1,
         ("setblock 16 229 -10 end_stone", "setblock 16 230 -10 chorus_flower[age=4]", "setblock 17 231 -10 stone")),
        ("dripstone", "BlockSpreadEvent", "16,232,-10", 40,
         ("fill 15 230 -11 17 234 -9 stone", "setblock 16 234 -10 water", "setblock 16 233 -10 dripstone_block", "setblock 16 231 -10 air",
          "setblock 16 230 -10 water", "setblock 16 232 -10 pointed_dripstone[vertical_direction=down,thickness=tip]")),
        ("clay", "BlockFormEvent", "16,232,-10", 5,
         ("setblock 16 234 -10 mud", "setblock 16 233 -10 dripstone_block", "setblock 16 232 -10 pointed_dripstone[vertical_direction=down,thickness=tip]")),
        ("sapling", "BlockGrowEvent", "16,230,-10", 5,
         ("setblock 16 229 -10 dirt", "setblock 16 232 -10 stone", "setblock 17 231 -10 glowstone", "setblock 16 230 -10 oak_sapling")),
        ("propagule", "BlockGrowEvent", "16,230,-10", 1,
         ("setblock 16 231 -10 mangrove_leaves[persistent=true]", "setblock 16 230 -10 mangrove_propagule[hanging=true,age=0]")))),
    # A cancelled bamboo leaves the leaves below as they are.
    {"name": "source-bamboo-cancel", "events": (), "steps": [
        *APART, "con setblock 16 229 -10 dirt", "con setblock 16 230 -10 bamboo", "con setblock 16 231 -10 bamboo[leaves=small]",
        "con setblock 16 232 -10 bamboo[leaves=large]", "con setblock 16 233 -10 bamboo[leaves=large]", "con setblock 17 234 -10 glowstone",
        "bh policy BlockSpreadEvent cancel", *ticks("16,233,-10", times=2), "bh policy clear",
        *blocks("16,230,-10", "16,231,-10", "16,232,-10", "16,233,-10", "16,234,-10"), *APART_AFTER]},
    {"name": "source-sculk", "events": ("SculkBloomEvent",), "steps": [
        *APART, "con setblock 16 230 -10 sculk_catalyst", inside("BlockSpreadEvent", "event getBlock", "event getSource", "event getNewState"),
        'con summon zombie 18.5 230 -9.5 {Tags:["bbolt"],NoAI:1b,Silent:1b,IsBaby:0b,DeathLootTable:"minecraft:empty"}', "wait 0.2",
        "con kill @e[tag=bbolt]", "wait 2", *APART_AFTER]},
    {"name": "lightning-event", "events": (), "steps": [
        inside("LightningStrikeEvent", "lightning getCausingPlayer", "lightning setCausingPlayer @playerA", "lightning getCausingPlayer",
               "lightning getCausingEntity", "lightning isEffect", "lightning setFlashes 2", "lightning getFlashes",
               "lightning isValid", "lightning isDead"),
        "bh call world strikeLightningEffect 6.5,200,6.5", "wait 1"]},
    {"name": "item-pickup", "steps": [survival(), "bh call item setPickupDelay 0", "bh call playerA teleport 5.5,200,5.5",
                                      "wait 2"]},
    {"name": "item-pickup-cancel", "steps": [survival(), "bh policy EntityPickupItemEvent cancel",
                                             "bh call item setPickupDelay 0", "bh call playerA teleport 5.5,200,5.5",
                                             "wait 2"]},
    # Player.setCanPickupItems(false): the item stays as it is, its events start cancelled and a listener may allow them.
    *[{"name": f"no-pickup-{name}", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        *NO_PICKUP, *before, *AT_FEET, *PICKUP_LEFT, "bh policy clear", "bh call playerA setCanPickupItems true", "wait 1", *PICKUP_LEFT]}
      for name, before in (
        ("item", ()),
        ("creative", ("bh call playerA setGameMode CREATIVE",)),
        ("full", ("con item replace entity pt00000 container.0 with stone 62", "con give pt00000 dirt 2240")),
        ("attempt-cancel", ("bh policy PlayerAttemptPickupItemEvent cancel",)),
        ("allow-player-event", ("bh policy PlayerPickupItemEvent uncancel",)),
        ("allow-entity-event", ("bh policy EntityPickupItemEvent uncancel",)),
        ("allow-both", ("bh policy PlayerPickupItemEvent uncancel", "bh policy EntityPickupItemEvent uncancel")),
        ("allow-inside", (inside("PlayerAttemptPickupItemEvent", "playerA setCanPickupItems true"),)),
        *((f"block-inside-{which}", ("bh call playerA setCanPickupItems true",
                                     inside(event, "playerA setCanPickupItems false")))
          for which, event in (("attempt", "PlayerAttemptPickupItemEvent"), ("player-event", "PlayerPickupItemEvent"))))],
    # The other player still picks up; arrows, tridents and orbs do not ask.
    {"name": "no-pickup-other-player", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        *NO_PICKUP, survival("playerB"), *AT_FEET, *PICKUP_LEFT, "con tp pt00001 pt00000", "wait 1", *PICKUP_LEFT,
        "bh call playerB getCanPickupItems", "con clear pt00001 stone"]},
    *[{"name": f"no-pickup-{kind}", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        *NO_PICKUP, "bh call playerB setGameMode SPECTATOR", f"con summon {kind} 5.5 201 5.5 {data}", "wait 1.5",
        "con tp pt00000 5.5 200 5.5", "wait 1.5",
        f"con execute if entity @e[type={kind}] run say lies there", "bh call playerInventory getContents",
        "bh call playerA getTotalExperience", f"con kill @e[type={kind}]"]}
      for kind, data in (("arrow", "{pickup:1b}"), ("trident", "{pickup:1b}"), ("experience_orb", "{Value:5s}"))],
    # What a player keeps: another game mode, another world, its saved data and a death, not a new join.
    {"name": "no-pickup-kept", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        *NO_PICKUP, *(s for step in (
            ("bh call playerA setGameMode ADVENTURE",), ("bh call playerA saveData", "bh call playerA loadData"),
            ("bh call playerA teleport 0.5,200,0.5,world_nether", "wait 1", "bh call playerA teleport 0.5,200,0.5,world", "wait 1"),
            DIE, ("rejoin", "wait 1", survival())) for s in (*step, *AT_FEET, *PICKUP_LEFT, "con kill @e[type=item]"))]},
    # setFlyAtPlayer: whether the clients see the item fly to the player, taken or not.
    # The value counts from the pool of booleans: 0 is true, 1 is false.
    *[{"name": f"pickup-fly-{name}", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        *NO_PICKUP[:2], *before, "clients forget", *AT_FEET, "clients pickup", *PICKUP_LEFT,
        "bh policy clear", "wait 1", "clients pickup", *PICKUP_LEFT]}
      for name, before in (
        ("default", ()),
        *((f"{which}-{how}", (f"bh policy {event} {policy}",))
          for which, event in (("attempt", "PlayerAttemptPickupItemEvent"), ("player-event", "PlayerPickupItemEvent"))
          for how, policy in (("off", "set:setFlyAtPlayer:1"), ("cancel", "cancel"),
                              ("cancel-on", "cancel+set:setFlyAtPlayer:0"))),
        ("entity-event-cancel", ("bh policy EntityPickupItemEvent cancel",)),
        # The player event starts anew: only its own value counts once it was called.
        ("attempt-off-entity-event-cancel", ("bh policy PlayerAttemptPickupItemEvent set:setFlyAtPlayer:1",
                                             "bh policy EntityPickupItemEvent cancel")),
        ("blocked-on", ("bh call playerA setCanPickupItems false", "bh policy PlayerPickupItemEvent set:setFlyAtPlayer:0")),
        ("blocked-cancel-on", ("bh call playerA setCanPickupItems false",
                               "bh policy PlayerAttemptPickupItemEvent cancel+set:setFlyAtPlayer:0")))],
    # An item the player cannot take: nothing fits, or it belongs to somebody else (every tick the player touches it).
    *[{"name": f"pickup-attempt-{name}", "distinct": True, "events": (*PICKUP_EVENTS, "EntityRemoveEvent"), "steps": [
        *NO_PICKUP[:2], *before, "clients forget", at_feet, "wait 1", *(() if before[:2] == PART else ("clients pickup",)), *STONES_LEFT,
        "bh policy clear", *after, "wait 1", *STONES_LEFT, "con kill @e[type=item]"]}
      for name, before, at_feet, after in (
        ("full", FULL, AT_FEET[0], FREED),
        ("full-creative", (*FULL, "bh call playerA setGameMode CREATIVE"), AT_FEET[0], FREED),
        ("full-cancel", (*FULL, "bh policy PlayerAttemptPickupItemEvent cancel"), AT_FEET[0], FREED),
        ("full-cancel-on", (*FULL, "bh policy PlayerAttemptPickupItemEvent cancel+set:setFlyAtPlayer:0"), AT_FEET[0], FREED),
        ("full-remove", (*FULL, inside("PlayerAttemptPickupItemEvent", "@tag=bpick remove")), AT_FEET[0], ()),
        ("full-swap", (*FULL, inside("PlayerAttemptPickupItemEvent", "@tag=bpick remove", "playerInventory setItem 1 STONEx3")), AT_FEET[0], ()),
        ("full-other-item", (*FULL, inside("PlayerAttemptPickupItemEvent", "@tag=bpick setItemStack OAK_LOGx5")), AT_FEET[0], FREED),
        ("foreign", (), FOREIGN, DISOWN), ("foreign-full", FULL, FOREIGN, FREED), ("foreign-part", PART, FOREIGN, DISOWN),
        ("foreign-cancel", ("bh policy EntityPickupItemEvent cancel",), FOREIGN, DISOWN),
        ("foreign-fly", ("bh policy PlayerPickupItemEvent cancel+set:setFlyAtPlayer:0",), FOREIGN, DISOWN),
        ("foreign-remove", (inside("EntityPickupItemEvent", "@tag=bpick remove"),), FOREIGN, ()),
        *((f"foreign-give-{which}", (inside(event, f"@tag=bpick setOwner {PLAYER_A}"),), FOREIGN, ()) for which, event in PICKUP_STAGES),
        *((f"delay-{which}", (inside(event, "@tag=bpick setPickupDelay 2000"),), AT_FEET[0], ()) for which, event in PICKUP_STAGES),
        *((f"foreign-clear-{which}", (inside(event, "@tag=bpick setOwner null"),), FOREIGN, ()) for which, event in PICKUP_STAGES),
        ("negative", (), NEGATIVE, ()), ("negative-creative", ("bh call playerA setGameMode CREATIVE",), NEGATIVE, ()),
        ("negative-full", FULL, NEGATIVE, FREED), ("negative-part", PART, NEGATIVE, ("con clear pt00000 dirt 64",)),
        *((f"negative-cancel-{which}", (f"bh policy {event} cancel",), NEGATIVE, ()) for which, event in PICKUP_STAGES),
        ("negative-foreign", (), FOREIGN_NEGATIVE, DISOWN), ("negative-foreign-full", FULL, FOREIGN_NEGATIVE, FREED),
        ("negative-foreign-cancel", ("bh policy EntityPickupItemEvent cancel",), FOREIGN_NEGATIVE, DISOWN),
        *((f"negative-set-{which}", (inside(event, "@tag=bpick setPickupDelay -1"),), AT_FEET[0], ()) for which, event in PICKUP_STAGES),
        *((f"part-stack-{which}", (*PART, inside(event, "@tag=bpick getItemStack")), AT_FEET[0], ()) for which, event in PICKUP_STAGES),
        ("part", PART, AT_FEET[0], ("con clear pt00000 dirt 64",)))],
    # Delays below 0 and beyond a short, set by plugins and by /data, and after the item's chunk was saved and loaded again.
    {"name": "pickup-delay-values", "steps": ["bh call playerA setGameMode CREATIVE", "con kill @e[tag=bdelay]",
        'con summon item 8.5 204 8.5 {Tags:["bdelay"],Item:{id:stone},NoGravity:1b}',
        *(s for how in ("bh call @tag:bdelay setPickupDelay -1", "bh call @tag:bdelay setPickupDelay -5", "bh call @tag:bdelay setPickupDelay 32767",
                        "bh call @tag:bdelay setPickupDelay 40000", "bh call @tag:bdelay setCanPlayerPickup true", "bh call @tag:bdelay setCanPlayerPickup false",
                        "con data merge entity @e[tag=bdelay,limit=1] {PickupDelay:-1s}", "con data modify entity @e[tag=bdelay,limit=1] PickupDelay set value -7s",
                        "con data remove entity @e[tag=bdelay,limit=1] PickupDelay", "con data merge entity @e[tag=bdelay,limit=1] {Age:-32768s,Health:3s}",
                        "con data remove entity @e[tag=bdelay,limit=1] Age", "con data remove entity @e[tag=bdelay,limit=1] Health")
          for s in (how, "wait 0.2", "bh call @tag:bdelay getPickupDelay", "bh call @tag:bdelay canPlayerPickup", "bh call @tag:bdelay isUnlimitedLifetime", "bh call @tag:bdelay getHealth", "con data get entity @e[tag=bdelay,limit=1] PickupDelay")),
        "con data remove entity @e[tag=bdelay,limit=1] Item", "wait 0.3", "con execute if entity @e[tag=bdelay] run say still there",
        "con kill @e[tag=bdelay]"]},
    {"name": "pickup-negative-reload", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        survival(), "con forceload add 3200 3200", "wait 1",
        f'con summon item 3200.5 200 3200.5 {{Tags:["bpick"],Item:{{id:"minecraft:stone",count:3}},NoGravity:1b,PickupDelay:-1s,Owner:[I;{",".join(str(int.from_bytes(PLAYER_A.bytes[i:i + 4], "big", signed=True)) for i in (0, 4, 8, 12))}],Thrower:[I;1,2,3,4]}}',
        "wait 0.5", "con forceload remove 3200 3200", "wait 3", "con execute unless entity @e[tag=bpick] run say unloaded",
        "con forceload add 3200 3200", "wait 1.5", "bh call @tag:bpick getPickupDelay", "bh call @tag:bpick getOwner", "bh call @tag:bpick getThrower",
        "con data get entity @e[tag=bpick,limit=1] PickupDelay", "con execute as @e[tag=bpick] run tp @s 0.5 200 0.5", "wait 1", *STONES_LEFT,
        "con forceload remove 3200 3200", "con kill @e[tag=bpick]"]},
    # What plugins see of a missile that hits the ground, and of a block state each kind of entity shows.
    *[{"name": f"missile-lands-{kind}", "distinct": True, "events": ("ProjectileHitEvent", "EntityRemoveEvent"), "steps": [
        "bh call playerA setGameMode CREATIVE", "con gamerule mob_griefing false",
        f"con summon {kind} 8.5 203 8.5 {{Motion:[0.0,-0.5,0.0],acceleration_power:0.1d}}", "wait 2", f"con kill @e[type={kind}]", "con fill 7 200 7 9 200 9 air replace fire",
        "con kill @e[type=area_effect_cloud]", "con gamerule mob_griefing true"]}
      for kind in ("fireball", "small_fireball", "dragon_fireball", "wither_skull", "wind_charge", "llama_spit", "shulker_bullet", "egg", "splash_potion")],
    {"name": "entity-block-data", "steps": ["bh call playerA setGameMode CREATIVE", *(s for kind, more, getter, setter in (
            ("block_display", 'block_state:"stone"', "getBlock", "setBlock"), ("falling_block", 'BlockState:"stone",NoGravity:1b,Time:1', "getBlockData", "setBlockData"),
            ("tnt", 'block_state:"stone",NoGravity:1b,fuse:2000s', "getBlockData", "setBlockData")) for s in (
        f'con summon {kind} 8.5 204 8.5 {{Tags:["bblock"],{more}}}', "wait 0.2", f"bh call @tag:bblock {getter}",
        *(c for b in ("oak_log[axis=x]", "oak_stairs[facing=east,half=top]", "dirt", "oak_log")
          for c in (f"bh call @tag:bblock {setter} {b}", f"bh call @tag:bblock {getter}")), "con kill @e[tag=bblock]"))]},
    *[{"name": f"clear-{name}", "events": ("EntityRemoveEvent",), "steps": cleared(summon, getters, setter, value, key, name in ("bee-hive", "bullet-target"))} for name, summon, getters, setter, value, key in CLEARED],
    # Items mobs do not want: what they hold is better, or they do not eat it. A listener may allow them all the same;
    # mob_griefing off ends the pickups before the mob takes back what it dropped.
    *[{"name": f"mob-unwanted-{group}{how}", "distinct": True, "events": ("EntityPickupItemEvent",), "steps": [
        "con kill @e[type=item]", "bh call playerA setGameMode CREATIVE",
        *(["bh policy EntityPickupItemEvent uncancel"] if how else []), *(s for name, mob, item, count, held in mobs for s in (
            "clients forget", "con gamerule mob_griefing true", f"con summon {mob}",
            f'con summon item 5.5 200 5.5 {{Tags:["bpick"],Item:{{id:"minecraft:{item}",count:{count}}},Motion:[0.0,0.0,0.0]}}', "wait 0.3",
            "con gamerule mob_griefing false", "clients pickup",
            f"con execute if items entity @e[tag=bpick] contents {item}[count={count}] run say {name} all lie there",
            f"con execute if items entity @e[tag=bmob] weapon.mainhand {item} run say {name} holds it",
            f"con execute if items entity @e[type=item,tag=!bpick] contents {held} run say {name} dropped its own",
            "con kill @e[tag=bmob]", "con kill @e[type=item]")), "con gamerule mob_griefing true"]}
      for how in ("", "-allow") for group, mobs in (
        ("monsters", (
            ("sword", holding("zombie", "diamond_sword"), "iron_sword", 1, "diamond_sword"),
            ("helmet", holding("husk", "diamond_sword", "diamond_helmet"), "leather_helmet", 1, "diamond_sword"),
            ("ink", MOB.format("zombie_villager", ""), "glow_ink_sac", 1, "air"), ("zombie-ink", MOB.format("zombie", ""), "glow_ink_sac", 1, "air"),
            ("skeleton", holding("skeleton", "bow"), "stone", 5, "bow"),
            ("piglin", holding("piglin", "golden_sword", more=",IsImmuneToZombification:1b"), "wooden_sword", 1, "golden_sword"),
            ("brute", holding("piglin_brute", "golden_axe", more=",IsImmuneToZombification:1b"), "golden_axe", 1, "golden_axe"),
            ("pillager", holding("pillager", "crossbow", "white_banner"), "red_banner", 5, "crossbow"),
            ("vindicator", holding("vindicator", "iron_axe"), "stone", 5, "iron_axe"),
            ("enderman", holding("enderman", "diamond_sword"), "stone", 5, "diamond_sword"),
            ("sulfur-cube", MOB.format("sulfur_cube", ""), "iron_sword", 1, "air"))),
        ("animals", (
            ("fox", holding("fox", "apple"), "stone", 5, "apple"), ("dolphin", holding("dolphin", "cod"), "stone", 5, "cod"),
            ("panda", MOB.format("panda", ""), "stone", 5, "air"), ("villager", MOB.format("villager", ""), "stone", 5, "air"),
            ("allay", holding("allay", "stone"), "dirt", 5, "stone"), ("cow", MOB.format("cow", ""), "iron_sword", 1, "air"),
            ("saddle", MOB.format("horse", ',equipment:{saddle:{id:"saddle"}},drop_chances:{saddle:2.0f}'), "saddle", 1, "saddle"))))],
    # A young panda takes bamboo like a grown one.
    {"name": "mob-pickup-young-panda", "distinct": True, "events": ("EntityPickupItemEvent",), "steps": [
        "con kill @e[type=item]", "bh call playerA setGameMode CREATIVE", "con gamerule mob_griefing true",
        f'con summon {MOB.format("panda", ",Age:-9000")}',
        'con summon item 5.5 200 5.5 {Tags:["bpick"],Item:{id:"minecraft:bamboo",count:5},Motion:[0.0,0.0,0.0]}', "wait 0.5",
        "con execute if entity @e[tag=bpick] run say lies there",
        "con execute if items entity @e[tag=bmob] weapon.mainhand bamboo[count=5] run say holds it", "con kill @e[tag=bmob]"]},
    # What EntityPickupItemEvent says is left when a mob takes a part of a stack.
    *[{"name": f"mob-remaining-{name}{how}", "distinct": True, "events": ("EntityPickupItemEvent",), "steps": [
        "con kill @e[type=item]", "bh call playerA setGameMode CREATIVE", "con gamerule mob_griefing true",
        *(["bh policy EntityPickupItemEvent cancel"] if how else []),
        f'con summon {mob}',
        f'con summon item 5.5 200 5.5 {{Tags:["bpick"],Item:{{id:"minecraft:{item}",count:{count}}},Motion:[0.0,0.0,0.0]}}', "wait 1",
        "clients pickup", "con execute as @e[tag=bpick] run data get entity @s Item",
        "con data get entity @e[tag=bmob,limit=1] Inventory", "con data get entity @e[tag=bmob,limit=1] equipment",
        "con kill @e[tag=bmob]", "con kill @e[type=item]"]}
      for how in ("", "-cancel") for name, mob, item, count in (
        ("villager", MOB.format("villager", VILLAGER_FULL), "bread", 10), ("villager-all", MOB.format("villager", ""), "bread", 10),
        ("piglin", MOB.format("piglin", ",IsImmuneToZombification:1b"), "gold_ingot", 5),
        ("piglin-nuggets", MOB.format("piglin", ",IsImmuneToZombification:1b"), "gold_nugget", 5),
        ("piglin-stone", MOB.format("piglin", ",IsImmuneToZombification:1b"), "stone", 5),
        ("pillager-banner", MOB.format("pillager", ""), "white_banner", 5), ("pillager-stone", MOB.format("pillager", ""), "stone", 5),
        ("zombie", MOB.format("zombie", ""), "iron_helmet", 1), ("zombie-stack", MOB.format("zombie", ""), "stone", 5),
        ("skeleton", MOB.format("skeleton", ""), "carved_pumpkin", 5), ("fox", MOB.format("fox", ""), "apple", 5),
        ("panda", MOB.format("panda", ""), "bamboo", 5), ("dolphin", MOB.format("dolphin", ""), "cod", 5),
        ("allay", MOB.format("allay", ',equipment:{mainhand:{id:"minecraft:stone",count:1}},Inventory:[{id:"minecraft:stone",count:62}]'),
         "stone", 5))],
    # The same call for a mob.
    *[{"name": f"mob-pickup-{can}", "distinct": True, "events": PICKUP_EVENTS, "steps": [
        "con kill @e[type=item]", f'con summon zombie 5.5 200 5.5 {{Tags:["bmob"],NoAI:1b,CanPickUpLoot:{had}}}',
        "bh call @tag:bmob getCanPickupItems", f"bh call @tag:bmob setCanPickupItems {can}", "bh call @tag:bmob getCanPickupItems",
        'con summon item 5.5 200 5.5 {Tags:["bpick"],Item:{id:"minecraft:iron_sword",count:1},Motion:[0.0,0.0,0.0]}', "wait 1",
        "con execute if entity @e[tag=bpick] run say lies there", "con data get entity @e[tag=bmob,limit=1] equipment",
        "con kill @e[tag=bmob]"]} for can, had in (("true", "0b"), ("false", "1b"))],
    {"name": "mount-api", "steps": ["bh call cart addPassenger @pig", "bh call cart eject", "bh call pig addPassenger @playerA",
                                    "wait 1", "bh call playerA leaveVehicle"]},
    {"name": "hanging", "steps": ["con setblock 1 200 -2 stone", give("ITEM_FRAME"), "a !use 1 200 -2 3", "wait 1"]},
    # Through a nether portal and back by command: the portal events and the change of world (in creative
    # without the portal's delay); the nether gets its portal at the arrival.
    {"name": "portal", "steps": ["con fill -7 199 -6 -4 203 -6 obsidian", "con fill -6 200 -6 -5 202 -6 nether_portal[axis=x]",
                                 "bh call playerA teleport -5.5,200,-5.5", "wait 4",
                                 "bh call playerA teleport 0.5,200,0.5,world", "wait 4"]},
    # ---------------------------------------------------------------- world
    {"name": "weather", "steps": ["bh call world setStorm true", "bh call world setThundering true",
                                  "bh call world setStorm false", "con weather rain", "con weather clear"]},
    {"name": "weather-cancel", "steps": ["bh policy WeatherChangeEvent cancel", "bh call world setStorm true",
                                         "con weather rain"]},
    {"name": "time", "steps": ["con time add 100", "bh call world setFullTime 5000", "con time set night"]},
    {"name": "gamerule", "steps": ["con gamerule keep_inventory true", "bh call world setGameRuleValue keepInventory false"]},
    # The second command changes nothing: no event.
    {"name": "gamerule-unchanged", "steps": ["con gamerule keep_inventory true", "con gamerule keep_inventory true"]},
    # The names of a rule: the full key from the rule, the short one from the world; one of the old set too.
    {"name": "gamerule-names", "steps": [
        *(f"bh call {rule} {method}" for rule in ("gameRule", "oldGameRule")
          for method in ("getName", "getKey", "translationKey", "toString", "getType", "getDefaultValue")),
        "bh call world getGameRules", "bh call world getGameRuleValue minecraft:pvp",
        "bh call world getGameRuleValue pvp", "bh call world isGameRule minecraft:pvp",
        "bh call world isGameRule pvp", "bh call world setGameRuleValue minecraft:pvp false",
        "bh call world getGameRuleValue pvp", "bh call world setGameRuleValue pvp true"]},
    {"name": "world-border", "steps": ["bh call border setSize 100", "bh call border setCenter 5,0,5",
                                       "con worldborder set 200"]},
    {"name": "difficulty", "steps": ["bh call world setDifficulty PEACEFUL", "con difficulty hard"]},
    # What the API battery leaves behind (the reset takes it back): a player told to jump, a lower stack limit.
    {"name": "jump-api", "events": ("EntityJumpEvent", "PlayerJumpEvent"), "distinct": True, "steps": [
        "bh call playerA setJumping true", "wait 2", "bh call playerA isJumping", "bh call playerA setJumping false"]},
    # The methods of single entity types on entities in the world: loot tables, spawner, command and TNT carts,
    # sitting mobs (with their event), a cushion's colour, breeding food, a zombie's profession.
    *({"name": f"entity-{kind}-api", "events": ("EntityToggleSitEvent",), "steps": [
        "con kill @e[type=item]", f"con summon {kind.removeprefix('food-')} 5 200 5 {{Tags:[\"bent\"],{data}}}", *(f"bh call @tag:bent {c}" for c in calls),
        *(("bh call @tag:bent getInventory",) if kind == "hopper_minecart" else ()), "con kill @e[tag=bent]"]}
      for kind, data, calls in (
          *((k, 'LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:7L', (
              "hasLootTable", "getLootTable", "getSeed", "setSeed 9", "getSeed", "isRefillEnabled", "hasBeenFilled",
              "hasPendingRefill", "getLastFilled", "getNextRefill", "setNextRefill 5", "getNextRefill",
              "hasPlayerLooted @playerA", "getLastLooted @playerA", "setHasPlayerLooted @playerA true",
              "hasPlayerLooted @playerA", "setHasPlayerLooted @playerA false", "hasPlayerLooted @playerA", "setLootTable null", "hasLootTable", "getLootTable", "getSeed"))
            for k in ("oak_chest_boat", "chest_minecart", "hopper_minecart")),
          ("spawner_minecart", 'SpawnData:{entity:{id:"minecraft:pig"}}', (
              "getSpawnedType", "setSpawnedType SHEEP", "getSpawnedType", "getMinSpawnDelay", "setMinSpawnDelay 100",
              "getMinSpawnDelay", "getMaxSpawnDelay", "setMaxSpawnDelay 900", "getMaxSpawnDelay", "getSpawnCount",
              "setSpawnCount 2", "getSpawnCount", "getMaxNearbyEntities", "getRequiredPlayerRange",
              "setRequiredPlayerRange 3", "getRequiredPlayerRange", "getSpawnRange", "setSpawnRange 6", "getSpawnRange",
              "setMinSpawnDelay 2000", "getPotentialSpawns")),
          ("command_block_minecart", 'Command:"say x"', (
              "getCommand", "setCommand say_hi", "getCommand", "getSuccessCount", "setSuccessCount 3", "getSuccessCount",
              "lastOutput", "lastOutput out", "lastOutput", "getName", "setName cart", "getName")),
          ("tnt_minecart", "", (
              "getFuseTicks", "isIgnited", "getExplosionSpeedFactor", "setExplosionSpeedFactor 2", "getExplosionSpeedFactor",
              "getYield", "setYield 1", "getYield", "isIncendiary", "setIsIncendiary true", "isIncendiary", "setFuseTicks 200", "isIgnited")),
          *((k, "NoAI:1b", (
              "isSitting", "setSitting true", "isSitting", "setSitting true", "setSitting false", "isSitting", "setSitting false"))
            for k in ("camel", "camel_husk", "panda", "fox", "cat", "wolf", "parrot")),
          ("cushion", "", ("getColor", "setColor RED", "getColor", "setColor null", "getColor")),
          *((k, "NoAI:1b", ("isBreedItem WHEAT", "isBreedItem CARROT", "isBreedItem CARROTx2", "isBreedItem COD", "isBreedItem BONE"))
            for k in ("food-cow", "food-pig", "food-ocelot", "food-camel")),
          ("zombie", "NoAI:1b", ("isVillager", "getVillagerProfession", "setVillagerProfession #0", "getVillagerProfession")),
          ("zombie_villager", 'NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:1,type:"minecraft:plains"}', (
              "isVillager", "getVillagerProfession", "setVillagerProfession #0", "getVillagerProfession", "getVillagerType")))),
    # When a loot table was rolled and what stays of its seed: blocks (a copy of the state and the live one, a second
    # table after the first), carts and boats, before and after the container is filled.
    # The redstone block keeps a hopper from ticking, which rolls its table at once.
    *({"name": f"loot-{kind}-block", "steps": [
        *(["con setblock 5 201 5 redstone_block"] if kind == "hopper" else []),
        f"con setblock 5 200 5 {'hopper[enabled=false]' if kind == 'hopper' else kind}{{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}}",
        *(f"bh call {c}" for c in (
            "@live:5,200,5 getSeed", "@last hasBeenFilled", "@last setNextRefill 5", "@last getSeed", "@last setLootTable null",
            "@last getSeed", "@last getLootTable", "@last setSeed 8", "@last getSeed", "@state:5,200,5 getSeed", "@last setSeed 11", "@last getSeed",
            "@last update", "@live:5,200,5 getSeed", "@state:5,200,5 getSeed")),
        'con data merge block 5 200 5 {LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:9L}',
        *(f"bh call {c}" for c in (
            "@state:5,200,5 getSeed", "@last hasBeenFilled", "playerA openInventory @tile:5,200,5", "@last getSeed", "@last hasBeenFilled",
            "@live:5,200,5 getSeed", "@last hasBeenFilled", "@last getLootTable", "@last hasPendingRefill", "@last getNextRefill",
            "@last setNextRefill 5", "@last getSeed", "@last setNextRefill -1", "@state:5,200,5 getSeed", "@last hasBeenFilled", "@last setSeed 12",
            "@last update", "@live:5,200,5 getSeed", "@last hasBeenFilled", "@last setLootTable minecraft:chests/simple_dungeon", "@state:5,200,5 setLootTable null",
            "@last setSeed 13", "@last getSeed", "@last update", "@live:5,200,5 getLootTable", "@last getSeed")),
        "con data get block 5 200 5 LootTableSeed", "a !close"]}
      for kind in ("chest", "barrel", "hopper", "dispenser", "crafter", "shulker_box")),
    {"name": "loot-decorated_pot-set", "steps": ["con setblock 5 200 5 decorated_pot", *(f"bh call {c}" for c in (
        "@live:5,200,5 getLootTable", "@last getSeed", "@last setLootTable minecraft:chests/simple_dungeon", "@last setSeed 7", "@last getSeed",
        "@state:5,200,5 getLootTable", "@last getSeed", "@last setLootTable null", "@last getLootTable", "@last update",
        "@live:5,200,5 getLootTable", "@last setLootTable minecraft:chests/simple_dungeon 7", "@tile:5,200,5 getContents", "@live:5,200,5 getLootTable"))]},
    *({"name": f"loot-{kind}-filled", "steps": [
        f'con summon {kind} 5 200 5 {{Tags:["bent"],NoGravity:1b,LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:7L}}',
        *(f"bh call @tag:bent {c}" for c in (
            "getSeed", "hasBeenFilled")),
        "bh call playerA openInventory @tag:bent", "wait 0.3", "a !close",
        *(f"bh call @tag:bent {c}" for c in (
            "hasBeenFilled", "getSeed", "getLootTable", "setNextRefill 5", "getSeed", "hasBeenFilled", "setSeed 8", "getSeed",
            "hasPendingRefill")),
        "con data merge entity @e[tag=bent,limit=1] {NoGravity:1b,Glowing:1b}",
        *(f"bh call @tag:bent {c}" for c in ("getSeed", "hasBeenFilled")),
        # empty, as dropped stacks merge by chance
        "con data merge entity @e[tag=bent,limit=1] {Items:[]}", "con kill @e[tag=bent]"]}
      for kind in ("oak_chest_boat", "chest_minecart")),
    # Which reads and writes of a container's inventory roll its loot table: each on a new container. In the
    # event of the roll the container, its loot and the player who opens it.
    *({"name": f"loot-{kind}-access", "steps": [s for c in (LOOT_ACCESS if kind == "chest" else LOOT_ACCESS_SHORT) for s in (
        "con setblock 5 200 5 air",
        *(["con setblock 5 201 5 redstone_block"] if kind == "hopper" else []),
        f"con setblock 5 200 5 {'hopper[enabled=false]' if kind == 'hopper' else kind}{{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}}",
        f"bh call @tile:5,200,5 {c}", "bh call @live:5,200,5 getLootTable", "bh call @tile:5,200,5 getContents")]}
      for kind in ("chest", "barrel", "hopper", "dispenser", "crafter", "shulker_box", "decorated_pot")),
    *({"name": f"loot-{kind}-access", "events": ("LootGenerateEvent",), "steps": [s for c in (LOOT_ACCESS if kind == "chest_minecart" else LOOT_ACCESS_SHORT) for s in (
        f'con summon {kind} 5 200 5 {{Tags:["bent"],NoGravity:1b,Enabled:0b,LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:7L}}',
        f"bh call @taginv:bent {c}", "bh call @tag:bent getLootTable", "bh call @taginv:bent getContents",
        "con kill @e[tag=bent]", *QUIET_ITEM_KILL)]}
      for kind in ("oak_chest_boat", "chest_minecart", "hopper_minecart")),
    {"name": "loot-copy-access", "steps": [s for c in LOOT_ACCESS_SHORT for s in (
        "con setblock 5 200 5 air",
        "con setblock 5 200 5 chest{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}",
        "bh call @state:5,200,5 getLootTable", f"bh call @copy {c}", "bh call @last getLootTable", "bh call @copy getContents",
        "bh call @live:5,200,5 getLootTable", "bh call @tile:5,200,5 getContents")]},
    {"name": "loot-copy-update", "steps": [
        "con setblock 5 200 5 chest{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}",
        *(f"bh call {c}" for c in ("@state:5,200,5 getLootTable", "@copy getItem 3", "@copy setItem 0 DIRT", "@last update",
            "@live:5,200,5 getLootTable", "@tile:5,200,5 getContents", "@tile:5,200,5 isEmpty", "@tile:5,200,5 getContents"))]},
    {"name": "loot-double-access", "steps": [s for c in ("getItem 0", "getItem 27", "getItem 30", "getItem 53", "isEmpty", "getContents",
        "firstEmpty", "first NAME_TAG", "contains BREAD", "addItem DIRTx2", "clear 0", "setItem 30 DIRT") for s in (
        "con fill 5 200 5 6 200 5 air",
        "con setblock 5 200 5 chest[type=left]{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}",
        "con setblock 6 200 5 chest[type=right]{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:8L}",
        f"bh call @tile:5,200,5 {c}", "bh call @live:5,200,5 getLootTable", "bh call @live:6,200,5 getLootTable",
        "bh call @tile:5,200,5 getContents")]},
    *({"name": f"loot-event-{how}", **({"events": seen} if seen else {}),
       "steps": [
        "bh call playerInventory setItem 3 STONEx5",
        "con setblock 2 200 2 chest{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}",
        inside("LootGenerateEvent", "event getLoot", "event getInventoryHolder", "playerInventory getItem 3", "playerInventory getContents",
               "playerInventory setItem 4 DIRTx2", "playerInventory getItem 4", "playerA getItemOnCursor", "playerA getOpenInventory",
               "@tile=2,200,2 getContents", "@tile=2,200,2 getItem 0", "@tile=2,200,2 setItem 26 DIRTx3", "@tile=2,200,2 getContents"),
        *steps, "wait 0.3", "bh call playerInventory getContents", "a !close",
        # How far the hopper has come differs by a tick or two.
        *([] if how == "hopper" else ["bh call @tile:2,200,2 getContents"])]}
      for how, seen, steps in (
          ("open", (), ["a !use 2 200 2 1"]),
          ("again", (), ["bh call playerA openInventory @inventory", "a !use 2 200 2 1"]),
          ("plugin", (), ["bh call playerA openInventory @tile:2,200,2"]),
          ("read", (), ["bh call @tile:2,200,2 getItem 0"]),
          # Without the hopper's events: the probe writes into the slots it finds empty in them.
          ("hopper", ("PlayerInventorySlotChangeEvent",), ["con setblock 2 199 2 hopper", "wait 1"]),
          ("signal", ("PlayerInventorySlotChangeEvent",), ["con setblock 3 200 2 comparator[facing=west]", "con setblock 4 200 2 stone", "wait 0.5"]),
          ("dig", LOOT_BROKEN, ["bh policy EntityPickupItemEvent cancel", "a !dig 2 200 2", *LOOT_DROPPED]),
          ("break", LOOT_BROKEN, ["bh policy EntityPickupItemEvent cancel", "bh call world setType 2 200 2 AIR", *LOOT_DROPPED]))),
    # Reads inside the handlers of other events.
    *({"name": f"loot-in-{event}", "steps": [
        "con setblock 5 200 5 chest{LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:7L}", *before,
        inside(event, "@tile=5,200,5 getItem 0", "@tile=5,200,5 isEmpty", at="1,200,1" if event == "BlockPhysicsEvent" else None),
        *steps, "wait 0.3",
        "bh call @live:5,200,5 getLootTable"]}
      for event, before, steps in (
          ("PlayerInteractEvent", ["con setblock 1 200 1 stone"], ["a !use 1 200 1 1"]),
          ("BlockPlaceEvent", [give("STONEx4")], ["a !use 1 199 1 1"]),
          ("BlockBreakEvent", ["con setblock 1 200 1 stone"], ["a !dig 1 200 1"]),
          ("InventoryOpenEvent", [], ["bh call playerA openInventory @inventory", "a !close"]),
          ("InventoryCloseEvent", ["bh call playerA openInventory @inventory"], ["a !close"]),
          ("InventoryClickEvent", ["bh call playerA openInventory @inventory"], ["a !click 0", "a !close"]),
          ("PlayerCommandPreprocessEvent", [], ["a /bcmd inside"]),
          ("PlayerDropItemEvent", [give("STONEx4")], ["a !drop", *QUIET_ITEM_KILL]),
          ("BlockRedstoneEvent", ["con setblock 1 200 1 redstone_lamp"], ["con setblock 1 201 1 redstone_block"]),
          ("BlockPhysicsEvent", ["con setblock 1 200 1 redstone_lamp"], ["con setblock 1 201 1 redstone_block"]),
          ("EntityDamageEvent", ["con summon bat 1 200 1 {Tags:[\"bent\"],NoAI:1b}"], ["con damage @e[tag=bent,limit=1] 1", "con kill @e[tag=bent]"]),
          ("EntitySpawnEvent", [], ["con summon bat 1 200 1 {Tags:[\"bent\"],NoAI:1b}", "con kill @e[tag=bent]"]))),
    # Writes inside a lamp's redstone and block physics events: at once, before the lamp and the
    # other blocks around the redstone block go on.
    *({"name": f"write-{what}-in-{event}", "steps": [
        "con setblock 5 200 5 chest", 'con summon bat 8 200 8 {Tags:["bent"],NoAI:1b,Silent:1b}', "con setblock 1 200 1 redstone_lamp",
        inside(event, *calls, at="1,200,1"), "con setblock 1 201 1 redstone_block", "wait 0.5",
        *(f"bh call {c}" for c in ("world getType 1 200 1", "world getType 1 201 1", "world getType 5 200 5", "world getType 5 201 5",
                                   "@tile:5,200,5 getContents", "@tag:bent getHealth", "playerA getLevel", "playerInventory getItem 5")),
        "con execute if entity @e[type=item,distance=..20] run say dropped", *QUIET_ITEM_KILL, "con kill @e[tag=bent]"]}
      for event in ("BlockRedstoneEvent", "BlockPhysicsEvent")
      for what, calls in (
          ("block", ("world setType 5 201 5 STONE", "world getType 5 201 5", "world setType 5 201 5 DIRT", "world getType 5 201 5")),
          ("own-block", ("world setType 1 200 1 STONE", "world getType 1 200 1")),
          ("next-block", ("world setType 1 201 0 REDSTONE_LAMP", "world getType 1 201 0")),
          ("source", ("world setType 1 201 1 AIR", "world getType 1 201 1", "world getType 1 200 1")),
          ("container", ("@tile=5,200,5 setItem 3 DIRTx2", "@tile=5,200,5 getItem 3", "@tile=5,200,5 addItem DIRTx3", "@tile=5,200,5 getContents")),
          ("filled-block", ("@tile=5,200,5 setItem 3 DIRTx2", "world setType 5 200 5 AIR", "world getType 5 200 5")),
          ("entity", ("@tag=bent setHealth 3", "@tag=bent getHealth", "playerA setLevel 7", "playerA getLevel",
                      "playerInventory setItem 5 DIRTx2", "playerInventory getItem 5")))),
    *PHYSICS,
    *RETRACTS,
    *DRAGON_BLOCKS,
    *MOB_DETAILS,
    *({"name": f"loot-event-{kind}", "steps": [
        "bh call playerInventory setItem 3 STONEx5",
        f'con summon {kind} 2 200 2 {{Tags:["bent"],NoGravity:1b,LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:7L}}',
        inside("LootGenerateEvent", "event getLoot", "playerInventory getItem 3", "playerInventory setItem 4 DIRTx2",
               "@taginv=bent getItem 0", "@taginv=bent setItem 0 DIRTx3", "@taginv=bent getContents"),
        "bh call playerA openInventory @tag:bent", "wait 0.3", "bh call playerInventory getContents", "a !close",
        "bh call @taginv:bent getContents",
        "con data merge entity @e[tag=bent,limit=1] {Items:[]}", "con kill @e[tag=bent]"]}
      for kind in ("chest_minecart", "oak_chest_boat")),
    *({"name": f"world-{call.split()[0]}-drops", "events": ("ItemSpawnEvent",), "steps": [
        "con setblock 5 200 5 chest{Items:[{Slot:0b,id:'minecraft:stone',count:3}]}", f"bh call world {call}", "wait 0.3",
        "bh call @tile:5,200,5 getContents", "con execute if entity @e[type=item,distance=..20] run say dropped",
        "con kill @e[type=item]"]} for call in ("setType 5 200 5 AIR", "setBlockData 5 200 5 STONE")),
    {"name": "loot-brushable", "steps": [
        'con setblock 5 200 5 suspicious_sand{LootTable:"minecraft:archaeology/desert_pyramid",LootTableSeed:7L}',
        *(f"bh call {c}" for c in ("@live:5,200,5 getSeed", "@last setLootTable null", "@last getSeed", "@last setSeed 8", "@last getSeed"))]},
    {"name": "command-cart-name", "steps": [
        'con summon command_block_minecart 5 200 5 {Tags:["bent"],CustomName:"old",Command:"say x"}',
        *(f"bh call @tag:bent {c}" for c in ("getName", "getCustomName", "setName cart", "getName", "getCustomName", "setCustomName shown",
            "getName", "setSuccessCount 2", "getCustomName", "setName null", "getName", "getCustomName", "setName cart")),
        "con data get entity @e[tag=bent,limit=1] CustomName", "con say @e[tag=bent]", "con kill @e[tag=bent]"]},
    {"name": "inventory-max-stack", "steps": [
        "bh call playerInventory setMaxStackSize 1", "bh call playerInventory getMaxStackSize", give("DIRTx8"), "wait 0.3",
        "a !use 2 200 2 1", "wait 0.5", "a !click 54", "wait 0.3", "a !drag 55 56", "wait 0.3", "a !click 0", "wait 0.3",
        "a !close", "wait 0.5"]},
    {"name": "say-in-execute", "steps": ["con execute if entity pt00000 run say hi", "con execute if entity nobody run say no"]},
    # ---------------------------------------------------------------- calls inside handlers
    {"name": "inside-place", "steps": [give("STONEx16"), "bh policy BlockPlaceEvent fuzz:42:15", "a !use 1 199 1 1"]},
    {"name": "inside-interact", "steps": [give("SNOWBALLx4"), "bh policy PlayerInteractEvent fuzz:43:15", "a !useitem",
                                          "wait 1"]},
    {"name": "inside-chat", "steps": ["bh policy AsyncChatEvent fuzz:44:10", "a hello inside"]},
    {"name": "inside-command", "steps": ["bh policy PlayerCommandPreprocessEvent fuzz:45:15", "a /bcmd inside"]},
    {"name": "inside-break", "steps": ["bh call world setType 1 200 1 STONE", "bh policy BlockBreakEvent fuzz:46:15",
                                       "a !dig 1 200 1"]},
    {"name": "inside-damage", "steps": ["bh policy EntityDamageEvent fuzz:47:15", "a !attack {eid:pig}", "wait 1"]},
    {"name": "inside-click", "steps": ["bh call playerA openInventory @inventory", "wait 1",
                                       "bh policy InventoryClickEvent fuzz:48:15", "a !click 0", "a !close"]},
]

def settings(name, *steps):
    """Changes of the server's settings, each with the toggles and kicks it brings (all refused) and what holds then."""
    told = [t for s in steps for t in ((s,) if s.startswith("bh settings") else (s, "wait 0.3", "bh settings told"))]
    return {"name": f"settings-{name}", "events": ("WhitelistToggleEvent",), "steps": [
        "bh settings hear", "bh settings told", *told, "bh settings file", "bh call server setWhitelistEnforced false",
        "bh call server setWhitelist false", "bh call server reloadWhitelist", "wait 0.3", "bh settings told", "bh settings stop"]}


ENFORCED = "bh call server setWhitelistEnforced true"
# Player b is no operator and not on the list. Paper kicks only where a command changes the whitelist.
SCENARIOS += [
    settings("whitelist-api", ENFORCED, *(f"bh call server setWhitelist {on}" for on in ("true", "true", "false", "false"))),
    settings("whitelist-enforce-later", "bh call server setWhitelist true", ENFORCED, ENFORCED),
    settings("whitelist-reload", "bh settings file pt00001", "bh call server reloadWhitelist", ENFORCED, "bh call server setWhitelist true",
             "bh settings file", "bh call server reloadWhitelist"),
    settings("whitelist-listed", ENFORCED, "bh call server setWhitelist true", "bh call playerB setWhitelisted true",
             "bh call playerB setWhitelisted false"),
    settings("whitelist-refused", "bh call playerB setWhitelisted true", "bh call playerB setWhitelisted true", "bh settings refuse",
             "bh call playerB setWhitelisted false", "con whitelist remove pt00001", "con whitelist add pt00000"),
    settings("kick-cause", *(f"bh call playerB kick x {cause}" for cause in ("TIMEOUT", "FLYING_VEHICLE", "PLUGIN")), "bh call playerB kickPlayer x"),
    # The command answers as if the kick a plugin refused had happened.
    {"name": "kick-command-refused", "events": ("PlayerKickEvent",), "steps": [
        "bh policy PlayerKickEvent cancel", "a /kick pt00001 bye", "wait 0.5", "bh policy clear"]},
    settings("whitelist-command", ENFORCED, *(f"con whitelist {how}" for how in ("on", "on", "add pt00001", "remove pt00001", "reload", "off", "off"))),
    settings("whitelist-plugin-command", ENFORCED, *(f"bh call server dispatchCommand @console whitelist_{how}" for how in ("on", "on", "reload", "off"))),
    settings("whitelist-player-command", ENFORCED, "a /whitelist on", "a /whitelist off"),
    settings("ban", "bh call playerB ban x null x", "con pardon pt00001", "bh call playerB ban x null x false", "con pardon pt00001", "bh call server banIP 127.0.0.1", "bh call server unbanIP 127.0.0.1",
             "con ban pt00001", "con pardon pt00001"),
    {"name": "timed-bans", "events": (), "steps": [
        "bh bans made", "wait 0.5", "bh bans changed", "wait 0.5", "bh bans ends", "wait 3", "bh bans over", "wait 0.5"]},
    settings("default-mode", *(f"bh call server setDefaultGameMode {mode}" for mode in ("ADVENTURE", "SURVIVAL", "null"))),
    settings("idle-timeout", *(f"bh call server setIdleTimeout {n}" for n in (30, -5, 0))),
    settings("max-players", *(f"bh call server setMaxPlayers {n}" for n in (7, 1, -1, 20))),
    settings("distances", *(f"bh call world {how} {n}" for how in ("setViewDistance", "setSimulationDistance") for n in (5, 1, 10))),
]

# The last scenario: a bot leaves (kicked); nothing may run after it.
LAST = {"name": "kick", "steps": ["bh call playerB kick #0", "wait 2"]}

# Episodes a story leaves out: world generators (slow, other worlds) and those whose outcome is
# Vanilla's randomness or the harness's timing (drops flying off, random ticks, flowing water),
# which would carry into every later step of the story.
STORY_SKIP = {"generator-switches", "death", "death-keep", "break-survival", "break-survival-exp", "drop", "slime",
              "bat-wake", "spread-grass", "lightning", "time", "tnt", "tnt-cancel", "fluid", "bucket-empty",
              "falling-block", "coral-fade", "pig-collide", "bucket-fill", "portal", "probe-plugin-message", "probe-paths", "probe-commands",
              "probe-world-in-event", "take-interact-remove-give", "take-pickup-remove", "take-place-empty-slot",
              "take-drop-empty-slot", "shoot-bow", "shoot-crossbow", "shoot-mobs",
              "shoot-bow-write", "shoot-bow-replace", "shoot-bow-remove", "shoot-bow-cancel", "shoot-bow-replace-cancel",
              "shoot-bow-launch-cancel", "shoot-volley-replace", "shoot-volley-remove", "shoot-volley-launch-cancel",
              "shoot-vehicles", "damage-by-shot", "damage-by-tnt", "shoot-cancel-give-back", "shoot-cancel-ammo", "shoot-no-consume",
              "shoot-cancel-crossbow", "jump-api", "inventory-max-stack", "say-in-execute",
              "entity-command_block_minecart-api", "entity-hopper_minecart-api",
              # registered differences that change what comes after them: the order of the events, the item a
              # creative player keeps
              "teleport-nether-in-swing", "teleport-nether-async-in-swing", "hanging"}
# The deaths of a prepared player: its healing, the void and the respawn place hold only within the scenario.
STORY_SKIP |= {s["name"] for s in SCENARIOS if s["name"].startswith(("death-cancel-", "death-level-", "death-keep-items-", "death-screen"))}
# A crossbow is drawn as long as the harness's timing has it.
STORY_SKIP |= {s["name"] for s in SCENARIOS if s["name"].startswith(("load-crossbow-", "physics-", "settings-"))}
# Their waits end a brew or an item as the harness's timing has it, a bed needs the night, and fires need stepped ticks.
STORY_SKIP |= {s["name"] for s in SCENARIOS if s["name"].startswith(("brew-", "block-exp-", "furnace-", "lectern-", "fire-", "goes-"))} | {"bed-enter"}
# The events the fixed scenarios set policies for: the ones a story cancels at random.
STORY_EVENTS = sorted({s.split()[2] for sc in SCENARIOS for s in sc["steps"] if s.startswith("bh policy ")})


# Steps after which a client loads a world. It tells the server so or 60 ticks pass (PlayerClientLoadedWorldEvent).
LOADS_WORLD = re.compile(r"run tp pt|teleport(Async)? \S+,world|setHealth 0$|kill pt")


def settled(steps):
    """The steps with a wait of at least 4 s where a client loads a world: with less the event's place among
    the next steps' events is chance."""
    out = []
    for s in steps:
        if out and s.startswith("wait ") and LOADS_WORLD.search(out[-1]):
            s = f"wait {max(4, float(s.split()[1])):g}"
        out.append(s)
    return out


def drawn(options, *place):
    """One of the options, by chance of its name and the place it is drawn for: a new option changes few
    draws, where random.choice changes them all, and with them what every story does."""
    return min(options, key=lambda o: hashlib.sha256("/".join(map(str, (*place, o))).encode()).digest())


def stories(seed, count, length=6):
    """Seeded connected scenarios: episodes (the steps of fixed scenarios) one after the other
    without a reset between them, with random cancellations of events (policies that hold for the
    rest of the story), seeded random API calls that build on what the steps before left (bh chain)
    and saves with a load back (bh persist: the state after it is compared), ending with a save.
    The same seed gives the same stories on both servers and in every run."""
    rng = random.Random(seed)
    pool = {s["name"]: s for s in SCENARIOS if s["name"] not in STORY_SKIP}
    out = []
    for k in range(count):
        steps, parts = [], []
        for link in range(length):
            r = rng.random()
            if r < 0.55:
                episode = pool[drawn(pool, seed, k, link)]
                parts.append(episode["name"])
                steps += settled(episode["steps"])
            elif r < 0.7:
                steps.append(f"bh policy {drawn(STORY_EVENTS, seed, k, link)} {rng.choice(['cancel', 'cancel', 'uncancel'])}")
            elif r < 0.9:
                steps.append(f"bh chain {rng.randrange(1 << 31)} {rng.randint(3, 12)}")
            else:
                steps.append("bh persist")
        steps.append("bh persist")
        out.append({"name": f"story-{seed}-{k}", "steps": steps, "parts": parts})
    return out
