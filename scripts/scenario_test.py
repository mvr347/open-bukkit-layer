# SPDX-License-Identifier: Apache-2.0
"""Scenario test: the core features of the most used plugins, the same steps on Paper and on
Soulshale, and what players and admins would see compared.

Started by scripts/scenario-test.sh (which builds the layer and the probe plugin and downloads
Paper). Per scenario (scripts/scenarios.py) two servers start at the same time, one Paper (the
build of nms/paper.txt, the Minecraft version the load bot speaks) and one Soulshale with the layer, each with the scenario's plugins, the probe plugin and the same world
seed. Bots (the Soulshale load bot with --log-chat) join, the steps run in both, and every
recorded result is compared: the chat, titles, action bar, tab list and kicks the bots got, and
the probe's answers (player state, blocks, entities, permissions, balances, placeholders, the
output of console commands). Report in <out>/report.md and report.json.

A side whose server does not start or whose bots do not join makes the scenario broken and the
run fail (exit 1), as does a Paper side that leaves a plugin of the scenario disabled or unloaded
(no reference to compare with) unless the scenario names that as its reference_gap (or the plugin
refuses the Minecraft version on both servers: unsupported, see scripts/scenarios.py). With --suite
the scenarios whose marker held run once more with Paper's newest build and their plugins' newest
versions where these are newer than the pins; the run fails when a marker no longer holds there.

Step syntax (strings):
  con <command>            a console command (server stdin)
  fill <args>              the console command fill, sent again while a chunk of its box is not
                           loaded yet (at most 30 s; chunks near a teleport target come later)
  a <text> / b <text>      bot a (pt00000, op) or b (pt00001) says <text>: chat, /command, or
                           !dig x y z, !abort x y z, !use x y z [face], !slot n, !click slot [button], !close
                           (load bot actions; the clicks go to the menu opened last),
                           !customclick <id> [key=value ...] (a dialog's custom click with inputs)
  rejoin                   disconnect the bots and join again with the same names
  relogin                  the bots join a second time while they are online: the server ends their
                           older sessions
  join <prefix> <n>        n further bots named <prefix>00000 ... join at the same time
  guests <prefix> <n>      the same without waiting for them (they need not get in)
  leave <prefix>           those bots disconnect
  edit <file> <old> => <new>  replaces a text in a server file (a plugin's config before its reload)
  more <n>                 more bots connect, n in all (they need not get in)
  restart [path]           the bots disconnect, the server stops and starts again (without the folder
                           path in its directory), the bots join again
  restart_online           the same, with the bots still in the game as the server stops
  wait <seconds>
  until <a|b> <regex> [s]  waits until the bot got a matching chat line (at most s seconds, 20)
  await <s> <query> ~ <regex>
                           waits until the probe answer (JSON) matches (at most s seconds)
  timed <s> <a|b> <text> ~ <regex>
                           the bot says <text>, then waits until the log has a new matching line (at
                           most s seconds); the report names how long both servers took
  chat <label>             records the chat the bots got since the last chat step (and the
                           titles of the menus they opened: "screen: <title>")
  view <label>             like chat, after the bots printed what they see of the per-player
                           views (boss bars, scoreboard, teams, own border), the one-shot effects
                           they got since the last view step and what the vanilla client would
                           refuse ("view: violation ...")
  names <label>            like chat, after the bots printed the names in other entities' data:
                           custom names ("view: name ...") and named items ("view: item ...")
  tablist <label>          like chat, after the bots printed the player list as their clients show
                           it ("view: tab <place> <name> shown='...' order=... team=...")
  players <label>          like chat, after the bots printed the other players they see in the world
                           ("view: player <name> invisible=...")
  skins <label>            like chat, after the bots printed the skins of their player list
                           ("view: skin <name> <url>")
  probe <label> <query>    records a probe answer (ssprobe queries: player, perm, blocks, ...)
  run <label> <command>    records what a console command prints to the log
  data <label> <target>    records what `data get <target>` prints, as data (Paper's own keys left out)
  rcon <label> <client> <command>
                           records the answer to a command of that RCON client (a name; each has a
                           connection of its own, kept open), of a scenario with "rcon": True
  log <label> <regex>      records the log lines so far that match (what a plugin reported at its start)
  motd <label>             records the server list entries of 8 requests (description, players)
  axiom <a|b> <packet> <JSON>
                           the bot sends a packet of the Axiom client mod (scripts/axiom_client.py)
  axiom <a|b> received <label>
                           records what the server's Axiom plugin sent the bot since the last time
  movement <spec>          switches how both bots move (the load bot's --movement: still, random,
                           straight:walk, ...), e.g. a walk for an anti-cheat plugin to watch
In a bot step {eid:<world> <x> <y> <z> <r> <TYPE or player>} is the entity id of the entity of that
type (or that player) nearest to the place on that server (for !attack and !interact).
A scenario's "not_on_older_host" (regular expressions) leaves matching steps out with --older-host.
A scenario's "services" (redis, mariadb) start per side before its server (scripts/scenario_services.py).

--flows runs the release gate (scenarios.FLOWS, the jars pinned in --lock): besides the
differences, a scenario fails on what Soulshale's log must never show (HAZARDS: refused plugin
calls, threads in a wait cycle or waiting longer than 10 s, the watchdog, a crash, an emergency save, a server that
does not stop) and on anti-cheat flags (GrimAC) only Soulshale raised. Every finding has a key
"<scenario> | <kind>: <detail>"; findings whose key a line of scripts/flows-known.txt matches are
known (tracked by their ticket) and do not fail the run, any other does.
"""

import argparse
import concurrent.futures
import copy
import json
import os
import re
import shlex
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import axiom_client  # noqa: E402
import plugin_lock  # noqa: E402
import plugin_test as pt  # noqa: E402
import scenario_services  # noqa: E402
import scenarios as sc  # noqa: E402
import snbt  # noqa: E402

BOTS = {"a": "pt00000", "b": "pt00001"}
STEP_PAUSE = 1.2
# How long a busy machine may take until every bot has printed what its client has.
ANSWER_WAIT = 10
FILL_WAIT = 30
# The answers to a fill: group 1 when a chunk of the box was not loaded.
FILL_ANSWER = re.compile(r"(That position is not loaded)|Successfully filled|No blocks were filled")
PAPER_PROPERTIES_EXTRA = ""
PAPER_BUILDS = "https://fill.papermc.io/v3/projects/paper/versions/{}/builds"
# The statuses of a scenario whose marker (reference_gap, unsupported) holds.
GAP_STATUSES = ("no-reference", "unsupported")
# The statuses of a re-test whose version lookup or download failed.
NOT_COMPARED = ("gone", "unreachable")


def log(*a):
    print(*a, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- rcon

RCON_PASSWORD = "scenario-test"
# A server's RCON port above its game port.
RCON_PORTS = 50


class Rcon:
    """One RCON connection."""

    def __init__(self, port):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=15)
        if self._request(3, RCON_PASSWORD)[0] == -1:
            raise RuntimeError("RCON login refused")

    def _request(self, kind, body):
        data = struct.pack("<ii", 7, kind) + body.encode() + b"\0\0"
        self.sock.sendall(struct.pack("<i", len(data)) + data)
        return self._packet()

    def _read(self, n):
        data = b""
        while len(data) < n:
            part = self.sock.recv(n - len(data))
            if not part:
                raise RuntimeError("the RCON connection was closed")
            data += part
        return data

    def _packet(self):
        data = self._read(struct.unpack("<i", self._read(4))[0])
        return struct.unpack("<i", data[:4])[0], data[8:-2].decode(errors="replace")

    def run(self, command):
        """The answer (of one packet: at most 4096 characters)."""
        return self._request(2, command)[1]


