# SPDX-License-Identifier: Apache-2.0
"""Scenarios of plugins that take, move or replace an item in the middle of its use (examples/behave, HandItems).

In one event a listener takes every stack of the item out of a place, keeps, stores or replaces it, and
`hand count` says afterwards how many there are: no item may be lost or there twice. ALL has every way
an item goes with every event on it, which takes long: run them with `--only 'hand-*'` or a narrower pattern.
DAILY, one or two of each mechanism, belongs to every run of the comparison (scripts/behave_test.py).
Paper doubles some of them; Soulshale does not, which scripts/behave-known.txt registers.
"""

from behave_scenarios import BOW_SHOT, FAR, HOME_AGAIN, NETHER, PULSE, give, survival

# The first scenario there builds the floor, which needs the forced chunk.
FAR = ["wait 3" if s == "wait 1" else s for s in FAR]

# The uses of an item: its name, the item that is counted, what is there before, the steps, what tidies up, and the events
# in which a listener takes the item away.
HAND_USES = (
    ("trident", "TRIDENT", (give("TRIDENT"),), BOW_SHOT, (),
     ("PlayerStopUsingItemEvent", "PlayerLaunchProjectileEvent", "ProjectileLaunchEvent", "PlayerItemDamageEvent", "PlayerInteractEvent")),
    ("bow", "ARROW", (give("BOW"), give("ARROWx8", 9)), BOW_SHOT, (),
     ("PlayerStopUsingItemEvent", "EntityShootBowEvent", "ProjectileLaunchEvent", "PlayerItemDamageEvent")),
    ("bow-item", "BOW", (give("BOW"), give("ARROWx8", 9)), BOW_SHOT, (),
     ("EntityShootBowEvent", "ProjectileLaunchEvent", "PlayerItemDamageEvent")),
    ("crossbow", "ARROW", (give("CROSSBOW"), give("ARROWx8", 9)), BOW_SHOT, (), ("EntityLoadCrossbowEvent",)),
    *((item.lower(), item, (give(f"{item}x8"),), ("a !useitem", "wait 0.5"), (),
       ("PlayerInteractEvent", "PlayerLaunchProjectileEvent", "ProjectileLaunchEvent")) for item in ("SNOWBALL", "ENDER_PEARL")),
    ("bread", "BREAD", (give("BREADx8"),), ("a !useitem", "wait 2.5"), (),
     ("PlayerItemConsumeEvent", "FoodLevelChangeEvent", "PlayerStatisticIncrementEvent")),
    ("water", "WATER_BUCKET", (give("WATER_BUCKET"), "con setblock 0 201 2 stone"), ("a !useitem",),
     ("con setblock 0 201 1 air", "con setblock 0 201 2 air"), ("PlayerInteractEvent", "PlayerBucketEmptyEvent")),
    ("stone", "STONE", (give("STONEx8"), "con setblock 1 200 1 dirt"), ("a !use 1 200 1 1",),
     ("con setblock 1 201 1 air", "con setblock 1 200 1 air"), ("PlayerInteractEvent", "BlockCanBuildEvent", "BlockPlaceEvent")),
    ("bone-meal", "BONE_MEAL", (give("BONE_MEALx8"), "con setblock 1 199 1 farmland", "con setblock 1 200 1 wheat"), ("a !use 1 200 1 1",),
     ("con setblock 1 200 1 air", "con setblock 1 199 1 stone"), ("BlockFertilizeEvent",)),
    ("compost", "CAKE", (give("CAKE"), "con setblock 1 200 1 composter"), ("a !use 1 200 1 1",), ("con setblock 1 200 1 air",),
     ("EntityCompostItemEvent", "EntityChangeBlockEvent")),
    ("egg", "PIG_SPAWN_EGG", (give("PIG_SPAWN_EGGx8"), "con setblock 1 200 1 dirt"), ("a !use 1 200 1 1",), ("con setblock 1 200 1 air",),
     ("CreatureSpawnEvent",)),
    ("stand", "ARMOR_STAND", (give("ARMOR_STANDx8"), "con setblock 1 200 1 dirt"), ("a !use 1 200 1 1",), ("con setblock 1 200 1 air",),
     ("EntityPlaceEvent", "CreatureSpawnEvent")),
    ("feed", "CARROT", (give("CARROTx8"), "con execute at @e[type=pig,limit=1] run tp pt00000 ~1 ~ ~"), ("a !interact {eid:pig}",), (),
     ("PlayerInteractAtEntityEvent", "EntityEnterLoveModeEvent")),
    ("drop", "STONE", (give("STONEx8"),), ("a !drop",), (), ("PlayerDropItemEvent",)),
    ("drop-all", "STONE", (give("STONEx8"),), ("a !drop all",), (), ("PlayerDropItemEvent",)),
    ("swap", "STONE", (give("STONEx8"),), ("a !swap",), (), ("PlayerSwapHandItemsEvent",)),
    ("totem", "TOTEM_OF_UNDYING", (give("TOTEM_OF_UNDYING"),), ("con damage pt00000 100",), (), ("EntityDamageEvent", "EntityResurrectEvent")),
    ("death", "STONE", (give("STONEx8"),), ("con damage pt00000 100", "a !respawn", "wait 1"), (), ("EntityDamageEvent", "PlayerDeathEvent")),
    ("world", "STONE", (give("STONEx8"),), (f"{NETHER} tp pt00000 0.5 200 0.5", "wait 2", "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", "wait 1"), (),
     ("PlayerTeleportEvent", "PlayerChangedWorldEvent")),
)


