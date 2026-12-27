# SPDX-License-Identifier: Apache-2.0
"""Runs examples/laterlisteners on a server (scripts/later-listeners-test.sh).

The Java plugin logs "ok: <what>" or "FAILED: <what>" per check, the native one what its last
handler reads of joins, leaves and deaths.
"""

import argparse
import os
import re
import shutil
import sys

import plugin_test as pt

CHECKS = 25
# What the native handler after the listeners reads.
HEARD = [r'join:  \|', r'death: .*"java".* \| 3$', r'death: .*"java".* \|$', r'death: .*"java".* \|$',
         r'death: .*"java".* \| 2 3$', r'leave: .*"java".* \|']


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugins")
    ap.add_argument("--port", type=int, default=30883)
    args = ap.parse_args()
    pt.run_gate()
    problems = run(args)
    print("FAIL" if problems else "ok")
    for problem in problems:
        print(f"    {problem}")
    sys.exit(1 if problems else 0)


def run(args):
    work = os.path.join(args.out, "run")
    plugins = os.path.join(work, "plugins")
    os.makedirs(plugins)
    shutil.copy2(os.path.join(args.out, "LaterListeners.jar"), plugins)
    shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
    shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "later-native"))
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")

    problems = []
    server = pt.Server(args.server, work, args.port)
    bot = None
    try:
        if not server.wait_for(r"Done \(|For help, type", 300):
            return [f"the server did not start ({server.logpath})"]
        bot = pt.Bot(args.loadbot, args.port, os.path.join(work, "bot.log"))
        bot.send("target 1")
        if not server.wait_for(r"logged in with entity id", 60):
            return ["the bot did not join"]
        for what in ("drops", "deaths"):
            server.send(f"laterlisteners {what}")
            if not server.wait_for(f"done: {what}", 60):
                problems.append(f"{what} did not end")
        bot.quit()
        bot = None
        if not server.wait_for(r"leave: ", 30):
            problems.append("the bot did not leave")
    finally:
        if bot is not None:
            bot.quit()
        server.stop()
    text = server.text()
    problems += re.findall(r"FAILED: .*", text)
    passed = len(re.findall(r"\bok: ", text))
    if passed != CHECKS:
        problems.append(f"{passed} of {CHECKS} checks passed")
    heard = re.findall(r"(?:join|leave|death): .*\|.*", text)
    if len(heard) != len(HEARD) or not all(map(re.search, HEARD, heard)):
        problems.append(f"the native plugin read: {heard}")
    return problems


if __name__ == "__main__":
    main()
