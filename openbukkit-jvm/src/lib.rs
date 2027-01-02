//! `openbukkit-jvm`: the JVM host of the Open Bukkit Layer, a native plugin that hosts a Java
//! virtual machine inside the server.
//!
//! The library talks to the server only through the public plugin ABI (`soulshale-abi`). On
//! `load` it opens `libjvm` of a Java runtime, starts a JVM in the server process and hands the
//! host's root table to `org.openbukkit.jvm.Boot`, which fetches the interface tables from it. From there on Java calls the host
//! directly through the Foreign Function & Memory API with bindings generated from the ABI's
//! layout data (`openbukkit-jvm-bindgen`), and the host calls Java through upcall stubs. Nothing
//! of this library knows Bukkit: which Java code runs is configured in `config.toml`.
//!
//! Without this plugin installed no Java code, no JVM and no Java library is part of the
//! server process.

mod attach;
mod class_cache;
mod hardware;
mod older_host;
mod resident;
#[cfg(unix)]
mod signals;
mod thread_exit;

use std::ffi::{CString, c_void};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicPtr, AtomicU32, AtomicUsize, Ordering};

use jni_sys::{JNI_OK, JavaVM, JavaVMInitArgs, JavaVMOption, jint, jvalue};
use soulshale_abi::{self as abi, Status, data, lifecycle, server, status};

/// The ABI version and target this library was built for.
struct Info(abi::PluginInfo);

// SAFETY: the record only holds pointers to static strings and functions.
unsafe impl Sync for Info {}

/// The oldest root table minor version this library runs on. Java checks each interface
/// table's size before it links a function, so newer functions fail only when they are called.
const MIN_ABI_MINOR: u16 = 0;

const TARGET: &str = env!("OPENBUKKIT_TARGET");
const VERSION: &str = env!("CARGO_PKG_VERSION");

#[allow(
    clippy::cast_possible_truncation,
    reason = "the ABI structs are a few hundred bytes; `try_from` is not const"
)]
static INFO: Info = Info(abi::PluginInfo {
    size: size_of::<abi::PluginInfo>() as u32,
    abi_major: abi::ABI_MAJOR,
    abi_minor: MIN_ABI_MINOR,
    panic_strategy: abi::panic_strategy::UNWIND,
    data_version: 0,
    sdk_version: abi::Str {
        ptr: VERSION.as_ptr(),
        len: VERSION.len(),
    },
    target: abi::Str {
        ptr: TARGET.as_ptr(),
        len: TARGET.len(),
    },
    // The Bukkit main thread may touch every world: `enable`, `disable` and the layer's main
    // thread tasks run on the exclusive owner.
    flags: abi::plugin_flag::EXCLUSIVE_LIFECYCLE | NAMED_LOG,
    load,
    enable,
    disable,
    save_state: None,
    restore_state: None,
});

/// The plugin's entry point.
#[unsafe(no_mangle)]
pub extern "C" fn soulshale_plugin_abi() -> *const abi::PluginInfo {
    &raw const INFO.0
}

/// Calls shared with Java: `enable` and `disable` of the Java side (upcall stubs Java writes
/// in `Boot.load`), then [`noop`] and [`upcall_loop`] for measurements, then
/// [`thread_exit::mark_native_thread`], then [`resident::resident`].
static CALLS: [AtomicUsize; 6] = [
    AtomicUsize::new(0),
    AtomicUsize::new(0),
    AtomicUsize::new(0),
    AtomicUsize::new(0),
    AtomicUsize::new(0),
    AtomicUsize::new(0),
];

/// A native function that does nothing, to measure the cost of a Java→native call.
extern "C" fn noop(x: i32) -> i32 {
    x
}

/// Calls `f` `n` times and returns the elapsed nanoseconds, to measure native→Java calls.
extern "C" fn upcall_loop(f: extern "C" fn(i32) -> i32, n: u64) -> u64 {
    let start = std::time::Instant::now();
    let mut x = 0;
    for _ in 0..n {
        x = f(x);
    }
    std::hint::black_box(x);
    u64::try_from(start.elapsed().as_nanos()).unwrap_or(u64::MAX)
}

/// Defaults of `plugins/<id>/config.toml`.
const DEFAULT_CONFIG: &str = r#"# Open Bukkit Layer: the Java virtual machine inside the server.
# Every setting, with examples: https://github.com/hthoene/open-bukkit-layer/blob/main/docs/configuration.md
[jvm]
# Java home of a runtime of the Java release `java` in plugin.toml names, or newer; empty: the
# runtime in runtime/ (Soulshale's plugins.openbukkit.auto-setup unpacks one there), then
# $JAVA_HOME, then `java` on the PATH.
java-home = ""
# Jars on the JVM's class path, relative to this directory (separated by ':'; `dir/**` adds
# every jar below `dir`). For an AOT cache (-XX:AOTCache) put everything here, e.g.
# "openbukkit-jvm.jar:openbukkit.jar:libraries/**".
class-path = "openbukkit-jvm.jar"
# Memory (#331, #465). The JVM starts with a small heap that grows only as far as the plugins
# need.
# Garbage collector: "serial" (least memory, for small servers; each collection stops the
# plugins, and with them the tick, for its whole length), "g1" (short pauses that stay short
# with a large heap: for busy servers), "parallel", "z" (generational ZGC: needs much more
# free heap), or "auto": g1 when the server has 3 or more CPU cores and 3 GiB or more of memory
# of its own (its limit: cgroup, job object; else the machine's), when it takes more than 50
# players, or when a plugin that taps the network (PacketEvents, ProtocolLib, GrimAC: anti cheats
# keep copies of every player's world in the heap) or a world generator plugin (Iris, Terra,
# TerraformGenerator) is installed; else serial. A collector chosen in `options` wins.
gc = "auto"
# Compact object headers (Java 25): objects take less heap, at the same speed.
compact-object-headers = true
# Largest Java heap in MiB (at least 64); 0: half of the memory limit (cgroup, also of a parent
# slice, or job object) and, without one, half of the machine's memory, at most 8192 (2048 with
# the serial collector); always leaving at least 448 MiB of the limit to the server and the JVM's
# other memory. The heap grows only as far as the plugins need.
max-heap = 0
# Free heap in percent kept after a full garbage collection (MaxHeapFreeRatio; the heap
# shrinks to that at once, MinHeapFreeRatio is half of it), 10..100. At the default the g1
# collector keeps up to 75 while players are online (fewer and shorter pauses); any other value
# counts always.
heap-free = 40
# Seconds after the start and after the last player left until a full garbage collection
# hands the heap that the plugins no longer use back to the system (only while nobody is
# online); 0: never.
idle-gc-delay = 60
# Class cache (#580): the first start records the Java classes it loads; once nobody is online
# a separate Java process writes them into cache/ (a few seconds); later starts map them
# instead of loading them again, which makes them seconds faster. Rewritten when the runtime, the options or a jar
# change. Writing takes about 100 MiB plus 44 KiB per class for a while (900 MiB for 20,000
# classes); when the memory limit leaves less free, it writes the classes loaded first, as
# many as fit. After a failed write it is tried again only when something changes or after 7 days.
class-cache = true
# Java's Vector API (the jdk.incubator.vector module) for plugins with vectorized code: Iris
# generates terrain with SIMD kernels when it is there. "auto": on when such a plugin is
# installed (Iris) and the CPU has 256-bit SIMD (AVX2, or SVE of 256 bits): with narrower
# vectors (SSE, NEON) those kernels are slower than without; "on"; "off". `options` (or
# OPENBUKKIT_JVM_OPTIONS) that name the module decide instead.
vector-api = "auto"
# Further options of the JVM, written as on a java command line (separated by spaces,
# "--add-modules jdk.incubator.vector" works; jars go into class-path); they win over the ones
# above. -Xrs is always added: signals stay with the server.
options = ""
# Jar and class of the Java plugin Boot starts (implements org.openbukkit.jvm.JvmPlugin).
main-jar = "openbukkit.jar"
main-class = "org.openbukkit.boot.Bootstrap"

