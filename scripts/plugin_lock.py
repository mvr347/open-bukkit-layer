# SPDX-License-Identifier: Apache-2.0
"""Pinned plugin jars of the scenario test's fixed set (scripts/plugins.lock.json).

Each entry is a plugin by the name its plugin.yml gives (or the scenario's name for it) with
its version, where it comes from and the SHA-256 of the download:
  {"source": "hangar:<slug>" | "modrinth:<project id>" | "url", "version", "url", "sha256"}
  {"source": "build", "version", "url": <source archive>, "sha256": <of the archive>,
   "command": <build command run in the unpacked source>, "artifact": <glob of the built jar>}
(a "build" artifact may also be a Soulshale plugin package, .soul: a scenario's "native" plugin)
Downloads are verified against "sha256" and kept in <cache>/pinned by their hash, so a run
downloads each jar once. A "build" entry is a plugin without a free binary (PlotSquared): its
source archive is verified, then built once with the runner's JDK (Gradle settings in
<cache>/gradle: bounded memory, the runner's JDK as toolchain); the built jar is cached by the
archive's hash.

scripts/scenario_test.py --pin renews the hangar and modrinth entries of the fixed set to their
newest 26.x version and fills in missing hashes; url and build entries stay as written.
"""

import glob
import hashlib
import json
import os
import shutil
import subprocess
import tarfile

import plugin_test as pt


def load(path):
    with open(path) as fh:
        return json.load(fh)


def save(path, lock):
    with open(path, "w") as fh:
        json.dump(dict(sorted(lock.items(), key=lambda kv: kv[0].lower())), fh, indent=2)
        fh.write("\n")


def entry_for(lock, name):
    """The lock entry of a plugin name (normalised as the plugin test does), or None."""
    want = pt.norm(name)
    return next((e for k, e in lock.items() if pt.norm(k) == want or want in map(pt.norm, e.get("names", []))), None)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch_verified(url, digest, path):
    """Downloads url to path unless it is there; fails when the SHA-256 is not digest."""
    if os.path.exists(path):
        return path
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = pt.http(url)
    got = hashlib.sha256(data).hexdigest()
    if got != digest:
        raise RuntimeError(f"{url}: SHA-256 {got}, the lock pins {digest}")
    with open(path + ".part", "wb") as fh:
        fh.write(data)
    os.replace(path + ".part", path)
    return path


# Gradle settings of every plugin build; they win over the plugin's own gradle.properties (which
# may ask for a 2 GiB daemon with parallel workers). One build JVM with a bounded heap and two
# workers keeps a build inside the memory budget of the test machines (about 1.5 GiB in all).
GRADLE_PROPERTIES = """org.gradle.daemon=false
org.gradle.parallel=false
org.gradle.workers.max=2
org.gradle.jvmargs=-Xmx1g -XX:MaxMetaspaceSize=512m -XX:+UseSerialGC -Dfile.encoding=UTF-8
"""

# Compiles with the runner's JDK instead of the toolchain version the plugin asks for (a machine
# need not have that JDK and Gradle downloads none); the plugin's javac --release keeps its
# bytecode level.
GRADLE_INIT = """allprojects {
    plugins.withId('java') {
        afterEvaluate {
            java.toolchain.languageVersion = JavaLanguageVersion.of(JavaVersion.current().majorVersion)
        }
    }
}
"""


def gradle_home(cache):
    """The Gradle user home of plugin builds in the cache, with GRADLE_PROPERTIES and GRADLE_INIT."""
    home = os.path.join(cache, "gradle")
    os.makedirs(os.path.join(home, "init.d"), exist_ok=True)
    for path, text in ((os.path.join(home, "gradle.properties"), GRADLE_PROPERTIES),
                       (os.path.join(home, "init.d", "runner-jdk.gradle"), GRADLE_INIT)):
        with open(path, "w") as fh:
            fh.write(text)
    return home


