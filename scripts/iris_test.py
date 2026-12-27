# SPDX-License-Identifier: Apache-2.0
"""Iris check: an Iris world through a layer upgrade, on Soulshale and on Paper for comparison.

Started by scripts/iris-test.sh. Per server (Soulshale, and Paper unless --no-paper), in a fresh
directory under <out>:
1. create: the previous layer release (--prev, Soulshale only) and Iris; /iris create, a bot joins
   the new world and walks, Iris pregenerates around the spawn (structures such as pyramids and
   ocean monuments with it), the bot goes far away and back (chunks unload and load again).
2. reopen: the layer of this build; the server starts on the same world, Iris reopens it, the bot
   walks in it again, goes away and back.
Every ERROR line and every exception of Iris, the layer ([bukkit]) or the JVM's stderr is
collected. The check fails when Soulshale, on the layer of this build, shows one that Paper does not
show for the same steps; the create phase on a previous layer is only listed. Two runs check both
paths: the default (create on the previous release, reopen on this build) and --prev '' (create
and reopen on this build). Report in <out>/report.md.
"""

import argparse
import os
import re
import shutil
import subprocess
import sys
import tarfile
import threading
import time
import urllib.request

import plugin_test as pt

UA = "openbukkit-iris-test"
WORLD = "it763"
PROPERTIES = f"""server-port={{port}}
online-mode=false
enforce-secure-profile=false
level-seed={pt.SEED}
spawn-protection=0
view-distance=8
simulation-distance=6
allow-flight=true
pause-when-empty-seconds=0
"""
# A problem line: an error level, an exception or a failed event of Iris, the layer or stderr.
PROBLEM = re.compile(r"ERROR\]|\bSEVERE\b|Exception\b|Error\b|Could not pass event|\b[Ff]ailed\b(?!=)|Caused by")
SOURCE = re.compile(r"\[(bukkit|Iris|STDERR)\]|Iris|art\.arcane|Exception|Caused by")
# Lines that are no problem on either server (JVM notices).
NOISE = re.compile(r"terminally deprecated|sun\.misc\.Unsafe|Dynamic loading of agents|EnableDynamicAgentLoading|"
                   r"jdk\.instrument\.traceUsage|Java agent has been loaded|^\s+at |^\s+\.\.\. \d+ more|"
                   r"warning lines during this step are expected|Loaded library ")
# Differences to Paper that are no fault, with the reason the report gives.
KNOWN = {
    "WorldLifecycle capabilities": "Iris probes Paper's internal MinecraftServer#createLevel; without it it creates "
                                   "worlds through Bukkit's createWorld, which works",
}


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def download(url, path):
    if not os.path.exists(path):
        log(f"downloading {url}")
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=300) as r, open(path + ".part", "wb") as fh:
            shutil.copyfileobj(r, fh)
        os.replace(path + ".part", path)
    return path


def previous_layer(version, cache):
    """The openbukkit/ folder of a layer release (downloaded once into the cache)."""
    root = os.path.join(cache, "iris-test", f"layer-{version}")
    if not os.path.isdir(os.path.join(root, "openbukkit")):
        os.makedirs(root, exist_ok=True)
        tgz = download(f"https://github.com/hthoene/open-bukkit-layer/releases/download/v{version}/"
                       f"openbukkit-{version}-x86_64-unknown-linux-gnu.tar.gz", os.path.join(root, "layer.tgz"))
        with tarfile.open(tgz) as t:
            t.extractall(root, filter="data")
    return os.path.join(root, "openbukkit")


def reference_version():
    """The Minecraft version of nms/paper.txt: the one the load bot speaks."""
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "nms", "paper.txt")) as fh:
        return next(line.split()[0] for line in fh if line.strip() and not line.startswith("#"))


def paper_jar(cache, version):
    import json
    req = urllib.request.Request(f"https://fill.papermc.io/v3/projects/paper/versions/{version}/builds",
                                 headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as r:
        builds = json.load(r)
    url = builds[0]["downloads"]["server:default"]["url"]
    os.makedirs(os.path.join(cache, "iris-test"), exist_ok=True)
    return download(url, os.path.join(cache, "iris-test", os.path.basename(url)))


class Server:
    def __init__(self, cmd, workdir, logname, env):
        self.workdir = workdir
        self.logpath = os.path.join(workdir, logname)
        self.logfile = open(self.logpath, "w")
        self.proc = subprocess.Popen(cmd, cwd=workdir, stdin=subprocess.PIPE, stdout=self.logfile,
                                     stderr=subprocess.STDOUT, env=env, text=True)

    def text(self):
        with open(self.logpath, errors="replace") as fh:
            return fh.read()

    def send(self, line):
        try:
            self.proc.stdin.write(line + "\n")
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError):
            pass

    def wait_for(self, pattern, timeout, after=0):
        end = time.time() + timeout
        while time.time() < end:
            if re.search(pattern, self.text()[after:]):
                return True
            if self.proc.poll() is not None:
                return False
            time.sleep(1)
        return False

    def stop(self):
        if self.proc.poll() is None:
            self.send("stop")
            try:
                self.proc.wait(120)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()
        self.logfile.close()