[bukkit]
# Minecraft's internals for plugins that use them (holograms, NPCs, tab lists: net.minecraft and
# CraftBukkit classes): Mojang's classes from the server jar Soulshale downloaded, on top of
# Soulshale. "auto": only when an installed plugin refers to them; "on"; "off".
nms = "auto"
# Seconds Mojang's data fixer stays in NMS mode after a plugin last upgraded old data with it
# (NBT-API's self-test does at start); it takes about 250 MiB of heap and a few seconds to build
# again. 0: it stays for good.
data-fixer-keep = 60
# Unofficial compatibility for plugins that refuse Minecraft versions newer than the ones they
# know: the Minecraft version such a plugin is told ("Name=26.2, Other=off"). Some known plugins
# get one by default (the server log names them); "off" tells a plugin the real version.
pretend-versions = ""
"#;

/// The default of `[jvm]` key `jvm.<name>` from [`DEFAULT_CONFIG`].
fn default_config(key: &str) -> &'static str {
    let Some(name) = key.strip_prefix("jvm.") else {
        return "";
    };
    DEFAULT_CONFIG
        .lines()
        .find_map(|line| {
            let (k, v) = line.split_once(" = ")?;
            (k == name).then(|| v.trim_matches('"'))
        })
        .unwrap_or("")
}

/// The host's root table, kept for logging.
static HOST: AtomicUsize = AtomicUsize::new(0);

/// `plugin_flag::NAMED_LOG` (ABI 1.3): the host logs the layer's messages as they are, so the
/// layer names their source itself (`[openbukkit] …` for its own lines, `[Plugin] …` for its
/// plugins'). Hosts before ABI 1.3 ignore it and put `[openbukkit] ` in front of every message.
const NAMED_LOG: u32 = 8;

/// Logs one of the layer's own lines: `[openbukkit] …` on every host.
fn log(plugin: abi::PluginId, level: u32, message: &str) {
    let host = HOST.load(Ordering::Relaxed) as *const abi::HostRoot;
    // SAFETY: the root table outlives the plugin.
    if let Some(host) = unsafe { host.as_ref() } {
        let named;
        let text = if host.abi_minor >= 3 {
            named = format!("[openbukkit] {message}");
            &named
        } else {
            message
        };
        // SAFETY: the string is valid for the call.
        unsafe { (host.log)(plugin, level, str(text)) };
    }
}

/// The plugin's id, for the JVM's `abort` and `exit` hooks (they get nothing to name it by).
static PLUGIN: AtomicU32 = AtomicU32::new(0);

/// The JVM's crash report, in the server's logs folder next to `latest.log`.
const ERROR_FILE: &str = "logs/hs_err_pid%p.log";

/// Logs why the JVM is about to end the process, and gives the log's writer thread the time
/// to write the line before it ends: a crash never ends without a line in the log.
fn log_last(message: &str) {
    log(
        PLUGIN.load(Ordering::Relaxed),
        abi::log_level::ERROR,
        message,
    );
    std::thread::sleep(std::time::Duration::from_millis(300));
}

/// `HotSpot`'s `abort` hook: the JVM crashed (its report is written) and ends the process.
extern "C" fn jvm_abort() {
    log_last(&format!(
        "The JVM of the Open Bukkit Layer crashed and ends the server; its crash report is {} \
         (process {})",
        ERROR_FILE.replace("%p", &std::process::id().to_string()),
        std::process::id()
    ));
}

/// The JVM's `exit` hook: Java code ended the process (`System.exit`, `Runtime.halt`).
extern "C" fn jvm_exit(code: jint) {
    log_last(&format!(
        "Java code (a plugin) ended the server process with exit code {code} \
         (System.exit or Runtime.halt)"
    ));
}

fn str(s: &str) -> abi::Str {
    abi::Str {
        ptr: s.as_ptr(),
        len: s.len(),
    }
}

/// Reads a string through a `StrBuf` call, growing the buffer when it was too small
/// (`BUFFER_TOO_SMALL` with the needed length).
fn read_string(call: impl Fn(*mut abi::StrBuf) -> Status) -> Option<String> {
    let mut buf = vec![0u8; 256];
    loop {
        let mut out = abi::StrBuf {
            ptr: buf.as_mut_ptr(),
            cap: buf.len(),
            len: 0,
        };
        match call(&raw mut out) {
            status::OK => {}
            status::BUFFER_TOO_SMALL if out.len > buf.len() => {
                buf.resize(out.len, 0);
                continue;
            }
            _ => return None,
        }
        if out.len <= buf.len() {
            buf.truncate(out.len);
            return String::from_utf8(buf).ok();
        }
        buf.resize(out.len, 0);
    }
}

/// Finds the Java home: the configured one, the runtime unpacked in `<dir>/runtime/` (itself
/// or one directory below), `$JAVA_HOME`, or the one of `java` on the `PATH`.
fn java_home(configured: &str, dir: &Path) -> Option<PathBuf> {
    if !configured.is_empty() {
        return Some(PathBuf::from(configured));
    }
    let runtime = dir.join("runtime");
    let has_jvm = |home: &Path| libjvm(home).is_file();
    if has_jvm(&runtime) {
        return Some(runtime);
    }
    if let Some(home) = std::fs::read_dir(&runtime).ok().and_then(|entries| {
        let mut homes: Vec<PathBuf> = entries.flatten().map(|e| e.path()).collect();
        homes.sort();
        // macOS runtimes unpack as <name>/Contents/Home.
        homes
            .into_iter()
            .flat_map(|home| [home.join("Contents/Home"), home])
            .find(|home| has_jvm(home))
    }) {
        return Some(home);
    }
    if let Some(home) = std::env::var_os("JAVA_HOME").filter(|h| !h.is_empty()) {
        return Some(PathBuf::from(home));
    }
    let path = std::env::var_os("PATH")?;
    std::env::split_paths(&path)
        .map(|dir| dir.join(format!("java{}", std::env::consts::EXE_SUFFIX)))
        .find(|java| java.is_file())
        .and_then(|java| std::fs::canonicalize(java).ok())
        .and_then(|java| java.parent()?.parent().map(Path::to_path_buf))
}

/// The layer's Java release: `java` of its plugin.toml, the one place that names it.
fn java_release() -> u32 {
    include_str!("../../package/plugin.toml")
        .lines()
        .find_map(|line| line.strip_prefix("java = ")?.trim().parse().ok())
        .unwrap_or(0)
}

/// The Java feature release of a Java home (25, 27, ...) by its `release` file.
fn java_feature(home: &Path) -> Option<u32> {
    let release = std::fs::read_to_string(home.join("release")).ok()?;
    let version = release
        .lines()
        .find_map(|line| line.strip_prefix("JAVA_VERSION="))?
        .trim_matches('"');
    version.split(['.', '_', '-', '+']).next()?.parse().ok()
}

