#!/usr/bin/env bash
# Test which attribute modifiers of a plugin an entity keeps: examples/attributes gives a player and
# mobs transient and permanent ones, which are listed after each world change, death, reload, unload,
# quit and restart (scripts/attributes_test.py). Needs the host (SOULSHALE_BIN or SERVER_CMD, see
# host_server in env.sh), the load bot (LOADBOT_BIN) and EULA=true (you agree to the Minecraft EULA
# for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/attributes-test.sh [--port <n>] [--no-build]
#   EULA=true LOADBOT_BIN=<loadbot> scripts/attributes-test.sh --paper   the same on Paper
# Exits 1 when a check fails. The server's logs are build/attributes-test/server/first.log and
# second.log (with --paper in build/attributes-test-paper), so both can run at the same time.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
ARGS=()
OUT="$BUILD/attributes-test"
BUILD_LAYER=1
for arg in "$@"; do
    case "$arg" in
        --no-build) BUILD_LAYER="" ;;
        --paper)
            fetch_paper_jar
            SERVER_CMD="$JAVA -jar $PAPER_JAR --nogui"
            ARGS+=(--paper)
            BUILD_LAYER=""
            OUT="$BUILD/attributes-test-paper"
            ;;
        *) ARGS+=("$arg") ;;
    esac
done
host_server
if [[ -n "$BUILD_LAYER" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
rm -rf "$OUT"
mkdir -p "$OUT"
compile_java "$OUT/classes" "$CLASSPATH_LIBS" examples/attributes/src
cp -r "$ROOT/examples/attributes/resources/." "$OUT/classes/"
"$JAR" --create --file "$OUT/AttributeAnswers.jar" -C "$OUT/classes" .
exec python3 "$ROOT/scripts/attributes_test.py" --server "$SERVER" --loadbot "$LOADBOT_BIN" \
    --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
