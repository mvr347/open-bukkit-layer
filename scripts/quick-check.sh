#!/usr/bin/env bash
# Quick check (format and lint): Rust format and clippy, generated bindings up to date, the
# interface only grows against its released layout (embedding/abi/), no
# hand-written ABI record positions, no two-letter ABI name prefix, Java compiles without
# warnings and passes Error Prone's error checks, Java is formatted (scripts/format.sh) and keeps the
# size limits (scripts/SizeCheck.java), API signatures match, Paper's additions to Mojang's
# classes are built or listed, Paper's internals that popular plugins use are there or listed, the
# layer refuses off the main thread where the pinned Paper does (scripts/PaperRefusalScan.java), no
# commit silently undoes commits already on main (scripts/revert-guard.py), no changed code is a copy
# of a related project's or Mojang's (scripts/provenance.py), no downcall is linked
# critical (no safepoint while it runs) unless scripts/critical-downcalls.txt allows it,
# each function of the interface is offered by the example hosts or declared as not offered
# (scripts/example_hosts.py).
# The steps run in parallel as far as they depend on each other, and every step runs (a step whose
# input failed is skipped); the failed steps' output follows, then the time of each step.
# Compiled classes are kept in the cache under a hash of everything the compiler reads (sources,
# class path, compiler and flags; of a class folder on the class path only what the compiler reads
# of it, scripts/ApiKey.java) and reused while it is the same; files whose content passed the
# format and size checks before are not checked again.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
fetch_java_tools
fetch_libraries
fetch_minecraft
fetch_paper
fetch_legacy_api
JAVA_ANALYSIS=1
LOGS="$BUILD/check/logs"
STORE="$CACHE/quick-check"
mkdir -p "$STORE"
# Classes nobody used for a day.
find "$STORE" -mindepth 1 -maxdepth 1 -mmin +1440 -exec rm -rf {} + 2>/dev/null || true

# Everything of the compiler besides the sources and the class path.
COMPILER_KEY="$({
    realpath "$JAVA_HOME"
    cat "$JAVA_HOME/release"
    echo "$JAVA_RELEASE $JAVA_ANALYSIS $ERRORPRONE_CP"
    declare -f compile_java javac_classes
    cat scripts/ApiKey.java
} | sha256sum | cut -c1-32)"
declare -A CLASSES # step -> its class folder in this checkout
# classes <step>: the class folder of a compile step, a copy (hard links) of its classes in the store.
classes() {
    CLASSES[$1]="$BUILD/check/classes/$1"
}
# The key of a class folder as the compiler sees it (scripts/ApiKey.java), kept next to the classes
# in the store (<folder>.from names them) per version of ApiKey.java.
API_TOOL="$(sha256sum scripts/ApiKey.java | cut -c1-16)"
api_key() {
    local stored tmp
    stored="$(cat "$1.from")"
    if [[ ! -f "$stored.api-$API_TOOL" ]]; then
        tmp="$stored.api.$HOSTNAME.$BASHPID"
        "$JAVA" -XX:TieredStopAtLevel=1 scripts/ApiKey.java "$stored" >"$tmp"
        mv "$tmp" "$stored.api-$API_TOOL"
    fi
    cat "$stored.api-$API_TOOL"
}
# compile <step> <class path> <source dir>...: the classes in the store under the key of the
# compilation (the compiler, the class path's jars and the API key of its class folders, the
# sources), compiled unless they are there, copied to the step's folder.
compile() {
    local step="$1" cp="$2" key api entry entries=() inputs=() out link="${CLASSES[$1]}"
    shift 2
    IFS=: read -r -a entries <<<"$cp"
    for entry in "${entries[@]}"; do
        if [[ -d "$entry" ]]; then
            api="$(api_key "$entry")"
            inputs+=("classes $api")
        elif [[ -n "$entry" ]]; then
            inputs+=("$(stat -c 'jar %n %s %Y' -- "$entry")")
        fi
    done
    key="$({
        echo "$COMPILER_KEY"
        printf '%s\n' "${inputs[@]}"
        find "$@" -name '*.java' -print0 | sort -z | xargs -0 -r sha256sum
    } | sha256sum | cut -c1-32)"
    out="$STORE/$step-$key"
    if [[ -d "$out" ]]; then
        touch "$out"
        echo "unchanged, compiled before: $out"
    else
        compile_java "$out.tmp.$HOSTNAME.$BASHPID" "$cp" "$@"
        # Another checkout may have stored the same classes meanwhile.
        mv -T "$out.tmp.$HOSTNAME.$BASHPID" "$out" 2>/dev/null || rm -rf "$out.tmp.$HOSTNAME.$BASHPID"
    fi
    rm -rf "$link" "$link.from"
    mkdir -p "$(dirname "$link")"
    if ! cp -al "$out" "$link" 2>/dev/null; then
        rm -rf "$link"
        cp -r "$out" "$link"
    fi
    echo "$out" >"$link.from"
    # Its API key now, before the compile steps that need the classes start.
    if on_class_path "$step"; then
        api_key "$link" >/dev/null
    fi
}
# Whether a compile step has the step's classes on its class path (needs it).
on_class_path() {
    local name
    for name in "${ORDER[@]}"; do
        if [[ " ${NEEDS[$name]} " == *" $1 "* && "${COMMAND[$name]}" == "compile "* ]]; then
            return 0
        fi
    done
    return 1
}