/// A JVM option as an error may show it, without its value, which can be a password.
fn name(option: &str) -> &str {
    option.split_once('=').map_or(option, |(name, _)| name)
}

/// Options for what newer Java releases warn about or refuse, for the runtime's feature release
/// (`None`: unknown, only options every supported release takes). Plugins and their libraries
/// still use `sun.misc.Unsafe` memory access and mutate final fields by reflection (Java 26+
/// warns), as on Paper. Libraries that load a Java agent into the running JVM (Byte Buddy's
/// agent, libby and slimjar class path injection, profilers) attach to it: the attach listener
/// starts with the JVM, since `-Xrs` leaves the signal that starts it on demand to the server.
fn runtime_options(feature: Option<u32>) -> Vec<String> {
    let mut options = vec![
        "--sun-misc-unsafe-memory-access=allow".to_owned(),
        "-XX:+StartAttachListener".to_owned(),
        "-XX:+EnableDynamicAgentLoading".to_owned(),
        "-Djdk.attach.allowAttachSelf=true".to_owned(),
    ];
    if feature.is_some_and(|f| f >= 26) {
        options.push("--enable-final-field-mutation=ALL-UNNAMED".to_owned());
    }
    options.extend(gc_thread_options(cfg!(windows)));
    options
}

/// Windows: the collector starts all its threads with the JVM instead of during a collection.
/// A server thread that called into Java detaches from the JVM when it ends, in a thread-local
/// destructor that Windows runs under its loader lock, and the detach waits until a running
/// collection is over. A collection that starts a thread waits for it, but no thread starts
/// while the loader lock is held: the JVM, and with it the server, would stop for good.
fn gc_thread_options(windows: bool) -> Vec<String> {
    if windows {
        vec!["-XX:-UseDynamicNumberOfGCThreads".to_owned()]
    } else {
        Vec::new()
    }
}

/// The `libjvm` of a Java home (`bin/server/jvm.dll` on Windows).
fn libjvm(home: &Path) -> PathBuf {
    let dir = if cfg!(windows) { "bin" } else { "lib" };
    home.join(dir)
        .join("server")
        .join(libloading::library_filename("jvm"))
}

/// Opens `libjvm`. On Windows its own directory is searched for the libraries it needs (the
/// Visual C++ runtime the Java runtime ships in `bin/`).
unsafe fn open_libjvm(path: &Path) -> Result<libloading::Library, libloading::Error> {
    #[cfg(windows)]
    {
        use libloading::os::windows::{LOAD_WITH_ALTERED_SEARCH_PATH, Library};
        // SAFETY: as for the caller.
        unsafe { Library::load_with_flags(path, LOAD_WITH_ALTERED_SEARCH_PATH) }.map(Into::into)
    }
    #[cfg(not(windows))]
    // SAFETY: as for the caller.
    unsafe {
        libloading::Library::new(path)
    }
}

/// Whether a JVM library is already loaded in this process (before this library loads its
/// own): another plugin started one, and a second JVM in the process binds its libraries to the
/// first one's (Windows: the same `jvm.dll`/`java.dll` names) and crashes.
fn foreign_jvm_loaded() -> bool {
    #[cfg(windows)]
    {
        ["jvm.dll", "java.dll"]
            .iter()
            .any(|name| libloading::os::windows::Library::open_already_loaded(name).is_ok())
    }
    #[cfg(not(windows))]
    {
        let name = libloading::library_filename("jvm");
        // SAFETY: RTLD_NOLOAD only looks up a library that is already loaded and runs no
        // initialisers.
        unsafe {
            libloading::os::unix::Library::open(Some(&name), libc::RTLD_NOLOAD | libc::RTLD_LAZY)
        }
        .is_ok()
    }
}

/// `libjvm`, loaded once and never unloaded (a JVM cannot be started twice in one process).
static LIBJVM: std::sync::OnceLock<libloading::Library> = std::sync::OnceLock::new();

/// The running JVM: a later `load` (the server loads the plugins anew) reuses it.
static VM: AtomicPtr<JavaVM> = AtomicPtr::new(std::ptr::null_mut());

/// The system id of the thread that created the JVM (Windows; see [`thread_exit`]).
#[cfg(windows)]
static JVM_CREATOR: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

type CreateJavaVm =
    unsafe extern "system" fn(*mut *mut JavaVM, *mut *mut c_void, *mut c_void) -> jint;

unsafe extern "C" fn load(host: *const abi::HostRoot, plugin: abi::PluginId) -> Status {
    match std::panic::catch_unwind(|| start(host, plugin)) {
        Ok(Ok(())) => status::OK,
        Ok(Err(message)) => {
            log(plugin, abi::log_level::ERROR, &message);
            status::ERROR
        }
        Err(_) => status::PANICKED,
    }
}

/// The table of interface `T` from the root table, or an error naming it.
///
/// # Safety
/// `root` must be the host's root table and `T` the table type of `name`.
unsafe fn table<T>(
    root: &abi::HostRoot,
    plugin: abi::PluginId,
    name: &str,
    major: u16,
    minor: u16,
) -> Result<&'static T, String> {
    let mut found = 0u16;
    // SAFETY: a valid string and out pointer for the call; tables are static in the host.
    let table = unsafe { (root.interface)(plugin, str(name), major, minor, &raw mut found) };
    // SAFETY: the host hands out a table of this interface or null.
    unsafe { table.cast::<T>().as_ref() }
        .ok_or_else(|| format!("the server has no plugin interface {name} {major}.{minor}"))
}

