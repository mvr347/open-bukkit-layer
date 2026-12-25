#!/usr/bin/env bash
# Builds the layer. Output in build/dist/plugins/: bukkit/ (the Soulshale plugin package:
# plugin.toml, the library (libopenbukkit_jvm.so/.dylib, openbukkit_jvm.dll), openbukkit-jvm.jar, openbukkit.jar, nms.jar) and the example
# plugins HelloBukkit.jar, VBench.jar and WriteLoad.jar. Copy the contents into a server's plugins/ directory.
# Beside it, build/dist/openbukkit-plugin-apis-<version>.jar is the library for plugin authors (plugin-apis/).
# Sourced (scripts/check.sh), it only declares its steps (BUILD_STEPS: their names) and
# package_dist, so the check's own steps can start as soon as the classes they need are built.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

# The steps run in parallel as far as they need each other (scripts/env.sh: step).
LOGS="$BUILD/logs/build"
fetch_libraries
fetch_minecraft

build_bukkit() {
    compile_java "$BUILD/classes/bukkit" "$BUILD/classes/jvm:$BUILD/classes/nms:$CLASSPATH_LIBS:$CLASSPATH_MC" bukkit/src
    "$JAVA" scripts/StripBridges.java "$BUILD/classes/bukkit"
    cp -r bukkit/resources/. "$BUILD/classes/bukkit/"
    # The layer version for the server version string (VBuildInfo).
    sed -n 's/^version = "\(.*\)"/\1/p' package/plugin.toml > "$BUILD/classes/bukkit/org/openbukkit/layer-version"
    # The Minecraft version NMS mode is built for (NmsMode: off on a server of another version).
    grep -v '^#' nms/minecraft.txt | cut -d' ' -f1 > "$BUILD/classes/bukkit/org/openbukkit/nms-minecraft"
    # The compilations against the layer's classes are reused while only method bodies changed.
    if [[ -n "${OPENBUKKIT_CLASS_CACHE:-}" ]]; then
        api_key "$BUILD/classes/bukkit"
    fi
}
# build_compat <name> <compile class path> <bundled jars>
build_compat() {
    local name="$1" compat="compat/$1" bundle
    compile_java "$BUILD/classes/compat/$name" "$2" "$compat/src"
    # Methods that differ only in their return type (scripts/ReturnOverloads.java).
    if grep -rqF '$$' "$compat/src"; then
        "$JAVA" scripts/ReturnOverloads.java "$BUILD/classes/compat/$name"
    fi
    for bundle in $3; do
        (cd "$BUILD/classes/compat/$name" && "$JAR" --extract --file "$bundle" && rm -f META-INF/MANIFEST.MF)
    done
    if [[ -d "$compat/resources" ]]; then
        cp -r "$compat/resources/." "$BUILD/classes/compat/$name/"
    fi
}
# The library for plugin authors (plugin-apis/): for the Java release Paper plugins are commonly built
# for, not the layer's own.
build_plugin_apis() {
    JAVA_RELEASE=21 compile_java "$BUILD/classes/plugin-apis" "$CLASSPATH_LIBS" plugin-apis/src
    mkdir -p "$BUILD/classes/plugin-apis/META-INF/openbukkit-plugin-apis"
    cp plugin-apis/LICENSE "$BUILD/classes/plugin-apis/META-INF/openbukkit-plugin-apis/"
}
# build_example <name>
build_example() {
    compile_java "$BUILD/classes/$1" "$CLASSPATH_LIBS" "examples/$1/src"
    cp -r "examples/$1/resources/." "$BUILD/classes/$1/"
}

step library "" cargo build --release --locked -p openbukkit-jvm
step bindgen "library" cargo run --release --locked -q -p openbukkit-jvm --bin openbukkit-jvm-bindgen -- --check openbukkit-jvm/java/src
step jvm "" compile_java "$BUILD/classes/jvm" "" openbukkit-jvm/java/src
step nms "" compile_java "$BUILD/classes/nms" "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src
step bukkit "jvm nms" build_bukkit
for compat in compat/*/; do
    name="$(basename "$compat")"
    fetch_compat "$name"
    STUBS=""
    needs="jvm bukkit"
    if [[ -d "$compat/stubs" ]]; then
        # Compile-time stand-ins of types the plugin makes at run time (never in the jar).
        step "stubs-$name" "" compile_java "$BUILD/stubs/$name" "" "$compat/stubs"
        STUBS=":$BUILD/stubs/$name"
        needs="$needs stubs-$name"
    fi
    step "compat-$name" "$needs" build_compat "$name" \
        "$BUILD/classes/jvm:$BUILD/classes/bukkit:$CLASSPATH_LIBS:$CLASSPATH_COMPAT:$CLASSPATH_MC$STUBS" "$BUNDLE_COMPAT"
done
step plugin-apis "" build_plugin_apis
step hello "" build_example hello
step bench "" build_example bench
step writeload "" build_example writeload
BUILD_STEPS="${ORDER[*]}"

# Packs the built classes into build/dist/plugins (after every build step).
package_dist() {
    DIST="$BUILD/dist/plugins"
    rm -rf "$BUILD/dist"
    mkdir -p "$DIST/openbukkit"
    cp package/plugin.toml "$DIST/openbukkit/"
    case "$(uname -s)" in
        Darwin) LIBRARY=libopenbukkit_jvm.dylib ;;
        MINGW* | MSYS* | CYGWIN*) LIBRARY=openbukkit_jvm.dll ;;
        *) LIBRARY=libopenbukkit_jvm.so ;;
    esac
    cp "target/release/$LIBRARY" "$DIST/openbukkit/"
    pids=()
    "$JAR" --create --file "$DIST/openbukkit/openbukkit-jvm.jar" -C "$BUILD/classes/jvm" . &
    pids+=($!)
    "$JAR" --create --file "$DIST/openbukkit/openbukkit.jar" -C "$BUILD/classes/bukkit" . &
    pids+=($!)
    "$JAR" --create --file "$DIST/openbukkit/nms.jar" -C "$BUILD/classes/nms" . &
    pids+=($!)
    mkdir -p "$DIST/openbukkit/compat"
    for compat in "$BUILD"/classes/compat/*/; do
        "$JAR" --create --file "$DIST/openbukkit/compat/openbukkit-compat-$(basename "$compat").jar" -C "$compat" . &
        pids+=($!)
    done
    "$JAR" --create --file "$DIST/HelloBukkit.jar" -C "$BUILD/classes/hello" . &
    pids+=($!)
    "$JAR" --create --file "$DIST/VBench.jar" -C "$BUILD/classes/bench" . &
    pids+=($!)
    "$JAR" --create --file "$DIST/WriteLoad.jar" -C "$BUILD/classes/writeload" . &
    pids+=($!)
    # Not for a server: plugin authors put it into their plugins.
    "$JAR" --create --file "$BUILD/dist/openbukkit-plugin-apis-$(sed -n 's/^version = "\(.*\)"/\1/p' package/plugin.toml).jar" \
        -C "$BUILD/classes/plugin-apis" . &
    pids+=($!)
    for pid in "${pids[@]}"; do
        wait "$pid"
    done
    echo "built $DIST"
}
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    return 0
fi
run_steps
report_steps build
package_dist
