# SPDX-License-Identifier: Apache-2.0
"""Capability matrix: functions of the C interface -> Bukkit API -> plugins (docs/capabilities.md).

A host that offers only part of the C interface wants to know what that part buys. This script
answers it from the code, by static analysis:

1. The layer: which interface functions (``Soul<Area>.<function>`` calls of the generated
   bindings) each method of the Bukkit implementation in ``bukkit/src`` reaches, through the
   layer's own static and same-class calls; and which Bukkit API types each implementation class
   stands for (its supertypes, with their API supertypes from the Paper API jar). Together: Bukkit
   API method -> interface functions.
2. The event kinds: which Bukkit event classes the layer fires from which native kind (the
   ``kinds`` tables of the event classes).
3. The plugins of ``scripts/plugins.lock.json`` (downloaded by their SHA-256 into the cache): the
   Bukkit API methods and event classes their class files name, and with step 1 and 2 the
   interface functions and event kinds they reach.

The analysis is approximate: calls through fields and parameters of the layer's own types are not
followed, so a function can be missing for a method; a plugin may name a method it never calls.

    scripts/capabilities.sh           # writes docs/capabilities.md
    scripts/capabilities.py --check-bindings   # quick check: the bindings are still found
"""

import argparse
import collections
import hashlib
import io
import json
import os
import re
import struct
import sys
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
API_PREFIXES = ("org/bukkit/", "io/papermc/paper/", "com/destroystokyo/paper/", "net/kyori/adventure/",
                "org/spigotmc/", "net/md_5/bungee/api/")
NOT_API = ("org/bukkit/craftbukkit/",)
BINDINGS = os.path.join(ROOT, "openbukkit-jvm/java/src/org/openbukkit/abi")
# The interface tiers of soulshale_abi::tiers (the host guide's table).
CORE = {"lifecycle", "data", "events", "commands", "scheduler", "server", "worlds", "players"}
EXTENSION = {"hosting", "bedrock"}
KEYWORDS = {"if", "for", "while", "switch", "catch", "synchronized", "try", "do", "else", "return", "new",
            "throw", "case", "assert", "super", "this", "yield"}


def tier(interface):
    return "core" if interface in CORE else "extension" if interface in EXTENSION else "common"


def is_api(internal):
    return internal.startswith(API_PREFIXES) and not internal.startswith(NOT_API)


# ---------------------------------------------------------------- the C interface (bindings)

def bindings(directory):
    """{binding class: (interface, {function})} and {event kind name: number}.

    A large binding is split by the generator into ``Soul<Area>`` and ``Soul<Area>Part<n>``
    classes it extends: they are read together as the one binding class."""
    sources = collections.defaultdict(str)
    for f in sorted(os.listdir(directory)):
        if f.startswith("Soul") and f.endswith(".java"):
            sources[re.sub(r"Part\d+$", "", f[:-5])] += open(os.path.join(directory, f), encoding="utf-8").read()
    out, kinds = {}, {}
    for name, src in sources.items():
        m = re.search(r"Interface soulshale\.(\w+)", src)
        if not m:
            continue
        fns = set(re.findall(r"public static int (\w+)\(", src)) - {"hostMinor"}
        out[name] = (m.group(1), fns)
        if name == "SoulEvents":
            kinds = {k: int(v) for k, v in re.findall(r"public static final int EVENT_(\w+) = (\d+);", src)}
    if not kinds:
        sys.exit(f"no event kinds (EVENT_ constants of SoulEvents) in {directory}")
    return out, kinds


# ---------------------------------------------------------------- Java sources

def strip(src):
    """The source without comments and with empty string and char literals (same braces)."""
    out, i, n = [], 0, len(src)
    while i < n:
        c = src[i]
        if src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            i = n if j < 0 else j + 2
            out.append(" ")
        elif src.startswith('"""', i):
            j = src.find('"""', i + 3)
            i = n if j < 0 else j + 3
            out.append('""')
        elif c in "\"'":
            j = i + 1
            while j < n and src[j] != c:
                j += 2 if src[j] == "\\" else 1
            i = j + 1
            out.append(c + c)
        else:
            out.append(c)
            i += 1
    return "".join(out)


def close(text, start):
    """Index of the brace that closes the one at `start`."""
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return i
    return len(text) - 1


