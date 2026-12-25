# SPDX-License-Identifier: Apache-2.0
"""Runs examples/servercommands on servers (scripts/server-commands-test.sh).

The Java plugin logs "ok: <what>" or "FAILED: <what>" for each API method, the native one
"taken: <line>" for each command line it gets: that must be only the line the Java plugin dispatches
itself. The server must stop by Server.shutdown, not by the harness.
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

import plugin_test as pt

# name, commands.bukkit-commands, with the native plugin
CASES = [("bukkit-on", True, True), ("bukkit-off", False, True), ("bukkit-off-alone", False, False)]
CHECKS = 16


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugins")
    ap.add_argument("--port", type=int, default=30880, help="the first of three ports")
    args = ap.parse_args()
    pt.run_gate()
    with ThreadPoolExecutor(len(CASES)) as pool:
        results = list(pool.map(lambda i: run(args, args.port + i, *CASES[i]), range(len(CASES))))
    failed = False
    for (name, _, _), problems in zip(CASES, results):
        print(f"{'FAIL' if problems else 'ok'} {name}")
        for problem in problems:
            print(f"    {problem}")
        failed |= bool(problems)
    sys.exit(1 if failed else 0)


def run(args, port, name, bukkit, native):
    work = os.path.join(args.out, name)
    plugins = os.path.join(work, "plugins")
    pack = os.path.join(work, "world", "datapacks", "commandtest")
    os.makedirs(plugins)
    os.makedirs(pack)
    shutil.copy2(os.path.join(args.out, "ServerCommands.jar"), plugins)
    shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
    if native:
        shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "command-taker"))
    with open(os.path.join(pack, "pack.mcmeta"), "w") as fh:
        json.dump({"pack": {"description": "test", "min_format": 100, "max_format": 9999}}, fh)
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    with open(os.path.join(work, "soulshale.toml"), "w") as fh:
        fh.write(f"[commands]\nbukkit-commands = {str(bukkit).lower()}\n")

    problems = []
    server = pt.Server(args.server, work, port)
    bot = None
    try:
        if not server.wait_for(r"Done \(|For help, type", 300):
            return [f"the server did not start ({server.logpath})"]

        def phase(what, pattern):
            server.send(f"servercommands {what}")
            if not server.wait_for(pattern, 60):
                problems.append(f"{what}: no line {pattern}")

        phase("api", r"done: api")
        bot = pt.Bot(args.loadbot, port, os.path.join(work, "bot.log"))
        bot.send("target 1")
        if server.wait_for(r"logged in with entity id", 60):
            phase("player", r"done: player")
        else:
            problems.append("the bot did not join")
        phase("dispatch", r"taken: tick rate 35" if native else r"done: dispatch")
        server.send("servercommands shutdown")
        try:
            if server.proc.wait(60) != 0:
                problems.append(f"the server ended with {server.proc.returncode}")
        except subprocess.TimeoutExpired:
            problems.append("Server.shutdown did not stop the server")
            server.proc.kill()
    finally:
        if bot is not None:
            bot.quit()
        server.stop()
    text = server.text()
    taken = re.findall(r"taken: (.*)", text)
    if taken != (["tick rate 35"] if native else []):
        problems.append(f"the native plugin got: {taken}")
    problems += re.findall(r"FAILED: .*", text)
    passed = len(re.findall(r"\bok: ", text))
    if passed != CHECKS:
        problems.append(f"{passed} of {CHECKS} checks passed")
    if not re.search(r"Reloading!|Reloaded", text):
        problems.append("Server.reloadData did not reload")
    return problems


if __name__ == "__main__":
    main()
