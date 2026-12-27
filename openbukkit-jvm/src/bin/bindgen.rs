//! Generates the Java bindings of the plugin ABI from its layout data
//! (`soulshale_abi::UNITS`).
//!
//! `cargo run -p openbukkit-jvm --bin openbukkit-jvm-bindgen -- <java source dir>` writes one class
//! per unit into `org/openbukkit/abi/`: `SoulCore` (the shared records, constants and callback
//! descriptors) and `Soul<Interface>` (the unit's constants, record layouts with field offsets,
//! callback descriptors and one Foreign Function & Memory downcall per function of its table).
//! A unit whose class would be longer than [`MAX_LINES`] keeps its functions in its class and puts
//! its constants and records into `<class>Part1`, `<class>Part2`, ...: the class extends the first
//! part and each part the next, so `SoulEvents.PlayerItemEvent` still names a record of a part.
//! With `--header <path>` it also writes the C header of the ABI (`soulshale.h`) there. With
//! `--baseline <dir>` it compares each unit with its released layout `<dir>/<unit>.snapshot` and
//! refuses every removal or change (the interface only grows, so hosts and embedders built against
//! a released layer keep working); additions are recorded there. With `--check` it fails when the
//! files on disk differ.
#![allow(
    clippy::expect_used,
    clippy::panic,
    reason = "developer tool over the compiled-in ABI layout data: an unknown type is a bug in \
              the generator to fix, not input to handle"
)]

use std::collections::HashMap;
use std::fmt::Write as _;
use std::path::PathBuf;

use soulshale_abi::layout::{self, Abi, Change, StructLayout};

/// Functions that never wait and never call back into a plugin: linked as "critical" (no thread
/// state transition). Each also gets a `<name>_transition` variant with a normal linkage, for
/// measurements. Only functions without a world qualify: a call on a world may wait for the
/// world's owner (the handover), and a thread waiting inside a critical call holds up every
/// safepoint of the JVM while the owner may need one (a plugin's chunk generator).
/// Each needs a line with its reason in `scripts/critical-downcalls.txt` (checked by
/// `scripts/critical_downcalls.py`).
const CRITICAL: &[&str] = &["blocks.state_type"];

/// Functions that only read and never call back into a plugin: linked normally (they may wait
/// for a world's owner), but without a new epoch, as they change nothing the layer caches.
const READS: &[&str] = &[
    "blocks.get",
    "blocks.heights",
    "blocks.read_key",
    "chunks.light",
    "entities.location",
    "entities.kind",
    "entities.get",
    "entities.velocity",
    "entities.in_box_into",
    "entities.all_into",
    "menu_targets.identity",
    "players.info",
    "players.state",
];

/// `[host]` functions that wait for a world's owner or for other plugins' handlers (as the
/// `[read]` and `[write]` ones may): test runs check the Java locks a thread holds while it
/// calls them (`WaitGuard`).
const HOST_WAITS: &[&str] = &[
    "worlds.open",
    "worlds.save_now",
    "worlds.unload_now",
    "server.save_players_now",
    "players.move_now",
    "entities.move_now",
    "chunks.read_queued",
    "chunks.write_queued",
    "chunks.capture_queued",
    "events.fire",
    "events.fire_voice",
    "events.publish",
    "fakeplayers.place",
    "fakeplayers.remove",
    "hosting.close_identity",
    "interop.call",
    "interop.offer",
    "interop.withdraw",
];

/// The longest generated Java file (the Java sources' file length limit).
const MAX_LINES: usize = 1500;
/// The longest part of a unit that is split.
const PART_LINES: usize = 1400;

const JAVA_KEYWORDS: &[&str] = &[
    "int",
    "float",
    "double",
    "long",
    "short",
    "byte",
    "char",
    "boolean",
    "class",
    "new",
    "default",
    "switch",
    "case",
    "final",
    "static",
    "public",
    "private",
    "native",
    "package",
    "import",
    "interface",
    "enum",
    "this",
    "super",
    "throw",
    "try",
    "catch",
    "do",
    "while",
    "for",
    "if",
    "else",
    "return",
    "break",
    "continue",
    "void",
    "null",
    "true",
    "false",
    "goto",
    "const",
];

