# SPDX-License-Identifier: Apache-2.0
"""Plugin load test (scripts/load-bench.sh): the same popular plugins under the same bot load on
Paper (nms/paper.txt) and on a host with this layer, one server after the other on the same machine.

Each side: a copy of the scenario test's template world, the plugins (scripts/plugins.lock.json,
checksums verified), the probe and VBench. The probe's bot joins and the probe's plugin list must
show every plugin enabled; then --bots load bots walk at random and chat, and over --hold seconds
the run records `/tick query` every 10 s (the same command on both servers), the server process's
CPU time and its RSS. Then `/vbench` measures single API calls on the loaded server (loops and
once per entity and tick, see examples/bench), --vbench-runs times; a call's value is the median
of the runs, so one run disturbed by other load on the machine does not decide a gate.

Report in <out>/report.md and report.json. Exits 1 when a side does not run: the server does not
start, a plugin is not enabled, the bots do not join, the tick query or VBench does not answer, and
when Soulshale's log has a call rejected for its owner or a listener that threw that Paper's log has
not (scripts/thread_guard.py) and the registry (--known) does not match.
"""

import argparse
import json
import os
import re
import signal
import statistics
import subprocess
import sys
import threading
import time

import plugin_lock
import plugin_test as pt
import scenario_test as st
import thread_guard

PLUGINS = "WorldEdit,LuckPerms,EssentialsX,PlotSquared"
QUERY = re.compile(r"P50: ([\d.]+) ?ms P95: ([\d.]+) ?ms P99: ([\d.]+) ?ms")
AVERAGE = re.compile(r"Average time per tick: ([\d.]+) ?ms")
VBENCH = re.compile(r"vbench (.+?): ([\d.]+) ns$", re.M)
SCAN = re.compile(r"vbench scan (y outer|y inner) .*?, ([\d.]+) ns per call", re.M)


class Load:
    """The load bot with --bots players walking at random and chatting; its join count."""

    def __init__(self, binary, port, logpath, count, chat_interval):
        self.online = 0
        self.err = open(logpath, "w")
        self.proc = subprocess.Popen([binary, "--host", "127.0.0.1", "--port", str(port), "--prefix", "lb",
                                      "--movement", "random", "--chat-interval", str(chat_interval),
                                      "--view-distance", "4", "--join-rate", "10"],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, text=True)
        threading.Thread(target=self._read, daemon=True).start()
        self.proc.stdin.write(f"target {count}\n")
        self.proc.stdin.flush()

    def _read(self):
        for line in self.proc.stdout:
            try:
                m = json.loads(line)
            except ValueError:
                continue
            if "online" in m:
                self.online = m["online"]

    def quit(self):
        try:
            self.proc.stdin.write("quit\n")
            self.proc.stdin.flush()
            self.proc.wait(20)
        except (BrokenPipeError, OSError, subprocess.TimeoutExpired):
            self.proc.kill()
        self.err.close()


def proc_cpu_s(pid):
    """User plus system CPU time of a process and its threads, in seconds."""
    with open(f"/proc/{pid}/stat") as fh:
        fields = fh.read().rsplit(")", 1)[1].split()
    return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")


def proc_mem_mib(pid):
    """RSS and peak RSS of a process in MiB."""
    got = {}
    with open(f"/proc/{pid}/status") as fh:
        for line in fh:
            key, _, value = line.partition(":")
            if key in ("VmRSS", "VmHWM"):
                got[key] = int(value.split()[0]) / 1024
    return round(got.get("VmRSS", 0), 1), round(got.get("VmHWM", 0), 1)


