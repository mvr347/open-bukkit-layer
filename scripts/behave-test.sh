#!/usr/bin/env bash
# Behaviour comparison with real Paper: the same scenarios, API calls and seeded random calls on
# Paper and on Soulshale with this layer, every event, return value and state compared
# (scripts/behave_test.py, scenarios in scripts/behave_scenarios.py, measurement plugin in
# examples/behave), then seeded connected stories (scripts/behave_scenarios.py, stories) and a save,
# stop and start of both servers. Report in build/behave-test/report.md and report.json; the API
# methods the run invoked on Soulshale in covered.txt (scripts/api-coverage.sh --audit).
# Inside every synchronous event, the measurement plugin's probe reads the event's objects and
# writes them back without effect (examples/behave Probe.java), and the log guard
# (scripts/thread_guard.py) takes the calls rejected for their owner and the listeners that threw
# from Soulshale's log; the report lists the event classes the run fired.
# A difference that scripts/behave-known.txt does not register fails the run (exit 1).
# Needs a Soulshale server binary, its load bot (tools/loadbot) and SOULSHALE_EULA=true (you agree
# to the Minecraft EULA for the test servers):
#   SOULSHALE_EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/behave-test.sh [options]
# Options: --only <scenario,...> (only these, * for any part: hand-* is every case of scripts/hand_items.py), --only-fuzz <seed> (only this random seed),
# --no-scenarios (only the API battery and the random calls),
# --seed <first seed> (default 1), --seeds <count> (default 6), --calls <per seed> (default 400),
# --stories <count> (default 6, seeded by --seed), --story-length <links> (default 6),
# --no-restart, --known <registry file>,
# --jobs <n> (default 1: this many pairs of servers share the scenarios; about 2 GiB of memory each),
# --port <first port> (default 30880, uses two per job), --no-build.
# Exits 1 when a server of either side does not start or its bots do not join, or when a
# difference is not registered.
# Paper is the build of nms/paper.txt (the Minecraft version the load bot speaks; its API may be
# newer than the layer's), downloaded at test time into the cache. SOULSHALE_TEST_PRELOAD, if set,
# becomes LD_PRELOAD of the test servers and bots only (for example a library that blocks
# connections to other hosts).
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
: "${SOULSHALE_BIN:?set SOULSHALE_BIN to the soulshale server binary}"
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
for bin in "$SOULSHALE_BIN" "$LOADBOT_BIN"; do [[ -x "$bin" ]] || { echo "binary not found or not executable: $bin" >&2; exit 1; }; done
[[ "${SOULSHALE_EULA:-}" == true ]] || { echo "set SOULSHALE_EULA=true to agree to the Minecraft EULA for the test servers" >&2; exit 1; }
export SOULSHALE_EULA
# The layer's ABI checks (org.openbukkit.jvm.Native.CHECKS) on the test server.
export OPENBUKKIT_JVM_OPTIONS="${OPENBUKKIT_JVM_OPTIONS:-} -Dopenbukkit.abi.checks=true"
ARGS=()
BUILD_LAYER=1
for a in "$@"; do
    if [[ "$a" == --no-build ]]; then BUILD_LAYER=""; else ARGS+=("$a"); fi
done
if [[ -n "$BUILD_LAYER" || ! -d "$BUILD/dist/plugins/openbukkit" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
fetch_minecraft
# Every event class of the API as a class literal in the plugin's jar: the layer subscribes to the
# server events of the classes it finds in plugin jars at load.
GEN="$BUILD/behave-gen/org/openbukkit/examples/behave"
rm -rf "$BUILD/behave-gen"
mkdir -p "$GEN"
API_JAR="$(tr ':' '\n' <<<"$CLASSPATH_LIBS" | grep '/paper-api-')"
{
    echo "package org.openbukkit.examples.behave;"
    echo "final class AllEvents {"
    echo "    static final Class<?>[] ALL = {"
    "$JAR" --list --file "$API_JAR" | grep -E 'Event\.class$' | grep -v '\$' | sort | sed 's/\.class$//; s#/#.#g; s/^/        /; s/$/.class,/'
    echo "    };"
    echo "    private AllEvents() {"
    echo "    }"
    echo "}"
} >"$GEN/AllEvents.java"
compile_java "$BUILD/classes/behave" "$CLASSPATH_LIBS" examples/behave/src "$BUILD/behave-gen"
cp -r examples/behave/resources/. "$BUILD/classes/behave/"
"$JAR" --create --file "$BUILD/OpenBukkitBehave.jar" -C "$BUILD/classes/behave" .
fetch_paper_jar
exec python3 "$ROOT/scripts/behave_test.py" \
    --server "$(realpath "$SOULSHALE_BIN")" --loadbot "$(realpath "$LOADBOT_BIN")" --layer "$BUILD/dist/plugins/openbukkit" \
    --probe "$BUILD/OpenBukkitBehave.jar" --paper "$PAPER_JAR" --paper-version "$PAPER_VERSION" --java-home "$JAVA_HOME" \
    --out "$BUILD/behave-test" --cache "$CACHE" --preload "${SOULSHALE_TEST_PRELOAD:-}" \
    --mojang "$PAPER_VERSION" "$(find "$CACHE/minecraft/$(grep -v '^#' nms/minecraft.txt | cut -d' ' -f3)" -maxdepth 1 -name server.jar)" \
    "${ARGS[@]}"