def hand_items(name, material, before, steps, after, event, how):
    return {"name": f"hand-{name}-{event}-{how}", "events": [], "steps": [
        survival(), "bh call playerA setFoodLevel 10", *before, "wait 0.5", f"bh hand {event} {how} {material}", *steps, "wait 0.5",
        f"bh hand count {material} {name}-{event}-{how}", *after, "bh hand clear"]}


# What the game does with the items of a machine or a menu: its name, the item that is counted, what is there before, the steps,
# what tidies up, and the events in which a listener takes the item away, with the ways it does.
def filled(block, item, count=8, slot=0):
    return f'con setblock 1 200 1 {block}{{Items:[{{Slot:{slot}b,id:"minecraft:{item}",count:{count}}}]}}'


def on_cursor(*steps):
    return ("bh call playerA setItemOnCursor STONEx8", "wait 0.3", *steps)


NO_MACHINE = ("con setblock 0 200 1 air", "con setblock 1 200 1 air", "con fill 1 201 1 1 203 1 air", "con setblock 1 199 1 smooth_stone")
GONE_FROM = {"block": ("take@block", "chest@block", "swap@block"), "slot": ("take", "move", "chest", "take@current"),
             "cursor": ("take@cursor", "move@cursor", "chest@cursor", "take@held"), "top": ("take@top", "move@top", "chest@top"),
             "far": ("take@far", "move@far"), "other": ("take@other", "move@other", "take@current"), "into-far": ("take@cursor", "move@cursor", "send@cursor"),
             "send": ("take", "send")}