fn start(host: *const abi::HostRoot, plugin: abi::PluginId) -> Result<(), String> {
    if host.is_null() {
        return Err("no host table".to_owned());
    }
    HOST.store(host as usize, Ordering::Relaxed);
    PLUGIN.store(plugin, Ordering::Relaxed);
    // A simulated older host for tests (`OPENBUKKIT_OLDER_HOST`), otherwise the host's own table.
    let host = older_host::wrap(host, plugin)?;
    // SAFETY: the host passes a valid root table that outlives the plugin (or the filter's).
    let root = unsafe { host.as_ref() }.ok_or("no host table")?;
    let vm = VM.load(Ordering::Acquire);
    if !vm.is_null() {
        // SAFETY: the JVM started by this library keeps running.
        return unsafe { load_again(vm, host, plugin) };
    }
    // SAFETY: the names and types of the interfaces match.
    let (api, life, srv) = unsafe {
        (
            table::<data::Data>(root, plugin, data::Data::NAME, data::Data::MAJOR, 0)?,
            table::<lifecycle::Lifecycle>(
                root,
                plugin,
                lifecycle::Lifecycle::NAME,
                lifecycle::Lifecycle::MAJOR,
                0,
            )?,
            // Optional: only the size of the heap looks at the server's player slots.
            table::<server::Server>(root, plugin, server::Server::NAME, server::Server::MAJOR, 0)
                .ok(),
        )
    };
    // SAFETY: valid strings for the calls.
    if unsafe { (api.config_load)(plugin, str(DEFAULT_CONFIG)) } != status::OK {
        // The host has logged the file's error (line and what is wrong); it is never written over.
        log(
            plugin,
            abi::log_level::ERROR,
            "plugins/openbukkit/config.toml could not be loaded (see the error above): the layer uses \
             its defaults until it is fixed. The file is left as it is.",
        );
    }
    // A key missing from an existing config.toml takes its default.
    let config = |key: &str| {
        // SAFETY: a valid string and out pointer for the call.
        read_string(|out| unsafe { (api.config_string)(plugin, str(key), out) })
            .unwrap_or_else(|| default_config(key).to_owned())
    };
    let config_int = |key: &str| {
        let mut value = 0i64;
        // SAFETY: a valid string and out pointer for the call.
        match unsafe { (api.config_int)(plugin, str(key), &raw mut value) } {
            status::OK => value,
            _ => default_config(key).parse().unwrap_or(0),
        }
    };
    let config_bool = |key: &str| {
        let mut value = 0u32;
        // SAFETY: a valid string and out pointer for the call.
        match unsafe { (api.config_bool)(plugin, str(key), &raw mut value) } {
            status::OK => value != 0,
            _ => default_config(key) == "true",
        }
    };
    let dir = PathBuf::from(
        // SAFETY: a valid out pointer for the call.
        read_string(|out| unsafe { (life.data_dir)(plugin, out) }).ok_or("no data directory")?,
    );
    let java = java_release();
    let home = java_home(&config("jvm.java-home"), &dir).ok_or_else(|| {
        format!(
            "no Java runtime found: set jvm.java-home in config.toml or JAVA_HOME, or unpack a \
             Java {java} or newer runtime into runtime/"
        )
    })?;
    if let Some(feature) = java_feature(&home).filter(|&feature| feature < java) {
        return Err(format!(
            "the Java runtime in {} is Java {feature}; the layer needs Java {java} or newer",
            home.display()
        ));
    }
    let libjvm = libjvm(&home);
    let lib = if LIBJVM.get().is_some() {
        return Err("a JVM was already started in this process".to_owned());
    } else if foreign_jvm_loaded() {
        return Err(
            "another plugin of this server has already loaded a Java runtime (for example a \
             former Bukkit layer in plugins/bukkit): a second one in the same process crashes the \
             server, so the Open Bukkit Layer does not start. Remove that plugin's folder and start \
             again."
                .to_owned(),
        );
    } else {
        // SAFETY: libjvm's initialisers are safe to run.
        let lib = unsafe { open_libjvm(&libjvm) }
            .map_err(|e| format!("cannot load {}: {e}", libjvm.display()))?;
        LIBJVM.get_or_init(|| lib)
    };
    // SAFETY: the symbol has the JNI invocation signature.
    let create: libloading::Symbol<CreateJavaVm> = unsafe { lib.get(b"JNI_CreateJavaVM\0") }
        .map_err(|e| format!("{}: {e}", libjvm.display()))?;

    let mut entries = Vec::new();
    for entry in config("jvm.class-path")
        .split(':')
        .filter(|p| !p.is_empty())
    {
        match entry.strip_suffix("/**") {
            Some(sub) => jars(&dir.join(sub), &mut entries),
            None => entries.push(dir.join(entry)),
        }
    }
    let class_path = entries
        .iter()
        .map(|p| p.to_string_lossy())
        .collect::<Vec<_>>()
        .join(if cfg!(windows) { ";" } else { ":" });
    let mut options = vec![
        format!("-Djava.class.path={class_path}"),
        "-Xrs".to_owned(),
        "--enable-native-access=ALL-UNNAMED".to_owned(),
        // To stop the threads an unloaded Java plugin left running (`soulshale plugins reload`).
        "--add-opens=java.base/java.lang=ALL-UNNAMED".to_owned(),
        // The files of File.deleteOnExit, deleted at the stop.
        "--add-opens=java.base/java.io=ALL-UNNAMED".to_owned(),
        "--add-opens=java.base/java.util=ALL-UNNAMED".to_owned(),
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED".to_owned(),
        "--add-opens=java.sql/java.sql=ALL-UNNAMED".to_owned(),
        "--add-opens=java.base/java.lang.ref=ALL-UNNAMED".to_owned(),
        "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED".to_owned(),
        "--add-opens=java.desktop/sun.awt=ALL-UNNAMED".to_owned(),
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED".to_owned(),
        format!("-Dopenbukkit.jvm.dir={}", dir.display()),
        format!(
            "-Dopenbukkit.jvm.main-jar={}",
            dir.join(config("jvm.main-jar")).display()
        ),
        format!("-Dopenbukkit.jvm.main-class={}", config("jvm.main-class")),
    ];
    options.extend(runtime_options(java_feature(&home)));
    let user = config("jvm.options");
    let admin = format!(
        "{user} {}",
        std::env::var("OPENBUKKIT_JVM_OPTIONS").unwrap_or_default()
    );
    // Java threads get one fixed stack on every system (without it Windows gives them the
    // default of the server's executable): plugin code and the server code it calls run on
    // them. Only touched pages take memory.
    if !admin.contains("-Xss") && !admin.contains("ThreadStackSize") {
        options.push(JAVA_THREAD_STACK.to_owned());
    }
    let hw = hardware::Hardware::detect();
    let (gc, why) = match gc_option(&admin) {
        Some(gc) => (gc, "chosen in jvm.options".to_owned()),
        None => match config("jvm.gc").as_str() {
            "serial" => (Gc::Serial, "jvm.gc".to_owned()),
            "parallel" => (Gc::Parallel, "jvm.gc".to_owned()),
            "g1" => (Gc::G1, "jvm.gc".to_owned()),
            "z" => (Gc::Z, "jvm.gc".to_owned()),
            other => {
                if other != "auto" {
                    log(
                        plugin,
                        abi::log_level::WARN,
                        "jvm.gc is none of auto, g1, parallel, serial and z: using \"auto\"",
                    );
                }
                auto_gc(
                    &hw,
                    || max_players(srv, plugin),
                    || dir.parent().is_some_and(heap_heavy_installed),
                )
            }
        },
    };
    let (max_heap, heap_why) = match config_int("jvm.max-heap") {
        mib if mib > 0 => (mib.max(64), "jvm.max-heap".to_owned()),
        _ => hw.default_heap(gc == Gc::Serial, rss_mib()),
    };
    // The JVM's own container detection may miss a limit on a parent slice: tell it the one
    // found here, so its other memory defaults agree with the heap (#634).
    if let Some((limit, _)) = hardware::memory_limit() {
        options.push(format!("-XX:MaxRAM={limit}"));
    }
    let (heap, heap_why) = match heap_option(&admin) {
        Some(xmx) => (xmx.to_owned(), "from jvm.options".to_owned()),
        None => (format!("up to {max_heap} MiB"), heap_why),
    };
    log(
        plugin,
        abi::log_level::INFO,
        &format!("JVM memory: heap {heap}, {gc:?} collector"),
    );
    log(
        plugin,
        abi::log_level::DEBUG,
        &format!(
            "JVM memory: {gc:?} collector ({why}), heap {heap} ({heap_why}); hardware: {}",
            hw.describe()
        ),
    );
    options.extend(memory_options(
        gc,
        config_bool("jvm.compact-object-headers"),
        max_heap,
        config_int("jvm.heap-free"),
        config_int("jvm.idle-gc-delay"),
    ));
    options.extend(playing_heap_free(gc, config_int("jvm.heap-free"), &admin));
    if vector_api(&config("jvm.vector-api"), &admin, || {
        let installed = dir.parent().is_some_and(vector_plugin_installed);
        let wide = installed && wide_simd();
        if installed && !wide {
            log(
                plugin,
                abi::log_level::INFO,
                "Java's Vector API stays off: this CPU has no 256-bit SIMD, on which Iris' \
                 vector kernels run slower than its scalar ones (jvm.vector-api = \"on\" forces it)",
            );
        }
        wide
    }) {
        options.push("--add-modules=jdk.incubator.vector".to_owned());
    }
    options.extend(jni_options(plugin, &user));
    if let Ok(extra) = std::env::var("OPENBUKKIT_JVM_OPTIONS") {
        options.extend(jni_options(plugin, &extra));
    }
    if !admin.contains("-XX:ErrorFile") {
        options.push(format!("-XX:ErrorFile={ERROR_FILE}"));
    }
    let mapping = class_cache::mapping_options(&libjvm, &options);
    options.extend(mapping);
    let _ = class_cache::private_cache(&dir);
    let class_cache = class_cache::decide(config_bool("jvm.class-cache"), &libjvm, &options, &dir);
    if let Some(cache) = &class_cache {
        options.extend(cache.options());
    }
    let strings = options
        .iter()
        .map(|o| CString::new(o.as_str()).map_err(|_| format!("bad JVM option {:?}", name(o))))
        .collect::<Result<Vec<_>, _>>()?;
    let mut raw = strings
        .iter()
        .map(|s| JavaVMOption {
            optionString: s.as_ptr().cast_mut(),
            extraInfo: std::ptr::null_mut(),
        })
        .collect::<Vec<_>>();
    // The JNI hooks: a line in the log before the JVM ends the process.
    raw.push(JavaVMOption {
        optionString: c"abort".as_ptr().cast_mut(),
        extraInfo: jvm_abort as extern "C" fn() as *mut c_void,
    });
    raw.push(JavaVMOption {
        optionString: c"exit".as_ptr().cast_mut(),
        extraInfo: jvm_exit as extern "C" fn(jint) as *mut c_void,
    });
    let mut args = JavaVMInitArgs {
        version: attach::VERSION,
        nOptions: jint::try_from(raw.len()).map_err(|_| "too many JVM options")?,
        options: raw.as_mut_ptr(),
        ignoreUnrecognized: false,
    };
    let mut vm: *mut JavaVM = std::ptr::null_mut();
    let mut env: *mut c_void = std::ptr::null_mut();
    let started = std::time::Instant::now();
    #[cfg(unix)]
    let saved = signals::before_jvm();
    // SAFETY: valid arguments for the call.
    let rc = unsafe { create(&raw mut vm, &raw mut env, (&raw mut args).cast()) };
    #[cfg(unix)]
    signals::after_jvm(&saved);
    if rc != JNI_OK {
        let options: Vec<&str> = options.iter().map(|o| name(o)).collect();
        return Err(format!(
            "JNI_CreateJavaVM failed ({rc}): the JVM did not accept an option; the line above \
             names it. Check `options` under [jvm] in plugins/openbukkit/config.toml. \
             All options, without their values: {options:?}"
        ));
    }
    VM.store(vm, Ordering::Release);
    let attached = attach::Attached::created(vm, env);
    CALLS[2].store(noop as *const () as usize, Ordering::Relaxed);
    CALLS[3].store(upcall_loop as *const () as usize, Ordering::Relaxed);
    #[cfg(windows)]
    // SAFETY: no preconditions.
    JVM_CREATOR.store(
        unsafe { windows_sys::Win32::System::Threading::GetCurrentThreadId() },
        Ordering::Release,
    );
    CALLS[4].store(
        thread_exit::mark_native_thread as *const () as usize,
        Ordering::Release,
    );
    CALLS[5].store(resident::resident as *const () as usize, Ordering::Release);
    let result = call_boot(&attached, host, plugin);
    log(
        plugin,
        abi::log_level::DEBUG,
        &format!("JVM from {}", home.display()),
    );
    log(
        plugin,
        abi::log_level::INFO,
        &format!(
            "JVM and plugins started in {} ms{}",
            started.elapsed().as_millis(),
            match class_cache {
                Some(class_cache::Use::Map(..)) => " (class cache in use)",
                Some(class_cache::Use::Record(..)) => {
                    " (class cache: written after this start while nobody is online)"
                }
                Some(class_cache::Use::Failed) => {
                    " (class cache: its last write failed; tried again when the plugins, the layer or the JVM options change, or after 7 days)"
                }
                None => "",
            }
        ),
    );
    result
}

