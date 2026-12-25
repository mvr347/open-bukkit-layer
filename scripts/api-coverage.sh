#!/usr/bin/env bash
# Measures the share of the Paper API that the layer implements (scripts/ApiCoverage.java):
# compiles the layer and writes build/api-coverage/coverage.md (per package) and methods.tsv
# (every counted method with its status: implemented, throws, missing).
# --check <classes dir>: only fails when a layer method serves an API method with another return
# type (the quick check; the classes are compiled already).
# --audit [<behave out dir>]: also the audit table of every public API method (ApiCoverage.java,
# class Audit) with the tests that reach it: the layer's self tests (bukkit/test), the example and
# probe plugins of the harnesses (examples/*) and the methods a behaviour comparison run called
# (covered.txt of scripts/behave-test.sh's out dir, default build/behave-test). The API is that of
# the Paper server the comparison runs (nms/paper.txt, its bundled paper-api jar), which may be
# newer than the one the layer compiles against. Writes docs/api-coverage.md and .tsv.
# Usage: scripts/api-coverage.sh [--no-compile | --check <classes dir> | --calls <scan dir> | --audit [<dir>]]
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
if [[ "${1:-}" != --calls || -z "${CLASSPATH_LIBS:-}" ]]; then
    fetch_libraries
fi
CLASSES="$BUILD/coverage/bukkit"
OUT="$BUILD/api-coverage"
CHECK=()
if [[ "${1:-}" == --check ]]; then
    CLASSES="$2"
    OUT="$BUILD/check/api-coverage"
    CHECK=(--check)
elif [[ "${1:-}" == --calls ]]; then
    CLASSES="$BUILD/classes/bukkit"
    OUT="$2"
    # Calls that behave as on Paper are told apart by Paper's own classes (ApiCoverage.java, PaperSide).
    [[ -n "${PAPER_SERVER_JAR:-}" ]] || { fetch_minecraft; fetch_paper; }
    CHECK=(--calls "$OUT" --paper "$PAPER_SERVER_JAR" --reviewed scripts/api-calls-reviewed.txt)
elif [[ "${1:-}" != --no-compile ]]; then
    fetch_minecraft
    compile_java "$BUILD/coverage/jvm" "" openbukkit-jvm/java/src
    compile_java "$BUILD/coverage/nms" "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src
    compile_java "$BUILD/coverage/plugin-apis" "$CLASSPATH_LIBS" plugin-apis/src
    compile_java "$BUILD/coverage/bukkit" "$BUILD/coverage/jvm:$BUILD/coverage/nms:$BUILD/coverage/plugin-apis:$CLASSPATH_LIBS:$CLASSPATH_MC" bukkit/src
fi
if [[ "${1:-}" == --audit ]]; then
    BEHAVE="${2:-$BUILD/behave-test}"
    # The self tests on their own (the layer's classes above are without them).
    compile_java "$BUILD/coverage/selftest" "$BUILD/coverage/jvm:$BUILD/coverage/nms:$BUILD/coverage/plugin-apis:$CLASSES:$CLASSPATH_LIBS:$CLASSPATH_MC" \
        bukkit/test
    EXAMPLE_SRC=()
    # Not the ones built against more than the API: internals (below), packets, pluginapis, voicemute.
    for d in examples/*/src; do
        case "$d" in
            examples/internals/src | examples/packets/src | examples/pluginapis/src | examples/voicemute/src) ;;
            *) EXAMPLE_SRC+=("$d") ;;
        esac
    done
    # The behave plugin's generated event list (scripts/behave-test.sh) is only class literals.
    mkdir -p "$BUILD/coverage/behave-gen/org/openbukkit/examples/behave"
    printf 'package org.openbukkit.examples.behave;\nfinal class AllEvents {\n    static final Class<?>[] ALL = {};\n}\n' \
        >"$BUILD/coverage/behave-gen/org/openbukkit/examples/behave/AllEvents.java"
    compile_java "$BUILD/coverage/examples" "$CLASSPATH_LIBS" "${EXAMPLE_SRC[@]}" "$BUILD/coverage/behave-gen"
    compile_java "$BUILD/coverage/examples-internals" "$CLASSPATH_LIBS:$CLASSPATH_MC:$CLASSES" examples/internals/src \
        examples/internals/stubs
    fetch_paper_jar
    rm -rf "$BUILD/coverage/paper-api"
    mkdir -p "$BUILD/coverage/paper-api"
    unzip -q -o -j "$PAPER_JAR" 'META-INF/libraries/io/papermc/paper/paper-api/*' -d "$BUILD/coverage/paper-api"
    AUDIT_API="$(ls "$BUILD"/coverage/paper-api/paper-api-*.jar)"
    CHECK=(--audit docs --tests "selftest=$BUILD/coverage/selftest" --tests "examples=$BUILD/coverage/examples"
        --tests "examples=$BUILD/coverage/examples-internals"
        --covered "behave=$BEHAVE/covered.txt")
fi
PAPER_API="${AUDIT_API:-$(tr ':' '\n' <<<"$CLASSPATH_LIBS" | grep '/paper-api-')}"
# Family bases: the layer makes their subclasses for every subinterface at run time (Impl.of).
"$JAVA" -cp "$CLASSPATH_LIBS" scripts/ApiCoverage.java "$PAPER_API" "$CLASSES" "$OUT" "${CHECK[@]}" \
    org.openbukkit.VEntity=org.bukkit.entity.Entity \
    org.openbukkit.VItemMeta=org.bukkit.inventory.meta.ItemMeta \
    org.openbukkit.VBlockData=org.bukkit.block.data.BlockData \
    org.openbukkit.VTileState=org.bukkit.block.TileState \
    org.openbukkit.VContainerState=org.bukkit.block.Container \
    org.openbukkit.VMenuInventory=org.bukkit.inventory.Inventory \
    'org.openbukkit.BlockDataKinds$ChestKind=org.bukkit.block.data.type.Chest' \
    'org.openbukkit.BlockDataKinds$SlabKind=org.bukkit.block.data.type.Slab' \
    'org.openbukkit.BlockDataKinds$PistonKind=org.bukkit.block.data.type.TechnicalPiston' \
    'org.openbukkit.BlockDataKinds$RailKind=org.bukkit.block.data.Rail' \
    'org.openbukkit.BlockDataKinds$StairsKind=org.bukkit.block.data.type.Stairs' \
    'org.openbukkit.BlockDataKinds$ComparatorKind=org.bukkit.block.data.type.Comparator' \
    'org.openbukkit.BlockDataKinds$StructureKind=org.bukkit.block.data.type.StructureBlock' \
    'org.openbukkit.BlockDataKinds$TestBlockKind=org.bukkit.block.data.type.TestBlock' \
    'org.openbukkit.BlockDataKinds$MultipleFacingKind=org.bukkit.block.data.MultipleFacing'
