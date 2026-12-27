#!/usr/bin/env bash
# Test that WorldGuard answers native plugins for whole areas and CoreProtect records what they
# change in bulk (compat/worldguard, compat/coreprotect): a native plugin (examples/bulkedits) asks
# about boxes from several threads and edits boxes, CoreProtect rolls the edits back
# (scripts/bulk_edits_test.py).
# Needs a C compiler, the host (SOULSHALE_BIN or SERVER_CMD, see host_server in env.sh), the load
# bot (LOADBOT_BIN) and EULA=true (you agree to the Minecraft EULA for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/bulk-edits-test.sh [--port <n>] [--no-build]
# Exits 1 when a check fails. The server's log is build/bulk-edits-test/server/server.log.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
ARGS=()
OUT="$BUILD/bulk-edits-test"
BUILD_LAYER=1
for arg in "$@"; do
    case "$arg" in
        --no-build) BUILD_LAYER="" ;;
        *) ARGS+=("$arg") ;;
    esac
done
host_server
if [[ -n "$BUILD_LAYER" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
JARS=()
for name in worldguard coreprotect; do
    fetch_compat "$name"
    IFS=: read -ra PLUGIN_JARS <<<"$CLASSPATH_COMPAT"
    JARS+=("${PLUGIN_JARS[@]/#/--jar=}")
done
rm -rf "$OUT"
mkdir -p "$OUT/native"
cc -std=c11 -D_POSIX_C_SOURCE=200809L -Wall -Wextra -Werror -O1 -shared -fPIC -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/libbulk_editor.so" \
    "$ROOT/examples/bulkedits/native/bulk_editor.c" -lpthread
cp "$ROOT/examples/bulkedits/native/plugin.toml" "$OUT/native/"
exec python3 "$ROOT/scripts/bulk_edits_test.py" --server "$SERVER" --loadbot "$LOADBOT_BIN" "${JARS[@]}" \
    --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
