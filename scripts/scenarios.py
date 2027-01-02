# SPDX-License-Identifier: Apache-2.0
"""The scenarios of scripts/scenario_test.py: per plugin its core features as players and admins
use them. Step syntax: see scenario_test.py. Bot a (pt00000) is op, bot b (pt00001) is not; both
are in creative mode on a smooth stone platform at y 199 from (-4, -4) to (8, 4), a at
(0.5, 200, 0.5), b at (3.5, 200, 0.5). Plugin names as on Hangar or Modrinth (catalogue titles).
"mask": regular expressions replaced by "#" in recorded texts (random or timing values).
"drop": regular expressions of chat and console lines left out (lines only timing produces).
"apart": regular expressions of chat lines compared after all others (only their place is timing).
"reference_gap": why a plugin of the scenario cannot run on the Paper reference (the plugin's own
incompatibility with that Minecraft version, or a Paper bug, see gap_when). Only while Paper really leaves a plugin disabled or
unloaded: then the Soulshale side runs alone (it must start, its bots join, every plugin enables,
no probe answers an error, no errors only it logs), status no-reference. Otherwise the scenario
compares as usual.
"no_reference": why Paper does not even start with the scenario's plugins (a plugin's exception
stops it): only the Soulshale side runs, checked as with a reference_gap.
"native": Soulshale plugin packages (.soul, by their scripts/plugins.lock.json entry) only the
Soulshale side gets. "layer_provides": plugins the layer provides itself in that setup (its
voicechat API next to Soulshale Voice): a dependency on them takes no jar.
"gap_when": [<label>, <regex>]: the reference_gap holds while Paper's recorded result of <label>
(as JSON) matches <regex>, instead of while Paper leaves a plugin disabled (Paper runs the plugin
but does something wrong).
"unsupported": {"why", "log"}: the plugin refuses this Minecraft version on every server (its own
version check). While both servers leave it disabled and both logs match "log", nothing can be
compared: status unsupported.
"properties": more lines of server.properties.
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

import math
import struct

import axiom_scenarios

NUMBERS = [r"\d+(\.\d+)?"]


def wav_tone(seconds=4, rate=48000, hz=440):
    """A mono 16-bit PCM WAV of a sine tone: a music file a disc plugin can play."""
    samples = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * hz * i / rate)))
                       for i in range(seconds * rate))
    fmt = struct.pack("<HHIIHH", 1, 1, rate, rate * 2, 2, 16)
    body = b"WAVE" + b"fmt " + struct.pack("<I", len(fmt)) + fmt + b"data" + struct.pack("<I", len(samples)) + samples
    return b"RIFF" + struct.pack("<I", len(body)) + body


PERMISSIONS = """\
scen.file:
  default: true
  children:
    scen.child: true
scen.op:
  description: Without a default an entry is for operators
minecraft.command.me:
  default: op
bukkit.command.version:
  default: op
bukkit.command.plugins:
  default: false
"""

# Emotecraft's plugin messages as its client sends them (protocol of 3.6.0): its built-in waving
# emote streamed, then stopped while it plays (it plays 2.5 s).
EMOTE_WAVING = (
    "0000000801019907000001e9000000006c42480000414000004234000033b912f80aa045e6a2d49b5677e6f35c050462"
    "6f64790404850100000000c1013e0efa3541200000e1023e4498094210000081013e4498093a83126f086c6566745f61"
    "726d04038101bdb2b8c2412000008101be97e9d842180000a103be97e9d83a83126f086c6566745f6c65671c04850100"
    "000000c101be0efa3541200000e102be449809421000008101be4498093a83126f04850100000000c101000000004120"
    "0000e10200000000421000008101000000003a83126f04850100000000c1013e80000041200000e1023e9999a0421000"
    "0081013e9999a03a83126f0972696768745f61726d060381013fc90fdb4100000081013fc90fdb4220000081013fc90f"
    "db3a83126f088101404ea5a14120000081013fd43b6740a000008101404ea5a140a0000081013fd43b6740a000008101"
    "404ea5a140a0000081013fd43b6740a000008101404ea5a140a000008101404ea5a13a83126f0972696768745f6c6567"
    "1c04850100000000c101be0efa3541200000e102be449809421000008101be4498093a83126f04850100000000c10100"
    "00000041200000e10200000000421000008101000000003a83126f04850100000000c101be80000041200000e102be99"
    "99a0421000008101be9999a03a83126f0000000000"
)
EMOTE_STOP = "000000080a010a010000001033b912f80aa045e6a2d49b5677e6f35c"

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

# What the settings that all worlds share here are in a new world.
INIT_DEFAULTS = ["con difficulty easy", "con weather clear", "con gamerule advance_time true",
                 "con gamerule advance_weather true", "con gamerule random_tick_speed 3", "con gamerule pvp true",
                 "con time set 0", "wait 1"]

GOLD = 'Inventory:[{id:"gold_ingot",count:3}]'

# Clicks on a Mojang menu a plugin runs: the stack in slot 0, the one on the cursor, the clicks.
_PICKUPS = ("pickup 0 0", "pickup 0 1")
MENU_CLICKS = [(*pair, _PICKUPS) for pair in (
    ("dirt:60", "dirt:10"), ("dirt:64", "dirt:10"), ("dirt:63", "dirt:10"), ("dirt:10", "dirt:5"), ("air:1", "dirt:5"), ("dirt:5", "air:1"),
    ("dirt:5", "stone:3"), ("air:1", "air:1"), ("bundle:0", "air:1"), ("bundle:40", "air:1"), ("air:1", "bundle:0"), ("air:1", "bundle:40"),
    ("dirt:5", "bundle:0"), ("dirt:40", "bundle:40"), ("dirt:5", "bundle:64"), ("bundle:0", "dirt:5"), ("bundle:40", "dirt:40"),
    ("bundle:64", "dirt:5"))] + [
    ("dirt:5", "air:1", ("quick_move 0 0", "quick_move 0 2", "swap 0 3", "swap 0 4", "swap 0 40", "swap 0 20", "clone 0 0", "clone 0 1", "clone 0 2",
                         "throw 0 0", "throw 0 1", "throw 0 2", "pickup_all 0 0", "pickup 0 2")),
    ("air:1", "air:1", ("quick_move 0 0", "swap 0 3", "swap 0 4", "clone 0 2", "throw 0 0", "pickup_all 0 0")),
    ("dirt:5", "dirt:3", ("quick_move 0 0", "swap 0 3", "clone 0 2", "throw 0 0", "pickup_all 0 0", "pickup -999 0", "pickup -999 1")),
    ("air:1", "apple:3", ("pickup_all 0 0",))]



def _group_advancements(label, main):
    """Whether pt00000 has exactly the advancements of the PerWorlds scenario's group main (else hell)."""
    main, hell = (str(has).lower() for has in (main, not main and label != "hell_new"))
    return (f"run adv_{label} execute if entity @a[advancements={{minecraft:husbandry/balanced_diet={{apple={main}}},"
            f"minecraft:nether/all_effects={main},minecraft:story/mine_stone={main},"
            f"minecraft:recipes/decorations/chest={main},minecraft:story/smelt_iron={hell}}}]")


