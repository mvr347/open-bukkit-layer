# SPDX-License-Identifier: Apache-2.0
"""Runs the host conformance plugin on a server (scripts/conformance-test.sh).

One server folder with the plugin in plugins/host-conformance/: the server starts, the plugin runs
its cases in load and enable and in two tasks, writes "tasks finished" into its report, the server
is stopped (its disable writes the summary and the verdict). The report's last line is the verdict;
the run exits 1 unless it is "verdict: pass".
"""

import argparse
import os
import re
import shutil
import sys
import time

import plugin_test as pt


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--plugin", required=True, help="the built conformance plugin library")
    ap.add_argument("--manifest", required=True, help="its plugin.toml")
    ap.add_argument("--out", required=True)
    ap.add_argument("--declared", default="", help="the host's declaration file(s), separated like PATH")
    ap.add_argument("--port", type=int, default=30860)
    ap.add_argument("--timeout", type=int, default=600, help="seconds until the cases ran")
    args = ap.parse_args()
    pt.run_gate()
    work = os.path.join(args.out, "server")
    package = os.path.join(work, "plugins", "host-conformance")
    os.makedirs(package)
    shutil.copy2(args.plugin, package)
    shutil.copy2(args.manifest, package)
    with open(os.path.join(work, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port))
    with open(os.path.join(work, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    report = os.path.abspath(os.path.join(args.out, "conformance-report.txt"))
    os.environ["SOULSHALE_CONFORMANCE_OUT"] = report
    os.environ["SOULSHALE_CONFORMANCE_DECLARED"] = os.pathsep.join(
        os.path.abspath(p) for p in args.declared.split(os.pathsep) if p)

    def text():
        try:
            with open(report, errors="replace") as fh:
                return fh.read()
        except OSError:
            return ""

    server = pt.Server(args.server, work, args.port)
    try:
        end = time.time() + args.timeout
        while time.time() < end and server.proc.poll() is None:
            t = text()
            if "tasks finished" in t or "verdict:" in t:
                break
            time.sleep(1)
    finally:
        server.stop()
    t = text()
    lines = t.splitlines()
    for line in lines:
        if line.startswith(("FAIL ", "note: ", "declared: ", "tier ", "conformance: ")):
            print(line)
    verdicts = [l for l in lines if l.startswith("verdict:")]
    if not verdicts:
        sys.exit(f"no verdict: the plugin did not finish (server log {server.logpath}, report {report})")
    print(verdicts[-1])
    print(f"report: {report}")
    sys.exit(0 if verdicts[-1] == "verdict: pass" else 1)


if __name__ == "__main__":
    main()
