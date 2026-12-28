# SPDX-License-Identifier: Apache-2.0
"""Start comparison: every plugin of the pinned top list that is new or got a new version since the
last comparison starts once on Paper (nms/paper.txt) and once on Soulshale with this layer, and
what differs is reported. A plugin with which only Soulshale does not start is compared once more, and
the second result counts.

Started by scripts/plugin-start-compare.sh after scripts/plugin-index-update.sh renewed the pinned
list (scripts/internals-plugins.lock.json) and its jar cache. Per plugin, strictly one server at a
time: a fresh Paper, then a fresh Soulshale, each with the plugin, the plugins it needs (only from
the jar cache: a dependency that is not cached skips the plugin), the probe plugin and the same
world. Once the server is up, one bot joins; after --watch seconds the probe lists the enabled and
disabled plugins and the server stops. Compared (shutdown output is left out): plugins enabled,
disabled or not loaded; warnings, error lines and exceptions (stack traces by their exception
lines), without what each server logs with the probe plugin alone (one baseline run first) and
without lines the test setup causes (plugin_test.ENVIRONMENT) or deliberate differences cause (DELIBERATE).

Which plugins: those whose SHA-256 differs from the one recorded in --state (a JSON file; the
first run starts from --previous, the list of the last index run), most downloaded first. A plugin
is recorded once its comparison finished; what --deadline (Unix seconds) leaves undone stays for
the next run.

Output in --out: report.md, report.json and signals.tsv (one line "<severity>\t<key>\t<title>\t<text>"
for soulshale-signal): the differences only Soulshale has, ranked by severity (server does not start,
plugin disabled or not loaded, errors and exceptions, warnings) and downloads, with the plugin's known
internals gaps (--gaps, the internals scan's report.md); failures both servers show are listed as
"also fails on Paper".
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import internals_scan  # noqa: E402
import plugin_lock  # noqa: E402
import plugin_test as pt  # noqa: E402
import scenario_test as st  # noqa: E402

LEVEL = re.compile(r"(?:\d\d:\d\d:\d\d |/)(WARN|ERROR)\]")
LOGGERS = re.compile(r"^(?:\[[^\]\s][^\]]*\](?: |$))+")
# Identity hashes, lambda and hidden class names, temporary file names: different on every run.
# The server's Bukkit version (26.4.build.64-alpha on Paper, 26.4-R0.1-SNAPSHOT with the layer).
# Cookies a download's server sets (Apache HttpClient warns about their expiry format), one-time
# setup tokens of a plugin's web panel.
NOISE = [r"@[0-9a-f]{4,}\b", r"\$\$Lambda[^\s:]*", r"0x[0-9a-f]+", r"\b[0-9a-f]{12,}\b",
         r"\b\d+\.\d+(?:\.\d+)?(?:-R\d+\.\d+(?:-SNAPSHOT)?|\.build\.\d+-\w+)",
         r"(?i)(?<=set-cookie: )[^;\"]*", r"(?<=token=)[\w-]+"]
# Lines of deliberate differences from Paper, not compared.
# decision 783: load plugins Paper refuses for old api-version (the layer warns once and loads them).
DELIBERATE = re.compile(r"in paper-plugin\.yml, which Paper refuses as too old")
# A plugin the layer does not load on purpose (NotSupported.java); its comparison is "not-supported".
NOT_SUPPORTED = re.compile(r"\b(\S+) was not loaded: (it .*)")
SEVERITY = ["does not start", "disabled", "errors", "warnings"]
# The exception an error line ends with ("Could not load x.jar: java.lang.NoClassDefFoundError: a/B").
EMBEDDED = re.compile(r": ((?:[a-z_$][\w$]*\.)+[A-Z][\w$]*(?:Exception|Error)\b.*)$")


def log(*a):
    print(*a, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- selection

def cached(name, entry):
    """The cached jar of a live lock entry, or None (nothing is downloaded here)."""
    path = internals_scan.cached_path(internals_scan.plugin_cache(), name, entry)
    return path if os.path.exists(path) else None


def fixed_jar(cache, name, entry):
    """The cached jar of an entry of the fixed set (scripts/plugins.lock.json, plugin_lock.jar's file), or None."""
    safe = "".join(c if c.isalnum() or c in "._+-" else "_" for c in name)
    built = entry.get("source") == "build"
    path = os.path.join(cache, "pinned", f"{entry.get('sha256', '')[:16]}-{name if built else safe}{'-built' if built else ''}.jar")
    return path if entry.get("sha256") and os.path.exists(path) else None


def index(lock, cache):
    """Plugin jars of the pinned list, then of the fixed set (both only from the caches), by
    normalised plugin.yml name and provides: {key: (jar, meta)}. A plugin's own name wins over
    another plugin that provides it (WorldGuard needs WorldEdit, not FastAsyncWorldEdit)."""
    out = {}
    jars = [None if e.get("skip") else cached(n, e) for n, e in lock.items()]
    jars += [fixed_jar(cache, n, e) for n, e in plugin_lock.load(internals_scan.FIXED).items()]
    metas = [(jar, pt.plugin_meta(jar)) for jar in jars if jar]
    metas = [(jar, meta) for jar, meta in metas if meta and meta["name"]]
    for jar, meta in metas:
        out.setdefault(pt.norm(meta["name"]), (jar, meta))
    for jar, meta in metas:
        for n in meta["provides"]:
            out.setdefault(pt.norm(n), (jar, meta))
    return out


def closure(jar, meta, by_name):
    """The jars a plugin needs (its own first) and their plugin names, or a reason to skip it."""
    jars, names, done = [jar], [meta["name"]], {pt.norm(meta["name"])}
    todo = list(meta["depend"]) + pt.USES.get(pt.norm(meta["name"]), [])
    while todo:
        dep = todo.pop()
        if pt.norm(dep) in done:
            continue
        done.add(pt.norm(dep))
        got = by_name.get(pt.norm(dep))
        if got is None:
            return None, None, f"needs {dep} (not in the plugin cache)"
        if got[0] not in jars:
            jars.append(got[0])
            names.append(got[1]["name"])
        todo += got[1]["depend"]
    return jars, names, None


def read_gaps(path):
    """Open internals gaps per plugin from the internals scan's report.md: {norm name: [ref]}."""
    gaps = {}
    if path and os.path.exists(path):
        with open(path) as fh:
            for line in fh:
                cells = [c.strip() for c in line.split(" | ")]
                if len(cells) >= 5 and re.match(r"\| \d+$", cells[0]) and cells[2] in ("missing", "throws"):
                    for p in cells[4].rstrip(" |").split(", "):
                        gaps.setdefault(pt.norm(p.rstrip("~")), []).append(cells[1].strip("`"))
    return gaps


# ---------------------------------------------------------------- runs

def run_side(side, args):
    """Starts one server, lets a bot join, waits --watch seconds and lists the plugins. Sets
    side.text (the log until the stop) and side.plugins."""
    side.plugins = None
    side.text = ""
    try:
        side.start()
        ready = args.ready if side.kind != "paper" else pt.READY
        if not side.server.wait_for(ready, args.start_timeout):
            side.error = "server stopped while starting" if side.server.proc.poll() is not None else \
                f"server not up after {args.start_timeout} s"
        else:
            end = time.time() + args.watch
            side.bots = st.Bots(args.loadbot, side.port, os.path.join(side.work, "bot.log"), 1)
            while time.time() < end and side.server.proc.poll() is None:
                time.sleep(0.5)
            if side.server.proc.poll() is not None:
                side.error = "server stopped"
            else:
                side.plugins = side.probe("plugins")
                side.joined = side.bots.joined >= 1
        side.text = side.server.text()
    except Exception as e:  # noqa: BLE001 - a broken run is reported, the others go on
        side.error = f"harness: {e}"
    finally:
        side.stop()
        if not side.text and side.server:
            side.text = side.server.text()


def key(line):
    """A log line without its prefix, logger, numbers and per-run names: comparable across both servers."""
    line = st.LOG_PREFIX.sub("", pt.strip_ansi(line)).strip()
    line = re.sub(r"^\[[\w .-]+\] ", "", line)
    for rx in NOISE:
        line = re.sub(rx, "#", line)
    return re.sub(r"\d+", "#", st.mask(line))[:240]


def findings(text):
    """{key: line} of a log's warnings, errors and exceptions (stack trace frames left out)."""
    out = {}
    header = ""
    for raw in text.splitlines():
        line = pt.strip_ansi(raw).rstrip()
        stripped = line.lstrip()
        if not stripped.startswith(("at ", "Caused by:", "Suppressed:", "...")) and not pt.EXCEPTION.match(stripped):
            header = line
        if pt.ENVIRONMENT.search(header) or pt.ENVIRONMENT.search(line) or DELIBERATE.search(line):
            continue
        level = LEVEL.search(line)
        body = LOGGERS.sub("", st.LOG_PREFIX.sub("", line) if level else stripped).strip()
        if not body or body.startswith(("at ", "...")) or st.LOG_NOISE.search(body):
            continue
        cause = re.sub(r"^(?:Caused by|Suppressed): |^Exception in thread \S+ ", "", body)
        if pt.EXCEPTION.match(cause):
            out.setdefault("exception: " + key(cause), cause[:300])
        elif level:
            out.setdefault(level.group(1).lower() + ": " + key(line), line.strip()[:300])
    return out


def plugin_state(side, names):
    """Per plugin of the run: enabled, disabled or not-loaded (None when the server gave no list)."""
    got = side.plugins
    if not isinstance(got, dict) or "enabled" not in got:
        return None
    enabled, disabled = {pt.norm(p) for p in got["enabled"]}, {pt.norm(p) for p in got["disabled"]}
    return {n: "enabled" if pt.norm(n) in enabled else "disabled" if pt.norm(n) in disabled else "not-loaded"
            for n in names}


def not_ready(text):
    return next((why for rx, why in pt.NOT_READY if rx.search(text)), None)


def run_pair(args, name, plugins, jars):
    """Paper, then Soulshale, with the same jars; both logs kept in <out>/logs."""
    scenario = {"name": name, "plugins": plugins}
    sides = []
    for kind, port in (("paper", args.port), ("soulshale", args.port + 1)):
        side = st.Side(kind, args, scenario, jars, port)
        run_side(side, args)
        sides.append(side)
        logs = os.path.join(args.out, "logs")
        os.makedirs(logs, exist_ok=True)
        with open(os.path.join(logs, f"{re.sub(r'[^\w.-]', '_', name)}-{kind}.log"), "w") as fh:
            fh.write(side.text)
    shutil.rmtree(os.path.join(args.out, "run"), ignore_errors=True)
    return sides


def baseline(args):
    """What both servers log with the probe plugin alone: {kind: finding keys}, left out of every comparison."""
    paper, soul = run_pair(args, "_baseline", [], [])
    for side in (paper, soul):
        if side.error:
            raise SystemExit(f"{side.kind} does not start without plugins: {side.error} (see {args.out}/logs)")
    return {"paper": set(findings(paper.text)), "soulshale": set(findings(soul.text))}


def compare(args, case, base):
    paper, soul = run_pair(args, case["plugin"], case["plugins"], case["jars"])
    if not paper.error and (soul.error or plugin_state(soul, case["plugins"]) is None):
        # Once more: on a busy machine a server may miss the start time or the probe's answer.
        case["repeated"] = soul.error or "no plugin list from the probe"
        log(f"{case['name']}: {case['repeated']}; once more")
        paper, soul = run_pair(args, case["plugin"], case["plugins"], case["jars"])
    case["paper_error"], case["soulshale_error"] = paper.error, soul.error
    if paper.error:
        # Why Paper stopped: its first error (AuthMe stops the server when its own start fails).
        errors = [v for k, v in findings(paper.text).items() if k not in base["paper"] and not k.startswith("warn")]
        if errors:
            case["paper_error"] += f" (Paper: {errors[0][:200]})"
        case["status"] = "no-reference"
        return case
    names = case["plugins"]
    for name, why in NOT_SUPPORTED.findall(pt.strip_ansi(soul.text)):
        # Also a plugin that needs it: neither loads. A server that stops stays a finding.
        if name in names and not soul.error:
            case["status"], case["skip"] = "not-supported", f"{name}: {why}"
            return case
    ps, ss = plugin_state(paper, names), plugin_state(soul, names)
    pf = {k: v for k, v in findings(paper.text).items() if k not in base["paper"]}
    sf = {k: v for k, v in findings(soul.text).items() if k not in base["soulshale"]}
    case["paper_plugins"], case["soulshale_plugins"] = ps, ss
    case["not_ready"] = not_ready(paper.text) and not_ready(soul.text)
    only, both = [], []
    if soul.error or ss is None:
        only.append(("does not start", soul.error or "no plugin list from the probe"))
    else:
        for n in names:
            if ps and ps[n] == "enabled" and ss[n] != "enabled":
                only.append(("disabled", f"{n} {ss[n]}"))
            elif ps and ps[n] != "enabled" and ss[n] != "enabled":
                both.append(f"{n} {ps[n]} on both servers")
        if getattr(paper, "joined", False) and not getattr(soul, "joined", False):
            only.append(("errors", "the bot did not join"))
    for k, line in sf.items():
        # An error line naming an exception Paper logs too (each server words "could not load" its own way).
        if k not in pf and not any("exception: " + key(e) in pf for e in EMBEDDED.findall(line)):
            only.append(("warnings" if k.startswith("warn") else "errors", line))
    both += [sf[k] for k in sf if k in pf and not k.startswith("warn")]
    case["paper_only"] = [line for k, line in pf.items() if k not in sf]
    only.sort(key=lambda o: SEVERITY.index(o[0]))
    case["only"] = [{"kind": kind, "what": what} for kind, what in only]
    case["both"] = both
    case["severity"] = min((SEVERITY.index(kind) for kind, _ in only), default=None)
    case["status"] = "differs" if only else "also-fails-on-paper" if both else "same"
    return case


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts Soulshale in the current directory")
    ap.add_argument("--ready", default=pt.READY)
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True)
    ap.add_argument("--paper", required=True)
    ap.add_argument("--mojang", nargs=2, metavar=("VERSION", "JAR"), help="Mojang's server jar for Paper's launcher")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True, help="the layer's download cache")
    ap.add_argument("--lock", default=internals_scan.LOCK)
    ap.add_argument("--previous", default="", help="the last index run's pinned list (first run)")
    ap.add_argument("--state", required=True, help="JSON file: plugin -> SHA-256 of its last comparison")
    ap.add_argument("--gaps", default="", help="the internals scan's report.md")
    ap.add_argument("--only", default="", help="comma separated plugin names instead of the new and updated ones")
    ap.add_argument("--max", type=int, default=0, help="compare at most this many (0 = all)")
    ap.add_argument("--deadline", type=float, default=0, help="Unix seconds: start no comparison after it")
    ap.add_argument("--watch", type=int, default=30)
    ap.add_argument("--port", type=int, default=30960)
    ap.add_argument("--start-timeout", type=int, default=240)
    args = ap.parse_args()
    pt.run_gate()
    t0 = time.time()
    pt.CACHE_DIR = args.cache
    shutil.rmtree(args.out, ignore_errors=True)
    os.makedirs(args.out)

    lock = plugin_lock.load(args.lock)
    live = {k: e for k, e in lock.items() if not e.get("skip")}
    rank = {k: i + 1 for i, k in enumerate(sorted(lock, key=lambda k: -lock[k].get("downloads", 0)))}
    if os.path.exists(args.state):
        done = plugin_lock.load(args.state)
    else:
        prev = plugin_lock.load(args.previous) if args.previous and os.path.exists(args.previous) else {}
        done = {k: e["sha256"] for k, e in prev.items() if not e.get("skip") and e.get("sha256")}
    if args.only:
        wanted = {pt.norm(x) for x in args.only.split(",")}
        todo = [k for k in live if pt.norm(k) in wanted]
    else:
        todo = [k for k, e in live.items() if done.get(k) != e["sha256"]]
    todo.sort(key=lambda k: rank[k])
    if args.max:
        todo = todo[:args.max]
    by_name = index(lock, args.cache)
    gaps = read_gaps(args.gaps)
    log(f"{len(todo)} new or updated plugins to compare")

    cases = []
    runnable = []
    for k in todo:
        e = live[k]
        case = {"name": k, "version": e.get("version", ""), "rank": rank[k], "downloads": e.get("downloads", 0)}
        jar = cached(k, e)
        meta = pt.plugin_meta(jar) if jar else None
        if not jar:
            case.update(status="skip", skip="jar not in the plugin cache")
        elif not meta or not meta["name"]:
            case.update(status="skip", skip="no plugin.yml")
        elif pt.norm(meta["name"]) in pt.NOT_PLUGINS:
            case.update(status="skip", skip=pt.NOT_PLUGINS[pt.norm(meta["name"])])
        else:
            jars, names, why = closure(jar, meta, by_name)
            case.update(plugin=meta["name"], gaps=gaps.get(pt.norm(meta["name"]), [])[:5])
            if why:
                case.update(status="skip", skip=why)
            else:
                case.update(jars=jars, plugins=names)
                runnable.append(case)
        cases.append(case)

    if runnable:
        args.paper_template = st.paper_template(args)
        args.soulshale_template = st.soulshale_template(args)
        base = baseline(args)
    for i, case in enumerate(runnable):
        if args.deadline and time.time() > args.deadline:
            case.update(status="deferred", skip="deadline reached; compared in the next run")
            continue
        c0 = time.time()
        compare(args, case, base)
        case["seconds"] = round(time.time() - c0)
        log(f"[{i + 1}/{len(runnable)}] {case['status']:>20}  {case['name']} ({case['seconds']} s)")
    for case in cases:
        if case["status"] != "deferred":
            done[case["name"]] = live[case["name"]]["sha256"]
        case.pop("jars", None)
    os.makedirs(os.path.dirname(os.path.abspath(args.state)), exist_ok=True)
    plugin_lock.save(args.state + ".part", done)
    os.replace(args.state + ".part", args.state)
    report(args, cases, round(time.time() - t0))


