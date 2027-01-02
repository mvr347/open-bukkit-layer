# SPDX-License-Identifier: Apache-2.0
"""Plugin test: runs the most used Paper/Spigot plugins on a host of the layer, one server per plugin.

Started by scripts/plugin-test.sh (which builds the layer and the probe plugin). Steps:
1. Catalogue: the most downloaded plugins for Minecraft 26.x on Hangar and Modrinth (merged by
   rank, deduplicated by name), cached in <out>/catalogue.json (--refresh renews it).
2. Download: each plugin's newest 26.x jar and the jars of the plugins it needs (depend /
   required dependencies) into the cache; nothing is kept in the repository.
3. Run: per plugin (and per combination of --combo) a fresh server directory with the layer, the
   probe plugin and the jars; the server starts, a bot joins, walks, chats and runs every
   command the plugin registered, then the server stops.
4. Report: <out>/report.md and report.json with a status per plugin (pass, errors, disabled,
   not-loaded, crash, skip) and the API methods the plugins hit that the layer does not have.
"""

import argparse
import concurrent.futures
import glob
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import threading
import zipfile
import time
import urllib.parse
import urllib.request
import zipfile

UA = "openbukkit-plugin-test"
# The line a host logs once it accepts players (Vanilla's "Done (<seconds>s)!").
READY = r"Done \("
GAME_VERSIONS = ["26.4.1", "26.4", "26.3", "26.2", "26.1.2", "26.1.1", "26.1"]
# The Minecraft version the layer is built for (nms/minecraft.txt).
MINECRAFT = GAME_VERSIONS[0]
LOADERS = ["paper", "spigot", "bukkit", "purpur", "folia"]
# Plugins that are neither on Hangar nor on Modrinth but are needed by many others.
KNOWN = {
    "vault": "https://github.com/MilkBowl/Vault/releases/download/1.7.3/Vault.jar",
}
# Soft dependencies a plugin cannot run without in practice (it fails on a missing class or
# disables itself otherwise): tested together, as servers run them.
USES = {
    "prefix": ["LuckPerms"],
    "auctionhouse": ["Vault", "EssentialsX"],
    "quickshophikari": ["Vault", "EssentialsX"],
    "nexusauctionhouse": ["Vault", "EssentialsX"],
    "nminimap": ["AnvilORM"],
    "deluxemenus": ["PlaceholderAPI"],
    "autosellchests": ["Vault", "EssentialsX", "EconomyShopGUI"],
}
# Jars that are no plugins of their own on Paper either: skipped with the reason.
NOT_PLUGINS = {
    "bentoboxaoneblock": "a BentoBox addon (BentoBox moves it to its addons folder and loads it there)",
}
DEFAULT_COMBOS = [
    "LuckPerms,Vault,EssentialsX,PlaceholderAPI",
    "WorldEdit,WorldGuard",
    "ProtocolLib,PacketEvents",
]
BOT = "pt00000"


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def http(url, attempts=7):
    """GET with retries: network errors and rate limits (429, 503, GitHub's 403 with no requests
    left) wait as the server asks (Retry-After, X-RateLimit-Reset), else 2, 5, 11, 23, ... s."""
    for i in range(attempts):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read()
        except Exception as e:  # noqa: BLE001 - network errors of any kind are retried
            code = getattr(e, "code", None)
            if i == attempts - 1 or code in (400, 401, 404, 410):
                raise
            headers = getattr(e, "headers", None) or {}
            limited = code == 429 or (code == 403 and headers.get("X-RateLimit-Remaining") == "0")
            if code == 403 and not limited:
                raise
            wait = 2 + 3 * (2 ** i - 1)
            try:
                if headers.get("Retry-After"):
                    wait = max(wait, int(headers["Retry-After"]))
                elif limited and headers.get("X-RateLimit-Reset"):
                    wait = max(wait, int(headers["X-RateLimit-Reset"]) - int(time.time()))
            except ValueError:
                pass
            wait = min(wait, 300)
            log(f"{url}: {e}; again in {wait} s")
            time.sleep(wait)
    return b""


def http_json(url):
    return json.loads(http(url))


def norm(name):
    return re.sub(r"[^a-z0-9]", "", name.lower())


# ---------------------------------------------------------------- catalogue

def modrinth_top(n):
    out = []
    facets = json.dumps([["project_type:plugin"], [f"categories:{l}" for l in LOADERS],
                         [f"versions:{v}" for v in GAME_VERSIONS]])
    offset = 0
    while len(out) < n:
        q = urllib.parse.urlencode({"limit": 100, "offset": offset, "index": "downloads", "facets": facets})
        hits = http_json(f"https://api.modrinth.com/v2/search?{q}")["hits"]
        if not hits:
            break
        for h in hits:
            out.append({"source": "modrinth", "id": h["project_id"], "slug": h["slug"], "title": h["title"],
                        "downloads": h["downloads"]})
        offset += 100
    return out[:n]


