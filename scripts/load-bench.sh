#!/usr/bin/env bash
# Plugin load test (scripts/load_bench.py): WorldEdit, LuckPerms, EssentialsX and PlotSquared (jars
# pinned in scripts/plugins.lock.json) under 100 walking, chatting load bots, first on Paper (the
# build of nms/paper.txt) and then on a host with this layer, on the same machine: tick times
# (/tick query), CPU and RSS of the server, and VBench's single calls on the loaded server.
# Report in build/load-bench/report.md and report.json; exits 1 when a side does not run or a
# --gate fails.
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/load-bench.sh [options]
# Options (see scripts/load_bench.py --help): --bots <n>, --hold <s>, --plugins <a,b>, --sides
# <paper,soulshale>, --port <first port> (default 30900, uses 3), --gate '<VBench call>=<max ratio>'
# (repeatable; on the median of each side's VBench runs; the gates of load_bench.py's PAPER_GATES are
# checked whenever Soulshale ran and fail without Paper's side), --vbench-runs <n> (default 3), --no-build.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
host_server
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
ARGS=()
BUILD_LAYER=1
for a in "$@"; do
    if [[ "$a" == --no-build ]]; then BUILD_LAYER=""; else ARGS+=("$a"); fi
done
if [[ -n "$BUILD_LAYER" || ! -d "$BUILD/dist/plugins/openbukkit" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
compile_java "$BUILD/classes/probe" "$CLASSPATH_LIBS" examples/probe/src
cp -r examples/probe/resources/. "$BUILD/classes/probe/"
"$JAR" --create --file "$BUILD/OpenBukkitProbe.jar" -C "$BUILD/classes/probe" .
fetch_paper_jar
exec python3 "$ROOT/scripts/load_bench.py" --server "$SERVER" --loadbot "$(realpath "$LOADBOT_BIN")" \
    --layer "$BUILD/dist/plugins/openbukkit" --probe "$BUILD/OpenBukkitProbe.jar" --vbench-jar "$BUILD/dist/plugins/VBench.jar" \
    --paper "$PAPER_JAR" --paper-version "$PAPER_VERSION" --java-home "$JAVA_HOME" \
    --out "$BUILD/load-bench" --cache "$CACHE" "${ARGS[@]}"
