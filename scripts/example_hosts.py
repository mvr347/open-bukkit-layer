#!/usr/bin/env python3
"""Fails when an example host (embedding/) neither offers a function of the interface nor has it in
its declaration list, or offers one the list names: scripts/embedding.sh finds the same by running
the hosts, this check reads their sources.

The functions are those of the conformance plugin (embedding/conformance/cases.h, kept current by
``bindgen --check``); what a host offers are the table slots its example fills.
"""
# SPDX-License-Identifier: Apache-2.0
import pathlib
import re
import sys

EMBEDDING = pathlib.Path(__file__).resolve().parent.parent / "embedding"
CASES = "conformance/cases.h"
LIST = "examples-declared.txt"

INTERFACES = re.compile(r"\bconf_interfaces\[\]\s*=\s*\{\n(.*?)\n\};", re.S)
FUNCTION = re.compile(r"\{(\d+), \"(\w+)\", offsetof\((\w+), \w+\)")

# Host -> its example, its declaration lists, and how the example fills a slot: (table, slot).
HOSTS = {
    "Go": ("go/example/tables.c", [LIST], r"\bstatic (?P<table>Soul\w+) (?P<var>\w+);", r"\b{var}\.(\w+)\s*=(?!=)"),
    "C#": ("csharp/Example/Program.cs", [LIST], r"\bvar (?P<var>\w+) = host\.Table<(?P<table>Soul\w+)>", r"\b{var}->(\w+)\s*=(?!=)"),
    "Python": ("python/example.py", [LIST], r"\bcallback\(\s*\"(Soul\w+)\",\s*\"(\w+)\"", None),
    "TypeScript": ("typescript/example.ts", [LIST, "typescript/declared.txt"], r"\bcallback\(\s*'(Soul\w+?)_(\w+)Fn'", None),
    "Java": ("java/src/org/openbukkit/embed/Example.java", [LIST], r"\b(Soul\w+)\.(\w+)\.allocate\(", None),
}


def read(path):
    return (EMBEDDING / path).read_text(encoding="utf-8")


def functions():
    """(table type, function) -> its name in the lists."""
    cases = read(CASES)
    table = INTERFACES.search(cases)
    names = re.findall(r"^\s*\{\"([\w.]+)\"", table.group(1), re.M) if table else []
    found = {(m[3], m[2]): (names[int(m[1])], m[2]) for m in FUNCTION.finditer(cases)} if names else {}
    if not found:
        sys.exit(f"embedding/{CASES}: no functions found (update scripts/example_hosts.py)")
    return found


def slots(source, pattern, assignment):
    if assignment is None:
        return set(re.findall(pattern, source))
    return {
        (m["table"], slot)
        for m in re.finditer(pattern, source)
        for slot in re.findall(assignment.format(var=m["var"]), source)
    }


def main():
    known = functions()
    errors, missing = [], {}
    for host, (example, lists, pattern, assignment) in HOSTS.items():
        declared = {line.partition("#")[0].strip() for path in lists for line in read(path).splitlines()}
        offered = slots(read(example), pattern, assignment) & known.keys()
        if not offered:
            errors.append(f"embedding/{example}: no offered function found (update scripts/example_hosts.py)")
            continue
        for key, (interface, function) in known.items():
            name = f"{interface}.{function}"
            listed = name in declared or f"{interface}.*" in declared
            if key in offered and listed:
                errors.append(f"embedding/{example}: offers {name}, which embedding/{LIST} names as not offered: "
                              "remove its line there")
            elif key not in offered and not listed:
                missing.setdefault(name, []).append(host)
    for name, hosts in missing.items():
        errors.append(f"{name}: not offered by the example hosts ({', '.join(hosts)}) and not declared: "
                      f"add the line '{name}' to embedding/{LIST}")
    if errors:
        print("\n".join(errors))
        return 1
    print(f"example hosts: {len(known)} functions, each offered or declared")
    return 0


if __name__ == "__main__":
    sys.exit(main())