def hangar_top(n):
    out = []
    offset = 0
    while len(out) < n:
        q = urllib.parse.urlencode({"limit": 25, "offset": offset, "sort": "-downloads", "platform": "PAPER",
                                    "version": GAME_VERSIONS[0]})
        res = http_json(f"https://hangar.papermc.io/api/v1/projects?{q}")["result"]
        if not res:
            break
        for p in res:
            out.append({"source": "hangar", "id": p["namespace"]["slug"], "slug": p["namespace"]["slug"],
                        "title": p["name"], "downloads": p["stats"]["downloads"]})
        offset += 25
    return out[:n]


def catalogue(n):
    lists = [hangar_top(n), modrinth_top(n)]
    merged, seen = [], set()
    for i in range(max(len(l) for l in lists)):
        for l in lists:
            if i < len(l) and norm(l[i]["title"]) not in seen:
                seen.add(norm(l[i]["title"]))
                merged.append(l[i])
    return merged


# ---------------------------------------------------------------- downloads

def resolve(entry):
    """The newest 26.x jar of a catalogue entry: (url, file name, version, required dependency entries)."""
    if entry["source"] == "hangar":
        for channel in ("Release", None):
            params = {"limit": 1, "platform": "PAPER"}
            if channel:
                params["channel"] = channel
            for gv in GAME_VERSIONS:
                params["platformVersion"] = gv
                res = http_json(f"https://hangar.papermc.io/api/v1/projects/{entry['id']}/versions?"
                                + urllib.parse.urlencode(params))["result"]
                if res:
                    v = res[0]
                    d = v["downloads"].get("PAPER") or {}
                    url = d.get("downloadUrl") or d.get("externalUrl")
                    name = (d.get("fileInfo") or {}).get("name") or f"{entry['slug']}.jar"
                    deps = [{"source": "hangar", "id": str(x["projectId"]), "slug": x["name"], "title": x["name"]}
                            for x in v.get("pluginDependencies", {}).get("PAPER", [])
                            if x.get("required") and x.get("projectId")]
                    return url, name, v["name"], deps
        return None
    q = urllib.parse.urlencode({"loaders": json.dumps(LOADERS), "game_versions": json.dumps(GAME_VERSIONS)})
    versions = http_json(f"https://api.modrinth.com/v2/project/{entry['id']}/version?{q}")
    if not versions:
        return None
    # A Folia-only build refuses other servers: the newest build for Paper or Spigot first.
    v = next((x for x in versions if set(x.get("loaders", [])) - {"folia"}), versions[0])
    f = next((f for f in v["files"] if f.get("primary")), v["files"][0] if v["files"] else None)
    if f is None:
        return None
    deps = [{"source": "modrinth", "id": d["project_id"], "slug": d["project_id"], "title": d["project_id"]}
            for d in v.get("dependencies", []) if d.get("dependency_type") == "required" and d.get("project_id")]
    return f["url"], f["filename"], v["version_number"], deps


def download(url, cache):
    os.makedirs(cache, exist_ok=True)
    name = re.sub(r"[^A-Za-z0-9._+-]", "_", urllib.parse.unquote(url.rsplit("/", 1)[-1].split("?")[0]))
    if not name.endswith(".jar"):
        name += ".jar"
    path = os.path.join(cache, f"{hashlib.sha1(url.encode()).hexdigest()[:10]}-{name}")
    if not os.path.exists(path):
        data = http(url)
        with open(path + ".part", "wb") as fh:
            fh.write(data)
        os.replace(path + ".part", path)
    return path


def plugin_meta(jar):
    """name, hard dependencies, soft dependencies and whether it is a Bukkit/Paper plugin."""
    try:
        with zipfile.ZipFile(jar) as z:
            names = set(z.namelist())
            for f in ("paper-plugin.yml", "plugin.yml"):
                if f in names:
                    return parse_yml(z.read(f).decode("utf-8", "replace"), f == "paper-plugin.yml")
    except (zipfile.BadZipFile, OSError):
        pass
    return None


def parse_yml(text, paper):
    try:
        import yaml
        d = yaml.safe_load(text) or {}
    except Exception:  # noqa: BLE001 - fall back to a line parser for odd files or without PyYAML
        d = {}
        m = re.search(r"^name:\s*['\"]?([^'\"\n]+)", text, re.M)
        if m:
            d["name"] = m.group(1).strip()
        m = re.search(r"^depend:\s*\[([^\]]*)\]", text, re.M)
        if m:
            d["depend"] = [x.strip(" '\"") for x in m.group(1).split(",") if x.strip()]
    if not isinstance(d, dict):
        d = {}
    listed = lambda v: [v] if isinstance(v, str) else list(v) if isinstance(v, list) else []  # noqa: E731
    depend = listed(d.get("depend"))
    soft = listed(d.get("softdepend"))
    deps = d.get("dependencies")
    server = deps.get("server") if paper and isinstance(deps, dict) else None
    if isinstance(server, dict):
        for k, v in server.items():
            required = v.get("required", True) if isinstance(v, dict) else True
            (depend if required else soft).append(k)
    return {"name": str(d.get("name", "")), "depend": [str(x) for x in depend],
            "softdepend": [str(x) for x in soft], "provides": [str(x) for x in listed(d.get("provides"))]}


