# Open Bukkit Layer

**Run Bukkit, Spigot and Paper plugins in a Minecraft Java server that is not one of them.**

The layer implements the Bukkit, Spigot and Paper API. A server loads it as a library, and the layer runs
the plugin jars as they are. No second server runs next to it.

[Website](https://openbukkit.org) · [Get started](https://openbukkit.org/run-paper-plugins) · [Which plugins work](https://openbukkit.org/plugins) · [For servers](https://openbukkit.org/embedding) · [Releases](https://github.com/hthoene/open-bukkit-layer/releases)

> **Beta.** Not every plugin works yet. Back up your server and
> [report problems](https://github.com/hthoene/open-bukkit-layer/issues).

```mermaid
flowchart LR
  P["Plugin jars"] --> L["Open Bukkit Layer<br>(Java, inside the server process)"]
  L <-- "C interface" --> S["Your server"]
```

## Run plugins

You need a server that hosts the layer. [Soulshale](https://github.com/hthoene/soulshale) does, and it installs
the layer and Java by itself.

1. Put your plugin jars into the `plugins/` folder of the server. New versions can go into `plugins/update/`:
   the next start replaces the old jar of the same plugin with them.
2. Restart the server.

**It works when** the console says `Loaded … Bukkit plugin(s)` and `/plugins` lists your plugins.
Without plugin jars, no Java starts and nothing costs extra.

**Versions.** The layer is made for the newest Minecraft version. Soulshale picks the matching release of the
layer. Servers for older versions can run plugins that use only the API, see
[Minecraft versions](docs/hosting.md#minecraft-versions).

**Voice chat plugins** need their own open UDP port. Simple Voice Chat uses `24454`; in Docker, publish it with
`-p 24454:24454/udp`. Plasmo Voice uses the port number of the server.

### A plugin does not work?

- Look at the [list of tested plugins](https://openbukkit.org/plugins).
- **The server does not start and lists missing libraries:** the layer downloads the libraries it needs once,
  at the first start, and the server stops when that fails, as it would run without any plugin. Check the
  internet connection, or put the files at the paths the console names.
- Something the layer cannot do yet fails with a message that names the missing method.
- Report it [here](https://github.com/hthoene/open-bukkit-layer/issues), not to the author of the plugin. Some
  plugins run with an adapter of ours (`openbukkit-compat-<plugin>.jar`).

### Plugins that do not run

The layer does not load these plugins, in any version. The console says so in one line, the server and the other
plugins start as usual, and the plugin's files stay as they are.

| Plugin | Why |
|---|---|
| CraftEngine | It adds its own blocks to Minecraft's Java code. Soulshale is written in Rust and does not have that code. |

### Settings

The first start writes `plugins/openbukkit/config.toml`. Change what you need and restart the server. The most
common ones:

```toml
[jvm]
# Largest Java heap of the plugins in MiB; 0 (default): sized from the memory limit.
max-heap = 4096

[bukkit]
# Minecraft's internals for plugins that use them: "auto" (default), "on" or "off".
nms = "auto"
# Tell a plugin that refuses this Minecraft version an older one; "off" gives the real one.
pretend-versions = "MyPlugin=26.3, CoreProtect=off"
```

Every setting: [docs/configuration.md](docs/configuration.md).

## Connect your plugin with others

Your Paper plugin can call functions of other plugins on the server and offer its own, also to native and
WebAssembly plugins. The same jar runs on Paper.
[Functions and events between plugins](docs/plugin-apis.md)

## Build it into your server

The layer talks to the server only through a C interface, so a server in any language can host it.
[`embedding/`](embedding/) has the C header, and bindings with an example for C, Rust, Go, C#, Java, Python and
TypeScript.

| You want to | Read |
|---|---|
| Load the layer from your language | [Embedding in other languages](docs/embedding.md) |
| Know what your server must offer | [Host the layer](docs/hosting.md) |
| See which function serves which part of the API | [Capability matrix](docs/capabilities.md) |
| Read the interface itself | [`soulshale-abi`](https://github.com/hthoene/soulshale/tree/dev/crates/soulshale-abi) and its [host guide](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-host.md) |

A Rust server gets most of the work done by the crate
[`soulshale-plugin-host`](https://github.com/hthoene/soulshale/tree/dev/crates/soulshale-plugin-host).

**Stability:** the interface only changes in backward-compatible ways. Hosts and embedders built
against it keep working with newer layer versions: new versions only add (functions at the end
of a table, fields at the end of a record, new constants and event kinds); nothing is removed,
reordered or changes its signature, layout or value. The quick check compares the interface with
its released layout (`embedding/abi/`) and fails on any removal or change.

## Build from source

<details>
<summary>Commands for building and testing</summary>

Needs Rust (stable) and a JDK of the Java release `java` in `package/plugin.toml` names, or newer.

```sh
scripts/build.sh            # output in build/dist/plugins/
scripts/api-coverage.sh     # share of the Paper API implemented, per package (build/api-coverage/)
scripts/api-coverage.sh --audit   # every API method: implemented, partial, missing, and which tests
                            # reach it (docs/api-coverage.md and .tsv; with a behave run's covered.txt)
SOULSHALE_EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/behave-test.sh
                            # behaviour comparison with Paper: scenarios, API calls, seeded stories,
                            # save and restart (build/behave-test/report.md; scripts/behave-known.txt)
EULA=true SERVER_CMD=<host> LOADBOT_BIN=<loadbot> scripts/plugin-test.sh
                            # runs the most used plugins on a host (build/plugin-test/report.md)
scripts/internals-scan.sh   # Paper internals the ~500 most used plugins use that the layer misses
                            # (build/internals/report.md; --write renews scripts/internals-refs.txt;
                            # docs/plugin-index.md: the pinned plugin list and its weekly update)
EULA=true SOULSHALE_BIN=<soulshale> SOULSHALE_WASM=<soulshale-wasm> scripts/plugin-apis-test.sh
                            # Java, native and WebAssembly plugins call each other (plugin-apis/,
                            # docs/plugin-apis.md); without SOULSHALE_WASM only Java and native ones
EULA=true SOULSHALE_BIN=<soulshale> scripts/other-worlds-test.sh
                            # Java plugins find the worlds native plugins and the configuration create
EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/attributes-test.sh
                            # which attribute modifiers of a plugin entities keep, compared with Paper
scripts/capabilities.sh     # capability matrix (docs/capabilities.md)
scripts/embedding.sh        # bindings of other languages, runs each example host
python3 scripts/provenance.py headers   # no foreign licence headers or Minecraft files
python3 scripts/provenance.py clones    # clone detection against related projects (minutes at
                            # first, then seconds; with --changed only the changed files)
```

</details>

## License

The JVM host (`openbukkit-jvm/`), the library for plugin authors (`plugin-apis/`), the embedding kit
(`embedding/`) and `scripts/` are Apache-2.0. Everything else, including the implementation of the plugin API, is GPL-3.0. See
[LICENSE](LICENSE) and [NOTICE](NOTICE). No code is copied from other servers.

Not affiliated with Mojang, Microsoft or the Bukkit project. "Bukkit" only describes the plugin API that the
layer is compatible with.