# ---------------------------------------------------------------- text

def render(c):
    """Plain text of a component in JSON form; translatable parts as key(args)."""
    if c is None:
        return ""
    if isinstance(c, str):
        return c
    if isinstance(c, list):
        return "".join(render(x) for x in c)
    if not isinstance(c, dict):
        return str(c)
    out = c.get("text", "")
    if "translate" in c:
        args = c.get("with") or c.get("args") or []
        out += c["translate"] + ("(" + ", ".join(render(a) for a in args) + ")" if args else "")
    elif "selector" in c:
        out += c["selector"]
    elif "keybind" in c:
        out += c["keybind"]
    return out + "".join(render(x) for x in c.get("extra", []))


MASKS = [
    (re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), "<uuid>"),
    (re.compile(r"\b\d{4}-\d\d-\d\d\b"), "<date>"),
    (re.compile(r"\b\d\d?:\d\d(:\d\d)?( ?[AP]M)?\b"), "<time>"),
    (re.compile(r"\b\d+(\.\d+)?\s?(ms|milliseconds?)\b"), "<ms>"),
    (re.compile(r"§[0-9a-fk-orx]", re.I), ""),
    (re.compile(r"[ \t]+"), " "),
]


def mask(text, extra=()):
    for rx, to in MASKS:
        text = rx.sub(to, text)
    for rx in extra:
        text = re.sub(rx, "#", text)
    return text.strip()


# ---------------------------------------------------------------- servers and bots

# What `!players` prints: one line per player the client has, then the bot's own.
OWN_LINE = re.compile(r"view: self invisible=")
PLAYERS_LINE = re.compile(r"view: (player .* |self )invisible=")


class Bots:
    """The load bot with --log-chat: two bots, their chat lines by bot name."""

    def __init__(self, binary, port, logpath, count, prefix="pt", rate=1):
        self.lines = []
        self.joined = 0
        self.lock = threading.Lock()
        self.err = open(logpath, "w")
        self.proc = subprocess.Popen([binary, "--host", "127.0.0.1", "--port", str(port), "--prefix", prefix,
                                      "--movement", "still", "--chat-interval", "0", "--view-distance", "3",
                                      "--log-chat", "--join-rate", str(rate)],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, text=True)
        threading.Thread(target=self._read, daemon=True).start()
        self.send(f"target {count}")

    def _read(self):
        for line in self.proc.stdout:
            try:
                m = json.loads(line)
            except ValueError:
                continue
            if "kind" in m:
                with self.lock:
                    self.lines.append(m)
            else:
                self.joined = max(self.joined, m.get("joined", 0))

    def send(self, line):
        try:
            self.proc.stdin.write(line + "\n")
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError):
            pass

    def take(self):
        with self.lock:
            out, self.lines = self.lines, []
        return out

    def ask(self, word):
        """Lets every bot print what its client has (`!word`). `!players` after it always prints a
        last line of its own, by which answered() knows that the bot is done."""
        self.send("say !" + word)
        if word != "players":
            self.send("say !players")

    def answered(self):
        with self.lock:
            return len({m["bot"] for m in self.lines if OWN_LINE.match(chat_text(m))}) >= self.joined

    def quit(self):
        self.send("quit")
        try:
            self.proc.wait(10)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        self.err.close()


def chat_text(m):
    text = render(m.get("json"))
    if m["kind"] == "player":
        text = f"<{render(m.get('name'))}> {text}"
    elif m["kind"] == "tablist":
        text = f"{text} || {render(m.get('name'))}"
    return f"{m['kind']}: {text}"


def server_list(port):
    """The server list entry (status request) as {description, max, online}."""
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
            def varint(v):
                out = b""
                while True:
                    b = v & 0x7F
                    v >>= 7
                    out += bytes([b | (0x80 if v else 0)])
                    if not v:
                        return out

            def packet(body):
                return varint(len(body)) + body

            host = b"127.0.0.1"
            s.sendall(packet(b"\x00" + varint(775) + varint(len(host)) + host + struct.pack(">H", port) + b"\x01"))
            s.sendall(packet(b"\x00"))
            f = s.makefile("rb")

            def read_varint():
                v, shift = 0, 0
                while True:
                    b = f.read(1)[0]
                    v |= (b & 0x7F) << shift
                    shift += 7
                    if not b & 0x80:
                        return v
            read_varint()
            read_varint()
            n = read_varint()
            d = json.loads(f.read(n))
            return {"description": render(d.get("description")), "max": d.get("players", {}).get("max"),
                    "online": d.get("players", {}).get("online")}
    except (OSError, ValueError, IndexError) as e:
        return {"error": str(e)}


def scenario_dir(args, scenario):
    """The folder of a scenario's servers. With SCENARIO_DROP_PASSED=1 it goes once the scenario
    passed: those of all flows together take 4 GB."""
    return os.path.join(args.out, "run", re.sub(r"[^\w.-]", "_", scenario["name"]))