MOVED_ITEMS = (
    *((f"dispense-{item}", item.upper(), (*before, filled("dispenser[facing=up]", item)), PULSE, NO_MACHINE, "block", events)
      for item, before, events in (
          ("stone", (), ("BlockPreDispenseEvent", "BlockDispenseEvent", "ItemSpawnEvent")),
          # It sticks to the stone above, else it falls back and may hit a player.
          ("arrow", ("con setblock 1 203 1 stone",), ("BlockDispenseEvent", "ProjectileLaunchEvent")),
          ("snowball", (), ("BlockDispenseEvent", "ProjectileLaunchEvent")),
          ("pig_spawn_egg", (), ("BlockDispenseEvent", "CreatureSpawnEvent")),
          ("bone_meal", ("con setblock 1 200 1 stone", "con setblock 1 201 1 cherry_sapling"), ("BlockDispenseEvent",)),
          ("tnt", (), ("BlockDispenseEvent",)))),
    ("dispense-helmet", "IRON_HELMET", (filled("dispenser[facing=up]", "iron_helmet", 1), "con summon armor_stand 1.5 201 1.5"), PULSE,
     (*NO_MACHINE, "con kill @e[type=armor_stand,x=1.5,y=201,z=1.5,distance=..2]"), "block", ("BlockDispenseEvent", "BlockDispenseArmorEvent")),
    ("dispense-flint", "FLINT_AND_STEEL", (filled("dispenser[facing=up]", "flint_and_steel", 1),), PULSE, NO_MACHINE, "block", ("BlockIgniteEvent",)),
    ("drop-into", "STONE", ("con setblock 1 201 1 barrel", filled("dropper[facing=up]", "stone")), PULSE, NO_MACHINE, "block",
     ("BlockPreDispenseEvent", "InventoryMoveItemEvent")),
    ("hopper", "STONE", ("con setblock 1 199 1 barrel", filled("hopper[facing=down]", "stone")), ("wait 5",), NO_MACHINE, "block", ("InventoryMoveItemEvent",)),
    ("fuel", "COAL", ('con setblock 1 200 1 furnace{Items:[{Slot:0b,id:"minecraft:raw_iron",count:3},{Slot:1b,id:"minecraft:coal",count:8}]}',),
     ("wait 1",), NO_MACHINE, "block", ("FurnaceBurnEvent", "FurnaceStartSmeltEvent")),
    ("smelt", "RAW_IRON", ('con setblock 1 200 1 furnace{cooking_time_spent:190s,cooking_total_time:200s,lit_time_remaining:900s,lit_total_time:1600s,'
                           'Items:[{Slot:0b,id:"minecraft:raw_iron",count:8}]}',), ("wait 1",), NO_MACHINE, "block", ("FurnaceSmeltEvent",)),
    ("click-chest", "STONE", (filled("barrel", "stone"), "a !use 1 200 1 1", "wait 0.5"), ("a !click 0",), ("a !close", *NO_MACHINE), "block", ("InventoryClickEvent",)),
    ("shift-chest", "STONE", (filled("barrel", "stone"), "a !use 1 200 1 1", "wait 0.5"), ("a !shift 0",), ("a !close", *NO_MACHINE), "block", ("InventoryClickEvent",)),
    ("close-chest", "STONE", (filled("barrel", "stone"), "a !use 1 200 1 1", "wait 0.5"), ("a !close",), NO_MACHINE, "block", ("InventoryCloseEvent",)),
    *((f"click-{name}", "STONE", (give("STONEx8"), "wait 0.3"), (step,), (), "slot", events) for name, step, events in (
        ("pickup", "a !click 36", ("InventoryClickEvent",)), ("half", "a !press pickup 36 1", ("InventoryClickEvent",)),
        ("shift", "a !shift 36", ("InventoryClickEvent",)), ("number", "a !number 36 3", ("InventoryClickEvent",)),
        ("offhand", "a !number 36 40", ("InventoryClickEvent",)),
        ("throw", "a !press throw 36 1", ("InventoryClickEvent", "PlayerDropItemEvent", "ItemSpawnEvent")),
        ("throw-one", "a !press throw 36 0", ("InventoryClickEvent", "PlayerDropItemEvent")))),
    *((f"cursor-{name}", "STONE", (*before, *on_cursor()), (step,), (), "cursor", events) for name, before, step, events in (
        ("place", (), "a !click 37", ("InventoryClickEvent",)), ("one", (), "a !press pickup 37 1", ("InventoryClickEvent",)),
        ("swap", (give("DIRTx3", 1),), "a !click 37", ("InventoryClickEvent",)),
        ("drop", (), "a !press pickup -999 0", ("InventoryClickEvent", "PlayerDropItemEvent", "ItemSpawnEvent")),
        ("drop-one", (), "a !press pickup -999 1", ("InventoryClickEvent", "PlayerDropItemEvent")),
        ("collect", (give("STONEx8", 2), give("STONEx8", 3)), "a !press pickup_all 40 0", ("InventoryClickEvent",)),
        ("close", (), "a !close", ("InventoryCloseEvent",)), ("plugin-closes", (), "bh call playerA closeInventory", ("InventoryCloseEvent",)))),
    ("cursor-drag", "STONE", on_cursor(), ("a !drag 37 38",), (), "cursor", ("InventoryDragEvent",)),
    ("cursor-close-chest", "STONE", (filled("barrel", "dirt"), "a !use 1 200 1 1", "wait 0.5", *on_cursor()), ("a !close",), NO_MACHINE, "cursor",
     ("InventoryCloseEvent",)),
    ("cursor-close-full", "STONE", ("con setblock 1 200 1 air", *(give("DIRTx64", n) for n in range(36)), *on_cursor()), ("a !close",), (), "cursor",
     ("InventoryCloseEvent", "PlayerDropItemEvent")),
    ("cursor-menu", "STONE", (filled("barrel", "dirt"), *on_cursor()), ("bh call playerA openInventory @tile:1,200,1",), ("a !close", *NO_MACHINE), "cursor",
     ("InventoryOpenEvent", "InventoryCloseEvent")),
    ("cursor-death", "STONE", on_cursor(), ("con damage pt00000 100", "a !respawn", "wait 1"), (), "cursor", ("PlayerDeathEvent", "InventoryCloseEvent")),
    ("cursor-leave", "STONE", on_cursor(), ("a !leave", "wait 1", "rejoin", "wait 1"), (), "cursor", ("InventoryCloseEvent", "PlayerQuitEvent")),
    ("cursor-world", "STONE", on_cursor(), (f"{NETHER} tp pt00000 0.5 200 0.5", "wait 2", "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5",
                                           "wait 1"), (), "cursor", ("PlayerTeleportEvent", "PlayerChangedWorldEvent")),
    ("grid-close", "STONE", on_cursor("a !click 1", "wait 0.3"), ("a !close",), (), "top", ("InventoryCloseEvent",)),
    ("table-close", "STONE", ("con setblock 1 200 1 crafting_table", "a !use 1 200 1 1", "wait 0.5", *on_cursor("a !click 1", "wait 0.3")), ("a !close",),
     NO_MACHINE, "top", ("InventoryCloseEvent",)),
    ("anvil-close", "STONE", ("con setblock 1 200 1 anvil", "a !use 1 200 1 1", "wait 0.5", *on_cursor("a !click 0", "wait 0.3")), ("a !close",),
     NO_MACHINE, "top", ("InventoryCloseEvent",)),
    ("grid-craft", "OAK_LOG", ("bh call playerA setItemOnCursor OAK_LOGx8", "wait 0.3", "a !click 1", "wait 0.3"), ("a !click 0",), (), "top",
     ("CraftItemEvent",)),
    ("grid-craft-all", "OAK_LOG", ("bh call playerA setItemOnCursor OAK_LOGx8", "wait 0.3", "a !click 1", "wait 0.3"), ("a !shift 0",), (), "top",
     ("CraftItemEvent", "PrepareItemCraftEvent")),
    ("trade", "STONE", (give("STONEx8"), "bh shop trade", "wait 0.5", "a !shift 30", "wait 0.3"), ("a !click 2",), ("a !close",), "top",
     ("InventoryClickEvent", "PlayerPurchaseEvent")),
    *((f"far-chest-{name}", "STONE", (*FAR, f"{NETHER} " + filled("barrel", "stone")[4:], "bh hand open", "wait 0.5", *before), (step,),
       ("a !close", f"{NETHER} setblock 1 200 1 air", *HOME_AGAIN), place, events) for name, before, step, place, events in (
        ("pickup", (), "a !click 0", "far", ("InventoryClickEvent",)), ("shift", (), "a !shift 0", "far", ("InventoryClickEvent",)),
        ("number", (), "a !number 0 3", "far", ("InventoryClickEvent",)), ("close", (), "a !close", "far", ("InventoryCloseEvent",)),
        ("throw", (), "a !press throw 0 1", "far", ("InventoryClickEvent", "PlayerDropItemEvent")))),
    *((f"far-{name}", "STONE", (*FAR, "bh call playerB addScoreboardTag looked", *before, "bh call playerA openInventory @tag:looked", "wait 0.5", *after), (step,),
       ("a !close", "bh call playerB removeScoreboardTag looked", "con clear pt00001", *HOME_AGAIN), place, events)
      for name, before, after, step, place, events in (
        ("pickup", ("con give pt00001 stone 8",), (), "a !click 0", "other", ("InventoryClickEvent",)),
        ("shift", ("con give pt00001 stone 8",), (), "a !shift 0", "other", ("InventoryClickEvent",)),
        ("throw", ("con give pt00001 stone 8",), (), "a !press throw 0 1", "other", ("InventoryClickEvent", "PlayerDropItemEvent")),
        ("place", (), on_cursor(), "a !click 8", "into-far", ("InventoryClickEvent",)),
        ("drag", (), on_cursor(), "a !drag 7 8", "into-far", ("InventoryDragEvent",)),
        ("close", (), on_cursor(), "a !close", "into-far", ("InventoryCloseEvent",)),
        ("put", (give("STONEx8"),), (), "a !shift 63", "send", ("InventoryClickEvent",)))),
)


