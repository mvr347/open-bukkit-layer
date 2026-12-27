#!/usr/bin/env bash
# Test of the library for functions and events between plugins (plugin-apis/) on a running server:
# two Java plugins and a native one (examples/pluginapis) call each other on the main thread, on
# other threads and with later answers, while plugins are disabled, enabled and loaded anew
# (scripts/plugin_apis_test.py). With SOULSHALE_WASM, a checkout of
# https://github.com/hthoene/soulshale-wasm, plugins of all three kinds call each other too: a Rust
# plugin (examples/pluginapis/peer) runs as a native and as a WebAssembly plugin. Needs a C compiler, the host (SERVER_CMD, see host_server in
# env.sh) and EULA=true (you agree to the Minecraft EULA for the test server):
#   EULA=true SOULSHALE_BIN=<soulshale> [SOULSHALE_WASM=<soulshale-wasm>] \
#       scripts/plugin-apis-test.sh [--port <n>] [--no-build] [--costs]
#   EULA=true scripts/plugin-apis-test.sh --paper   the same plugins on Paper, which has none of it
# --costs also measures what a call costs, with a second WebAssembly plugin for calls between two of them. Exits 1 when a check fails. The server's log is build/plugin-apis-test/server/server.log (with
# --paper build/plugin-apis-test-paper/server/server.log), so both can run at the same time.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
export OPENBUKKIT_JVM_OPTIONS="${OPENBUKKIT_JVM_OPTIONS:-} -Dopenbukkit.abi.checks=true"
ARGS=()
OUT="$BUILD/plugin-apis-test"
BUILD_LAYER=1
for arg in "$@"; do
    case "$arg" in
        --no-build) BUILD_LAYER="" ;;
        --paper)
            fetch_paper_jar
            SERVER_CMD="$JAVA -jar $PAPER_JAR --nogui"
            ARGS+=(--paper)
            OUT="$BUILD/plugin-apis-test-paper"
            ;;
        *) ARGS+=("$arg") ;;
    esac
done
host_server
if [[ -n "$BUILD_LAYER" || ! -d "$BUILD/dist/plugins/openbukkit" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
E="$ROOT/examples/pluginapis"
rm -rf "$OUT"
mkdir -p "$OUT/native"
# Each plugin brings its own copy of the library along, as plugins of different authors do.
compile_java "$OUT/classes" "$CLASSPATH_LIBS:$BUILD/classes/plugin-apis" examples/pluginapis/src
for plugin in shop client; do
    "$JAR" --create --file "$OUT/$plugin.jar" -C "$OUT/classes" . -C "$BUILD/classes/plugin-apis" . \
        -C "$E/$plugin" plugin.yml
done
cc -std=c11 -D_POSIX_C_SOURCE=200809L -Wall -Wextra -Werror -O1 -shared -fPIC -pthread -I"$ROOT/embedding/include" \
    -DSOUL_TARGET="\"$(rustc -vV | sed -n 's/^host: //p')\"" -o "$OUT/native/libapis_native.so" "$E/native/apis_native.c"
cp "$E/native/plugin.toml" "$OUT/native/"
if [[ -n "${SOULSHALE_WASM:-}" && " ${ARGS[*]} " != *" --paper "* ]]; then
    WASM="$(realpath "$SOULSHALE_WASM")"
    if [[ -n "$BUILD_LAYER" || ! -d "$WASM/build/dist/plugins/wasm" ]]; then
        "$WASM/scripts/package.sh" >/dev/null
    fi
    # The peer is built with the SDK and the versions of that checkout.
    build_peer() { # <folder of its source> <folder for the plugins>
        sed -i -e "s|@SDK@|$(sed -n 's/^soulshale-plugin = //p' "$WASM/Cargo.toml")|" -e "s|@WASM@|$WASM|" "$1/Cargo.toml"
        cp "$WASM/Cargo.lock" "$WASM/rust-toolchain.toml" "$1/"
        (cd "$WASM" && cargo run -q --release --locked -p soulshale-wasm-pack -- \
            build "$1" -o "$2" -- --target-dir "$BUILD/apis-peer-target" >"$1/build.log" 2>&1) \
            || { cat "$1/build.log" >&2; exit 1; }
    }
    cp -r "$E/peer" "$OUT/peer"
    build_peer "$OUT/peer" "$OUT/kinds"
    if [[ " ${ARGS[*]} " == *" --costs "* ]]; then
        # A second WebAssembly plugin for the calls between two of them.
        cp -r "$E/peer" "$OUT/peer-2"
        sed -i -e 's|"apis-wasm\([":]\)|"apis-wasm-2\1|' "$OUT/peer-2/src/lib.rs" "$OUT/peer-2/wasm-plugin.toml"
        build_peer "$OUT/peer-2" "$OUT/kinds-2"
    fi
    ARGS+=(--wasm-layer "$WASM/build/dist/plugins/wasm")
fi
exec python3 "$ROOT/scripts/plugin_apis_test.py" --server "$SERVER" --layer "$BUILD/dist/plugins/openbukkit" --out "$OUT" "${ARGS[@]}"
