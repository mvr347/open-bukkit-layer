#!/usr/bin/env bash
# Scenario test: the core features of the most used plugins, the same scripted steps on Paper (the
# build of nms/paper.txt: the Minecraft version the load bot speaks) and on a host with this layer,
# and what players and admins see compared (scripts/scenarios.py, scripts/scenario_test.py).
# Report in build/scenario-test/report.md and report.json (with --older-host <version> in
# build/scenario-test-older-<version>/).
# Needs the host (SERVER_CMD, see host_server in env.sh; docs/hosting.md says what it must do), the
# load bot (tools/loadbot in the Soulshale repository, with --log-chat) and EULA=true (you agree to
# the Minecraft EULA for the test servers):
#   EULA=true SERVER_CMD=<command> LOADBOT_BIN=<loadbot> scripts/scenario-test.sh [options]
#   EULA=true SOULSHALE_BIN=<soulshale> LOADBOT_BIN=<loadbot> scripts/scenario-test.sh [options]
# Options: --only <scenario,...>, --ready <regex> (the host's log line once it runs), --jobs <n> (scenarios at the same time, two servers each,
# default 3), --port <first port> (default 30900; uses up to 2 + 2 * jobs ports), --no-build,
# --suite (the fixed set of scripts/scenarios.py SUITE with the jars pinned in
# scripts/plugins.lock.json only, checksums verified; exits 1 unless every scenario passes or,
# where its scenario names a reference_gap, passes on Soulshale alone, or is unsupported by its
# plugin on both servers; scenarios with such a marker are re-tested with the newest Paper build
# and plugin versions, and the run fails once the marker no longer holds there),
# --flows (the release gate: scenarios.py FLOWS with the pinned jars; exits 1 on a difference, a
# refused plugin call, a long wait, the watchdog, a crash or a GrimAC flag only on Soulshale unless
# scripts/flows-known.txt registers it), --pin (renews scripts/plugins.lock.json, see scripts/plugin_lock.py), --older-host <version> (the
# layer sees a simulated host of that older Minecraft version, scripts/older-host/<version>.txt:
# its version, fewer registry entries, blocks, items and data components, older ABI minors).
# Exits 1 when a server of either side does not start or its bots do not join (status broken).
# Paper and the plugin jars are downloaded at test time into the cache, never into the repository.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
host_server
: "${LOADBOT_BIN:?set LOADBOT_BIN to the loadbot binary of the Soulshale repository}"
# The layer's ABI checks (org.openbukkit.jvm.Native.CHECKS) on the test server, its wait guard
# among them.
export OPENBUKKIT_JVM_OPTIONS="${OPENBUKKIT_JVM_OPTIONS:-} -Dopenbukkit.abi.checks=true"
ARGS=()
BUILD_LAYER=1
OLDER_HOST=""
while (($# > 0)); do
    case "$1" in
        --no-build) BUILD_LAYER="" ;;
        --older-host) OLDER_HOST="$2"; shift ;;
        *) ARGS+=("$1") ;;
    esac
    shift
done
if [[ -n "$OLDER_HOST" ]]; then
    older_host_profile "$OLDER_HOST"
    export OPENBUKKIT_OLDER_HOST="$OLDER_HOST_PROFILE"
fi
if [[ -n "$BUILD_LAYER" || ! -d "$BUILD/dist/plugins/openbukkit" ]]; then
    "$ROOT/scripts/build.sh" >/dev/null
