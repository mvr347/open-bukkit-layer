# SPDX-License-Identifier: Apache-2.0
"""The scenarios of scripts/scenario_test.py: per plugin its core features as players and admins
use them. Step syntax: see scenario_test.py. Bot a (pt00000) is op, bot b (pt00001) is not; both
are in creative mode on a smooth stone platform at y 199 from (-4, -4) to (8, 4), a at
(0.5, 200, 0.5), b at (3.5, 200, 0.5). Plugin names as on Hangar or Modrinth (catalogue titles).
"mask": regular expressions replaced by "#" in recorded texts (random or timing values).
"drop": regular expressions of chat and console lines left out (lines only timing produces).
"reference_gap": why a plugin of the scenario cannot run on the Paper reference (the plugin's own
incompatibility with that Minecraft version, or a Paper bug, see gap_when). Only while Paper really leaves a plugin disabled or
unloaded: then the Soulshale side runs alone (it must start, its bots join, every plugin enables,
no probe answers an error, no errors only it logs), status no-reference. Otherwise the scenario
compares as usual.
"gap_when": [<label>, <regex>]: the reference_gap holds while Paper's recorded result of <label>
(as JSON) matches <regex>, instead of while Paper leaves a plugin disabled (Paper runs the plugin
but does something wrong).
"unsupported": {"why", "log"}: the plugin refuses this Minecraft version on every server (its own
version check). While both servers leave it disabled and both logs match "log", nothing can be
compared: status unsupported.
"deviations": {<label>: {"why", "expect": [<regex>, ...]}}: results where Soulshale deliberately
differs from Paper (Paper's behaviour is a bug there): the label is not compared with Paper, its
Soulshale result (as JSON) must match every regex instead.
"expect": {<label>: [<regex>, ...]}: what Soulshale's result of a label (as JSON) must contain, also
when there is no reference to compare with (reference_gap): a result that misses one is a
difference.
The suite re-tests every scenario with a reference_gap or unsupported against the newest Paper
build and plugin versions when they are newer than the pins (scenario_test.py --suite; only the
hangar and modrinth pins are looked up, url and build pins are renewed by hand); it fails once the
marker no longer holds there.
"""

NUMBERS = [r"\d+(\.\d+)?"]

SKRIPT = """command /sktest [<text>]:
\ttrigger:
\t\tsend "hello %player% arg %arg-1%" to player
\t\tadd 1 to {scen::count}
\t\tsend "count %{scen::count}%" to player
\t\tgive player 3 diamond
\t\tset block at location(5, 205, 0, world "world") to gold block

on break of stone:
\tsend "no breaking %event-block%" to player
\tcancel event
"""

PANEL = """title: '&3Scenario Menu'
type: inventory
rows: 3
layout:
  11:
    - prize
  15:
    - info
items:
  prize:
    material: DIAMOND
    name: '&bPrize'
    left-click:
      commands:
        - '[console] say clicked in the menu'
        - '[give] DIAMOND 2'
        - '[close]'
  info:
    material: PAPER
    name: '&7Info'
"""

