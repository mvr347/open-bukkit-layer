#!/usr/bin/env bash
# Full check: build everything, Rust tests, the layer's self test (generates every API
# implementation class and reads the example plugins, without a server), the self test of NMS mode
# (nms/test) and the example hosts in other languages (scripts/embedding.sh).
# The steps run in parallel as far as they need each other (scripts/env.sh: step). The build's
# steps (scripts/build.sh) are steps of the check, so the test classes compile as soon as the
# layer's classes are built, while the compat modules and examples still build. The compiled
# classes are kept in the cache under a hash of everything the compiler reads and reused while it
# is the same (compile_java with OPENBUKKIT_CLASS_CACHE).
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
export OPENBUKKIT_CLASS_CACHE="$CACHE/classes"
mkdir -p "$OPENBUKKIT_CLASS_CACHE"
# Classes nobody used for a day.
find "$OPENBUKKIT_CLASS_CACHE" -mindepth 1 -maxdepth 1 -mmin +1440 -exec rm -rf {} + 2>/dev/null || true
source "$ROOT/scripts/build.sh"
LOGS="$BUILD/logs/check"

# Mojang's classes with this module's shadow server, the layer's classes in a loader beside them
# (boot.TestLaunch). On the class path are only the boot packages, as in NMS mode.
nms_self_test() {
    local boot="$BUILD/classes/nms-boot" run="$BUILD/nms-self-test" package=org/openbukkit/nms api
    api="$(tr ':' '\n' <<<"$CLASSPATH_LIBS" | grep '/paper-api-')"
    rm -rf "$boot" "$run"
    mkdir -p "$boot/$package" "$run"
    cp -r "$BUILD/classes/nms/$package/boot" "$BUILD/classes/nms-test/$package/boot" "$boot/$package/"
    cd "$run"
    "$JAVA" --enable-native-access=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED \
        -cp "$boot:$CLASSPATH_LIBS" org.openbukkit.nms.boot.TestLaunch \
        "$BUILD/classes/bukkit:$BUILD/classes/jvm:$BUILD/classes/compat/protocollib:$ROOT/bukkit/resources/:$api" \
        "$BUILD/classes/nms:$BUILD/classes/nms-test:$CLASSPATH_MC"
}

step dist "$BUILD_STEPS" package_dist
step rust-tests "" cargo test --workspace
step test-classes "jvm nms bukkit plugin-apis" compile_java "$BUILD/classes/test" \
    "$BUILD/classes/jvm:$BUILD/classes/bukkit:$BUILD/classes/plugin-apis:$CLASSPATH_LIBS:$BUILD/classes/nms:$CLASSPATH_MC" bukkit/test
step self-test "test-classes dist" "$ROOT/scripts/self-test.sh" --no-build
step nms-test-classes "nms" compile_java "$BUILD/classes/nms-test" \
    "$BUILD/classes/nms:$CLASSPATH_LIBS:$CLASSPATH_MC" nms/test
step nms-self-test "nms-test-classes bukkit jvm compat-protocollib" nms_self_test
# The flags WorldGuard's answers to native plugins depend on.
fetch_compat worldguard
WORLDGUARD_CP="$BUILD/classes/compat/worldguard:$CLASSPATH_LIBS:$CLASSPATH_COMPAT"
step worldguard-test-classes "compat-worldguard" compile_java "$BUILD/classes/worldguard-test" "$WORLDGUARD_CP" compat/worldguard/test
step worldguard-test "worldguard-test-classes" "$JAVA" -cp "$BUILD/classes/worldguard-test:compat/worldguard/test:$WORLDGUARD_CP" \
    org.openbukkit.compat.worldguard.UseFlagsTest
# Hosts in other languages: bindings generated from the C header, every example host runs.
step embedding "" "$ROOT/scripts/embedding.sh"
run_steps
report_steps check
echo "check passed"
