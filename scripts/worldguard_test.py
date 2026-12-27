# SPDX-License-Identifier: Apache-2.0
"""Runs examples/worldguard on a server (scripts/worldguard-test.sh).

For each action the Java plugin logs WorldGuard's own answer ("worldguard <key> <0|1>") and the
native one the answer of the server's protection contract ("bridge <key> <0|1>"). WorldGuard's must
be those of EXPECTED, measured on Paper, and the contract's the same. Then a player rides a horse and
a boat at a region with the flag "entry: deny", which neither may enter.
"""

import argparse
import hashlib
import os
import re
import shutil
import sys
import time
import uuid

import plugin_test as pt

ATTACKER, TARGET, *LEAVING = "pt00000", "pt00001", "pt00002", "pt00003"
REGIONS = ["none", "member", "foreign", "allow", "deny"]
# Those with flags about entities, and which entities a player may hurt where.
ENTITY_REGIONS = [*REGIONS, "animals", "spared", "open", "closed", "used"]
BUILD = {"none", "member", "deny", "spared", "open"}
ENTITIES = {
    **dict.fromkeys(("zombie", "slime", "ghast", "shulker", "bat"), set(ENTITY_REGIONS)),
    **dict.fromkeys(("cow", "wolf", "villager", "iron_golem", "squid", "happy_ghast"), BUILD - {"spared"} | {"animals"}),
    **dict.fromkeys(("allay", "armor_stand", "item_frame", "end_crystal"), BUILD),
    **dict.fromkeys(("minecart", "chest_minecart", "oak_boat", "item", "interaction"), BUILD | {"used"}),
}


def expected():
    """WorldGuard's answers on Paper: key to 0 or 1."""
    out = {}
    for phase in ("player", "operator", "deopped"):
        for at in REGIONS:
            # An operator may build everywhere; hitting other players has no bypass.
            out[f"{phase}/break/{at}"] = int(phase == "operator" or at in ("none", "member", "deny"))
            out[f"{phase}/self/{at}"] = 1
            for to in REGIONS:
                # Not from or into denied PvP, nor into a region of others that does not allow it.
                out[f"{phase}/pvp/{at}/{to}"] = int(at != "deny" and to in ("none", "member", "allow"))
        for kind, regions_of in ENTITIES.items():
            for at in ENTITY_REGIONS:
                out[f"{phase}/{kind}/{at}"] = int(phase == "operator" or at in regions_of)
    # The arrow of a player who left counts as that player's, from where the player left.
    for to in REGIONS:
        out[f"left/pvp/none/{to}"] = out[f"player/pvp/none/{to}"]
        out[f"left/pvp/deny/{to}"] = 0
    for kind, regions_of in ENTITIES.items():
        for at in ENTITY_REGIONS:
            out[f"left/{kind}/{at}"] = int(at in regions_of)
    return out


def offline_id(name):
    return uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{name}".encode()).digest(), version=3)


def regions():
    """WorldGuard's regions.yml: the columns are those of WorldGuardAnswersPlugin."""
    ours = "{unique-ids: [%s]}" % ", ".join(str(offline_id(name)) for name in (ATTACKER, TARGET, *LEAVING))
    theirs = "{unique-ids: [%s]}" % offline_id("somebody")
    text = "regions:\n"
    for name, x, members, flags in (("member", 20, ours, "{}"), ("foreign", 40, theirs, "{}"),
                                    ("allow", 60, theirs, "{pvp: allow}"), ("deny", 80, ours, "{pvp: deny}"),
                                    ("animals", 100, theirs, "{damage-animals: allow, mob-damage: deny}"),
                                    ("spared", 120, ours, "{damage-animals: deny, mob-damage: deny}"),
                                    ("open", 140, theirs, "{build: allow}"),
                                    ("closed", 160, ours, "{build: deny}"),
                                    ("used", 180, theirs, "{interact: allow, vehicle-destroy: allow}"),
                                    ("entry", 200, theirs, "{entry: deny}")):
        text += (f"    {name}:\n        type: cuboid\n        priority: 0\n        min: {{x: {x}, y: -64, z: 0}}\n"
                 f"        max: {{x: {x + 9}, y: 100, z: 19}}\n        owners: {{}}\n        members: {members}\n"
                 f"        flags: {flags}\n")
    return text


def ints(id):
    return "[I;%s]" % ",".join(str((id.int >> shift & 0xffffffff ^ 0x80000000) - 0x80000000) for shift in (96, 64, 32, 0))


# Where a zombie and a cow in the region of others are hit, by a command and by an arrow in the
# world's own step: the native plugin asks in the middle of each event ("event/<x>/<z>"), and once
# by a command of the console.
HITS = {"event/42/13": 1, "event/46/13": 0, "event/42/17": 1, "event/46/17": 0,
        "console/zombie": 1, "console/cow": 0}


def hits(server):
    """The hits and questions of HITS."""
    attacker = offline_id(ATTACKER)
    for x, kind in ((42, "zombie"), (46, "cow")):
        server.send(f"summon {kind} {x}.5 -60 17.5 {{NoAI:1b}}")
        server.send(f"summon arrow {x}.5 -56 17.5 {{Owner:{ints(attacker)},Motion:[0d,-1d,0d]}}")
        entity = uuid.uuid4()
        server.send(f"summon {kind} {x}.5 -60 13.5 {{NoAI:1b,UUID:{ints(entity)}}}")
        server.send(f"protectionask console/{kind} 4 {x} -60 13 {attacker.hex} {entity.hex}")
        server.send(f"damage {entity} 1 minecraft:player_attack by {ATTACKER}")
    time.sleep(2)


