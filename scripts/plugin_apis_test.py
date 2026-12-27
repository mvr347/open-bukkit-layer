# SPDX-License-Identifier: Apache-2.0
"""Runs the test plugins of examples/pluginapis on a server (scripts/plugin-apis-test.sh).

The plugins log "ok: <what>" and "FAILED: <what>" for each check, and "done: <phase>" at the end of a
phase, which a console command starts. The run fails on a failed check, on a phase that does not end
(a hang), on a line of the native plugin that is missing and on an error in the log no check expects.
With a WebAssembly plugin (--wasm-layer) every order the plugins gave each other is looked up at the end:
none may have run twice, and none whose caller was told that it did not run.
"""

import argparse
import collections
import glob
import os
import re
import shutil
import sys
import time

import plugin_test as pt

# What each phase does: the console commands and the phase of ApisClient's command.
PHASES = [
    ([], "run"),
    (["soulshale plugins disable ApisShop"], "gone"),
    (["soulshale plugins enable ApisShop"], "back"),
    (["soulshale plugins reload ApisShop"], "back"),
    (["soulshale plugins reload"], "run"),
    (["soulshale plugins disable apis-native"], "nonative"),
]
# Log lines of a phase besides those of the Java plugins, awaited before the next one.
NATIVE = [r"\[apis-native\] thread: status 0, [1-9]", r"\[apis-native\] later: status 0, [1-9]",
          r"\[apis-native\] heard apisshop:sold: status 0, [1-9]"]
WAITING = r"ok: the waiting thread of a disabled plugin goes on: .*disabled before the answer came"
# The same for plugins of all three kinds: the console commands, what the server says then, the phase.
GRANTS = [f"wasm grant apis-wasm plugins.call.{plugin}" for plugin in ("apisshop", "apis-rust")]
WASM_READY = r"\[wasm\] Apis Wasm 1\.0\.0 is enabled"
# A native plugin has no reload of its own.
RUST_OFF, RUST_ON = "soulshale plugins disable apis-rust", "soulshale plugins enable apis-rust"
KINDS = [
    ([], None, "locked"),
    (GRANTS, None, "kinds"),
    (["wasm reload apis-wasm"], WASM_READY, "all"),
    (["soulshale plugins reload ApisShop"], "Enabling ApisShop", "all"),
    ([RUST_OFF], "Apis Rust is disabled", "off apis-rust"),
    ([RUST_ON], "Apis Rust is enabled", "all"),
    ([], None, "crash"),
    (["wasm reload apis-wasm"], WASM_READY, "all"),
]
# What goes away while the plugins give each other orders on every thread.
STORMS = [[("wasm reload apis-wasm", WASM_READY)],
          [(RUST_OFF, "Apis Rust is disabled"), (RUST_ON, "Apis Rust is enabled")],
          [("soulshale plugins reload ApisShop", "Loaded and enabled ApisShop")], []]
# Calls whose answers come later, by the plugin that asked and the one that answered.
LATER = [(by, to) for by in ("apis-rust", "apis-wasm", "ApisShop") for to in ("apis-rust", "apis-wasm", "apisshop")
         if by != to and by.lower() != to]
RAN = {"OK", "OTHER", "FAILED"}
UNKNOWN = {"UNCLEAR"}
ERRORS = re.compile(r"\b(ERROR|SEVERE|panicked|watchdog)\b", re.IGNORECASE)
# The function that throws is logged with its trace.
EXPECTED = re.compile(r"The function boom of apisshop failed|the till is jammed|repeats of this error are counted"
                      r"|The function order of apisshop failed")
# The crashes of phase "crash", and what the server says of each.
CRASHES = {r"panic: panicked at src/lib\.rs": 4, "the till exploded": 4, "Plugin apis-rust panicked in a function": 1,
           "apis-wasm crashed and is disabled": 1}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--layer", required=True, help="the layer's plugin package")
    ap.add_argument("--out", required=True, help="the folder with the built plugins")
    ap.add_argument("--port", type=int, default=30870)
    ap.add_argument("--wasm-layer", help="the plugin package that runs WebAssembly plugins: tests all three kinds")
    ap.add_argument("--costs", action="store_true", help="measure what a call costs")
    ap.add_argument("--paper", action="store_true", help="the server is Paper")
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    plugins = os.path.join(work, "plugins")
    os.makedirs(plugins)
    for jar in ("shop.jar", "client.jar"):
        shutil.copy2(os.path.join(args.out, jar), plugins)
    if not args.paper:
        shutil.copytree(args.layer, os.path.join(plugins, "openbukkit"))
        shutil.copytree(os.path.join(args.out, "native"), os.path.join(plugins, "apis-native"))
    if args.wasm_layer:
        os.environ["SOULSHALE_PLUGINS__WASM__AUTO_SETUP"] = "false"
        shutil.copytree(args.wasm_layer, os.path.join(plugins, "wasm"))
        shutil.copy2(os.path.join(args.out, "kinds", "apis-rust.soul"), plugins)
        shutil.copy2(os.path.join(args.out, "kinds", "apis-wasm.wasm"), os.path.join(plugins, "wasm"))
        if args.costs:
            shutil.copy2(os.path.join(args.out, "kinds-2", "apis-wasm-2.wasm"), os.path.join(plugins, "wasm"))
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")

    problems = []
    server = pt.Server(args.server, work, args.port)
    try:
        if not server.wait_for(r"Done \(|For help, type", 300):
            sys.exit(f"the server did not start ({server.logpath})")
        if args.wasm_layer:
            problems += kinds(server, plugins, args.costs)
        for commands, phase in PHASES[:1] if args.paper else PHASES:
            before = len(server.text())
            for command in commands:
                server.send(command)
            if commands and not wait_until(lambda: settled(server.text()[before:], commands[0]), 60):
                problems.append(f"no answer to: {commands[0]}")
            server.send(f"apis {phase}")
            wanted = [rf"done: {phase}"]
            if phase == "run" and not args.paper:
                wanted += NATIVE
            if phase == "gone":
                wanted.append(WAITING)
            for pattern in wanted:
                if not wait_until(lambda p=pattern: re.search(p, server.text()[before:]), 60):
                    problems.append(f"phase {phase} {commands}: no line {pattern}")
    finally:
        server.stop()
    if server.proc.returncode != 0:
        problems.append(f"the server ended with {server.proc.returncode}")
    lines = server_lines(server)
    passed = 0
    if args.wasm_layer:
        for pattern, wanted in CRASHES.items():
            found = [line for line in lines if re.search(pattern, line)]
            if len(found) != wanted:
                problems.append(f"{len(found)} lines, not {wanted}: {pattern}")
            lines = [line for line in lines if line not in found]
    for line in lines:
        if "ok: " in line:
            passed += 1
        elif "FAILED:" in line or (ERRORS.search(line) and not EXPECTED.search(line)):
            problems.append(line)
    for problem in problems:
        print("FAIL", problem)
    print(f"{passed} checks passed, {len(problems)} problems; log {server.logpath}")
    sys.exit(1 if problems or passed == 0 else 0)


