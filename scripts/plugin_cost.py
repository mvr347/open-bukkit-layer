# SPDX-License-Identifier: Apache-2.0
"""What Paper plugins cost on Soulshale through this layer (scripts/plugin-cost.sh): memory, tick
time and the cost of a synchronous, cancellable event, one server after the other on one machine.

Cases (--cases): ``bare`` Soulshale without the layer and without plugins; ``layer`` Soulshale
with the layer and VBench only; ``mix`` Soulshale with the layer, a typical plugin mix (--mix,
from scripts/plugins.lock.json) and VBench; ``paper`` and ``paper-mix`` the same on Paper.

Each case: the server starts in the template world of the scenario test (the probe's bot checks
that every plugin is enabled, then leaves); after --idle-settle seconds empty it is measured idle,
then with each --steps count of load bots (walking at random, chatting), each after --settle
seconds for --hold seconds: `/tick query` every 5 s (p50/p95 per query window; the median of the
windows and their range), the process's CPU time, its RSS and, when it runs in a systemd scope,
its cgroup memory (sampled every 2 s); after each phase `/vbench mem` reads the Java heap (in use,
after a full collection, committed, limit). Then, with the bots gone, `/vbench events` measures
`Damageable.damage` with the listeners of the case, then three times with one trivial
EntityDamageEvent listener more and without it again (see examples/bench).

--limit KEY=VALUE (repeatable, e.g. CPUQuota=100% MemoryMax=1G MemorySwapMax=0) and --weight
start the server in a transient systemd scope with those properties (the load bots stay outside
it). --heap sets the layer's jvm.max-heap (MiB) and Paper's -Xmx. --pressure-max pauses on a machine
that thrashes. --repeat runs the
case list that many times (interleaved; a case may also be listed twice). Report in <out>/report.md and report.json.
"""

import argparse
import json
import os
import platform
import re
import shlex
import shutil
import statistics
import subprocess
import sys
import time

import load_bench as lb
import plugin_lock
import plugin_test as pt
import scenario_test as st

MIX = ("LuckPerms,Vault,EssentialsX,EssentialsX Chat,PlaceholderAPI,WorldEdit,WorldGuard,Multiverse-Core,"
       "CommandPanels")
# case: (server kind, with the layer, with the plugin mix)
CASES = {
    "bare": ("soulshale", False, False),
    "layer": ("soulshale", True, False),
    "mix": ("soulshale", True, True),
    "paper": ("paper", True, False),
    "paper-mix": ("paper", True, True),
}
MEM = re.compile(r"vbench mem: heap used ([\d.]+) MiB, after GC ([\d.]+) MiB, committed ([\d.]+) MiB, "
                 r"max ([\d.]+) MiB, gc (\S+)")
EVENT = re.compile(r"vbench (Damageable\.damage .+?): ([\d.]+) ns \(range ([\d.]+)-([\d.]+)\)")
EVENT_INFO = re.compile(r"vbench events: (.+)$", re.M)
JVM = re.compile(r"(JVM memory: .*)$", re.M)


class CostSide(st.Side):
    """A side of the scenario test, also without the layer, optionally in a systemd scope."""

    def __init__(self, case, args, jars, port):
        self.case = case
        self.kind_, self.layer, _ = CASES[case]
        super().__init__(self.kind_, args, {"name": f"cost-{case}", "bots": 1}, jars, port)

    def prepare(self, jars):
        super().prepare(jars)
        plugins = os.path.join(self.work, "plugins")
        if self.kind == "soulshale" and not self.layer:
            shutil.rmtree(os.path.join(plugins, "openbukkit"))
            for f in os.listdir(plugins):
                if f.endswith(".jar"):
                    os.remove(os.path.join(plugins, f))
            with open(os.path.join(self.work, "soulshale.toml"), "w") as fh:
                fh.write('profile = "paper"\n')
        elif self.kind == "soulshale" and self.args.heap:
            with open(os.path.join(plugins, "openbukkit", "config.toml"), "w") as fh:
                fh.write(f"[jvm]\nmax-heap = {self.args.heap}\n")
        with open(os.path.join(self.work, "server.properties"), "a") as fh:
            fh.write(f"max-players={max(self.args.steps + [0]) + 10}\n")

    def start(self):
        if self.kind == "paper":
            heap = f"{self.args.heap}M" if self.args.heap else self.args.paper_heap
            cmd = [os.path.join(self.args.java_home, "bin", "java"), f"-Xmx{heap}", "-jar", "paper.jar", "--nogui"]
        else:
            cmd = shlex.split(self.args.server)
        if self.args.limit or self.args.weight:
            props = [f"CPUWeight={self.args.weight or 100}"] + self.args.limit
            cmd = ["systemd-run", "--scope", "--quiet", "--collect",
                   f"--unit=plugin-cost-{self.port}-{int(time.time())}"] + [a for p in props for a in ("-p", p)] + ["--"] + cmd
        self.server = pt.Server.__new__(pt.Server)
        self.server.workdir, self.server.port = self.work, self.port
        self.server.logpath = os.path.join(self.work, "server.log")
        self.server.logfile = open(self.server.logpath, "w")
        self.server.proc = subprocess.Popen(cmd, cwd=self.work, stdin=subprocess.PIPE, stdout=self.server.logfile,
                                            stderr=subprocess.STDOUT, text=True)

    def ready(self):
        if self.kind == "soulshale" and not self.layer:
            if not self.server.wait_for(self.args.ready, self.args.start_timeout):
                self.error = "server did not start"
                return False
            return True
        return super().ready()