def find_by_name(name):
    """A catalogue-like entry for a plugin found by its name on Hangar, Modrinth or in KNOWN."""
    if norm(name) in KNOWN:
        return {"source": "url", "id": KNOWN[norm(name)], "slug": name, "title": name}
    try:
        res = http_json("https://hangar.papermc.io/api/v1/projects?"
                        + urllib.parse.urlencode({"q": name, "limit": 10, "platform": "PAPER"}))["result"]
        for p in res:
            if norm(p["name"]) == norm(name):
                return {"source": "hangar", "id": p["namespace"]["slug"], "slug": p["namespace"]["slug"],
                        "title": p["name"]}
        facets = json.dumps([["project_type:plugin"], [f"categories:{l}" for l in LOADERS]])
        hits = http_json("https://api.modrinth.com/v2/search?"
                         + urllib.parse.urlencode({"query": name, "limit": 10, "facets": facets}))["hits"]
        for h in hits:
            if norm(h["title"]) == norm(name) or norm(h["slug"]) == norm(name):
                return {"source": "modrinth", "id": h["project_id"], "slug": h["slug"], "title": h["title"]}
    except Exception as e:  # noqa: BLE001
        log(f"search {name}: {e}")
    return None


class Store:
    """Downloaded jars by plugin name (from their plugin.yml), resolved once each."""

    def __init__(self, cache):
        self.cache = cache
        self.by_name = {}
        self.lock = threading.Lock()

    def fetch(self, entry):
        """Downloads an entry's jar: {'jar', 'version', 'meta'} or {'skip': reason}."""
        try:
            if entry["source"] == "url":
                url, version, deps = entry["id"], "", []
            else:
                r = resolve(entry)
                if r is None or not r[0]:
                    return {"skip": "no 26.x download"}
                url, _, version, deps = r
            jar = download(url, self.cache)
        except Exception as e:  # noqa: BLE001
            return {"skip": f"download failed: {e}"}
        try:
            meta = plugin_meta(jar)
        except Exception as e:  # noqa: BLE001 - a broken plugin.yml is reported, not fatal
            return {"skip": f"unreadable plugin.yml: {e}"}
        if meta is None or not meta["name"]:
            return {"skip": "no plugin.yml (not a Bukkit/Paper plugin jar)"}
        got = {"jar": jar, "version": version, "meta": meta, "deps": deps}
        with self.lock:
            for n in [meta["name"]] + meta["provides"]:
                self.by_name.setdefault(norm(n), got)
        return got

    def lookup(self, name):
        """A plugin by name that no fetched jar provides: found on Hangar, Modrinth or in KNOWN."""
        entry = find_by_name(name)
        return self.fetch(entry) if entry else {"skip": "not found"}

    def closure(self, got, own=None, skip=()):
        """The jars a plugin needs (its own first), or a reason why a dependency is missing. A
        dependency comes first from own (provided(...) of the plugins tested together): with
        FastAsyncWorldEdit in the set, PlotSquared's WorldEdit is FastAsyncWorldEdit, not a second
        WorldEdit beside it. Dependencies named in skip (normalised) take no jar."""
        own = own or {}
        jars, done = [got["jar"]], {norm(got["meta"]["name"]), *skip}
        todo = list(got["meta"]["depend"]) + USES.get(norm(got["meta"]["name"]), [])
        for d in got.get("deps", []):
            dep = self.fetch(d)
            if "jar" in dep and norm(dep["meta"]["name"]) in skip:
                continue
            if "jar" in dep and own.get(norm(dep["meta"]["name"]), dep) is not dep:
                continue  # one of the plugins tested together provides it
            if "jar" in dep and dep["jar"] not in jars:
                jars.append(dep["jar"])
                done.add(norm(dep["meta"]["name"]))
                todo += dep["meta"]["depend"]
        while todo:
            name = todo.pop()
            if norm(name) in done:
                continue
            done.add(norm(name))
            with self.lock:
                dep = own.get(norm(name)) or self.by_name.get(norm(name))
            if dep is None:
                dep = self.lookup(name)
                if "jar" not in dep:
                    return None, f"needs {name} ({dep['skip']})"
            if dep["jar"] not in jars:
                jars.append(dep["jar"])
            todo += dep["meta"]["depend"]
        return jars, None


def provided(gots):
    """The plugin names (their own, then what they provide) of fetched plugins: {norm name: got}."""
    own = {}
    for got in gots:
        own.setdefault(norm(got["meta"]["name"]), got)
    for got in gots:
        for n in got["meta"]["provides"]:
            own.setdefault(norm(n), got)
    return own


def double_provider(jars):
    """Why jars tested together cannot be: two of them are or provide the same plugin (WorldEdit
    beside FastAsyncWorldEdit, which brings its own WorldEdit classes), else None."""
    seen = {}
    for jar in jars:
        meta = plugin_meta(jar) or {"name": "", "provides": []}
        for n in {norm(x) for x in [meta["name"]] + meta["provides"] if x}:
            if n in seen and seen[n] != meta["name"]:
                return f"{seen[n]} and {meta['name']} are both {n}"
            seen[n] = meta["name"]
    return None


