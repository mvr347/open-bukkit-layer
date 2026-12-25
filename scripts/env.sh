# Shared settings of the scripts (sourced). Finds a JDK of the layer's Java release (`java` in
# package/plugin.toml) or newer, and the library cache.
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# The layer's Java release; the classes are compiled for it.
JAVA_RELEASE="$(sed -n 's/^java = \([0-9][0-9]*\)$/\1/p' "$ROOT/package/plugin.toml")"
[[ -n "$JAVA_RELEASE" ]] || { echo "package/plugin.toml: no line java = <release>" >&2; exit 1; }
# A JDK of that release or newer: $JAVA_HOME, a known location, or javac on the PATH.
jdk_usable() {
    local feature
    [[ -x "$1/bin/javac" ]] || return 1
    feature="$("$1/bin/javac" -version 2>&1 | sed -n 's/^javac \([0-9][0-9]*\).*/\1/p')"
    [[ -n "$feature" ]] && ((feature >= JAVA_RELEASE))
}
if ! jdk_usable "${JAVA_HOME:-/nonexistent}"; then
    JAVA_HOME=""
    for candidate in "$HOME/jdks/temurin-$JAVA_RELEASE-jdk" "/usr/lib/jvm/java-$JAVA_RELEASE-openjdk-amd64" \
        "$(dirname "$(dirname "$(readlink -f "$(command -v javac || echo /nonexistent)")")")"; do
        if jdk_usable "$candidate"; then
            JAVA_HOME="$candidate"
            break
        fi
    done
    [[ -n "$JAVA_HOME" ]] || { echo "a JDK $JAVA_RELEASE or newer is needed (set JAVA_HOME)" >&2; exit 1; }
fi
export JAVA_HOME
JAVAC="$JAVA_HOME/bin/javac"
JAR="$JAVA_HOME/bin/jar"
JAVA="$JAVA_HOME/bin/java"
CACHE="${OPENBUKKIT_CACHE:-$HOME/.cache/openbukkit}"
BUILD="$ROOT/build"