def kinds(server, plugins, costs):
    """Plugins of all three kinds call each other; the problems."""
    problems = []

    def expect(since, pattern, what, timeout=30):
        if not wait_until(lambda: re.search(pattern, server.text()[since:]), timeout):
            problems.append(f"{what}: no line {pattern}")

    for commands, answer, phase in KINDS:
        before = len(server.text())
        for command in commands:
            server.send(command)
        if answer:
            expect(before, answer, commands[0])
        server.send(f"apis {phase}")
        expect(before, f"done: {phase.split()[0]}", f"phase {phase} {commands}")
        if phase == "locked":
            for command in GRANTS:
                named = server.text()[before:].count(f"restricted. To allow it: /{command}\n")
                if named != 1:
                    problems.append(f"the console names /{command} {named} times, not once")
        if phase == "kinds":
            for by, to in LATER:
                expect(before, rf"\[{by}\] later {to}\.slow: .*{by.lower()}", f"a later answer of {to} to {by}")
    if costs:
        before = len(server.text())
        server.send("wasm grant apis-wasm plugins.call.apis-native")
        server.send("apis bench")
        expect(before, "done: bench", "costs", 300)
        for line in re.findall(r"cost .*", server.text()[before:]):
            print(line)
    for commands in STORMS:
        before = len(server.text())
        server.send("apis storm")
        expect(before, "done: storm", "storm")
        time.sleep(1)
        for command, answer in commands:
            asked = len(server.text())
            server.send(command)
            expect(asked, answer, command)
        expect(before, r"(?s)(a storm thread is done.*){2}", f"storm with {commands}")
        if commands != STORMS[0]:
            expect(before, r"\[apis-wasm\] the storm is over", f"storm with {commands}")
        if commands != STORMS[1]:
            expect(before, r"\[apis-rust\] the storm is over", f"storm with {commands}")
        time.sleep(1)
        before = len(server.text())
        server.send("apis all")
        expect(before, "done: all", f"after a storm with {commands}")
    return problems + orders(plugins)


def orders(plugins):
    """Compares what callers were told of their orders with the orders that ran."""
    ran, sent = collections.Counter(), []
    for path in glob.glob(os.path.join(plugins, "**", "ran.txt"), recursive=True):
        with open(path) as fh:
            ran.update(line.strip() for line in fh)
    for path in glob.glob(os.path.join(plugins, "**", "sent.txt"), recursive=True):
        with open(path) as fh:
            sent += [line.split() for line in fh]
    problems = [f"{order} ran {n} times" for order, n in ran.items() if n > 1 and " " not in order]
    ends = collections.Counter()
    for order, code, how in sent:
        code = code.replace("_", "").upper()
        ends[f"{how} {code}"] += 1
        if code not in UNKNOWN and (order in ran) != (code in RAN):
            problems.append(f"{order} {'ran' if order in ran else 'did not run'}, but its caller got {code} ({how})")
    print(f"{len(sent)} orders, {sum(ran.values())} ran: {dict(ends.most_common())}")
    if len(sent) < 1000 or not all(any(e.endswith(c) for e in ends) for c in ("OK", "BUSY", "NOTFOUND", "UNCLEAR")):
        problems.append(f"too few orders or outcomes: {dict(ends)}")
    return problems[:20]


def wait_until(done, timeout):
    end = time.time() + timeout
    while time.time() < end:
        if done():
            return True
        time.sleep(0.2)
    return False


def settled(text, command):
    """Whether the server's answer to a plugin command is in the log."""
    if command.endswith("disable ApisShop"):
        return "Disabling ApisShop" in text
    if command.endswith("disable apis-native"):
        return re.search(r"apis-native|Apis Native", text)
    if command.endswith("plugins reload"):
        return "Enabling ApisClient" in text and "Enabling ApisShop" in text
    return "Enabling ApisShop" in text


def server_lines(server):
    with open(server.logpath, errors="replace") as fh:
        return [line.rstrip() for line in fh]


if __name__ == "__main__":
    main()