fn ident(name: &str) -> String {
    if JAVA_KEYWORDS.contains(&name) {
        format!("{name}_")
    } else {
        name.to_owned()
    }
}

/// A type of the ABI as FFM sees it.
#[derive(Clone, Debug)]
enum Ty {
    /// A value layout constant (`JAVA_INT`, ...), its Java carrier type and size.
    Value(&'static str, &'static str, usize),
    /// A record by value: its class and name.
    Struct(String, String),
    /// A fixed array.
    Array(Box<Ty>, usize),
}

struct Gen {
    aliases: HashMap<&'static str, String>,
    /// Record name -> (class, layout).
    structs: HashMap<&'static str, (String, &'static StructLayout)>,
}

impl Gen {
    fn ty(&self, raw: &str) -> Ty {
        let t: String = raw.chars().filter(|c| !c.is_whitespace()).collect();
        if t.starts_with('*') || t.contains("fn(") || t.starts_with("Option<") {
            return Ty::Value("ADDRESS", "MemorySegment", 8);
        }
        if let Some(inner) = t.strip_prefix('[').and_then(|r| r.strip_suffix(']')) {
            let (elem, n) = inner.rsplit_once(';').expect("array type");
            return Ty::Array(Box::new(self.ty(elem)), n.parse().expect("array length"));
        }
        if let Some((name, _)) = t.split_once('<') {
            return match name {
                "In" | "Opt" | "InOut" | "ListSink" => Ty::Value("ADDRESS", "MemorySegment", 8),
                "Items" | "ItemsMut" => Ty::Struct("SoulCore".into(), "Items".into()),
                other => panic!("unknown generic ABI type {other} in {raw:?}"),
            };
        }
        match t.as_str() {
            "u8" | "i8" => Ty::Value("JAVA_BYTE", "byte", 1),
            "u16" | "i16" => Ty::Value("JAVA_SHORT", "short", 2),
            "u32" | "i32" => Ty::Value("JAVA_INT", "int", 4),
            "u64" | "i64" | "usize" | "isize" => Ty::Value("JAVA_LONG", "long", 8),
            "f32" => Ty::Value("JAVA_FLOAT", "float", 4),
            "f64" => Ty::Value("JAVA_DOUBLE", "double", 8),
            "Ptr" | "Ctx" => Ty::Value("ADDRESS", "MemorySegment", 8),
            other => {
                if let Some(alias) = self.aliases.get(other) {
                    return self.ty(alias);
                }
                if let Some((class, _)) = self.structs.get(other) {
                    return Ty::Struct(class.clone(), other.to_owned());
                }
                panic!("unknown ABI type {raw:?}");
            }
        }
    }

    fn layout(ty: &Ty) -> String {
        match ty {
            Ty::Value(l, _, _) => (*l).to_string(),
            Ty::Struct(class, name) => format!("{class}.{name}.LAYOUT"),
            Ty::Array(elem, n) => {
                format!("MemoryLayout.sequenceLayout({n}, {})", Self::layout(elem))
            }
        }
    }

    fn size(&self, ty: &Ty) -> usize {
        match ty {
            Ty::Value(_, _, size) => *size,
            Ty::Struct(_, name) if name == "Items" => 16,
            Ty::Struct(_, name) => self.structs[name.as_str()].1.size,
            Ty::Array(elem, n) => self.size(elem) * n,
        }
    }