ALL = [
    *(hand_items(name, material, before, steps, after, event, how)
      for name, material, before, steps, after, events in HAND_USES for event in events
      for how in ("take", "chest", *(("swap", "later") if name in ("trident", "bread", "stone") else ()), *(("less",) if name == "bread" else ()))),
    *(hand_items(name, material, before, steps, after, event, how)
      for name, material, before, steps, after, place, events in MOVED_ITEMS for event in events for how in GONE_FROM[place]
      if event == "InventoryClickEvent" or how not in ("take@current", "take@held"))]
DAILY_NAMES = (
    "hand-trident-ProjectileLaunchEvent-take", "hand-bow-ProjectileLaunchEvent-take", "hand-bread-PlayerItemConsumeEvent-take",
    "hand-bread-PlayerItemConsumeEvent-less",
    "hand-stone-BlockPlaceEvent-swap", "hand-drop-PlayerDropItemEvent-take", "hand-death-PlayerDeathEvent-chest",
    "hand-dispense-stone-ItemSpawnEvent-take@block", "hand-dispense-arrow-ProjectileLaunchEvent-take@block",
    "hand-dispense-pig_spawn_egg-CreatureSpawnEvent-chest@block", "hand-drop-into-InventoryMoveItemEvent-take@block",
    "hand-click-chest-InventoryClickEvent-take@block", "hand-cursor-place-InventoryClickEvent-take@cursor",
    "hand-cursor-close-InventoryCloseEvent-chest@cursor", "hand-grid-close-InventoryCloseEvent-take@top",
    "hand-far-chest-pickup-InventoryClickEvent-move@far", "hand-far-close-InventoryCloseEvent-send@cursor",
)
DAILY = [s for s in ALL if s["name"] in DAILY_NAMES]
assert len(DAILY) == len(DAILY_NAMES), "a name of DAILY_NAMES is no scenario"
