#!/usr/bin/env python3
"""Fails on a downcall linked with ``Linker.Option.critical`` that scripts/critical-downcalls.txt
does not allow.

A thread inside a critical downcall makes no thread state transition: the JVM cannot reach a
safepoint until it returns. A routed read on a world may wait for the world's owner (the
handover), and the owner may need a safepoint meanwhile (a plugin's chunk generator): the server
hangs. So only functions that never wait and never call back into a plugin may be critical.

Checked: every Java source of the repository, the generated bindings included (their
``Native.link(..., true)`` calls name the function; ``bindgen --check`` keeps them current), and
the generator's ``CRITICAL`` list (so a new entry fails before the bindings are generated). A line
of the allowlist that nothing needs any more fails too.
"""
# SPDX-License-Identifier: Apache-2.0
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
ALLOWLIST = "scripts/critical-downcalls.txt"
BINDGEN = "openbukkit-jvm/src/bin/bindgen.rs"

OPTION = re.compile(r"\bOption\s*\.\s*critical\b|(?<![\w.])critical\s*\(\s*(?:true|false)\s*\)")
LINK = re.compile(r"\bNative\s*\.\s*link\s*\(")
LINK_CALL = re.compile(r"\bNative\s*\.\s*link\s*\(\s*[^,;]+,\s*\"([^\"]+)\"[^;]*,\s*(\w+)\s*\)\s*;")
CRITICAL = re.compile(r"const\s+CRITICAL\s*:\s*&\[&str\]\s*=\s*&\[(.*?)\];", re.S)

RULE = (
    "A critical downcall (Linker.Option.critical) holds up every JVM safepoint while it runs. A "
    "routed read on a world may wait for the world's owner, which may need a safepoint (a "
    "plugin's chunk generator): the server hangs. Link such a function normally. Only a function "
    "that never waits and never calls back into a plugin may be critical: add it with that reason "
    f"to {ALLOWLIST}."
)


def allowlist():
    allowed = {"function": {}, "file": {}}
    errors = []
    for n, raw in enumerate((ROOT / ALLOWLIST).read_text(encoding="utf-8").splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        head, _, reason = line.partition("|")
        parts = head.split()
        if len(parts) != 2 or parts[0] not in allowed or not reason.strip():
            errors.append(f"{ALLOWLIST}:{n}: expected '<function|file> <name> | <reason>': {line}")
            continue
        allowed[parts[0]][parts[1]] = n
    return allowed, errors


def java_files():
    out = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.java"],
        cwd=ROOT, check=True, capture_output=True, text=True,
    ).stdout
    return sorted(p for p in out.split("\0") if p and (ROOT / p).is_file())


def main():
    allowed, errors = allowlist()
    used = set()
    for path in java_files():
        text = (ROOT / path).read_text(encoding="utf-8", errors="replace")
        for m in OPTION.finditer(text):
            line = text.count("\n", 0, m.start()) + 1
            if path in allowed["file"]:
                used.add(("file", path))
            else:
                errors.append(f"{path}:{line}: Linker.Option.critical in a file {ALLOWLIST} does not allow")
        for m in LINK.finditer(text):
            line = text.count("\n", 0, m.start()) + 1
            call = LINK_CALL.match(text, m.start())
            if not call:
                errors.append(f"{path}:{line}: Native.link call this check cannot read (name and critical flag)")
                continue
            name, flag = call.groups()
            if flag == "false":
                continue
            if flag != "true":
                errors.append(f"{path}:{line}: Native.link({name}) with critical flag '{flag}': use a literal true or false")
            elif name in allowed["function"]:
                used.add(("function", name))
            else:
                errors.append(f"{path}:{line}: {name} is linked critical, {ALLOWLIST} does not allow it")
    gen = CRITICAL.search((ROOT / BINDGEN).read_text(encoding="utf-8"))
    if not gen:
        errors.append(f"{BINDGEN}: const CRITICAL not found (update this check)")
    else:
        for name in re.findall(r"\"([^\"]+)\"", gen.group(1)):
            if name in allowed["function"]:
                used.add(("function", name))
            else:
                errors.append(f"{BINDGEN}: CRITICAL has {name}, {ALLOWLIST} does not allow it")
    for kind, names in allowed.items():
        for name, n in names.items():
            if (kind, name) not in used:
                errors.append(f"{ALLOWLIST}:{n}: {kind} {name} is not linked critical any more: remove the line")
    if errors:
        print("\n".join(errors))
        print(RULE)
        return 1
    print(f"critical downcalls: {len(used)} allowed uses, none other")
    return 0


if __name__ == "__main__":
    sys.exit(main())