    fn carrier(ty: &Ty) -> &'static str {
        match ty {
            Ty::Value(_, c, _) => c,
            _ => "MemorySegment",
        }
    }

    /// Parameters and return type of a function type.
    fn signature(&self, raw: &str) -> (Vec<Ty>, Option<Ty>) {
        let t: String = raw.chars().filter(|c| !c.is_whitespace()).collect();
        let t = t
            .strip_prefix("Option<")
            .and_then(|r| r.strip_suffix('>'))
            .unwrap_or(&t);
        let open = t.find("fn(").expect("function type") + 3;
        let mut depth = 0;
        let mut close = open;
        for (i, c) in t[open..].char_indices() {
            match c {
                '(' | '<' | '[' => depth += 1,
                ')' | '>' | ']' if depth > 0 => depth -= 1,
                ')' => {
                    close = open + i;
                    break;
                }
                _ => {}
            }
        }
        let mut params = Vec::new();
        let (mut depth, mut start) = (0, open);
        let args = &t[open..close];
        for (i, c) in args.char_indices() {
            match c {
                '(' | '<' | '[' => depth += 1,
                ')' | '>' | ']' => depth -= 1,
                ',' if depth == 0 => {
                    params.push(&t[start..open + i]);
                    start = open + i + 1;
                }
                _ => {}
            }
        }
        if start < close {
            params.push(&t[start..close]);
        }
        let params = params
            .into_iter()
            .map(|p| p.rsplit_once(':').map_or(p, |(_, ty)| ty))
            .map(|p| self.ty(p))
            .collect();
        let ret = t[close + 1..].strip_prefix("->").map(|r| self.ty(r));
        (params, ret)
    }

    fn descriptor(params: &[Ty], ret: Option<&Ty>) -> String {
        let args = params
            .iter()
            .map(Self::layout)
            .collect::<Vec<_>>()
            .join(", ");
        match ret {
            Some(r) if args.is_empty() => format!("FunctionDescriptor.of({})", Self::layout(r)),
            Some(r) => format!("FunctionDescriptor.of({}, {args})", Self::layout(r)),
            None => format!("FunctionDescriptor.ofVoid({args})"),
        }
    }

    fn record(&self, out: &mut String, s: &StructLayout) {
        let _ = writeln!(
            out,
            "    /** Record {}: layout, size and field offsets. */\n    public static final class {} {{\n        private {}() {{}}\n        public static final long SIZE = {};",
            s.name, s.name, s.name, s.size
        );
        let mut members = Vec::new();
        let mut at = 0;
        for f in s.fields {
            if f.offset > at {
                members.push(format!("MemoryLayout.paddingLayout({})", f.offset - at));
            }
            let ty = self.ty(f.ty);
            members.push(format!("{}.withName(\"{}\")", Self::layout(&ty), f.name));
            at = f.offset + self.size(&ty);
            let _ = writeln!(
                out,
                "        public static final long {} = {};",
                ident(f.name),
                f.offset
            );
        }
        if s.size > at {
            members.push(format!("MemoryLayout.paddingLayout({})", s.size - at));
        }
        let _ = writeln!(
            out,
            "        public static final StructLayout LAYOUT = MemoryLayout.structLayout(\n            {}).withName(\"{}\");\n    }}\n",
            members.join(",\n            "),
            s.name
        );
    }

    /// Constants, records and callback descriptors of a unit.
    fn declarations(&self, out: &mut String, unit: &Abi) {
        for block in self.declaration_blocks(unit) {
            out.push_str(&block);
        }
    }

    /// Constants, records and callback descriptors of a unit, one block each: a constant group's
    /// fields (`group::NAME` as `GROUP_NAME`, the C header's `SOUL_GROUP_NAME` without its prefix:
    /// a nested class per group would share its class file with a record of the same name on a
    /// file system that ignores case), a record's or the callback descriptors' nested class.
    fn declaration_blocks(&self, unit: &Abi) -> Vec<String> {
        let mut blocks = Vec::new();
        let mut groups: Vec<(&str, Vec<&layout::ConstLayout>)> = Vec::new();
        for c in unit.consts {
            let (group, _) = c.name.split_once("::").expect("group::NAME");
            match groups.iter_mut().find(|(g, _)| *g == group) {
                Some((_, list)) => list.push(c),
                None => groups.push((group, vec![c])),
            }
        }
        for (group, consts) in groups {
            let mut out = String::new();
            let _ = writeln!(out, "    // Constants {group}.");
            for c in consts {
                let (_, name) = c.name.split_once("::").expect("group::NAME");
                let name = format!("{}_{name}", group.to_uppercase());
                let carrier = Self::carrier(&self.ty(c.ty));
                let suffix = if carrier == "long" { "L" } else { "" };
                let value = match carrier {
                    #[allow(
                        clippy::cast_possible_truncation,
                        reason = "the constant is a u32 or i32"
                    )]
                    "int" => (c.value as i32).to_string(),
                    _ => c.value.to_string(),
                };
                let _ = writeln!(
                    out,
                    "    public static final {carrier} {name} = {value}{suffix};"
                );
            }
            out.push('\n');
            blocks.push(out);
        }
        for s in unit.structs {
            let mut out = String::new();
            self.record(&mut out, s);
            blocks.push(out);
        }
        let fns: Vec<_> = unit
            .types
            .iter()
            .filter(|t| t.definition.replace(' ', "").contains("fn("))
            .collect();
        if !fns.is_empty() {
            let mut out = String::new();
            out.push_str("    /** Descriptors of the callback types (for upcall stubs). */\n    public static final class Fn {\n        private Fn() {}\n");
            for t in fns {
                let (params, ret) = self.signature(t.definition);
                let _ = writeln!(
                    out,
                    "        public static final FunctionDescriptor {} = {};",
                    t.name,
                    Self::descriptor(&params, ret.as_ref())
                );
            }
            out.push_str("    }\n\n");
            blocks.push(out);
        }
        blocks
    }

    /// The C type of a function's `out` parameter.
    fn out_param(result: &str) -> Ty {
        let _ = result;
        Ty::Value("ADDRESS", "MemorySegment", 8)
    }

    /// The downcalls of an interface.
    fn functions(&self, out: &mut String, area: &str, i: &layout::InterfaceLayout) {
        let _ = writeln!(
            out,
            "    /** The interface's name, major and minor version. */\n    public static final String NAME = \"{}\";\n    public static final int MAJOR = {};\n    public static final int MINOR = {};\n\n    private static final class T {{\n        static final MemorySegment TABLE = Native.table(NAME, MAJOR, 0);\n        static final int HOST_MINOR = Native.minor(NAME, MAJOR);\n    }}\n\n    /** Whether the server has this interface (any minor version: a function the server's table lacks throws when it is called). */\n    public static boolean available() {{\n        return !T.TABLE.equals(MemorySegment.NULL);\n    }}\n\n    /** The server's minor version of this interface, -1 without it. */\n    public static int hostMinor() {{\n        return T.HOST_MINOR;\n    }}\n",
            i.name, i.major, i.minor
        );
        for f in i.functions {
            let mut params: Vec<Ty> = f.params.iter().map(|p| self.ty(p.ty)).collect();
            if let Some(r) = f.result {
                params.push(Self::out_param(r));
            }
            let ret = Ty::Value("JAVA_INT", "int", 4);
            let desc = Self::descriptor(&params, Some(&ret));
            let critical = CRITICAL.contains(&format!("{area}.{}", f.name).as_str());
            // A function on a world may wait for its owner: never critical.
            assert!(
                !critical || f.owner == "global",
                "{area}.{} is [{}]: only [global] functions may be critical",
                f.name,
                f.owner
            );
            let mut variants = vec![(f.name.to_owned(), critical)];
            if critical {
                variants.push((format!("{}_transition", f.name), false));
            }
            let mut names: Vec<String> = f.params.iter().map(|p| ident(p.name)).collect();
            if f.result.is_some() {
                names.push("out".to_owned());
            }
            for (name, crit) in variants {
                let _ = writeln!(
                    out,
                    "    private static final class H_{name} {{\n        static final MethodHandle H = Native.link(T.TABLE, \"{area}.{}\", {}, {desc}, {crit});\n    }}",
                    f.name, f.offset
                );
                let decl = params
                    .iter()
                    .zip(&names)
                    .map(|(p, n)| format!("{} {n}", Self::carrier(p)))
                    .collect::<Vec<_>>()
                    .join(", ");
                let pass = names.join(", ");
                // A call that may change the world or call back into plugins starts and ends a
                // new epoch: values read from the host before it are stale afterwards.
                let read = READS.contains(&format!("{area}.{}", f.name).as_str());
                let (enter, leave) = if crit || read {
                    (String::new(), String::new())
                } else {
                    (
                        "Native.bump();\n        ".to_owned(),
                        " finally {\n            Native.bump();\n        }".to_owned(),
                    )
                };
                // A call that may wait for a world's owner: test runs check the Java locks its
                // thread holds meanwhile (`WaitGuard`).
                let waits = f.owner != "global"
                    && (f.owner != "host"
                        || HOST_WAITS.contains(&format!("{area}.{}", f.name).as_str()));
                let (enter, leave) = if waits {
                    (
                        format!(
                            "if (Native.CHECKS) WaitGuard.enter(\"{area}.{}\");\n        {enter}",
                            f.name
                        ),
                        format!(
                            " finally {{\n            if (Native.CHECKS) WaitGuard.leave();{}\n        }}",
                            if leave.is_empty() {
                                ""
                            } else {
                                "\n            Native.bump();"
                            }
                        ),
                    )
                } else {
                    (enter, leave)
                };
                let result = f
                    .result
                    .map_or(String::new(), |r| format!(" -> {}", r.replace(' ', "")));
                let _ = writeln!(
                    out,
                    "    /** {area}.{} [{}]{result} ({}). */\n    public static int {}({decl}) {{\n        {enter}try {{\n            return (int) H_{name}.H.invokeExact({pass});\n        }} catch (Throwable t) {{\n            throw Native.rethrow(t);\n        }}{leave}\n    }}\n",
                    f.name,
                    f.owner,
                    if crit { "critical" } else { "normal" },
                    ident(&name)
                );
            }
        }
    }
}

