#!/usr/bin/env bash
# Formal verification of ClipForge's pure math (Tests/formal/README.md).
#
#   bash Tests/formal/run.sh [project-root]
#
# Stages (each prints PASS / FAIL and the script exits non-zero on the first failure):
#   1. vectors  — compiles :core-model + the pure-Kotlin Biquad with a standalone kotlinc and runs
#                 dump/DumpFormalVectors.kt, so every later stage compares against PRODUCTION code
#   2. z3       — SMT proofs of the integer/real properties (z3/verify.py)
#   3. lean4    — Lean 4 proofs of the frame-time and ramp lemmas (lean4/Formal.lean)
#   4. octave   — GNU Octave (MATLAB-compatible) numerical checks: biquad pole stability against
#                 an independent RBJ implementation, fade / easing / HSV parity, coverage extents
#
# Tool locations (all optional):
#   KOTLINC_HOME (default: kotlinc on PATH), Z3_PY (python with z3-solver, default python3),
#   LEAN_BIN (default: lean on PATH), OCTAVE_BIN (default: octave-cli on PATH)
set -uo pipefail
ROOT="$(readlink -f "${1:-$(cd "$(dirname "$0")/../.." && pwd)}")"
HERE="$ROOT/Tests/formal"
WORK="${FORMAL_WORK:-$ROOT/build/formal}"
mkdir -p "$WORK"
KOTLINC="${KOTLINC_HOME:+$KOTLINC_HOME/bin/}kotlinc"
Z3_PY="${Z3_PY:-python3}"
LEAN_BIN="${LEAN_BIN:-lean}"
OCTAVE_BIN="${OCTAVE_BIN:-octave-cli}"
CP_EXTRA="${FORMAL_CLASSPATH:-}"           # kotlinx jars when the core-model build needs them
SER_PLUGIN="${FORMAL_SERIALIZATION_PLUGIN:-}"  # -Xplugin jar for kotlinx.serialization, if needed

fail() { echo "FAIL $1"; exit 1; }

echo "== 1/4 vectors (kotlinc: $KOTLINC)"
MAIN_OUT="$WORK/main"
rm -rf "$MAIN_OUT" "$WORK/vectors"; mkdir -p "$MAIN_OUT"
PLUGIN=()
[ -n "$SER_PLUGIN" ] && PLUGIN=(-Xplugin="$SER_PLUGIN")
SRCS=$(find "$ROOT/core-model/src/main" -name '*.kt')
# shellcheck disable=SC2086
"$KOTLINC" -jvm-target 21 "${PLUGIN[@]}" ${CP_EXTRA:+-classpath "$CP_EXTRA"} -d "$MAIN_OUT" $SRCS \
  "$ROOT/media/src/main/kotlin/app/clipforge/media/audio/dsp/DspMath.kt" \
  "$ROOT/media/src/main/kotlin/app/clipforge/media/audio/dsp/Biquad.kt" \
  "$HERE/dump/DumpFormalVectors.kt" 2>&1 | grep -v '^warning:' | grep -v '^\s*\^' | grep -v '^$' || true
[ -n "$(ls -A "$MAIN_OUT" 2>/dev/null)" ] || fail "core-model compilation"
java -cp "$MAIN_OUT${CP_EXTRA:+:$CP_EXTRA}" app.clipforge.formal.DumpFormalVectorsKt "$WORK/vectors" || fail "vector dump"
ls "$WORK/vectors" | tr '\n' ' '; echo

echo "== 2/4 z3"
"$Z3_PY" -I "$HERE/z3/verify.py" "$WORK/vectors" || fail "z3"

echo "== 3/4 lean4"
"$LEAN_BIN" "$HERE/lean4/Formal.lean" || fail "lean4"

echo "== 4/4 octave"
"$OCTAVE_BIN" --no-gui --quiet "$HERE/octave/verify_octave.m" "$WORK/vectors" || fail "octave"

echo "ALL FORMAL CHECKS PASSED"
