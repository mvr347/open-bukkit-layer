#!/usr/bin/env bash
# Test that Java plugins find the worlds other plugins and the configuration create, with the world
# events: a native plugin creates and unloads worlds (examples/otherworlds) while the server runs,
# the layer is loaded anew, an unloading is cancelled, and worlds that share a name keep theirs over
# restarts in other orders (scripts/other_worlds_test.py). Needs a C
# compiler, the host (SOULSHALE_BIN or SERVER_CMD, see host_server in env.sh) and EULA=true (you
# agree to the Minecraft EULA for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> scripts/other-worlds-test.sh [--port <n>] [--no-build]
# Exits 1 when a check fails. The server's logs are build/other-worlds-test/server-<start>.log.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
host_server
export OPENBUKKIT_JVM_OPTIONS="${OPENBUKKIT_JVM_OPTIONS:-} -Dopenbukkit.abi.checks=true"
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
E="$ROOT/examples/otherworlds"
OUT="$BUILD/other-worlds-test"
rm -rf "$OUT"
mkdir -p "$OUT/native"
compile_java "$OUT/classes" "$CLASSPATH_LIBS" examples/otherworlds/src
cp -r "$E/resources/." "$OUT/classes/"
"$JAR" --create --file "$OUT/OtherWorlds.jar" -C "$OUT/classes" .
cc -std=c11 -Wall -Wextra -Werror -O1 -shared -fPIC -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/libworld_maker.so" "$E/native/world_maker.c"
cp "$E/native/plugin.toml" "$OUT/native/"
exec python3 "$ROOT/scripts/other_worlds_test.py" --server "$SERVER" --layer "$BUILD/dist/plugins/openbukkit" \
    --out "$OUT" "${ARGS[@]}"