fn header(out: &mut String, class: &str, extends: &str, doc: &str, unit: &Abi) {
    let _ = writeln!(
        out,
        "// Generated by openbukkit-jvm-bindgen from soulshale-abi {}.{}. Do not edit.\n\
         // SPDX-License-Identifier: Apache-2.0\n\
         package org.openbukkit.abi;\n\n\
         import org.openbukkit.jvm.Native;\n\
         import org.openbukkit.jvm.WaitGuard;\n\
         import java.lang.foreign.*;\n\
         import java.lang.invoke.MethodHandle;\n\
         import static java.lang.foreign.ValueLayout.*;\n\n\
         /** {doc} */\n\
         @SuppressWarnings({{\"unused\", \"checkstyle:all\"}})\n\
         public final class {class}{extends} {{\n    private {class}() {{}}\n\n    /** The unit's version. */\n    public static final int VERSION_MAJOR = {};\n    public static final int VERSION_MINOR = {};\n",
        soulshale_abi::ABI_MAJOR,
        soulshale_abi::ABI_MINOR,
        unit.major,
        unit.minor
    );
}

fn core_java(g: &Gen, core: &Abi) -> String {
    let mut out = String::new();
    header(
        &mut out,
        "SoulCore",
        "",
        "The plugin ABI: shared records, constants and callback descriptors.",
        core,
    );
    let _ = writeln!(
        out,
        "    public static final int ABI_MAJOR = {};\n    public static final int ABI_MINOR = {};\n",
        soulshale_abi::ABI_MAJOR,
        soulshale_abi::ABI_MINOR
    );
    out.push_str(
        "    /** Record Items (and ItemsMut): an array the caller passes. */\n    public static final class Items {\n        private Items() {}\n        public static final long SIZE = 16;\n        public static final long ptr = 0;\n        public static final long len = 8;\n        public static final StructLayout LAYOUT = MemoryLayout.structLayout(\n            ADDRESS.withName(\"ptr\"),\n            JAVA_LONG.withName(\"len\")).withName(\"Items\");\n    }\n\n\
         /** Record ListSink: receives a list one element after another. */\n    public static final class ListSink {\n        private ListSink() {}\n        public static final long SIZE = 24;\n        public static final long size = 0;\n        public static final long state = 8;\n        public static final long push = 16;\n        public static final StructLayout LAYOUT = MemoryLayout.structLayout(\n            JAVA_INT.withName(\"size\"),\n            MemoryLayout.paddingLayout(4),\n            ADDRESS.withName(\"state\"),\n            ADDRESS.withName(\"push\")).withName(\"ListSink\");\n        /** {@code push(state, item)}. */\n        public static final FunctionDescriptor PUSH = FunctionDescriptor.ofVoid(ADDRESS, ADDRESS);\n    }\n\n\
         /** Descriptor of a byte sink's {@code write(state, bytes)}. */\n    public static final FunctionDescriptor BYTE_SINK_WRITE = FunctionDescriptor.ofVoid(ADDRESS, Bytes.LAYOUT);\n\n",
    );
    g.declarations(&mut out, core);
    out.push_str("}\n");
    out
}