def measure(args, side):
    """The load phase and VBench on a started side; raises RuntimeError when something does not run."""
    server = side.server
    load = Load(args.loadbot, side.port, os.path.join(side.work, "load.log"), args.bots, args.chat_interval)
    try:
        end = time.time() + args.join_timeout
        while load.online < args.bots and time.time() < end and load.proc.poll() is None:
            time.sleep(1)
        if load.online < args.bots:
            raise RuntimeError(f"{load.online} of {args.bots} load bots online after {args.join_timeout} s")
        pt.log(f"{side.kind}: {args.bots} bots online, settling {args.settle} s ...")
        time.sleep(args.settle)
        start_text = len(server.text())
        cpu0, t0 = proc_cpu_s(server.proc.pid), time.time()
        queries = 0
        while time.time() - t0 < args.hold:
            server.send("tick query")
            queries += 1
            time.sleep(10)
        cpu1, t1 = proc_cpu_s(server.proc.pid), time.time()
        if load.online < args.bots:
            raise RuntimeError(f"only {load.online} of {args.bots} load bots stayed online")
        text = pt.strip_ansi(server.text()[start_text:])
        windows = [tuple(map(float, m.groups())) for m in QUERY.finditer(text)]
        averages = [float(m.group(1)) for m in AVERAGE.finditer(text)]
        if len(windows) < queries // 2:
            raise RuntimeError(f"{len(windows)} answers to {queries} tick queries")
        rss, peak = proc_mem_mib(server.proc.pid)
        result = {
            "mspt_mean": round(statistics.mean(averages), 2) if averages else None,
            "mspt_p50": round(statistics.mean(w[0] for w in windows), 2),
            "mspt_p95": round(statistics.mean(w[1] for w in windows), 2),
            "mspt_p99": round(statistics.mean(w[2] for w in windows), 2),
            "mspt_max_p99": max(w[2] for w in windows),
            "cpu_cores": round((cpu1 - cpu0) / (t1 - t0), 3),
            "rss_mib": rss,
            "peak_rss_mib": peak,
            "windows": len(windows),
        }
        pt.log(f"{side.kind}: {result}")
        # VBench on the loaded server: an entity near 0 65 0 for its getLocation loop.
        server.send("summon armor_stand 0.5 65 0.5")
        time.sleep(1)
        deadline = time.time() + args.vbench_timeout
        runs = [vbench_run(args, side, deadline) for _ in range(args.vbench_runs)]
        result["vbench_runs"] = runs
        result["vbench"] = median_calls(runs)
        return result
    finally:
        load.quit()


def vbench_run(args, side, deadline):
    """One `/vbench` on the started side: ns per call by call name. The runs of a side share one
    deadline: on a slow host the first, not yet compiled one takes as long as the others together."""
    server = side.server
    mark, started = len(server.text()), time.time()
    server.send("vbench")
    while "vbench done" not in server.text()[mark:]:
        if server.proc.poll() is not None:
            raise RuntimeError("the server ended during VBench")
        if time.time() > deadline:
            state = "in its loops" if not VBENCH.search(pt.strip_ansi(server.text()[mark:])) else "in its per tick part"
            stuck(side)
            raise RuntimeError(f"VBench did not finish, its {args.vbench_runs} runs may take {args.vbench_timeout} s: "
                               f"this one ran {time.time() - started:.0f} s and is {state}")
        time.sleep(0.5)
    text = pt.strip_ansi(server.text()[mark:])
    calls = {m.group(1).strip(): float(m.group(2)) for m in VBENCH.finditer(text)}
    calls.update({f"scan {m.group(1)}": float(m.group(2)) for m in SCAN.finditer(text)})
    pt.log(f"{side.kind}: VBench run in {time.time() - started:.0f} s")
    return calls


def stuck(side):
    """Prints the end of the server's log and, on Paper, where its main thread is (slow or hanging?)."""
    server = side.server
    print("\n".join(pt.strip_ansi(server.text()).splitlines()[-15:]), flush=True)
    if side.kind != "paper":
        return
    for _ in range(3):
        mark = len(server.text())
        server.proc.send_signal(signal.SIGQUIT)
        time.sleep(2)
        dump = server.text()[mark:]
        at = dump.find('"Server thread"')
        print("\n".join(dump[at:].splitlines()[:20]) if at >= 0 else "no thread dump", flush=True)