def split_types(clause):
    """Type names of an extends/implements list, without type arguments."""
    names, depth, cur = [], 0, []
    for c in clause:
        if c == "<":
            depth += 1
        elif c == ">":
            depth -= 1
        elif c == "," and depth == 0:
            names.append("".join(cur).strip())
            cur = []
        elif depth == 0:
            cur.append(c)
    names.append("".join(cur).strip())
    return [n.split("@")[-1].strip() for n in names if n.strip()]


TYPE_DECL = re.compile(r"\b(class|interface|enum|record)\s+(\w+)\s*(<[^{]*?>)?\s*(\([^)]*\))?\s*"
                       r"(?:extends\s+([^{]+?))?\s*(?:implements\s+([^{]+?))?\s*(?:permits\s+[^{]+?)?\{")
METHOD = re.compile(r"([\w>\]])\s+(\w+)\s*\(([^()]*(?:\([^()]*\)[^()]*)*)\)\s*(?:throws\s+[\w.,\s]+)?\{")
CALL_ABI = re.compile(r"\b(Soul[A-Z]\w*)\.(\w+)\s*\(")
CALL_STATIC = re.compile(r"\b([A-Z]\w*)\.(\w+)\s*\(")
CALL_LOCAL = re.compile(r"(?<![\w.$])(\w+)\s*\(")


class Layer:
    """The Bukkit implementation: types, methods, calls."""

    def __init__(self, src_dir, binding):
        self.binding = binding
        self.types = {}  # internal name -> {"supers": [internal], "methods": {name}}
        self.methods = collections.defaultdict(lambda: {"abi": set(), "calls": set()})
        self.simple = collections.defaultdict(set)  # simple name -> internal names
        files = []
        for base, _, names in os.walk(src_dir):
            for n in names:
                if n.endswith(".java"):
                    files.append(os.path.join(base, n))
        parsed = [self._read(f) for f in sorted(files)]
        for p in parsed:
            for t in p["types"]:
                self.simple[t.rsplit("/", 1)[-1].split("$")[-1]].add(t)
        for p in parsed:
            self._analyse(p)

    def _read(self, path):
        src = strip(open(path, encoding="utf-8", errors="replace").read())
        pkg = re.search(r"\bpackage\s+([\w.]+)\s*;", src)
        pkg = pkg.group(1).replace(".", "/") if pkg else ""
        imports = {}
        for imp in re.findall(r"\bimport\s+([\w.]+)\s*;", src):
            imports[imp.rsplit(".", 1)[-1]] = imp.replace(".", "/")
        types = []
        for m in TYPE_DECL.finditer(src):
            types.append(f"{pkg}/{m.group(2)}" if pkg else m.group(2))
        return {"src": src, "pkg": pkg, "imports": imports, "types": types, "path": path}

    def resolve(self, name, p):
        name = re.sub(r"<.*", "", name).strip()
        if "." in name:
            first, rest = name.split(".", 1)
            if first in p["imports"]:
                return p["imports"][first] + "$" + rest.replace(".", "$")
            return name.replace(".", "/")
        if name in p["imports"]:
            return p["imports"][name]
        local = f"{p['pkg']}/{name}"
        if local in self.simple.get(name, ()):
            return local
        for t in self.simple.get(name, ()):
            return t
        return f"{p['pkg']}/{name}" if name[:1].isupper() and p["pkg"] else name

    def _analyse(self, p):
        src = p["src"]
        regions = []
        for m in TYPE_DECL.finditer(src):
            start = m.end() - 1
            end = close(src, start)
            internal = f"{p['pkg']}/{m.group(2)}" if p["pkg"] else m.group(2)
            supers = []
            for clause in (m.group(5), m.group(6)):
                if clause:
                    supers += [self.resolve(n, p) for n in split_types(clause)]
            self.types.setdefault(internal, {"supers": [], "methods": set()})["supers"] += supers
            regions.append((start, end, internal))
        for m in METHOD.finditer(src):
            name = m.group(2)
            before = src[max(0, m.start() - 8):m.start() + 1]
            if name in KEYWORDS or re.search(r"\bnew\s*$", before) or m.group(1) in ("new",):
                continue
            prev_word = re.search(r"(\w+)\s*$", src[:m.start(2)])
            if prev_word and prev_word.group(1) in ("new", "return", "else", "throw", "case"):
                continue
            start = m.end() - 1
            end = close(src, start)
            owner = None
            for rs, re_, t in regions:
                if rs <= m.start() <= re_ and (owner is None or rs >= owner[0]):
                    owner = (rs, t)
            if owner is None:
                continue
            t = owner[1]
            self.types[t]["methods"].add(name)
            body = src[start:end]
            meth = self.methods[(t, name)]
            for cls, fn in CALL_ABI.findall(body):
                if cls in self.binding and fn in self.binding[cls][1]:
                    meth["abi"].add(f"{self.binding[cls][0]}.{fn}")
            for cls, fn in CALL_STATIC.findall(body):
                if cls.startswith("Soul"):
                    continue
                target = self.resolve(cls, p)
                if target in self.types or cls in self.simple:
                    meth["calls"].add((target, fn))
            for fn in CALL_LOCAL.findall(body):
                if fn not in KEYWORDS:
                    meth["calls"].add((t, fn))

    def layer_supers(self, t, seen=None):
        """`t` and its supertypes that are layer types."""
        seen = seen if seen is not None else []
        if t in seen or t not in self.types:
            return seen
        seen.append(t)
        for s in self.types[t]["supers"]:
            self.layer_supers(s, seen)
        return seen

    def reach(self):
        """Interface functions each method reaches, through the calls it makes."""
        lookup = {}
        for (t, name) in list(self.methods):
            lookup[(t, name)] = (t, name)

        def target(t, name):
            for s in self.layer_supers(t):
                if (s, name) in self.methods:
                    return (s, name)
            return None

        edges = {}
        for key, meth in self.methods.items():
            out = set()
            for t, name in meth["calls"]:
                hit = target(t, name)
                if hit and hit != key:
                    out.add(hit)
            edges[key] = out
        abi = {k: set(m["abi"]) for k, m in self.methods.items()}
        changed = True
        while changed:
            changed = False
            for k, out in edges.items():
                before = len(abi[k])
                for o in out:
                    abi[k] |= abi[o]
                if len(abi[k]) != before:
                    changed = True
        return abi


