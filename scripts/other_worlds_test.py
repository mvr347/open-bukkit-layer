# SPDX-License-Identifier: Apache-2.0
"""Runs examples/otherworlds on a server (scripts/other-worlds-test.sh).

The Java plugin logs "init: <key> <name>", "load: ..." and "unload: ..." for the world events it gets
and "ok: <what>" or "FAILED: <what>" per check. The run also fails when a world's events come more or
less often than expected.
"""

import argparse
import os
import re
import shutil
import sys

import plugin_test as pt

# A command, and the log line that ends it. Unloading takes until the server says so.
STEPS = [
    ("otherworlds listed maker:atstart maker_atstart", None),
    # The configuration's world has the name of the Nether: it gets one of its own.
    ("otherworlds listed minecraft:world_nether world_minecraft_world_nether", None),
    ("otherworlds listed minecraft:the_nether world_nether", None),
    ("nativecreate arena", r"load: minecraft:arena arena"),
    ("otherworlds listed minecraft:arena arena", None),
    ("otherworlds create maker_lobby", None),
    ("nativecreate maker:lobby", r"load: maker:lobby world_maker_lobby"),
    ("otherworlds listed maker:lobby world_maker_lobby", None),
    ("otherworlds listed minecraft:maker_lobby maker_lobby", None),
    ("otherworlds keep", None),
    ("nativeunload minecraft:arena", r"Cannot unload (?:a|the) world"),
    ("otherworlds listed minecraft:arena arena", None),
    ("nativeunload minecraft:arena", r"Unloaded world arena"),
    ("otherworlds gone minecraft:arena arena", None),
    ("nativecreate arena", r"load: minecraft:arena arena"),
    ("otherworlds unload arena", None),
    ("otherworlds gone minecraft:arena arena", None),
    ("soulshale plugins reload", r"server loaded: RELOAD"),
    ("otherworlds listed maker:lobby world_maker_lobby", None),
    ("otherworlds listed minecraft:world_nether world_minecraft_world_nether", None),
    ("nativecreate arena", r"load: minecraft:arena arena"),
    ("otherworlds listed minecraft:arena arena", None),
    ("otherworlds loads", r"done: chunk loads"),
    # The last one: the plugin is disabled and the server stops with chunk loads open.
    ("otherworlds leaveloads", None),
]
# The starts after it: worlds that share a name keep theirs, whichever loads first.
RESTARTS = [
    [
        ("nativecreate maker:lobby", r"load: maker:lobby world_maker_lobby"),
        ("otherworlds create maker_lobby", None),
        ("otherworlds listed minecraft:maker_lobby maker_lobby", None),
        ("nativecreate maker:camp", r"load: maker:camp maker_camp"),
    ],
    [
        ("otherworlds create maker_lobby", None),
        ("otherworlds listed minecraft:maker_lobby maker_lobby", None),
        ("nativecreate maker:lobby", r"load: maker:lobby world_maker_lobby"),
        # The name of a world that is not loaded is not free.
        ("otherworlds create maker_camp", None),
        ("otherworlds listed minecraft:maker_camp world_minecraft_maker_camp", None),
        ("nativecreate maker:camp", r"load: maker:camp maker_camp"),
    ],
    [
        ("nativecreate maker:camp", r"load: maker:camp maker_camp"),
        # Its own world, not the one that has the name.
        ("otherworlds create maker_camp", None),
        ("otherworlds listed minecraft:maker_camp world_minecraft_maker_camp", None),
        ("otherworlds listed minecraft:world_nether world_minecraft_world_nether", None),
        ("otherworlds listed minecraft:the_nether world_nether", None),
        ("otherworlds listed maker:atstart maker_atstart", None),
    ],
]
# How often each world is loaded and unloaded: a reload of the layer brings no events again.
EVENTS = {
    "minecraft:overworld": (1, 0),
    "minecraft:the_nether": (1, 0),
    "minecraft:the_end": (1, 0),
    "minecraft:world_nether": (1, 0),
    "maker:atstart": (1, 0),
    "minecraft:maker_lobby": (1, 0),
    "maker:lobby": (1, 0),
    "minecraft:arena": (3, 3),
}
ERRORS = re.compile(r"\b(ERROR|SEVERE|panicked)\b")


def run(args, work, steps, problems):
    """One start of the server with `steps`; its log."""
    server = pt.Server(args.server, work, args.port)
    try:
        if not server.wait_for(r"Done \(|For help, type", 300):
            sys.exit(f"the server did not start ({server.logpath})")
        if not server.wait_for(r"load: maker:atstart maker_atstart", 60):
            problems.append("no WorldLoadEvent of the world created at the start")
        for command, end in steps:
            end = end or re.escape("done: " + command.removeprefix("otherworlds "))
            before = len(re.findall(end, server.text()))
            server.send(command)
            if not server.wait_for(rf"(?s)(?:{end}.*?){{{before + 1}}}", 60):
                problems.append(f"{command}: no line {end}")
    finally:
        server.stop()
    if server.proc.returncode != 0:
        problems.append(f"the server ended with {server.proc.returncode}")
    text = server.text()
    problems += [line for line in text.splitlines() if "FAILED:" in line or ERRORS.search(line)]
    return text


def events(text):
    """The worlds with more or fewer events than expected."""
    problems = []
    for key, (loads, unloads) in EVENTS.items():
        for event, wanted in (("init", loads), ("load", loads), ("unload", unloads)):
            got = len(re.findall(rf"\b{event}: {key} ", text))
            if got != wanted:
                problems.append(f"{key}: {got} times {event}, not {wanted}")
    return problems


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugins")
    ap.add_argument("--port", type=int, default=30890)
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    plugins = os.path.join(work, "plugins")
    os.makedirs(plugins)
    shutil.copy2(os.path.join(args.out, "OtherWorlds.jar"), plugins)
    shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
    shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "world-maker"))
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    with open(os.path.join(work, "soulshale.toml"), "w") as fh:
        fh.write('[extra-worlds.world_nether]\ngenerator = "flat"\n')

    problems = []
    passed = 0
    for number, steps in enumerate([STEPS, *RESTARTS]):
        text = run(args, work, steps, problems)
        if number == 0:
            problems += events(text)
        passed += len(re.findall(r"\bok: ", text))
        shutil.copy2(os.path.join(work, "server.log"), os.path.join(args.out, f"server-{number + 1}.log"))
    for problem in problems:
        print("FAIL", problem)
    print(f"{passed} checks passed, {len(problems)} problems; logs {args.out}/server-*.log")
    sys.exit(1 if problems or passed == 0 else 0)


if __name__ == "__main__":
    main()