/// A `load` while the JVM runs (the server loads the plugins anew, `soulshale plugins
/// reload`): `Boot.load` unloads the old Java plugin and loads a new one from disk. The calling
/// thread is attached to the JVM for the call if it is not yet.
unsafe fn load_again(
    vm: *mut JavaVM,
    host: *const abi::HostRoot,
    plugin: abi::PluginId,
) -> Result<(), String> {
    let started = std::time::Instant::now();
    // SAFETY: `vm` is the running JVM (caller).
    let attached = unsafe { attach::Attached::current(vm) }?;
    let result = call_boot(&attached, host, plugin);
    drop(attached);
    log(
        plugin,
        abi::log_level::INFO,
        &format!(
            "Java plugin loaded anew in {} ms",
            started.elapsed().as_millis()
        ),
    );
    result
}

/// The stack of the Java threads unless `jvm.options` sets one.
const JAVA_THREAD_STACK: &str = "-Xss4m";

/// More players than this make `jvm.gc = "auto"` choose G1.
const BUSY_PLAYERS: u32 = 50;

/// The garbage collector of the JVM (`jvm.gc`).
#[derive(Clone, Copy, Debug, PartialEq)]
enum Gc {
    Serial,
    Parallel,
    G1,
    Z,
}

/// The collector the admin's `jvm.options` select, if any.
fn gc_option(user: &str) -> Option<Gc> {
    user.split_whitespace().rev().find_map(|o| match o {
        "-XX:+UseSerialGC" => Some(Gc::Serial),
        "-XX:+UseParallelGC" => Some(Gc::Parallel),
        "-XX:+UseG1GC" => Some(Gc::G1),
        "-XX:+UseZGC" => Some(Gc::Z),
        _ => None,
    })
}

/// The collector of `jvm.gc = "auto"` and why (#845): G1 on hardware with enough cores and
/// memory of its own ([`hardware::Hardware::strong`]), for a server that takes more than
/// [`BUSY_PLAYERS`] players, or with a plugin that keeps a large, busy heap; else serial.
fn auto_gc(
    hw: &hardware::Hardware,
    max_players: impl FnOnce() -> u32,
    heap_heavy: impl FnOnce() -> bool,
) -> (Gc, String) {
    if hw.strong() {
        return (Gc::G1, "auto: enough cores and memory".to_owned());
    }
    let players = max_players();
    if players > BUSY_PLAYERS {
        (Gc::G1, format!("auto: {players} player slots"))
    } else if heap_heavy() {
        (
            Gc::G1,
            "auto: a plugin with a large heap is installed".to_owned(),
        )
    } else {
        (Gc::Serial, "auto: few cores or little memory".to_owned())
    }
}

/// The server's player slots (0 where unknown).
fn max_players(srv: Option<&server::Server>, plugin: abi::PluginId) -> u32 {
    let Some(srv) = srv else {
        return 0;
    };
    let mut stats = server::ServerStats {
        size: u32::try_from(size_of::<server::ServerStats>()).unwrap_or(u32::MAX),
        tick: 0,
        mspt: 0.0,
        tps: 0.0,
        tick_rate: 0.0,
        online: 0,
        max_players: 0,
    };
    // SAFETY: a valid out pointer for the call.
    match unsafe { (srv.stats)(plugin, &raw mut stats) } {
        status::OK => stats.max_players,
        _ => 0,
    }
}