class Side:
    """One server of a scenario (Paper or Soulshale), its bots and its recorded results."""

    def __init__(self, kind, args, scenario, jars, port):
        self.kind, self.args, self.scenario, self.port = kind, args, scenario, port
        # Paper refuses directories with ! or + in their path (InvSee++, ClearLag++).
        self.work = os.path.join(scenario_dir(args, scenario), kind)
        self.results = {}
        # Seconds of the `timed` steps by step, in their order (reported, not compared).
        self.times = {}
        self.error = None
        self.plugin_problem = None
        self.seq = 0
        self.server = None
        self.bots = None
        # The bots of `join` steps by their prefix.
        self.guests = {}
        # The RCON clients by name.
        self.rcon = {}
        self.hung = False
        self.log_text = ""
        self.all_errors = self.errors = []
        self.services = scenario_services.Services(scenario.get("services", []), self.work)
        self.prepare(jars)

    def prepare(self, jars):
        shutil.rmtree(self.work, ignore_errors=True)
        plugins = os.path.join(self.work, "plugins")
        os.makedirs(plugins)
        template = self.args.paper_template if self.kind == "paper" else self.args.soulshale_template
        for entry in os.listdir(template):
            src = os.path.join(template, entry)
            if entry.startswith("world"):
                shutil.copytree(src, os.path.join(self.work, entry), symlinks=True)
                # The template run's bot left its player data; the players start new, as on Paper.
                shutil.rmtree(os.path.join(self.work, entry, "players"), ignore_errors=True)
            elif entry in ("libraries", "versions", "cache", "paper.jar"):
                os.symlink(os.path.abspath(src), os.path.join(self.work, entry))
        if self.kind == "soulshale":
            layer = os.path.join(plugins, "openbukkit")
            os.makedirs(layer)
            libraries = os.path.join(layer, "libraries")
            os.makedirs(libraries)
            shared = os.path.join(template, "layer-libraries")
            if os.path.isdir(shared):
                for entry in os.listdir(shared):
                    if entry != "minecraft":
                        os.symlink(os.path.abspath(os.path.join(shared, entry)), os.path.join(libraries, entry))
            for f in os.listdir(self.args.layer):
                src = os.path.join(self.args.layer, f)
                if os.path.isdir(src):
                    shutil.copytree(src, os.path.join(layer, f))
                else:
                    shutil.copy2(src, layer)
            with open(os.path.join(self.work, "soulshale.toml"), "w") as fh:
                # Paper's rules (the default of new servers).
                fh.write('profile = "paper"\n')
        shutil.copy2(self.args.probe, plugins)
        for j in jars:
            if j.endswith(".soul"):
                if self.kind == "soulshale":
                    shutil.copy2(j, os.path.join(plugins, re.sub(r"[^\w.-]", "_", os.path.basename(j))))
            else:
                shutil.copy2(j, plugins)
        for path, content in self.scenario.get("files", {}).items():
            full = os.path.join(self.work, path)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "wb" if isinstance(content, bytes) else "w") as fh:
                fh.write(content if isinstance(content, bytes) else self.services.fill(content))
        properties = dict(self.scenario.get("properties", {}))
        if self.scenario.get("rcon"):
            properties |= {"enable-rcon": "true", "rcon.password": RCON_PASSWORD, "rcon.port": self.port + RCON_PORTS}
        with open(os.path.join(self.work, "server.properties"), "w") as fh:
            fh.write(pt.PROPERTIES.format(port=self.port) + "gamemode=survival\nwhite-list=false\nenforce-whitelist=false\n"
                     + "".join(f"{k}={v}\n" for k, v in properties.items()))
        with open(os.path.join(self.work, "eula.txt"), "w") as fh:
            fh.write("eula=true\n")

    def start(self):
        if self.kind == "paper":
            cmd = [os.path.join(self.args.java_home, "bin", "java"), "-Xmx1G", "-jar", "paper.jar", "--nogui"]
        else:
            cmd = shlex.split(self.args.server)
        self.server = pt.Server(cmd, self.work, self.port, pt.layer_env())

    def ready(self):
        if not self.server.wait_for(self.args.ready if self.kind != "paper" else pt.READY, self.args.start_timeout):
            self.error = "server did not start"
            return False
        if not self.join_bots("bot.log"):
            return False
        self.plugin_problem = self.check_plugins()
        return True

    def join_bots(self, logname):
        count = self.scenario.get("bots", 2)
        self.bots = Bots(self.args.loadbot, self.port, os.path.join(self.work, logname), count)
        return self.wait_joined(self.bots, count)

    def join_guests(self, prefix, count):
        self.guests[prefix] = Bots(self.args.loadbot, self.port, os.path.join(self.work, f"join-{prefix}.log"),
                                   count, prefix, rate=20)
        return self.wait_joined(self.guests[prefix], count)

    def wait_joined(self, bots, count):
        end = time.time() + 60
        while bots.joined < count and time.time() < end:
            time.sleep(0.5)
        if bots.joined < count:
            self.error = f"bots did not join ({bots.joined})"
            return False
        return True

    def check_plugins(self):
        """What keeps the plugins of this run from working: disabled ones and plugin jars that did
        not load at all (the probe's plugin list against the jars in plugins/); None if all run."""
        got = self.probe("plugins")
        if not isinstance(got, dict) or "enabled" not in got:
            return f"no plugin list from the probe ({got})"
        jars = [f for f in os.listdir(os.path.join(self.work, "plugins")) if f.endswith(".jar")]
        problems = []
        if got["disabled"]:
            problems.append("disabled: " + ", ".join(got["disabled"]))
        loaded = len(got["enabled"]) + len(got["disabled"])
        if loaded < len(jars):
            problems.append(f"{len(jars) - loaded} of {len(jars)} plugin jars not loaded")
        return "; ".join(problems) or None

    def probe(self, query, timeout=20):
        self.seq += 1
        qid = f"q{self.seq}"
        out = os.path.join(self.work, "plugins", "OpenBukkitProbe", "out.jsonl")
        self.server.send(f"ssprobe {qid} {query}")
        end = time.time() + timeout
        while time.time() < end:
            if os.path.exists(out):
                with open(out, errors="replace") as fh:
                    for line in fh:
                        try:
                            m = json.loads(line)
                        except ValueError:
                            continue
                        if m.get("id") == qid:
                            return m.get("result")
            if self.server.proc.poll() is not None:
                return {"error": "server stopped"}
            time.sleep(0.3)
        return {"error": "no probe answer"}

    def stop(self):
        for client in self.rcon.values():
            client.sock.close()
        for bots in [self.bots, *self.guests.values()]:
            if bots:
                bots.quit()
        if self.server and hasattr(self.server, "proc"):
            if self.server.proc.poll() is None:
                self.server.stop()
                # Killed after the stop's time limit: the server hung.
                self.hung = self.server.proc.returncode == -9
            else:
                self.server.logfile.close()