def riders(server, bot):
    """A player who steers a mount or a boat into the region that lets nobody in: what is wrong."""
    problems = []
    server.send(f"gamemode survival {ATTACKER}")
    server.send("difficulty peaceful")
    for kind, data in (("horse", "Tame:1b,NoAI:1b,equipment:{saddle:{id:saddle}}"), ("oak_boat", "")):
        before = len(server.text())
        server.send(f"tp {ATTACKER} 196.5 -60 5.5")
        time.sleep(1.5)
        server.send(f"summon {kind} 197.5 -60 5.5 {{Tags:[ridden],{data}}}")
        time.sleep(0.5)
        server.send(f"ride {ATTACKER} mount @e[tag=ridden,limit=1]")
        time.sleep(1.5)
        for x in (198, 198.8, 199.6, 200.4, 201.2):
            bot.send(f"say @{ATTACKER} !steer {x} -60 5.5 -90")
            time.sleep(0.4)
            if x == 199.6:
                server.send("data get entity @e[tag=ridden,limit=1] Pos")
        time.sleep(1.5)
        server.send(f"data get entity {ATTACKER} Pos")
        server.send("data get entity @e[tag=ridden,limit=1] Pos")
        server.send("kill @e[tag=ridden]")
        time.sleep(0.5)
        places = [float(x) for x in re.findall(r"entity data: \[(-?[\d.]+)d, ", server.text()[before:])]
        print(f"{kind}: at x {places} (before the region, then player and vehicle)")
        if len(places) != 3 or places[0] < 199:
            problems.append(f"{kind}: did not come to the region's border")
        elif max(places) >= 200:
            problems.append(f"{kind}: entered the region")
    return problems


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--jar", action="append", required=True, help="a plugin of the test (WorldGuard, WorldEdit)")
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugins")
    ap.add_argument("--port", type=int, default=30890)
    ap.add_argument("--paper", action="store_true", help="the server is Paper")
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    plugins = os.path.join(work, "plugins")
    world = os.path.join(plugins, "WorldGuard", "worlds", "world")
    os.makedirs(world)
    shutil.copy2(os.path.join(args.out, "WorldGuardAnswers.jar"), plugins)
    for jar in args.jar:
        shutil.copy2(jar, plugins)
    if not args.paper:
        shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
        shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "protection-asker"))
    for path, text in ((os.path.join(world, "regions.yml"), regions()),
                       (os.path.join(work, "server.properties"),
                        pt.PROPERTIES.format(port=args.port) + "level-type=minecraft\\:flat\nwhite-list=false\n"),
                       (os.path.join(work, "eula.txt"), "eula=true\n")):
        with open(path, "w") as fh:
            fh.write(text)

    problems = []
    server = pt.Server(args.server, work, args.port)
    bot = None
    try:
        if not server.wait_for(r"Done \(|For help, type", 300):
            sys.exit(f"the server did not start ({server.logpath})")
        bot = pt.Bot(args.loadbot, args.port, os.path.join(work, "bot.log"))
        bot.send("movement still")
        bot.send("target 4")
        for name in (ATTACKER, TARGET, *LEAVING):
            if not server.wait_for(rf"{name}\S* logged in with entity id", 60):
                sys.exit(f"{name} did not join ({server.logpath})")
        for commands, phase, players in (((), "player", (ATTACKER, TARGET)),
                                         ((f"op {ATTACKER}",), "operator", (ATTACKER, TARGET)),
                                         ((f"deop {ATTACKER}",), "deopped", (ATTACKER, TARGET)),
                                         ((), "leaving", LEAVING),
                                         ([f"ban {name}" for name in LEAVING], "left", (ATTACKER, TARGET))):
            for command in commands:
                server.send(command)
            # WorldGuard makes a player's session within a second and keeps a bypass for two.
            time.sleep(3)
            server.send(f"worldguardanswers {phase} {' '.join(players)}" + ("" if args.paper else " bridge"))
            if not server.wait_for(rf"done: {phase}", 60):
                problems.append(f"phase {phase} did not end")
        if not args.paper:
            hits(server)
        problems += riders(server, bot)
    finally:
        if bot is not None:
            bot.quit()
        server.stop()
    text = server.text()
    for source in ("worldguard",) if args.paper else ("worldguard", "bridge"):
        answers = {key: int(value) for key, value in re.findall(rf"\b{source} (\S+/\S+) (-?\d+)", text)}
        wanted = expected() | (HITS if source == "bridge" else {})
        for key, value in wanted.items():
            if answers.get(key) != value:
                problems.append(f"{source} {key}: {answers.get(key)}, expected {value}")
        print(f"{source}: {len(answers)} answers")
    problems += re.findall(r".*protection check failed.*", text)
    for problem in problems:
        print("FAIL", problem)
    print(f"{len(problems)} problems; log {server.logpath}")
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