def jar(name, entry, cache, java_home):
    """The verified jar of a lock entry (downloaded or built once, then from the cache)."""
    if not entry.get("sha256"):
        raise RuntimeError(f"{name}: no sha256 in the lock (scripts/scenario_test.py --pin fills it in)")
    pinned = os.path.join(cache, "pinned")
    if entry["source"] != "build":
        safe = "".join(c if c.isalnum() or c in "._+-" else "_" for c in name)
        return fetch_verified(entry["url"], entry["sha256"], os.path.join(pinned, f"{entry['sha256'][:16]}-{safe}.jar"))
    ext = os.path.splitext(entry["artifact"])[1] or ".jar"
    built = os.path.join(pinned, f"{entry['sha256'][:16]}-{name}-built{ext}")
    if os.path.exists(built):
        return built
    archive = fetch_verified(entry["url"], entry["sha256"], os.path.join(pinned, f"{entry['sha256'][:16]}-{name}-src.tar.gz"))
    work = os.path.join(cache, "build", f"{name}-{entry['sha256'][:16]}")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    with tarfile.open(archive) as tar:
        tar.extractall(work, filter="data")
    (top,) = os.listdir(work)
    src = os.path.join(work, top)
    pt.log(f"building {name} {entry['version']} from source ...")
    env = dict(os.environ, JAVA_HOME=java_home, GRADLE_USER_HOME=gradle_home(cache))
    with open(os.path.join(work, "build.log"), "w") as logf:
        r = subprocess.run(entry["command"], shell=True, cwd=src, env=env, stdout=logf, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        raise RuntimeError(f"{name}: the build failed (exit {r.returncode}), see {work}/build.log")
    found = sorted(glob.glob(os.path.join(src, entry["artifact"])))
    if not found:
        raise RuntimeError(f"{name}: the build made no {entry['artifact']}")
    shutil.copy2(found[0], built + ".part")
    os.replace(built + ".part", built)
    shutil.rmtree(work, ignore_errors=True)
    return built


def pin(lock, names):
    """Renews the hangar/modrinth entries of names to their newest 26.x jar and hashes them;
    url and build entries get a missing hash. Names not in the lock are looked up by name."""
    for name in names:
        entry = entry_for(lock, name)
        if entry is None:
            found = pt.find_by_name(name)
            if found is None:
                pt.log(f"pin {name}: not found on Hangar or Modrinth, add it to the lock by hand")
                continue
            entry = lock[name] = {"source": "url" if found["source"] == "url" else f"{found['source']}:{found['id']}",
                                  "url": found["id"] if found["source"] == "url" else ""}
        source, _, ident = entry["source"].partition(":")
        if source in ("hangar", "modrinth"):
            r = pt.resolve({"source": source, "id": ident, "slug": ident, "title": name})
            if r is None or not r[0]:
                pt.log(f"pin {name}: no 26.x download on {source}")
                continue
            if r[0] != entry.get("url"):
                entry["url"], entry["version"], entry["sha256"] = r[0], r[2], ""
        if not entry.get("sha256"):
            entry["sha256"] = hashlib.sha256(pt.http(entry["url"])).hexdigest()
            pt.log(f"pinned {name} {entry.get('version', '')}: {entry['sha256']}")
    return lock


class LockedStore(pt.Store):
    """A plugin test store that takes every plugin, dependencies included, from the lock only."""

    def __init__(self, cache, lock, java_home):
        super().__init__(os.path.join(cache, "plugin-test"))
        self.root, self.pins, self.java_home = cache, lock, java_home

    def lookup(self, name):
        entry = entry_for(self.pins, name)
        if entry is None:
            return {"skip": "not in scripts/plugins.lock.json"}
        try:
            path = jar(name, entry, self.root, self.java_home)
        except Exception as e:  # noqa: BLE001 - a broken download or build skips the scenario with the reason
            return {"skip": str(e)}
        meta = pt.plugin_meta(path)
        if meta is None or not meta["name"]:
            return {"skip": "no plugin.yml (not a Bukkit/Paper plugin jar)"}
        got = {"jar": path, "version": entry.get("version", ""), "meta": meta, "deps": []}
        with self.lock:
            for n in [meta["name"], name] + meta["provides"]:
                self.by_name.setdefault(pt.norm(n), got)
        return got
