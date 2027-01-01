#!/usr/bin/env bash
# ClipForge ktfmt CHECK-ONLY wrapper (Phase 3 quality tooling).
#
# Why a script and not the Gradle plugin: the com.facebook.ktfmt plugin
# marker is hosted on the Gradle Plugin Portal, which rate-limits this
# sandbox (HTTP 429), and the Tencent mirror does not carry the marker. The
# ktfmt CLI jars themselves ARE on the mirror, so this script:
#   1. fetches ktfmt + its runtime deps into quality/.ktfmt-cache/ — once,
#      verifying every jar against the SHA-256 pinned in DEPS below;
#   2. runs ktfmt --dry-run (kotlinlang style) over the requested files;
#   3. reports every file whose formatting would change.
#
# Failure policy — one rule per failure class (quality/README.md § ktfmt policy):
#   FORMATTING DIFFERENCES   advisory mode: files are listed, exit 0.
#                            CLIPFORGE_KTFMT_STRICT=1: exit 1.
#   ENVIRONMENT PROBLEMS     java missing, or a jar cannot be fetched:
#                            advisory mode: loud "SKIPPING" warning, exit 0;
#                            STRICT: exit 1 — a strict run must never pass silently.
#   CHECKSUM MISMATCH        exit 1 in BOTH modes; the jar is deleted.
#   PARSE / RUNTIME FAILURE  ktfmt ran but produced no file list: exit 1 in
#                            both modes — a file that does not parse is a code
#                            problem, not a formatting nit.
#
# Usage: bash quality/ktfmt_check.sh <repo-root> [file.kt ...]
#        (files given: checks exactly those; none: every .kt file under the
#        root, excluding build / VCS / cache directories — there is no module
#        list to keep in sync)
#
# The Gradle wrapper (root build.gradle.kts `ktfmtCheck`) runs this script with
# no file list. CI should ALSO run it in STRICT mode on the changed files only:
#   CLIPFORGE_KTFMT_STRICT=1 bash quality/ktfmt_check.sh <root> $(git diff --name-only -- '*.kt')
#
# NOTE on style: fetch_one() takes ONE argument — a `path|version|name|sha256`
# spec — because the fetch list is data, not code. (An earlier revision blamed
# a bash 5.2 bug for unbound positional parameters here; that was checked on
# bash 5.2.37 on 2026-12-30 and does NOT reproduce.)
set -uo pipefail

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
MIRROR="${CLIPFORGE_KTFMT_MIRROR:-https://mirrors.cloud.tencent.com/nexus/repository/maven-public}"
CACHE="$ROOT/quality/.ktfmt-cache"
STRICT="${CLIPFORGE_KTFMT_STRICT:-0}"
JAVACMD="${JAVA_HOME:+$JAVA_HOME/bin/}java"

# A private stderr log, removed on exit. (The old fixed /tmp/ktfmt_err.log
# collided between concurrent runs and was a symlink-squatting target.)
ERR_LOG="$(mktemp "${TMPDIR:-/tmp}/ktfmt_err.XXXXXX")" || exit 1
trap 'rm -f "$ERR_LOG"' EXIT

mkdir -p "$CACHE"

# One line per dependency: <mirror-path>|<version>|<artifact-name>|<sha256>
# (ktfmt 0.64's runtime deps from its POM; kotlin-compiler-embeddable is the
# big one — ktfmt parses Kotlin with the embedded compiler). The hashes were
# taken from the mirror on 2026-12-30; a different artifact at the same
# version is refused. Every entry MUST carry a hash.
DEPS="
com/facebook/ktfmt|0.64|ktfmt-0.64|7e4dbb5392b99fba5b5ccbe24a2eb4a6d88e419b97887520380c1f2550779b62
org/jetbrains/kotlin/kotlin-stdlib|2.3.20|kotlin-stdlib-2.3.20|0ae12504a5040ebaf37703908483420d1a5624dd1d93f357665f8c77c848a01e
org/jetbrains/kotlin/kotlin-compiler-embeddable|2.3.20|kotlin-compiler-embeddable-2.3.20|976f989d0b5f5d80e8e8a8ad4b73da0bfc27fdd965b9fa38362b2be79ecc1337
org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm|1.10.2|kotlinx-coroutines-core-jvm-1.10.2|5ca175b38df331fd64155b35cd8cae1251fa9ee369709b36d42e0a288ccce3fd
com/google/guava/guava|33.5.0-jre|guava-33.5.0-jre|1e301f0c52ac248b0b14fdc3d12283c77252d4d6f48521d572e7d8c4c2cc4ac7
net/java/dev/jna/jna|4.2.2|jna-4.2.2|1f38af54e06c6e6f6dbf39ba2c052b952dea5dddb4871127b34639ddeb11bdbe
com/google/googlejavaformat/google-java-format|1.23.0|google-java-format-1.23.0|f9c5f181faee5c7b380feb96c1a94bec0c55859baeb2d14e9a47d92d40bef021
"