fn unit_java(g: &Gen, area: &str, unit: &Abi) -> Vec<(String, String)> {
    let i = unit.interfaces.first().expect("an interface per unit");
    let class = format!("Soul{}", i.table);
    let doc = format!(
        "Interface {} {}.{}: its constants, records and functions.",
        i.name, i.major, i.minor
    );
    let blocks = g.declaration_blocks(unit);
    let mut functions = String::new();
    g.functions(&mut functions, area, i);
    let mut out = String::new();
    header(&mut out, &class, "", &doc, unit);
    let whole = out.lines().count()
        + blocks.iter().map(|b| b.lines().count()).sum::<usize>()
        + functions.lines().count()
        + 1;
    if whole <= MAX_LINES {
        for block in &blocks {
            out.push_str(block);
        }
        out.push_str(&functions);
        out.push_str("}\n");
        return vec![(class, out)];
    }
    let parts = parts(&class, unit, &blocks);
    out.clear();
    header(
        &mut out,
        &class,
        &format!(" extends {class}Part1"),
        &doc,
        unit,
    );
    out.push_str(&functions);
    out.push_str("}\n");
    let mut files = vec![(class, out)];
    files.extend(parts);
    files
}

/// The parts of a unit too long for one class: its declaration blocks in order, each part at most
/// [`PART_LINES`] long, `<class>Part<n>` extending `<class>Part<n + 1>`.
fn parts(class: &str, unit: &Abi, blocks: &[String]) -> Vec<(String, String)> {
    const HEAD_LINES: usize = 12;
    let mut groups: Vec<Vec<&String>> = vec![Vec::new()];
    let mut lines = HEAD_LINES;
    for block in blocks {
        let n = block.lines().count();
        if lines + n > PART_LINES && groups.last().is_some_and(|g| !g.is_empty()) {
            groups.push(Vec::new());
            lines = HEAD_LINES;
        }
        lines += n;
        if let Some(group) = groups.last_mut() {
            group.push(block);
        }
    }
    let count = groups.len();
    groups
        .into_iter()
        .enumerate()
        .map(|(k, group)| {
            let n = k + 1;
            let part = format!("{class}Part{n}");
            let extends = if n < count {
                format!(" extends {class}Part{}", n + 1)
            } else {
                String::new()
            };
            let mut out = String::new();
            let _ = writeln!(
                out,
                "// Generated by openbukkit-jvm-bindgen from soulshale-abi {}.{}. Do not edit.\n\
                 // SPDX-License-Identifier: Apache-2.0\n\
                 package org.openbukkit.abi;\n\n\
                 import java.lang.foreign.*;\n\
                 import static java.lang.foreign.ValueLayout.*;\n\n\
                 /** Part {n} of the constants and records of {{@link {class}}} {}.{}, reached through {{@code {class}}}. */\n\
                 @SuppressWarnings({{\"unused\", \"checkstyle:all\"}})\n\
                 public abstract class {part}{extends} {{\n    {part}() {{}}\n",
                soulshale_abi::ABI_MAJOR,
                soulshale_abi::ABI_MINOR,
                unit.major,
                unit.minor
            );
            for block in group {
                out.push_str(block);
            }
            out.push_str("}\n");
            (part, out)
        })
        .collect()
}