fi
fetch_libraries
compile_java "$BUILD/classes/probe" "$CLASSPATH_LIBS" examples/probe/src
cp -r examples/probe/resources/. "$BUILD/classes/probe/"
"$JAR" --create --file "$BUILD/OpenBukkitProbe.jar" -C "$BUILD/classes/probe" .
# The local test plugins scenarios name as "local:<example>".
compile_java "$BUILD/classes/registries" "$CLASSPATH_LIBS" examples/registries/src
cp -r examples/registries/resources/. "$BUILD/classes/registries/"
mkdir -p "$BUILD/local-plugins"
"$JAR" --create --file "$BUILD/local-plugins/registries.jar" -C "$BUILD/classes/registries" .
compile_java "$BUILD/classes/packets" "$CLASSPATH_LIBS:$BUILD/classes/compat/protocollib" examples/packets/src
cp -r examples/packets/resources/. "$BUILD/classes/packets/"
"$JAR" --create --file "$BUILD/local-plugins/packets.jar" -C "$BUILD/classes/packets" .
compile_java "$BUILD/classes/reentrancy" "$CLASSPATH_LIBS" examples/reentrancy/src
cp -r examples/reentrancy/resources/. "$BUILD/classes/reentrancy/"
"$JAR" --create --file "$BUILD/local-plugins/reentrancy.jar" -C "$BUILD/classes/reentrancy" .
compile_java "$BUILD/classes/containers" "$CLASSPATH_LIBS" examples/containers/src
cp -r examples/containers/resources/. "$BUILD/classes/containers/"
"$JAR" --create --file "$BUILD/local-plugins/containers.jar" -C "$BUILD/classes/containers" .
compile_java "$BUILD/classes/clientviews" "$CLASSPATH_LIBS" examples/clientviews/src
cp -r examples/clientviews/resources/. "$BUILD/classes/clientviews/"
"$JAR" --create --file "$BUILD/local-plugins/clientviews.jar" -C "$BUILD/classes/clientviews" .
compile_java "$BUILD/classes/connectpacks" "$CLASSPATH_LIBS" examples/connectpacks/src
cp -r examples/connectpacks/resources/. "$BUILD/classes/connectpacks/"
"$JAR" --create --file "$BUILD/local-plugins/connectpacks.jar" -C "$BUILD/classes/connectpacks" .
compile_java "$BUILD/classes/serverapi" "$CLASSPATH_LIBS" examples/serverapi/src
cp -r examples/serverapi/resources/. "$BUILD/classes/serverapi/"
"$JAR" --create --file "$BUILD/local-plugins/serverapi.jar" -C "$BUILD/classes/serverapi" .
# Links Paper's internals (CraftBukkit's event factory, CraftContainer) and Mojang's classes like
# plugins built against Paper's server: compiled against the layer's CraftBukkit classes.
fetch_minecraft
compile_java "$BUILD/classes/internals" "$CLASSPATH_LIBS:$CLASSPATH_MC:$BUILD/classes/bukkit" \
    examples/internals/src examples/internals/stubs
rm -r "$BUILD/classes/internals/org/bukkit"
cp -r examples/internals/resources/. "$BUILD/classes/internals/"
"$JAR" --create --file "$BUILD/local-plugins/internals.jar" -C "$BUILD/classes/internals" .
fetch_compat voicechat
compile_java "$BUILD/classes/voicemute" "$CLASSPATH_LIBS:$CLASSPATH_COMPAT:$BUILD/classes/jvm" examples/voicemute/src
cp -r examples/voicemute/resources/. "$BUILD/classes/voicemute/"
"$JAR" --create --file "$BUILD/local-plugins/voicemute.jar" -C "$BUILD/classes/voicemute" .
fetch_paper_jar
CATALOGUE="$BUILD/plugin-test/catalogue.json"
exec python3 "$ROOT/scripts/scenario_test.py" --server "$SERVER" \
    --loadbot "$(realpath "$LOADBOT_BIN")" --layer "$BUILD/dist/plugins/openbukkit" --probe "$BUILD/OpenBukkitProbe.jar" --local "$BUILD/local-plugins" \
    --paper "$PAPER_JAR" --paper-version "$PAPER_VERSION" --paper-build "$PAPER_BUILD" --java-home "$JAVA_HOME" --catalogue "$CATALOGUE" \
    --out "$BUILD/scenario-test${OLDER_HOST:+-older-$OLDER_HOST}" --cache "$CACHE" "${ARGS[@]}"
