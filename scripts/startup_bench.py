# SPDX-License-Identifier: Apache-2.0
"""Startup time of a host with the layer and a fixed set of popular plugins (scripts/startup-bench.sh).

The plugins come from scripts/plugins.lock.json (checksums verified). One server folder: a first
run downloads the layer's libraries and generates the world (not measured). Then:
  first start:  the JVM class cache (jvm.class-cache) is removed before each start, as after an
                update of a plugin, the layer or the JVM;
  second start: one start records the class cache and waits until the layer has written it, the
                measured starts then map it.
Each number is the median of --runs starts: the host's own "Done (<s>s)", and the layer's lines
(JVM start, plugins loaded, NMS mode's wait for Mojang's bootstrap). Report in <out>/report.md
and report.json. Exits 1 when a median is above --max-first or --max-second, when the second
start is not faster than the first, or when the second start does not map the class cache.
"""

import argparse
import glob
import json
import os
import re
import shutil
import statistics
import sys
import time

import plugin_lock
import plugin_test as pt

PLUGINS = "WorldEdit,PlotSquared,ProtocolLib,SkinsRestorer"
LINES = {
    "done_s": r"Done \(([\d.]+)s\)",
    "jvm_ms": r"\[openbukkit\] JVM and plugins started in (\d+) ms",
    "plugins_ms": r"Loaded \d+ Bukkit plugin\(s\) in (\d+) ms",
    "nms_wait_ms": r"waited (\d+) ms for the bootstrap",
}


def start(args, work, name, record=False):
    """One start until Done, then stop; with record, also until the layer wrote the class cache."""
    log = os.path.join(args.out, f"{name}.log")
    server = pt.Server(args.server, work, args.port)
    try:
        ok = server.wait_for(r"Done \(", args.start_timeout)
        if ok and record:
            key = os.path.join(work, "plugins", "openbukkit", "cache", "jvm-classes.key")
            end = time.time() + args.cache_timeout
            while not os.path.exists(key) and time.time() < end and server.proc.poll() is None:
                time.sleep(1)
            if not os.path.exists(key):
                sys.exit(f"the class cache was not written within {args.cache_timeout} s, see {log}")
    finally:
        server.stop()
        shutil.copy(server.logpath, log)
    text = server.text()
    if not ok:
        sys.exit(f"{name}: no Done line within {args.start_timeout} s, see {log}")
    values = {k: (float(m.group(1)) if (m := re.search(p, text)) else None) for k, p in LINES.items()}
    values["class_cache"] = "class cache in use" in text
    return values


def clear_class_cache(work):
    for f in glob.glob(os.path.join(work, "plugins", "openbukkit", "cache", "jvm-classes*")):
        os.remove(f)


def median(runs, key):
    xs = [r[key] for r in runs if r[key] is not None]
    return round(statistics.median(xs), 3) if xs else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--layer", required=True, help="the built plugins/openbukkit directory")
    ap.add_argument("--cache", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--java-home", required=True, help="the JDK that builds a plugin without a free binary (lock)")
    ap.add_argument("--lock", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "plugins.lock.json"))
    ap.add_argument("--plugins", default=PLUGINS, help="comma separated names of the lock")
    ap.add_argument("--runs", type=int, default=3, help="starts per kind (the median counts)")
    ap.add_argument("--max-first", type=float, default=30.0, help="seconds to Done of a first start at most")
    ap.add_argument("--max-second", type=float, default=20.0, help="seconds to Done of a second start at most")
    ap.add_argument("--port", type=int, default=30880)
    ap.add_argument("--start-timeout", type=int, default=300)
    ap.add_argument("--cache-timeout", type=int, default=900)
    args = ap.parse_args()
    pt.run_gate()

    lock = plugin_lock.load(args.lock)
    jars = []
    for name in args.plugins.split(","):
        entry = plugin_lock.entry_for(lock, name)
        if entry is None:
            sys.exit(f"{name} is not in {args.lock}")
        jars.append(plugin_lock.jar(name, entry, args.cache, args.java_home))

    shutil.rmtree(args.out, ignore_errors=True)
    work = os.path.join(args.out, "server")
    os.makedirs(os.path.join(work, "plugins"))
    shutil.copytree(args.layer, os.path.join(work, "plugins", "openbukkit"))
    for jar in jars:
        shutil.copy2(jar, os.path.join(work, "plugins"))
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")

    pt.log("warm-up start (libraries, world) ...")
    start(args, work, "warm-up")
    first = []
    for i in range(args.runs):
        clear_class_cache(work)
        first.append(start(args, work, f"first-{i + 1}"))
        pt.log(f"first start {i + 1}: {first[-1]}")
    clear_class_cache(work)
    pt.log("recording the class cache ...")
    start(args, work, "record", record=True)
    second = []
    for i in range(args.runs):
        second.append(start(args, work, f"second-{i + 1}"))
        pt.log(f"second start {i + 1}: {second[-1]}")

    result = {
        "plugins": args.plugins.split(","),
        "first": {k: median(first, k) for k in LINES} | {"runs": first},
        "second": {k: median(second, k) for k in LINES} | {"runs": second},
        "max_first_s": args.max_first,
        "max_second_s": args.max_second,
    }
    failures = []
    if result["first"]["done_s"] is None or result["first"]["done_s"] > args.max_first:
        failures.append(f"first start {result['first']['done_s']} s, at most {args.max_first} s")
    if result["second"]["done_s"] is None or result["second"]["done_s"] > args.max_second:
        failures.append(f"second start {result['second']['done_s']} s, at most {args.max_second} s")
    if None not in (result["first"]["done_s"], result["second"]["done_s"]) \
            and result["second"]["done_s"] >= result["first"]["done_s"]:
        failures.append("the second start (class cache) is not faster than the first")
    if not all(r["class_cache"] for r in second):
        failures.append("a second start did not map the class cache")
    result["failures"] = failures
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(result, fh, indent=2)
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write(f"## Startup time: {', '.join(result['plugins'])}\n\n")
        fh.write(f"Median of {args.runs} starts each.\n\n")
        fh.write("| start | Done (s) | JVM and plugins loaded (ms) | plugins loaded (ms) | wait for Mojang's bootstrap (ms) |\n")
        fh.write("|---|---|---|---|---|\n")
        for kind in ("first", "second"):
            r = result[kind]
            fh.write(f"| {kind} | {r['done_s']} | {r['jvm_ms']} | {r['plugins_ms']} | {r['nms_wait_ms']} |\n")
        fh.write("\n" + ("Failed: " + "; ".join(failures) if failures else "Passed.") + "\n")
    print(open(os.path.join(args.out, "report.md")).read())
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
