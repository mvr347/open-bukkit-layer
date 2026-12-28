# SPDX-License-Identifier: Apache-2.0
"""Bulk edits of a native plugin with WorldGuard and CoreProtect (scripts/bulk-edits-test.sh).

WorldGuard: the native plugin asks for boxes across regions of every kind from several threads, while
the regions are loaded again and again, and compares each answer with those for the single blocks. Then
it edits a box with a refused corner. CoreProtect: an edit over a chest, a shulker box, a door and
stone is recorded with its player, rolled back, restored and rolled back again; items never double.
"""

import argparse
import os
import re
import shutil
import sys
import time

import plugin_test as pt
import scenario_test as st
from worldguard_test import offline_id

PLAYER, MEMBER = "pt00001", "pt00002"
THREADS = 6
ASKED = "0 -62 0 31 -55 31"


def regions():
    """WorldGuard's regions.yml around the chunks 0 0 to 1 1."""
    ours = "{unique-ids: [%s]}" % offline_id(MEMBER)

    def region(name, kind, shape, members="{}", flags="{}", priority=0, parent=None):
        return (f"    {name}:\n        type: {kind}\n        priority: {priority}\n        {shape}\n"
                f"        owners: {{}}\n        members: {members}\n        flags: {flags}\n"
                + (f"        parent: {parent}\n" if parent else ""))

    def cuboid(x0, y0, z0, x1, y1, z1):
        return f"min: {{x: {x0}, y: {y0}, z: {z0}}}\n        max: {{x: {x1}, y: {y1}, z: {z1}}}"

    def polygon(y0, y1, *points):
        return (f"min-y: {y0}\n        max-y: {y1}\n        points:\n"
                + "\n".join(f"        - {{x: {x}, z: {z}}}" for x, z in points))

    return "regions:\n" + "".join((
        region("corner", "cuboid", cuboid(28, -64, 28, 40, 100, 40)),
        region("low", "cuboid", cuboid(2, -64, 2, 9, -60, 9), ours),
        region("inner", "cuboid", cuboid(4, -61, 4, 6, -57, 6), flags="{block-break: allow}", priority=5),
        region("child", "cuboid", cuboid(12, -64, 2, 15, 100, 5), parent="low"),
        region("triangle", "poly2d", polygon(-60, -56, (16, 10), (27, 12), (18, 24))),
        # Only its outline touches the box.
        region("edge", "poly2d", polygon(-64, 100, (31, 16), (45, 14), (45, 20)), flags="{block-place: deny}"),
    ))


class Test:
    def __init__(self, server):
        self.server, self.problems = server, []

    def check(self, ok, what):
        print("ok  " if ok else "FAIL", what)
        if not ok:
            self.problems.append(what)

    def run(self, commands, pattern, timeout=10):
        """Sends console commands and returns the match of ``pattern`` in what the server says then."""
        before = len(self.server.text())
        for command in commands:
            self.server.send(command)
        end = time.time() + timeout
        while time.time() < end:
            found = re.search(pattern, self.server.text()[before:])
            if found:
                return found
            time.sleep(0.2)
        print(f"no answer {pattern!r} to {commands}")
        return None

    def blocks(self, *wanted):
        """Whether each (x, y, z, block) is there."""
        before = len(self.server.text())
        for i, (x, y, z, block) in enumerate(wanted):
            self.server.send(f"execute if block {x} {y} {z} {block} run say there {i}.")
        self.run(["say all asked"], r"\] all asked")
        said = self.server.text()[before:]
        missing = [w for i, w in enumerate(wanted) if f"] there {i}." not in said]
        if missing:
            print("not there:", missing)
        return not missing

    def recorded(self, user, x, y, z):
        """Waits until CoreProtect's lookup of a user finds a place: it writes its log every few seconds."""
        before = len(self.server.text())
        for _ in range(20):
            self.server.send(f"co lookup u:{user} t:1h")
            time.sleep(1)
            if f"(x{x}/y{y}/z{z}/world)" in self.server.text()[before:]:
                return True
        return False

    def coreprotect(self, command):
        """Whether CoreProtect completes a rollback or restore; it refuses one while a lookup runs."""
        for _ in range(10):
            done = self.run([f"co {command}"], r"(?i)(rollback|restore) completed|database busy", 20)
            if done is None or done[1]:
                break
            time.sleep(0.5)
        time.sleep(1)
        return bool(done and done[1])