def median_calls(runs):
    """Each call's median over the VBench runs that measured it."""
    names = dict.fromkeys(name for run in runs for name in run)
    return {name: round(statistics.median(run[name] for run in runs if name in run), 1) for name in names}


def runs_of(result, name):
    """The single VBench values of a call on one side, as the report shows them."""
    values = [run[name] for run in result.get("vbench_runs", []) if name in run]
    return " / ".join(f"{v:g}" for v in values) if values else "–"


def run_side(args, kind, jars, port):
    side = st.Side(kind, args, {"name": "load", "bots": 1}, jars, port)
    with open(os.path.join(side.work, "server.properties"), "a") as fh:
        fh.write(f"max-players={args.bots + 10}\n")
    if kind == "paper":
        # VBench's loops are one long tick: on a slow machine Paper's watchdog ended the server after its 60 s.
        with open(os.path.join(side.work, "spigot.yml"), "w") as fh:
            fh.write(f"settings:\n  timeout-time: {args.vbench_timeout}\n")
    side.start()
    try:
        if not side.ready():
            raise RuntimeError(side.error)
        if side.plugin_problem:
            raise RuntimeError(side.plugin_problem)
        side.bots.quit()
        side.bots = None
        return measure(args, side)
    finally:
        side.stop()
        if side.server:
            args.log_findings[kind] = thread_guard.findings(pt.strip_ansi(side.server.text()))


def ratio(a, b):
    return f"{a / b:.2f}×" if a and b else "–"


# Gates against Paper checked whenever Soulshale ran: (VBench call, largest Soulshale / Paper ratio
# of the same run); a run without Paper's value fails them. A cancellable server event with one
# trivial listener (EntityDamageEvent through Damageable.damage), which on this layer crosses from
# the native server into the JVM. It was gated against the same call without a listener (at most
# 1.8×), but that call no longer reaches the JVM at all and got much faster (1721 to 749 ns, below
# Paper's), so the ratio punished the faster path; Paper is the reference that plugins feel.
PAPER_GATES = [("Damageable.damage (1 damage listener)", 1.8)]


def paper_gate_failures(results):
    """The PAPER_GATES whose call costs Soulshale more than the limit times Paper's in this run."""
    return gate_failures([f"{name}={limit}" for name, limit in PAPER_GATES], results)


def gate_failures(gates, results):
    """The gates (``CALL=MAX``) whose VBench call costs Soulshale more than MAX times Paper's
    (the ratio of both sides' medians over their runs)."""
    failures = []
    paper = results.get("paper", {}).get("vbench", {})
    soul = results.get("soulshale", {}).get("vbench", {})
    for gate in gates:
        name, _, limit = gate.rpartition("=")
        a, b = paper.get(name), soul.get(name)
        if not a or not b:
            failures.append(f"gate {name}: not measured on both sides")
        elif b / a > float(limit):
            failures.append(f"gate {name}: Soulshale / Paper {b / a:.2f}× is above {limit}×")
    return failures