def cgroup_dir(pid):
    """The cgroup v2 directory of a process."""
    with open(f"/proc/{pid}/cgroup") as fh:
        for line in fh:
            if line.startswith("0::"):
                return "/sys/fs/cgroup" + line.strip()[3:]
    return None


def read_mib(path):
    try:
        with open(path) as fh:
            return round(int(fh.read().split()[0]) / 1048576, 1)
    except (OSError, ValueError, IndexError):
        return None


def spread(values):
    """Median and range of a list, rounded."""
    if not values:
        return None, None
    return round(statistics.median(values), 2), [round(min(values), 2), round(max(values), 2)]


def hold(side, seconds, scoped):
    """Tick query windows, CPU, RSS and cgroup memory over `seconds`."""
    server, pid = side.server, side.server.proc.pid
    cg = cgroup_dir(pid) if scoped else None
    start_text = len(server.text())
    cpu0, t0 = lb.proc_cpu_s(pid), time.time()
    rss, cgm, queries, next_query = [], [], 0, t0
    while time.time() - t0 < seconds:
        if server.proc.poll() is not None:
            raise RuntimeError("the server stopped")
        if time.time() >= next_query:
            server.send("tick query")
            queries += 1
            next_query += 5
        rss.append(lb.proc_mem_mib(pid)[0])
        if cg:
            cgm.append(read_mib(os.path.join(cg, "memory.current")))
        time.sleep(2)
    cpu1, t1 = lb.proc_cpu_s(pid), time.time()
    time.sleep(1)
    text = pt.strip_ansi(server.text()[start_text:])
    windows = [tuple(map(float, m.groups())) for m in lb.QUERY.finditer(text)]
    if len(windows) < queries // 2:
        raise RuntimeError(f"{len(windows)} answers to {queries} tick queries")
    p50, p50_range = spread([w[0] for w in windows])
    p95, p95_range = spread([w[1] for w in windows])
    result = {"mspt_p50": p50, "mspt_p50_range": p50_range, "mspt_p95": p95, "mspt_p95_range": p95_range,
              "windows": len(windows), "cpu_cores": round((cpu1 - cpu0) / (t1 - t0), 3),
              "rss_mib": round(statistics.mean(rss), 1), "rss_max_mib": max(rss)}
    if cgm and None not in cgm:
        result.update({"cgroup_mib": round(statistics.mean(cgm), 1), "cgroup_max_mib": max(cgm),
                       "cgroup_peak_mib": read_mib(os.path.join(cg, "memory.peak"))})
    return result


def vbench(side, word, done, timeout):
    """Runs `/vbench <word>` and returns the log text it wrote."""
    mark = len(side.server.text())
    side.server.send(f"vbench {word}")
    if not side.server.wait_for(done, timeout):
        raise RuntimeError(f"/vbench {word} did not finish within {timeout} s")
    time.sleep(0.5)
    return pt.strip_ansi(side.server.text()[mark:])


def heap(side, args):
    if side.kind == "soulshale" and not side.layer:
        return None
    m = MEM.search(vbench(side, "mem", r"vbench mem:", 60))
    return {"used_mib": float(m.group(1)), "live_mib": float(m.group(2)), "committed_mib": float(m.group(3)),
            "max_mib": float(m.group(4)), "gc": m.group(5)} if m else None


def memory_pressure():
    """The share of the last 10 s in which every task waited for memory (/proc/pressure/memory)."""
    try:
        with open("/proc/pressure/memory") as fh:
            for line in fh:
                if line.startswith("full"):
                    return float(line.split()[1].split("=")[1])
    except (OSError, ValueError, IndexError):
        pass
    return 0.0


def wait_for_memory(args):
    """Waits while the machine thrashes (memory pressure above --pressure-max), at most 30 min."""
    if not args.pressure_max:
        return
    end = time.time() + 1800
    while memory_pressure() > args.pressure_max:
        if time.time() > end:
            raise RuntimeError(f"memory pressure above {args.pressure_max} for 30 min")
        pt.log(f"memory pressure {memory_pressure()} above {args.pressure_max}: waiting ...")
        time.sleep(30)