# ---------------------------------------------------------------- runs

# The world seed of every comparison run. Vanilla repeats this seed's world spawn (-128, 71, 16) in every new
# world; with seed 1 the spawn lies under trees whose order of generation varies, so Vanilla itself writes
# y 70, 74 or 78 and two servers differ without a fault.
SEED = 4
PROPERTIES = f"""server-port={{port}}
online-mode=false
enforce-secure-profile=false
level-seed={SEED}
spawn-protection=0
view-distance=4
simulation-distance=4
allow-flight=true
pause-when-empty-seconds=0
"""

NOT_IMPLEMENTED = re.compile(r"Open Bukkit Layer: (.+?) (?:is|are) not implemented yet")
NEEDS_NMS = re.compile(r"Open Bukkit Layer: (.+?) needs Minecraft's internals")
# Log errors that come from the test setup, not from the server: a plugin without its account
# or token, without internet access, or noting what kind of server it runs on. Reported as notes.
ENVIRONMENT = re.compile(
    r"No bot token has been set|Failed to enable geolocation|does not properly support Bukkit plugins that rely on internal"
    r"|Failed to create event \(status \d+\)|\[Essentials\] You are running an unsupported server version"
    r"|Failed to load a bot\. Please make sure that the token|Tried to enable Dynmap support, Dynmap was not found"
    # mclo.gs shares the log with its internet service, which the test does not reach
    r"|An error occurred when uploading your log|gs\.mclo\.api\.APIException"
    # the test servers run in offline mode; a plugin's own web panel on a fixed port another test holds
    r"|Your server is running in offline mode|\[MCPanel\] Failed to start MCPanel: Address already in use"
    # a plugin's data pack function for older versions (old game rule names), which Vanilla rejects too
    r"|Failed to load function \S+: Whilst parsing command on line \d+: command\.unknown\.argument at position \d+: gamerule"
    # Sleep's functions run /tick, which needs permission level 3 (functions have 2): Vanilla rejects them too
    r"|Failed to load function sleep:app/tick_\S+: Whilst parsing command on line \d+: (?:command\.unknown\.argument"
    r"|Unknown or incomplete command)"
    # update checks need the internet, which the test servers may not reach
    r"|cannot check for updates|Failed to check for updates|Failed to check for latest release"
    r"|Failed to parse packetevents version"
    r"|GitHub returned status code 403|Server returned HTTP response code: 403 for URL: https://api\.github\.com/"
    # the test servers run in offline mode: Mojang knows no profile of the test players' UUIDs
    r"|Could not fetch name for uuid: .*api\.minecraftservices\.com/minecraft/profile/lookup"
    # a Paper method with the plugin's relocated Adventure in its signature: Paper has none either
    r"|NoSuchMethodError: '[^']*(?<!net\.kyori)\.adventure\.text\.Component"
    # the probe's command that throws on purpose (the scenario "Remote console")
    r"|Unhandled exception executing command 'ssrcon' in plugin"
    # the test runs commands without arguments: a plugin that reads the first one unchecked fails on Paper too
    r"|Unhandled exception executing command '\S+' in plugin .*ArrayIndexOutOfBoundsException: Index 0 out of bounds for length 0")
# The plugin's own word that it does not support this Minecraft version (it would fail on Paper
# the same way): reported as not-ready, not as the layer's failure.
NOT_READY = [
    (re.compile(r"Unsupported minecraft server version"), f"the plugin rejects {MINECRAFT}"),
    (re.compile(r"Minecraft [\d.]+ is not supported"), f"the plugin rejects {MINECRAFT}"),
    (re.compile(r"Missing NMSWrapper implementation for version|No implementation found for version"),
     f"the plugin has no Minecraft internals adapter for {MINECRAFT}"),
    (re.compile(r"supports Minecraft \S+ up to \(not including\) "), f"the plugin rejects {MINECRAFT}"),
    (re.compile(r"Missing required JVM argument: -javaagent"), "needs a Java agent at JVM start (Nova)"),
    (re.compile(r"ChannelNotRegisteredException"), "sends on a channel it never registered (Paper throws as well)"),
    (re.compile(r"kr\.toxicity\.hud\.shaded\.kotlin\.UninitializedPropertyAccessException: lateinit property nms"),
     f"the plugin has no Minecraft internals adapter for {MINECRAFT}"),
    (re.compile(r"UnsupportedClassVersionError: .* class file version \d+\.0|is built for Java \d+, the layer runs on Java"),
     "built for a newer Java than the runtime the test ran on"),
    (re.compile(r"Failed same module check: subclass \S+ .* sealed class net\.kyori\.adventure\."),
     "implements a sealed Adventure type of an older Adventure (Paper's Adventure refuses it as well)"),
    (re.compile(r"Migration of schema \S+ to version .* failed! Changes successfully rolled back"),
     "its own database migration fails on its default database (Paper fails the same way)"),
    (re.compile(r"ClassCastException: class [\w.]+\.net\.kyori\.adventure\.text\.\w+ cannot be cast to class net\.kyori\.adventure\.text\.Component"),
     "hands its relocated Adventure components to the server (Paper fails the same way)"),
    (re.compile(r'Cannot invoke "String\.equalsIgnoreCase\(String\)" because "lang" is null'),
     "reads its configuration before writing it on the first start (Paper fails the same way)"),
]
MOJANG_CLASS_MISSING = re.compile(r"NoClassDefFoundError: (net/minecraft/[\w/$]+)")
EXCEPTION = re.compile(r"((?:[a-z][\w$]*\.)+[A-Z][\w$]*(?:Exception|Error))(?::\s*(.*))?$")