def short(s, n=200):
    s = str(s).replace("|", "\\|").replace("\n", " ").replace("\t", " ")
    return s if len(s) <= n else s[:n] + " ..."


def report(args, cases, seconds):
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(cases, fh, indent=1, ensure_ascii=False)
    count = {}
    for c in cases:
        count[c["status"]] = count.get(c["status"], 0) + 1
    diffs = sorted((c for c in cases if c["status"] == "differs"), key=lambda c: (c["severity"], c["rank"]))
    failing = [c for c in cases if c.get("both")]
    compared = sum(1 for c in cases if "seconds" in c)
    head = (f"{compared} of {len(cases)} new or updated plugins compared in {seconds // 60} min: "
            f"{len(diffs)} differ only on Soulshale, {count.get('also-fails-on-paper', 0)} fail only the same way as on Paper, "
            f"{count.get('same', 0)} the same"
            + "".join(f", {v} {k}" for k, v in sorted(count.items()) if k not in ("differs", "same", "also-fails-on-paper"))
            + f"; {len(failing)} with failures that also show on Paper")
    lines = [f"# Plugin start comparison {time.strftime('%Y-%m-%d')} (Paper vs. Soulshale)", "", head, ""]
    entry = []
    if diffs:
        lines += ["## Only on Soulshale", "", "| # | Plugin | Rank | What | Internals gaps |", "|---:|---|---:|---|---|"]
        for i, c in enumerate(diffs, 1):
            first = c["only"][0]
            what = f"{first['kind']}: {first['what']}" + (f" (+{len(c['only']) - 1} more)" if len(c["only"]) > 1 else "")
            gap = ", ".join(c.get("gaps", [])[:3])
            lines.append(f"| {i} | {c['name']} {c['version']} | {c['rank']} | {short(what, 300)} | {short(gap, 200)} |")
            entry.append(f"{i}. {c['name']} {c['version']} (rank {c['rank']}): {short(what, 160)}"
                         + (f" [gaps: {short(gap, 120)}]" if gap else ""))
        lines += [""]
        for c in diffs:
            lines += [f"### {c['name']} {c['version']}", ""] + [f"- {o['kind']}: `{short(o['what'], 300)}`"
                                                                 for o in c["only"][:15]] + [""]
    if failing:
        lines += ["## Also fails on Paper", ""]
        lines += [f"- {c['name']} {c['version']} (rank {c['rank']}): {short(c['both'][0], 200)}"
                  + (f" (not ready: {c['not_ready']})" if c.get("not_ready") else "") for c in failing] + [""]
    other = [c for c in cases if c["status"] in ("skip", "deferred", "no-reference", "not-supported")]
    if other:
        lines += ["## Not compared", ""]
        lines += [f"- {c['name']} {c['version']}: {c['status']}: {c.get('skip') or c.get('paper_error')}" for c in other]
        lines += [""]
    paper_only = [c for c in cases if c.get("paper_only")]
    if paper_only:
        lines += ["## Only on Paper (for information)", ""]
        lines += [f"- {c['name']}: `{short(c['paper_only'][0], 200)}`" for c in paper_only] + [""]
    text = "\n".join(lines)
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write(text)
    with open(os.path.join(args.out, "signals.tsv"), "w") as fh:
        if compared:
            body = [head] + (["Only on Soulshale (ranked):"] + entry[:25] if entry else [])
            if failing:
                body.append("Also fails on Paper: " + ", ".join(c["name"] for c in failing[:30]))
            digest = hashlib.sha256("\n".join(f"{c['name']}={c['version']}" for c in diffs).encode()).hexdigest()[:12]
            severity = "warn" if diffs else "info"
            title = (f"Plugin start comparison: {len(diffs)} of {compared} new or updated plugins fail only on Soulshale"
                     if diffs else f"Plugin start comparison: {compared} new or updated plugins, none fails only on Soulshale")
            fh.write(f"{severity}\tplugin-start:{digest if diffs else time.strftime('%Y-%m-%d')}\t{title}\t"
                     + "\\n".join(short(b, 400) for b in body) + "\n")
    print(text)


if __name__ == "__main__":
    main()
