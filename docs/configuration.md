# Configuration

The layer's settings live in `plugins/openbukkit/config.toml`. On its first start the layer
writes this file with every key, its default and a short comment. Edit it with any text editor and
restart the server: the layer reads it once, when it starts.

- A key you delete takes its default again. A value of the wrong type (text where a number
  belongs) also takes the default.
- If the file is not valid TOML, the server log names the line and what is wrong. The layer then
  starts with all defaults and leaves the file as it is until you fix it.
- The file has two sections: `[jvm]` for the Java virtual machine that runs the plugins, and
  `[bukkit]` for how the layer treats the plugins.

```toml
# plugins/openbukkit/config.toml
[jvm]
java-home = ""
class-path = "openbukkit-jvm.jar"
gc = "auto"
compact-object-headers = true
max-heap = 0
heap-free = 40
idle-gc-delay = 60
class-cache = true
vector-api = "auto"
options = ""
main-jar = "openbukkit.jar"
main-class = "org.openbukkit.boot.Bootstrap"

[bukkit]
nms = "auto"
data-fixer-keep = 60
pretend-versions = ""
```

Most servers need none of these. The ones changed most often are
[`pretend-versions`](#pretend-versions) (a plugin refuses the Minecraft version),
[`max-heap`](#max-heap) (the plugins' memory) and [`nms`](#nms) (plugins that use Minecraft's
internals).

## `[jvm]`: the Java virtual machine

### java-home

The Java runtime the layer starts. It must be at least the Java release that `java` in
`plugins/openbukkit/plugin.toml` names (now 25).

- **Default:** `""`. The layer then looks, in this order, for a runtime in
  `plugins/openbukkit/runtime/` (directly or one folder below), for `JAVA_HOME`, and for `java` on
  the `PATH`. Soulshale's `plugins.openbukkit.auto-setup` (in `soulshale.toml`) downloads a
  runtime into `plugins/openbukkit/runtime/` when none is there.
- **When you need it:** to use one particular Java installation, for example on a machine with
  several.

```toml
[jvm]
java-home = "/usr/lib/jvm/temurin-25-jdk"
```

If no runtime is found, or the one found is too old, the layer does not start and the log says
why.

### class-path

The jars on the JVM's class path, relative to `plugins/openbukkit/`, separated by `:`. An entry
`dir/**` adds every jar below `dir`.

- **Default:** `"openbukkit-jvm.jar"`. The layer loads its other jars itself.
- **When you need it:** for an AOT cache (`-XX:AOTCache` in [`options`](#options)), which needs
  every jar on the class path. Class path options in `options` (`-cp`, `-classpath`,
  `--class-path`) are left out with a log line; put the jars here instead.

```toml
[jvm]
class-path = "openbukkit-jvm.jar:openbukkit.jar:libraries/**"
```

### gc

The garbage collector of the plugins' heap.

| Value | Use |
|---|---|
| `"auto"` | The default: `"g1"` or `"serial"`, see below. |
| `"serial"` | Least memory, for small servers. Each collection pauses the plugins, and with them the tick, for its whole length. |
| `"g1"` | Short pauses that stay short with a large heap: for busy servers. |
| `"parallel"` | The parallel collector. |
| `"z"` | Generational ZGC. Needs much more free heap. |

With `"auto"` the layer picks `"g1"` when one of these holds, else `"serial"`:

- the server has 3 or more CPU cores and 3 GiB or more of memory of its own (its memory limit,
  else the machine's memory);
- the server takes more than 50 players (`max-players`);
- a plugin is installed that keeps a large heap: one that taps the network (PacketEvents,
  ProtocolLib, GrimAC) or a world generator (Iris, Terra, TerraformGenerator).

A collector chosen in [`options`](#options) or [`OPENBUKKIT_JVM_OPTIONS`](#openbukkit_jvm_options)
(`-XX:+UseG1GC` and so on) wins over this key. An unknown value is logged and treated as
`"auto"`. The start log names the collector and the heap limit (`JVM memory: heap up to … MiB,
G1 collector`).

```toml
[jvm]
gc = "g1"
```

### compact-object-headers

Compact object headers: Java objects take less heap, at the same speed.

- **Default:** `true`.
- **When you need it:** set it to `false` only to compare, or if a Java runtime has trouble
  with it.

```toml
[jvm]
compact-object-headers = false
```

### max-heap

The largest Java heap in MiB. The heap starts small and grows only as far as the plugins need.

- **Default:** `0`, which means the layer sizes it:
  - with a memory limit (a cgroup `memory.max`, also one on a parent slice, as in Docker or
    systemd; a job object on Windows): half of the limit;
  - without a limit: half of the machine's memory, at most 8192 MiB (2048 MiB with the serial
    collector);
  - in both cases it always leaves at least 448 MiB of the memory to the server and the JVM's
    other memory, and it is at least 64 MiB.
- **When you need it:** when plugins run out of heap (`OutOfMemoryError: Java heap space` in the
  log), or to cap what the plugins may take. Values below 64 count as 64. On Soulshale,
  `/soulshale memory` shows how much of the heap is in use.

```toml
[jvm]
max-heap = 4096
```

An `-Xmx` (or `-XX:MaxHeapSize=`) in [`options`](#options) or
[`OPENBUKKIT_JVM_OPTIONS`](#openbukkit_jvm_options) wins over this key.

### heap-free

The free heap in percent kept after a full garbage collection (Java's `MaxHeapFreeRatio`; the heap
shrinks to that at once, and `MinHeapFreeRatio` is half of it). Values outside 10 to 100 are
moved into that range.

- **Default:** `40`. With the `g1` collector, up to 75 percent may stay free while players are
  online: the heap then does not shrink in the middle of the game, which makes the pauses fewer and
  shorter. Once the server has been empty for [`idle-gc-delay`](#idle-gc-delay) seconds, the
  heap shrinks to 25 percent free. `max-heap` stays the limit at all times.
- **A value of your own** counts always, also with players online. To keep 40 percent all the time,
  put `-XX:MaxHeapFreeRatio=40` into [`options`](#options).
- **When you need it:** lower it to give memory back to the system sooner; raise it if the heap
  grows and shrinks again and again under load.

```toml
[jvm]
heap-free = 20
```

### idle-gc-delay

Seconds after the start, and after the last player left, until a full garbage collection hands
the heap the plugins no longer use back to the system. It runs only while nobody is online.

- **Default:** `60`. `0` turns it off.
- **When you need it:** set `0` if you never want a collection while the server is empty.

```toml
[jvm]
idle-gc-delay = 300
```

### class-cache

The class cache makes later starts seconds faster. On the first start the layer records the Java
classes it loads; once nobody is online, a separate Java process writes them into
`plugins/openbukkit/cache/` (a few seconds). Later starts map them instead of loading them
again.

- **Default:** `true`.
- The cache is written again when the Java runtime, the JVM options or a jar change.
- Writing takes about 100 MiB plus 44 KiB per class for a while (900 MiB for 20,000 classes).
  When the memory limit leaves less free, it writes the classes loaded first, as many as fit.
- After a failed write it is tried again only when something changes, or after 7 days.
- **When you need it:** set `false` if the server must never start the extra process, for example
  with a very tight memory limit.

```toml
[jvm]
class-cache = false
```

### vector-api

Java's Vector API (the `jdk.incubator.vector` module) for plugins with vectorized code: Iris
generates terrain with SIMD kernels when it is there.

| Value | Effect |
|---|---|
| `"auto"` | The default: on when such a plugin (Iris) is installed and the CPU has 256-bit SIMD (AVX2, or SVE of 256 bits). With narrower vectors (SSE, NEON) those kernels run slower than without, so it stays off and the log says so. |
| `"on"` | Always on. |
| `"off"` | Always off. |

Options in [`options`](#options) or [`OPENBUKKIT_JVM_OPTIONS`](#openbukkit_jvm_options) that name
the module decide instead.

```toml
[jvm]
vector-api = "on"
```

### options

More options for the JVM, written as on a `java` command line: separated by spaces, with
`"quotes"` around a value that contains spaces. An option that takes its value as the next word
works too (`--add-modules jdk.incubator.vector`).

- **Default:** `""`.
- They come after the options the layer sets, so they win over the keys above. A collector here
  replaces [`gc`](#gc), and `-Xmx` replaces [`max-heap`](#max-heap).
- The layer always adds `-Xrs` (signals stay with the server). Unless you set them here, it also
  adds `-Xss4m` (stack of the Java threads) and `-XX:ErrorFile=logs/hs_err_pid%p.log` (JVM crash
  reports).
- Class path options are left out with a log line; use [`class-path`](#class-path).
- If the JVM does not start with them, the log names the option and shows all options.
- **When you need it:** for JVM flags the keys above do not cover, a fixed heap limit, or the
  layer's own switches below.

```toml
[jvm]
options = "-Xmx6g -XX:+UseZGC -Dopenbukkit.client-views=packets"
```

The layer reads these Java system properties when set here:

| Option | Effect |
|---|---|
| `-Dopenbukkit.client-views=packets` | Boss bars, plugin scoreboards, per-player borders and the other per-player views use the layer's own packets even when the server offers `soulshale.client` (to compare both, or to work around a host). |
| `-Dopenbukkit.structures=blocks` | Structure templates are placed and captured block by block even when the server offers `soulshale.structures` (to compare both). |
| `-Dopenbukkit.server-events=layer` | Ping, tick and cookie events come from the layer's own paths even when the server fires them itself (to compare both). |

### OPENBUKKIT_JVM_OPTIONS

An environment variable with more JVM options, in the same form as [`options`](#options). The
layer adds them after `options`, so they win over it. It is handy in Docker or a service unit,
where editing a file is harder than setting a variable.

```sh
export OPENBUKKIT_JVM_OPTIONS="-Xmx4g"
```

### main-jar and main-class

The jar (relative to `plugins/openbukkit/`) and the class the JVM starts.

- **Defaults:** `main-jar = "openbukkit.jar"`, `main-class = "org.openbukkit.boot.Bootstrap"`.
- **When you need it:** never on a normal server. Leave them as they are.

## `[bukkit]`: the plugins

### nms

NMS mode: Minecraft's internals for plugins that use them (holograms, NPCs, tab lists: classes of
`net.minecraft` and CraftBukkit). The layer loads Mojang's classes from the server jar that
Soulshale downloaded, on top of Soulshale.

| Value | Effect |
|---|---|
| `"auto"` | The default: on only when an installed plugin refers to these classes. The log names the plugins that need it. |
| `"on"` | Always on. |
| `"off"` | Always off. Plugins that use Minecraft's internals then fail where they reach them. |

- NMS mode is made for one Minecraft version (`nms/minecraft.txt`, now 26.4.1). On a server of
  another version it stays off, and the log names the plugins that wanted it; plugins that use
  only the Bukkit, Spigot and Paper API are not affected. See
  [Minecraft versions](hosting.md#minecraft-versions).
- Plugins the layer ships its own implementation for (such as ProtocolLib) run themselves when
  their build is made for this Minecraft release and NMS mode may start. With `"off"` the layer's
  implementation always takes their place.
- **When you need it:** `"off"` saves the memory and start time of Mojang's classes when the plugin
  that wants them is not important to you. `"on"` helps a plugin that reaches the internals in a
  way the automatic check misses.

```toml
[bukkit]
nms = "off"
```

### data-fixer-keep

Seconds that Mojang's data fixer stays loaded in NMS mode after a plugin last used it to upgrade
old data (NBT-API's self-test does so at start). It takes about 250 MiB of heap and a few seconds
to build again.

- **Default:** `60`. `0` keeps it for good.
- **When you need it:** set `0` if a plugin upgrades data again and again and each build stalls
  it; lower it to free the memory sooner.

```toml
[bukkit]
data-fixer-keep = 0
```

### pretend-versions

Unofficial compatibility for plugins that refuse a Minecraft version newer than the ones they
know. Such a plugin is told an older version by `Server.getVersion()`, `getBukkitVersion()` and
`getMinecraftVersion()` (and the same calls on `Bukkit`). Every other plugin, and the layer itself,
gets the real version.

- **Format:** `"Name=Version, Name=Version"`. `Name` is the plugin's name from its `plugin.yml`
  (as `/plugins` shows it, case matters). `Version` is the Minecraft version the plugin is told.
  `off` tells the plugin the real version.
- **Default:** `""`: only the known plugins below get an older version.
- The server log names every plugin that is told another version: `… does not support Minecraft
  26.4.1 yet: the layer tells it Minecraft 26.3 …`.
- **Limits:** it helps only plugins that refuse a newer version although what they use still
  works on it. A plugin whose own internal code is made per Minecraft version (an adapter for each
  release) is not fixed by it: it then runs its code for the older version, which may fail.
  Do not use it for a plugin with PacketEvents inside (AntiPopup, for example): the plugin starts,
  but reads the network's packets wrongly, and players cannot join.
- An entry you set applies on every server version. A known entry applies only on a server newer
  than the version it tells.

The layer handles these plugins without any setting:

| Plugin | Its versions | Told |
|---|---|---|
| CoreProtect | 24.x | 26.2 |
| CoreProtect | 25.x | 26.3 |
| BetterHud | 2.0.x | 26.1.2 |
| FancyHolograms | 2.10.x | 26.2 Pre-Release 4 |
| Essentials | 2.22.x | 26.1.2 |
| Citizens | 2.0.x | 26.3 |
| eco | 2026.x | 26.3 |
| MythicMobs | 5.14.0 builds | 26.3 |
| DecentHolograms | 2.10.x | 26.3 |
| InteractiveChat | 2026.1.x | 26.3 |

A later release of these plugins with another version number gets the real version again.

```toml
[bukkit]
# Tell MyPlugin 26.3; give CoreProtect the real version.
pretend-versions = "MyPlugin=26.3, CoreProtect=off"
```

## `[safety]`: broken plugins and config updates

The layer keeps the jar an update from the update folder replaced, and notes which plugin a hang
was in (`plugins/openbukkit/health.properties`).

| Key | Default | Effect |
|---|---|---|
| `quarantine-after` | `3` | A plugin the server hung in at this many runs in a row is left out of one start. `0`: never. |
| `never-quarantine` | `"LoveAuth,AuthMe,nLogin"` | Plugins that always load, such as login plugins. |
| `update-configs` | `true` | After a plugin update its YAML files get the new settings (below). |
| `keep-configs` | `""` | Plugins whose files the layer never touches. |

An updated plugin that does not enable, or that the server hangs in before its next clean stop,
goes back to the previous jar at the next start; the new one is kept in
`plugins/openbukkit/failed/`. Crashes that name no plugin (out of memory, a fault of the Java
virtual machine) change nothing.

With `update-configs` the layer keeps the YAML files each jar brought in
`plugins/openbukkit/shipped/`. When a new jar brings different ones, the owner's files get the
new keys (with their comments) and the new defaults of values the owner had not changed. Changed
values stay, removed keys stay removed, and keys naming a version are left to the plugin. The
file as it was is in `plugins/openbukkit/shipped/<plugin>/before/`. The first start only records
what the jars bring, so changes start with the next update.

## Related settings of Soulshale

These are in Soulshale's `soulshale.toml`, not in the layer's file (see Soulshale's
configuration reference):

- `plugins.openbukkit.auto-setup`: installs the layer and a Java runtime when `plugins/` holds
  Paper or Spigot plugins.
- `plugins.openbukkit.auto-update`: replaces an older installed layer at start. `config.toml`
  and the Java runtime stay.
- `proxy.bungeecord`, `proxy.velocity-secret`, `proxy.online-mode`: plugins see them through
  `Server.getServerConfig()`, and `proxy.bungeecord` also as `settings.bungeecord` of
  `SpigotConfig`. The secret is not shown to them there, and nothing is written into `spigot.yml` or
  `config/paper-global.yml`: for a plugin that reads such a file itself, set the value there too.

## spark's API

As on Paper, which bundles spark, plugins find spark's API (`me.lucko.spark.api`) without the
spark plugin: `SparkProvider.get()` answers once the plugins are enabled (before they load with
`spark.enable-immediately: true` in `config/paper-global.yml`; none with `spark.enabled: false`).
Its figures are the server's own: ticks per second and milliseconds per tick as `/tps` and `/mspt`
show them (5 minutes at most), CPU use and the garbage collectors. The layer has no profiler and
no `/spark` command: install the spark plugin for them. It then provides the API itself.
