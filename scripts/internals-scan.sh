#!/usr/bin/env bash
# Internals scan: which of Paper's server internals (CraftBukkit and Paper's non-API classes,
# their methods and fields, class names looked up by reflection) the most used plugins reference,
# and whether the layer has them (scripts/InternalsScan.java). Downloads the plugin jars of the
# plugin test's catalogue (Hangar and Modrinth, --top most downloaded, default 200) and of the
# fixed set (scripts/plugins.lock.json) into the cache, scans them against Paper's server of
# nms/paper.txt and checks the result against the layer's classes. Fails when a referenced member
# is missing and not a known gap (scripts/internals-gaps.txt, with its reason) or a known gap is
# there now. Output in build/internals/: refs.txt, report.md (ranked gaps), plugins.txt.
# api-calls.tsv lists calls by plugin count (~ marks a literal reflective lookup, all overloads).
# api-gaps.tsv includes empty/constant returns and conditional exceptions for review.
# --write: also stores the scan as scripts/internals-refs.txt, the list the quick check holds the
# layer to (without downloads). --refresh renews the catalogue. Nightly: plugin-suite.yml.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
PIN=()
WRITE=""
while (($# > 0)); do
    case "$1" in
        --pin) PIN=(--pin "$2"); shift ;;
        --write) WRITE=1 ;;
        *) echo "usage: $0 [--pin N] [--write]" >&2; exit 2 ;;
    esac
    shift
done
OUT="$BUILD/internals"
mkdir -p "$OUT"
fetch_libraries
fetch_minecraft
fetch_paper

compile_java "$BUILD/classes/jvm" "" openbukkit-jvm/java/src
compile_java "$BUILD/classes/nms" "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src
compile_java "$BUILD/classes/bukkit" "$BUILD/classes/jvm:$BUILD/classes/nms:$CLASSPATH_LIBS:$CLASSPATH_MC" bukkit/src

if ((${#PIN[@]} > 0)); then
    python3 scripts/internals_scan.py --cache "$CACHE" --out "$OUT" "${PIN[@]}"
fi
python3 scripts/internals_scan.py --cache "$CACHE" --out "$OUT" >"$OUT/plugins.txt"
"$JAVA" -Xmx2g scripts/InternalsScan.java scan "$CLASSPATH_LIBS" "$PAPER_SERVER_JAR" "$OUT/refs.txt" "@$OUT/plugins.txt"
CLASSPATH_LIBS="$CLASSPATH_LIBS" PAPER_SERVER_JAR="$PAPER_SERVER_JAR" scripts/api-coverage.sh --calls "$OUT"
if [[ -n "$WRITE" ]]; then
    cp "$OUT/refs.txt" scripts/internals-refs.txt
fi
"$JAVA" scripts/InternalsScan.java check "$OUT/refs.txt" scripts/internals-gaps.txt \
    "$BUILD/classes/bukkit:$BUILD/classes/nms:$BUILD/classes/jvm:$CLASSPATH_LIBS:$CLASSPATH_MC" "$OUT/report.md"