class LayerReplaced(RuntimeError):
    """The server runs another layer than the one the test gave it."""


def layer_env(**more):
    """The environment of every test server: it keeps the layer it is given, also when the release
    made for the server is newer (plugins.openbukkit.auto-update), and never says in the compared
    console that a newer server is out (updates.check)."""
    return dict(os.environ, SOULSHALE_PLUGINS__OPENBUKKIT__AUTO_UPDATE="false", SOULSHALE_UPDATES__CHECK="false", **more)


def layer_sums(workdir):
    """The SHA-256 of the layer's own files in a server folder: {name: sum}, empty without a layer."""
    layer = os.path.join(workdir, "plugins", "openbukkit")
    sums = {}
    for name in sorted(os.listdir(layer)) if os.path.isdir(layer) else []:
        if name == "plugin.toml" or name.endswith((".jar", ".so", ".dll", ".dylib")):
            with open(os.path.join(layer, name), "rb") as fh:
                sums[name] = hashlib.file_digest(fh, "sha256").hexdigest()
    return sums


def check_layer(workdir, given):
    """Raises LayerReplaced when the layer in a server folder is not the one of `given` (layer_sums before the start)."""
    now = layer_sums(workdir)
    changed = [name for name in given if now.get(name) != given[name]]
    if changed:
        raise LayerReplaced(f"the server in {workdir} replaced the layer it was given ({', '.join(changed)} changed): "
                            "the run would test another layer")


class Server:
    def __init__(self, command, workdir, port, env=None):
        self.workdir, self.port = workdir, port
        self.logpath = os.path.join(workdir, "server.log")
        self.logfile = open(self.logpath, "w")
        self.given_layer = layer_sums(workdir)
        env = env or layer_env(SOULSHALE_PLUGINS__OPENBUKKIT__AUTO_SETUP="false")
        self.proc = subprocess.Popen(shlex.split(command) if isinstance(command, str) else command, cwd=workdir,
                                     stdin=subprocess.PIPE, stdout=self.logfile, stderr=subprocess.STDOUT, env=env,
                                     text=True)

    def text(self):
        with open(self.logpath, errors="replace") as fh:
            return fh.read()

    def send(self, line):
        try:
            self.proc.stdin.write(line + "\n")
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError):
            pass

    def wait_for(self, pattern, timeout):
        end = time.time() + timeout
        while time.time() < end:
            if re.search(pattern, self.text()):
                if self.given_layer:  # replaced only at the start: checked once
                    given, self.given_layer = self.given_layer, None
                    check_layer(self.workdir, given)
                return True
            if self.proc.poll() is not None:
                return False
            time.sleep(0.5)
        return False

    def stop(self):
        if self.proc.poll() is None:
            self.send("stop")
            try:
                self.proc.wait(60)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()
        self.logfile.close()


class Bot:
    def __init__(self, binary, port, logpath):
        self.joined = 0
        self.kicks = 0
        self.err = open(logpath, "w")
        self.proc = subprocess.Popen([binary, "--host", "127.0.0.1", "--port", str(port), "--prefix", "pt",
                                      "--movement", "random", "--radius", "6", "--chat-interval", "0",
                                      "--view-distance", "4"],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, text=True)
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.proc.stdout:
            try:
                m = json.loads(line)
            except ValueError:
                continue
            self.joined = max(self.joined, m.get("joined", 0))
            self.kicks += m.get("kicks", 0)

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