/// Refuses two names that differ only in case among those a unit's class and its parts declare:
/// two nested classes would share one class file on a file system that ignores case (Windows,
/// macOS), and a part's constant would hide another part's of the same name.
fn unique_names(unit: &[(String, String)]) {
    let mut seen: HashMap<String, String> = HashMap::new();
    for (class, text) in unit {
        for line in text.lines() {
            let Some(decl) = line.strip_prefix("    ") else {
                continue;
            };
            if decl.starts_with([' ', '/', '*']) {
                continue;
            }
            let words: Vec<&str> = decl.split_whitespace().collect();
            let at = match words.iter().position(|w| *w == "class") {
                Some(k) => k + 1,
                None => match words.iter().position(|w| *w == "=") {
                    Some(k) if k > 0 => k - 1,
                    _ => continue,
                },
            };
            let Some(name) = words.get(at) else {
                continue;
            };
            let name = format!("{class}.{name}");
            if let Some(other) = seen.insert(name.to_lowercase(), name.clone()) {
                panic!("{other} and {name} differ only in case: name them apart in the ABI");
            }
        }
    }
}

/// The major version of a unit's layout text (`abi <major>.<minor>`).
fn major(text: &str) -> Option<&str> {
    text.lines().next()?.strip_prefix("abi ")?.split('.').next()
}