SCENARIOS = [
    # A resource pack server on the game port (Vystorm-Core): at its start it downloads its pack over
    # the Minecraft port, where a Netty handler it added through Paper's channel listeners answers.
    {"name": "Resource pack on the game port", "plugins": ["Vystorm-Core"], "steps": [
        "wait 3", r"log selftest \[ResourcePacks\] Self-test",
    ], "mask": [r"127\.0\.0\.1:\d+"], "expect": {"log:selftest": [r"\.zip -> 200;"]}},
    {"name": "Player interaction actions", "plugins": ["EssentialsX"], "steps": [
        "fill -2 199 5 2 199 11 smooth_stone", "con setblock 1 200 0 stone",
        "probe listen interaction pt00000", "a !use 1 200 0 1", "await 5 interaction_result ~ used/",
        "a !move 0.75 200 3.5", "await 5 interaction_result ~ moved/", "probe actions interaction_result",
        "probe load_tags slabs_on_load",
    ], "expect": {"load_tags": ["true"], "actions": [
        r'use/false/20\.0/true', r'heal/true/20\.0', "actions/true/true/true/true", "lookup/true",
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
        "stale": {"why": "The layer rejects writes to the previous session's inventory. Paper changes the detached"
                         " inventory, which no player has. Reads answer on both.",
                  "expect": [r'^\[true, true, true, true, true, true, \[false, false, false\]\]$']},
    }},
    # The server's own permissions file: its entries come before what plugins and the server declare.
    {"name": "Permissions file", "plugins": [], "files": {"permissions.yml": PERMISSIONS}, "steps": [
        "probe perm_file perm pt00001 scen.file", "probe perm_child perm pt00001 scen.child",
        "probe perm_op_b perm pt00001 scen.op", "probe perm_op_a perm pt00000 scen.op",
        "probe perm_me perm pt00001 minecraft.command.me", "probe perm_version perm pt00001 bukkit.command.version",
        "b /me waves", "wait 1", "b /version", "wait 1", "b /plugins", "wait 1", "chat refused",
    ]},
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
    # Paper fires PlayerRespawnEvent for the dead player, still in the world it died in: world
    # plugins (Multiverse) pick the respawn world from it.
    {"name": "Respawn event world", "plugins": [], "steps": [
        "probe listen respawn_world",
        "con execute in minecraft:the_nether run tp pt00001 0.5 120 0.5", "wait 3",
        "con kill pt00001", "wait 4", "probe died respawn_world_result",
    ], "expect": {"died": [r'^"NETHER/NETHER/NORMAL"$']}},
    # Knokko's CustomItems reads a spawned mob's equipment through its spawn event's entity up to
    # 28 ticks later, also once the mob is gone: Paper answers from the entity object it keeps
    # (the probe reads up to 70 ticks after the spawn, the killed mob is gone by then).
    {"name": "Equipment of a removed mob", "plugins": [], "steps": [
        "probe listen gone_equipment",
        'con summon zombie 5 200 -2 {NoAI:1b,equipment:{mainhand:{id:"minecraft:iron_sword"},'
        'head:{id:"minecraft:iron_helmet"}},drop_chances:{mainhand:0f,head:0f}}',
        "con kill @e[type=zombie]", "wait 5", "probe reads gone_equipment_result",
    ], "expect": {"reads": [
        r'"answers": \["IRON_SWORD x1/IRON_HELMET x1"\]', r'"same": true', r'"threw": \[\]',
        r'"validAtEnd": false', r'"written": "DIAMOND_SWORD"',
    ]}},
    # The inventories of mobs from their spawn until they are gone (Prism reads them in the death event), and
    # that what they carry drops once: with the event's drops, not at all when a plugin clears those.
    {"name": "Inventories of mobs", "plugins": [], "steps": [
        "con gamerule mob_griefing false", "probe listen mob_inventories", *[
            f"con summon {mob} {x} 200 -2 {{NoAI:1b,Tags:[carrier],{name}{data}}}"
            for x, mob, data in (
                (1, "pillager", GOLD), (2, "piglin", "IsImmuneToZombification:1b," + GOLD), (3, "allay", GOLD),
                (4, "villager", GOLD), (5, "donkey", 'ChestedHorse:1b,Items:[{Slot:0b,id:"gold_ingot",count:3}]'))
            for name in ("", 'CustomName:"cleared",')],
        "wait 1", "con kill @e[tag=carrier]", "wait 6", "probe carried mob_inventories_result",
    ], "expect": {"carried": [r'"PILLAGER": \["spawn', r'"PIGLIN": \["spawn', r'"ground": \{"CHEST": 1,']}},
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
    # Bundle contents a plugin wrote, changed by slot commands and loot (#1649): refused and
    # overflowing changes (Vanilla's 32-bit weight fractions) leave every entry, fitting ones keep
    # the others; the item totals before and after show nothing lost or doubled.
    {"name": "Bundle contents", "plugins": [], "steps": [
        # The slot command runs after the probe command that dispatches it, so a second probe reads it.
        *(step for case in (
            "refused", "fits", "replace_overflow", "append_overflow", "append", "loot_overflow",
            "invalid_weight") for step in (
                f"probe {case}_start bundle pt00000 {case}", f"probe {case} bundle_result pt00000")),
        "probe invalid_slot bundle pt00000 invalid_slot",
    ], "deviations": {
        "invalid_weight": {"why": "Vanilla edits bundle contents without a valid weight as empty, so the"
                                  " plugin's fourteen stones are lost and only the dirt stays; Soulshale"
                                  " leaves them untouched",
                           "expect": [r'"after": \["STONE:1/61", "STONE:1/59", .*"STONE:1/11"\], '
                                      r'"before": \[.*\], "total": \[14, 14\]']},
    }, "expect": {
        "refused": [r'"after": \["DIRT:1/64", "STONE:63/64"\].*"total": \[64, 64\]'],
        "fits": [r'"after": \["STONE:64/64"\].*"total": \[64, 64\]'],
        **{label: [r'"total": \[(\d+), \1\]'] for label in (
            "replace_overflow", "append_overflow", "loot_overflow")},
        "append": [r'"after": \["STONE:1/61", "STONE:1/59", "STONE:1/53", "STONE:1/47", "STONE:1/43"\]'],
        "invalid_slot": [r'"after": \["STONE:1/61", "STONE:1/59", "STONE:1/53"\], "bundles": 1, '
                         r'"outcome": "refused"'],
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
    # The voice chat handles its plugin messages in the sender's world tick and checks canSee for
    # every online player, also one in another world (its handshake and a state change, then the
    # probe's own message reads the same).
    {"name": "Simple Voice Chat", "plugins": ["Simple Voice Chat"],
     "files": {"plugins/voicechat/voicechat-server.properties": "port=-1\n"}, "steps": [
        "con execute in minecraft:the_nether run tp pt00001 0.5 120 0.5", "wait 3",
        "probe start visibility pt00000", "a !payload voicechat:request_secret 00000014",
        "a !payload voicechat:update_state 00", "a !payload openbukkit:see", "wait 2",
        "probe seen visibility_result",
    ], "expect": {"seen": [r'^\[\["pt00000=true/true", "pt00001=true/true"\], \[\]\]$']}},
    # Two players talk at once (a microphone packet each 20 ms over the voice chat's UDP port, see
    # the probe's VoiceProbe), also while a listener holds the world's tick for a second: the voice
    # chat's packet thread reads the players for every packet (feet, eyes, world, game mode,
    # permissions) and gets its answers at once, as on Paper, so it keeps up without dropping
    # packets ("Your Server might be overloaded").
    {"name": "Simple Voice Chat talking", "plugins": ["Simple Voice Chat"],
     "files": {"plugins/voicechat/voicechat-server.properties": "port=-1\n"}, "steps": [
        "a !payload voicechat:request_secret 00000014", "b !payload voicechat:request_secret 00000014",
        "a !payload voicechat:update_state 00", "b !payload voicechat:update_state 00", "wait 2",
        "probe start voice 10 pt00000 pt00001", "wait 3", "probe hold voice_stalled 1000", "a !sneak",
        "await 30 voice_stalled_result ~ \\[", "a !unsneak", "probe reads voice_stalled_result",
        "await 30 voice_result ~ queue_below_limit", "probe talk voice_result",
    ], "expect": {"reads": [r'^\[true, \[\]\]$'],
                  "talk": [r'^\{"pt00000": \[true, true, true\], "pt00001": \[true, true, true\], '
                           r'"queue_below_limit": true\}$']}},
    # CustomDiscs (MiniMessage texts from its own language file, audio through the voice chat's
    # API): its help and reload texts, a local disc created from a music file, and the disc played
    # in a jukebox (action bar, the sound packets a voice client in range hears).
    {"name": "CustomDiscs SVC", "plugins": ["Simple Voice Chat", "PacketEvents", "CustomDiscs SVC"],
     "files": {"plugins/voicechat/voicechat-server.properties": "port=-1\n",
               "plugins/CustomDiscs/musicdata/scenario.wav": wav_tone()}, "steps": [
        "a /cd help", "b /cd help", "a /cd reload", "wait 2", "chat texts",
        "b !payload voicechat:request_secret 00000014", "b !payload voicechat:update_state 00", "wait 2",
        "con give pt00000 minecraft:music_disc_cat", "wait 2",
        'a /cd create local scenario.wav "Scenario song"', "wait 2", "chat create",
        "con setblock 1 200 2 minecraft:jukebox", "wait 1",
        "probe start voice 8 pt00001", "wait 2", "a !use 1 200 2", "wait 3", "chat play",
        "await 20 voice_heard ~ pt00001", "probe heard voice_heard",
    ], "expect": {"heard": [r'^\{"pt00001": true\}$']}},
    # CustomDiscs without Simple Voice Chat: the layer offers Simple Voice Chat's plugin API on
    # Soulshale Voice (a Soulshale plugin), and a disc played in a jukebox reaches a Simple Voice
    # Chat client (location sounds, the disc category) and a Plasmo Voice client (source audio
    # that decrypts with its key) through the load bot's voice listeners (!voice). The 4 s tone
    # is 200 frames of 20 ms. Paper has no voice chat in this setup: Soulshale only.
    {"name": "CustomDiscs on Soulshale Voice", "plugins": ["PacketEvents", "CustomDiscs SVC"],
     "native": ["Soulshale Voice"], "layer_provides": ["voicechat"],
     "no_reference": "Soulshale only: Soulshale Voice with the layer's voicechat API instead of Simple Voice Chat",
     "files": {"plugins/soulshale-voice/config.toml": "port = -1\n",
               "plugins/CustomDiscs/musicdata/scenario.wav": wav_tone()}, "steps": [
        "a !voice svc", "b !voice plasmo", "until a voice: svc connected", "until b voice: plasmo connected",
        "chat connected",
        "con give pt00000 minecraft:music_disc_cat", "wait 2",
        'a /cd create local scenario.wav "Scenario song"', "wait 2", "chat create",
        "con setblock 1 200 2 minecraft:jukebox", "wait 1", "a !use 1 200 2", "wait 7",
        "a !voice report", "b !voice report", "wait 2", "chat heard",
    ], "expect": {
        "chat:connected": [r"voice: svc connected", r"voice: plasmo connected"],
        "chat:heard": [r"voice: svc connected true, location sound frames [1-9]\d{2,}, categories \[[^\]]*music_discs",
                       r"voice: plasmo connected true, source audio frames ([1-9]\d{2,}), decrypted \1\b"]}},
    # A moderation add-on written for Simple Voice Chat's plugin API mutes pt00001 (not when it
    # whispers): the server's voice chat drops the frames it cancels.
    {"name": "Voice mute on Soulshale Voice", "plugins": ["local:voicemute"],
     "native": ["Soulshale Voice"], "layer_provides": ["voicechat"],
     "no_reference": "Soulshale only: Soulshale Voice with the layer's voicechat API instead of Simple Voice Chat",
     "files": {"plugins/soulshale-voice/config.toml": "port = -1\n"}, "steps": [
        "a /voicemute", "wait 1", "chat mute",
    ], "expect": {"chat:mute": [r"dropped: a false, b true, b whispering false; connected \[pt00000\]"]}},
    # Axiom's No Clip: its PlayerFailMoveEvent listener lets a flying player with the Axiom client
    # mod (!axiom answers its handshake) through blocks and lets it make far moves. Without the
    # mod, without the permission (bot b) or not flying the wall sets the player back.
    {"name": "Axiom", "plugins": ["Axiom Paper Plugin"], "mask": NUMBERS, "steps": [
        "fill -4 199 5 8 199 30 smooth_stone", "fill -4 200 2 8 204 3 stone", "probe listen fail_move",
        "a !fly", "a !noclip 0 0 5", "wait 2", "probe no_mod xz pt00000", "probe no_mod_events fail_moves",
        "a !axiom", "until a axiom:.enabled", "chat handshake", "con tp pt00000 0.5 200 0.5 90 10", "wait 1",
        "a !fly", "a !noclip 0 0 5", "wait 2", "probe through xz pt00000", "probe through_events fail_moves",
        "a !noclip 0 0 -3", "wait 2", "probe inside xz pt00000", "a !noclip 0 0 3", "wait 2",
        "a !noclip 0 0 -12 12", "wait 1", "probe far xz pt00000", "probe far_events fail_moves",
        "con tp pt00000 0.5 200 0.5", "a !unfly", "a !noclip 0 0 5", "wait 2", "probe walking xz pt00000",
        "probe walking_events fail_moves",
        "con gamemode survival pt00000", "probe may_fly allow_flight pt00000", "con tp pt00000 0.5 200 0.5", "wait 1",
        "a !fly", "a !noclip 0 0 5", "wait 2", "probe survival xz pt00000", "probe survival_events fail_moves",
        "con tp pt00000 0.5 200 0.5", "a !unfly", "a !noclip 0 0 5", "wait 2", "probe survival_walking xz pt00000",
        "probe survival_walking_events fail_moves",
        "b !axiom", "b !fly", "b !noclip 0 0 5", "wait 2", "probe no_permission xz pt00001",
        "probe no_permission_events fail_moves", "a !axiom report", "chat channels",
    ], "expect": {"through": [r"^\[0\.5, 5\.5\]$"], "survival": [r"^\[0\.5, 5\.5\]$"]}},
    # Emotecraft relays an emote to the players that see its sender from its Netty handler
    # (Entity.getTrackedBy on the network thread); the start and the stop of an emote are relayed.
    {"name": "Emotecraft", "plugins": ["Emotecraft"], "steps": [
        "a !payload minecraft:register 656d6f746563726166743a656d6f7465",
        "b !payload minecraft:register 656d6f746563726166743a656d6f7465", "wait 2",
        "b !payload emotecraft:emote " + EMOTE_WAVING, "b !payload emotecraft:emote " + EMOTE_STOP,
        "wait 2",
    ]},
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
    # What RCON clients get from plugin commands (#2137): every way to send a message, commands
    # dispatched on to Vanilla's and other plugins', a command run by /execute, and that output after
    # the command ended reaches neither another client nor the console.
    {"name": "Remote console", "plugins": ["EssentialsX", "Vault"], "rcon": True, "steps": [
        "rcon list one list", "rcon balance one balance pt00001",
        "rcon texts one ssrcon texts", "rcon who one ssrcon who", "rcon who_again one ssrcon who",
        "rcon who_other two ssrcon who",
        "rcon pass_vanilla one ssrcon pass seed", "rcon pass_plugin one ssrcon pass balance pt00001",
        # A command a plugin dispatches in its own command runs after it (#2150).
        "rcon around_vanilla one ssrcon around seed", "rcon around_plugin one ssrcon around ssrcon who",
        "rcon around_nested one ssrcon around ssrcon around ssrcon who",
        "rcon around_unknown one ssrcon around nosuchcommand",
        "rcon listen one ssrcon listen", "rcon unknown one nosuchcommand a", "rcon unknown_who one ssrcon unknown",
        "rcon execute one execute run ssrcon who",
        "rcon execute_as one execute as pt00000 run ssrcon who",
        "rcon usage one ssrcon", "rcon throw one ssrcon throw",
        "rcon slow one ssrcon slow s1",
        # The ticks the slow command held up are made good at once: "later" would come within the answer.
        "wait 2", "rcon late one ssrcon late l1", "wait 1", "rcon after_other two ssrcon who", "rcon after_same one ssrcon who",
        "rcon vanilla one difficulty", "run execute_console execute run ssrcon who",
        "log console (?i)players online|plain string|strings|remote=|now l1|later l1|async l1|(start|end) s1",
    ], "expect": {"rcon:list": ["players online"], "rcon:late": ["now l1"], "rcon:slow": ["end s1"]}},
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
    ]},
    # Selections and moves that read blocks above and below the build height: air there, as WorldEdit
    # reads them on Paper, and the part inside the world is edited.
    {"name": "WorldEdit beyond the build height", "plugins": ["WorldEdit"],
     "steps": [
        "a /ascend", "wait 1", "chat ascend", "probe standing player pt00000",
        "con fill 0 317 5 2 319 7 stone", "con fill 0 -64 5 2 -62 7 stone",
        "a //pos1 0,317,5", "a //pos2 2,324,7", "a //count stone", "a //count air", "a //distr", "wait 1", "chat count",
        "a //copy", "con tp pt00000 10.5 200 0.5", "a //paste", "wait 1",
        "probe above blocks world 10 317 5 12 319 7", "chat copy_above",
        "a //replace stone oak_planks", "wait 1", "probe replaced blocks world 0 317 5 2 319 7",
        "a //undo", "wait 1", "probe undone blocks world 0 317 5 2 319 7", "chat replace",
        "a //set glass", "wait 1", "probe set blocks world 0 317 5 2 319 7", "chat set",
        "a //copy -b", "wait 1", "chat biome",
        "con tp pt00000 0.5 200 0.5", "a //pos1 0,-70,5", "a //pos2 2,-62,7", "a //copy",
        "con tp pt00000 10.5 200 0.5", "a //paste", "wait 1",
        "probe below blocks world 10 -64 5 12 -62 7", "chat copy_below",
    ]},
    # A chest with its items copied and pasted (block entity data read and written).
    {"name": "WorldEdit chest copy", "plugins": ["WorldEdit"],
     "steps": [
        "con setblock 0 205 -3 chest[facing=south]", "con item replace block 0 205 -3 container.4 with diamond 9",
        "con tp pt00000 0.5 200 0.5", "a //pos1 0,205,-3", "a //pos2 0,205,-3", "a //copy",
        "con tp pt00000 0.5 200 3.5", "a //paste", "wait 1",
        "probe chest blocks world 0 205 0 0 205 0", "data chest_items block 0 205 0 Items",
    ], "expect": {
        "chest": [r"chest\[facing=south"],
        "data:chest_items": ["minecraft:diamond"],
    }},
    {"name": "FastAsyncWorldEdit", "plugins": ["FastAsyncWorldEdit"], "drop": [r"[\d.]+s elapsed"],
     "no_reference": "FastAsyncWorldEdit 2.16.3 (up to 26.3) stops Paper 26.4.1 at its start: its 1.21.11 adapter fails"
                     " in initializeRegistries, then its command help throws NoCapablePlatformException",
     "expect": {"chat:ascend": ["No free spot above you found"],
                "set": ['^\\{"minecraft:stone": 27\\}$'], "replace": ['^\\{"minecraft:oak_planks": 27\\}$'],
                "undo": ['^\\{"minecraft:stone": 27\\}$'], "paste": ['"minecraft:stone": 27'],
                "biome": ["gold_block"], "cut": ["minecraft:air"],
                "console:copied": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:restored": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:clipboard": ["Slot: 4b", "minecraft:diamond", "count: 9"],
                "console:helmet": ["minecraft:diamond_helmet"]}, "steps": [
        # looks for a free spot up to the top of the world and beyond
        "a /ascend", "wait 1", "chat ascend",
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
    # The spawn of the default world is set on the platform first, away from the generated terrain.
    # An older host lacks what two parts need (soulshale.players 1.18 moves a player to another world at
    # once, 1.19 tells who is hidden by default from a tab completion): they are left out there.
    {"name": "Multiverse-Core", "plugins": ["Multiverse-Core"], "not_on_older_host": [
        r"!tab |^view ", r"\bmv tp ", r"^await |^probe (tp|back) |^chat tp_chat$",
    ], "steps": [
        "a /mv setspawn", "wait 1",
        "con mv create scenworld normal -s 7", "wait 30", "probe worlds worlds",
        # Destination completion: the suggestions replace only the last word.
        "view _prelude", "a !tab /mv tp ", "wait 1", "a !tab /mv tp sc", "wait 1", "a !tab /mv tp e:", "wait 1",
        "a !tab /mv tp pt00000 ", "wait 2", "view tab",
        "con mv tp pt00000 scenworld",
        # Multiverse sets the world's game mode a tick after the player arrived there.
        "await 30 player pt00000 ~ \"gamemode\": \"SURVIVAL\"", "probe tp player pt00000",
        "run list mv list", "a /mv tp world", "wait 2", "probe back player pt00000", "chat tp_chat",
        # Multiverse loads its world again at the next start (autoload), after its check of the
        # world's folder (getLevelDirectory()/dimensions/<namespace>/<key>).
        "restart", "probe restarted worlds", "run relist mv list",
        # /mv delete removes the world's folder (World.getWorldFolder): nothing of it stays.
        "con mv config confirm-mode DISABLE_CONSOLE", "wait 1", "con mv delete scenworld", "wait 5",
        "files deleted world/dimensions/minecraft",
        # A world in Multiverse's settings whose folder an admin deleted: its autoload fails at the
        # next start (WORLD_FOLDER_INVALID), the same error as on Paper.
        "con mv create gone normal -s 7", "wait 30", "restart world/dimensions/minecraft/gone",
        "probe gone_worlds worlds", "run gone_list mv list",
    ]},
    # Multiverse-NetherPortals sends a nether portal of a Multiverse world to its linked nether world
    # (PlayerPortalEvent.setTo): the player arrives there with a portal and leaves nothing behind.
    # The portal is set as blocks: fire lights none in a plugin world yet.
    {"name": "Multiverse-NetherPortals", "plugins": ["Multiverse-Core", "Multiverse-NetherPortals"], "mask": NUMBERS,
     "steps": [
        "a /mv setspawn", "wait 1",
        "con mv create mvportal normal -s 7", "wait 30", "con mv create mvportal_nether nether -s 7", "wait 30",
        "con mv tp pt00000 mvportal", 'await 30 world pt00000 ~ "mvportal"',
        "con execute in minecraft:mvportal run forceload add -8 -8 8 8", "wait 3",
        "con execute in minecraft:mvportal run fill -4 199 -4 4 199 4 smooth_stone",
        "con execute in minecraft:mvportal run fill -4 200 -3 -1 204 -3 obsidian",
        "con execute in minecraft:mvportal run fill -3 201 -3 -2 203 -3 nether_portal[axis=x]", "wait 1",
        "probe portal blocks mvportal -3 201 -3 -2 203 -3",
        "con execute in minecraft:mvportal run tp pt00000 -2.0 201 -2.5",
        'await 30 world pt00000 ~ "mvportal_nether"', "wait 2", "probe nether world pt00000",
        "probe arrived player pt00000", "run left execute in minecraft:mvportal if entity @a[distance=0..]",
        "con mv tp pt00000 world", 'await 20 world pt00000 ~ "world"', "probe back world pt00000",
    ]},
    # Worlds creates its worlds through Paper's ServerLevel constructor and the server's level
    # methods (Mojang's classes); a world of its key worlds:scen is named worlds_scen, and the
    # list shows the loaded worlds by their dimension folders (World.getWorldPath).
    {"name": "Worlds", "plugins": ["Worlds"], "steps": [
        "run create world create scen type flat", "wait 20", "probe worlds worlds",
        "run list world list", "a /world teleport worlds:scen", "wait 3", "probe tp player pt00000", "chat tp",
    ]},
    # PerWorlds keeps a player's items, ender chest and level for each group of worlds in files of its
    # own, written before a world change, when the player leaves and when the server stops, and read
    # after them: nothing may be lost or there twice.
    {"name": "PerWorlds", "plugins": ["PerWorlds"], "bots": 1, "steps": [
        "con execute in minecraft:the_nether run forceload add -8 -8 8 8", "wait 3",
        "con execute in minecraft:the_nether run fill -4 199 -4 8 205 4 air",
        "con execute in minecraft:the_nether run fill -4 199 -4 8 199 4 smooth_stone",
        "con world group create main", "con world group create hell",
        "con world group add minecraft:overworld main", "con world group add minecraft:the_nether hell",
        "con world group migrate main", "wait 1", "con clear pt00000",
        "con item replace entity pt00000 hotbar.0 with diamond_sword[enchantments={sharpness:3},damage=7]",
        "con item replace entity pt00000 hotbar.1 with diamond 5",
        "con item replace entity pt00000 armor.head with iron_helmet",
        # Each group has its own advancements; a change of the group gives no reward again (1000
        # experience points, a recipe).
        *("con advancement grant pt00000 only minecraft:" + a for a in (
            "husbandry/balanced_diet apple", "nether/all_effects", "story/mine_stone",
            "recipes/decorations/chest")),
        "wait 1", "chat main_granted",
        "con item replace entity pt00000 enderchest.3 with emerald 9", "con experience set pt00000 0 points",
        "con experience set pt00000 12 levels", "wait 1",
        "con execute in minecraft:the_nether run tp pt00000 0.5 200 0.5", 'await 20 world pt00000 ~ "world_nether"', "wait 1",
        "data hell_new entity pt00000 Inventory", "data hell_new_ender entity pt00000 EnderItems",
        "data hell_new_level entity pt00000 XpLevel",
        _group_advancements("hell_new", main=False),
        "con advancement grant pt00000 only minecraft:story/smelt_iron", "wait 1", "chat hell_granted",
        "con item replace entity pt00000 hotbar.4 with iron_ingot 7",
        "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", 'await 20 world pt00000 ~ "world"$', "wait 1",
        "data main_back entity pt00000 Inventory", "data main_back_equipment entity pt00000 equipment",
        "data main_back_ender entity pt00000 EnderItems", "data main_back_level entity pt00000 XpLevel",
        _group_advancements("main_back", main=True),
        "data main_back_points entity pt00000 XpP", "chat main_back",
        # What moved out of the inventory must not come back with the group's data.
        "con item replace entity pt00000 hotbar.1 with diamond 2",
        "con execute in minecraft:the_nether run tp pt00000 0.5 200 0.5", 'await 20 world pt00000 ~ "world_nether"', "wait 1",
        "data hell_back entity pt00000 Inventory",
        _group_advancements("hell_back", main=False),
        "data hell_back_level entity pt00000 XpLevel",
        "rejoin", "wait 2", "data hell_rejoined entity pt00000 Inventory", "probe rejoined world pt00000",
        "restart", "wait 2", "data hell_restarted entity pt00000 Inventory", "probe restarted world pt00000",
        _group_advancements("hell_restarted", main=False),
        "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", 'await 20 world pt00000 ~ "world"$', "wait 1",
        "data main_restarted entity pt00000 Inventory", "data main_restarted_ender entity pt00000 EnderItems",
        "data main_restarted_equipment entity pt00000 equipment",
        _group_advancements("main_restarted", main=True),
        "data main_restarted_level entity pt00000 XpLevel",
        # A death drops the items once; leaving dead and joining again gives none back.
        "con execute in minecraft:overworld run forceload add -8 -8 8 8", "con gamerule keep_inventory false",
        "con kill pt00000", "rejoin", "wait 3", "data dead_rejoined entity pt00000 Inventory",
        _group_advancements("dead_rejoined", main=True),
        "run dropped_sword execute if entity @e[type=item,nbt={Item:{id:\"minecraft:diamond_sword\"}}]",
        "run dropped_diamonds execute if entity @e[type=item,nbt={Item:{id:\"minecraft:diamond\",count:2}}]",
        "files main plugins/PerWorlds/groups/main",
        # Whether the answer of /tp or the advancement of the arrival is first.
    ], "drop": [r"commands\.teleport\.success"],
     "expect": {"console:adv_" + label: ["Test passed"] for label in (
         "hell_new", "main_back", "hell_back", "hell_restarted", "main_restarted", "dead_rejoined")}},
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
        # Sneaking gets up: the seat goes, the player stands where they sat.
        "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe sit_up player pt00000", "chat sit_up",
        # A pose shows a lying copy to the others and hides the player; getting up shows them again,
        # to the others and to themselves.
        "a /lay", "wait 1", "probe lay player pt00000", "a !players", "b !players", "chat lay",
        "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe lay_up player pt00000",
        "a !players", "b !players", "chat lay_up",
        "a /crawl", "wait 1", "probe crawl player pt00000", "a !sneak", "wait 1", "a !unsneak", "wait 1",
        "probe crawl_up player pt00000", "a !players", "b !players", "chat crawl_up",
        "a /bellyflop", "wait 1", "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe bellyflop_up player pt00000",
        "a /layback", "wait 1", "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe layback_up player pt00000",
        # Sends the copy's position through the player's own connection: the player stays seated.
        "a /legsup", "wait 1", "probe legsup player pt00000", "a !players", "b !players", "chat legsup",
        "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe legsup_up player pt00000",
        "a /spin", "wait 1", "a !players", "b !players", "chat spin",
        "a !sneak", "wait 1", "a !unsneak", "wait 1", "probe spin_up player pt00000",
        "a !players", "b !players", "chat poses_up",
        # A click sits on the block's top by its outline (Block.getBoundingBox): one snow layer
        # has no collision but an outline 0.125 high, more layers are higher than their collision.
        "con setblock 0 200 2 snow[layers=1]", "con setblock 2 200 2 snow[layers=3]",
        "con setblock 4 200 2 white_carpet", "wait 1",
        "a !use 0 200 2", "wait 1", "probe snow1 player pt00000", "a !sneak", "wait 1", "a !unsneak", "wait 1",
        "a !use 2 200 2", "wait 1", "probe snow3 player pt00000", "a !sneak", "wait 1", "a !unsneak", "wait 1",
        "a !use 4 200 2", "wait 1", "probe carpet player pt00000", "a !sneak", "wait 1", "a !unsneak", "wait 1",
        "probe seats_up player pt00000", "chat seats",
        # A click on a player sits on their head (a seat entity rides them); their sneak ejects.
        # A client clicks with both hands: the second one finds the seat of the first.
        "a !rightclick {eid:world 3.5 200 0.5 2 pt00001}", "wait 1", "probe on_player player pt00000",
        "probe carrier player pt00001", "probe seat_entity craft world 3.5 201 0.5 3 CraftEntity",
        "a !players", "b !players", "chat player_sit",
        "b !sneak", "wait 1", "b !unsneak", "wait 1", "probe off_player player pt00000",
        "probe seat_gone entities world 3.5 201 0.5 3", "chat player_sit_up",
    # GSit (and the probe) load again once the tags are up: the layer still has its English texts.
    ], "expect": {"sit": [r'"openTitle": "Crafting"']}},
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
     # Same lines, other order: the click gives the diamonds at once and runs /say in the next tick's
     # tasks. Paper awards the advancement in the click's own broadcast of the menu, Soulshale with the
     # player's other triggers in that next tick, after the tasks.
     "deviations": {"chat:clicked": {
         "why": "the advancement a click completes is announced after the tasks of the next tick, on Paper before them",
         "expect": [f'"{bot}": \\[(?=[^]]*clicked in the menu)(?=[^]]*mine_diamond)[^]]*\\]' for bot in ("pt00000", "pt00001")]}},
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
        # At this height the biome is cold enough for the water to freeze at random, on both servers;
        # a dispenser over ice drops the boat as an item. Without random ticks it stays water.
        "con gamerule random_tick_speed 0",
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
    {"name": "InvSee++", "plugins": ["InvSee++"],
     "steps": [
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
    # Potion types list their effects from the server, without NMS mode.
    {"name": "Registry entries", "plugins": ["local:registries"], "steps": [
        "probe sharpness registry enchantment minecraft:sharpness",
        "probe pattern registry decorated_pot_pattern openbukkit:probe",
        "probe swiftness registry potion minecraft:long_swiftness",
        "probe healing registry potion minecraft:strong_healing",
        "probe turtle registry potion minecraft:turtle_master",
        "a /give pt00000 diamond_sword", "wait 1", "a /enchant pt00000 minecraft:sharpness 10", "wait 1",
        "a /enchant pt00000 minecraft:sharpness 11", "wait 1", "chat enchant",
        "probe sword player pt00000",
        # An armor stand made outside the world has its type's attributes before it is added.
        "probe stand unspawned_attributes pt00000",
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
     "files": {"soulshale.toml": 'profile = "paper"\n\n'
                                 '[performance.threads]\ncompute = 16\n'},
     # Paper 26.4 ignores the generator of a world a plugin creates: what it generated has no reference.
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+", r"[Pp]repared spawn|[Ss]pawn point|persistent chunks",
              r"World \S+: created|New world|Loaded world",
              r"reentrancy check \S+ (blocks|highest block|steps|world from)"], "steps": [
        "con reentrancy create reentrant", "wait 20", "probe worlds worlds",
        "run check reentrancy check reentrant",
        # What WorldInitEvent reads and sets, in a world of the server's generator and of a plugin's.
        # Time, weather, difficulty and rules are the server's here, a world's own on Paper: as in a
        # new world before each.
        *INIT_DEFAULTS, "run settings reentrancy settings init_server", "wait 5",
        *INIT_DEFAULTS, "run settings_plugin reentrancy settings init_plugin plugin", "wait 5",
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
        "run uses_open ct uses",
        # Used in a listener while a thread of the plugin waits for the same merchant: both get their answer.
        "run step ct merchantstep", "wait 1", "run thread ct merchantthread",
        "b !close", "wait 1", "probe traded player pt00001", "run uses_closed ct uses",
        "con clear pt00001",
        # A plugin's own chest whose click and close listeners rewrite every slot unchanged (an empty
        # slot emptied, the contents set to themselves): the clicks still run and close returns the
        # cursor; no item is lost, doubled or put back (stone picked up and put back, the sword into
        # the player's slot 12, the stone on the cursor when the menu closes).
        "con ct menu pt00001", "wait 2", "b !click 0", "wait 1", "b !click 0", "wait 1", "b !click 4", "wait 1",
        "b !click 30", "wait 1", "run menu_click ct menuitems pt00001", "b !click 0", "wait 1", "b !close",
        "wait 1", "run menu_closed ct menuitems pt00001", "con clear pt00001",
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
        # At integrity 0 nothing is placed, which is no error.
        "run struct_none ct struct -2 200 -2 -2 200 -2 0 0 -10 0", "wait 1",
        "probe struct_none_block blocks world -2 200 -12 -2 200 -12",
        # Stacks with and without components, cut to the stack size, changed through a mirror.
        "run kinds ct kinds -2 200 -2",
        # Reads within one command see every write made before them (another inventory, a mirror).
        "run reread ct reread -2 200 -2",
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
    # Resource packs a plugin sends in AsyncPlayerConnectionConfigureEvent, as ItemsAdder, Nexus and
    # Oraxen do (examples/connectpacks): what the clients got, in order, and the answers its callbacks,
    # events and hasResourcePack saw; bot a waits for two packs, b joins before its pack is loaded,
    # c declines a required one, gets another instead and none in the end.
    {"name": "Resource packs while connecting", "plugins": ["local:connectpacks"], "bots": 3, "steps": [
        "rejoin", "wait 1", "chat packs", *(f"run notes_{n} connectpacks report pt0000{n}" for n in range(3)),
        "con connectpacks play pt00000", "wait 1", "chat play_packs", "run notes_play connectpacks report pt00000",
        # d leaves while the plugin waits for its answer.
        "more 4", "wait 4", "run notes_left connectpacks report pt00003",
    ], "deviations": {"console:notes_left": {
        "why": "on Paper the event's thread waits for the answer of a client that has left; here its packs count as "
               "discarded, which ends the wait",
        "expect": [r"configures", r"connection closed", r"gone.zip DISCARDED for pt00003 on the main thread",
                   r"answered true"]}}},
    # The server's own pack comes first and is answered before the event, so the plugin's lie on top.
    {"name": "Resource packs while connecting (server pack)", "plugins": ["local:connectpacks"], "bots": 3,
     "properties": {"resource-pack": "http://127.0.0.1:9/server.zip", "resource-pack-sha1": "f" * 40,
                    "resource-pack-id": "00000000-0000-0000-0000-000000000007"}, "steps": [
        "rejoin", "wait 1", "chat packs", *(f"run notes_{n} connectpacks report pt0000{n}" for n in range(3)),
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
    # A plugin's menu opens over the own inventory: the cursor's stack stays as it was, after the close
    # and after a rejoin.
    {"name": "Internals cursor", "plugins": ["local:internals"], "steps": [
        "wait 1", "run open it carried pt00000", "wait 1", "a !close", "wait 1", "run closed it carried_after",
        "rejoin", "wait 2", "run rejoined it carried_after",
        "run event_armed it carried pt00000 event", "wait 1", "a !click 20", "wait 1", "a !close", "wait 1",
        "run event_closed it carried_after", "rejoin", "wait 2", "run event_rejoined it carried_after",
    ]},
    # A Mojang menu a plugin runs: drags fire their event (over one slot a click), a listener's cursor,
    # cancel and close count, the menu closes before the quit event, and no stone is lost or doubled.
    {"name": "Internals menus", "plugins": ["local:internals"], "steps": [
        "wait 1", "run own it own_inventory pt00000", "wait 1",
        "con it goods pt00000", "wait 1", "a !click 0", "wait 1", "a !drag 1 2 3", "wait 1", "a !drag 4", "wait 1",
        "a !close", "wait 1", "run dragged it goods_after pt00000",
        *(s for how in ("cursor", "cancel", "close") for s in (
            f"con it goods pt00000 {how}", "wait 1", "a !click 0", "wait 1", "a !drag 1 2 3", "wait 1", "a !close", "wait 1",
            f"run {how} it goods_after pt00000")),
        "con it goods pt00000", "wait 1", "a !click 0", "wait 1", "rejoin", "wait 2", "run left it goods_after pt00000",
        # What each click is called: a stack in the slot, one on the cursor.
        "con it goods pt00000", "wait 1",
        *(s for inside, held, clicks in MENU_CLICKS for click in clicks for s in (
            f"con it goods_click pt00000 {inside} {held}", f"a !press {click}", "wait 0.15")),
        "a !close", "wait 1", "run named it goods_after pt00000",
    ],
     "deviations": {
         "console:close": {"why": "A listener closes the menu in its drag event: Paper gives back the rest on the"
                                  " cursor and still puts the dragged stacks into the closed menu; the layer gives"
                                  " back the whole stack and drags nothing. All ten stones are there on both",
                           "expect": [r"menu 0, with the player's 10 stones", r"close PLUGIN"]},
     }},
    {"name": "Internals calls", "plugins": ["local:internals"],
     "mask": [r"(?<=commonPool-worker-)\d+"],
     "files": {"plugins/OpenBukkitInternals/login-channels": ""}, "steps": [
        "run place it place", "run place_nonop it place pt00001", "run multiplace it multiplace",
        "run mobs it mobs", "run menus it menus", "run damage it damage", "run mapcursors it mapcursors",
        "run executor it executor", "run book it book", "run mend it mend",
        "run particles it particles", "run converters it converters", "run names it names",
        "run metatexts it metatexts",
        # A plugin's menu the client is not told of is the open one until the client closes something.
        "run hidden it hidden", "wait 1", "probe hidden_open player pt00000",
        "a !close", "wait 1", "run hidden_after it hidden_after",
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
        # The bots' login connections as BlockReports finds them while their logins are validated,
        # by the address object, with a handler that sees their packets in play.
        "a hello", "wait 1", "run logins it logins",
    ],
     "expect": {"console:logins": [r"login channels: validated true, all found true, packets read true"]},
     "deviations": {
         "console:tracking": {"why": "Spigot's TrackingRange answers the ranges of spigot.yml; Soulshale tracks"
                                     " every entity at its type's Vanilla range, the range the caller passes in",
                              "expect": [r"tracking: zombie 128 -> 128"]},
         "hidden_open": {"why": "The stack the cursor held goes back into the inventory when a plugin's menu"
                                " opens; Paper keeps it on the cursor of the closed own menu. None is lost or"
                                " doubled (hidden_after)",
                         "expect": [r'"open": "CHEST"', r'"0": "EMERALD x3"', r'"0": "GOLD_INGOT x5"']},
     }},
    # A one-block plugin's drop toss: its ItemSpawnEvent listener cancels a block's drop and spawns a
    # copy 0.8 higher (Entity.copy(Location)); Paper returns the copy also when the copy's own spawn
    # event is cancelled, and no item is duplicated or lost.
    {"name": "Drop copies", "plugins": ["local:serverapi"], "steps": [
        "con setblock 6 200 -3 oak_log", "con sa dropcopy", "con setblock 6 200 -3 air destroy", "wait 2",
        "run copied sa dropcopied", "con kill @e[type=item]",
        "con setblock 6 200 -3 oak_log", "con sa dropcopycancel", "con setblock 6 200 -3 air destroy", "wait 2",
        "run cancelled sa dropcopied",
    ],
     "expect": {"console:copied": [r"drop copies: \[ITEM valid true OAK_LOG x1\] lying \[OAK_LOG x1\]"],
                "console:cancelled": [r"drop copies: \[ITEM valid false OAK_LOG x1\] lying \[\]"]}},
    # A one-block plugin sets its block again one tick after a player broke it: Paper's scheduler
    # runs that task before the clocks and the world tick after the break's packet (at the same
    # game and day time).
    {"name": "Block regeneration", "plugins": ["local:serverapi"], "steps": [
        "con setblock 2 200 -2 stone", "wait 1", "con sa regen", "a !dig 2 200 -2", "wait 1",
        "run regen sa regenerated", "probe block blocks world 2 200 -2 2 200 -2",
    ],
     "expect": {"console:regen": [r"regen: set at the break's game time true day time true"]}},
    # A mob-pickup plugin places mobs: its BlockPlaceEvent listener cancels the placement, spawns
    # mobs (World.spawnEntity, an entity snapshot's createEntity) and reads, teleports, names and
    # removes them at once, as they are in the world at once on Paper; each is there once after.
    {"name": "Mobs placed in a block place event", "plugins": ["local:serverapi"], "steps": [
        "con item replace entity pt00000 weapon.mainhand with stone", "con sa mobplace", "a !use 0 199 -2 1",
        "wait 2", "run placed sa mobplaced", "probe stone blocks world 0 200 -2 0 200 -2",
        # one spawned and removed in the same command keeps answering its place, size, health and fire
        "run removed sa mobremoved",
    ],
     "expect": {"console:placed": [r"pig valid true riders 0 vehicle null at 0,200,-2 health 10\.0 name null"
                                   r" teleported true to z -1 named pig placed",
                                   r"sheep valid true riders 0 vehicle null at 0,200,-2 health 5\.0 name woolly"
                                   r" teleported true to z -1 named sheep placed",
                                   r"cow removed valid false",
                                   r"near \{PIG pig placed=1, SHEEP sheep placed=1\}"],
                "console:removed": [r"removed mob: valid false height 0\.8999999761581421 width 0\.8999999761581421 at 4,200,-3"
                                     r" health 10\.0 of 10\.0 fire 40 absorption 0\.0"]}},
    # What a seat plugin sees when a passenger leaves its vehicle or goes itself (removed, dead,
    # despawned, to another world, off the server): the same events in the same order with the same
    # entities and places, also when it cancels one. A quit takes the vehicle along and the rejoin
    # brings it back once.
    {"name": "Leaving a vehicle", "plugins": ["local:serverapi"], "steps": [
        step for case in ("remove", "remove exit", "death", "vehicle", "vehicle exit", "vehicle dismount", "eject",
                          "eject exit", "broken", "stand", "rail", "rail exit", "item", "tnt")
        for step in (f"con sa ride {case}", "wait 1", f"run {case.replace(' ', '_')} sa rides")],
     "expect": {"console:remove": [r"remove pig PLUGIN over SMOOTH_STONE, exit pig<oak_boat"]},
     "deviations": {
         "console:remove_exit": {"why": "On Paper a removed passenger whose exit is cancelled stays on the vehicle as an"
                                        " entity outside the world, with an exit event every tick; here it gets off"
                                        " after the one event",
                                 "expect": [r"exit chicken<pig .*, valid false true\] left \[chicken, oak_boat, player\]"]},
     }},
    {"name": "Players leaving a vehicle", "plugins": ["local:serverapi"], "steps": [
        step for name, cancel, command in (
            ("off", "", "ride pt00001 dismount"),
            ("off_exit", "exit", "ride pt00001 dismount"),
            ("off_teleport", "teleport", "ride pt00001 dismount"),
            ("world", "", "execute in minecraft:the_nether run tp pt00001 0.5 200 0.5"),
            ("quit", "", "kick pt00001"),
            ("quit_exit", "exit", "kick pt00001"),
            ("quit_teleport", "teleport", "kick pt00001"),
            ("killed", "", "kill pt00001"))
        for step in (f"con sa ride {'player' if name == 'world' else 'hat'} {cancel}".rstrip(), f"con {command}",
                     "wait 1", f"run {name} sa rides",
                     *(("rejoin", "wait 2", f"run {name}_back sa rides") if name.startswith("quit") else ()),
                     "con execute in minecraft:overworld run tp pt00001 0.5 200 0.5", "wait 1")],
     "expect": {"console:quit": [r"quit on oak_boat with 0 .*exit player<oak_boat .*teleport DISMOUNT"],
                "console:quit_back": [r"left \[bat, oak_boat, pig<oak_boat, player<oak_boat\]"]}},
    # A random-teleport plugin's search: an async task reads the highest block of columns in
    # chunks never generated, one after another. The world goes on ticking while each chunk
    # generates (Paper loads it off the main thread): at least a quarter of the ticks the reads take.
    {"name": "Async heights", "plugins": ["local:serverapi"], "steps": [
        "con sa heights", "wait 40", "run heights sa searched",
    ], "mask": [r"\(\d+ of \d+ ticks\)"],
     "expect": {"console:heights": [r"async heights: 6 of 6 columns, ticking on while loading: true"]}},
    # The same plugin thread locates a biome far out: the world goes on ticking while the search
    # runs (Paper searches on the calling thread). A structure search is refused off the main
    # thread, as Paper fires its synchronous StructuresLocateEvent.
    {"name": "Async locate", "plugins": ["local:serverapi"], "steps": [
        "con sa locate", "wait 40", "run locate sa searched",
    ], "mask": [r"\(\d+ of \d+ ticks\)"],
     "expect": {"console:locate": [r"async locate: structures refused \(StructuresLocateEvent may only be "
                                   r"triggered synchronously\.\), mushroom fields true, ticking on while loading: true"]}},
    {"name": "Server calls", "plugins": ["local:serverapi"], "steps": [
        "run projectile sa projectile", "run creatures sa creatures",
        "run cmi sa cmi", "wait 1", "run cmiview sa cmiview",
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
        "run edge sa edge",
        "con sa preparequit", "wait 1", "con kick pt00001", "wait 2", "run quit sa quit",
    ],
     "expect": {"console:projectile": [r"temporary projectile true"],
                "console:cmi": [r"cmi: minecraft:max_health false true false 120 true false"],
                "console:cmiview": [r"cmi view: true true"],
                "console:creatures": [r"prepared creatures true"],
                "console:edge": [r"edge: STONE"],
                "console:seen": [r"callback world sa_callback"],
                "console:quit": [r"quit: world CREATIVE 11 0\.3 7\.0 13, online after: false, after quit: "
                                 r"0\.2 false world CREATIVE 7\.0 \d+ STONE x5 null null 127\.0\.0\.1 AIR true, "
                                 r"other thread: CREATIVE 7\.0 0\.3 true"]}},
    {"name": "Client views", "plugins": ["local:clientviews"],
     "drop": [r"view: got level_event (1025|2001) ", r"view: got health 20\.0 food=20 ",
              r"view: got (entity_event (self|other) (3|15|19|22|23|24|28|60)|experience 0\.00 level=0 total=0)$",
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
     },
     # swingMainHand reaches the trackers and the player itself (Vanilla's swing_animation).
     "expect": {"view:swing": [r'"pt00000": \[[^]]*view: got swing self hand=MainHand ',
                               r'"pt00001": \[[^]]*view: got swing other hand=MainHand ']},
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
    # Keys of a translation a plugin registers with Adventure's global translator in a boss bar, a
    # scoreboard, a team prefix, the tab list header, a broadcast, a menu title, a mob's name, a kick
    # and the console: each rendered for the player's (and the console's) locale as on Paper. Item
    # names (an item frame's item, a chest's item) keep their key, as Paper leaves the texts of items
    # alone.
    {"name": "Plugin translations", "plugins": ["local:clientviews"],
     "drop": [r"view: got "],
     "expect": {"view:translated": [r"Translated bar", r"Translated side", r"Translated prefix", r"Translated header",
                                    r"Translated broadcast", r"Translated menu"],
                "names:translated": [r"name Translated mob", r"item minecraft:stone cv\.frame"],
                "names:chest": [r"slot 0 item minecraft:stone cv\.chest"],
                "chat:kicked": [r"Translated kick"], "log:translated": [r"Translated log", r"Translated console",
                                                                       r"plain: Translated item"]},
     "steps": [
        "con cv translated", "wait 2", "view translated", "names translated", "con cv translatedchest", "wait 2",
        "names chest", "con cv translatedkick", "wait 2", "chat kicked",
        "log translated Translated|plain:",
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
    # The same plot world created with NMS mode on (FastAsyncWorldEdit turns it on): the generator's
    # biomes come through the world's shadow level, which it creates while the spawn search of the
    # new world waits for that generator. The world loads and /plot auto works (no hang).
    {"name": "PlotSquared world creation (NMS mode)", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"],
     "mask": NUMBERS,
     "files": {"plugins/openbukkit/config.toml": '[bukkit]\nnms = "on"\n'},
     "reference_gap": "Paper 26.4 ignores the ChunkGenerator of a world a plugin creates (WorldCreator.generator):"
                      " the plot world is Vanilla terrain without plots, the bots drown",
     "gap_when": ["spawn", r"^\{(?!.*quartz_block)"],
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"],
     "expect": {"spawn": [r"quartz_block"]}, "steps": [
        "con mv create plots normal -s 7 -g PlotSquared", "wait 40", "probe worlds worlds",
        "probe spawn blocks plots -3 60 -3 3 66 3",
        "con mv tp pt00000 plots", "wait 5", "chat _tp",
        "a /plot auto", "wait 8", "probe auto player pt00000", "chat auto",
    ]},
    # TPort opens its menus as Mojang menus of Bukkit inventories with JSON titles (CraftContainer) and
    # names their items through CraftMetaItem's fields. TPort 26.4 has no adapter named 26.4.1: its
    # reflective one assigns the menu, but finds no method to send the open screen packet with, so on
    # Paper too only the server has it open. With its 26.4 adapter the client gets the screen.
    {"name": "TPort", "plugins": ["TPort"], "steps": [
        "wait 2", "a /tport", "wait 2", "probe open player pt00000",
        "a !click 0", "wait 2", "probe clicked player pt00000", "chat clicked",
        "a !close", "wait 1", "probe closed player pt00000",
        "a /tport adapter 26.4", "wait 2", "chat adapter",
        "a /tport", "wait 2", "probe shown player pt00000", "chat shown",
        "a !click 25", "wait 2", "probe settings player pt00000", "chat settings",
        "a !close", "wait 1", "probe shown_closed player pt00000",
    ]},
    # SkinsRestorer sets the stored skin in the AsyncPlayerPreLoginEvent: after a rejoin the player
    # itself and the other bot see it in their player lists. Its launcher warning after a join
    # comes before or after the join message, as the timing goes.
    {"name": "SkinsRestorer", "plugins": ["SkinsRestorer"], "drop": [r"third-party launchers"], "steps": [
        "wait 3", "a /skin set Notch", "wait 10", "probe set skin pt00000", "chat set",
        "rejoin", "wait 5", "probe rejoined skin pt00000", "a !skins", "b !skins", "wait 2", "chat rejoined",
        "a /skin clear", "wait 8", "probe cleared skin pt00000", "chat clear",
        "b /skin set jeb_", "wait 10", "probe set_b skin pt00001", "chat set_b",
    ]},
    {"name": "ProtocolLib", "plugins": ["ProtocolLib", "local:packets", "local:internals"], "steps": [
        "b hello there", "wait 1", "b my secret word", "wait 2", "chat incoming",
        "con tellraw @a \"visible line\"", "con tellraw @a \"hidden line\"", "wait 2", "chat outgoing",
        "a /plsend", "wait 2", "chat title",
        # Packet listeners get the client's packets while the server thread is busy (as Netty's
        # threads on Paper): held back, an anti-cheat sees them in a burst (GrimAC's TimerLimit).
        "a /plstall 2000", "wait 2", "chat stall",
        # AuthMe's inventory hiding: the plugin reads the inventory packet, cancels it and sends one of
        # empty slots; the server keeps the items.
        "con give pt00000 stone 3", "wait 1", "a /plinv", "wait 2", "chat inventory",
        "probe kept player pt00000",
        # Every packet type ProtocolLib knows resolves to a packet of this release as on Paper.
        "a /pltypes", "wait 2", "chat types",
        "run version protocol version",
        # ProtocolLib's particles convert through CraftParticle.
        "run plparticles it plparticles",
    ], "mask": [r"(?<=ProtocolLib )\d\S*"]},
    # The layer's own ProtocolLib (NMS mode off, so it replaces the real jar) against the real one
    # on Paper: the same listeners, cancelled and built packets and inventory hiding.
    {"name": "ProtocolLib (layer's own)", "plugins": ["ProtocolLib", "local:packets"],
     "files": {"plugins/openbukkit/config.toml": '[bukkit]\nnms = "off"\n'}, "steps": [
        "b hello there", "wait 1", "b my secret word", "wait 2", "chat incoming",
        "con tellraw @a \"visible line\"", "con tellraw @a \"hidden line\"", "wait 2", "chat outgoing",
        "a /plsend", "wait 2", "chat title",
        "a /plstall 2000", "wait 2", "chat stall",
        "con give pt00000 stone 3", "wait 1", "a /plinv", "wait 2", "chat inventory",
        "probe kept player pt00000",
        # The same packet types as the real ProtocolLib, its old names (BLOCK_PLACE) as aliases.
        "a /pltypes", "wait 2", "chat types",
    ]},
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
     # The layer names its adapter for Vault when it loads it, also at the server's start.
     "drop": [r"^Loaded the Open Bukkit Layer compatibility adapter for Vault "],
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
                "chat:kills": [r"(?i)killed .*pig\b"],
                "death_reads": [r'"glow_squid": false', r'"squid": false', r'"sulfur_cube": true', r'"villager": 1']},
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
        # What its death listener reads of a dying villager (offers) and of squids and sulfur cubes (age lock).
        'con summon villager 8 200 -2 {NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:1,'
        'type:"minecraft:plains"},Offers:{Recipes:[{buy:{id:"minecraft:wheat",count:20},'
        'sell:{id:"minecraft:emerald",count:1},maxUses:16}]}}',
        "con summon squid 10 200 -2 {NoAI:1b}", "con summon glow_squid 12 200 -2 {NoAI:1b}",
        "con summon sulfur_cube 14 200 -2 {NoAI:1b,AgeLocked:1b}", "wait 1",
        "con damage @e[type=villager,limit=1,sort=nearest,x=8,y=200,z=-2] 50 minecraft:player_attack by pt00000",
        "con damage @e[type=squid,limit=1,sort=nearest,x=10,y=200,z=-2] 50 minecraft:player_attack by pt00000",
        "con damage @e[type=glow_squid,limit=1,sort=nearest,x=12,y=200,z=-2] 50 minecraft:player_attack by pt00000",
        "con damage @e[type=sulfur_cube,limit=1,sort=nearest,x=14,y=200,z=-2] 50 minecraft:player_attack by pt00000",
        "wait 2", "probe death_reads death_reads",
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
        "b !slot 1", "b !slot 0",
        "con item replace entity pt00001 weapon.mainhand with shield", "b !useitem",
        "await 5 active_hand pt00001 ~ HAND", "probe raised active_hand pt00001",
        "b !release", "await 5 active_hand pt00001 ~ idle", "b !slot 1", "probe released active_hand pt00001",
    ],
     "expect": {"stack": [r'^"APPLE x3"$'], "changed": [r'^"EMERALD x5"$'],
                "raised": [r'^"HAND"$'], "released": [r'^"idle"$']},
     "deviations": {"chat:profile": {
         "why": "Paper 26.4 has no ArgumentTypeInfos, so cloud's entity selector (shaded in GrimAC) fails there with"
                " an internal error; the layer's stand-in parses it with Paper's selector",
         "expect": [r"Profile for pt#", r"Client Brand: vanilla"]}}},
    # What GrimAC knows of an NPC that FancyNpcs puts at a survival player (it pushes the player)
    # and of its team's collision rule: Grim's simulation of the push must see what the client sees.
    {"name": "GrimAC NPC push", "plugins": ["GrimAC", "FancyNpcs"], "steps": [
        "con gamemode survival pt00000", "con gamemode survival pt00001", "wait 3",
        "probe before grim_view pt00000 8",
        "a /npc create scennpc", "wait 3", "probe created grim_view pt00000 8",
        "con tp pt00000 6.5 200 0.5", "wait 3", "probe teleported grim_view pt00000 8", "chat out",
    ]},
    {"name": "CoreProtect in a created world", "plugins": ["Multiverse-Core", "CoreProtect"], "mask": NUMBERS,
     "reference_gap": "CoreProtect 25.0 disables itself on Minecraft 26.4 (not supported)",
     "steps": [
        "con mv create cpworld normal -s 7", "wait 30",
        "con mv tp pt00000 e:cpworld:0.5,201,0.5", "con mv tp pt00001 e:cpworld:2.5,201,0.5", "wait 5",
        "con execute in minecraft:cpworld run fill -3 200 -3 3 200 3 stone",
        "con execute in minecraft:cpworld run setblock 1 201 2 stone", "wait 1", "probe where player pt00000",
        "b !dig 1 201 2", "wait 3", "a /co rollback time:1d", "wait 8", "chat rollback",
        "a /co lookup time:1d", "wait 4", "chat lookup",
        "con execute in minecraft:cpworld run setblock 0 201 2 stone", "b !dig 0 201 2", "wait 1",
    ], "expect": {"chat:rollback": [r'Rollback completed for \\"#cpworld\\"'],
                  "chat:lookup": [r"specify a user or radius"]}},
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
SCENARIOS += axiom_scenarios.SCENARIOS

SUITE = [
    "Axiom", "Axiom blocks", "Axiom entities and world", "Axiom limits", "Player interaction actions",
    "Block break statistics", "Interaction drops", "Inventory session",
    "Baseline (no plugins)", "Player.loadData", "WorldEdit", "WorldEdit beyond the build height", "WorldEdit chest copy", "PlotSquared",
    "PlotSquared world creation (NMS mode)", "Multiverse-Core",
    "LuckPerms",
    "EssentialsX", "Remote console", "EssentialsX Chat", "SkinsRestorer", "ProtocolLib", "ProtocolLib (layer's own)", "Citizens", "CoreProtect", "WorldGuard",
    "DecentHolograms", "CommandPanels", "PlaceholderAPI", "floodgate", "StructuresLocateEvent",
    "World creation reentrancy", "Client views", "Server calls", "Internals calls", "Internals cursor", "BlockLocker", "EcoItems", "LagFixer",
    "Craftorithm", "PerWorlds",
    "Arrow pickup", "ExcellentCrates", "Multiverse-Core 5.7", "Multiverse-NetherPortals", "VillagersRemember",
    "CrazyEnvoys", "Vehicle create", "Damage display glow", "Removal data", "Leaving a vehicle", "Players leaving a vehicle", "Respawn event world", "Bundle contents",
    "GrimAC", "GrimAC NPC push", "CoreProtect in a created world", "InteractiveChat", "TPort",
    "CommandAPI", "PlugManX", "Dialog responses", "Resource packs while connecting",
    "Resource packs while connecting (server pack)", "CommandAPI arguments", "VeinMiner", "Simple Voice Chat",
    "Simple Voice Chat talking", "CustomDiscs SVC", "CustomDiscs on Soulshale Voice", "Emotecraft", "Resource pack on the game port",
]

# The answers of PlotSquared's setup wizard (/plot setup) up to a new plot world, as an admin gives
# them: generator, plot area type, plot height, plot size, plot filling, bedrock, plot floor, wall
# block, claimed wall block, road width, road height, road block, wall filling, wall height,
# two yes/no settings, the world's name.
PLOT_SETUP = ["PlotSquared", "normal", "62", "42", "stone", "true", "grass_block", "stone_slab", "sandstone_slab",
              "7", "62", "quartz_block", "stone", "62", "true", "false"]
# What PlotSquared and Multiverse report at a start about a plot world that is not loaded.
PLOT_WORLD_CHECK = r"(?i)not properly loaded|already exists|/mv import|NullPointerException|getGenerator"
# The lines of world generation (timing, and the host's notes on a plugin's generator), but not a
# plugin's exception on a world's generator (World.getGenerator()); PlotSquared's UUID cache, which
# it fills asynchronously after a start (when its lines come is timing).
PLOT_DROP = [r"[Gg]enerat(?!or\(\))", r"Preparing", r"took \d+",
             r"\(UUID\) PlotSquared (will fetch UUIDs in groups of|has cached \S+% of UUIDs|has cached all UUIDs)"]
# A plugin task's exception: the layer logs it after "Task # of <plugin> threw: ", Paper on a line
# of its own.
TASK_EXCEPTION = r"^(.* threw: )?(?=java\.lang\.\w+(Exception|Error))"
# Paper 26.4 ignores the ChunkGenerator of a world a plugin creates (see the PlotSquared scenario):
# without PlotSquared's road blocks around the spawn of the new world Paper is no reference.
PLOT_GAP = {"reference_gap": "Paper 26.4 ignores the ChunkGenerator of a world a plugin creates (WorldCreator.generator):"
                             " the plot world is Vanilla terrain without plots",
            "gap_when": ["spawn", r"^(?!.*quartz_block)"]}
# Hannes' plugin set (a server where admins hit a hang and refused calls): the world, building,
# anti-cheat, NPC, teleport and player plugins together.
PLUGIN_SET = ["PlotSquared", "FastAsyncWorldEdit", "Multiverse-Core", "ProtocolLib", "SkinsRestorer", "armor-stand-arms",
              "ClickMobs", "Emotecraft", "FancyNpcs", "GrimAC", "PatPat", "RandomTeleport", "SetHome", "TAB",
              "VillagerInABukkit"]

# The release gate (scripts/scenario-test.sh --flows): real admin and player flows of the most used
# plugins, plus the everyday interactions of players, on Paper and on Soulshale with the pinned
# jars. Besides the differences, a hang, a crash, a refused call, a long wait or an anti-cheat flag
# only on Soulshale fails a scenario (scenario_test.py HAZARDS).
# HuskSync on the scenario's own Redis and MariaDB (scripts/scenario_services.py).
HUSKSYNC_CONFIG = """check_for_updates: false
database:
  type: MARIADB
  credentials:
    host: 127.0.0.1
    port: {mysql_port}
    database: scenario
    username: root
    password: ''
redis:
  credentials:
    host: 127.0.0.1
    port: {redis_port}
synchronization:
  network_latency_milliseconds: 200
  features:
    persistent_data: true
    attributes: true
"""

# The first bot loads much of the plugin and holds the server's tick for seconds on a busy machine:
# the steps after it count from the moment it is there. How long that took is in the report.
VEXBOT_SPAWN = ("timed 60 a /vexbot spawn ScenBot ~ 'ScenBot' spawned at", "wait 6")



def inventory_views(plugin, view, ender, item, helmet, stop_once=True):
    """The flow of a plugin that shows admins the inventory (command view) and the ender chest (ender)
    of any player, online or not. item and helmet: where the view shows the first slot above the
    hotbar and the helmet. Each case has a player and items of its own, and every item is in exactly
    one inventory afterwards, the admin's or the player's: also when the player leaves, or leaves and
    joins again, while the view is open, and when the server stops with it open (stop_once False: there
    the plugin doubles what the admin took, on Paper too, so that case is only compared)."""
    # player: the items it starts with (inventory, helmet, ender chest) and what the admin puts in.
    players = {"on": ("diamond", "iron_helmet", "emerald", "gold_ingot"),
               "off": ("coal", "golden_helmet", "quartz", "iron_ingot"),
               "left": ("arrow", "leather_helmet", "paper", "brick"),
               "back": ("bone", "diamond_helmet", "sugar", "clay_ball"),
               "stop": ("feather", "turtle_helmet", "book", "flint")}
    # The first slot of the admin's own part of the view, below the player's.
    own = 54
    steps, expect = ["con gamemode survival pt00000", "wait 1"], {}

    def name(p):
        return p + "00000"

    def put(p):
        return f"con item replace entity pt00000 container.9 with {players[p][3]}"

    def opened(p, command=view):
        return [f"a /{command} {name(p)}", "wait 1"]

    def moved(p, admin, places=("Inventory", "equipment.head", "EnderItems")):
        """The steps that record a player's items, and what the admin and the player must have then."""
        *taken, given = players[p]
        for key, there, gone in ((f"data:{admin}", taken[:len(places)], [given]), (f"data:{p}_Inventory", [given], taken)):
            expect.setdefault(key, []).extend(
                [f'^(?=.*"minecraft:{i}")(?!(.*"minecraft:{i}"){{2}})' for i in there] + [f'^(?!.*"minecraft:{i}")' for i in gone])
        for place in places[1:]:
            expect[f"data:{p}_{place}"] = [f'^(?!.*"minecraft:{i}")' for i in taken]
        return [f"data {p}_{place} entity {name(p)} {place}" for place in places]

    for p, (inventory, helm, chest, _) in players.items():
        steps += [f"join {p} 1", f"con item replace entity {name(p)} container.9 with {inventory}",
                  f"con item replace entity {name(p)} armor.head with {helm}",
                  f"con item replace entity {name(p)} enderchest.0 with {chest}"]
    # Online, then a player who left: takes from all three places and puts one item in.
    for p in ("on", "off"):
        if p == "off":
            steps += ["leave off", "wait 3"]
        steps += [put(p), *opened(p), f"a !shift {item}", f"a !shift {helmet}", f"a !shift {own}", "a !close", "wait 1",
                  *opened(p, ender), "a !shift 0", "a !close", "wait 1"]
    # The player leaves while the view is open, then the admin takes and puts.
    steps += [put("left"), *opened("left"), "leave left", "wait 2", f"a !shift {item}", f"a !shift {helmet}",
              f"a !shift {own}", "a !close", "wait 2", "join left 1", *opened("left", ender), "leave left", "wait 2",
              "a !shift 0", "a !close", "wait 2"]
    # The player leaves and joins again while the view is open.
    steps += [put("back"), *opened("back"), "leave back", "wait 2", "join back 1", "wait 1", f"a !shift {item}",
              f"a !shift {helmet}", f"a !shift {own}", "a !close", "wait 1", *opened("back", ender), "leave back", "wait 2",
              "join back 1", "wait 1", "a !shift 0", "a !close", "wait 1"]
    steps += ["join off 1", "join left 1", "wait 1", "chat views", "b /" + view + " pt00000", "wait 1", "chat nonop",
              "data admin entity pt00000 Inventory"]
    for p in ("on", "off", "left", "back"):
        steps += moved(p, "admin")
    # The server stops while the view of a player who left is open.
    steps += [put("stop"), *opened("stop"), "leave stop", "wait 2", f"a !shift {item}", f"a !shift {helmet}",
              f"a !shift {own}", "restart_online", "join stop 1", "wait 1", "data admin_restarted entity pt00000 Inventory",
              *moved("stop", "admin_restarted", ("Inventory", "equipment.head"))]
    if not stop_once:
        for label in ("admin_restarted", "stop_Inventory", "stop_equipment.head"):
            del expect[f"data:{label}"]
    # Peaceful: the mobs around the world's spawn would hit the players, which wears their helmets.
    return {"name": f"Flow: {plugin}", "plugins": [plugin], "drop": [r"chat\.type\.admin"],
            "properties": {"difficulty": "peaceful"},
            "steps": steps, "expect": expect}


FLOWS = [
    inventory_views("OpenInv", "openinv", "openender", item=0, helmet=36),
    inventory_views("InvSee++", "invsee", "endersee", item=9, helmet=39, stop_once=False),
    # A listener reads back what it just changed on an entity, itself and in a thread it waits for;
    # and what calls off the main thread that Paper refuses answer. What is left after a refusal
    # differs on purpose (scripts/flows-known.txt): the layer refuses before it changes anything.
    {"name": "Flow: Listener edits and async refusals", "plugins": [], "steps": [
        "con gamerule spawn_mobs false", "probe edits edits pt00000",
        "probe ready refuse_mobs pt00000", "wait 2", "probe before refused_left mobs", "probe started refuse", "await 15 refused ~ chest",
        "probe refused refused", "wait 1",
        "probe left_mobs refused_left mobs", "probe left_items refused_left items",
        "probe left_blocks refused_left blocks", "probe spawn_at refused_left spawn_at",
    ]},
    # spark's API as Paper bundles it, without the spark plugin: FakePlayerPlugin reads it when it
    # enables, then an admin spawns a bot.
    {"name": "Flow: FakePlayerPlugin bots", "plugins": ["FakePlayerPlugin"], "mask": NUMBERS, "steps": [
        "log enable (?i)error enabling|NoClassDefFoundError", "a /fpp spawn --name ScenBot", "wait 5", "chat spawn",
        "probe bot player ScenBot", "run list list",
        "con tp ScenBot 3.5 200 0.5", "wait 3", "probe moved player ScenBot",
        "con damage ScenBot 1 minecraft:player_attack by pt00000", "wait 3", "probe hit player ScenBot",
        "a /fpp despawn ScenBot", "wait 3", "chat despawn", "run left list",
    ]},
    # Bots that act in their own ServerPlayer.tick(), which the level calls: one walks to a player,
    # fights it, is hit, dies with its items and leaves (VexBot's default).
    {"name": "Flow: VexBot bots", "plugins": ["VexBot"], "mask": NUMBERS, "drop": [r"stats server"], "steps": [
        "log enable (?i)error enabling|NoClassDefFoundError|NoSuchMethodError|threw exception",
        "con fill -12 199 -12 20 199 20 stone", "con fill -12 200 -12 20 203 20 air",
        "con gamemode survival pt00001", "con tp pt00001 14.5 200 0.5",
        *VEXBOT_SPAWN, "probe watch bot ScenBot", "con give ScenBot diamond 3",
        "a /vexbot attack pt00001 ScenBot", "wait 12", "probe fought bot_result",
        "con damage ScenBot 4 minecraft:player_attack by pt00001", "wait 2",
        "con damage ScenBot 1000 minecraft:player_attack by pt00001", "wait 4", "probe died bot_result",
        "run left list", "log ticks (?i)threw exception|tick crashed",
    ]},
    # The items of such a bot: what it eats, throws, shoots and drops is gone once, and nothing
    # is there twice after it was removed (VexBot empties a bot that comes back) and after a restart.
    {"name": "Flow: VexBot bot items", "plugins": ["VexBot"], "mask": NUMBERS, "drop": [r"stats server"], "steps": [
        "con fill -12 199 -12 20 199 20 stone", "con fill -12 200 -12 20 203 20 air", "con tp pt00001 14.5 200 14.5",
        "con tp pt00000 -10.5 200 0.5", *VEXBOT_SPAWN, "probe watch bot ScenBot",
        "con give ScenBot golden_apple 5", "con give ScenBot snowball 5", "con give ScenBot bow",
        "con give ScenBot arrow 10", "con give ScenBot diamond 7", "con give ScenBot iron_helmet",
        "a /vexbot control ScenBot look 90 -20",
        "a /vexbot control ScenBot hotbar 1", "a /vexbot control ScenBot use continuous", "await 10 bot_result ~ GOLDEN_APPLE x4",
        "a /vexbot control ScenBot use stop", "wait 1", "probe ate bot_result",
        "a /vexbot control ScenBot hotbar 2", "a /vexbot control ScenBot use once", "wait 1", "probe threw bot_result",
        "a /vexbot control ScenBot hotbar 3", "a /vexbot control ScenBot use continuous", "wait 1",
        "a /vexbot control ScenBot use stop", "wait 1", "probe shot bot_result",
        "a /vexbot control ScenBot hotbar 5", "a /vexbot control ScenBot drop once", "wait 1", "probe drop bot_result",
        "a /vexbot kill ScenBot", "wait 2", *VEXBOT_SPAWN, "probe back bot_result",
        "restart", "probe again bot ScenBot", *VEXBOT_SPAWN, "probe restarted bot_result",
        "log ticks (?i)threw exception|tick crashed",
    ]},
    # Effects a command and a plugin give such a bot (VexBot: ServerPlayer.addEffect), its own
    # damage rule (hurtServer refuses snowballs), and a kick, which goes to its own connection.
    {"name": "Flow: VexBot bot rules", "plugins": ["VexBot"], "mask": NUMBERS, "drop": [r"stats server"], "steps": [
        "con fill -12 199 -12 60 199 20 stone", "con fill -12 200 -12 60 205 20 air",
        "con gamemode creative pt00001", "con tp pt00001 -10.5 200 -10.5",
        *VEXBOT_SPAWN,
        "probe watch bot ScenBot", "probe walk_plain bot_walk", 'await 20 bot_now ~ "walking": false', "probe plain bot_effects",
        "con effect give ScenBot speed 60 4", "con effect give ScenBot jump_boost 60 2",
        "wait 1", "probe walk_fast bot_walk", 'await 20 bot_now ~ "walking": false', "probe given bot_effects",
        "con effect clear ScenBot", "wait 1", "probe cleared bot_effects",
        "probe gave bot_effect STRENGTH 60 1", "wait 1", "probe direct bot_effects",
        "wait 4", r'await 20 bot_now ~ "effects": \[\]', "probe ended bot_effects",
        "con tp ScenBot 0.5 200 0.5", "wait 1", "probe before bot_hits",
        "con summon snowball 8 204 8 {NoGravity:1b}",
        "run refused damage ScenBot 3 minecraft:thrown by @e[type=snowball,limit=1]", "wait 2", "probe snowball bot_hits", "run taken damage ScenBot 3 minecraft:thrown", "wait 1", "probe thrown bot_hits",
        "con execute at ScenBot run summon arrow ~ ~4 ~ {Motion:[0.0,-1.0,0.0]}", "wait 2", "probe arrow bot_hits",
        "con give ScenBot diamond 7", "con give ScenBot iron_helmet", "wait 1", "probe filled bot_result",
        "con kick ScenBot bye", "wait 1", "run kicked list", "wait 6", "run later list", "probe kicked bot_result",
        *VEXBOT_SPAWN, "run back list", "probe back bot_result",
        "log ticks (?i)threw exception|tick crashed",
    ]},
    # The full setup wizard creates a new plot world; then a plot is claimed and built on.
    {"name": "Flow: PlotSquared setup wizard", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"],
     "mask": NUMBERS, "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], **PLOT_GAP,
     "expect": {"worlds": ["(?i)huhu"], "spawn": ["quartz_block"]}, "steps": [
        "a /plot setup", "wait 1", *(f"a /plot setup {answer}" for answer in PLOT_SETUP),
        "a /plot setup Huhu", "wait 30", "chat setup", "probe worlds worlds", "probe spawn blocks huhu -3 60 -3 3 66 3",
        "probe where world pt00000",
        "con mv tp pt00000 huhu", "con mv tp pt00001 huhu", "wait 5", "chat _tp",
        "a /plot auto", "wait 8", "probe auto player pt00000", "chat auto",
        "a /plot info", "wait 2", "chat info",
        "b /plot auto", "wait 8", "chat auto_b",
        "run plots plot list all",
        # At the next start Multiverse loads the plot world before PlotSquared checks its worlds:
        # PlotSquared reports no world it could not load and the plots stay.
        "restart", "probe restarted worlds", f"log restart_check {PLOT_WORLD_CHECK}",
        "con mv tp pt00000 huhu", "wait 5", "probe restarted_in world pt00000", "run replots plot list all",
    ]},
    # A plot world PlotSquared knows but Multiverse does not (left by an interrupted setup or an
    # admin's /mv remove): what both plugins report at the next start, and the admin's remedy, an
    # import of the world with PlotSquared's generator, that holds over a further restart.
    # (Paper's plot world is Vanilla terrain, see PLOT_GAP: its blocks are not compared.)
    {"name": "Flow: PlotSquared world unknown to Multiverse", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"],
     "mask": NUMBERS + [TASK_EXCEPTION], "drop": PLOT_DROP, "steps": [
        "a /plot setup", "wait 1", *(f"a /plot setup {answer}" for answer in PLOT_SETUP),
        "a /plot setup Huhu", "wait 30", "probe worlds worlds", "con mv tp pt00000 huhu", "wait 5", "a /plot auto", "wait 8",
        "con mv tp pt00000 world", "wait 3", "con mv remove Huhu", "wait 3", "probe removed worlds",
        "restart", "probe restarted worlds", f"log restart_check {PLOT_WORLD_CHECK}", "run unknown mv list",
        "con mv import Huhu normal -g PlotSquared", "wait 20", "probe imported worlds",
        "restart", "probe reimported worlds", f"log reimport_check {PLOT_WORLD_CHECK}",
        "run plots plot list all",
    ]},
    # A plot world Multiverse still lists but cannot load (an admin deleted its folder): what both
    # plugins report at the next start.
    {"name": "Flow: PlotSquared world folder deleted", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"],
     "mask": NUMBERS + [TASK_EXCEPTION], "drop": PLOT_DROP, "steps": [
        "a /plot setup", "wait 1", *(f"a /plot setup {answer}" for answer in PLOT_SETUP),
        "a /plot setup Huhu", "wait 30", "probe worlds worlds",
        "restart world/dimensions/minecraft/huhu", "wait 10", "probe restarted worlds",
        f"log restart_check {PLOT_WORLD_CHECK}|WORLD_FOLDER_INVALID", "run gone_list mv list",
    ]},
    # Worlds with and without a generator: created, visited, rejoined in, removed and deleted.
    {"name": "Flow: Multiverse worlds", "plugins": ["Multiverse-Core", "PlotSquared", "WorldEdit"],
     # Paper ignores the generator (see PLOT_GAP): its bot drowns in the Vanilla terrain of flowgen.
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+", r"[Dd]rown", r"player\.joined"], "steps": [
        "con mv create flowplain normal -s 7", "wait 25", "con mv create flowgen normal -s 7 -g PlotSquared", "wait 25",
        "probe worlds worlds", "run list mv list",
        "con mv tp pt00000 flowplain", "con mv tp pt00001 flowgen", "wait 5",
        "probe a_in world pt00000", "probe b_in world pt00001",
        # Joining again in a world of the plugin (where the players were).
        "rejoin", "wait 5", "probe a_rejoined world pt00000", "probe b_rejoined world pt00001", "chat rejoin",
        "a /mv tp world", "wait 3", "probe a_back world pt00000",
        "con mv remove flowplain", "wait 3", "probe removed worlds",
        "con mv config confirm-mode DISABLE_CONSOLE", "wait 1",
        # The world a player is still in is deleted: the player is moved out first.
        "con mv delete flowgen", "wait 8", "probe deleted worlds", "probe b_moved world pt00001",
        "files gone world/dimensions/minecraft", "run relist mv list", "chat mv",
    ]},
    # A world of Multiverse created and entered by a player while TAB updates the tab list.
    {"name": "Flow: Multiverse with TAB", "plugins": ["TAB", "Multiverse-Core"], "mask": NUMBERS + [r">>.*<<", r"\|\| .*"],
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], "steps": [
        "con mv create flowtab normal -s 7", "wait 30", "a /mv tp flowtab", "wait 5", "probe a_in world pt00000",
        "b /mv tp flowtab", "wait 5", "probe b_in world pt00001", "chat tp",
    ]},
    # A nether world of Multiverse entered by a player: where it lands (the nether's roof is no spot).
    {"name": "Flow: Multiverse nether world", "plugins": ["Multiverse-Core"],
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], "steps": [
        "con mv create flownether nether -s 7", "wait 30", "a /mv tp flownether", "wait 5", "probe a_in player pt00000",
        "chat tp",
    ]},
    # A random teleport in the default world and in a world of Multiverse.
    {"name": "Flow: Random teleport", "plugins": ["RandomTeleport", "Multiverse-Core"],
     "mask": NUMBERS + [r"Teleported to [-#, ]+"],
     # Its countdown (an action bar and a title each second): how many is timing.
     "drop": [r"^actionbar: \d+s │", r"^title: \d+s$"], "steps": [
        # Finding a spot loads chunks: on a busy machine it takes longer than the countdown.
        "a /rtp", "wait 20", "chat rtp", "probe a_world world pt00000",
        "run a_far execute if entity @a[name=pt00000,distance=40..]",
        "b /rtp", "wait 20", "chat rtp_b",
        "con mv create flowrtp normal -s 7", "wait 25", "con mv tp pt00000 flowrtp", "wait 3",
        "a /rtp", "wait 20", "chat rtp_world", "probe a_world2 world pt00000",
    ]},
    # An NPC created where an admin stands in a world of Multiverse, seen after a rejoin.
    {"name": "Flow: FancyNpcs", "plugins": ["FancyNpcs", "Multiverse-Core"], "steps": [
        "con mv create flownpc normal -s 7", "wait 25", "con mv tp pt00000 flownpc", "con mv tp pt00001 flownpc", "wait 3",
        "a /npc create flowguide", "wait 2", "a /npc list", "a /npc info flowguide", "wait 2", "chat create",
        "rejoin", "wait 3", "a !players", "b !players", "wait 1", "chat rejoined",
        "a /npc remove flowguide", "wait 1", "a /npc list", "chat removed",
    ]},
    # A player builds and breaks; an admin inspects the blocks, looks the changes up, rolls them back
    # and restores them.
    {"name": "Flow: CoreProtect", "plugins": ["CoreProtect"], "mask": NUMBERS,
     "reference_gap": "CoreProtect 25.0 disables itself on Minecraft 26.4 (not supported)",
     "expect": {"built": ['"minecraft:oak_planks": 2'], "rolled_back": ['"minecraft:air": 3'],
                "restored": ['"minecraft:oak_planks": 2'], "chat:inspect": ["placed oak_planks"]}, "steps": [
        "con setblock 4 200 -2 stone", "wait 1",
        "con item replace entity pt00001 hotbar.0 with oak_planks 16", "b !slot 0",
        "b !use 2 199 2 1", "b !use 3 199 2 1", "b !dig 4 200 -2", "wait 6",
        "probe built blocks world 2 200 2 4 200 2",
        "a /co inspect", "wait 1", "a !use 2 200 2 1", "wait 2", "a !dig 3 200 2", "wait 2", "a /co inspect", "chat inspect",
        "a /co lookup u:pt00001 t:1h", "wait 4", "chat lookup",
        "a /co rollback u:pt00001 t:1h r:20", "wait 8", "probe rolled_back blocks world 2 200 2 4 200 2",
        "probe stone blocks world 4 200 -2 4 200 -2", "chat rollback",
        "a /co restore u:pt00001 t:1h r:20", "wait 8", "probe restored blocks world 2 200 2 4 200 2", "chat restore",
    ]},
    # A player builds, breaks, opens a chest, kills a mob and dies; an admin looks each up and rolls
    # the blocks back. Prism reads the NBT of every dead mob through NBT-API (getHandle of an entity
    # made with World.createEntity).
    {"name": "Flow: Prism", "plugins": ["Prism", "NBT-API"], "mask": NUMBERS,
     "expect": {"built": ['"minecraft:oak_planks": 2'], "rolled_back": ['"minecraft:air": 3'],
                "chat:placed": ["kill_a_mob"], "chat:mobs": ["husk", "pillager", "piglin"],
                "data:villager": ["minecraft:desert", "minecraft:librarian"]}, "steps": [
        "con setblock 4 200 -2 stone", "con setblock 6 200 2 chest[facing=west]", "wait 1",
        "con item replace entity pt00001 hotbar.0 with oak_planks 16", "b !slot 0",
        "b !use 2 199 2 1", "b !use 3 199 2 1", "b !dig 4 200 -2", "wait 2",
        "b !use 6 200 2 1", "wait 1", "b !close",
        # The hit does less than 1 damage through the armour. A zombie would burn in the sun.
        "con summon husk 6 200 -2 {NoAI:1b,Health:0.1f}", "con summon cow 2 200 -2 {NoAI:1b}", "wait 2",
        "b !attack {eid:world 6 200 -2 2 HUSK}", "wait 2", "con kill @e[type=cow]", "wait 2",
        # Prism reads the inventory of every dying mob that has one.
        "con summon pillager 2 200 -2 {NoAI:1b,Inventory:[{id:arrow,count:3}]}",
        "con summon piglin 4 200 -2 {NoAI:1b,IsImmuneToZombification:1b,Inventory:[{id:gold_ingot,count:3}]}",
        "wait 1", "con kill @e[type=pillager]", "con kill @e[type=piglin]", "wait 2",
        "con gamemode survival pt00001", "con kill pt00001", "wait 6",
        "probe built blocks world 2 200 2 4 200 2",
        "a /pr l a:block-place r:30", "wait 4", "chat placed", "a /pr l a:block-break r:30", "wait 4", "chat broken",
        "a /pr l a:inventory-open r:30", "wait 4", "chat opened", "a /pr l a:entity-death r:30", "wait 4", "chat mobs",
        "a /pr l a:player-death r:30", "wait 4", "chat died",
        "a /pr rb a:block-place r:30", "wait 8", "probe rolled_back blocks world 2 200 2 4 200 2", "chat rollback",
        # A dead mob comes back with its data and its UUID, once however often its death is rolled back.
        # Prism does not store the villager's type, as a new one has it too; the one it spawns gets its biome's.
        "con fillbiome -8 192 -12 12 208 8 minecraft:desert",
        "con summon villager 2 200 -2 {NoAI:1b,Tags:[back],VillagerData:{level:3,profession:librarian,type:plains},Inventory:[{id:bread,count:3}]}",
        "con summon cow 4 200 -2 {NoAI:1b,Tags:[back]}", "wait 1",
        "con kill @e[tag=back]", "wait 3",
        "a /pr rb a:entity-death e:villager r:30", "wait 6", "run back execute if entity @e[type=villager]",
        "data villager entity @e[type=villager,limit=1] VillagerData",
        "a /pr rb a:entity-death e:villager r:30", "wait 6", "run twice execute if entity @e[type=villager]",
        "a /pr rb a:entity-death r:30", "wait 6", "run mobs execute if entity @e[type=!player,type=!item]", "chat mobs_back",
        "log failed Could not spawn|modification error",
    ]},
    # Sneaking, sprinting, game mode changes, creative flight, teleports and a rejoin with GrimAC
    # watching: it may flag no check Paper's GrimAC does not flag (the load bot's moves carry no
    # input and no physics, so walks and jumps are left out: both sides flag those).
    {"name": "Flow: GrimAC movement", "plugins": ["GrimAC"], "mask": NUMBERS, "steps": [
        "con gamemode survival @a", "wait 3", "b !sneak", "wait 2", "b !unsneak", "b !sprint", "wait 2", "b !unsprint",
        "con tp pt00001 5.5 200 2.5", "wait 2", "con tp pt00001 3.5 200 0.5", "wait 2",
        "con gamemode creative @a", "wait 1", "movement spread:6", "wait 6", "movement still",
        "con tp @a 0.5 200 0.5", "wait 3", "con tp pt00001 3.5 200 0.5", "con gamemode survival @a", "wait 3",
        "rejoin", "wait 5", "b !sneak", "wait 1", "b !unsneak", "wait 3", "chat moved",
    ]},
    # TAB with LuckPerms' groups and both default configs: prefixes, list names and the order every
    # player's client shows (its own row included) follow each group change of players online, a
    # parent that expires, a rejoin, a world change, a respawn and a reload.
    {"name": "Flow: TAB with LuckPerms", "plugins": ["TAB", "LuckPerms", "local:clientviews"], "bots": 3,
     # Pings, animated texts and the order of the console's messages are timing.
     "drop": [r"^system: ", r"^tablist:", r"view: got ", r"score TAB-PlayerList"],
     "expect": {"tablist:stayed": [r"tab 1 pt00002 shown='\[Member\]pt00002'"],
                "tablist:relogged": [r"tab 2 pt00002 shown='\[Vip\+\]pt00002'"]}, "steps": [
        "con lp creategroup admin", "con lp creategroup vip", "wait 1",
        "con lp group admin setweight 100", "con lp group vip setweight 50",
        "con lp group admin meta setprefix 100 [Admin]", "con lp group vip meta setprefix 50 [Vip]",
        "con lp group default meta setprefix 1 [Member]", "wait 3", "tablist groups",
        "con lp user pt00002 parent set admin", "con lp user pt00001 parent set vip", "wait 3", "tablist set",
        # The heavier group stays the primary one of a player who only gets another parent.
        "con lp user pt00002 parent add default", "wait 3", "tablist added_default",
        "con lp user pt00002 parent set default", "wait 3", "tablist set_default",
        "con lp user pt00000 parent add admin", "wait 3", "tablist added",
        "con lp user pt00000 parent remove admin", "wait 3", "tablist removed",
        "con lp group vip meta setprefix 50 [Vip+]", "wait 3", "tablist prefix",
        "con lp user pt00000 parent addtemp admin 8s", "wait 3", "tablist temporary",
        "wait 12", "tablist expired",
        "con lp user pt00002 parent set admin", "rejoin", "wait 5", "tablist rejoined",
        "con execute in minecraft:the_nether run tp pt00001 0.5 200 0.5", "con kill pt00000", "wait 5", "tablist moved",
        "a /lp user pt00000 parent set vip", "wait 3", "a /lp user pt00000 parent set default", "wait 3", "tablist own",
        # The two players who joined first leave: the one who stays still gets TAB's packets.
        "con kick pt00000", "con kick pt00001", "wait 4", "con lp user pt00002 parent set default", "wait 3",
        "tablist stayed", "rejoin", "wait 5", "con lp user pt00002 parent set admin", "wait 3", "tablist back",
        "relogin", "wait 5", "con lp user pt00002 parent set vip", "wait 3", "tablist relogged",
        "con tab reload", "wait 5", "tablist reloaded", "view teams",
        # TAB's teams win over one of the main scoreboard and over those of a player's own scoreboard.
        "con team add red", "con team modify red prefix \"[Red]\"", "con team join red pt00001", "wait 2", "tablist server_team",
        "con clientviews board", "wait 3", "tablist own_board", "view own_board_teams",
    ]},
    # What plugins do in their join listener (examples/clientviews): the player list goes out only after
    # it, and a client leaves out a player shown before its entry. Commands, teleports, hiding, list
    # names, a menu and a kick; guests that are new and guests that come back beside the others.
    {"name": "Flow: Join listeners", "plugins": ["local:clientviews"], "bots": 2,
     "drop": [r"^system: ", r"^tablist:", r"view: got "],
     "expect": {**{f"players:{step}": [r'"pt00000": \[[^]]*view: player Jo00000'] for step in ("command", "give", "teleport")},
                "skins:skins_skin": [r'"pt00000": \[[^]]*skin Jo00000 http']},
     "steps": [step for what in ("none", "command", "give", "teleport", "nether", "hide", "hideshow", "name", "menu", "skin")
               for step in (f"con cv join:{what}", "join Jo 2", "wait 3", f"tablist list_{what}", f"players {what}",
                            f"skins skins_{what}", f"view view_{what}", "con execute in minecraft:overworld run tp @a[name=!pt00000,name=!pt00001] 0.5 200 2.5",
                            "wait 2", f"players {what}_near", "leave Jo", "wait 2", f"tablist left_{what}")]
     + ["con cv join:kick", "guests Jo 1", "wait 4", "chat kicked", "tablist list_kicked", "players kicked"]},
    # TAB's order of the player list with its default sorting (groups, then names, upper case first):
    # groups with and without a prefix, one missing from TAB's list (its players come last), players
    # joining at once, a group change online, a rejoin, world changes and a reload.
    {"name": "Flow: TAB sorting", "plugins": ["TAB", "LuckPerms"], "bots": 3,
     "drop": [r"^system: ", r"^tablist:", r"view: got ", r"score TAB-PlayerList"],
     "expect": {"tablist:unlisted": [r"tab 1 pt00001 .*", r"tab 7 Zed00000 shown='\[T\]Zed00000'"]}, "steps": [
        "tablist first",
        "con lp creategroup admin", "con lp creategroup vip", "con lp creategroup tech", "wait 1",
        "con lp group admin setweight 100", "con lp group tech setweight 80", "con lp group vip setweight 50",
        "con lp group admin meta setprefix 100 [Admin]", "con lp group tech meta setprefix 80 [T]", "wait 2",
        "con lp user pt00001 parent set admin", "con lp user pt00002 parent set vip", "wait 3", "tablist groups",
        "join Zed 2", "join Al 2", "wait 4", "tablist joined",
        "con lp user Zed00000 parent set tech", "wait 3", "tablist unlisted",
        "leave Zed", "wait 2", "tablist left", "join Zed 2", "wait 4", "tablist back",
        "rejoin", "wait 5", "tablist rejoined",
        "con lp user pt00001 parent set default", "con lp user Al00001 parent set admin", "wait 3", "tablist changed",
        "con execute in minecraft:the_nether run tp Al00001 0.5 200 0.5", "con execute in minecraft:the_end run tp Zed00001 0.5 200 0.5",
        "wait 4", "tablist worlds", "con execute in minecraft:overworld run tp Al00001 0.5 200 0.5", "wait 4", "tablist world_back",
        "con gamemode spectator pt00002", "wait 2", "tablist spectator", "con gamemode creative pt00002", "wait 2",
        "con tab reload", "wait 5", "tablist reloaded",
        # The dragon's bar comes once the End's chunks around it are loaded.
        "await 60 dragon_bar ~ Zed00001", "view reloaded_teams",
    ]},
    # The same with other settings of TAB's sorting, each after a reload: the missing group listed,
    # names without case, names from Z to A, and TAB's teams switched off and on again. Without its
    # teams the prefixes show only where TAB's list names reached the client, also one that just joined.
    {"name": "Flow: TAB sorting settings", "plugins": ["TAB", "LuckPerms"], "bots": 3,
     "drop": [r"^system: ", r"^tablist:", r"view: got ", r"score TAB-PlayerList"],
     "expect": {"tablist:teams_off_joined": [r"tab 6 Zed00000 shown='\[T\]Zed00000' order=0 team=",
                                              r"tab 7 Zed00001 shown='\[M\]Zed00001' order=0 team="]}, "steps": [
        "con lp creategroup tech", "con lp group default meta setprefix 1 [M]", "wait 1", "con lp group tech meta setprefix 80 [T]", "join Zed 2", "join Al 2", "wait 3",
        "con lp user Zed00000 parent set tech", "wait 3", "tablist unlisted",
        "edit plugins/TAB/config.yml builder,vip,default => builder,vip,default,tech", "con tab reload", "wait 5", "tablist listed",
        "edit plugins/TAB/config.yml case-sensitive-sorting: true => case-sensitive-sorting: false", "con tab reload", "wait 5",
        "tablist ignore_case",
        "edit plugins/TAB/config.yml PLACEHOLDER_A_TO_Z:%player% => PLACEHOLDER_Z_TO_A:%player%", "con tab reload", "wait 5",
        "tablist reversed",
        "edit plugins/TAB/config.yml scoreboard-teams:\n  enabled: true => scoreboard-teams:\n  enabled: false", "con tab reload", "wait 5",
        "tablist teams_off", "leave Zed", "join Zed 2", "wait 4", "tablist teams_off_joined",
        "rejoin", "wait 5", "tablist teams_off_rejoined", "con lp user pt00002 parent set tech", "wait 3", "tablist teams_off_changed",
        "edit plugins/TAB/config.yml scoreboard-teams:\n  enabled: false => scoreboard-teams:\n  enabled: true", "con tab reload", "wait 5",
        "tablist teams_on", "con lp user pt00000 parent set vip", "rejoin", "wait 5", "tablist end", "view end_teams",
    ]},
    # TAB's tab list header and footer and its list names after a reload and a rejoin.
    # Whether a join message comes before or after the next tab list update is timing.
    {"name": "Flow: TAB", "plugins": ["TAB"], "mask": NUMBERS + [r">>.*<<", r"\|\| .*"], "drop": [r"player\.joined"],
     "steps": [
        "con tab reload", "wait 5", "chat tab", "probe list player pt00000", "rejoin", "wait 5", "chat rejoined",
        "probe relist player pt00001",
    ]},
    # Clicks on mobs and players of the player plugins: a mob picked up and placed again, a villager
    # into a bucket, an armor stand placed, a player patted.
    {"name": "Flow: Mob and player clicks", "plugins": ["ClickMobs", "VillagerInABukkit", "armor-stand-arms", "PatPat"],
     "steps": [
        "con summon pig 2 200 -2 {NoAI:1b}", "con summon villager 6 200 -2 {NoAI:1b}", "wait 2",
        "con gamemode survival pt00001", "b !sneak", "wait 1",
        "b !interact {eid:world 2 200 -2 2 PIG} sneak", "wait 2", "probe pig entities world 2 200 -2 2", "probe b_inv player pt00001",
        # ClickMobs spawns the mob in its BlockPlaceEvent and teleports it at once: one pig, one head used.
        "b !unsneak", "b !use 2 199 -2 1", "wait 2", "probe placed entities world 2 200 -2 2",
        "probe b_placed player pt00001", "chat place", "con item replace entity pt00001 weapon.mainhand with bucket", "wait 1",
        "b !interact {eid:world 6 200 -2 2 VILLAGER}", "wait 2", "probe villager entities world 6 200 -2 2",
        "probe b_inv2 player pt00001",
        "con item replace entity pt00000 weapon.mainhand with armor_stand", "a !use 0 199 -2 1", "wait 2",
        "run stand data get entity @e[type=armor_stand,limit=1,sort=nearest,x=0,y=200,z=-2] ShowArms",
        "con item replace entity pt00000 weapon.mainhand with air", "a !sneak",
        "a !interact {eid:world 3.5 200 0.5 2 pt00001} sneak", "wait 1", "a !unsneak", "chat clicks",
    ]},
    # What every player does: chat and commands, a chest, hitting a mob, damage, death and respawn,
    # a nether portal there and back, other dimensions, quitting and joining again.
    # When an advancement's message comes (a diamond taken from the chest) is timing.
    {"name": "Flow: Everyday interactions", "plugins": [], "mask": NUMBERS, "drop": [r"chat\.type\.advancement"], "steps": [
        "a hello everyone", "b /me waves", "b /msg pt00000 hi there", "a /give pt00001 bread 3", "wait 1", "chat talk",
        "con setblock 2 200 -2 chest[facing=south]", "con item replace block 2 200 -2 container.0 with diamond 5",
        "con item replace block 2 200 -2 container.1 with oak_log 7", "wait 1",
        "b !use 2 200 -2 1", "wait 1", "b !shift 0", "b !click 1", "b !click 40", "b !close", "wait 1",
        "probe b_inv player pt00001", "run chest data get block 2 200 -2 Items",
        "con summon zombie 6 200 -2 {NoAI:1b}", "con gamemode survival pt00001", "wait 1",
        "b !attack {eid:world 6 200 -2 2 ZOMBIE}", "wait 1", "b !attack {eid:world 6 200 -2 2 ZOMBIE}", "wait 1",
        "run zombie data get entity @e[type=zombie,limit=1,sort=nearest,x=6,y=200,z=-2] Health",
        # The health after it is timing (natural regeneration): what the command reports.
        "run hurt damage pt00001 5 minecraft:generic",
        "con spawnpoint pt00001 3 200 0", "con kill pt00001", "wait 4",
        # Where exactly a player respawns around the world spawn is random: whether at its spawn point.
        "run respawned execute if entity @a[name=pt00001,x=3,y=200,z=0,distance=..2]", "chat death",
        "con fill -4 200 -3 -1 204 -3 obsidian", "con fill -3 201 -3 -2 203 -3 air", "con setblock -3 201 -3 fire",
        "wait 1", "probe portal blocks world -3 201 -3 -2 203 -3",
        "con tp pt00000 -2.0 201 -2.5", "await 20 world pt00000 ~ nether", "probe a_nether world pt00000",
        "con execute in minecraft:overworld run tp pt00000 0.5 200 0.5", 'await 20 world pt00000 ~ "world"',
        "probe a_back world pt00000",
        "con execute in minecraft:the_end run tp pt00001 0.5 100 0.5", "wait 3", "probe b_end world pt00001",
        "rejoin", "wait 3", "probe b_rejoined world pt00001", "chat rejoin",
        "con execute in minecraft:overworld run tp pt00001 3.5 200 0.5", "wait 2", "probe b_back world pt00001",
    ]},
    # The whole plugin set on one server: a join in a world of Multiverse, a random teleport, an NPC,
    # a plot, then a new plot world through the setup wizard (the flow that hung a server).
    {"name": "Flow: Plugin set", "plugins": PLUGIN_SET, "mask": NUMBERS,
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+", r"third-party launchers"],
     "no_reference": "FastAsyncWorldEdit 2.16.3 stops Paper 26.4.1 at its start (see FastAsyncWorldEdit)",
     "expect": {"worlds": ["(?i)huhu"], "spawn": ["quartz_block"]}, "steps": [
        "con mv create flowset normal -s 7", "wait 25", "con mv tp pt00000 flowset", "con mv tp pt00001 flowset",
        "wait 3", "rejoin", "wait 5", "chat join",
        "a /rtp", "wait 8", "chat rtp", "a /npc create flowguide", "wait 2", "chat npc",
        "a /sethome flowhome", "wait 1", "chat home",
        "a /plot setup", "wait 1", *(f"a /plot setup {answer}" for answer in PLOT_SETUP),
        "a /plot setup Huhu", "wait 30", "chat setup", "probe worlds worlds", "probe spawn blocks huhu -3 60 -3 3 66 3",
        "con mv tp pt00000 huhu", "wait 5", "a /plot auto", "wait 8", "chat auto",
        "con gamemode survival pt00001", "b !sneak", "wait 2", "b !unsneak", "chat end",
    ]},
    # The skin menu: its start page, the recommended skins, the next page and back, and a skin picked there.
    # Each server fetches its own list of recommended skins: which one is first is no difference.
    {"name": "Flow: SkinsRestorer menu", "plugins": ["SkinsRestorer"], "deviations": {
        "picked": {"why": "another first skin in the list", "expect": [r"^\"http://textures\.minecraft\.net/texture/[0-9a-f]+\"$"]}},
     "steps": [
        "wait 5", "a /skin menu", "wait 4", "chat start", "a !click 20 0", "wait 5", "chat skins",
        "a !click 50 0", "wait 5", "chat next", "a !click 48 0", "wait 5", "chat previous",
        "a !click 0 0", "wait 6", "probe picked skin pt00000", "chat picked",
        "b /skins", "wait 4", "b !click 24 0", "wait 4", "chat favourites", "b !click 48 0", "wait 4", "chat back",
    ]},
    # HuskSync (Redis and MariaDB) saves a player's data when they leave and applies it when they
    # join again: inventory, ender chest, level, effects, maximum health, and their persistent data
    # through NBT-API (cleared, then the saved compound merged into it).
    # A player's data comes from its thread: whether before or after the next player joins is timing.
    {"name": "Flow: HuskSync", "plugins": ["HuskSync"], "services": ["redis", "mariadb"], "mask": NUMBERS,
     "apart": [r"^actionbar: .*Data synchronized"],
     "files": {"plugins/HuskSync/config.yml": HUSKSYNC_CONFIG},
     "expect": {"synced": ['"number": 42', r'kept \\"quoted', '"nested": "1.5 inner"', '"ender": "minecraft:emerald 3"',
                           '"level": 7', "minecraft:speed 1", '"max_health": 30'],
                "state": ["DIAMOND x5"], "seen": ["1 world during", "1 world later", "3 quit during", "3 quit later"],
                "stored": ['"number": 42', '"ender": "minecraft:emerald 3"', '"level": 10'], "data:kept": ["gold_ingot"],
                "kicked": ['"level": 10', '"ender": "minecraft:emerald 3"'], "data:kicked": ["diamond", "gold_ingot"],
                "data:kicked_menu": ["gold_ingot"],
                "data:kicked_chest": ["diamond"]},
     "steps": [
        "wait 3", "probe set player_data_set pt00001", "probe other player_data_set pt00000",
        "probe watch player_data_watch pt00001",
        "con give pt00001 diamond 5", "con item replace entity pt00001 enderchest.0 with emerald 3",
        "con xp add pt00001 7 levels", "con effect give pt00001 minecraft:speed 600 1",
        "con attribute pt00001 minecraft:max_health base set 30",
        "con advancement grant pt00001 only minecraft:story/mine_stone", "wait 2",
        # The save of the world makes HuskSync save the players online on its own thread.
        "con save-all", "wait 3",
        # Creative mode's reach is an attribute modifier (#2121).
        "con gamemode creative pt00001", "wait 1",
        "con execute in minecraft:the_nether run tp pt00001 0.5 200 0.5", "wait 2",
        "con gamemode survival pt00001", "wait 1",
        "con execute in minecraft:overworld run tp pt00001 3.5 200 0.5", "wait 2",
        "rejoin", "wait 8", "probe seen player_data_seen pt00001", "probe synced player_data pt00001", "probe state player pt00001",
        "rejoin", "wait 8", "probe again player_data pt00001", "chat sync",
        # A kicked player, first with nothing open, then with a chest open it has just put its diamonds into: they
        # are in the chest only.
        "con give pt00001 gold_ingot 4", "con xp add pt00001 3 levels", "wait 1", "con kick pt00001", "wait 4",
        "rejoin", "wait 8", "probe kicked player_data pt00001", "data kicked entity pt00001 Inventory",
        "con setblock 2 200 2 chest", "con tp pt00001 2.5 200 0.5", "wait 2", "b !use 2 200 2 1", "wait 1", "b !click 54",
        "wait 0.5", "b !click 0", "wait 1", "con kick pt00001", "wait 4", "rejoin", "wait 8", "probe kicked_menu player_data pt00001",
        "data kicked_menu entity pt00001 Inventory", "data kicked_chest block 2 200 2",
        # The players leave as the server stops, and only HuskSync still has their data.
        "restart world/players", "wait 8", "probe stored player_data pt00001", "probe stored_other player_data pt00000",
        "data kept entity pt00001 Inventory",
        "log failed Failed to (save|apply|load)|not possible in this phase|NbtApiException",
    ]},
] + [s for s in SCENARIOS if s["name"] in (
    "FastAsyncWorldEdit", "SkinsRestorer", "Emotecraft", "InvSee++", "SetHome", "FancyNpcs", "GrimAC",
    "CoreProtect", "Multiverse-Core", "PlotSquared", "Simple Voice Chat talking")]