def step(side, s, masks, drop=()):
    """Runs one step on one side; returns (label, value) for recording steps."""
    word, _, rest = s.partition(" ")
    if word == "con":
        side.server.send(rest)
        time.sleep(STEP_PAUSE)
    elif word in BOTS:
        rest = re.sub(r"\{eid:([^}]*)\}", lambda m: str(side.probe("eid " + m.group(1))), rest)
        side.bots.send(f"say @{BOTS[word]} {rest}")
        time.sleep(STEP_PAUSE)
    elif word == "axiom":
        who, kind, args = rest.split(" ", 2)
        if kind == "received":
            jars = [f for f in os.listdir(os.path.join(side.work, "plugins")) if "axiom" in f.lower() and f.endswith(".jar")]
            return "axiom:" + args, axiom_client.received(side, BOTS[who], os.path.join(side.work, "plugins", jars[0]))
        axiom_client.send(side, BOTS[who], kind, json.loads(args))
        time.sleep(STEP_PAUSE)
    elif word == "movement":
        side.bots.send(f"movement {rest}")
        time.sleep(STEP_PAUSE)
    elif word == "fill":
        # After the teleport to the platform its chunks are still being generated; a fill that
        # comes too early fails on either server and leaves the platform out.
        end = time.time() + FILL_WAIT
        while True:
            start = len(side.server.text())
            side.server.send("fill " + rest)
            answer = None
            until = time.time() + 5
            while answer is None and time.time() < until:
                time.sleep(0.2)
                answer = FILL_ANSWER.search(side.server.text()[start:])
            if answer is None or answer.group(1) is None or time.time() >= end:
                break
            time.sleep(1)
    elif word == "join":
        prefix, count = rest.split()
        if not side.join_guests(prefix, int(count)):
            raise RuntimeError(side.error)
    elif word == "guests":
        # Like join, for bots that need not get in.
        prefix, count = rest.split()
        side.guests[prefix] = Bots(side.args.loadbot, side.port, os.path.join(side.work, f"guests-{prefix}.log"),
                                   int(count), prefix)
    elif word == "leave":
        side.guests.pop(rest).quit()
    elif word == "edit":
        path, _, change = rest.partition(" ")
        old, _, new = change.partition(" => ")
        full = os.path.join(side.work, path)
        with open(full) as fh:
            text = fh.read()
        if old not in text:
            raise RuntimeError(f"{path} has no {old!r}")
        with open(full, "w") as fh:
            fh.write(text.replace(old, new, 1))
    elif word == "more":
        side.bots.send(f"target {rest}")
        time.sleep(STEP_PAUSE)
    elif word == "rejoin":
        side.bots.quit()
        if not side.join_bots("rejoin.log"):
            raise RuntimeError(side.error)
    elif word == "relogin":
        older = side.bots
        joined = side.join_bots("relogin.log")
        older.quit()
        if not joined:
            raise RuntimeError(side.error)
    elif word in ("restart", "restart_online"):
        # The server saves, stops and starts again on the same folder (the bots join again): what
        # plugins load at the next start (Multiverse's worlds). A path given is deleted while the
        # server is stopped, as an admin removes a world folder. The earlier starts' logs stay in
        # server.log.1 and count for the errors of the run.
        # restart_online: the bots are still in the game as the server stops.
        if word == "restart":
            side.bots.quit()
        side.server.stop()
        if word == "restart_online":
            side.bots.quit()
        if rest:
            shutil.rmtree(os.path.join(side.work, rest))
        with open(side.server.logpath + ".1", "a") as out, open(side.server.logpath, errors="replace") as fh:
            out.write(fh.read())
        side.start()
        if not side.ready():
            raise RuntimeError(f"restart: {side.error}")
    elif word == "wait":
        time.sleep(float(rest))
    elif word == "await":
        # Until the probe's answer (as JSON) matches: what a plugin does a tick after a world
        # change or once chunks are loaded comes later on a busy machine. The step after it
        # records the state, also when the limit passed.
        limit, _, more = rest.partition(" ")
        query, _, rx = more.partition(" ~ ")
        end = time.time() + float(limit)
        while not re.search(rx, json.dumps(side.probe(query), sort_keys=True)) and time.time() < end:
            if side.server.proc.poll() is not None:
                break
            time.sleep(0.5)
    elif word == "timed":
        limit, who, more = rest.split(" ", 2)
        text, _, rx = more.partition(" ~ ")
        at, begun, seconds = len(side.server.text()), time.time(), None
        side.bots.send(f"say @{BOTS[who]} {text}")
        while seconds is None and time.time() < begun + float(limit) and side.server.proc.poll() is None:
            time.sleep(0.05)
            if re.search(rx, side.server.text()[at:]):
                seconds = round(time.time() - begun, 1)
        side.times[f"{text} ({len(side.times) + 1})"] = seconds
    elif word == "until":
        who, _, more = rest.partition(" ")
        m = re.match(r"(.*?)(?: (\d+))?$", more)
        rx, limit = re.compile(m.group(1)), float(m.group(2) or 20)
        end = time.time() + limit
        while time.time() < end:
            with side.bots.lock:
                if any(l["bot"] == BOTS[who] and rx.search(chat_text(l)) for l in side.bots.lines):
                    break
            time.sleep(0.3)
    elif word in ("chat", "view", "names", "tablist", "players", "skins"):
        everyone = [side.bots, *side.guests.values()]
        if word != "chat":
            for bots in everyone:
                bots.ask(word)
            time.sleep(STEP_PAUSE)
            end = time.time() + ANSWER_WAIT
            while not all(bots.answered() for bots in everyone) and time.time() < end:
                time.sleep(0.1)
        lines = [l for bots in everyone for l in bots.take()]
        if word != "players":
            lines = [l for l in lines if not PLAYERS_LINE.match(chat_text(l))]
        got = {}
        for l in lines:
            if l["kind"] == "tablist":
                # Only the newest header and footer: how often they are sent is timing.
                got[l["bot"]] = [x for x in got.get(l["bot"], []) if not x.startswith("tablist:")]
            text = chat_text(l)
            if not any(re.search(rx, text) for rx in drop):
                text = mask(text, masks)
                seen = got.setdefault(l["bot"], [])
                # An action bar a plugin refreshes every few ticks: how often is timing.
                if not (text.startswith("actionbar:") and seen and seen[-1] == text):
                    seen.append(text)
        apart = side.scenario.get("apart", [])
        if apart:
            got = {bot: sorted(seen, key=lambda t: any(re.search(rx, t) for rx in apart)) for bot, seen in got.items()}
        return word + ":" + rest, got
    elif word == "probe":
        label, _, query = rest.partition(" ")
        return label, side.probe(query)
    elif word == "run":
        label, _, command = rest.partition(" ")
        start = len(side.server.text())
        side.server.send(command)
        time.sleep(RUN_WAIT)
        return "console:" + label, console_lines(side.server.text()[start:], masks, drop)
    elif word == "data":
        label, _, target = rest.partition(" ")
        start = len(side.server.text())
        side.server.send("data get " + target)
        time.sleep(RUN_WAIT)
        lines = console_lines(side.server.text()[start:], masks, drop)
        return "data:" + label, [entity_data(l) for l in lines]
    elif word == "rcon":
        label, client, command = rest.split(" ", 2)
        if client not in side.rcon:
            side.rcon[client] = Rcon(side.port + RCON_PORTS)
        return "rcon:" + label, [mask(line.replace("§", "&"), masks)
                                  for line in side.rcon[client].run(command).split("\n")]
    elif word == "log":
        label, _, rx = rest.partition(" ")
        return "log:" + label, [l for l in console_lines(side.server.text(), masks, drop) if re.search(rx, l)]
    elif word == "files":
        # The names in a folder of the server (None if it is missing): what a plugin left on disk.
        label, _, path = rest.partition(" ")
        full = os.path.join(side.work, path)
        return "files:" + label, sorted(os.listdir(full)) if os.path.isdir(full) else None
    elif word == "motd":
        # Several requests: plugins may pick one of their entries at random.
        entries = [server_list(side.port) for _ in range(8)]
        return "motd:" + rest, sorted({json.dumps(e, sort_keys=True) for e in entries})
    else:
        raise ValueError(f"unknown step {s!r}")
    return None


# Console output lines: the log prefix of either server (time, thread, level, the layer's logger
# name) is cut; lines of logins, chat, commands of players, stack frames and the slow tick, task and
# overload warnings (timing only, like Paper's "Can't keep up") are left out.
LOG_PREFIX = re.compile(r"^\[\d\d:\d\d:\d\d(?: [A-Z]+)?\](?: \[[^\]]*/[A-Z]+\])?: (?:\[(?:open)?bukkit\] )?(?:System chat: )?")
LOG_NOISE = re.compile(r"issued server command|logged in|lost connection|UUID of player|Can't keep up|\[Not Secure\]"
                       r"|^\s+at |^\s*$|moved too quickly|Disconnecting|dropped \d+s after joining"
                       r"|synchronous chunk loads blocked the tick|stopped every world (for|\d+ more times)"
                       r"|ms on the server thread; further slow ones|more slow tasks of "
                       r"|^\*\*\* (Currently you are \d+ builds behind|It is highly recommended to download)"
                       r"|Map color cache build successfully|is overloaded \(|entity movement updates every")
RUN_WAIT = 4.0


def entity_data(line):
    """A line of `data get` with its SNBT read (compounds have no order), without Paper's own keys."""
    _, sep, text = line.partition(" has the following ")
    if not sep:
        return line
    return without_paper_keys(snbt.parse_snbt(text.partition(": ")[2]))