/// Compares every unit with its released layout in `dir`: `Err` on a removal or change (never
/// written), otherwise the layouts to record (additions, a new minor version, a new unit).
fn baseline(dir: &std::path::Path) -> Result<Vec<(PathBuf, String)>, Vec<String>> {
    let mut errors = Vec::new();
    let mut record = Vec::new();
    for entry in std::fs::read_dir(dir).expect("read the ABI baseline folder") {
        let path = entry.expect("read the ABI baseline folder").path();
        let stem = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or_default();
        if !soulshale_abi::UNITS.iter().any(|(name, _)| *name == stem) {
            errors.push(format!("{}: the unit was removed", path.display()));
        }
    }
    for (area, unit) in soulshale_abi::UNITS {
        let path = dir.join(format!("{area}.snapshot"));
        let current = layout::render(unit);
        let Ok(released) = std::fs::read_to_string(&path) else {
            record.push((path, current));
            continue;
        };
        if major(&released) != major(&current) {
            errors.push(format!("{area}: the major version changed"));
        }
        match layout::compare(&released, &current) {
            Ok(Change::Breaking(changes)) => {
                errors.push(format!("{area}:\n  {}", changes.join("\n  ")));
            }
            Ok(_) if released != current => record.push((path, current)),
            Ok(_) => {}
            Err(e) => errors.push(format!("{}: {e}", path.display())),
        }
    }
    if errors.is_empty() {
        Ok(record)
    } else {
        Err(errors)
    }
}