class Bot:
    def __init__(self, binary, port, logpath):
        self.err = open(logpath, "w")
        self.proc = subprocess.Popen([binary, "--host", "127.0.0.1", "--port", str(port), "--prefix", "it",
                                      "--movement", "random", "--radius", "24", "--chat-interval", "0",
                                      "--view-distance", "8"],
                                     stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=self.err, text=True)
        self.send("target 1")

    def send(self, line):
        try:
            self.proc.stdin.write(line + "\n")
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError):
            pass

    def quit(self):
        self.send("quit")
        try:
            self.proc.wait(10)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        self.err.close()


def fail(args, what):
    """A run that did not do its part: the check fails, it never passes without it."""
    log(f"  {what}")
    args.failures.append(what)


def walk(args, server, port, work, phase):
    """A bot in the Iris world: walks, goes far away (the chunks unload) and comes back."""
    bot = Bot(args.loadbot, port, os.path.join(work, f"bot-{phase}.log"))
    if not server.wait_for(r"it\d+.*(logged in|joined the game)", 60):
        fail(args, f"{phase}: the bot did not join")
    for cmd, wait in [(f"execute in iris:{WORLD} run tp @a 8 200 8", 60), (f"execute in iris:{WORLD} run tp @a 3000 200 3000", 30),
                      (f"execute in iris:{WORLD} run tp @a 8 200 8", 40)]:
        server.send(cmd)
        time.sleep(wait / args.speed)
    bot.quit()


def run_phase(args, target, work, phase, port, layer):
    if layer is not None:
        dst = os.path.join(work, "plugins", "openbukkit")
        for f in os.listdir(layer):
            src = os.path.join(layer, f)
            if os.path.isdir(src):
                shutil.rmtree(os.path.join(dst, f), ignore_errors=True)
                shutil.copytree(src, os.path.join(dst, f))
            else:
                os.makedirs(dst, exist_ok=True)
                shutil.copy2(src, dst)
    env = pt.layer_env()
    if target == "soulshale":
        env["SOULSHALE_PLUGINS__OPENBUKKIT__AUTO_SETUP"] = "false"
        # The same Java heap as Paper's, so both pregenerate under the same memory pressure.
        env["OPENBUKKIT_JVM_OPTIONS"] = f"-Xmx{args.heap}M"
        cmd = [args.server]
    else:
        cmd = [args.java, f"-Xmx{args.heap}M", "-jar", args.paper_jar, "--nogui"]
    given = pt.layer_sums(work)
    server = Server(cmd, work, f"{phase}.log", env)
    try:
        if not server.wait_for(r"Done \(", args.start_timeout):
            fail(args, f"{target} {phase}: the server did not start")
            return
        pt.check_layer(work, given)
        if phase == "setup":
            mark = len(server.text())
            server.send("iris download pack=overworld")
            if not server.wait_for(r"(?i)(installed|downloaded).*overworld|overworld.*(installed|downloaded)|restart",
                                   600, mark):
                fail(args, f"{target} {phase}: Iris did not report the downloaded pack")
            time.sleep(5)
        elif phase == "create":
            mark = len(server.text())
            server.send(f"iris create name={WORLD} type=overworld seed=1337")
            if not server.wait_for(r"(?i)successfully created|created .*world|world .* created", 900, mark):
                fail(args, f"{target} {phase}: Iris did not report the new world")
            walk(args, server, port, work, phase)
            mark = len(server.text())
            server.send(f"iris pregen start radius={args.radius} world={args.bukkit_world} gui=false")
            server.wait_for(r"(?i)pregen\w*.*(complete|finished|done)", args.pregen_timeout, mark)
        else:
            time.sleep(30 / args.speed)
            walk(args, server, port, work, phase)
    finally:
        server.stop()