/// The last heap limit (`-Xmx`) the admin's options set, if any.
fn heap_option(admin: &str) -> Option<&str> {
    admin
        .split_whitespace()
        .rev()
        .find(|o| o.starts_with("-Xmx") || o.starts_with("-XX:MaxHeapSize="))
}

/// Whether `plugins` holds a plugin that keeps a large, busy heap: one that taps the network
/// (`PacketEvents`, `ProtocolLib`, `GrimAC` with its own `PacketEvents` inside; an anti cheat, as a rule,
/// fills the heap with per-player copies of the world) or a world generator (Iris, Terra, `TerraformGenerator`: gigabytes of live
/// generation data on many threads, where each serial collection stops them all, #700).
fn heap_heavy_installed(plugins: &Path) -> bool {
    std::fs::read_dir(plugins).is_ok_and(|entries| {
        entries
            .flatten()
            .any(|e| heap_heavy_jar(&e.file_name().to_string_lossy()))
    })
}

/// Whether a plugin jar's file name is one of [`heap_heavy_installed`]'s plugins.
fn heap_heavy_jar(file: &str) -> bool {
    let name = file.to_ascii_lowercase();
    let Some(stem) = name.strip_suffix(".jar") else {
        return false;
    };
    let generator = |prefix: &str| {
        stem.strip_prefix(prefix)
            .is_some_and(|rest| rest.is_empty() || rest.starts_with(['-', '_', ' ', '.']))
    };
    stem.contains("packetevents")
        || stem.contains("protocollib")
        || stem.contains("grimac")
        || stem.contains("terraformgenerator")
        || generator("iris")
        || generator("terra")
}

/// Java command line options that take their value as the next argument; the JVM's creation
/// call takes them only as `option=value`.
const SEPARATE_VALUE: [&str; 10] = [
    "--add-modules",
    "--add-opens",
    "--add-exports",
    "--add-reads",
    "--limit-modules",
    "--module-path",
    "--upgrade-module-path",
    "--patch-module",
    "--enable-native-access",
    "-p",
];

/// The options of a `java` command line (`jvm.options`, separated by spaces, "quotes" keep
/// spaces) as the JVM's creation call takes them: `--add-modules jdk.incubator.vector` becomes
/// `--add-modules=jdk.incubator.vector`; a class path (`-cp`) is left out with a warning: it
/// belongs into `class-path`.
fn jni_options(plugin: abi::PluginId, line: &str) -> Vec<String> {
    let (options, dropped) = split_java_options(line);
    for o in dropped {
        log(
            plugin,
            abi::log_level::WARN,
            &format!("jvm.options: {o} is left out; put the jars into class-path instead"),
        );
    }
    options
}

/// [`jni_options`] without the logging: the options and the left out class path options.
fn split_java_options(line: &str) -> (Vec<String>, Vec<String>) {
    let mut words = Vec::new();
    let mut word = String::new();
    let mut quoted = false;
    let mut any = false;
    for c in line.chars() {
        match c {
            '"' => {
                quoted = !quoted;
                any = true;
            }
            c if c.is_whitespace() && !quoted => {
                if any {
                    words.push(std::mem::take(&mut word));
                    any = false;
                }
            }
            c => {
                word.push(c);
                any = true;
            }
        }
    }
    if any {
        words.push(word);
    }
    let mut options = Vec::new();
    let mut dropped = Vec::new();
    let mut words = words.into_iter();
    while let Some(w) = words.next() {
        if matches!(w.as_str(), "-cp" | "-classpath" | "--class-path") {
            let value = words.next().unwrap_or_default();
            dropped.push(format!("{w} {value}"));
        } else if SEPARATE_VALUE.contains(&w.as_str()) {
            match words.next() {
                Some(value) if w == "-p" => options.push(format!("--module-path={value}")),
                Some(value) => options.push(format!("{w}={value}")),
                None => options.push(w),
            }
        } else {
            options.push(w);
        }
    }
    (options, dropped)
}

/// Whether the JVM gets the Vector API module (`jvm.vector-api`): not when the admin's `options`
/// name the module themselves; "auto" when [`vector_plugin_installed`] says so.
fn vector_api(setting: &str, user: &str, installed: impl FnOnce() -> bool) -> bool {
    if user.contains("jdk.incubator.vector") {
        return false;
    }
    match setting {
        "on" => true,
        "off" => false,
        _ => installed(),
    }
}

/// Whether the CPU has SIMD registers of at least 256 bits (x86-64 AVX2, ARM SVE of 256 bits or
/// more), the width `HotSpot` then gives the Vector API's preferred species. With 128-bit vectors
/// (SSE, NEON) Iris' kernels convert doubles to ints in 64-bit vectors, which `HotSpot` does not
/// compile to vector code: measured 17 times slower than its scalar kernels (#763).
fn wide_simd() -> bool {
    #[cfg(target_arch = "x86_64")]
    {
        std::arch::is_x86_feature_detected!("avx2")
    }
    #[cfg(all(target_arch = "aarch64", target_os = "linux"))]
    {
        /// `PR_SVE_GET_VL` and `PR_SVE_VL_LEN_MASK` of Linux' prctl.h.
        const GET_VL: libc::c_int = 51;
        const LEN_MASK: libc::c_int = 0xffff;
        std::arch::is_aarch64_feature_detected!("sve") && {
            // SAFETY: PR_SVE_GET_VL takes no further arguments and only returns a value.
            let vl = unsafe { libc::prctl(GET_VL, 0, 0, 0, 0) };
            vl > 0 && vl & LEN_MASK >= 32
        }
    }
    #[cfg(not(any(
        target_arch = "x86_64",
        all(target_arch = "aarch64", target_os = "linux")
    )))]
    {
        false
    }
}

/// Whether `plugins` holds a plugin with code for Java's Vector API (Iris' generation kernels).
fn vector_plugin_installed(plugins: &Path) -> bool {
    std::fs::read_dir(plugins).is_ok_and(|entries| {
        entries
            .flatten()
            .any(|e| generator_jar(&e.file_name().to_string_lossy(), "iris"))
    })
}

/// Whether a jar's file name is the plugin `prefix` (its name, then a separator or nothing).
fn generator_jar(file: &str, prefix: &str) -> bool {
    file.to_ascii_lowercase()
        .strip_suffix(".jar")
        .and_then(|stem| stem.strip_prefix(prefix))
        .is_some_and(|rest| rest.is_empty() || rest.starts_with(['-', '_', ' ', '.']))
}

/// Memory in MiB kept free of the Java heap below the memory limit: the Rust server, the JVM's
/// metaspace, code cache, threads and native memory (#634).
const NON_HEAP_RESERVE_MIB: u64 = 448;
/// The JVM's own memory beside the heap, added to the process's current RSS (#634).
const JVM_NON_HEAP_MIB: u64 = 192;

/// The process's current memory (RSS) in MiB; 0 where unknown.
fn rss_mib() -> u64 {
    std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| kib_field(&s, "VmRSS:"))
        .map_or(0, |kib| kib >> 10)
}

/// The heap in MiB for a memory limit in MiB: half of it, at most `cap`, leaving the reserve
/// for everything else; at least 64.
fn heap_for_limit(limit_mib: u64, rss_mib: u64, cap: u64) -> i64 {
    let reserve = NON_HEAP_RESERVE_MIB.max(rss_mib + JVM_NON_HEAP_MIB);
    let heap = (limit_mib / 2)
        .min(limit_mib.saturating_sub(reserve))
        .min(cap);
    i64::try_from(heap).unwrap_or(i64::MAX).max(64)
}