fn main() {
    let mut args = std::env::args().skip(1);
    let mut check = false;
    let mut dir = None;
    let mut header = None;
    let mut conformance = None;
    let mut released = None;
    while let Some(a) = args.next() {
        if a == "--check" {
            check = true;
        } else if a == "--header" {
            header = args.next().map(PathBuf::from);
        } else if a == "--baseline" {
            released = args.next().map(PathBuf::from);
        } else if a == "--conformance" {
            conformance = args.next().map(PathBuf::from);
        } else {
            dir = Some(PathBuf::from(a));
        }
    }
    let dir = dir
        .expect(
            "usage: openbukkit-jvm-bindgen [--check] [--baseline <dir>] [--header <soulshale.h>] [--conformance <dir>] <java source dir>",
        )
        .join("org/openbukkit/abi");
    let mut aliases: HashMap<&'static str, String> = HashMap::new();
    let mut structs: HashMap<&'static str, (String, &'static StructLayout)> = HashMap::new();
    for (area, unit) in soulshale_abi::UNITS {
        let class = match unit.interfaces.first() {
            Some(i) => format!("Soul{}", i.table),
            None => "SoulCore".to_owned(),
        };
        for t in unit.types {
            aliases.insert(t.name, t.definition.to_owned());
        }
        for s in unit.structs {
            let old = structs.insert(s.name, (class.clone(), s));
            assert!(old.is_none(), "record {} declared twice ({area})", s.name);
        }
    }
    let g = Gen { aliases, structs };
    let mut files = Vec::new();
    for (area, unit) in soulshale_abi::UNITS {
        if unit.interfaces.is_empty() {
            files.push(("SoulCore".to_owned(), core_java(&g, unit)));
        } else {
            let unit = unit_java(&g, area, unit);
            unique_names(&unit);
            files.extend(unit);
        }
    }
    let mut stale = false;
    if let Some(dir) = released {
        match baseline(&dir) {
            Err(errors) => {
                eprintln!(
                    "the interface may only grow (hosts and embedders built against a released \
                     layer must keep working): append instead of removing or changing\n{}",
                    errors.join("\n")
                );
                std::process::exit(1);
            }
            Ok(record) => {
                for (path, text) in record {
                    if check {
                        eprintln!("{} is out of date: run scripts/bindgen.sh", path.display());
                        stale = true;
                    } else {
                        std::fs::write(&path, text).expect("write the ABI baseline");
                    }
                }
            }
        }
    }
    if let Some(path) = header {
        // The C header of the pinned ABI, for hosts in other languages (embedding/).
        let text = soulshale_abi::cheader::render(soulshale_abi::UNITS);
        if check {
            if std::fs::read_to_string(&path).ok().as_deref() != Some(text.as_str()) {
                eprintln!("{} is out of date: run scripts/bindgen.sh", path.display());
                stale = true;
            }
        } else {
            std::fs::write(&path, text).expect("write the C header");
        }
    }
    if let Some(folder) = conformance {
        // The host conformance plugin of the pinned ABI (embedding/conformance/).
        let cases = soulshale_abi::conformance::render(soulshale_abi::UNITS)
            .unwrap_or_else(|e| panic!("the conformance cases: {e}"));
        for (name, text) in [
            ("conformance.c", soulshale_abi::conformance::RUNTIME),
            ("cases.h", cases.as_str()),
            ("plugin.toml", soulshale_abi::conformance::MANIFEST),
        ] {
            let path = folder.join(name);
            if check {
                if std::fs::read_to_string(&path).ok().as_deref() != Some(text) {
                    eprintln!("{} is out of date: run scripts/bindgen.sh", path.display());
                    stale = true;
                }
            } else {
                std::fs::create_dir_all(&folder).expect("create the conformance folder");
                std::fs::write(&path, text).expect("write the conformance plugin");
            }
        }
    }
    for (class, text) in files {
        let path = dir.join(format!("{class}.java"));
        if check {
            if std::fs::read_to_string(&path).ok().as_deref() != Some(text.as_str()) {
                eprintln!("{} is out of date: run scripts/bindgen.sh", path.display());
                stale = true;
            }
        } else {
            std::fs::create_dir_all(&dir).expect("create output directory");
            std::fs::write(&path, text).expect("write binding");
        }
    }
    if stale {
        std::process::exit(1);
    }
}