def worldguard(t):
    asked = []
    for key, player in (("stranger", PLAYER), ("member", MEMBER), ("offline", "nobody")):
        t.server.send(f"bulkask {key} {ASKED} {offline_id(player).hex} {THREADS}")
        asked += [key] * THREADS
    for _ in range(10):
        t.server.send("rg load -w world")
        time.sleep(0.1)
    end = time.time() + 60
    while time.time() < end:
        answers = re.findall(r"asked (\w+) place (\d+) break (\d+) open (\d+) wrong (\d+)", t.server.text())
        if len(answers) == len(asked):
            break
        time.sleep(0.3)
    print("areas:", sorted(set(answers)))
    t.check(len(answers) == len(asked), "every thread got its answers")
    t.check(all(int(a[4]) == 0 for a in answers), "an area is answered as its blocks are, from several threads")
    refused = {a[0]: (int(a[1]), int(a[2])) for a in answers}
    t.check(refused.get("stranger", (0, 0))[0] > refused.get("member", (0, 0))[0] > 0, "members may place more")
    t.check(refused.get("stranger", (0, 0))[1] < refused.get("stranger", (0, 0))[0], "a flag allows breaking alone")

    # 32 x 4 x 32 blocks of air without 4 x 4 x 4 in the corner, as many in "child" and a column of "edge".
    edited = t.run([f"bulkedit corner 0 -54 0 31 -51 31 {offline_id(PLAYER).hex} minecraft:glass"],
                   r"edited corner answer (\d+) changed (\d+) status (\d+)")
    t.check(edited and edited[1] == "3" and int(edited[2]) == 4096 - 64 - 64 - 4,
            f"a box with a refused corner is edited around it: {edited and edited[0]}")
    t.check(t.blocks((27, -54, 27, "glass"), (28, -54, 28, "air"), (31, -51, 31, "air"), (27, -51, 31, "glass")),
            "the refused corner is untouched")


# The place of the CoreProtect test, in no region: an edit from x 100 to 107.
OLD = ((100, -60, 2, "stone"), (101, -60, 2, "chest[facing=west]"), (102, -60, 2, "red_shulker_box[facing=up]"),
       (103, -60, 2, "oak_door[half=lower]"), (103, -59, 2, "oak_door[half=upper]"), (104, -60, 2, "air"))


def items(t, x, z=2):
    """The items of a container as the server prints them."""
    found = t.run([f"data get block {x} -60 {z}"], rf"{x}, -60, {z} has the following block data: ([^\n]*)", 10)
    return re.findall(r'count: (\d+), Slot: 0b, id: "minecraft:(\w+)"', found[1]) if found else None