# ---------------------------------------------------------------- class files

def class_info(data):
    """(this, super, interfaces, member refs {(class, name)}, named API types {internal})."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        return None
    count = struct.unpack(">H", data[8:10])[0]
    cp, pos, i = [None] * count, 10, 1
    try:
        while i < count:
            tag = data[pos]
            if tag == 1:
                ln = struct.unpack(">H", data[pos + 1:pos + 3])[0]
                cp[i] = data[pos + 3:pos + 3 + ln].decode("utf-8", "replace")
                pos += 3 + ln
            elif tag in (3, 4):
                pos += 5
            elif tag in (5, 6):
                pos += 9
                i += 1
            elif tag in (7, 8, 16, 19, 20):
                cp[i] = ("c", struct.unpack(">H", data[pos + 1:pos + 3])[0]) if tag == 7 else None
                pos += 3
            elif tag in (9, 10, 11):
                cp[i] = ("r",) + struct.unpack(">HH", data[pos + 1:pos + 5])
                pos += 5
            elif tag == 12:
                cp[i] = ("n",) + struct.unpack(">HH", data[pos + 1:pos + 5])
                pos += 5
            elif tag == 15:
                pos += 4
            elif tag in (17, 18):
                pos += 5
            else:
                return None
            i += 1
        this, sup, nif = struct.unpack(">HHH", data[pos + 2:pos + 8])
    except (struct.error, IndexError):
        return None

    def cls(idx):
        e = cp[idx] if 0 < idx < count else None
        return cp[e[1]] if isinstance(e, tuple) and e[0] == "c" else None

    interfaces = [cls(struct.unpack(">H", data[pos + 8 + 2 * k:pos + 10 + 2 * k])[0]) for k in range(nif)]
    refs, named = set(), set()
    for e in cp:
        if isinstance(e, tuple) and e[0] == "r":
            owner, nat = cls(e[1]), cp[e[2]]
            if owner and isinstance(nat, tuple):
                refs.add((owner, cp[nat[1]]))
        elif isinstance(e, str):
            for t in re.findall(r"L((?:org|io|com|net)/[\w/$]+);", e):
                named.add(t)
        elif isinstance(e, tuple) and e[0] == "c" and isinstance(cp[e[1]], str):
            named.add(cp[e[1]].lstrip("[").removeprefix("L").removesuffix(";"))
    return cls(this), cls(sup), [x for x in interfaces if x], refs, named


def jar_classes(data, depth=0):
    """The class files of a jar, also of the jars inside it."""
    try:
        z = zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile:
        return
    for name in z.namelist():
        if name.endswith(".class"):
            yield z.read(name)
        elif depth < 2 and (name.endswith(".jar") or name.endswith(".jarinjar")):
            yield from jar_classes(z.read(name), depth + 1)


def api_supers(jars):
    """API type -> its direct supertypes, from the API jars."""
    supers = {}
    for path in jars:
        if not os.path.isfile(path):
            continue
        for data in jar_classes(open(path, "rb").read()):
            info = class_info(data)
            if info and info[0] and is_api(info[0]):
                supers[info[0]] = [s for s in [info[1]] + info[2] if s]
    return supers


# ---------------------------------------------------------------- events

def event_kinds(src_dir, kinds):
    """Bukkit event class (internal name) -> native kind name, from the layer's tables."""
    consts, out = {}, {}
    files = {}
    for base, _, names in os.walk(src_dir):
        for n in names:
            if n.endswith(".java"):
                files[os.path.join(base, n)] = open(os.path.join(base, n), encoding="utf-8").read()
    for path, src in files.items():
        cls = os.path.basename(path)[:-5]
        for name, kind in re.findall(r"static final int (KIND\w*)\s*=\s*(?:\w+\s*\?\s*)?SoulEvents\.EVENT_(\w+)", src):
            consts[name] = kind
            consts[f"{cls}.{name}"] = kind

    def kind_of(expr):
        expr = expr.strip()
        m = re.fullmatch(r"SoulEvents\.EVENT_(\w+)", expr)
        return m.group(1) if m else consts.get(expr)

    for path, src in files.items():
        imports = {i.rsplit(".", 1)[-1]: i.replace(".", "/") for i in re.findall(r"\bimport\s+([\w.]+)\s*;", src)}

        def internal(name):
            if "." in name:
                return name.replace(".", "/")
            return imports.get(name)

        for name, expr in re.findall(r'"((?:org|io|com|net)/[\w/$]+)"\s*,\s*([\w.]+)\s*\)', src):
            k = kind_of(expr)
            if k:
                out[name] = k
        for name, expr in re.findall(r"\bm\.put\(([\w.]+)\.class\s*,\s*([\w.]+)\s*\)", src):
            k, n = kind_of(expr), internal(name)
            if k and n:
                out[n] = k
        for classes, expr in re.findall(r"for\s*\(\s*Class<\?\s*extends\s+Event>\s+c\s*:\s*List\.(?:<[^>]*>)?of\((.*?)\)\s*\)\s*\{\s*m\.put\(c\s*,\s*([\w.]+)\s*\)",
                                        src, re.S):
            k = kind_of(expr)
            for name in re.findall(r"([\w.]+)\.class", classes):
                n = internal(name)
                if k and n:
                    out[n] = k
    return {e: k for e, k in out.items() if k in kinds}