def without_paper_keys(data):
    if isinstance(data, dict):
        return {k: without_paper_keys(v) for k, v in data.items() if not snbt.PAPER_KEYS.search(k)}
    return [without_paper_keys(v) for v in data] if isinstance(data, list) else data


def console_lines(text, masks, drop=()):
    out = []
    for line in pt.strip_ansi(text).splitlines():
        line = LOG_PREFIX.sub("", line)
        if not LOG_NOISE.search(line) and not any(re.search(rx, line) for rx in drop):
            out.append(mask(line, masks))
    return out


PRELUDE = [
    "con op pt00000",
    "con gamemode creative pt00000",
    "con gamemode creative pt00001",
    "con tp pt00000 0.5 200 0.5",
    "con tp pt00001 3.5 200 0.5",
    "wait 3",
    "fill -4 199 -4 8 199 4 smooth_stone",
    # While the chunks were not there yet the bots may have fallen below the platform.
    "con tp pt00000 0.5 200 0.5",
    "con tp pt00001 3.5 200 0.5",
    "con effect give @a minecraft:saturation 1 20 true",
    "wait 5",
    "chat _prelude",
]


def run_side(side):
    """Starts the server, runs the prelude and the steps; the recorded results by label."""
    try:
        side.services.start()
        side.start()
        if not side.ready():
            return
        masks = side.scenario.get("mask", [])
        drop = side.scenario.get("drop", [])
        steps = side.scenario["steps"]
        if os.environ.get("OPENBUKKIT_OLDER_HOST"):
            left_out = side.scenario.get("not_on_older_host", [])
            steps = [s for s in steps if not any(re.search(rx, s) for rx in left_out)]
        for s in PRELUDE + steps + ["chat _end"]:
            if side.server.proc.poll() is not None:
                side.error = "server stopped"
                return
            r = step(side, s, masks, drop)
            if r and not r[0].split(":")[-1].startswith("_"):
                side.results[r[0]] = r[1]
    except Exception as e:  # noqa: BLE001 - a broken run is reported, the others go on
        side.error = f"harness: {e}"
    finally:
        side.stop()
        side.services.stop()
        text = side.server.text() if side.server else ""
        earlier = os.path.join(side.work, "server.log.1")
        if os.path.exists(earlier):
            with open(earlier, errors="replace") as fh:
                text = fh.read() + text
        side.log_text = text
        side.all_errors = [pt.strip_ansi(l).strip()[:300] for l in text.splitlines()
                           if "/ERROR]" in l or "ERROR]:" in l or l.startswith("Exception in thread")
                           or "PacketEvents caught an unhandled exception while calling your listener" in l
                           or "was refused (reason=" in l]
        side.errors = side.all_errors[:10]


def error_key(line, masks):
    """An error line without its log prefix, numbers and the logger names either server adds."""
    line = LOG_PREFIX.sub("", pt.strip_ansi(line))
    line = re.sub(r"^\[[\w .-]+\] ", "", line)
    return re.sub(r"\d+", "#", mask(line, masks))


def new_errors(paper, soul, masks):
    """The error lines of Soulshale's log that Paper's log has not (the plugin fails on both
    otherwise), without those the test setup causes (pt.ENVIRONMENT)."""
    seen = {error_key(l, masks) for l in paper.all_errors}
    out = []
    for l in soul.all_errors:
        if error_key(l, masks) not in seen and not pt.ENVIRONMENT.search(l) and l not in out:
            out.append(l)
    return out


# What Soulshale's log must never show in the release gate (--flows): a plugin call the host
# refused, a thread in a cycle of waits or waiting longer than 10 s for a world, a lock or a chunk
# (shorter waits are a slow tick: debug level, like Paper's "Can't keep up"), the watchdog, a crash
# and an emergency save. Paper logs none of these lines.
HAZARDS = [
    ("refused", re.compile(r"was refused \(reason=|not possible in this phase")),
    ("slow wait", re.compile(r"A thread waits longer than \d+ s")),
    ("watchdog", re.compile(r"has not responded for")),
    ("crash", re.compile(r"crash report|crash-\d{4}-|panicked at|Encountered an unexpected exception")),
    ("emergency save", re.compile(r"(?i)emergency save")),
]
# The probe's own reader thread (Baseline: a plugin thread reading positions) waits for busy
# worlds by design; its waits are the harness's, not a plugin's.
OWN_THREAD = re.compile(r"\[probe position [^\]]*/WARN\]")
# A GrimAC alert as its console prints it: "<player> failed <check> (x<n>)".
GRIM_FLAG = re.compile(r"\w+ failed ([\w-]+) \(x\d+")


def hazards(side, masks):
    """The HAZARDS lines of a server's log, one per kind and text (numbers masked)."""
    out = []
    for line in side.log_text.splitlines():
        if OWN_THREAD.search(line):
            continue
        for kind, rx in HAZARDS:
            if rx.search(line):
                key = f"{kind}: {error_key(line, masks)[:240]}"
                if key not in out:
                    out.append(key)
    if side.hung:
        out.append("hang: the server did not stop within 60 s")
    return out


def grim_flags(side):
    """The checks GrimAC flagged in a server's log (which bot is timing: both bots do the same)."""
    return {m.group(1) for m in GRIM_FLAG.finditer(pt.strip_ansi(side.log_text))}


def compare(paper, soul):
    """Labels whose results differ: {label: (paper, soulshale)}. A label the scenario names in
    "deviations" is not compared with Paper: Soulshale's result (as JSON) must match every regex
    of its "expect" instead."""
    diffs = {}
    deviations = soul.scenario.get("deviations", {})
    for label in paper.results.keys() | soul.results.keys():
        a, b = paper.results.get(label), soul.results.get(label)
        if label in deviations:
            got = json.dumps(b, sort_keys=True)
            missing = [rx for rx in deviations[label]["expect"] if not re.search(rx, got)]
            if missing:
                diffs[label] = ({"expected": missing}, b)
        elif a != b:
            diffs[label] = (a, b)
    return diffs


def unmet(scenario, soul):
    """The scenario's "expect" labels whose Soulshale result (as JSON) misses one of its regular
    expressions, with or without a reference: {label: ({"expected": missing}, result)}."""
    out = {}
    for label, wanted in scenario.get("expect", {}).items():
        got = soul.results.get(label)
        missing = [rx for rx in wanted if not re.search(rx, json.dumps(got, sort_keys=True))]
        if missing:
            out[label] = ({"expected": missing}, got)
    return out


