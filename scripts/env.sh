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

# Downloads Paper's server of nms/paper.txt into the cache (checked by SHA-256; after
# fetch_minecraft), patches Mojang's server jar into Paper's once (paperclip's patch-only mode,
# nothing runs) and sets PAPER_SERVER_JAR to the result: scripts/PaperAdditions.java compares its
# classes with Mojang's. Never part of the repository or the build output.
fetch_paper() {
    local version build url sha api mc mcsha dir file
    read -r version build url sha < <(grep -v '^#' nms/paper.txt)
    read -r mc _ mcsha < <(grep -v '^#' nms/minecraft.txt)
    api="$(grep -oP '^io\.papermc\.paper:paper-api:\K\S+' bukkit/resources/libraries.txt)"
    if [[ "$api" != "$version.build.$build-"* || "$version" != "$mc" ]]; then
        echo "nms/paper.txt (Paper $version build $build) is not the Paper of the API ($api) and Minecraft $mc" >&2
        exit 1
    fi
    file="$CACHE/paper/paper-$sha.jar"
    if [[ ! -f "$file" ]] || [[ "$(sha256sum "$file" | cut -d' ' -f1)" != "$sha" ]]; then
        mkdir -p "$CACHE/paper"
        curl -fsSL -o "$file.part" "$url" && [[ "$(sha256sum "$file.part" | cut -d' ' -f1)" == "$sha" ]] \
            || { rm -f "$file.part"; echo "cannot download $url" >&2; exit 1; }
        mv "$file.part" "$file"
    fi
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
    find bukkit nms openbukkit-jvm/java compat examples scripts -name '*.java' -print0 \
        | xargs -0 grep -L '^// Generated by openbukkit-jvm-bindgen' | sort
}

# Compiles Java sources: compile_java <out dir> <class path> <source dir>...
# With JAVA_ANALYSIS=1 (the quick check, after fetch_java_tools) Error Prone's error checks run
# in the same compilation; its warnings are off, so -Werror stays about javac's own lints.
compile_java() {
    local out="$1" cp="$2"
    shift 2
    rm -rf "$out"
    mkdir -p "$out"
    local analysis=()
    if [[ "${JAVA_ANALYSIS:-}" == 1 ]]; then
        local p
        for p in api code comp file main model parser processing tree util; do
            analysis+=("-J--add-exports=jdk.compiler/com.sun.tools.javac.$p=ALL-UNNAMED")
        done
        analysis+=(-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED
            -J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED
            -XDcompilePolicy=simple --should-stop=ifError=FLOW -processorpath "$ERRORPRONE_CP"
            "-Xplugin:ErrorProne -XepDisableAllWarnings")
    fi
    # shellcheck disable=SC2046
    "$JAVAC" "${analysis[@]}" --release "$JAVA_RELEASE" -encoding UTF-8 -Xlint:all,-deprecation,-removal,-serial,-processing,-options,-restricted,-path,-classfile -Werror \
        -cp "$cp" -d "$out" $(find "$@" -name '*.java')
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