/// The value in KiB of a `Name:   123 kB` line of a `/proc` file.
fn kib_field(text: &str, name: &str) -> Option<u64> {
    text.lines()
        .find_map(|l| l.strip_prefix(name))
        .and_then(|v| v.trim().trim_end_matches("kB").trim().parse().ok())
}

#[cfg(not(windows))]
/// The smallest memory limit in bytes of this process's cgroup and its parents (v2
/// `memory.max` and `memory.high`, v1 `memory.limit_in_bytes`): under systemd the limit
/// (`MemoryMax`) sits on the service's cgroup or a parent slice, not on the root the mount
/// shows; in a container the mount is the container's own cgroup. `None` without a limit.
fn cgroup_memory_limit() -> Option<u64> {
    let own = std::fs::read_to_string("/proc/self/cgroup").unwrap_or_default();
    cgroup_limit_in(Path::new("/sys/fs/cgroup"), &own)
}

#[cfg(not(windows))]
/// [`cgroup_memory_limit`] for a cgroup mount and the text of `/proc/self/cgroup`.
fn cgroup_limit_in(mount: &Path, own: &str) -> Option<u64> {
    let v2 = own.lines().find_map(|l| l.strip_prefix("0::"));
    let (root, path, files): (PathBuf, &str, &[&str]) = match v2 {
        Some(path) if mount.join("cgroup.controllers").exists() => {
            (mount.to_owned(), path, &["memory.max", "memory.high"])
        }
        _ => (
            mount.join("memory"),
            own.lines()
                .find_map(|l| {
                    let mut parts = l.splitn(3, ':').skip(1);
                    let (controllers, path) = (parts.next()?, parts.next()?);
                    controllers
                        .split(',')
                        .any(|c| c == "memory")
                        .then_some(path)
                })
                .unwrap_or("/"),
            &["memory.limit_in_bytes"],
        ),
    };
    let mut dir = root.join(path.trim().trim_start_matches('/'));
    let mut limit: Option<u64> = None;
    loop {
        for file in files {
            let value = std::fs::read_to_string(dir.join(file))
                .ok()
                .and_then(|v| v.trim().parse::<u64>().ok())
                // cgroup v1 reports "no limit" as a huge number.
                .filter(|&v| v < 1 << 50);
            if let Some(v) = value {
                limit = Some(limit.map_or(v, |l| l.min(v)));
            }
        }
        if dir == root || !dir.pop() || !dir.starts_with(&root) {
            break;
        }
    }
    limit
}

/// Growth of the code cache in percent of its size that starts a collection unloading code.
const CODE_CACHE_GC_PERCENT: u32 = 50;

/// Class metadata in MiB below which its growth starts no garbage collection.
const METASPACE_GC_MIB: u32 = 256;

/// The memory options of `[jvm]` (#331, #465), before the admin's `options`: the collector, a
/// small initial heap, compact object headers, the heap limit, how much free heap a full
/// collection keeps (at once, not in steps), and the delay of the layer's full collection while
/// nobody is online (`openbukkit.jvm.idle-gc-delay`). With the serial and parallel collectors
/// the young generation never gets smaller than the one a busy server had before (32 MiB, so
/// young collections do not come more often); G1 and ZGC size it themselves.
fn memory_options(
    gc: Gc,
    compact_headers: bool,
    max_heap: i64,
    heap_free: i64,
    idle_gc: i64,
) -> Vec<String> {
    let mut out = vec![
        match gc {
            Gc::Serial => "-XX:+UseSerialGC",
            Gc::Parallel => "-XX:+UseParallelGC",
            Gc::G1 => "-XX:+UseG1GC",
            Gc::Z => "-XX:+UseZGC",
        }
        .to_owned(),
        "-Xms48m".to_owned(),
    ];
    if matches!(gc, Gc::Serial | Gc::Parallel) {
        out.extend(["-XX:NewSize=32m", "-XX:NewRatio=3"].map(str::to_owned));
        // Their collection that unloads cold compiled code is a full one: it comes when the
        // code cache grew by this share of its size (Java's default 15 %, 36 MiB: while the
        // plugins' code warms up, every few minutes), or when it is nearly full.
        out.push(format!("-XX:SweeperThreshold={CODE_CACHE_GC_PERCENT}"));
    }
    if compact_headers {
        out.push("-XX:+UseCompactObjectHeaders".to_owned());
    }
    // The class metadata of the plugins (about 180 MiB with a dozen) grows while they load
    // classes on first use (a first teleport, a first join); below this threshold that growth
    // triggers no full collection, which with the serial collector stops every world for up
    // to some 400 ms each time. A threshold commits no memory.
    out.push(format!("-XX:MetaspaceSize={METASPACE_GC_MIB}m"));
    out.push(format!("-Xmx{max_heap}m"));
    let heap_free = heap_free.clamp(10, 100);
    out.push(format!("-XX:MinHeapFreeRatio={}", heap_free / 2));
    out.push(format!("-XX:MaxHeapFreeRatio={heap_free}"));
    out.push("-XX:-ShrinkHeapInSteps".to_owned());
    out.push(format!("-Dopenbukkit.jvm.idle-gc-delay={}", idle_gc.max(0)));
    out
}

/// The free heap in percent G1 may keep while players are online.
const HEAP_FREE_PLAYING: i64 = 75;

/// The option that lets Java raise `MaxHeapFreeRatio` while players are online
/// (`org.openbukkit.IdleGc`). G1 applies the ratio at every concurrent cycle and not only at a
/// full collection: with the idle one it shrinks the heap of a busy server to little more than
/// what lives in it, and then collects many times as often. Not where the operator chose a ratio.
fn playing_heap_free(gc: Gc, heap_free: i64, admin: &str) -> Option<String> {
    let default = default_config("jvm.heap-free").parse() == Ok(heap_free);
    (gc == Gc::G1 && default && !admin.contains("HeapFreeRatio"))
        .then(|| format!("-Dopenbukkit.jvm.heap-free-playing={HEAP_FREE_PLAYING}"))
}

/// Adds the jars below `dir` in a stable order (class path entries `<dir>/**`).
fn jars(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(read) = std::fs::read_dir(dir) else {
        return;
    };
    let mut paths: Vec<PathBuf> = read.filter_map(|e| e.ok().map(|e| e.path())).collect();
    paths.sort();
    for path in paths {
        if path.is_dir() {
            jars(&path, out);
        } else if path.extension().is_some_and(|e| e == "jar") {
            out.push(path);
        }
    }
}

/// What `Boot.load` answers when the server must not start without the Java plugin
/// (`StartRefused`); no status of the plugin ABI.
const START_REFUSED: i32 = 1000;

/// Calls `org.openbukkit.jvm.Boot.load(host, plugin, calls)`. Ends the process when the Java
/// plugin refuses the start, which it only does before the worlds exist.
fn call_boot(
    attached: &attach::Attached,
    host: *const abi::HostRoot,
    plugin: abi::PluginId,
) -> Result<(), String> {
    let args = [
        jvalue { j: host as i64 },
        jvalue {
            i: plugin.cast_signed(),
        },
        jvalue {
            j: CALLS.as_ptr() as i64,
        },
    ];
    let rc = attached
        .call_static_int(c"org/openbukkit/jvm/Boot", c"load", c"(JIJ)I", &args)
        .map_err(|e| format!("{e} (org.openbukkit.jvm.Boot on jvm.class-path)"))?;
    if rc == START_REFUSED {
        log_last("The server does not start (see the errors above)");
        std::process::exit(1);
    }
    if rc != status::OK {
        return Err(format!("org.openbukkit.jvm.Boot.load returned {rc}"));
    }
    Ok(())
}