def coreprotect(t, bots):
    server = t.server
    server.send("forceload add 100 0 110 10")
    time.sleep(1)
    for x, y, z, block in OLD:
        contents = {"chest": '{Items:[{Slot:0b,id:"diamond",count:5}]}',
                    "red_shulker_box": '{Items:[{Slot:0b,id:"emerald",count:3}]}'}.get(block.split("[")[0], "")
        server.send(f"setblock {x} {y} {z} {block}{contents} strict")
    t.check(t.blocks(*OLD), "the blocks before the edit")
    edited = t.run([f"bulkedit logged 100 -60 0 107 -57 7 {offline_id(PLAYER).hex} minecraft:glass"],
                   r"edited logged answer (\d+) changed (\d+) status (\d+)")
    t.check(edited and edited[2] == "256", f"the edit: {edited and edited[0]}")
    edited = t.run([f"bulkedit nobody 100 -56 0 101 -56 0 {'0' * 32} minecraft:chest"],
                   r"edited nobody answer (\d+) changed (\d+) status (\d+)")
    t.check(edited and edited[2] == "2", f"an edit for no player: {edited and edited[0]}")
    server.send('item replace block 100 -56 0 container.0 with gold_ingot 7')
    # The last edit: the ones before it are recorded by then.
    t.check(t.recorded("#bulk-editor", 101, -56, 0), "an edit without a player is recorded under the plugin's id")

    # The bot looks at a block with CoreProtect's inspector.
    for command in (f"op {PLAYER}", f"gamemode creative {PLAYER}", f"tp {PLAYER} 101.5 -56 3.5"):
        server.send(command)
    time.sleep(2)
    bots.take()
    bots.send(f"say @{PLAYER} /co inspect")
    time.sleep(1)
    bots.send(f"say @{PLAYER} !dig 101 -57 2")
    end, chat = time.time() + 10, ""
    while time.time() < end and "placed" not in chat:
        time.sleep(0.3)
        chat += str(bots.take())
    t.check("glass" in chat and "placed" in chat, "the inspector names the edit")
    if "placed" not in chat:
        print(chat[-1500:])

    old = t.run([f"co lookup u:{PLAYER} t:1h a:-block"], r"broke (red shulker box|oak door|chest|stone)", 10)
    t.check(old is not None, "the removed blocks are found by the player")
    glass = [(x, y, z, "glass") for x, y, z, _ in OLD]
    for turn in ("rollback", "restore", "rollback"):
        t.check(t.coreprotect(f"{turn} u:{PLAYER} t:1h r:#world"), f"/co {turn}")
        t.check(t.blocks(*(OLD if turn == "rollback" else glass)), f"the blocks after the {turn}")
        if turn == "rollback":
            print("chest:", items(t, 101), "shulker box:", items(t, 102))
            t.check(items(t, 102) == [("3", "emerald")], "the shulker box has its items once")
            t.check(items(t, 101) == [], "the chest's items are not recorded")
    # Containers that only turn keep their items: a rollback adds none and takes none.
    for x, block, item in ((101, "chest[facing=west]", "diamond"), (103, "red_shulker_box[facing=up]", "emerald")):
        server.send(f'setblock {x} -60 9 {block}{{Items:[{{Slot:0b,id:"{item}",count:3}}]}} strict')
    for x, block in ((101, "chest[facing=east]"), (103, "red_shulker_box[facing=north]")):
        t.run([f"bulkedit turned{x} {x} -60 9 {x} -60 9 {offline_id(MEMBER).hex} {block}"], rf"edited turned{x} ")
    t.check(t.recorded(MEMBER, 103, -60, 9), "an edit that turns containers is recorded")
    turned = [items(t, x, 9) for x in (101, 103)]
    done = t.coreprotect(f"rollback u:{MEMBER} t:1h r:#world")
    back = [items(t, x, 9) for x in (101, 103)]
    print("turned:", turned, "rolled back:", back)
    t.check(done and t.blocks((101, -60, 9, "chest[facing=east]"), (103, -60, 9, "red_shulker_box[facing=up]")),
            "a turned shulker box is turned back, a chest with items is left alone")
    t.check(turned == back == [[("3", "diamond")], [("3", "emerald")]], "their items are there once")
    done = t.coreprotect("rollback u:#bulk-editor t:1h r:#world")
    t.check(done and t.blocks((100, -56, 0, "air"), (101, -56, 0, "air")),
            "/co rollback of the edits without a player")
    server.send("execute if entity @e[type=item] run say items on the ground")
    time.sleep(1)
    t.check("items on the ground" not in server.text().replace("run say items on the ground", ""),
            "no items dropped")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--jar", action="append", required=True, help="a plugin of the test")
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built native plugin")
    ap.add_argument("--port", type=int, default=30895)
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    plugins = os.path.join(work, "plugins")
    world = os.path.join(plugins, "WorldGuard", "worlds", "world")
    os.makedirs(world)
    for jar in args.jar:
        shutil.copy2(jar, plugins)
    shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
    shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "bulk-editor"))
    for path, text in ((os.path.join(world, "regions.yml"), regions()),
                       (os.path.join(work, "server.properties"),
                        pt.PROPERTIES.format(port=args.port) + "level-type=minecraft\\:flat\nspawn-monsters=false\n"),
                       (os.path.join(work, "eula.txt"), "eula=true\n")):
        with open(path, "w") as fh:
            fh.write(text)
    server = pt.Server(args.server, work, args.port)
    t = Test(server)
    bots = None
    try:
        if not server.wait_for(pt.READY, 300):
            sys.exit(f"the server did not start ({server.logpath})")
        bots = st.Bots(args.loadbot, args.port, os.path.join(work, "bot.log"), 3)
        for name in (PLAYER, MEMBER):
            if not server.wait_for(rf"{name}\S* logged in with entity id", 60):
                sys.exit(f"{name} did not join ({server.logpath})")
        server.send("forceload add 0 0 31 31")
        time.sleep(3)  # WorldGuard makes a player's session within a second
        worldguard(t)
        coreprotect(t, bots)
    finally:
        if bots is not None:
            bots.quit()
        server.stop()
    for line in re.findall(r".*(?:protection check|are not logged|\bERROR\b|Exception).*", server.text()):
        t.check(False, line)
    print(f"{len(t.problems)} problems; log {server.logpath}")
    sys.exit(1 if t.problems else 0)


if __name__ == "__main__":
    main()