# ---------------------------------------------------------------- plugins

def fetch(entry, cache):
    url, sha = entry.get("url"), entry.get("sha256")
    if not url or entry.get("source") == "build":
        return None
    path = os.path.join(cache, sha + ".jar")
    if not os.path.isfile(path):
        req = urllib.request.Request(url, headers={"User-Agent": "openbukkit-capabilities"})
        data = urllib.request.urlopen(req, timeout=120).read()
        if hashlib.sha256(data).hexdigest() != sha:
            sys.exit(f"checksum mismatch for {url}")
        os.makedirs(cache, exist_ok=True)
        with open(path + ".part", "wb") as fh:
            fh.write(data)
        os.replace(path + ".part", path)
    return path


def plugin_use(path):
    """API member refs {(type, name)} and named API types of a plugin jar."""
    refs, named = set(), set()
    for data in jar_classes(open(path, "rb").read()):
        info = class_info(data)
        if not info:
            continue
        refs |= {(o, n) for o, n in info[3] if is_api(o)}
        named |= {t for t in info[4] if is_api(t)}
    return refs, named


# ---------------------------------------------------------------- matrix

def build(args):
    binding, kinds = bindings(BINDINGS)
    layer = Layer(os.path.join(ROOT, "bukkit/src"), binding)
    reach = layer.reach()
    supers = api_supers(args.api)

    def api_closure(t, seen):
        for s in supers.get(t, []):
            if is_api(s) and s not in seen:
                seen.add(s)
                api_closure(s, seen)
        return seen

    # API types each layer type stands for: its own API supertypes and those of its subtypes.
    direct, declared = {}, {}
    for t, info in layer.types.items():
        own = set()
        for s in info["supers"]:
            if is_api(s):
                own |= {s} | api_closure(s, set())
        direct[t] = own
        declared[t] = {s for s in info["supers"] if is_api(s)}
    children = collections.defaultdict(set)
    for t, info in layer.types.items():
        for s in info["supers"]:
            if s in layer.types:
                children[s].add(t)
    def owners(types, t, memo, stack=()):
        """The API types of `t` and of its subtypes."""
        if t in memo:
            return memo[t]
        if t in stack:
            return set()
        out = set(types.get(t, ()))
        for c in children.get(t, ()):
            out |= owners(types, c, memo, stack + (t,))
        memo[t] = out
        return out

    # Lookup with every API supertype (the type a plugin's call names); shown with the declared
    # ones only.
    api_map, shown = collections.defaultdict(set), collections.defaultdict(set)
    memo_all, memo_declared = {}, {}
    for (t, name), fns in reach.items():
        if not fns:
            continue
        for a in owners(direct, t, memo_all):
            api_map[(a, name)] |= fns
        for a in owners(declared, t, memo_declared):
            shown[(a, name)] |= fns
    events = event_kinds(os.path.join(ROOT, "bukkit/src"), kinds)

    used_by_layer = set().union(*reach.values()) if reach else set()
    lock = json.load(open(args.lock))
    plugins = []
    for name in sorted(lock, key=str.lower):
        path = fetch(lock[name], args.cache)
        if not path:
            plugins.append({"name": name, "version": lock[name].get("version", ""), "skipped": True})
            continue
        refs, named = plugin_use(path)
        fns = set()
        for owner, member in refs:
            key = (owner, member)
            if owner == "org/bukkit/Bukkit":
                key = ("org/bukkit/Server", member)
            fns |= api_map.get(key, set())
        evs = {events[t] for t in named if t in events}
        plugins.append({"name": name, "version": lock[name].get("version", ""), "functions": fns, "events": evs})
    return binding, kinds, shown, events, used_by_layer, plugins


