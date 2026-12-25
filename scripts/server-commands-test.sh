#!/usr/bin/env bash
# Test that the layer's own command lines reach the server's commands while a native plugin has
# their names (tick, stop, ...): examples/servercommands calls the API methods behind them, with
# commands.bukkit-commands on and off, and off without the native plugin
# (scripts/server_commands_test.py). Needs a C compiler, the host (SOULSHALE_BIN or SERVER_CMD, see
# host_server in env.sh), the load bot (LOADBOT_BIN) and EULA=true (you agree to the Minecraft EULA
# for the test servers):
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/server-commands-test.sh [--port <n>] [--no-build]
# Exits 1 when a check fails. The logs are build/server-commands-test/<case>/server.log.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
host_server
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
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
E="$ROOT/examples/servercommands"
OUT="$BUILD/server-commands-test"
rm -rf "$OUT"
mkdir -p "$OUT/native"
compile_java "$OUT/classes" "$CLASSPATH_LIBS" examples/servercommands/src
cp -r "$E/resources/." "$OUT/classes/"
"$JAR" --create --file "$OUT/ServerCommands.jar" -C "$OUT/classes" .
cc -std=c11 -Wall -Wextra -Werror -O1 -shared -fPIC -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/libcommand_taker.so" "$E/native/command_taker.c"
cp "$E/native/plugin.toml" "$OUT/native/"
exec python3 "$ROOT/scripts/server_commands_test.py" --server "$SERVER" --loadbot "$LOADBOT_BIN" \
    --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