def run_case(args, name, jars, port):
    work = os.path.join(args.out, "run", re.sub(r"[^A-Za-z0-9._-]", "_", name))
    shutil.rmtree(work, ignore_errors=True)
    plugins = os.path.join(work, "plugins")
    os.makedirs(plugins)
    layer = os.path.join(plugins, "openbukkit")
    os.makedirs(layer)
    if getattr(args, "libraries", None) and os.path.isdir(args.libraries):
        # Shared read-only, except the folder NMS mode unpacks Mojang's jar into (per run).
        libraries = os.path.join(layer, "libraries")
        os.makedirs(libraries)
        for entry in os.listdir(args.libraries):
            if entry != "minecraft":
                os.symlink(os.path.abspath(os.path.join(args.libraries, entry)), os.path.join(libraries, entry))
    for f in os.listdir(args.layer):
        src = os.path.join(args.layer, f)
        if os.path.isdir(src):
            shutil.copytree(src, os.path.join(layer, f))
        else:
            shutil.copy2(src, layer)
    shutil.copy2(args.probe, plugins)
    for j in jars:
        shutil.copy2(j, plugins)
    if getattr(args, "server_cache", None) and os.path.isdir(args.server_cache):
        # The server's Vanilla data (Mojang's server jar), shared instead of downloaded per run.
        os.symlink(os.path.abspath(args.server_cache), os.path.join(work, "cache"))
    if getattr(args, "world", None) and os.path.isdir(args.world):
        shutil.copytree(args.world, os.path.join(work, "world"), symlinks=True)
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(PROPERTIES.format(port=port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    result = {"crash": False, "joined": False, "commands": []}
    server = Server(args.server, work, port)
    try:
        if not server.wait_for(args.ready, args.start_timeout):
            result["crash"] = server.proc.poll() is not None
            result["timeout"] = not result["crash"]
            return finish(server, result, work)
        probe_file = os.path.join(plugins, "OpenBukkitProbe", "plugins.json")
        end = time.time() + 30
        while not os.path.exists(probe_file) and time.time() < end:
            time.sleep(0.5)
        try:
            with open(probe_file) as fh:
                result["probe"] = json.load(fh)
        except (OSError, ValueError):
            result["probe"] = None
        bot = Bot(args.loadbot, port, os.path.join(work, "bot.log"))
        bot.send("target 1")
        end = time.time() + 45
        while bot.joined < 1 and time.time() < end and server.proc.poll() is None:
            time.sleep(0.5)
        result["joined"] = bot.joined >= 1
        if result["joined"]:
            server.send(f"op {BOT}")
            time.sleep(3)
            bot.send("say hello from the plugin test")
            commands = []
            for p in result["probe"] or []:
                if norm(p["name"]) in args.tested_names.get(name, set()):
                    commands += p["commands"]
            for c in commands[:args.max_commands]:
                bot.send(f"say /{c}")
                result["commands"].append(c)
                time.sleep(1.2)
            time.sleep(4)
        result["kicks"] = bot.kicks
        bot.quit()
        time.sleep(2)
        result["crash"] = server.proc.poll() is not None
    finally:
        if server.proc.poll() is None:
            server.stop()
        else:
            server.logfile.close()
    return finish(server, result, work)


def prepare_template(args):
    """One server run with only the probe: the layer's downloaded libraries and a generated world,
    shared by all runs (the libraries as a link, the world as a copy)."""
    template = os.path.join(args.out, "template")
    # The template of another seed is made again.
    stamp = os.path.join(template, f"seed-{SEED}")
    if not all(os.path.exists(p) for p in (os.path.join(template, "world"), os.path.join(template, "cache"), stamp)):
        log("first run: downloading the layer's libraries and generating the world ...")
        args.world = None
        args.tested_names = {}
        r = run_case(args, "template", [], args.port)
        work = os.path.join(args.out, "run", "template")
        if not os.path.isdir(os.path.join(work, "world")):
            sys.exit(f"the template run failed, see {r['log']}")
        shutil.rmtree(template, ignore_errors=True)
        os.makedirs(template)
        shutil.move(os.path.join(work, "world"), os.path.join(template, "world"))
        # The probe's bot joined this run: no test starts with a player who played before.
        for d in ("players", "playerdata", "advancements", "stats"):
            shutil.rmtree(os.path.join(template, "world", d), ignore_errors=True)
        if os.path.isdir(os.path.join(work, "cache")):
            shutil.move(os.path.join(work, "cache"), os.path.join(template, "cache"))
        libs = os.path.join(work, "plugins", "openbukkit", "libraries")
        if os.path.isdir(libs):
            shutil.move(libs, os.path.join(template, "libraries"))
        shutil.rmtree(work, ignore_errors=True)
        with open(stamp, "w"):
            pass
    args.world = os.path.join(template, "world")
    args.server_cache = os.path.join(template, "cache")
    args.libraries = os.path.join(template, "libraries")


def finish(server, result, work):
    if server.proc.poll() is None:
        server.stop()
    text = server.text()
    result["log"] = os.path.relpath(server.logpath)
    result["not_needed"] = re.findall(r"\] (\S+) \(\S+\) is not loaded: Soulshale accepts", text)
    result["not_implemented"] = sorted(set(NOT_IMPLEMENTED.findall(text)) | {f"{m} (NMS)" for m in NEEDS_NMS.findall(text)})
    errors = []
    notes = []
    for line in text.splitlines():
        # Errors only: plugins' own warnings (a dependency of another version) are not failures.
        if "/ERROR]" in line or line.startswith("Exception in thread"):
            (notes if ENVIRONMENT.search(line) else errors).append(strip_ansi(line).strip()[:300])
    exceptions = {}
    # The log line a stack trace belongs to: traces under a line of the test setup are notes.
    header = ""
    for line in text.splitlines():
        stripped = line.lstrip()
        if not stripped.startswith(("at ", "Caused by:", "Suppressed:", "...")) and not EXCEPTION.match(stripped):
            header = line
        if ENVIRONMENT.search(header) or ENVIRONMENT.search(line):
            continue
        m = EXCEPTION.search(strip_ansi(line).strip())
        if m and not stripped.startswith("at "):
            key = (m.group(1) + (": " + m.group(2) if m.group(2) else ""))[:200]
            exceptions[key] = exceptions.get(key, 0) + 1
    result["errors"] = errors[:20]
    for pattern, why in NOT_READY:
        if pattern.search(text):
            result["not_ready"] = why
            break
    else:
        gone = [c for c in MOJANG_CLASS_MISSING.findall(text) if c not in minecraft_classes(CACHE_DIR)]
        if gone:
            result["not_ready"] = f"built for another Minecraft version ({gone[0]} is not in {MINECRAFT})"
    result["notes"] = notes[:5]
    result["exceptions"] = sorted(exceptions, key=lambda k: -exceptions[k])[:15]
    return result


_MINECRAFT_CLASSES = {}
CACHE_DIR = ""  # set by main: the download cache (Mojang's server jar)


def minecraft_classes(cache):
    """Class names (internal) of Mojang's server jar of nms/minecraft.txt in the cache, empty when it is not there."""
    if cache not in _MINECRAFT_CLASSES:
        names = set()
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "nms", "minecraft.txt")) as f:
            sha = [line.split()[2] for line in f if line.strip() and not line.startswith("#")][0]
        for jar in glob.glob(os.path.join(cache, "minecraft", sha, "META-INF", "versions", "*", "server-*.jar")):
            with zipfile.ZipFile(jar) as z:
                names |= {n[:-6] for n in z.namelist() if n.endswith(".class")}
        _MINECRAFT_CLASSES[cache] = names
    return _MINECRAFT_CLASSES[cache]