type Lifecycle = unsafe extern "C" fn(abi::Ctx) -> Status;

unsafe fn call(slot: usize, ctx: abi::Ctx) -> Status {
    let f = CALLS[slot].load(Ordering::Acquire);
    if f == 0 {
        return status::OK;
    }
    // SAFETY: Java stored an upcall stub of this signature.
    unsafe { std::mem::transmute::<usize, Lifecycle>(f)(ctx) }
}

unsafe extern "C" fn enable(ctx: abi::Ctx) -> Status {
    // SAFETY: forwards the callback's context.
    unsafe { call(0, ctx) }
}

unsafe extern "C" fn disable(ctx: abi::Ctx) -> Status {
    // SAFETY: forwards the callback's context.
    unsafe { call(1, ctx) }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A config string longer than the first buffer (a long `jvm.options`): the host answers
    /// `BUFFER_TOO_SMALL` with the needed length, and the value is read in full, not dropped.
    #[test]
    fn read_string_grows_on_buffer_too_small() {
        let value = "x".repeat(1000);
        let read = read_string(|out| {
            // SAFETY: read_string passes a valid buffer.
            let buf = unsafe { &mut *out };
            buf.len = value.len();
            if buf.cap < value.len() {
                return status::BUFFER_TOO_SMALL;
            }
            // SAFETY: the buffer holds `cap` bytes, at least the value's.
            unsafe { std::ptr::copy_nonoverlapping(value.as_ptr(), buf.ptr, value.len()) };
            status::OK
        });
        assert_eq!(read.as_deref(), Some(value.as_str()));
    }

    /// A systemd service in a nested slice (#634): the limit sits on the service, a larger one
    /// on its slice, none on the mount root.
    #[cfg(not(windows))]
    #[test]
    fn cgroup_limit_of_nested_systemd_service() {
        let mount = std::env::temp_dir().join(format!("openbukkit-cgroup-{}", std::process::id()));
        let slice = mount.join("soulshale.slice/soulshale-public.slice");
        let service = slice.join("soulshale@30100.service");
        std::fs::create_dir_all(&service).unwrap();
        std::fs::write(mount.join("cgroup.controllers"), "cpu memory\n").unwrap();
        std::fs::write(mount.join("soulshale.slice/memory.max"), "max\n").unwrap();
        std::fs::write(slice.join("memory.max"), "1610612736\n").unwrap();
        std::fs::write(service.join("memory.max"), "805306368\n").unwrap();
        std::fs::write(service.join("memory.high"), "max\n").unwrap();
        let own = "0::/soulshale.slice/soulshale-public.slice/soulshale@30100.service\n";
        assert_eq!(cgroup_limit_in(&mount, own), Some(805_306_368));
        // The limit of the slice counts when the service has none, also from a child cgroup.
        std::fs::write(service.join("memory.max"), "max\n").unwrap();
        let child = format!("{}/payload\n", own.trim());
        assert_eq!(cgroup_limit_in(&mount, &child), Some(1_610_612_736));
        std::fs::remove_dir_all(&mount).unwrap();
    }

    #[test]
    fn heap_heavy_plugins_by_jar_name() {
        for jar in [
            "Iris.jar",
            "Iris-4.3.8.jar",
            "Terra-bukkit-6.6.jar",
            "TerraformGenerator-19.jar",
            "packetevents-spigot-2.9.jar",
            "ProtocolLib.jar",
            "grimac-bukkit-2.3.75.jar",
        ] {
            assert!(heap_heavy_jar(jar), "{jar}");
        }
        for jar in [
            "IrisShaders.jar",
            "Terrain.jar",
            "Essentials.jar",
            "Iris.zip",
        ] {
            assert!(!heap_heavy_jar(jar), "{jar}");
        }
    }

    #[test]
    fn plugin_toml_names_the_java_release() {
        assert_ne!(java_release(), 0);
    }

    /// Windows: no collector thread may start during a collection, which a thread ending under
    /// the loader lock would block for good.
    #[test]
    fn windows_starts_the_collector_threads_with_the_jvm() {
        for feature in [None, Some(25), Some(27)] {
            let options = runtime_options(feature);
            let fixed = options
                .iter()
                .any(|o| o == "-XX:-UseDynamicNumberOfGCThreads");
            assert_eq!(fixed, cfg!(windows), "{options:?}");
        }
        assert_eq!(
            gc_thread_options(true),
            ["-XX:-UseDynamicNumberOfGCThreads"]
        );
        assert_eq!(gc_thread_options(false), [] as [String; 0]);
    }

    #[test]
    fn java_options_take_their_values_with_an_equals_sign() {
        let (options, dropped) = split_java_options(
            "--add-modules jdk.incubator.vector  -Xss1m --add-opens=java.base/java.io=ALL-UNNAMED \
             --add-exports java.base/sun.nio.ch=ALL-UNNAMED -p mods -cp a.jar \"-Dx=a b\"",
        );
        assert_eq!(
            options,
            [
                "--add-modules=jdk.incubator.vector",
                "-Xss1m",
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
                "--module-path=mods",
                "-Dx=a b",
            ]
        );
        assert_eq!(dropped, ["-cp a.jar"]);
        assert_eq!(split_java_options("  ").0, [] as [std::string::String; 0]);
    }

    #[test]
    fn vector_api_for_iris_unless_the_options_decide() {
        assert!(generator_jar(
            "Iris v4.3.8 [CraftBukkit] 26.1.2-26.3.jar",
            "iris"
        ));
        assert!(!generator_jar("IrisShaders.jar", "iris"));
        assert!(vector_api("auto", "", || true));
        assert!(!vector_api("auto", "", || false));
        assert!(vector_api("on", "-Xss1m", || false));
        assert!(!vector_api("off", "", || true));
        assert!(!vector_api(
            "on",
            "--add-modules jdk.incubator.vector",
            || true
        ));
        assert!(!vector_api(
            "auto",
            "--limit-modules=java.base,jdk.incubator.vector",
            || true
        ));
    }

    #[test]
    fn more_free_heap_while_playing_unless_the_operator_chose() {
        assert_eq!(
            playing_heap_free(Gc::G1, 40, "-Xmx2g").as_deref(),
            Some("-Dopenbukkit.jvm.heap-free-playing=75")
        );
        assert_eq!(playing_heap_free(Gc::G1, 20, ""), None);
        assert_eq!(playing_heap_free(Gc::Serial, 40, ""), None);
        assert_eq!(
            playing_heap_free(Gc::G1, 40, "-XX:MaxHeapFreeRatio=40"),
            None
        );
    }

    #[test]
    fn heap_leaves_room_below_the_limit() {
        // The lobby of #634: 768 MiB limit.
        assert_eq!(heap_for_limit(768, 100, u64::MAX), 320);
        assert_eq!(heap_for_limit(768, 400, u64::MAX), 176);
        assert_eq!(heap_for_limit(4096, 100, u64::MAX), 2048);
        assert_eq!(heap_for_limit(16384, 100, 2048), 2048);
        assert_eq!(heap_for_limit(256, 100, u64::MAX), 64);
    }
}