def phase(side, args, name, seconds, scoped):
    wait_for_memory(args)
    result = hold(side, seconds, scoped)
    result["memory_pressure_end"] = memory_pressure()
    result["heap"] = heap(side, args)
    pt.log(f"{side.case} {name}: {result}")
    return result


def measure(args, side, scoped):
    phases = {}
    time.sleep(args.idle_settle)
    phases["idle"] = phase(side, args, "idle", args.hold, scoped)
    load = None
    try:
        for n in args.steps:
            if load is None:
                load = lb.Load(args.loadbot, side.port, os.path.join(side.work, "load.log"), n, args.chat_interval)
            else:
                load.proc.stdin.write(f"target {n}\n")
                load.proc.stdin.flush()
            end = time.time() + args.join_timeout
            while load.online < n and time.time() < end and load.proc.poll() is None:
                time.sleep(1)
            if load.online < n:
                raise RuntimeError(f"{load.online} of {n} load bots online after {args.join_timeout} s")
            time.sleep(args.settle)
            phases[f"{n} bots"] = phase(side, args, f"{n} bots", args.hold, scoped)
            if load.online < n:
                raise RuntimeError(f"only {load.online} of {n} load bots stayed online")
    finally:
        if load:
            load.quit()
    events = None
    if side.layer and not args.no_events:
        time.sleep(5)
        text = vbench(side, "events", r"vbench events done", args.events_timeout)
        events = {m.group(1): {"ns": float(m.group(2)), "range": [float(m.group(3)), float(m.group(4))]}
                  for m in EVENT.finditer(text)}
        events["info"] = list(dict.fromkeys(m.group(1).strip() for m in EVENT_INFO.finditer(text)
                                            if m.group(1).strip() != "done"))
        pt.log(f"{side.case} events: {events}")
    return phases, events


def run_case(args, case, jars):
    wait_for_memory(args)
    side = CostSide(case, args, jars, args.port + 2)
    scoped = bool(args.limit or args.weight)
    t0 = time.time()
    side.start()
    try:
        if not side.ready():
            raise RuntimeError(side.error)
        started_s = round(time.time() - t0, 1)
        if side.plugin_problem:
            raise RuntimeError(side.plugin_problem)
        if side.bots:
            side.bots.quit()
            side.bots = None
        phases, events = measure(args, side, scoped)
        log = pt.strip_ansi(side.server.text())
        jvm = JVM.search(log)
        return {"start_s": started_s, "phases": phases, "events": events, "jvm": jvm.group(1) if jvm else None}
    finally:
        side.stop()


def machine():
    model = ""
    with open("/proc/cpuinfo") as fh:
        for line in fh:
            if line.startswith("model name"):
                model = line.split(":", 1)[1].strip()
                break
    mem = None
    with open("/proc/meminfo") as fh:
        for line in fh:
            if line.startswith("MemTotal"):
                mem = round(int(line.split()[1]) / 1048576, 1)
    return {"cpu": model, "cpus": os.cpu_count(), "mem_gib": mem, "kernel": platform.release(),
            "load": os.getloadavg()}


def fmt(v, rng=None):
    if v is None:
        return "–"
    return f"{v} ({rng[0]}–{rng[1]})" if rng else str(v)