def strip_ansi(s):
    return re.sub(r"\x1b\[[0-9;]*m", "", s)


def status(result, tested):
    if result.get("skip"):
        return "skip"
    if result.get("not_ready") and not result.get("not_implemented"):
        return "not-ready"
    if result.get("crash"):
        return "crash"
    if result.get("timeout"):
        return "timeout"
    if tested and all(t in result.get("not_needed", []) for t in tested):
        return "not-needed"
    probe = {norm(p["name"]): p for p in result.get("probe") or []}
    for t in tested:
        if norm(t) not in probe:
            return "not-loaded"
        if not probe[norm(t)]["enabled"] or any(f"Error enabling {t}:" in e for e in result.get("errors", [])):
            return "disabled"
    if not result.get("joined"):
        return "no-join"
    if result.get("not_implemented") or result.get("exceptions") or result.get("errors") or result.get("kicks"):
        return "errors"
    return "pass"


# ---------------------------------------------------------------- main

def run_gate():
    """On a machine shared with other heavy work: starts this script again through the command
    HEAVY_RUN_GATE names (`<gate> run <command>`), which runs it once there is room for its servers."""
    gate = os.environ.pop("HEAVY_RUN_GATE", "")
    if gate:
        os.execvp(gate, [gate, "run", sys.executable, *sys.argv])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--ready", default=READY, help="regular expression of the host's log line once it runs")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True, help="the built plugins/openbukkit directory")
    ap.add_argument("--probe", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--top", type=int, default=100)
    ap.add_argument("--start", type=int, default=0, help="skip this many catalogue entries (test a later range)")
    ap.add_argument("--jobs", type=int, default=4)
    ap.add_argument("--port", type=int, default=31200)
    ap.add_argument("--only", default="", help="comma separated plugin names (catalogue titles)")
    ap.add_argument("--combo", action="append", default=[], help="plugins that run together, comma separated")
    ap.add_argument("--no-combos", action="store_true")
    ap.add_argument("--refresh", action="store_true")
    ap.add_argument("--max-commands", type=int, default=12)
    ap.add_argument("--start-timeout", type=int, default=180)
    args = ap.parse_args()
    run_gate()
    global CACHE_DIR
    CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)

    cat_path = os.path.join(args.out, "catalogue.json")
    if args.refresh or not os.path.exists(cat_path):
        log("reading the most downloaded plugins of Hangar and Modrinth ...")
        cat = catalogue(args.top)
        with open(cat_path, "w") as fh:
            json.dump(cat, fh, indent=1)
    with open(cat_path) as fh:
        cat = json.load(fh)
    if len(cat) < args.top:
        cat = catalogue(args.top)
        with open(cat_path, "w") as fh:
            json.dump(cat, fh, indent=1)
    cat = cat[args.start:args.top]
    if args.only:
        wanted = {norm(x) for x in args.only.split(",")}
        cat = [c for c in cat if norm(c["title"]) in wanted or norm(c["slug"]) in wanted]

    prepare_template(args)
    store = Store(os.path.join(args.cache, "plugin-test"))
    log(f"downloading {len(cat)} plugins ...")
    with concurrent.futures.ThreadPoolExecutor(8) as ex:
        fetched = list(ex.map(store.fetch, cat))
    cases = []
    for entry, got in zip(cat, fetched):
        case = {"name": entry["title"], "source": entry["source"], "downloads": entry.get("downloads", 0)}
        if "skip" in got:
            case["skip"] = got["skip"]
        else:
            jars, why = store.closure(got)
            why = NOT_PLUGINS.get(norm(got["meta"]["name"]), why)
            case.update(version=got["version"], plugin=got["meta"]["name"], tested=[got["meta"]["name"]])
            if why:
                case["skip"] = why
            else:
                case["jars"] = jars
        cases.append(case)
    combos = [] if args.no_combos else (args.combo or (DEFAULT_COMBOS if not args.only else []))
    for combo in combos:
        names = [n.strip() for n in combo.split(",") if n.strip()]
        jars, tested, missing, gots = [], [], [], []
        for n in names:
            got = store.by_name.get(norm(n))
            if got is None:
                entry = find_by_name(n)
                got = store.fetch(entry) if entry else {"skip": "not found"}
            gots.append((n, got))
        own = provided([got for _, got in gots if "jar" in got])
        for n, got in gots:
            if "jar" not in got:
                missing.append(n)
                continue
            more, why = store.closure(got, own)
            if why:
                missing.append(f"{n}: {why}")
                continue
            tested.append(got["meta"]["name"])
            jars += [j for j in more if j not in jars]
        case = {"name": "combo: " + " + ".join(names), "source": "combo", "tested": tested, "jars": jars}
        if missing:
            case["skip"] = "missing " + ", ".join(missing)
        elif double_provider(jars):
            case["skip"] = double_provider(jars)
        cases.append(case)

    args.tested_names = {c["name"]: {norm(t) for t in c.get("tested", [])} for c in cases}
    runnable = [c for c in cases if "jars" in c and "skip" not in c]
    log(f"running {len(runnable)} servers, {args.jobs} at a time ...")
    ports = list(range(args.port, args.port + args.jobs))
    port_lock = threading.Lock()

    def one(case):
        with port_lock:
            port = ports.pop()
        try:
            t0 = time.time()
            r = run_case(args, case["name"], case["jars"], port)
            if any("Address already in use" in e for e in r.get("errors", [])):
                # Another process holds the port: once more on a port after the range.
                r = run_case(args, case["name"], case["jars"], port + args.jobs + 50)
            r["seconds"] = round(time.time() - t0)
            case.update(r)
        except Exception as e:  # noqa: BLE001 - a broken run is reported, the others go on
            case["crash"] = True
            case["errors"] = [f"harness: {e}"]
        finally:
            with port_lock:
                ports.append(port)
        case["status"] = status(case, case["tested"])
        log(f"{case['status']:>10}  {case['name']}")

    with concurrent.futures.ThreadPoolExecutor(args.jobs) as ex:
        list(ex.map(one, runnable))
    for c in cases:
        c.setdefault("status", status(c, c.get("tested", [])))
    report(args, cases)