SCENARIOS = [
    {"name": "Player interaction actions", "plugins": ["EssentialsX"], "steps": [
        "fill -2 199 5 2 199 11 smooth_stone", "con setblock 1 200 0 stone",
        "probe listen interaction pt00000", "a !use 1 200 0 1", "await 5 interaction_result ~ used/",
        "a !move 0.75 200 3.5", "await 5 interaction_result ~ moved/", "probe actions interaction_result",
    ], "expect": {"actions": [
        r'use/false/20\.0/true', r'heal/true/20\.0', "actions/true/true/true/true",
        r'used/3\.5/1/24/12/10\.0/1/true/true/true',
        r'move/false/10\.0/true', r'moved/9\.5/2/8/10\.0',
    ]}},
    {"name": "Inventory session", "plugins": [], "steps": [
        "con item replace entity pt00001 hotbar.7 with emerald 5", "b !slot 7",
        "probe before remember_inventory pt00001", "rejoin",
        "probe stale old_inventory pt00001", "probe start inventory_session pt00001",
        "await 5 inventory_session_result ~ EMERALD", "probe saved inventory_session_result",
        "con item replace entity pt00001 hotbar.7 with diamond 4", "b !slot 6",
        "probe again inventory_session pt00001", "await 5 inventory_session_result ~ DIAMOND",
        "probe changed inventory_session_result", "probe async_stale old_reads",
    ], "expect": {
        "before": [r'^\{"7": "EMERALD x5"\}$'],
        "saved": [r'^\["EMERALD x5", \{"7": "EMERALD x5"\}, 7\]$'],
        "changed": [r'^\["DIAMOND x4", \{"7": "DIAMOND x4"\}, 6\]$'],
    }, "deviations": {
        "stale": {"why": "The layer rejects access to the previous session. Paper keeps the detached inventory.",
                  "expect": [r'^\[true, true, true, true, true, true, \[true, true, true\]\]$']},
        "async_stale": {"why": "Async reads of the previous session also fail explicitly.",
                        "expect": [r'^\[true, true, true\]$']},
    }},
    {"name": "Block break statistics", "plugins": [], "steps": [
        "probe listen break_stats", "con setblock 2 200 2 dirt", "wait 1", "b !dig 2 200 2", "wait 1",
        "probe start break_player pt00001", "wait 1",
        "con setblock 2 200 2 coal_ore", "wait 1", "b !dig 2 200 2", "wait 1",
        "probe counts break_stats_result pt00001", "probe actions break_player_result pt00001",
    ], "expect": {"actions": [
        "interact/respawn=null", "DIRT/respawn=null",
        r"STONE/12\.0/11/13/0\.25/0\.125/true/5/4/false", "level=12", "removed=true/AIR",
        r"interact/10\.0/12/9", r"COAL_ORE/10\.0/12/9", "level=13", r"after/10\.0/13/9",
        r"STONE/respawn=4\.5/200\.1/1\.5", r"interact/respawn=4\.5/200\.1/1\.5",
        r"COAL_ORE/respawn=4\.5/200\.1/1\.5", r"after/respawn=4\.5/200\.1/1\.5",
    ]}},
    {"name": "Removal data", "plugins": [], "steps": [
        "probe data removal_data pt00000",
    ], "expect": {"data": [r'^\["PLUGIN/true/true/42", "PLUGIN/false/false/null"\]$']}},
    {"name": "Damage display glow", "plugins": [], "steps": [
        "probe glow damage_glow pt00000",
        "probe husk husk_damage pt00000",
    ], "expect": {
        "glow": [r'^\[false, true, false, true, true\]$'],
        "husk": [r'^\[0\.94, 3\.0, -0\.06, 2\.94, 17\.06\]$'],
    }},
    {"name": "Baseline (no plugins)", "plugins": [], "steps": [
        "a /give pt00001 diamond 5", "a /tp pt00001 6.5 200 2.5", "wait 1",
        "probe give player pt00001", "b hello from b", "chat chat",
        "con setblock 2 200 2 stone", "b !dig 2 200 2", "wait 1", "probe dig blocks world 2 200 2 2 200 2",
        # Paper lists the players newest first, Vanilla (and Soulshale) in join order.
        "run list list", "chat end",
        # A plugin's own thread reads positions (voice chat plugins on their UDP thread).
        "probe near thread_pos pt00001", "con tp pt00001 300.5 200 0.5", "wait 1", "probe far thread_pos pt00001",
        "probe start game_mode pt00000", "await 5 game_mode_result ~ CREATIVE", "probe modes game_mode_result",
    ], "mask": [r"(?<=online: ).*"], "expect": {"modes": [
        r'^\[\["CREATIVE", "SURVIVAL", "PLUGIN", true, 7, 13, "APPLE", 3\], "SURVIVAL", '
        r'\["SURVIVAL", "CREATIVE", "PLUGIN", true, 7, 13, "APPLE", 3\], "CREATIVE", '
        r'\["CREATIVE", "SURVIVAL", "PLUGIN", true, 7, 13, "APPLE", 3\], "CREATIVE"\]$',
    ]}},
    {"name": "EssentialsX", "plugins": ["EssentialsX", "Vault"], "mask": [r"\d+ seconds?"], "steps": [
        "a /sethome base", "con tp pt00000 20.5 200 20.5", "a /home base", "wait 2",
        "probe home player pt00000", "chat homes",
        "con eco give pt00001 100", "wait 1", "probe bal_b bal pt00001",
        "b /pay pt00000 25", "wait 1", "probe bal_a bal pt00000", "probe bal_b2 bal pt00001",
        "run balance balance pt00001", "chat pay",
        "a /give pt00001 diamond 5", "a /i iron_ingot 3", "wait 1",
        "probe inv_b player pt00001", "probe inv_a player pt00000", "chat give",
        "b /msg pt00000 hello there", "a /r back to you", "chat msg",
        "a /gamemode survival", "a /fly", "a /heal", "wait 1", "probe gm player pt00000", "chat gm",
        "a /tphere pt00001", "wait 1", "probe tphere player pt00001", "chat tphere",
        "b /sethome", "b /balance", "chat nonop",
        "a /nick Tester", "wait 1", "probe nick player pt00000", "chat nick",
        "a /broadcast Hello everyone", "chat broadcast",
        "run seen seen pt00001",
        # /top reads the height map of generated terrain away from the platform.
        "con tp pt00000 40.5 120 40.5", "wait 2", "a /top", "wait 2", "probe top player pt00000", "chat top",
    ]},
    # EssentialsX listens to PlayerPickupArrowEvent (its fireball arrows); the probe records the
    # pickups and cancels them first: the arrow stays in the ground, then it is picked up.
    {"name": "Arrow pickup", "plugins": ["EssentialsX", "Vault"], "steps": [
        "probe mode_cancel arrows_mode cancel", "con summon arrow 6.5 201 0.5 {pickup:1b}", "wait 3",
        "con tp pt00000 6.5 200 0.5", "wait 2", "probe cancelled arrows_seen",
        "probe kept entities world 6.5 200 0.5 2", "probe inv_kept player pt00000",
        "probe mode_pass arrows_mode pass", "wait 2", "probe picked arrows_seen",
        "probe gone entities world 6.5 200 0.5 2", "probe inv_picked player pt00000",
    ]},
    {"name": "Interaction drops", "plugins": [], "steps": [
        "con tp pt00001 7.5 200 3.5", "con gamemode survival pt00000", "con setblock 2 200 -2 stone", "a !slot 2",
        "con setblock 3 200 1 note_block", "probe arm_break interaction_drop break pass",
        "a !dig 3 200 1", "wait 1.5", "a !finish 3 200 1", "wait 1",
        "probe break_drop interaction_drop check pt00000 total", "con kill @e[type=item]", "con clear pt00000",
        "con item replace entity pt00000 weapon.mainhand with emerald 4",
        "probe arm_pc interaction_drop player cancel", "a !use 2 200 -2 1",
        "probe player_cancelled interaction_drop check pt00000",
        "probe arm_wc interaction_drop world cancel", "a !use 2 200 -2 1",
        "probe world_cancelled interaction_drop check pt00000",
        "probe arm_w interaction_drop world pass", "a !use 2 200 -2 1",
        "probe world_drop interaction_drop check pt00000",
        "probe arm_p interaction_drop player pass", "a !use 2 200 -2 1",
        "probe player_drop interaction_drop check pt00000",
    ], "expect": {"break_drop": [r'"items": \["GOLD_INGOT x1"\]']}},
    # EntityDropItemEvent of a sheep a dispenser shears (cancelled: no wool drops, the sheep is
    # shorn all the same; then allowed) and Paper's PlayerPickBlockEvent of a middle click on a
    # block (cancelled: nothing changes; then moved to the last hotbar slot) and PlayerPickEntityEvent
    # of one on a cow (cancelled, then allowed: the creative player gets its spawn egg).
    {"name": "Drop and pick events", "plugins": [], "steps": [
        "probe dmode_cancel drops_mode cancel",
        'con setblock 5 200 -3 dispenser[facing=east]{Items:[{Slot:0b,id:"minecraft:shears",count:1}]}',
        "con summon sheep 6.5 200 -2.5 {NoAI:1b,Color:14b}", "wait 1",
        "con setblock 4 200 -3 redstone_block", "wait 2",
        "probe drops_cancelled drops_seen", "probe items_cancelled item_types world 6.5 200 -2.5 3",
        "probe dmode_pass drops_mode pass",
        'con setblock 5 200 3 dispenser[facing=east]{Items:[{Slot:0b,id:"minecraft:shears",count:1}]}',
        "con summon sheep 6.5 200 3.5 {NoAI:1b,Color:14b}", "wait 1",
        "con setblock 4 200 3 redstone_block", "wait 2",
        "probe drops_passed drops_seen", "probe items_passed item_types world 6.5 200 3.5 3",
        "con setblock 2 200 -2 emerald_block", "wait 1",
        "probe pmode_cancel picks_mode cancel", "a !pick 2 200 -2", "wait 1",
        "probe picks_cancelled picks_seen", "probe held_cancelled held pt00000", "probe inv_cancelled player pt00000",
        "probe pmode_slot picks_mode slot", "a !pick 2 200 -2", "wait 1",
        "probe picks_slot picks_seen", "probe held_slot held pt00000", "probe inv_slot player pt00000",
        "con summon cow 1.5 200 -1.5 {NoAI:1b}", "wait 2",
        "probe emode_cancel picks_mode cancel", "a !pickentity", "wait 1",
        "probe picks_entity_cancelled picks_seen", "probe inv_entity_cancelled player pt00000",
        "probe emode_pass picks_mode pass", "a !pickentity", "wait 1",
        "probe picks_entity picks_seen", "probe held_entity held pt00000", "probe inv_entity player pt00000",
    ]},
    # ExcellentCrates builds its crate items through nightcore, whose textured heads come from a
    # profile without UUID and name (Bukkit.createProfile(null, null), allowed on Paper).
    # The crate's cost without an icon gets nightcore's question mark head.
    {"name": "ExcellentCrates", "plugins": ["nightcore", "ExcellentCrates"],
     "files": {"plugins/ExcellentCrates/crates/scen.yml": "CostOptions:\n  free:\n    Enabled: true\n    Name: Free\n"},
     "steps": [
        "wait 2", "a /crate", "wait 1", "chat help",
        "run give crates give pt00000 scen 1", "wait 1", "probe inv player pt00000",
    ]},
    {"name": "EssentialsX Chat", "plugins": ["EssentialsX", "EssentialsX Chat", "Vault", "LuckPerms"], "steps": [
        "con lp group default meta setprefix 1 [Member]", "wait 2",
        "b hello world", "wait 1", "chat format",
        "a /me waves", "chat me",
    ]},
    {"name": "LuckPerms", "plugins": ["LuckPerms"], "steps": [
        "con lp creategroup vip", "con lp group vip permission set scen.node true",
        "con lp user pt00001 parent add vip", "wait 2",
        "probe perm_node perm pt00001 scen.node", "probe perm_other perm pt00001 scen.other",
        "con lp group vip permission set scen.other true", "wait 2", "probe perm_other2 perm pt00001 scen.other",
        "con lp user pt00001 permission set scen.denied false", "wait 1",
        "probe perm_denied perm pt00001 scen.denied",
        "con lp group default permission set scen.wild.* true", "wait 2", "probe perm_wild perm pt00001 scen.wild.x",
        "run groups lp listgroups", "run info lp user pt00001 permission info",
        "b /lp", "chat nonop",
        "a /lp user pt00001 meta setprefix 10 [VIP]", "wait 2", "chat op_lp",
        "run meta lp user pt00001 meta info",
    ]},
    {"name": "WorldEdit", "plugins": ["WorldEdit"], "steps": [
        "a //pos1 0,205,5", "a //pos2 2,207,7", "a //set stone", "wait 1",
        "probe set blocks world 0 205 5 2 207 7",
        "a //replace stone oak_planks", "wait 1", "probe replace blocks world 0 205 5 2 207 7",
        "a //walls glass", "wait 1", "probe walls blocks world 0 205 5 2 207 7",
        "a //undo", "a //undo", "wait 1", "probe undo blocks world 0 205 5 2 207 7",
        "a //size", "a //count stone", "chat edits",
        "a //copy", "con tp pt00000 10.5 200 0.5", "a //paste", "wait 1",
        "probe paste blocks world 10 205 5 12 207 7", "chat paste",
        "a //sphere stone 2", "wait 1", "probe sphere blocks world 8 198 -2 12 202 2",
        "a //wand", "wait 1", "probe wand player pt00000", "chat sphere",
        # A chest with its items copied and pasted (block entity data read and written).
        "con setblock 0 205 -3 chest[facing=south]", "con item replace block 0 205 -3 container.4 with diamond 9",
        "con tp pt00000 0.5 200 0.5", "a //pos1 0,205,-3", "a //pos2 0,205,-3", "a //copy",
        "con tp pt00000 0.5 200 3.5", "a //paste", "wait 1",
        "probe chest blocks world 0 205 0 0 205 0", "run chest_items data get block 0 205 0 Items",
    ]},
    {"name": "FastAsyncWorldEdit", "plugins": ["FastAsyncWorldEdit"], "drop": [r"[\d.]+s elapsed"],
     "expect": {"biome": ["gold_block"], "cut": ["minecraft:air"],
                "console:copied": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:restored": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:clipboard": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:helmet": ["minecraft:diamond_helmet"]}, "steps": [
        "a //pos1 0,205,5", "a //pos2 2,207,7", "a //set stone", "wait 6",
        "probe set blocks world 0 205 5 2 207 7",
        "a //replace stone oak_planks", "wait 6", "probe replace blocks world 0 205 5 2 207 7",
        "a //undo", "wait 6", "probe undo blocks world 0 205 5 2 207 7",
        "a //size", "chat edits",
        "a //copy", "wait 3", "con tp pt00000 10.5 200 0.5", "a //paste", "wait 6",
        "probe paste blocks world 10 205 5 12 207 7", "chat paste",
        "con fillbiome 0 204 4 3 207 7 minecraft:desert", "con tp pt00000 0.5 200 0.5", "wait 1",
        "con setblock 0 204 4 chest[facing=south]", "con item replace block 0 204 4 container.4 with diamond 9",
        "a //pos1 0,204,4", "a //pos2 2,206,5", "a //copy -b", "wait 3", "con tp pt00000 16.5 200 0.5", "wait 1", "a //paste -b", "wait 6",
        "con execute if biome 16 204 4 minecraft:desert run setblock 16 210 5 gold_block", "wait 1",
        "probe biome blocks world 16 210 5 16 210 5", "chat biomes",
        "run copied data get block 16 204 4 Items",
        'con summon armor_stand 1.5 205 4.5 {NoGravity:1b,Tags:["equipped"]}',
        "con item replace entity @e[type=armor_stand,tag=equipped,limit=1] armor.head with diamond_helmet",
        "a //cut -e -b", "wait 6", "probe cut blocks world 0 204 4 0 204 4",
        "con tp pt00000 48.5 200 0.5", "wait 1", "a //paste -e -b", "wait 6",
        "run helmet data get entity @e[type=armor_stand,tag=equipped,x=33,y=205,z=4,distance=..2,limit=1] equipment.head",
        "a //undo", "wait 6",
        "a //undo", "wait 6", "run restored data get block 0 204 4 Items",
        "a //paste", "wait 6",
        "run clipboard data get block 32 204 4 Items",
    ]},
    {"name": "WorldGuard", "plugins": ["WorldEdit", "WorldGuard"], "drop": [r"background saved"], "steps": [
        "con fill 10 200 10 14 200 14 stone",
        "a //pos1 10,190,10", "a //pos2 14,220,14", "a /rg define scenregion", "wait 1",
        "con tp pt00001 12.5 201 12.5", "wait 1", "b !dig 11 200 11", "wait 1",
        "probe denied blocks world 11 200 11 11 200 11", "chat denied",
        "a /rg addmember scenregion pt00001", "wait 1", "b !dig 13 200 13", "wait 1",
        "probe member blocks world 13 200 13 13 200 13", "chat member",
        "a /rg flag scenregion greeting Welcome to the region", "con tp pt00001 20.5 201 20.5", "wait 1",
        "con tp pt00001 12.5 201 12.5", "wait 2", "chat greeting",
        "a /rg list", "run info rg info scenregion -w world", "chat list",
    ]},
    # The spawn of the default world is set on the platform first: Vanilla's own spawn height
    # varies from start to start (trees of neighbouring chunks decorate in thread order).
    {"name": "Multiverse-Core", "plugins": ["Multiverse-Core"], "steps": [
        "a /mv setspawn", "wait 1",
        "con mv create scenworld normal -s 7", "wait 30", "probe worlds worlds",
        "con mv tp pt00000 scenworld",
        # Multiverse sets the world's game mode a tick after the player arrived there.
        "await 30 player pt00000 ~ \"gamemode\": \"SURVIVAL\"", "probe tp player pt00000",
        "run list mv list", "a /mv tp world", "wait 2", "probe back player pt00000", "chat tp_chat",
    ]},
    # Worlds creates its worlds through Paper's ServerLevel constructor and the server's level
    # methods (Mojang's classes); a world of its key worlds:scen is named worlds_scen, and the
    # list shows the loaded worlds by their dimension folders (World.getWorldPath).
    {"name": "Worlds", "plugins": ["Worlds"], "steps": [
        "run create world create scen type flat", "wait 20", "probe worlds worlds",
        "run list world list", "a /world teleport worlds:scen", "wait 3", "probe tp player pt00000", "chat tp",
    ]},
    {"name": "PlaceholderAPI", "plugins": ["PlaceholderAPI"], "steps": [
        "con papi ecloud download Player", "wait 10", "con papi reload", "wait 5",
        "probe player papi pt00000 %player_name%|%player_gamemode%|%player_world%|%player_x%|%player_y%|"
        "%player_health%|%player_is_op%|%player_food_level%",
        "run parse papi parse pt00000 %player_name% is in %player_world%", "run list papi list",
    ]},
    {"name": "Skript", "plugins": ["Skript"], "files": {"plugins/Skript/scripts/scenario.sk": SKRIPT}, "steps": [
        "wait 3", "a /sktest foo", "wait 1", "a /sktest bar", "wait 1",
        "probe inv player pt00000", "probe gold blocks world 5 205 0 5 205 0", "chat command",
        "con setblock 3 201 2 stone", "b !dig 3 201 2", "wait 1",
        "probe stone blocks world 3 201 2 3 201 2", "chat event",
    ]},
    {"name": "Chunky", "plugins": ["Chunky"], "mask": [r"\d+(\.\d+)?%", r"\d+(\.\d+)? cps", r"ETA: .*"], "steps": [
        "run world chunky world world", "run center chunky center 1000 1000", "run radius chunky radius 40",
        "probe before generated world 60 60 64 64", "con chunky start", "wait 45", "probe generated generated world 60 60 64 64",
        "run selection chunky selection",
    ]},
    {"name": "GSit", "plugins": ["GSit"], "steps": [
        "a /sit", "wait 1", "probe sit player pt00000", "chat sit",
        "b /sit", "wait 1", "probe sit_b player pt00001", "chat sit_b",
        "a /lay", "wait 1", "probe lay player pt00000", "chat lay",
    ]},
    # The default header animates (a typed greeting, time and date in turn): those parts are masked.
    {"name": "TAB", "plugins": ["TAB"], "mask": NUMBERS + [r">>.*<<", r"\|\| .*"], "steps": [
        "con tab reload", "wait 5", "chat tab", "view tab", "probe list player pt00000",
    ]},
    {"name": "GriefPrevention", "plugins": ["GriefPrevention"], "steps": [
        "con fill 15 199 -6 27 199 6 stone", "con acb pt00000 2000",
        "con tp pt00000 21.5 200 0.5", "wait 1", "a /claim 5", "wait 1",
        "con tp pt00001 22.5 200 2.5", "wait 1", "b !dig 21 199 1", "wait 1",
        "probe denied blocks world 21 199 1 21 199 1", "chat denied",
        "a /trust pt00001", "wait 1", "b !dig 23 199 3", "wait 1",
        "probe trusted blocks world 23 199 3 23 199 3", "a /claimslist", "chat trusted",
    ]},
    {"name": "DecentHolograms", "plugins": ["DecentHolograms"],
     # 2.10.2 has NMS modules up to 26.3 only; the layer tells it 26.3 (PretendVersions).
     "reference_gap": "DecentHolograms 2.10.2 has no support for Minecraft 26.4 and disables itself on Paper",
     "steps": [
        "a /dh create scenholo &aHello World", "wait 1", "a /dh line add scenholo 1 Second line", "wait 1",
        "run list dh list", "chat out",
    ]},
    {"name": "FancyNpcs", "plugins": ["FancyNpcs"], "steps": [
        "a /npc create scennpc", "wait 1", "a /npc list", "a /npc info scennpc", "chat out",
        "a /give pt00000 diamond_chestplate", "wait 1", "a /npc equipment scennpc set chest @hand", "wait 1",
        "con tp pt00000 2.5 200 2.5", "wait 1", "a /npc move_here scennpc", "wait 1",
        "a /npc rotate scennpc 90 10", "a /npc turn_to_player scennpc true", "wait 2", "chat edit",
    ]},
    {"name": "HuskHomes", "plugins": ["HuskHomes"], "steps": [
        "wait 3", "a /sethome h1", "wait 4", "con tp pt00000 30.5 200 0.5", "wait 1", "a /home h1", "wait 6",
        "probe home player pt00000", "chat home",
        "a /setwarp w1", "wait 1", "a /warplist", "chat warp",
        "a /tpa pt00001", "wait 1", "b /tpaccept", "wait 5", "probe tpa player pt00000", "chat tpa",
    ]},
    {"name": "ViaVersion", "plugins": ["ViaVersion"], "steps": [
        "run list viaversion list", "a /viaversion list", "chat out",
    ]},
    {"name": "Maintenance", "plugins": ["Maintenance"], "steps": [
        "con maintenance on", "wait 3", "chat kicked", "motd motd", "run status maintenance status",
        "con maintenance off",
    ]},
    {"name": "LibertyBans", "plugins": ["LibertyBans"], "mask": NUMBERS, "steps": [
        "wait 3", "con ban pt00001 1h Scenario reason", "wait 3", "chat ban", "run banlist banlist",
        "run history history pt00001",
    ]},
    {"name": "MiniMOTD", "plugins": ["MiniMOTD"], "steps": ["motd motd"]},
    # A menu: open it, click the item that runs a console command, gives an item and closes the
    # menu; open it again and close it.
    {"name": "CommandPanels", "plugins": ["CommandPanels"], "files": {"plugins/CommandPanels/panels/scen.yml": PANEL},
     "steps": [
        "a /pa open scen", "wait 2", "probe open player pt00000", "chat open",
        "a !click 11", "wait 2", "probe clicked player pt00000", "chat clicked",
        "a /pa open scen", "wait 2", "a !close", "wait 1", "probe closed player pt00000", "chat closed",
    ]},
    {"name": "SimpleTPA", "plugins": ["SimpleTPA"], "steps": [
        "b /tpa pt00000", "wait 1", "chat request", "a /tpaccept pt00001", "wait 5",
        "probe tpa player pt00001", "chat accept",
        "a /tpahere pt00001", "wait 1", "b /tpdeny pt00000", "wait 1", "chat deny",
    ]},
    {"name": "AxGraves", "plugins": ["AxGraves"], "steps": [
        "con gamemode survival pt00001", "con give pt00001 diamond 3", "wait 1", "con kill pt00001",
        "wait 3", "probe grave entities world 3.5 200 0.5 4", "chat death",
    ]},
    {"name": "LevelledMobs", "plugins": ["LevelledMobs"], "mask": NUMBERS, "steps": [
        "wait 3", "con summon zombie 5 200 -2 {NoAI:1b}", "wait 3", "probe mob entities world 5 200 -2 2",
    ]},
    # LagFixer's mob AI reducer casts spawned mobs to CraftBukkit's CraftCreature and works on its
    # getHandle(). The craft probe records the CraftBukkit classes of the entities (NMS mode: the
    # hierarchy as on Paper, CraftHusk extends CraftZombie extends CraftMonster ...) and their handles;
    # its vehicle motion reducer does the same with CraftBoat and CraftMinecart.
    {"name": "LagFixer", "plugins": ["LagFixer"], "steps": [
        "wait 3", "con summon cow 6 200 -3 {NoAI:1b}", "con summon husk 7 200 -3 {NoAI:1b}",
        "con summon villager 5 200 -3 {NoAI:1b}", "wait 3",
        "probe mobs craft world 6 200 -3 2 CraftEntity,CraftLivingEntity,CraftMob,CraftCreature,CraftAgeable,"
        "CraftAnimals,CraftAbstractCow,CraftCow,CraftMonster,CraftZombie,CraftHusk,CraftAbstractVillager,CraftVillager",
        "con summon oak_boat 4 200 3", "con summon minecart 6 200 3", "wait 3",
        "probe vehicles craft world 5 200 3 2 CraftEntity,CraftVehicle,CraftBoat,CraftMinecart,CraftMinecartRideable",
    ]},
    # Paper fires VehicleCreateEvent (no EntitySpawnEvent) for a boat or minecart on every way it
    # enters the world: /summon, a plugin's spawn, a dispenser, its item. The probe records the
    # events and lets them pass, then cancels them: nothing enters, the dispensers and the player
    # keep their items (bot b in survival), nothing is dropped or doubled.
    {"name": "Vehicle create", "plugins": [],
     "deviations": {
         **{label: {"why": "Paper's dispenser takes the boat or minecart out even when a plugin cancels its"
                           " VehicleCreateEvent, so the item is lost; Soulshale keeps it in the dispenser",
                    "expect": [r"has the following block data: 2\b"]}
            for label in ("console:cancel_cart_disp", "console:cancel_boat_disp")},
     },
     "steps": [
        "con gamemode survival pt00001", "con setblock 3 200 2 rail",
        "con fill 7 198 -3 7 198 3 stone", "con setblock 7 199 -3 water", "con setblock 7 199 3 water",
        "con setblock 4 200 -3 rail", "con setblock 4 200 3 rail", "wait 1",
        "probe pass vehicles_mode pass",
        "con summon oak_boat -3 200 -3", "con summon minecart -1 200 -3",
        "probe pass_plugin vehicles_spawn world 1.5 200 -2.5 MINECART",
        "con setblock 3 200 -3 dispenser[facing=east]{Items:[{Slot:0b,id:\"minecraft:minecart\",count:2}]}",
        "con setblock 6 200 -3 dispenser[facing=east]{Items:[{Slot:0b,id:\"minecraft:oak_boat\",count:2}]}",
        "con setblock 3 201 -3 redstone_block", "con setblock 6 201 -3 redstone_block",
        "con give pt00001 minecart 2", "wait 1", "b !use 3 200 2 1", "wait 3",
        "probe pass_seen vehicles_seen", "probe pass_entities entities world 2 200 0 6",
        "probe pass_inv player pt00001", "run pass_cart_disp data get block 3 200 -3 Items[0].count",
        "run pass_boat_disp data get block 6 200 -3 Items[0].count",
        "con kill @e[type=!player]", "con setblock 3 200 2 air", "wait 1", "con setblock 3 200 2 rail",
        "wait 1", "probe cancel vehicles_mode cancel",
        "con summon oak_boat -3 200 3", "con summon minecart -1 200 3",
        "probe cancel_plugin vehicles_spawn world 1.5 200 3.5 MINECART",
        "con setblock 3 200 3 dispenser[facing=east]{Items:[{Slot:0b,id:\"minecraft:minecart\",count:2}]}",
        "con setblock 6 200 3 dispenser[facing=east]{Items:[{Slot:0b,id:\"minecraft:oak_boat\",count:2}]}",
        "con setblock 3 201 3 redstone_block", "con setblock 6 201 3 redstone_block",
        "wait 1", "b !slot 1", "wait 1", "b !use 3 200 2 1", "wait 3",
        "probe cancel_seen vehicles_seen", "probe cancel_entities entities world 2 200 0 6",
        "probe cancel_inv player pt00001", "run cancel_cart_disp data get block 3 200 3 Items[0].count",
        "run cancel_boat_disp data get block 6 200 3 Items[0].count",
    ]},
    # Casts damage sources to CraftDamageSource (getHandle) on damage and death; its Waystones sync
    # reads and writes MinecraftServer.getCommandStorage() each tick (the server's /data storage).
    {"name": "VillagersRemember", "plugins": ["VillagersRemember"], "steps": [
        "wait 3", "con summon villager 6 200 -3 {NoAI:1b}", "wait 2",
        "con damage @e[type=villager,limit=1,sort=nearest] 1 minecraft:player_attack by pt00000", "wait 2",
        "probe hurt craft world 6 200 -3 2 CraftLivingEntity,CraftVillager",
        "con kill @e[type=villager]", "wait 2", "probe dead craft world 6 200 -3 2 CraftVillager",
    ]},
    # More of the most used plugins.
    {"name": "EssentialsX Spawn", "plugins": ["EssentialsX Spawn", "EssentialsX"], "steps": [
        "con tp pt00000 6.5 200 -2.5", "wait 1", "a /setspawn", "wait 1", "con tp pt00000 0.5 200 3.5", "wait 1",
        "a /spawn", "wait 3", "probe spawn player pt00000", "b /spawn", "wait 3", "probe spawn_b player pt00001",
        "chat spawn",
    ]},
    {"name": "InvSee++", "plugins": ["InvSee++"], "steps": [
        "con give pt00001 iron_ingot 7", "wait 1", "a /invsee pt00001", "wait 2", "probe open player pt00000",
        "chat open", "a !close", "wait 1", "b /invsee pt00000", "wait 1", "chat nonop",
    ]},
    {"name": "Vanish", "plugins": ["Vanish"], "steps": [
        "a /vanish", "wait 2", "chat vanish", "a /vanish", "wait 2", "chat unvanish", "b /vanish", "wait 1", "chat nonop",
    ]},
    {"name": "Just TPA", "plugins": ["Just TPA"], "mask": NUMBERS, "steps": [
        "b /tpa pt00000", "wait 1", "chat request", "a /tpaccept", "wait 6", "probe tpa player pt00001", "chat accept",
    ]},
    {"name": "SetHome", "plugins": ["SetHome"], "steps": [
        "a /sethome h1", "wait 1", "con tp pt00000 20.5 200 0.5", "wait 1", "a /home h1", "wait 5",
        "probe home player pt00000", "chat home", "a /listhomes pt00000", "wait 1", "chat list",
    ]},
    {"name": "AuthMe", "plugins": ["AuthMe ReReloaded(Fork)"], "drop": [r"Please, register"], "steps": [
        "b /register Scen4rio!pw Scen4rio!pw", "wait 3", "chat register", "b hello", "wait 1", "chat after",
        "probe b player pt00001",
    ]},
    {"name": "ItemEdit", "plugins": ["ItemEdit"], "steps": [
        "con give pt00000 diamond_sword 1", "wait 1", "a /ie rename &bScenario Blade", "wait 1",
        "a /ie lore add &7first line", "wait 1", "probe item player pt00000", "chat edit",
    ]},
    {"name": "PlayerKits 2", "plugins": ["PlayerKits 2"], "steps": [
        "wait 3", "a /kit create scen", "wait 2", "chat create", "b /kit claim scen", "wait 2", "chat claim",
        "probe kit player pt00001",
    ]},
    {"name": "SmartSpawner", "plugins": ["SmartSpawner"], "steps": [
        "wait 3", "con ss give spawner pt00000 zombie 1", "wait 2", "probe given player pt00000", "chat give",
    ]},
    {"name": "ClearLag++", "plugins": ["ClearLag++"], "mask": NUMBERS, "steps": [
        "con summon item 2 200 -2 {Item:{id:\"minecraft:stone\",count:3}}", "wait 1",
        "con clearlag clear items", "wait 3", "probe items entities world 2 200 -2 3", "chat clear",
    ]},
    {"name": "LifeStealZ", "plugins": ["LifeStealZ"], "steps": [
        "wait 3", "con gamemode survival pt00001", "con kill pt00001", "wait 3", "chat death",
        "a /hearts pt00001", "wait 1", "chat hearts",
    ]},
    # A plugin's bootstrap raises Sharpness to level 10 (RegistryEntryAddEvent) and adds a pot pattern.
    {"name": "Registry entries", "plugins": ["local:registries"], "steps": [
        "probe sharpness registry enchantment minecraft:sharpness",
        "probe pattern registry decorated_pot_pattern openbukkit:probe",
        "a /give pt00000 diamond_sword", "wait 1", "a /enchant pt00000 minecraft:sharpness 10", "wait 1",
        "a /enchant pt00000 minecraft:sharpness 11", "wait 1", "chat enchant",
        "probe sword player pt00000",
    ]},
    # Paper's Player.loadData and saveData: the saved data file read again over the online player.
    {"name": "Player.loadData", "plugins": [], "steps": [
        "con give pt00000 diamond 5", "con give pt00000 iron_sword 1", "con effect give pt00000 speed 600 1",
        "wait 1", "con save-all", "wait 3",
        "con clear pt00000", "con effect clear pt00000", "con tp pt00000 5.5 200 -2.5", "wait 2",
        "probe changed player pt00000",
        "probe load loaddata pt00000", "wait 3", "probe loaded player pt00000",
        "probe none loaddata pt00001", "wait 2", "probe none_b player pt00001",
        # saveData writes the live state at once: cleared after it, loadData brings it back.
        "con give pt00000 gold_ingot 3", "wait 1", "probe saveload saveload pt00000", "wait 3",
        "probe reloaded player pt00000", "chat chat",
    ]},
    # Paper's StructuresLocateEvent around /locate and World.locateNearestStructure: the searches
    # as listeners see them, then cancelled, answered by the listener and narrowed by it.
    {"name": "StructuresLocateEvent", "plugins": [], "steps": [
        "probe mode_pass locate_mode pass",
        "run pass execute positioned 0 200 0 run locate structure minecraft:village_plains",
        "probe api_pass locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_pass locate_seen",
        "probe mode_cancel locate_mode cancel",
        "run cancel execute positioned 0 200 0 run locate structure #minecraft:village",
        "probe api_cancel locate world 0 200 0 minecraft:desert_pyramid 50 true",
        "probe seen_cancel locate_seen",
        "probe mode_result locate_mode result",
        "run result execute positioned 0 200 0 run locate structure minecraft:village_plains",
        "probe api_result locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_result locate_seen",
        "probe mode_narrow locate_mode narrow",
        "probe api_narrow locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_narrow locate_seen",
        "probe mode_end locate_mode pass",
    ]},
    # A world created from a command while 16 compute threads are cold, with a parallel generator
    # that calls back into the server from its chunk steps, getDefaultPopulators and WorldInitEvent
    # inside a synchronized method (plot plugins): no deadlock, no crash, the world loads.
    {"name": "World creation reentrancy", "plugins": ["local:reentrancy"],
     "files": {"soulshale.toml": 'profile = "paper"\n\n[plugins.openbukkit]\nauto-update = false\n\n'
                                 '[performance.threads]\ncompute = 16\n'},
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], "steps": [
        "con reentrancy create reentrant", "wait 20", "probe worlds worlds",
        "run check reentrancy check reentrant",
    ]},
    # Block containers, merchants and block data as plugins use them (local:containers, see its
    # ContainersPlugin): what the plugin reads and what the world holds after the tick (comparator
    # output, /data get), and that nothing is duplicated or lost when a plugin writes a container in
    # the same tick as a click, a shift-click, a hopper, the block breaking or its chunk unloading.
    {"name": "Containers", "plugins": ["local:containers"],
     # Whether a chunk unloads at once differs (Paper keeps it loaded a while); what it holds after counts.
     "drop": [r"[Gg]enerat", r"Preparing", r"ct (reload|unloadwrite): unloaded"], "steps": [
        # A plugin's merchant: the player pays in the menu, takes the result, the plugin sees the use.
        "con give pt00001 emerald 3", "wait 1", "con ct merchant pt00001", "wait 2", "chat merchant",
        "b !click 30", "b !click 0", "wait 1", "b !click 2", "b !click 31", "wait 1",
        "run uses_open ct uses", "b !close", "wait 1", "probe traded player pt00001", "run uses_closed ct uses",
        "con clear pt00001",
        # A chest and its comparator: plugin writes, comparator output after the tick, /data get.
        "con setblock -2 200 -2 chest[facing=south]", "con setblock -2 200 -1 comparator[facing=north]",
        "run put ct put -2 200 -2 0 DIAMOND 64", "wait 1", "run cmp_one data get block -2 200 -1 OutputSignal",
        "run fill ct fill -2 200 -2 DIAMOND 64", "wait 1", "run cmp_full data get block -2 200 -1 OutputSignal",
        "run items_data data get block -2 200 -2 Items[0].count", "run get ct get -2 200 -2",
        "run pdc_near ct pdc -2 200 -2 owner bob",
        "run pdc_near_data data get block -2 200 -2 PublicBukkitValues.\"openbukkitcontainers:owner\"",
        "probe cmp blocks world -2 200 -1 -2 200 -1",
        # Single slots written past the size, cut to the stack size, cleared.
        "run put_big ct put -2 200 -2 1 EMERALD 99", "run put_clear ct put -2 200 -2 0 DIAMOND 0",
        "run put_out ct put -2 200 -2 27 DIAMOND 1",
        # The chest as a structure (block entity data read and written), placed 6 blocks north.
        "run struct ct struct -2 200 -2 -2 200 -2 0 0 -6", "wait 1", "run struct_get ct get -2 200 -8",
        # A double chest: the player's click and shift-click while a plugin moves the clicked stack
        # out in the click event; nothing may be doubled.
        "con setblock 5 200 -2 chest[facing=south,type=right]", "con setblock 6 200 -2 chest[facing=south,type=left]",
        "run dfill ct fill 5 200 -2 DIAMOND 4", "run dtotal ct total DIAMOND 5 200 -2 6 200 -2",
        "run viewers ct viewers 5 200 -2 pt00000 pt00001",
        "con ct guard 5 200 -2", "b !use 5 200 -2 3", "wait 1", "b !click 0", "wait 1", "b !shift 2", "wait 1",
        "b !click 53", "wait 1", "b !close", "con ct guard off", "wait 1",
        "run dtotal_click ct total DIAMOND 5 200 -2 6 200 -2", "run dget ct get 5 200 -2",
        # A hopper pulls from the double chest while the plugin moves an item every tick.
        "con clear pt00001", "con setblock 6 199 -2 hopper[facing=down]",
        "run churn ct churn 5 200 -2 60", "wait 5",
        "run dtotal_churn ct total DIAMOND 5 200 -2 6 200 -2 6 199 -2",
        # Written, broken and written again in one tick: the first write drops, the second is lost.
        "con setblock -2 200 2 chest[facing=north]", "run breakwrite ct breakwrite -2 200 2", "wait 2",
        "run break_diamonds ct total DIAMOND -2 200 2", "run break_emeralds ct total EMERALD -2 200 2",
        "con kill @e[type=item]",
        # Written in the tick its chunk unloads: saved once, read again after loading.
        "run far ct far", "run unloadwrite ct unloadwrite", "wait 2", "run far_get ct get 4000 200 4000",
        # A block's persistent data: set, as /data sees it, kept over unloading and saving.
        "run pdc ct pdc 4000 200 4000 owner alice", "run pdc_get ct pdcget 4000 200 4000",
        "con save-all", "wait 2",
        "run pdc_reload ct reload 4000 200 4000", "wait 2", "run pdc_get2 ct pdcget 4000 200 4000",
        "run unloadwrite2 ct unloadwrite", "wait 2", "run far_get2 ct get 4000 200 4000",
        # A villager's offers set by a plugin, as the entity saves them, changed by a command.
        "run villager ct villager 2 200 -3", "wait 1",
        "run voffers data get entity @e[type=villager,limit=1] Offers.Recipes[0].sell.count",
        "con data modify entity @e[type=villager,limit=1] Offers.Recipes[0].uses set value 2",
        "run vrecipes ct vrecipes",
        # Height maps of the platform and of generated terrain; particles and a sound; known players.
        "run top_platform ct top 0 0", "run top_terrain ct top 40 40",
        "run effects ct effects", "run offline ct offline",
    ], "expect": {"console:viewers": [
        r"open \[pt00000\]/1/1, open \[pt00000, pt00001\]/2/2, both \[pt00000, pt00001\]/2/2, "
        r"close \[pt00000, pt00001\]/2/2, one \[pt00001\]/1/1, close \[pt00001\]/1/1, closed \[\]/0/0"
    ]}},
    # Dialogs: the internals plugin shows one built from Paper's Impl classes (NpcPlugin) and lets
    # SimplePets' dialog library (UniDialog) answer its custom click; the library reads the inputs
    # from the compound of PaperDialogResponseView's payload field by reflection.
    {"name": "Dialog responses", "plugins": ["SimplePets", "local:internals"], "steps": [
        "run dialog it dialog", "wait 1",
        "a !customclick scenario:dialog name=Steve sort=true amount=2.5f", "wait 1", "chat answered",
    ]},
    # The CommandAPI's block state and loot table arguments go through CraftBlockStates.getBlockState,
    # CraftBlockEntityState.loadData and CraftLootTable.minecraftToBukkit. CommandAPI 12.1.0 knows
    # Minecraft up to 26.3: both servers run it with its fallback to its newest internals. On Paper it
    # takes Paper's argument types (ArgumentTypes.namespacedKey for the loot table, read with '/').
    {"name": "CommandAPI arguments", "plugins": ["CommandAPI", "local:internals"],
     "files": {"plugins/CommandAPI/config.yml": "fallback-to-latest-nms: true\n"},
     "steps": [
        'run chest itcapi chest[facing=east]{CustomName:"Box"} minecraft:chests/simple_dungeon',
        "run stone itcapi stone minecraft:blocks/stone",
    ]},
    # BlockLocker protects a container with a sign it places and marks (the sign's persistent data)
    # in the PlayerInteractEvent, reading the sign back in the same handler. The persistent data is
    # read key by key: /data get prints a compound's keys in insertion order, Paper in hash order.
    {"name": "BlockLocker", "plugins": ["BlockLocker"], "steps": [
        "con setblock 2 200 -2 chest[facing=south]", "con give pt00000 oak_sign 1", "wait 1",
        "a !use 2 200 -2 3", "wait 2", "chat lock",
        "probe sign blocks world 2 200 -1 2 200 -1", "run sign_data data get block 2 200 -1 front_text",
        "run sign_header data get block 2 200 -1 PublicBukkitValues.\"blocklocker:header\"",
        "run sign_owner data get block 2 200 -1 PublicBukkitValues.\"blocklocker:profile_1\".\"blocklocker:n\"",
        "run sign_owner_id data get block 2 200 -1 PublicBukkitValues.\"blocklocker:profile_1\".\"blocklocker:u\"",
        "b !use 2 200 -2 3", "wait 2", "probe b_open player pt00001", "chat denied",
    ]},
    # Craftorithm puts the recipes of its recipe files into Mojang's recipe manager (its Paper
    # internals); the layer's adapter (compat/craftorithm) adds them through the Bukkit API. A
    # shapeless recipe of Craftorithm's item ids crafts in a crafting table.
    {"name": "Craftorithm", "plugins": ["Craftorithm"],
     "files": {"plugins/Craftorithm/recipes/scen_shapeless.yml":
                   "type: vanilla_shapeless\nresult: minecraft:diamond\n"
                   "ingredients:\n  - minecraft:dirt\n  - minecraft:cobblestone\n"},
     "expect": {"grid": [r'"openItems": \{"0": "DIAMOND x1"']},
     "steps": [
        "wait 5",
        "con item replace entity pt00000 hotbar.1 with dirt", "con item replace entity pt00000 hotbar.2 with cobblestone",
        "con setblock 2 200 -2 crafting_table", "wait 1", "a !use 2 200 -2 1", "wait 2",
        "a !click 38", "a !click 1", "a !click 39", "a !click 2", "wait 2", "probe grid player pt00000",
        "a !close",
    ]},
    # eco, libreforge and EcoItems: EcoItems loads libreforge from its own jar while it loads
    # (PluginManager.loadPlugin) and gives an item eco builds through Minecraft's internals (NMS
    # mode). eco 2026.50 picks its internals by version and has none for 26.4: Paper leaves it
    # disabled, the layer tells it 26.3 (PretendVersions).
    {"name": "EcoItems", "plugins": ["eco", "EcoItems"],
     "reference_gap": "eco 2026.50 has no internals adapter for Minecraft 26.4 (Paper leaves it disabled)",
     "steps": [
        "con ecoitems give pt00000 enchanted_diamond", "wait 2", "probe held player pt00000",
        "run item data get entity pt00000 Inventory[0]",
        # eco's crafting recipes (a material recipe plus an ExactChoice one for the recipe book):
        # 5 stacks of 32 diamonds in a crafting table give an Enchanted Diamond and are used up;
        # eco reads the grid in PrepareItemCraftEvent and takes 32 of each stack itself.
        *[f"con item replace entity pt00000 hotbar.{i} with diamond 32" for i in range(1, 6)],
        "con setblock 2 200 -2 crafting_table", "wait 1", "a !use 2 200 -2 1", "wait 2",
        "a !click 38", "a !click 2", "a !click 39", "a !click 4", "a !click 40", "a !click 5",
        "a !click 41", "a !click 6", "a !click 42", "a !click 8", "wait 2", "probe grid player pt00000",
        "a !click 0", "wait 1", "a !click 43", "wait 1", "probe crafted player pt00000",
        "run crafted_item data get entity pt00000 Inventory[{Slot:6b}]",
        # A shift click with 40 in each stack crafts one: what is left (8 each) is too little, so
        # eco takes the result away before the next round of the quick move.
        *[f"con item replace entity pt00000 hotbar.{i} with diamond 40" for i in range(1, 6)], "wait 1",
        "a !click 38", "a !click 2", "a !click 39", "a !click 4", "a !click 40", "a !click 5",
        "a !click 41", "a !click 6", "a !click 42", "a !click 8", "wait 2",
        "a !shift 0", "wait 3", "probe shift_crafted player pt00000", "a !close",
    ], "expect": {
        "held": [r"DIAMOND x1"],
        "console:item": [r"Enchanted Diamond", r"ecoitems:item", r"enchantment_glint_override"],
        "grid": [r'"openItems": \{"0": "DIAMOND x1", "2": "DIAMOND x32"'],
        "crafted": [r'"inventory": \{"0": "DIAMOND x1", "6": "DIAMOND x1"\}', r'"openItems": \{\}'],
        "console:crafted_item": [r"Enchanted Diamond", r"ecoitems:item", r"Slot: 6b"],
        "shift_crafted": [r'"inventory": \{"0": "DIAMOND x1", "6": "DIAMOND x2"\}',
                          r'"openItems": \{"2": "DIAMOND x8", "4": "DIAMOND x8", "5": "DIAMOND x8", '
                          r'"6": "DIAMOND x8", "8": "DIAMOND x8"\}'],
    }},
    # ChestSort sorts a chest's items when a player opens it (reads and writes the container).
    {"name": "ChestSort", "plugins": ["ChestSort", "local:containers"], "steps": [
        "con setblock -2 200 2 chest[facing=north]",
        "con item replace block -2 200 2 container.0 with dirt 5",
        "con item replace block -2 200 2 container.3 with diamond 2",
        "con item replace block -2 200 2 container.7 with dirt 7",
        "con item replace block -2 200 2 container.12 with apple 3",
        "a /sort on", "wait 1", "chat toggle", "a !use -2 200 2 2", "wait 2", "a !close", "wait 1",
        "run sorted ct get -2 200 2",
    ]},
    # The per-player views plugins show through the Bukkit API (a boss bar, a plugin scoreboard
    # with teams, an own world border, one-shot effects) as bot b's client keeps them: after
    # changes, a respawn, a world change and back, hidden again, and after b quits. "view _prelude"
    # forgets what the join brought; the dropped lines are Vanilla's own (bat sounds, block
    # breaking, health and permission updates of the join, respawn and world change).
    # Server calls of Paper's API the server answers itself where it can (structure templates,
    # chat types, the server list ping, tab completion of other commands, harvest and tick events).
    # Paper's internals as plugins built against Paper's server link them (local:internals): the
    # event factory for blocks a plugin places (Axiom), mobs it aims (LagFixer) and entities it moves
    # (TARDIS), each with a listener that cancels the second call, and CraftContainer's menu types
    # of inventories (menu title updates: CrazyCrates, CrazyEnchantments, CrazyVouchers).
    # MagicSpells' volatile code (Minecraft's internals) reads the task lists of Paper's global
    # region scheduler and entity schedulers in its constructor; without them it runs disabled and
    # its task info shows -1 for both.
    {"name": "MagicSpells", "plugins": ["MagicSpells"], "mask": NUMBERS,
     "reference_gap": "MagicSpells 4.0-Beta-19's shaded cloud command framework looks up Mojang's "
                      "ArgumentTypeInfos, which Paper 26.4 does not have, and Paper disables the plugin",
     "expect": {"console:taskinfo": [r'Entity Scheduler - #"', r'Global Region Scheduler - #"']},
     "steps": ["wait 5", "run taskinfo ms taskinfo"]},
    # NpcPlugin disables itself unless Paper's PaperConfigurations exists (its Spigot check) and
    # listens to PaperPlayerCustomClickEvent, the class of the custom click events the server fires.
    {"name": "NpcPlugin", "plugins": ["NpcPlugin"], "steps": ["wait 3"]},
    {"name": "Internals calls", "plugins": ["local:internals"], "steps": [
        "run place it place", "run place_nonop it place pt00001", "run multiplace it multiplace",
        "run mobs it mobs", "run menus it menus", "run damage it damage", "run mapcursors it mapcursors",
        "run executor it executor", "run book it book", "run mend it mend",
        "run particles it particles", "run converters it converters", "run names it names",
        # The client takes the diamonds out of a plugin's menu and closes it: they end in its inventory.
        "run container it container", "wait 1", "probe container_open player pt00000",
        "a !click 0", "wait 2", "a !close", "wait 2",
        "run container_after it container_after", "probe container_closed player pt00000",
        "run merchant it merchant", "run placing it placing", "run refresh it refresh",
        # A plugin's beacon menu opened through Bukkit (InventoryFramework): the client takes the payment
        # and closes it; it ends in its inventory. The other workstation inventories and views.
        "run workstation it workstation", "wait 1", "probe workstation_open player pt00000",
        "a !click 0", "wait 2", "a !close", "wait 2",
        "run workstation_after it workstation_after", "run stations it stations",
        "run helpers it helpers", "run tracking it tracking", "run extras it extras", "run schedulers it schedulers",
        "run lower it lower",
        # Plugins' own Bukkit objects of their Mojang entities (SimplePets, MyPet, BetterHud).
        "run pets it pets",
        # An NPC's connection with a latency of its own (NpcPlugin): Paper's KeepAlive and cookie.
        "run keepalive it keepalive",
    ],
     "deviations": {
         "console:tracking": {"why": "Spigot's TrackingRange answers the ranges of spigot.yml; Soulshale tracks"
                                     " every entity at its type's Vanilla range, the range the caller passes in",
                              "expect": [r"tracking: zombie 128 -> 128"]},
     }},
    {"name": "Server calls", "plugins": ["local:serverapi"], "steps": [
        "run projectile sa projectile", "run creatures sa creatures",
        "con sa build", "wait 1", "run capture sa capture", "run place sa place", "wait 1",
        "probe source blocks world 0 205 -3 2 207 -1", "probe rotated blocks world 8 205 -3 10 207 -1",
        "probe mirrored blocks world 0 205 8 2 207 10",
        "run vanilla sa vanilla", "wait 1", "probe igloo blocks world 20 205 10 26 209 17",
        "run forget sa forget",
        "con sa chat", "wait 1", "chat chat",
        "view _prelude", "a !tab /time s", "a !tab /weather c", "a !tab /gamemode cr", "wait 2", "view tab",
        "con sa berries", "wait 1", "a !use 1 200 2", "wait 1", "probe bush blocks world 1 200 2 1 200 2",
        "run seen sa seen",
        "motd motd",
        # getStatistic from a thread of the plugin's own (Paper answers there too).
        "probe stat_start async_stat pt00000", "wait 2", "probe stat async_stat_result pt00000",
        # A plugin recipe of an exact stack (ExactChoice): matched by item and components, not count.
        "probe exact_add exact add", "wait 1", "probe exact exact test", "probe book exact book pt00000",
        "con sa preparequit", "wait 1", "con kick pt00001", "wait 2", "run quit sa quit",
    ],
     "expect": {"console:projectile": [r"temporary projectile true"],
                "console:creatures": [r"prepared creatures true"],
                "console:quit": [r"quit: world CREATIVE 11 0\.3 7\.0 13, online after: false"]}},
    {"name": "Client views", "plugins": ["local:clientviews"],
     "drop": [r"view: got level_event (1025|2001) ", r"view: got health 20\.0 food=20 ",
              r"view: got (entity_event (self|other) (3|15|19|22|23|24|28)|experience 0\.00 level=0 total=0)$",
              r"view: got effect( removed)? self 22"],
     "deviations": {
         **{label: {"why": "Paper shows the world's border again after a respawn or a world change while"
                           " getWorldBorder still answers the player's own border; Soulshale keeps showing it",
                    "expect": [r'"pt00001": \[[^]]*view: border center=-20\.0,5\.0 size=80\.0 warning=3 blocks 400',
                               r"view: bar 'Scenario Bar 2' p=0\.25", r"view: objective side 'Side 2'",
                               r"view: team red display='red' prefix='\[R\] ' suffix=' !'", r"^(?!.*violation)"]}
            for label in ("view:respawn", "view:nether", "view:back")},
         "console:players_quit": {"why": "Paper's BossBar.getPlayers still lists a player that quit; Soulshale"
                                          " drops it with the quit",
                                   "expect": [r"bar players: \[\], b online: false"]},
         "view:swing": {"why": "Paper 26.4 sends no animate packet for swingMainHand of a player;"
                               " Soulshale sends Vanilla's swing to the trackers and the player itself",
                        "expect": [r'"pt00000": \[[^]]*view: got animate self action=0',
                                   r'"pt00001": \[[^]]*view: got animate other action=0', r"^(?!.*violation)"]},
     },
     "steps": [
        "view _prelude",
        "con cv bar", "con cv board", "con cv border", "wait 1", "view setup",
        "con cv bar2", "con cv board2", "con cv border2", "wait 1", "view changed",
        "run tracked cv tracked", "con cv shots", "wait 2", "view shots",
        "con cv swing", "wait 1", "view swing",
        "con kill pt00001", "wait 4", "view respawn",
        "con execute in minecraft:the_nether run tp pt00001 0.5 120 0.5", "wait 4", "view nether",
        "con execute in minecraft:overworld run tp pt00001 3.5 200 0.5", "wait 4", "view back",
        "run players cv players",
        "con cv bordernull", "con cv boardmain", "con cv barhide", "wait 1", "view hidden",
        "con cv bar", "con cv board", "con cv border", "wait 1", "con kick pt00001", "wait 3", "view quit",
        "run players_quit cv players",
    ]},
    # Plugins of their own kind that show per-player views on 26.x: a sidebar, tab list teams and
    # boss bar announcements, as the bots' clients keep them.
    {"name": "DonutScoreboard", "plugins": ["DonutScoreboard"], "mask": NUMBERS,
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 6", "view board", "con kill pt00001", "wait 4", "view respawn"]},
    {"name": "LuckTAB", "plugins": ["LuckTAB"], "mask": NUMBERS + [r"Discord: dc\.gg/paperstream|Vote for rewards: /vote"],
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 6", "view tab", "chat tab"]},
    {"name": "AnnounceBossBarZ", "plugins": ["AnnounceBossBarZ"], "mask": NUMBERS, "files": {
        "plugins/AnnounceBossBarZ/config.yml":
            "announcements:\n  interval: 2\n  display-time: 600\n  random-order: false\n  progress: 0.5\n"
            "  colors:\n    - \"GREEN\"\n  styles:\n    - \"SEGMENTED_10\"\n  messages:\n    - \"&aScenario announcement\"\n"},
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 8", "view bars"]},
    # The fixed set (SUITE) beyond the scenarios above: plot worlds, skins, packets, NPCs and
    # block logs.
    {"name": "PlotSquared", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"], "mask": NUMBERS,
     "reference_gap": "Paper 26.4 ignores the ChunkGenerator of a world a plugin creates (WorldCreator.generator):"
                      " the plot world is Vanilla terrain without plots, the bots drown",
     # No road block (quartz) of PlotSquared's generator around the first plot.
     "gap_when": ["ground", r"^\{(?!.*quartz_block)"],
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"],
     # The chunks around the spawn are generated while Multiverse's createWorld runs: PlotSquared's
     # generator looks its world up by name there and must find it.
     "expect": {"spawn": [r"quartz_block"]}, "steps": [
        "con mv create plots normal -s 7 -g PlotSquared", "wait 40", "probe worlds worlds",
        "probe spawn blocks plots -3 60 -3 3 66 3",
        "con mv tp pt00000 plots", "con mv tp pt00001 plots", "wait 5", "chat _tp",
        "a /plot auto", "wait 8", "probe auto player pt00000", "chat auto",
        # The generated plot world around the first plot: plot top, wall and road.
        "probe ground blocks plots -27 60 -49 -18 66 -40",
        "a /plot info", "wait 2", "chat info",
        "b /plot auto", "wait 8", "probe auto_b player pt00001", "chat auto_b",
        "a /plot home", "wait 5", "probe home player pt00000", "chat home",
        "a /plot list mine", "wait 2", "chat list",
        "run plots plot list all",
    ]},
    # TPort opens its menus as Mojang menus of Bukkit inventories with JSON titles (CraftContainer).
    {"name": "TPort", "plugins": ["TPort"], "steps": [
        "wait 2", "a /tport", "wait 2", "probe open player pt00000",
        "a !click 0", "wait 2", "probe clicked player pt00000", "chat clicked",
        "a !close", "wait 1", "probe closed player pt00000",
    ]},
    {"name": "SkinsRestorer", "plugins": ["SkinsRestorer"], "steps": [
        "wait 3", "a /skin set Notch", "wait 10", "probe set skin pt00000", "chat set",
        "a /skin clear", "wait 8", "probe cleared skin pt00000", "chat clear",
        "b /skin set jeb_", "wait 10", "probe set_b skin pt00001", "chat set_b",
    ]},
    {"name": "ProtocolLib", "plugins": ["ProtocolLib", "local:packets", "local:internals"], "steps": [
        "b hello there", "wait 1", "b my secret word", "wait 2", "chat incoming",
        "con tellraw @a \"visible line\"", "con tellraw @a \"hidden line\"", "wait 2", "chat outgoing",
        "a /plsend", "wait 2", "chat title",
        # Every packet type ProtocolLib knows resolves to a packet of this release as on Paper.
        "a /pltypes", "wait 2", "chat types",
        "run version protocol version",
        # ProtocolLib's particles convert through CraftParticle.
        "run plparticles it plparticles",
    ], "mask": [r"(?<=ProtocolLib )\d\S*"]},
    {"name": "Citizens", "plugins": ["Citizens"],
     "reference_gap": "Citizens 2.0.44 b4278 disables itself on Minecraft 26.4 (not compatible)",
     "steps": [
        "wait 3", "a /npc create ScenBob", "wait 3", "probe created entities world 0.5 200 0.5 4", "chat create",
        "a /npc type zombie", "wait 3", "probe zombie entities world 0.5 200 0.5 4", "chat type",
        "con tp pt00000 4.5 200 2.5", "wait 1", "a /npc tphere", "wait 2", "probe moved entities world 4.5 200 2.5 2",
        "a /npc list", "wait 1", "chat list",
        "a /npc remove", "wait 2", "probe removed entities world 4.5 200 2.5 4", "chat remove",
    ]},
    # Multiverse before 5.8: its spawn category lookup returns the category itself, not an Option
    # (the adapter has both). With animal spawning off in the world, it cancels the
    # PreCreatureSpawnEvent of a pig spawner (pigs spawn on grass): no pig comes.
    {"name": "Multiverse-Core 5.7", "plugins": ["Multiverse-Core 5.7"], "steps": [
        "con mv entity-spawn-config modify world animal set spawn false", "wait 1",
        "con fill 4 199 -4 8 199 4 grass_block", "con tp pt00001 -3.5 200 3.5",
        "con setblock 6 200 -3 spawner{SpawnData:{entity:{id:\"minecraft:pig\"}},Delay:0s}", "wait 6",
        "probe pigs entities world 6.5 200 -2.5 6", "run list mv list",
    ]},
    # Its onDisable reads the chunks of the crates it dropped (Chunk.isLoaded) at shutdown, with
    # the worlds as on Paper's main thread. /envoy start picks its crate spots with synchronous
    # loads of new chunks from the server thread (seconds on both servers; until it is done).
    {"name": "CrazyEnvoys", "plugins": ["CrazyEnvoys"], "mask": NUMBERS, "steps": [
        "a /envoy start", "until a You have just started the envoy 120", "wait 1", "chat start",
    ]},
    # CommandAPI (shaded by Backuper) on Paper's command internals: it registers its Brigadier tree
    # in the COMMANDS lifecycle event with Mojang's argument types and command source, and tells
    # Bukkit's commands in the dispatcher by their BukkitBrigCommand. Permissions per literal,
    # tab completion and a data pack reload (it registers again) as on Paper.
    {"name": "CommandAPI", "plugins": ["Backuper"], "mask": NUMBERS, "steps": [
        "wait 2", "a /backuper task status", "b /backuper task status", "wait 1", "chat status",
        "a /backuper list local", "b /backuper list local", "wait 1", "chat list",
        "view _prelude", "a !tab /backuper ", "b !tab /backuper ", "a !tab /backuper list ",
        "a !tab /backuper:backuper ta", "wait 2", "view tab",
        "a /backuper reload", "wait 1", "chat reload",
        "con minecraft:reload", "wait 5", "a /backuper task status", "wait 1", "chat after_reload",
        "probe perm_b perm pt00001 backuper.status",
    ]},
    # PlugManX unloads and loads plugins at runtime through Paper's plugin manager internals: the
    # instance manager's plugin list and name lookup, the launch entrypoint's provider storages
    # and, for a paper-plugin.yml plugin, a file provider source registering into them. A
    # paper-plugin.yml plugin (CommandPanels) and a plugin.yml one (Vault) go away and come back
    # with their commands.
    {"name": "PlugManX", "plugins": ["PlugManX", "CommandPanels", "Vault"], "mask": NUMBERS,
     "files": {"plugins/CommandPanels/panels/scen.yml": PANEL}, "steps": [
        "a /pa open scen", "wait 2", "a !close", "wait 1", "chat before",
        "run unload_paper plugman unload CommandPanels", "probe paper_unloaded plugins CommandPanels Vault",
        "a /pa open scen", "wait 2", "chat paper_unloaded",
        "run load_paper plugman load CommandPanels", "probe paper_loaded plugins CommandPanels Vault",
        "a /pa open scen", "wait 2", "a !close", "wait 1", "chat paper_loaded",
        "run unload_bukkit plugman unload Vault", "probe bukkit_unloaded plugins CommandPanels Vault",
        "a /vault-info", "wait 1", "chat bukkit_unloaded",
        "run load_bukkit plugman load Vault", "probe bukkit_loaded plugins CommandPanels Vault",
        "a /vault-info", "wait 1", "chat bukkit_loaded",
    ]},
    # Floodgate injects into the server's connections (Bedrock logins); Java players still join
    # through it, and its API answers.
    {"name": "floodgate", "plugins": ["floodgate"],
     "reference_gap": "floodgate 2.2.5 calls the login's startClientVerification, which Paper 26.4 removed",
     "steps": [
        "wait 2", "probe api floodgate pt00000", "probe api_b floodgate pt00001",
        "b hello from java", "wait 1", "chat chat",
    ]},
    # Mining a vein after an aborted dig must award drops, experience and statistics just once.
    {"name": "VeinMiner", "plugins": ["VeinMiner"], "steps": [
        "con gamemode survival pt00001", "con give pt00001 diamond_pickaxe", "wait 2",
        "probe listen coal_xp", "con setblock 4 200 2 coal_ore", "con setblock 4 201 2 coal_ore", "wait 1",
        "b !sneak", "b !dig 4 200 2", "wait 0.3", "b !abort 4 200 2", "wait 1",
        "probe intact blocks world 4 200 2 4 201 2", "probe aborted coal pt00001",
        "b !dig 4 200 2", "wait 1.5", "b !finish 4 200 2", "wait 3",
        "probe vein blocks world 4 200 2 4 201 2", "probe mined coal pt00001",
        "b !unsneak", "con setblock 5 200 1 dirt", "b !dig 5 200 1", "wait 1.5", "b !finish 5 200 1", "wait 2",
        "probe dug blocks world 4 200 1 5 201 2",
    ], "expect": {"intact": [r'"minecraft:coal_ore": 2'], "aborted": [r"^\[0, 0, 0\]$"],
                  "vein": [r'"minecraft:air": 2'], "mined": [r"^\[2, 4, 2\]$"]}},
    {"name": "CoreProtect", "plugins": ["CoreProtect"], "mask": NUMBERS,
     "reference_gap": "CoreProtect 25.0 disables itself on Minecraft 26.4 (not supported)",
     "expect": {"death": [r"^\[31\.0, 35\.0, 1\]$"], "loot": ["minecraft:porkchop"],
                "chat:kills": [r"(?i)killed .*pig\b"]},
     "steps": [
        "probe listen death_attributes",
        'con summon pig 6 200 -2 {NoAI:1b,attributes:[{id:"minecraft:max_health",base:31,'
        'modifiers:[{id:"test:bonus",amount:4,operation:"add_value"}]}]}',
        "con damage @e[type=pig,limit=1,sort=nearest,x=6,y=200,z=-2] 50 minecraft:player_attack by pt00000",
        "probe death death_attributes_result", "probe loot item_types world 6 200 -2 3",
        "wait 5", "con setblock 2 200 2 stone", "con setblock 3 200 2 oak_planks", "wait 1",
        "b !dig 2 200 2", "wait 1", "b !dig 3 200 2", "wait 8",
        "probe dug blocks world 2 200 2 3 200 2",
        "a /co lookup u:pt00001 t:1h", "wait 4", "chat lookup",
        "a /co rollback u:pt00001 t:1h r:20", "wait 8", "probe rolled_back blocks world 2 200 2 3 200 2", "chat rollback",
        "a /co inspect", "wait 1", "chat inspect",
        "a /co lookup u:pt00000 a:kill t:1h", "wait 4", "chat kills",
    ]},
    # GrimAC (PacketEvents shaded) checks a survival player's movement on the tapped network: an
    # impossible step is set back. Its player arguments are Minecraft's entity selector (cloud).
    {"name": "GrimAC", "plugins": ["GrimAC"], "mask": NUMBERS, "steps": [
        "con gamemode survival pt00001", "wait 3", "chat survival",
        "b !move 3.5 200 12.5", "wait 3", "probe set_back xz pt00001",
        "a /grim profile pt00001", "wait 2", "chat profile",
        "con item replace entity pt00001 hotbar.7 with apple 3", "probe read async_item pt00001 7",
        "await 5 async_item_result ~ APPLE", "probe stack async_item_result",
        "con item replace entity pt00001 hotbar.7 with emerald 5", "probe reread async_item pt00001 7",
        "await 5 async_item_result ~ EMERALD", "probe changed async_item_result",
    ],
     "expect": {"stack": [r'^"APPLE x3"$'], "changed": [r'^"EMERALD x5"$']},
     "deviations": {"chat:profile": {
         "why": "Paper 26.4 has no ArgumentTypeInfos, so cloud's entity selector (shaded in GrimAC) fails there with"
                " an internal error; the layer's stand-in parses it with Paper's selector",
         "expect": [r"Profile for pt#", r"Client Brand: vanilla"]}}},
    # InteractiveChat shows the item in hand for [item] through its internals of 26.3 (it is
    # told 26.3, see PretendVersions) and ProtocolLib.
    {"name": "InteractiveChat", "plugins": ["InteractiveChat", "ProtocolLib"], "steps": [
        "con give pt00001 diamond_sword", "wait 2", "b look at my [item]", "wait 3", "chat item",
    ],
     "deviations": {"chat:item": {
         "why": "InteractiveChat 2026.1.3 has no internals for Paper 26.4 and leaves its [item] marker in the line"
                " there; told 26.3 by the layer, it shows the item",
         "expect": [r"look at my \[item\.minecraft\.diamond_sword\]"]}}},
]

# The fixed set: popular plugins with their main commands, run every night (CI) with the jars
# pinned in scripts/plugins.lock.json (scripts/scenario-test.sh --suite).
SUITE = [
    "Player interaction actions",
    "Block break statistics", "Interaction drops", "Inventory session",
    "Baseline (no plugins)", "Player.loadData", "WorldEdit", "PlotSquared", "Multiverse-Core", "LuckPerms",
    "EssentialsX", "EssentialsX Chat", "SkinsRestorer", "ProtocolLib", "Citizens", "CoreProtect", "WorldGuard",
    "DecentHolograms", "CommandPanels", "PlaceholderAPI", "floodgate", "StructuresLocateEvent",
    "World creation reentrancy", "Client views", "Server calls", "Internals calls", "BlockLocker", "EcoItems", "LagFixer",
    "Craftorithm",
    "Arrow pickup", "ExcellentCrates", "Multiverse-Core 5.7", "VillagersRemember",
    "CrazyEnvoys", "Vehicle create", "Damage display glow", "Removal data",
    "GrimAC", "InteractiveChat", "TPort",
    "CommandAPI", "PlugManX", "Dialog responses", "CommandAPI arguments", "VeinMiner",
]