def run_scenario(args, scenario, jars, port):
    paper = Side("paper", args, scenario, jars, port)
    soul = Side("soulshale", args, scenario, jars, port + 1)
    # "no_reference": Paper cannot even start with the scenario's plugins; Soulshale runs alone.
    alone = scenario.get("no_reference")
    threads = [threading.Thread(target=run_side, args=(s,)) for s in ((soul,) if alone else (paper, soul))]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    out = {"name": scenario["name"], "plugins": scenario["plugins"],
           "paper_error": paper.error,
           "soulshale_error": soul.error, "paper_errors": paper.errors, "soulshale_errors": soul.errors,
           "paper_plugins": paper.plugin_problem, "soulshale_plugins": soul.plugin_problem,
           "paper": paper.results, "soulshale": soul.results,
           "times": {k: (paper.times.get(k), v) for k, v in soul.times.items()}}
    # A side that did not run, or a reference that does not run the scenario's plugins, leaves
    # nothing to compare: never a pass.
    if args.flows:
        out["hazards"] = hazards(soul, scenario.get("mask", []))
        out["flags"] = sorted(grim_flags(soul) - grim_flags(paper))
    failed = [f"{name} run failed: {e}" for name, e in (("Paper", paper.error), ("Soulshale", soul.error)) if e]
    unsupported = scenario.get("unsupported")
    if unsupported and not all(s.plugin_problem and s.server and re.search(unsupported["log"], s.server.text())
                               for s in (paper, soul)):
        unsupported = None
    gap = alone
    if not unsupported and not alone and scenario.get("reference_gap"):
        when = scenario.get("gap_when")
        holds = re.search(when[1], json.dumps(paper.results.get(when[0]))) if when else paper.plugin_problem
        gap = scenario["reference_gap"] if holds else None
    if paper.plugin_problem and not gap and not unsupported:
        failed.append(f"Paper (the reference) has plugins not running: {paper.plugin_problem}")
    if failed:
        out["status"] = "broken"
        out["error"] = "; ".join(failed)
        return out
    out["new_errors"] = new_errors(paper, soul, scenario.get("mask", []))
    if unsupported:
        # The plugin refuses this Minecraft version on both servers: nothing runs to compare.
        out["unsupported"] = unsupported["why"]
        out["diffs"] = {}
        out["status"] = "errors" if out["new_errors"] else "unsupported"
        return out
    if gap:
        # Soulshale alone: its plugins run, and no probe answers an error.
        out["reference_gap"] = gap
        out["diffs"] = {label: (None, v) for label, v in soul.results.items() if isinstance(v, dict) and "error" in v}
        status = "no-reference"
    else:
        out["diffs"] = compare(paper, soul)
        status = "pass"
    out["diffs"].update(unmet(scenario, soul))
    if soul.plugin_problem:
        out["diffs"]["_plugins"] = (paper.plugin_problem, soul.plugin_problem)
    out["status"] = "differs" if out["diffs"] else "errors" if out["new_errors"] else status
    if out["status"] == status and (out.get("hazards") or out.get("flags")):
        out["status"] = "hazards"
    return out


def findings(r):
    """The release gate's findings of a scenario result: "<scenario> | <kind>: <detail>"."""
    keys = [f"broken: {r['error']}"] if r["status"] == "broken" else []
    keys += [f"hazard: {h}" for h in r.get("hazards", [])]
    keys += [f"flag: {f}" for f in r.get("flags", [])]
    keys += [f"error: {error_key(e, [])}" for e in r.get("new_errors", [])]
    keys += [f"diff: {label}" for label in sorted(r.get("diffs", {}))]
    return [f"{r['name']} | {k}" for k in keys]


def load_known(path):
    """The registered findings of the release gate: [(regex, reason)] (tab separated lines)."""
    out = []
    with open(path) as fh:
        for line in fh:
            if line.strip() and not line.startswith("#"):
                rx, _, why = line.rstrip("\n").partition("\t")
                out.append((re.compile(rx), why))
    return out


def classify(results, known):
    """Marks each finding of the release gate known (a registered line matches its key) or new;
    a scenario whose findings are all known gets the status "known". The registered lines that
    matched nothing (their cause is fixed: remove them)."""
    used = set()
    for r in results:
        if r["status"] in ("pass", "skip") + GAP_STATUSES:
            continue
        r["known"], r["unregistered"] = [], []
        for key in findings(r):
            hit = next(((i, why) for i, (rx, why) in enumerate(known) if rx.search(key)), None)
            if hit:
                used.add(hit[0])
                r["known"].append(f"{key} ({hit[1]})")
            else:
                r["unregistered"].append(key)
        if r["known"] and not r["unregistered"]:
            r["status"] = "known"
    return [known[i][1] for i in range(len(known)) if i not in used]


# ---------------------------------------------------------------- templates