sha256_of() { # $1 = file -> prints the hex digest; returns 1 when no hashing tool exists
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | cut -d' ' -f1
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | cut -d' ' -f1
    else
        return 1
    fi
}

env_fail() { # $1 = what went wrong; STRICT turns the skip into a failure
    if [ "$STRICT" = "1" ]; then
        echo "ktfmt: STRICT mode — failing, the check did not run ($1)" >&2
        exit 1
    fi
    echo "ktfmt: SKIPPING format check — $1. The gate did NOT run; CLIPFORGE_KTFMT_STRICT=1 makes this fatal." >&2
    exit 0
}

fetch_one() { # "path|version|name|sha256" -> echoes the cached jar path
    local spec="$1"
    local path="${spec%%|*}"
    local rest="${spec#*|}"
    local version="${rest%%|*}"
    local rest2="${rest#*|}"
    local name="${rest2%%|*}"
    local pinned="${rest2#*|}"
    local file="$CACHE/$name.jar"
    local actual=""
    if [ "$pinned" = "$rest2" ]; then
        echo "ktfmt: DEPS entry '$name' has no sha256 pin — add one before trusting it" >&2
        return 1
    fi

    if [ ! -s "$file" ]; then
        # The mirror throttles bursts (intermittent 4xx): retry with backoff.
        local attempt
        for attempt in 1 2 3; do
            if curl -fsSL --max-time 180 "$MIRROR/$path/$version/$name.jar" -o "$file"; then
                break
            fi
            rm -f "$file"
            sleep $((attempt * 3))
        done
        if [ ! -s "$file" ]; then
            echo "ktfmt: cannot fetch $name from $MIRROR" >&2
            return 1
        fi
    fi

    if ! actual="$(sha256_of "$file")"; then
        echo "ktfmt: no sha256 tool available to verify $name" >&2
        return 1
    fi
    if [ "$actual" != "$pinned" ]; then
        echo "ktfmt: CHECKSUM MISMATCH for $name (expected $pinned, got $actual) — refusing to run" >&2
        rm -f "$file"
        return 2
    fi
    echo "$file"
}

# Environment first: no point downloading jars for a java that is not there.
if ! command -v "$JAVACMD" >/dev/null 2>&1; then
    env_fail "java not found (JAVA_HOME='${JAVA_HOME:-}'); ktfmt needs a JRE"
fi

CP=""
while IFS= read -r spec; do
    [ -z "$spec" ] && continue
    jar="$(fetch_one "$spec")"
    case $? in
        0) CP="$CP:$jar" ;;
        2) exit 1 ;;                                        # checksum mismatch: never accepted
        *) env_fail "a ktfmt dependency is unavailable (see above)" ;;
    esac
done <<< "$DEPS"
CP="${CP#:}"

# Target files: the explicit list or every .kt file under the root.
if [ $# -ge 2 ]; then
    shift
    FILES=("$@")
else
    mapfile -t FILES < <(find "$ROOT" \
        \( -name build -o -name .git -o -name .gradle -o -name .ktfmt-cache -o -name node_modules \) -prune \
        -o -type f -name '*.kt' -print 2>/dev/null | sort)
fi
[ ${#FILES[@]} -eq 0 ] && { echo "ktfmt: no .kt files found"; exit 0; }

# --dry-run + --set-exit-if-changed: prints the name of every file whose
# formatting would change ("<path> (formatted)") and exits non-zero when there
# is at least one. A file that does not PARSE produces no output line at all,
# so a non-zero exit with an empty list is reported as a parse/runtime failure
# below rather than as "all files conform".
OUT="$("$JAVACMD" -cp "$CP" com.facebook.ktfmt.cli.Main --kotlinlang-style --dry-run --set-exit-if-changed "${FILES[@]}" 2>"$ERR_LOG")"
KTFMT_EXIT=$?
UNFORMATTED="$(printf '%s\n' "$OUT" | sed 's/ (formatted)$//' | grep -v '^$' || true)"

if [ -s "$ERR_LOG" ]; then
    echo "ktfmt: parser/runtime output on stderr (excerpt):" >&2
    head -20 "$ERR_LOG" >&2
fi

if [ -z "$UNFORMATTED" ]; then
    if [ "$KTFMT_EXIT" != "0" ]; then
        echo "ktfmt: FAILED without a file list — a file may not parse, or ktfmt crashed (see the stderr excerpt above)" >&2
        exit 1
    fi
    echo "ktfmt: all ${#FILES[@]} files conform to the Kotlin style."
    exit 0
fi

COUNT=$(printf '%s\n' "$UNFORMATTED" | wc -l)
echo "ktfmt: $COUNT file(s) of ${#FILES[@]} do not conform to the Kotlin style:"
echo "$UNFORMATTED"
if [ "$STRICT" = "1" ]; then
    echo "ktfmt: STRICT mode — failing (CLIPFORGE_KTFMT_STRICT=0 for advisory)." >&2
    exit 1
fi
echo "ktfmt: advisory mode — existing files grandfathered." >&2
exit 0