def problems(path):
    """The problem lines of a log, normalized (no time, thread or numbers) with their count."""
    out = {}
    try:
        with open(path, errors="replace") as fh:
            lines = fh.read().splitlines()
    except OSError:
        return out
    for line in lines:
        line = re.sub(r"\x1b\[[0-9;]*m", "", line)
        if NOISE.search(line) or not PROBLEM.search(line) or not SOURCE.search(line):
            continue
        # Continuation lines (stack frames, a watchdog's thread dump) belong to the line above.
        if re.match(r"^(\[[^\]]*\]\s*)+:? ?(\t|  )", line):
            continue
        norm = re.sub(r"^(\[[^\]]*\]\s*)+:?\s*", "", line)
        norm = re.sub(r"^\[(?:open)?bukkit\]\s*", "", norm)
        norm = re.sub(r"\[STDERR\]\s*", "", norm)
        norm = re.sub(r"0x[0-9a-f]+|-?\d+", "#", norm).strip()
        out[norm] = out.get(norm, 0) + 1
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="soulshale binary")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True, help="openbukkit/ folder of this build")
    ap.add_argument("--iris", required=True, help="the Iris plugin jar")
    ap.add_argument("--java", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--prev", default="0.1.21", help="layer release the world is created with ('' = this build)")
    ap.add_argument("--paper", default=reference_version(), help="Paper version to compare with")
    ap.add_argument("--no-paper", action="store_true")
    ap.add_argument("--port", type=int, default=30063)
    ap.add_argument("--radius", type=int, default=512, help="pregeneration radius in blocks")
    ap.add_argument("--pregen-timeout", type=int, default=600)
    ap.add_argument("--start-timeout", type=int, default=600)
    ap.add_argument("--heap", type=int, default=3072, help="Java heap of both servers in MiB")
    ap.add_argument("--speed", type=float, default=1.0, help="divides the waits (faster machines)")
    ap.add_argument("--extra", action="append", default=[], help="another plugin jar for both servers")
    args = ap.parse_args()
    pt.run_gate()
    args.bukkit_world = f"world_iris_{WORLD}"
    args.failures = []
    targets = ["soulshale"] + ([] if args.no_paper else ["paper"])
    if not args.no_paper:
        args.paper_jar = paper_jar(args.cache, args.paper)
    prev = previous_layer(args.prev, args.cache) if args.prev else None

    def one(i, target):
        work = os.path.join(args.out, target)
        shutil.rmtree(work, ignore_errors=True)
        os.makedirs(os.path.join(work, "plugins"))
        for jar in [args.iris] + args.extra:
            shutil.copy2(jar, os.path.join(work, "plugins"))
        port = args.port + i
        with open(os.path.join(work, "server.properties"), "w") as fh:
            fh.write(PROPERTIES.format(port=port))
        with open(os.path.join(work, "eula.txt"), "w") as fh:
            fh.write("eula=true\n")
        soulshale = target == "soulshale"
        # Iris' overworld pack: downloaded once (a run of its own, Iris needs a restart after it).
        pack = os.path.join(args.cache, "iris-test", "packs", "overworld")
        mine = os.path.join(work, "plugins", "Iris", "packs", "overworld")
        if not os.path.isdir(pack):
            log(f"{target}: downloading Iris' overworld pack (port {port})")
            run_phase(args, target, work, "setup", port, (prev or args.layer) if soulshale else None)
            if os.path.isdir(mine) and not os.path.isdir(pack):
                shutil.copytree(mine, pack + f".{target}")
                try:
                    os.replace(pack + f".{target}", pack)
                except OSError:
                    shutil.rmtree(pack + f".{target}", ignore_errors=True)
        elif not os.path.isdir(mine):
            shutil.copytree(pack, mine)
        log(f"{target}: create (port {port})")
        run_phase(args, target, work, "create", port, (prev or args.layer) if soulshale else None)
        log(f"{target}: reopen")
        run_phase(args, target, work, "reopen", port, args.layer if soulshale else None)

    threads = [threading.Thread(target=one, args=(i, t)) for i, t in enumerate(targets)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    found = {t: {p: problems(os.path.join(args.out, t, f"{p}.log")) for p in ("create", "reopen")} for t in targets}
    paper = set()
    for p in found.get("paper", {}).values():
        paper |= set(p)
    failed = False
    report = ["# Iris check", "", f"Iris: `{os.path.basename(args.iris)}`, world created with layer "
              f"{args.prev or 'of this build'}, reopened with this build; Paper {'skipped' if args.no_paper else args.paper}.", ""]
    for t in targets:
        for phase, lines in found[t].items():
            report.append(f"## {t}: {phase} ({os.path.join(t, phase + '.log')})")
            report.append("")
            if not lines:
                report.append("no problem lines")
            for line, n in sorted(lines.items()):
                also = t == "soulshale" and line in paper
                known = next((r for k, r in KNOWN.items() if k in line), None)
                old = t == "soulshale" and phase == "create" and bool(args.prev)
                failed |= t == "soulshale" and not also and known is None and not old
                note = ("(also on Paper) " if also else f"(known: {known}) " if known
                        else f"(layer {args.prev}, not this build) " if old else "")
                report.append(f"- {n}x {note}`{line[:300]}`")
            report.append("")
    if args.failures:
        failed = True
        report += ["## Runs that did not do their part", ""] + [f"- {f}" for f in args.failures] + [""]
    report.append("**FAILED**: Soulshale shows problems Paper does not, or a run did not do its part."
                  if failed else "**PASSED**")
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(report) + "\n")
    print("\n".join(report))
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