def report(args, cases):
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(cases, fh, indent=1)
    tested = [c for c in cases if c["status"] not in ("skip", "not-needed", "not-ready") and c["source"] != "combo"]
    not_ready = [c for c in cases if c["status"] == "not-ready"]
    passed = [c for c in tested if c["status"] == "pass"]
    enabled = [c for c in tested if c["status"] in ("pass", "errors", "no-join")]
    lines = ["# Plugin test", "",
             f"{len(tested)} plugins tested ({len(cases) - len(tested)} skipped, not needed or combinations): "
             f"{len(enabled)} enable ({pct(len(enabled), len(tested))}), "
             f"{len(passed)} pass without any error ({pct(len(passed), len(tested))}). "
             f"{len(not_ready)} not ready for {MINECRAFT} themselves (not counted).", "",
             "| # | Plugin | Version | Status | Not implemented / errors |", "|---:|---|---|---|---|"]
    for i, c in enumerate(cases, 1):
        detail = "; ".join(c.get("not_implemented", [])[:6])
        if not detail:
            detail = c.get("skip") or "; ".join((c.get("exceptions") or c.get("errors") or [])[:2])
        if c["status"] == "not-ready":
            detail = c["not_ready"]
        if not detail and c.get("notes"):
            detail = "note: " + c["notes"][0]
        detail = detail.replace("|", "\\|").replace("\n", " ")[:400]
        lines.append(f"| {i} | {c['name']} | {c.get('version', '')} | {c['status']} | {detail} |")
    hits = {}
    for c in cases:
        for m in c.get("not_implemented", []):
            hits.setdefault(m, set()).add(c["name"])
    if hits:
        lines += ["", "## Not implemented methods hit", "", "| Method | Plugins |", "|---|---|"]
        for m, ps in sorted(hits.items(), key=lambda kv: -len(kv[1])):
            lines.append(f"| {m} | {len(ps)}: {', '.join(sorted(ps))[:300]} |")
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    print("\n".join(lines[:3]))
    print(f"report: {os.path.join(args.out, 'report.md')}")


def pct(a, b):
    return f"{100.0 * a / b:.0f} %" if b else "-"


if __name__ == "__main__":
    main()
