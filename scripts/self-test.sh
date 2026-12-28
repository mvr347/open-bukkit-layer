#!/usr/bin/env bash
# The layer's self test alone, on the layer scripts/build.sh built (scripts/check.sh runs it too):
#   scripts/self-test.sh [--no-build]
# --no-build takes the test classes that are there. The JVM options are the ones of the server's JVM
# (openbukkit-jvm/src/lib.rs) that the tested code needs.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
fetch_libraries
fetch_minecraft
LAYER="$BUILD/classes/jvm:$BUILD/classes/bukkit:$BUILD/classes/plugin-apis:$CLASSPATH_LIBS"
if [[ "${1:-}" != --no-build ]]; then
    compile_java "$BUILD/classes/test" "$LAYER:$BUILD/classes/nms:$CLASSPATH_MC" bukkit/test
fi
# Without Mojang's classes on the class path: the layer must not need them without NMS mode. The
# legacy material test reads Mojang's jars in a loader of its own (the second argument).
RUN=("$JAVA" --enable-native-access=ALL-UNNAMED
    --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED
    -Dopenbukkit.abi.checks=true -cp "$BUILD/classes/test:$LAYER")
# With small hosts of their own, so in JVMs of their own.
"${RUN[@]}" org.openbukkit.SelfTestProtection
"${RUN[@]}" org.openbukkit.SelfTestPrograms
"${RUN[@]}" org.openbukkit.SelfTestDirectReads
"${RUN[@]}" org.openbukkit.SelfTestChat
exec "${RUN[@]}" org.openbukkit.SelfTest "$BUILD/dist/plugins" "$CLASSPATH_MC"