def short(t):
    return t.rsplit("/", 1)[-1].replace("$", ".")


def render(binding, kinds, api_map, events, used, plugins):
    interfaces = sorted({i for i, _ in binding.values()}, key=lambda i: (["core", "common", "extension"].index(tier(i)), i))
    all_fns = {i: fns for i, fns in binding.values()}
    by_fn = collections.defaultdict(set)
    for (a, m), fns in api_map.items():
        for f in fns:
            by_fn[f].add(f"{short(a)}.{m}")
    tested = [p for p in plugins if not p.get("skipped")]
    fn_plugins = collections.Counter(f for p in tested for f in p["functions"])
    ev_plugins = collections.Counter(e for p in tested for e in p["events"])
    L = ["# Capability matrix", "",
         "<!-- Generated by scripts/capabilities.sh; do not edit. -->", "",
         "Which functions of the C interface the Open Bukkit Layer calls, for which Bukkit API methods, "
         "and which of them the plugins of the fixed test set (`scripts/plugins.lock.json`) reach. A host "
         "reads it to see what a part of the interface buys. The tiers are those of the interface "
         "(`soulshale_abi::tiers`): core is what plugins need to start.", "",
         "The table is a static analysis of the layer's sources and of the plugins' class files: a "
         "plugin may name a method it never calls, and calls through fields of the layer's own types "
         "are not followed, so it is a guide, not a guarantee. Missing functions only fail the Bukkit "
         "methods that use them (`UnsupportedOperationException`).", "",
         "## Plugins", "",
         "Interface functions each plugin reaches, per tier, and the event kinds it listens to.", "",
         "| Plugin | Version | Core | Common | Extension | Event kinds |", "|---|---|---|---|---|---|"]
    for p in plugins:
        if p.get("skipped"):
            L.append(f"| {p['name']} | {p['version']} | built from source, not analysed | | | |")
            continue
        per = collections.Counter(tier(f.split(".")[0]) for f in p["functions"])
        L.append(f"| {p['name']} | {p['version']} | {per['core']} | {per['common']} | {per['extension']} | {len(p['events'])} |")
    L += ["", "### Interfaces each plugin needs", "",
          "Functions per interface; `all` when the plugin reaches every function the layer calls there.", ""]
    for p in tested:
        per = collections.defaultdict(set)
        for f in p["functions"]:
            i, fn = f.split(".", 1)
            per[i].add(fn)
        parts = []
        for i in interfaces:
            if per.get(i):
                layer_fns = {f.split(".", 1)[1] for f in used if f.startswith(i + ".")}
                parts.append(f"{i} ({'all' if per[i] >= layer_fns else len(per[i])})")
        L.append(f"- **{p['name']}**: {', '.join(parts) or 'none'}")
        if p["events"]:
            L.append(f"  - events: {', '.join(f'`{e}`' for e in sorted(p['events']))}")
    L += ["", "## Interfaces", "",
          "| Interface | Tier | Functions the layer calls | Plugins of the set that reach it |", "|---|---|---|---|"]
    for i in interfaces:
        fns = all_fns[i]
        called = sorted(f for f in used if f.startswith(i + "."))
        reached = sum(1 for p in tested if any(f.startswith(i + ".") for f in p["functions"]))
        L.append(f"| `{i}` | {tier(i)} | {len(called)} of {len(fns)} | {reached} of {len(tested)} |")
    L += ["", "## Event kinds", "",
          "Native event kinds by the number of plugins of the set that listen to one of their Bukkit events.", "",
          "| Kind | Plugins | Bukkit events |", "|---|---|---|"]
    by_kind = collections.defaultdict(set)
    for e, k in events.items():
        by_kind[k].add(short(e))
    for k in sorted(by_kind, key=lambda k: (-ev_plugins[k], k)):
        ev = sorted(by_kind[k])
        L.append(f"| `{k}` | {ev_plugins[k]} | {', '.join(ev[:6])}{f' and {len(ev) - 6} more' if len(ev) > 6 else ''} |")
    L += ["", "## Functions", "",
          "Every function the layer calls, the Bukkit API methods that reach it (up to eight) and how many "
          "plugins of the set reach it.", ""]
    for i in interfaces:
        called = sorted(f for f in used if f.startswith(i + "."))
        if not called:
            continue
        L += [f"### `{i}` ({tier(i)})", "", "| Function | Plugins | Bukkit API |", "|---|---|---|"]
        for f in called:
            methods = sorted(by_fn.get(f, ()))
            more = f" and {len(methods) - 8} more" if len(methods) > 8 else ""
            L.append(f"| `{f.split('.', 1)[1]}` | {fn_plugins[f]} | {', '.join(methods[:8])}{more} |")
        L.append("")
    return "\n".join(L).rstrip() + "\n"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--api", default="", help="the API jars, separated by ':'")
    ap.add_argument("--cache", help="folder for the plugin jars")
    ap.add_argument("--check-bindings", action="store_true",
                    help="only check that the bindings and their event kinds are found (quick check)")
    ap.add_argument("--lock", default=os.path.join(ROOT, "scripts", "plugins.lock.json"))
    ap.add_argument("--out", default=os.path.join(ROOT, "docs", "capabilities.md"))
    args = ap.parse_args()
    if args.check_bindings:
        binding, kinds = bindings(BINDINGS)
        if not binding or "SoulEvents" not in binding or not binding["SoulEvents"][1]:
            sys.exit(f"no binding classes with functions (SoulEvents) in {BINDINGS}")
        return
    if not args.cache:
        ap.error("--cache is required")
    args.api = [p for p in args.api.split(":") if p]
    text = render(*build(args))
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        fh.write(text)
    print(f"wrote {args.out}")


if __name__ == "__main__":
    main()