def paper_template(args, jar=None, name="paper-template"):
    """A Paper directory after one start: its libraries, patched jar and generated world."""
    jar = jar or args.paper
    template = os.path.join(args.out, name)
    # The template of another Paper jar (an earlier reference version) or seed is made again.
    stamp = os.path.join(template, "paper.source")
    source = f"{os.path.realpath(jar)} seed {pt.SEED}"
    if os.path.isdir(os.path.join(template, "world")) and os.path.exists(stamp):
        with open(stamp) as fh:
            if fh.read() == source:
                return template
    log("first Paper run: unpacking Paper and generating the world ...")
    shutil.rmtree(template, ignore_errors=True)
    os.makedirs(os.path.join(template, "plugins"))
    shutil.copy2(jar, os.path.join(template, "paper.jar"))
    if getattr(args, "mojang", None):
        # Mojang's server jar from the cache: Paper's launcher downloads it otherwise.
        os.makedirs(os.path.join(template, "cache"))
        shutil.copy2(args.mojang[1], os.path.join(template, "cache", f"mojang_{args.mojang[0]}.jar"))
    with open(os.path.join(template, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port) + "gamemode=survival\nwhite-list=false\nenforce-whitelist=false\n")
    with open(os.path.join(template, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    with open(os.path.join(template, "server.log"), "w") as logf:
        p = subprocess.Popen([os.path.join(args.java_home, "bin", "java"), "-Xmx1G", "-jar", "paper.jar", "--nogui"],
                             cwd=template, stdin=subprocess.PIPE, stdout=logf, stderr=subprocess.STDOUT, text=True)
        end = time.time() + 600
        while time.time() < end and p.poll() is None:
            with open(os.path.join(template, "server.log"), errors="replace") as fh:
                if re.search(r"Done \(", fh.read()):
                    break
            time.sleep(1)
        p.stdin.write("stop\n")
        p.stdin.flush()
        p.wait(120)
    if not os.path.isdir(os.path.join(template, "world")):
        sys.exit(f"the Paper template run failed, see {template}/server.log")
    with open(stamp, "w") as fh:
        fh.write(source)
    return template


def soulshale_template(args):
    """The plugin test's template (world, Vanilla data, layer libraries) in this layout."""
    ns = argparse.Namespace(server=args.server, ready=args.ready, loadbot=args.loadbot, layer=args.layer, probe=args.probe,
                            out=os.path.join(args.out, "soulshale"), port=args.port, start_timeout=args.start_timeout,
                            max_commands=0)
    os.makedirs(ns.out, exist_ok=True)
    pt.prepare_template(ns)
    template = os.path.join(args.out, "soulshale-template")
    if not os.path.isdir(template):
        os.makedirs(template)
        os.symlink(os.path.abspath(ns.world), os.path.join(template, "world"))
        os.symlink(os.path.abspath(ns.server_cache), os.path.join(template, "cache"))
        os.symlink(os.path.abspath(ns.libraries), os.path.join(template, "layer-libraries"))
    return template


# ---------------------------------------------------------------- re-test of the known gaps

def unreachable(name, scenario, what, e):
    """The result of a re-test whose version lookup or download failed: nothing was compared. "gone"
    when the address is no more (the source in the lock file must be changed), else "unreachable"."""
    gone = getattr(e, "code", None) in (404, 410)
    out = {"name": name, "plugins": scenario["plugins"] if scenario else [], "status": "gone" if gone else "unreachable",
           "error": f"not compared, {what}: {e}"}
    if scenario:
        out["retest_of"] = scenario["name"]
    return out


def newest_paper(args):
    """Paper's newest build of --paper-version if it is newer than --paper-build: (build, verified jar)."""
    builds = [b for b in pt.http_json(PAPER_BUILDS.format(args.paper_version)) if isinstance(b.get("id"), int)]
    newest = max(builds, key=lambda b: b["id"], default=None)
    if newest is None or newest["id"] <= args.paper_build:
        return None
    download = newest["downloads"]["server:default"]
    digest = download["checksums"]["sha256"]
    jar = plugin_lock.fetch_verified(download["url"], digest, os.path.join(args.cache, "paper", f"paper-{digest}.jar"))
    return newest["id"], jar


def retests(args, catalogue, gaps, results):
    """The scenarios whose reference_gap or unsupported marker held, once more with Paper's newest
    build and their plugins' newest versions (the hangar and modrinth pins, as --pin would renew
    them) where these are newer than the pins: [(scenario, jars, args)]. What cannot be looked up
    becomes a result of its own (unreachable)."""
    if not gaps:
        return []
    ns = args
    try:
        paper = newest_paper(args)
    except Exception as e:  # noqa: BLE001 - reported, the plugin re-tests go on
        results.append(unreachable("Re-test with the newest Paper build", None, f"Paper {args.paper_version}", e))
        paper = None
    if paper:
        ns = argparse.Namespace(**vars(args))
        ns.paper_template = paper_template(args, paper[1], "paper-template-newest")
    lock = plugin_lock.load(args.lock)
    out = []
    for s in gaps:
        row = next(r for r in results if r["name"] == s["name"])
        names = [p for p in s["plugins"] if ":" not in p]
        try:
            newer = plugin_lock.pin(copy.deepcopy(lock), names)
        except Exception as e:  # noqa: BLE001 - reported, the other scenarios go on
            results.append(unreachable(f"{s['name']} (newest)", s, "newest plugin versions", e))
            continue
        what = ([f"Paper build {paper[0]}"] if paper else []) + [
            f"{k} {e.get('version', '')}" for k, e in sorted(newer.items()) if e.get("url") != lock.get(k, {}).get("url")]
        if not what:
            row["retest"] = "nothing newer than the pins"
            continue
        row["retest"] = "re-tested with " + ", ".join(what)
        retest = dict(s, name=f"{s['name']} (newest: {', '.join(what)})", retest_of=s["name"])
        jars, why = resolve_jars(ns, plugin_lock.LockedStore(args.cache, newer, args.java_home), catalogue, s)
        if why:
            results.append({"name": retest["name"], "plugins": s["plugins"], "status": "broken",
                            "retest_of": s["name"], "error": why})
        else:
            out.append((retest, jars, ns))
    return out


# ---------------------------------------------------------------- main

def resolve_jars(args, store, catalogue, scenario):
    jars, gots = [], []
    for n in scenario.get("native", []):
        # Soulshale plugin packages, from the lock only (built from their pinned source).
        entry = plugin_lock.entry_for(plugin_lock.load(args.lock), n)
        if entry is None:
            return None, f"{n}: not in {args.lock}"
        try:
            jars.append(plugin_lock.jar(n, entry, args.cache, args.java_home))
        except Exception as e:  # noqa: BLE001 - a broken download or build skips the scenario with the reason
            return None, f"{n}: {e}"
    for n in scenario["plugins"]:
        if n.startswith("local:"):
            jar = os.path.join(args.local, n[len("local:"):] + ".jar")
            if not os.path.exists(jar):
                return None, f"{n}: not built"
            jars.append(jar)
            continue
        if isinstance(store, plugin_lock.LockedStore):
            got = store.lookup(n)
        else:
            entry = next((c for c in catalogue if pt.norm(c["title"]) == pt.norm(n) or pt.norm(c["slug"]) == pt.norm(n)),
                         None) or pt.find_by_name(n)
            got = store.fetch(entry) if entry else {"skip": "not found"}
        if "jar" not in got:
            return None, f"{n}: {got['skip']}"
        gots.append((n, got))
    # The dependencies after all named plugins: one of them may provide another's dependency.
    own = pt.provided([got for _, got in gots])
    # Plugins the layer provides itself in this setup (its own voicechat API next to Soulshale
    # Voice): a dependency on them takes no jar.
    provided = {pt.norm(n) for n in scenario.get("layer_provides", [])}
    for n, got in gots:
        more, why = store.closure(got, own, provided)
        if why:
            return None, f"{n}: {why}"
        jars += [j for j in more if j not in jars]
    why = pt.double_provider([j for j in jars if not j.endswith(".soul")])
    return (None, why) if why else (jars, None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--ready", default=pt.READY, help="regular expression of the host's log line once it runs")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True)
    ap.add_argument("--local", default="", help="folder of the local test plugins (local:<name>.jar)")
    ap.add_argument("--paper", required=True, help="the Paper server jar")
    ap.add_argument("--paper-version", default="", help="its Minecraft version (for the report)")
    ap.add_argument("--paper-build", type=int, default=0, help="its build (the suite re-tests the known gaps on newer ones)")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--catalogue", default="", help="catalogue.json of the plugin test (else searched by name)")
    ap.add_argument("--jobs", type=int, default=3, help="scenarios at the same time (two servers each)")
    ap.add_argument("--port", type=int, default=30900)
    ap.add_argument("--only", default="", help="comma separated scenario names")
    ap.add_argument("--start-timeout", type=int, default=240)
    ap.add_argument("--suite", action="store_true",
                    help="the fixed set (scenarios.SUITE) with the pinned jars of --lock only; exit 1 unless all pass")
    ap.add_argument("--flows", action="store_true",
                    help="the release gate (scenarios.FLOWS) with the pinned jars of --lock; exit 1 on a finding"
                         " not registered in --known")
    ap.add_argument("--known", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "flows-known.txt"))
    ap.add_argument("--lock", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "plugins.lock.json"))
    ap.add_argument("--pin", action="store_true", help="renew --lock for the fixed set (see plugin_lock.py) and stop")
    args = ap.parse_args()
    pt.run_gate()
    if args.pin:
        names = sorted({p for s in sc.SCENARIOS + sc.FLOWS if s["name"] in sc.SUITE or s in sc.FLOWS
                        for p in s["plugins"] if ":" not in p})
        lock = plugin_lock.load(args.lock) if os.path.exists(args.lock) else {}
        plugin_lock.save(args.lock, plugin_lock.pin(lock, names))
        return
    pt.CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)
    catalogue = []
    if args.catalogue and os.path.exists(args.catalogue):
        with open(args.catalogue) as fh:
            catalogue = json.load(fh)
    scenarios = sc.SCENARIOS
    if args.suite:
        scenarios = [s for s in scenarios if s["name"] in sc.SUITE]
    if args.flows:
        scenarios = sc.FLOWS
    if args.only:
        wanted = {pt.norm(x) for x in args.only.split(",")}
        scenarios = [s for s in scenarios if pt.norm(s["name"]) in wanted]
    args.paper_template = paper_template(args)
    args.soulshale_template = soulshale_template(args)
    if args.suite or args.flows:
        store = plugin_lock.LockedStore(args.cache, plugin_lock.load(args.lock), args.java_home)
    else:
        store = pt.Store(os.path.join(args.cache, "plugin-test"))
    results = []
    todo = []
    for s in scenarios:
        jars, why = resolve_jars(args, store, catalogue, s)
        if why:
            results.append({"name": s["name"], "plugins": s["plugins"], "status": "skip", "skip": why})
        else:
            todo.append((s, jars, args))
    log(f"running {len(todo)} scenarios, {args.jobs} at a time ...")
    ports = [args.port + 2 + 2 * i for i in range(args.jobs)]
    lock = threading.Lock()

    def one(item):
        s, jars, a = item
        with lock:
            port = ports.pop()
        try:
            r = run_scenario(a, s, jars, port)
        finally:
            with lock:
                ports.append(port)
        if "retest_of" in s:
            r["retest_of"] = s["retest_of"]
        log(f"{r['status']:>10}  {s['name']}")
        if r["status"] == "pass" and os.environ.get("SCENARIO_DROP_PASSED") == "1":
            shutil.rmtree(scenario_dir(a, s), ignore_errors=True)
        return r

    with concurrent.futures.ThreadPoolExecutor(args.jobs) as ex:
        results += list(ex.map(one, todo))
        if args.suite:
            held = {r["name"] for r in results if r["status"] in GAP_STATUSES}
            results += list(ex.map(one, retests(args, catalogue, [s for s, _, _ in todo if s["name"] in held], results)))
    order = {s["name"]: i for i, s in enumerate(sc.SCENARIOS + sc.FLOWS)}
    results.sort(key=lambda r: (order.get(r.get("retest_of", r["name"]), 999), "retest_of" in r))
    stale = classify(results, load_known(args.known)) if args.flows else []
    report(args, results, stale)
    broken = [r for r in results if r["status"] == "broken"]
    for r in broken:
        log(f"FAILED {r['name']}: {r['error']}")
    for r in results:
        if r["status"] == "no-reference":
            log(f"no reference for {r['name']} ({r['reference_gap']}): Soulshale side checked alone")
        elif r["status"] == "unsupported":
            log(f"unsupported: {r['name']} ({r['unsupported']}): nothing to compare")
    for r in results:
        if r["status"] == "gone":
            log(f"FAILED {r['name']}: {r['error']}: change the source in {os.path.basename(args.lock)}")
        elif r["status"] == "unreachable":
            log(f"NOT COMPARED {r['name']}: {r['error']}")
    # A marker that no longer holds with newer versions: renew the pins, then adjust the marker.
    closed = [r for r in results
              if "retest_of" in r and r["status"] not in GAP_STATUSES + NOT_COMPARED + ("broken",)]
    for r in closed:
        log(f"FAILED {r['name']}: the known gap of {r['retest_of']} no longer holds ({r['status']}): renew the pins "
            "(scripts/scenario-test.sh --pin, nms/paper.txt) and adjust its marker in scripts/scenarios.py")
    if args.flows:
        for r in results:
            for key in r.get("unregistered", []):
                log(f"FAILED {key}")
        for why in stale:
            log(f"registered but not seen (fixed? remove it from {args.known}): {why}")
        # A scenario skipped (a pinned jar missing) is not checked: also a failure.
        if any(r["status"] not in ("pass", "known") + GAP_STATUSES for r in results):
            sys.exit(1)
        return
    # A re-test that a passing outage kept from running is named above; the pinned versions were compared.
    if broken or closed or args.suite and any(r["status"] not in ("pass", "unreachable") + GAP_STATUSES for r in results):
        sys.exit(1)


