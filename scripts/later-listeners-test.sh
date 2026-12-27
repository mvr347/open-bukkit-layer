#!/usr/bin/env bash
# Test that listeners read what a native plugin's handlers before them set, and the other way round:
# the drops of a block and of a player (nothing doubled or lost, also cancelled or taken whole) and
# the messages of a join, leave and death (examples/laterlisteners, scripts/later_listeners_test.py).
# Needs a C compiler, the host (SOULSHALE_BIN or SERVER_CMD, see host_server in env.sh), the load
# bot (LOADBOT_BIN) and EULA=true (you agree to the Minecraft EULA for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/later-listeners-test.sh [--port <n>] [--no-build]
# Exits 1 when a check fails. The log is build/later-listeners-test/run/server.log.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
host_server
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
ARGS=()
BUILD_LAYER=1
for arg in "$@"; do
    case "$arg" in
        --no-build) BUILD_LAYER="" ;;
        *) ARGS+=("$arg") ;;
    esac
done
if [[ -n "$BUILD_LAYER" || ! -d "$BUILD/dist/plugins/openbukkit" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
E="$ROOT/examples/laterlisteners"
OUT="$BUILD/later-listeners-test"
rm -rf "$OUT"
mkdir -p "$OUT/native"
compile_java "$OUT/classes" "$CLASSPATH_LIBS" examples/laterlisteners/src
cp -r "$E/resources/." "$OUT/classes/"
"$JAR" --create --file "$OUT/LaterListeners.jar" -C "$OUT/classes" .
cc -std=c11 -Wall -Wextra -Werror -O1 -shared -fPIC -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/liblater_native.so" "$E/native/later_native.c"
cp "$E/native/plugin.toml" "$OUT/native/"
exec python3 "$ROOT/scripts/later_listeners_test.py" --server "$SERVER" --loadbot "$LOADBOT_BIN" \
    --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
