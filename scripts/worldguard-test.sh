#!/usr/bin/env bash
# Test that native plugins get WorldGuard's own answers from the server's protection contract
# (compat/worldguard): examples/worldguard asks WorldGuard with events and a native plugin asks the
# contract about the same players, for a player and for an operator (scripts/worldguard_test.py).
# Needs a C compiler, the host (SOULSHALE_BIN or SERVER_CMD, see host_server in env.sh), the load
# bot (LOADBOT_BIN) and EULA=true (you agree to the Minecraft EULA for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/worldguard-test.sh [--port <n>] [--no-build]
#   EULA=true LOADBOT_BIN=<loadbot> scripts/worldguard-test.sh --paper   WorldGuard's answers on Paper
# Exits 1 when a check fails. The server's log is build/worldguard-test/server/server.log (with
# --paper build/worldguard-test-paper/server/server.log), so both can run at the same time.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
ARGS=()
OUT="$BUILD/worldguard-test"
BUILD_LAYER=1
for arg in "$@"; do
    case "$arg" in
        --no-build) BUILD_LAYER="" ;;
        --paper)
            fetch_paper_jar
            SERVER_CMD="$JAVA -jar $PAPER_JAR --nogui"
            ARGS+=(--paper)
            BUILD_LAYER=""
            OUT="$BUILD/worldguard-test-paper"
            ;;
        *) ARGS+=("$arg") ;;
    esac
done
host_server
if [[ -n "$BUILD_LAYER" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
# The WorldGuard the bridge is written against. Up to 7.0.21 it keeps a player's first bypass
# answer for as long as it is asked for (also on Paper), so /op gives none until later.
fetch_compat worldguard
IFS=: read -ra PLUGIN_JARS <<<"$CLASSPATH_COMPAT"
E="$ROOT/examples/worldguard"
rm -rf "$OUT"
mkdir -p "$OUT/native"
compile_java "$OUT/classes" "$CLASSPATH_LIBS" examples/worldguard/src
cp -r "$E/resources/." "$OUT/classes/"
"$JAR" --create --file "$OUT/WorldGuardAnswers.jar" -C "$OUT/classes" .
cc -std=c11 -Wall -Wextra -Werror -O1 -shared -fPIC -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/libprotection_asker.so" "$E/native/protection_asker.c" -lm
cp "$E/native/plugin.toml" "$OUT/native/"
exec python3 "$ROOT/scripts/worldguard_test.py" --server "$SERVER" --loadbot "$LOADBOT_BIN" "${PLUGIN_JARS[@]/#/--jar=}" \
    --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