# Downloads the jars of a list (<group:artifact:version> <sha256> [<file version>], the file
# version for a timestamped snapshot) into the cache (checked by SHA-256) and sets FETCHED to them.
fetch_list() {
    FETCHED=""
    local gav sha fv g a v path file
    while read -r gav sha fv; do
        [[ -z "$gav" || "$gav" == \#* ]] && continue
        IFS=: read -r g a v <<<"$gav"
        path="${g//.//}/$a/$v/$a-${fv:-$v}.jar"
        file="$CACHE/libraries/$path"
        if [[ ! -f "$file" ]] || [[ "$(sha256sum "$file" | cut -d' ' -f1)" != "$sha" ]]; then
            mkdir -p "$(dirname "$file")"
            local ok=""
            for repo in https://repo.papermc.io/repository/maven-public https://repo.maven.apache.org/maven2; do
                if curl -fsSL --connect-timeout 10 --max-time 120 -o "$file.part" "$repo/$path" \
                    && [[ "$(sha256sum "$file.part" | cut -d' ' -f1)" == "$sha" ]]; then
                    mv "$file.part" "$file"
                    ok=1
                    break
                fi
            done
            rm -f "$file.part"
            [[ -n "$ok" ]] || { echo "cannot download $gav" >&2; exit 1; }
        fi
        FETCHED="$FETCHED:$file"
    done <"$1"
    FETCHED="${FETCHED#:}"
}

# Downloads the libraries of bukkit/resources/libraries.txt into the cache and sets
# CLASSPATH_LIBS to them. The jars are never part of the repository or the build output.
fetch_libraries() {
    fetch_list bukkit/resources/libraries.txt
    CLASSPATH_LIBS="$FETCHED"
}

# Downloads the older API that plugins may be built against (scripts/legacy-api.txt) and sets
# CLASSPATH_LEGACY_API to it; only the signature check reads it.
fetch_legacy_api() {
    fetch_list scripts/legacy-api.txt
    CLASSPATH_LEGACY_API="$FETCHED"
}

# Writes the profile of a simulated older host (scripts/older-host/<version>.txt plus the registry
# entries of the older Paper API, scripts/OlderHost.java) to the build folder and sets
# OLDER_HOST_PROFILE to it: openbukkit-jvm's OPENBUKKIT_OLDER_HOST reads it.
older_host_profile() {
    local header="$ROOT/scripts/older-host/$1.txt" api extra
    [[ -f "$header" ]] || { echo "no simulated older host $1 (scripts/older-host/)" >&2; exit 1; }
    fetch_legacy_api
    api="$CLASSPATH_LEGACY_API"
    fetch_list scripts/older-host/libraries.txt
    extra="$FETCHED"
    fetch_libraries
    OLDER_HOST_PROFILE="$BUILD/older-host/$1.txt"
    mkdir -p "$BUILD/older-host"
    "$JAVA" -cp "$api:$extra:$CLASSPATH_LIBS" "$ROOT/scripts/OlderHost.java" "$header" "$OLDER_HOST_PROFILE" "${api%%:*}" >/dev/null
}

# Downloads the jars of a compat module (compat/<name>/libraries.txt: <url> <sha1> [bundle]) into
# the cache and sets CLASSPATH_COMPAT to them and BUNDLE_COMPAT to those marked "bundle" (unpacked
# into the module's jar by build.sh); the others are never shipped.
fetch_compat() {
    CLASSPATH_COMPAT=""
    BUNDLE_COMPAT=""
    local url sha mode file
    while read -r url sha mode; do
        [[ -z "$url" || "$url" == \#* ]] && continue
        file="$CACHE/compat/$sha.jar"
        if [[ ! -f "$file" ]] || [[ "$(sha1sum "$file" | cut -d' ' -f1)" != "$sha" ]]; then
            mkdir -p "$(dirname "$file")"
            curl -fsSL -o "$file.part" "$url" && [[ "$(sha1sum "$file.part" | cut -d' ' -f1)" == "$sha" ]] \
                || { rm -f "$file.part"; echo "cannot download $url" >&2; exit 1; }
            mv "$file.part" "$file"
        fi
        CLASSPATH_COMPAT="$CLASSPATH_COMPAT:$file"
        if [[ "$mode" == bundle ]]; then
            BUNDLE_COMPAT="$BUNDLE_COMPAT $file"
        fi
    done <"compat/$1/libraries.txt"
    CLASSPATH_COMPAT="${CLASSPATH_COMPAT#:}"
}

# Downloads Mojang's server jar of nms/minecraft.txt into the cache (checked by SHA-1), unpacks
# the inner server jar and its libraries next to it and sets CLASSPATH_MC to them: the compile
# class path of the NMS module. Never part of the repository or the build output.
fetch_minecraft() {
    local version url sha dir
    read -r version url sha < <(grep -v '^#' nms/minecraft.txt)
    dir="$CACHE/minecraft/$sha"
    if [[ ! -f "$dir/.complete" ]]; then
        mkdir -p "$dir"
        if [[ ! -f "$dir/server.jar" ]] || [[ "$(sha1sum "$dir/server.jar" | cut -d' ' -f1)" != "$sha" ]]; then
            curl -fsSL -o "$dir/server.jar.part" "$url" && [[ "$(sha1sum "$dir/server.jar.part" | cut -d' ' -f1)" == "$sha" ]] \
                || { rm -f "$dir/server.jar.part"; echo "cannot download $url" >&2; exit 1; }
            mv "$dir/server.jar.part" "$dir/server.jar"
        fi
        (cd "$dir" && "$JAR" --extract --file server.jar META-INF/versions META-INF/libraries)
        touch "$dir/.complete"
    fi
    CLASSPATH_MC="$(find "$dir/META-INF/versions" "$dir/META-INF/libraries" -name '*.jar' | sort | paste -sd:)"
    MC_SERVER_JAR="$(find "$dir/META-INF/versions" -name '*.jar' | head -n 1)"
}

# Downloads Paper's server of nms/paper.txt (Paper of the Minecraft version in nms/minecraft.txt,
# the protocol the load bot speaks) into the cache, checked by SHA-256, and sets PAPER_JAR and
# PAPER_VERSION to it: the reference server of the comparison tests. Never part of the
# repository or the build output.
fetch_paper_jar() {
    local url sha mc
    read -r PAPER_VERSION PAPER_BUILD url sha < <(grep -v '^#' nms/paper.txt)
    read -r mc _ < <(grep -v '^#' nms/minecraft.txt)
    if [[ "$PAPER_VERSION" != "$mc" ]]; then
        echo "nms/paper.txt (Paper $PAPER_VERSION build $PAPER_BUILD) is not the Paper of Minecraft $mc" >&2
        exit 1
    fi
    PAPER_JAR="$CACHE/paper/paper-$sha.jar"
    if [[ ! -f "$PAPER_JAR" ]] || [[ "$(sha256sum "$PAPER_JAR" | cut -d' ' -f1)" != "$sha" ]]; then
        mkdir -p "$CACHE/paper"
        curl -fsSL -o "$PAPER_JAR.part" "$url" && [[ "$(sha256sum "$PAPER_JAR.part" | cut -d' ' -f1)" == "$sha" ]] \
            || { rm -f "$PAPER_JAR.part"; echo "cannot download $url" >&2; exit 1; }
        mv "$PAPER_JAR.part" "$PAPER_JAR"
    fi
}

# Downloads Paper's server of nms/paper.txt (fetch_paper_jar; after fetch_minecraft), patches
# Mojang's server jar into Paper's once (paperclip's patch-only mode, nothing runs) and sets
# PAPER_SERVER_JAR to the result: scripts/PaperAdditions.java compares its classes with Mojang's.
# Never part of the repository or the build output.
fetch_paper() {
    local version sha mcsha dir file
    fetch_paper_jar
    version="$PAPER_VERSION"
    file="$PAPER_JAR"
    sha="$(basename "$file" .jar)"
    sha="${sha#paper-}"
    read -r _ _ mcsha < <(grep -v '^#' nms/minecraft.txt)
    dir="$CACHE/paper/patched-$sha"
    if [[ ! -f "$dir/.complete" ]]; then
        rm -rf "$dir"
        mkdir -p "$dir/cache"
        cp "$CACHE/minecraft/$mcsha/server.jar" "$dir/cache/mojang_$version.jar"
        (cd "$dir" && "$JAVA" -Dpaperclip.patchonly=true -jar "$file" >/dev/null) \
            || { echo "cannot patch Paper's server jar" >&2; exit 1; }
        rm -rf "$dir/cache" "$dir/libraries"
        touch "$dir/.complete"
    fi
    PAPER_SERVER_JAR="$dir/versions/$version/paper-$version.jar"
}

# Downloads the Java tools of scripts/java-tools.txt into the cache (checked by SHA-256) and sets
# FORMAT_CP (the formatter) and ERRORPRONE_CP (the javac plugin) to them. Never part of the build output.
fetch_java_tools() {
    FORMAT_CP=""
    ERRORPRONE_CP=""
    local tool url sha file
    while read -r tool url sha; do
        [[ -z "$tool" || "$tool" == \#* ]] && continue
        file="$CACHE/tools/$sha/${url##*/}"
        if [[ ! -f "$file" ]] || [[ "$(sha256sum "$file" | cut -d' ' -f1)" != "$sha" ]]; then
            mkdir -p "$(dirname "$file")"
            curl -fsSL --connect-timeout 10 --max-time 120 -o "$file.part" "$url" \
                && [[ "$(sha256sum "$file.part" | cut -d' ' -f1)" == "$sha" ]] \
                || { rm -f "$file.part"; echo "cannot download $url" >&2; exit 1; }
            mv "$file.part" "$file"
        fi
        case "$tool" in
            format) FORMAT_CP="$FORMAT_CP:$file" ;;
            errorprone) ERRORPRONE_CP="$ERRORPRONE_CP:$file" ;;
            *) echo "scripts/java-tools.txt: unknown tool $tool" >&2; exit 1 ;;
        esac
    done <scripts/java-tools.txt
    FORMAT_CP="${FORMAT_CP#:}"
    ERRORPRONE_CP="${ERRORPRONE_CP#:}"
}

# The hand-written Java sources (the bindings generated by openbukkit-jvm-bindgen are checked
# against the generator instead), one per line.
java_sources() {
    find bukkit nms openbukkit-jvm/java plugin-apis compat examples scripts embedding/java/src -name '*.java' -print0 \
        | xargs -0 grep -L '^// Generated by openbukkit-jvm-bindgen' | sort
}

# Per-file checks that only depend on a file's content (format, size limits) remember the files
# they passed: unchecked_files <check> <tool key> <file>... sets UNCHECKED to the files whose
# content has not passed this check with this tool key, and passed_files marks them as passed
# after the check succeeded. The marks are empty files in the cache, named by a content hash.
unchecked_files() {
    CHECKED_DIR="$CACHE/checked/$1-$2"
    shift 2
    mkdir -p "$CHECKED_DIR"
    UNCHECKED=()
    UNCHECKED_MARKS=()
    local hash file
    while read -r hash file; do
        if [[ ! -e "$CHECKED_DIR/$hash" ]]; then
            UNCHECKED+=("$file")
            UNCHECKED_MARKS+=("$CHECKED_DIR/$hash")
        fi
    done < <(if (($# > 0)); then sha256sum -- "$@"; fi)
}
passed_files() {
    if ((${#UNCHECKED_MARKS[@]} > 0)); then
        touch "${UNCHECKED_MARKS[@]}"
    fi
}

# Steps that run in parallel as far as they need each other: step <name> "<steps it needs>"
# <command>... declares one, run_steps runs them all (every step runs; a step whose input failed is
# skipped), each with its output in $LOGS/<name>.log, and report_steps <what> prints the failed
# steps' output and the time of each step and fails when one failed. A command may be a function
# of the script; it runs in a subshell with errexit.
declare -a ORDER=()
declare -A NEEDS=() COMMAND=() STATE=() PID_STEP=() STARTED=() TOOK=()
step() {
    ORDER+=("$1")
    NEEDS[$1]="$2"
    COMMAND[$1]="$(printf '%q ' "${@:3}")"
    STATE[$1]=waiting
}
# Starts every waiting step whose inputs passed (skips those with a failed input) until all ran.
run_steps() {
    local name need ready pid running=0
    rm -rf "$LOGS"
    mkdir -p "$LOGS"
    while :; do
        for name in "${ORDER[@]}"; do
            [[ "${STATE[$name]}" == waiting ]] || continue
            ready=1
            for need in ${NEEDS[$name]}; do
                case "${STATE[$need]}" in
                    passed) ;;
                    failed | skipped) STATE[$name]=skipped; echo "skipped $name (needs $need)"; ready="" ; break ;;
                    *) ready="" ;;
                esac
            done
            [[ -n "$ready" && "${STATE[$name]}" == waiting ]] || continue
            STATE[$name]=running
            STARTED[$name]=$EPOCHREALTIME
            (eval "${COMMAND[$name]}") >"$LOGS/$name.log" 2>&1 &
            PID_STEP[$!]="$name"
            running=$((running + 1))
        done
        ((running > 0)) || break
        wait -n -p pid && STATE[${PID_STEP[$pid]}]=passed || STATE[${PID_STEP[$pid]}]=failed
        name="${PID_STEP[$pid]}"
        running=$((running - 1))
        TOOK[$name]="$(awk -v a="${STARTED[$name]}" -v b="$EPOCHREALTIME" 'BEGIN { printf "%.1f", b - a }')"
        echo "${STATE[$name]} $name (${TOOK[$name]} s)"
    done
}

report_steps() {
    local name status=0
    for name in "${ORDER[@]}"; do
        if [[ "${STATE[$name]}" == failed ]]; then
            printf '\n=== %s failed:\n' "$name"
            cat "$LOGS/$name.log"
            status=1
        fi
    done
    printf '\nstep times (s), in parallel:\n'
    for name in "${ORDER[@]}"; do
        printf '  %-32s %7s  %s\n' "$name" "${TOOK[$name]:--}" "${STATE[$name]}"
    done
    ((status == 0)) || { echo "$1 failed"; exit 1; }
}

# Compiles Java sources: compile_java <out dir> <class path> <source dir>...
# With JAVA_ANALYSIS=1 (the quick check, after fetch_java_tools) Error Prone's error checks run
# in the same compilation; its warnings are off, so -Werror stays about javac's own lints.
# With OPENBUKKIT_CLASS_CACHE=<dir> (the full check) the classes are kept in that folder under a
# hash of everything the compiler reads (class_key) and copied from there while it is the same.
# A class folder on the class path with a <folder>.api file (api_key) counts by that key.
compile_java() {
    local out="$1" cp="$2" stored
    shift 2
    rm -rf "$out" "$out.api"
    if [[ -z "${OPENBUKKIT_CLASS_CACHE:-}" ]]; then
        javac_classes "$out" "$cp" "$@"
        return
    fi
    stored="$OPENBUKKIT_CLASS_CACHE/$(class_key "$cp" "$@")"
    if [[ -d "$stored" ]]; then
        touch "$stored"
        echo "unchanged, compiled before: $stored"
    else
        javac_classes "$stored.tmp.$HOSTNAME.$BASHPID" "$cp" "$@" || { rm -rf "$stored.tmp.$HOSTNAME.$BASHPID"; return 1; }
        # Another check may have stored the same classes meanwhile.
        mv -T "$stored.tmp.$HOSTNAME.$BASHPID" "$stored" 2>/dev/null || rm -rf "$stored.tmp.$HOSTNAME.$BASHPID"
    fi
    mkdir -p "$(dirname "$out")"
    # A copy: the build changes some classes in place (scripts/StripBridges.java).
    cp -r "$stored" "$out"
}

# The key of a compilation: the compiler and its flags, the class path (the API key of its folders
# that have one, else their content; size and time of its jars) and the sources (content and path
# below the checkout).
class_key() {
    local cp="$1" entry entries=()
    shift
    IFS=: read -r -a entries <<<"$cp"
    {
        realpath "$JAVA_HOME"
        cat "$JAVA_HOME/release"
        echo "$JAVA_RELEASE ${JAVA_ANALYSIS:-} ${ERRORPRONE_CP:-}"
        declare -f javac_classes
        cat "$ROOT/scripts/ApiKey.java"
        for entry in "${entries[@]}"; do
            if [[ -f "$entry.api" ]]; then
                echo "api $(cat "$entry.api")"
            elif [[ -d "$entry" ]]; then
                echo "folder"
                (cd "$entry" && find . -type f -print0 | sort -z | xargs -0 -r sha256sum)
            elif [[ -n "$entry" ]]; then
                stat -c 'jar %n %s %Y' -- "$entry" 2>/dev/null || echo "missing $entry"
            fi
        done
        find "$@" -name '*.java' -print0 | sort -z | xargs -0 -r sha256sum | sed "s|  $ROOT/|  |"
    } | sha256sum | cut -c1-32
}

# A class path (a:b) as the Java tools read it: on Windows (Git Bash) C:\a;C:\b.
java_path() {
    case "$(uname -s)" in
        MINGW* | MSYS* | CYGWIN*) [[ -z "$1" ]] || cygpath -wp -- "$1" ;;
        *) printf '%s\n' "$1" ;;
    esac
}

# The paths read from stdin, one per line, quoted for a javac argument file: on Windows (Git
# Bash) as C:/a/b, the form javac reads there (Git Bash converts arguments, not file contents).
java_arg_lines() {
    case "$(uname -s)" in
        MINGW* | MSYS* | CYGWIN*) cygpath -m -f - ;;
        *) cat ;;
    esac | sed 's/.*/"&"/'
}

# Writes <folder>.api, the key of a class folder as the compiler sees it (scripts/ApiKey.java), for
# the compilations that have the folder on their class path (class_key): api_key <folder>.
api_key() {
    "$JAVA" -XX:TieredStopAtLevel=1 "$ROOT/scripts/ApiKey.java" "$1" >"$1.api.tmp"
    mv "$1.api.tmp" "$1.api"
}

# javac into <out dir>: javac_classes <out dir> <class path> <source dir>...
# The sources go to javac in a file (Windows limits a command line to 32767 characters), and
# class files whose names differ only in case fail the compilation: they are one file on Windows
# and macOS.
javac_classes() {
    local out="$1" cp="$2" sources status=0 clash
    shift 2
    mkdir -p "$out"
    sources="$(mktemp)"
    find "$@" -name '*.java' | java_arg_lines >"$sources"
    local analysis=()
    if [[ "${JAVA_ANALYSIS:-}" == 1 ]]; then
        local p
        for p in api code comp file main model parser processing tree util; do
            analysis+=("-J--add-exports=jdk.compiler/com.sun.tools.javac.$p=ALL-UNNAMED")
        done
        analysis+=(-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED
            -J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED
            -XDcompilePolicy=simple --should-stop=ifError=FLOW -processorpath "$(java_path "$ERRORPRONE_CP")"
            "-Xplugin:ErrorProne -XepDisableAllWarnings")
    fi
    "$JAVAC" "${analysis[@]}" --release "$JAVA_RELEASE" -encoding UTF-8 -Xlint:all,-deprecation,-removal,-serial,-processing,-options,-restricted,-path,-classfile -Werror \
        -cp "$(java_path "$cp")" -d "$out" "@$(java_path "$sources")" || status=$?
    rm -f "$sources"
    ((status == 0)) || return "$status"
    clash="$(cd "$out" && find . -name '*.class' | sort -f | uniq -Di)"
    [[ -z "$clash" ]] || { printf 'class files whose names differ only in case:\n%s\n' "$clash" >&2; return 1; }
}

# The host the test scripts run: SERVER_CMD (any host, an absolute command; it runs in the test
# server's folder) or SOULSHALE_BIN (a Soulshale binary). Needs EULA=true (or SOULSHALE_EULA=true):
# you agree to the Minecraft EULA for the test servers. Sets SERVER.
host_server() {
    if [[ -n "${SERVER_CMD:-}" ]]; then
        SERVER="$SERVER_CMD"
    elif [[ -n "${SOULSHALE_BIN:-}" ]]; then
        SERVER="$(realpath "$SOULSHALE_BIN")"
    else
        echo "set SERVER_CMD to the command that starts your host (or SOULSHALE_BIN to a Soulshale binary)" >&2
        exit 1
    fi
    [[ "${EULA:-${SOULSHALE_EULA:-}}" == true ]] || { echo "set EULA=true to agree to the Minecraft EULA for the test servers" >&2; exit 1; }
    export SOULSHALE_EULA=true
}