REFUSALS="$STORE/paper-refusals-$({
    stat -c '%n %s %Y' -- "$PAPER_SERVER_JAR"
    cat scripts/PaperRefusalScan.java "$JAVA_HOME/release"
} | sha256sum | cut -c1-32).txt"
paper_refusals_scan() {
    if [[ -f "$REFUSALS" ]]; then
        touch "$REFUSALS"
        echo "unchanged, scanned before: $REFUSALS"
        return 0
    fi
    "$JAVA" scripts/PaperRefusalScan.java scan "$PAPER_SERVER_JAR" "$CLASSPATH_MC" "$REFUSALS.tmp.$HOSTNAME.$BASHPID"
    mv -T "$REFUSALS.tmp.$HOSTNAME.$BASHPID" "$REFUSALS"
}

# Size limits: only the files whose content has not passed this SizeCheck.java.
size_check() {
    mapfile -t files < <(find bukkit nms openbukkit-jvm/java plugin-apis compat examples scripts embedding/java/src -name '*.java')
    unchecked_files size "$(cat scripts/SizeCheck.java "$JAVA_HOME/release" | sha256sum | cut -c1-16)" "${files[@]}"
    if ((${#UNCHECKED[@]} > 0)); then
        "$JAVA" -Xmx256m scripts/SizeCheck.java "${UNCHECKED[@]}"
        passed_files
    fi
}

step provenance "" python3 scripts/provenance.py headers
# The changed lines are no copy of a related project's or Mojang's code. Only on machines with the
# reference sources (`provenance.py clones` downloads them once); says so where there are none.
step provenance-changed "" python3 scripts/provenance.py clones --changed
# No commit undoes commits that already landed without naming them (a stale working tree).
step revert-guard "" python3 scripts/revert-guard.py
step format "" bash scripts/format.sh --check
step size "" size_check
step names "" bash scripts/names.sh
step rustfmt "" cargo fmt --all -- --check
step clippy "" cargo clippy --workspace --all-targets -- -D warnings
step bindgen "" cargo run -q -p openbukkit-jvm --bin openbukkit-jvm-bindgen -- --check --baseline embedding/abi \
    --header embedding/include/soulshale.h --conformance embedding/conformance openbukkit-jvm/java/src
step abi-offsets "" python3 scripts/abi_offsets.py
step critical-downcalls "" python3 scripts/critical_downcalls.py
step example-hosts "" python3 scripts/example_hosts.py
step capabilities "" python3 scripts/capabilities.py --check-bindings

classes jvm
step jvm "" compile jvm "" openbukkit-jvm/java/src
classes nms
step nms "" compile nms "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src nms/test
# Paper's additions to Mojang's classes: NMS mode builds each one or lists it as open, and every
# member it adds resolves (Paper's signature, existing targets).
step paper-additions "nms" "$JAVA" scripts/PaperAdditions.java "$PAPER_SERVER_JAR" "$MC_SERVER_JAR" "${CLASSES[nms]}" nms/paper-additions.txt
classes plugin-apis
step plugin-apis "" compile plugin-apis "$CLASSPATH_LIBS" plugin-apis/src
BUKKIT_CP="${CLASSES[jvm]}:${CLASSES[nms]}:${CLASSES[plugin-apis]}:$CLASSPATH_LIBS:$CLASSPATH_MC"
classes bukkit
step bukkit "jvm nms plugin-apis" compile bukkit "$BUKKIT_CP" bukkit/src bukkit/test
# Signatures (full descriptors): the layer serves the API's, and every older API member that
# changed is adapted or listed as removed.
step api-coverage "bukkit" bash scripts/api-coverage.sh --check "${CLASSES[bukkit]}"
# Paper's internals that the most used plugins use (scripts/internals-refs.txt): the layer has
# each one or lists it as a known gap with its reason (scripts/internals-scan.sh renews the list).
step internals "bukkit" "$JAVA" scripts/InternalsScan.java check scripts/internals-refs.txt scripts/internals-gaps.txt \
    "${CLASSES[bukkit]}:${CLASSES[nms]}:${CLASSES[jvm]}:$CLASSPATH_LIBS:$CLASSPATH_MC" "$BUILD/check/internals.md"
# Paper's refusals off its main thread: the layer's table (PaperRefusals) is the pinned Paper's.
# The scan of the Paper jar runs while the layer compiles and is kept per jar and scanner.
step paper-refusals-scan "" paper_refusals_scan
step paper-refusals "bukkit paper-refusals-scan" "$JAVA" scripts/PaperRefusalScan.java check "$REFUSALS" "${CLASSES[bukkit]}:${CLASSES[jvm]}:$CLASSPATH_LIBS"
step api-signatures "bukkit" "$JAVA" scripts/ApiSignatures.java "$CLASSPATH_LEGACY_API" "$CLASSPATH_LIBS" "${CLASSES[bukkit]}" scripts/api-signatures-baseline.txt
for compat in compat/*/; do
    name="$(basename "$compat")"
    fetch_compat "$name"
    STUBS=""
    needs="jvm bukkit"
    if [[ -d "$compat/stubs" ]]; then
        classes "stubs-$name"
        step "stubs-$name" "" compile "stubs-$name" "" "$compat/stubs"
        STUBS=":${CLASSES[stubs-$name]}"
        needs="$needs stubs-$name"
    fi
    cp="${CLASSES[jvm]}:${CLASSES[bukkit]}:$CLASSPATH_LIBS:$CLASSPATH_COMPAT:$CLASSPATH_MC$STUBS"
    classes "compat-$name"
    sources=("$compat/src")
    [[ ! -d "$compat/test" ]] || sources+=("$compat/test")
    step "compat-$name" "$needs" compile "compat-$name" "$cp" "${sources[@]}"
done
EXAMPLES="examples/hello/src examples/bench/src examples/writeload/src examples/probe/src examples/behave/src examples/registries/src examples/containers/src examples/clientviews/src examples/connectpacks/src examples/servercommands/src examples/laterlisteners/src examples/worldguard/src examples/otherworlds/src examples/attributes/src"
classes examples
# shellcheck disable=SC2086
step examples "" compile examples "$CLASSPATH_LIBS" $EXAMPLES
classes examples-pluginapis
step examples-pluginapis "plugin-apis" compile examples-pluginapis "$CLASSPATH_LIBS:${CLASSES[plugin-apis]}" examples/pluginapis/src
classes examples-internals
step examples-internals "bukkit" compile examples-internals "$CLASSPATH_LIBS:$CLASSPATH_MC:${CLASSES[bukkit]}" examples/internals/src \
    examples/internals/stubs
classes examples-packets
step examples-packets "compat-protocollib" compile examples-packets "$CLASSPATH_LIBS:${CLASSES[compat-protocollib]}" examples/packets/src

run_steps
report_steps "quick check"
echo "quick check passed"
