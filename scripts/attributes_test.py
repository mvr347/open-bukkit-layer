# SPDX-License-Identifier: Apache-2.0
"""Runs examples/attributes on a server (scripts/attributes-test.sh).

The plugin logs the modifiers an attribute has ("live <step>/<who> <value> <names>") and those in the
entity's saved data ("saved ..."); a player's saved data is read with /data. Both must be those of
attributes-paper.txt, measured on Paper.
"""

import argparse
import os
import re
import shutil
import sys

import plugin_test as pt

PLAYER = "pt00000"
EXPECTED = os.path.join(os.path.dirname(os.path.abspath(__file__)), "attributes-paper.txt")


class Run:
    def __init__(self, args, work, log):
        self.args, self.work, self.answers, self.problems, self.bot = args, work, {}, [], None
        self.server = pt.Server(args.server, work, args.port)
        self.log = log

    def wait(self, pattern, seconds=60):
        if not self.server.wait_for(pattern, seconds):
            self.problems.append(f"nothing logged for {pattern}")

    def join(self, session):
        self.server.send(f"attributeanswers session {session}")
        self.wait(rf"\] session {session}")
        self.bot = pt.Bot(self.args.loadbot, self.args.port, os.path.join(self.work, f"bot-{session}.log"))
        self.bot.send("movement still")
        self.bot.send("target 1")
        self.wait(rf"live join-{session}/player")
        self.data(f"join-{session}")

    def quit(self, session):
        self.bot.quit()
        self.bot = None
        self.wait(rf"live quit-{session}/player")

    def data(self, step):
        """The player's saved data after a step."""
        before = len(self.found())
        self.server.send(f"data get entity {PLAYER} attributes")
        self.server.wait_for(r"(?s)" + r"entity data: \[.*?" * (before + 1), 20)
        lists = self.found()
        names = sorted(re.findall(r"attributeanswers:(\w+)", lists[-1])) if len(lists) > before else ["nothing"]
        self.answers[f"saved {step}/player"] = ",".join(re.sub(r"random_\w+", "random", n) for n in names) or "-"

    def found(self):
        return re.findall(r"entity data: \[.*", pt.strip_ansi(self.server.text()))

    def step(self, step, command=None):
        self.server.send(f"attributeanswers {command or step}")
        self.wait(rf"done: {step}\b", 90)

    def stop(self):
        if self.bot is not None:
            self.bot.quit()
        self.server.stop()
        text = pt.strip_ansi(self.server.text())
        self.answers |= {key: value for key, value in re.findall(r"\b((?:live|saved|refused) \S+) (\S.*)", text)}
        self.problems += re.findall(r".*(?:Could not pass event|Exception in|Unhandled exception).*", text)
        os.replace(self.server.logpath, os.path.join(self.work, self.log))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugin")
    ap.add_argument("--port", type=int, default=30895)
    ap.add_argument("--paper", action="store_true", help="the server is Paper")
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    plugins = os.path.join(work, "plugins")
    os.makedirs(plugins)
    shutil.copy2(os.path.join(args.out, "AttributeAnswers.jar"), plugins)
    if not args.paper:
        shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
    for path, text in (("server.properties", pt.PROPERTIES.format(port=args.port)
                        + "level-type=minecraft\\:flat\nwhite-list=false\nspawn-monsters=true\ndifficulty=easy\n"),
                       ("eula.txt", "eula=true\n")):
        with open(os.path.join(work, path), "w") as fh:
            fh.write(text)
    answers, problems = {}, []
    for part, log in ((first, "first.log"), (second, "second.log")):
        run = Run(args, work, log)
        try:
            if not run.server.wait_for(r"Done \(|For help, type", 300):
                sys.exit(f"the server did not start ({run.server.logpath})")
            part(run)
        finally:
            run.stop()
        answers |= run.answers
        problems += run.problems
    with open(EXPECTED) as fh:
        expected = dict(line.rstrip("\n").split(": ", 1) for line in fh)
    for key in sorted(expected.keys() | answers.keys()):
        if answers.get(key) != expected.get(key):
            problems.append(f"{key}: {answers.get(key)}, expected {expected.get(key)}")
    with open(os.path.join(work, "answers.txt"), "w") as fh:
        fh.writelines(f"{key}: {answers[key]}\n" for key in sorted(answers))
    print(f"{len(answers)} answers")
    for problem in problems:
        print("FAIL", problem)
    print(f"{len(problems)} problems; logs in {work}")
    sys.exit(1 if problems else 0)


def first(run):
    run.join("first")
    for step in ("give", "mobs", "world", "back", "death"):
        run.step(step)
        run.data(step)
    run.server.send("attributeanswers reload")
    run.wait(r"(?s)\] enabled.*\] enabled")
    run.step("reload", "show reload")
    run.data("reload")
    run.step("unload")
    run.quit("none")
    run.join("rejoin")
    run.quit("rejoin")
    run.step("held")


def second(run):
    run.step("restart", "show restart")
    run.join("restart")


if __name__ == "__main__":
    main()