def short(v, n=300):
    s = json.dumps(v, ensure_ascii=False) if not isinstance(v, str) else v
    return (s if len(s) <= n else s[:n] + " ...").replace("|", "\\|").replace("\n", " ")


def report(args, results, stale=()):
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(results, fh, indent=1, ensure_ascii=False)
    count = {}
    for r in results:
        count[r["status"]] = count.get(r["status"], 0) + 1
    title = ": fixed set" if args.suite else ": plugin flows (release gate)" if args.flows else ""
    lines = [f"# Scenario test (Paper {args.paper_version} vs. Soulshale){title}", "",
             ", ".join(f"{v} {k}" for k, v in sorted(count.items())), "",
             "| Scenario | Plugins | Status | Differences |", "|---|---|---|---|"]
    for r in results:
        if r["status"] == "skip":
            detail = r["skip"]
        elif r["status"] in ("broken",) + NOT_COMPARED:
            detail = r["error"]
        else:
            detail = ", ".join(sorted(r.get("diffs", {})))
            if r.get("new_errors"):
                detail = (detail + "; " if detail else "") + f"{len(r['new_errors'])} errors only on Soulshale"
            if r.get("reference_gap"):
                detail = f"no reference: {r['reference_gap']}" + ("; " + detail if detail else "")
            if r.get("unsupported"):
                detail = f"unsupported: {r['unsupported']}" + ("; " + detail if detail else "")
            if r.get("hazards") or r.get("flags"):
                detail = (detail + "; " if detail else "") + "; ".join(r.get("hazards", [])[:3] + [
                    f"Grim flags only on Soulshale: {', '.join(r['flags'])}"] * bool(r.get("flags")))
            if r.get("retest"):
                detail += f" ({r['retest']})"
        lines.append(f"| {r['name']} | {', '.join(r['plugins'])} | {r['status']} | {short(detail)} |")
    timed = [(r["name"], k, *v) for r in results for k, v in r.get("times", {}).items()]
    if timed:
        lines += ["", "## Seconds a step took (not compared)", "", "| Scenario | Step | Paper | Soulshale |", "|---|---|---|---|"]
        lines += [f"| {name} | `{k}` | {paper} | {soul} |" for name, k, paper, soul in timed]
    errors = [r for r in results if r.get("new_errors")]
    if errors:
        lines += ["", "## Errors only Soulshale logged", ""]
        for r in errors:
            lines += [f"### {r['name']}", ""] + [f"- `{short(e, 300)}`" for e in r["new_errors"][:15]] + [""]
    gate = [r for r in results if r.get("known") or r.get("unregistered")]
    if gate:
        lines += ["", "## Release gate findings", ""]
        for r in gate:
            lines += [f"- NEW `{short(k, 400)}`" for k in r["unregistered"]]
            lines += [f"- known `{short(k, 400)}`" for k in r["known"]]
    if stale:
        lines += ["", "## Registered but not seen (fixed? remove the line)", ""] + [f"- {short(w)}" for w in stale]
    if args.suite or args.flows:
        lock = plugin_lock.load(args.lock)
        lines += ["", "## Pinned plugins", "", "| Plugin | Version | SHA-256 |", "|---|---|---|"]
        lines += [f"| {k} | {e.get('version', '')} | `{e.get('sha256', '')[:16]}` |" for k, e in sorted(lock.items())]
    lines += ["", "## Differences", ""]
    for r in results:
        for label, (a, b) in sorted(r.get("diffs", {}).items()):
            lines += [f"### {r['name']}: {label}", "", f"- Paper: `{short(a, 1500)}`",
                      f"- Soulshale: `{short(b, 1500)}`", ""]
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    print("\n".join(lines[:3]))
    print(f"report: {os.path.join(args.out, 'report.md')}")


if __name__ == "__main__":
    main()