def bt_known(path):
    """The registry's patterns (regex, tab, reason per line, as scripts/behave_test.py reads them)."""
    out = []
    if os.path.exists(path):
        with open(path) as fh:
            out = [(re.compile(line.split("\t", 1)[0]), "") for line in fh
                   if line.strip() and not line.startswith("#")]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--ready", default=pt.READY, help="regular expression of the host's log line once it runs")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True)
    ap.add_argument("--vbench-jar", required=True)
    ap.add_argument("--paper", required=True, help="the Paper server jar")
    ap.add_argument("--paper-version", default="")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--known", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "behave-known.txt"),
                    help="registered divergences: the log guard's keys (scripts/thread_guard.py) it matches pass")
    ap.add_argument("--lock", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "plugins.lock.json"))
    ap.add_argument("--plugins", default=PLUGINS, help="comma separated names of the lock")
    ap.add_argument("--bots", type=int, default=100)
    ap.add_argument("--chat-interval", type=int, default=20, help="seconds between a bot's chat messages")
    ap.add_argument("--settle", type=int, default=30, help="seconds after the last join before measuring")
    ap.add_argument("--hold", type=int, default=120, help="seconds measured")
    ap.add_argument("--join-timeout", type=int, default=180)
    ap.add_argument("--vbench-timeout", type=int, default=900, help="seconds for all VBench runs of a side")
    ap.add_argument("--vbench-runs", type=int, default=3, help="VBench runs per side; a call's value is their median")
    ap.add_argument("--port", type=int, default=30900)
    ap.add_argument("--start-timeout", type=int, default=300)
    ap.add_argument("--sides", default="paper,soulshale")
    ap.add_argument("--gate", action="append", default=[], metavar="CALL=MAX",
                    help="fail when the Soulshale / Paper ratio of a VBench call is above MAX (repeatable)")
    args = ap.parse_args()
    pt.run_gate()
    if args.vbench_runs < 1:
        ap.error("--vbench-runs must be at least 1")
    pt.CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)

    lock = plugin_lock.load(args.lock)
    jars = []
    for name in args.plugins.split(","):
        entry = plugin_lock.entry_for(lock, name)
        if entry is None:
            sys.exit(f"{name} is not in {args.lock}")
        jars.append(plugin_lock.jar(name, entry, args.cache, args.java_home))
    jars.append(args.vbench_jar)
    args.paper_template = st.paper_template(args)
    args.soulshale_template = st.soulshale_template(args)

    results, failures = {}, []
    args.log_findings = {}
    for kind in args.sides.split(","):
        pt.log(f"{kind}: starting with {args.plugins} ...")
        try:
            results[kind] = run_side(args, kind, jars, args.port + 2)
        except RuntimeError as e:
            failures.append(f"{kind}: {e}")
            pt.log(f"FAILED {kind}: {e} (see {os.path.join(args.out, 'run', 'load', kind)})")
    failures += gate_failures(args.gate, results)
    # Log guard: owner rejections and throwing listeners only Soulshale's log has.
    guard = thread_guard.unregistered(args.log_findings.get("soulshale", {}), args.log_findings.get("paper", {}),
                                      bt_known(args.known))
    failures += [f"log guard: {k} ({v[:200]})" for k, v in sorted(guard.items())]
    if "soulshale" in results:
        failures += paper_gate_failures(results)
    report = {"plugins": args.plugins.split(","), "bots": args.bots, "hold_s": args.hold,
              "paper_version": args.paper_version, "results": results, "failures": failures}
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(report, fh, indent=2)
    paper, soul = results.get("paper", {}), results.get("soulshale", {})
    lines = [f"## Plugin load: {', '.join(report['plugins'])}, {args.bots} bots", "",
             f"Paper {args.paper_version} and Soulshale with this layer, one after the other; "
             f"{args.hold} s measured after {args.settle} s.", "",
             "| | Paper | Soulshale | Soulshale / Paper |", "|---|---|---|---|"]
    for key in ("mspt_mean", "mspt_p50", "mspt_p95", "mspt_p99", "cpu_cores", "rss_mib", "peak_rss_mib"):
        lines.append(f"| {key} | {paper.get(key, '–')} | {soul.get(key, '–')} | {ratio(soul.get(key), paper.get(key))} |")
    lines += ["", f"VBench on the loaded servers (ns per call, median of {args.vbench_runs} runs per side):", "",
              "| call | Paper | Soulshale | Soulshale / Paper | Paper runs | Soulshale runs |",
              "|---|---|---|---|---|---|"]
    names = list(dict.fromkeys(list(paper.get("vbench", {})) + list(soul.get("vbench", {}))))
    for name in names:
        a, b = paper.get("vbench", {}).get(name), soul.get("vbench", {}).get(name)
        lines.append(f"| {name} | {a if a is not None else '–'} | {b if b is not None else '–'} | {ratio(b, a)} "
                     f"| {runs_of(paper, name)} | {runs_of(soul, name)} |")
    lines += ["", ("Failed: " + "; ".join(failures)) if failures else "Both sides ran."]
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    print("\n".join(lines))
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