def report(args, runs, failures):
    lines = [f"## Plugin cost: {', '.join(args.cases)}", "",
             f"Machine: {runs['machine']['cpu']}, {runs['machine']['cpus']} CPUs, {runs['machine']['mem_gib']} GiB, "
             f"kernel {runs['machine']['kernel']}, load at start {runs['machine']['load']}; "
             f"limits: {' '.join(args.limit) or 'none'}; weight {args.weight or '-'}; heap {args.heap or 'default'}; "
             f"mix: {args.mix}; {args.hold} s per phase after {args.settle} s ({args.idle_settle} s idle).", "",
             "| case | run | phase | MSPT p50 (range) | MSPT p95 (range) | CPU cores | RSS MiB (max) | cgroup MiB (peak) "
             "| heap used / live / committed / max MiB |",
             "|---|---|---|---|---|---|---|---|---|"]
    for key, r in runs["results"].items():
        case, rep = key.rsplit("#", 1)
        for name, p in r["phases"].items():
            h = p.get("heap")
            hs = f"{h['used_mib']} / {h['live_mib']} / {h['committed_mib']} / {h['max_mib']} ({h['gc']})" if h else "–"
            cg = f"{p['cgroup_mib']} ({p['cgroup_peak_mib']})" if "cgroup_mib" in p else "–"
            lines.append(f"| {case} | {rep} | {name} | {fmt(p['mspt_p50'], p['mspt_p50_range'])} | "
                         f"{fmt(p['mspt_p95'], p['mspt_p95_range'])} | {p['cpu_cores']} | {p['rss_mib']} ({p['rss_max_mib']}) "
                         f"| {cg} | {hs} |")
    lines += ["", "Damageable.damage, ns per call (thread CPU time, median of the rounds of 5000; range):", "",
              "| case | run | listeners at the start | +1 trivial listener | listener removed again | notes |",
              "|---|---|---|---|---|---|"]
    for key, r in runs["results"].items():
        e = r.get("events")
        if not e:
            continue
        case, rep = key.rsplit("#", 1)
        cell = [fmt(e.get(k, {}).get("ns"), e.get(k, {}).get("range")) for k in (
            "Damageable.damage (listeners at the start)", "Damageable.damage (+1 trivial listener)",
            "Damageable.damage (listener removed again)")]
        lines.append(f"| {case} | {rep} | {' | '.join(cell)} | {'; '.join(e['info'])} |")
    lines += ["", "JVM lines:", ""] + [f"- {k}: {r['jvm']}" for k, r in runs["results"].items() if r.get("jvm")]
    lines += ["", ("Failed: " + "; ".join(failures)) if failures else "All cases ran."]
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True)
    ap.add_argument("--ready", default=pt.READY)
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True)
    ap.add_argument("--vbench-jar", required=True)
    ap.add_argument("--paper", required=True)
    ap.add_argument("--paper-version", default="")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--lock", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "plugins.lock.json"))
    ap.add_argument("--cases", default="bare,layer,mix,paper,paper-mix")
    ap.add_argument("--mix", default=MIX, help="comma separated plugin names of the lock")
    ap.add_argument("--steps", default="10,50", help="load bot counts, one phase each")
    ap.add_argument("--hold", type=int, default=90)
    ap.add_argument("--settle", type=int, default=30)
    ap.add_argument("--idle-settle", type=int, default=90, help="seconds empty after the start before the idle phase")
    ap.add_argument("--chat-interval", type=int, default=20)
    ap.add_argument("--join-timeout", type=int, default=300)
    ap.add_argument("--events-timeout", type=int, default=300)
    ap.add_argument("--no-events", action="store_true")
    ap.add_argument("--limit", action="append", default=[], metavar="KEY=VALUE", help="systemd scope property")
    ap.add_argument("--weight", type=int, default=0, help="CPUWeight of the server's systemd scope")
    ap.add_argument("--pressure-max", type=float, default=0,
                    help="pause before a case or phase while /proc/pressure/memory full avg10 is above this")
    ap.add_argument("--heap", type=int, default=0, help="MiB: the layer's jvm.max-heap and Paper's -Xmx")
    ap.add_argument("--paper-heap", default="1G")
    ap.add_argument("--repeat", type=int, default=1)
    ap.add_argument("--port", type=int, default=30900)
    ap.add_argument("--start-timeout", type=int, default=300)
    args = ap.parse_args()
    pt.run_gate()
    args.cases = args.cases.split(",")
    args.steps = [int(n) for n in args.steps.split(",") if n]
    for c in args.cases:
        if c not in CASES:
            sys.exit(f"unknown case {c} (known: {', '.join(CASES)})")
    pt.CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)
    lock = plugin_lock.load(args.lock)
    mix = []
    for name in args.mix.split(","):
        entry = plugin_lock.entry_for(lock, name)
        if entry is None:
            sys.exit(f"{name} is not in {args.lock}")
        mix.append(plugin_lock.jar(name, entry, args.cache, args.java_home))
    if any(CASES[c][0] == "paper" for c in args.cases):
        args.paper_template = st.paper_template(args)
    if any(CASES[c][0] == "soulshale" for c in args.cases):
        args.soulshale_template = st.soulshale_template(args)

    runs = {"machine": machine(), "args": {k: v for k, v in vars(args).items() if k != "paper_template"},
            "results": {}}
    failures = []
    seen = {}
    for _ in range(args.repeat):
        for case in args.cases:
            seen[case] = rep = seen.get(case, 0) + 1
            jars = (mix if CASES[case][2] else []) + [args.vbench_jar]
            pt.log(f"{case} run {rep}: starting ...")
            try:
                runs["results"][f"{case}#{rep}"] = run_case(args, case, jars)
            except RuntimeError as e:
                failures.append(f"{case} run {rep}: {e}")
                pt.log(f"FAILED {case} run {rep}: {e}")
            with open(os.path.join(args.out, "report.json"), "w") as fh:
                json.dump(runs | {"failures": failures}, fh, indent=2, default=str)
    runs["machine"]["load_end"] = os.getloadavg()
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(runs | {"failures": failures}, fh, indent=2, default=str)
    text = report(args, runs, failures)
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write(text)
    print(text)
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
