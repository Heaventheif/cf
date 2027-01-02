# Formal verification (`Tests/formal/`)

Numerical and logical checks of ClipForge's pure math with three tools. They run AFTER the unit
suite and complement it: a unit test checks sampled inputs, these checks prove a property for
every input (Z3, Lean 4) or compare the shipped code against an independent implementation on a
wide grid (Octave).

| Stage | Tool | What is checked | How |
|---|---|---|---|
| vectors | kotlinc (standalone) | — | compiles `core-model/src/main` + the pure-Kotlin `DspMath.kt` / `Biquad.kt` and runs `dump/DumpFormalVectors.kt`, which writes the PRODUCTION values of the frame grid, keyframe easing, fade curves, HSV, transition position / coverage, biquad coefficients and the auto-duck envelope as CSV |
| z3 | Z3 through `z3-solver` (Python; tested with 5.5.0) | frame-time math (15 rates x 8 properties), transition edge (3 feathers x 4), auto-duck ramp caps, archive budget, codec alignment (7) | `z3/verify.py` asks for a counterexample of each property and expects `unsat` |
| lean4 | Lean 4 (core library only, no Mathlib; tested with 4.37.1) | ceiling division, `FrameTimeMath` (duration, starts, index, PTS, total frames), ramp caps, import budget, codec alignment, lenient enum lookup | `lean4/Formal.lean` — 16 theorems ending in `#print axioms` (only `propext`, `Classical.choice`, `Quot.sound`; no `sorryAx`) |
| octave | GNU Octave (MATLAB-compatible; tested with 11.3.0) | biquad pole stability + cookbook parity + pass-band magnitudes, fade complements, easing order, HSV round trip, transition extents and coverage, auto-duck envelope, frame-grid recomputation | `octave/verify_octave.m` reads the vectors and compares against an independent RBJ transcription and exact integer arithmetic |

## Run

```bash
# tools on PATH: kotlinc, python3 (with z3-solver), lean, octave-cli
bash Tests/formal/run.sh

# or point the script at the tools and at the kotlinx jars of the core-model build
KOTLINC_HOME=/opt/kotlinc Z3_PY=python3 LEAN_BIN=/opt/elan/bin/lean \
OCTAVE_BIN=/opt/octave/bin/octave-cli \
FORMAL_CLASSPATH="$(ls ~/.m2/repository/org/jetbrains/kotlinx/kotlinx-serialization-*/*/*.jar | tr '\n' ':')" \
FORMAL_SERIALIZATION_PLUGIN=/path/kotlin-serialization-compiler-plugin-embeddable.jar \
bash Tests/formal/run.sh /path/to/clipforge
```

The script exits non-zero on the first failing stage. `FORMAL_WORK` (default
`<root>/build/formal`) holds the compiled classes and the CSV vectors.

## What each stage proves

### Z3 (`z3/verify.py`)

Properties are proved by negation: the solver must answer `unsat`. The frame-rate divisor is a
constant per property (from the dumped rates) while time is universally quantified.

- `frameDurationUs * num >= 1e6 * den` and `(frameDurationUs - 1) * num < 1e6 * den` (ceiling).
- `frameStartUs(frameIndexAt(t)) <= t` (snapping never passes the instant).
- `frameIndexAt(frameStartUs(i)) == i` and `frameStartUs(i) < frameStartUs(i + 1)`.
- `totalFrames(d) >= 1`, covers the duration, adds no whole frame beyond it.
- `frameTimestampUs(n)` strictly increasing (the output PTS grid never repeats or goes back).
- Transition coverage: nothing at progress 0, everything at progress 1, inside 0..1, monotone in
  progress — for feathers 0.001 / 0.02 / 0.5.
- Auto-duck ramps never cross (`min(attack, w/2) + min(release, w/2) <= w`).
- Archive import budget (`total + written <= maxTotal`, `written <= maxEntry`).
- `alignToCodec`: result in `1..maxDim`, a multiple of the alignment below the cap.

### Lean 4 (`lean4/Formal.lean`)

The same frame-time lemmas as interactive proofs, with no solver oracle behind them:

`ceilDiv_covers`, `ceilDiv_tight`, `ceilDiv_mono`, `ceilDiv_zero`, `frameDurationUs_covers`,
`frameDurationUs_tight`, `frameStartUs_strict_mono`, `snapToFrame_le`,
`frameIndexAt_frameStartUs`, `totalFrames_pos`, `totalFrames_covers`, `totalFrames_minimal`,
`frameTimestampUs_strict_mono`, `rampSum_le_window`, `remainingBudget`,
`budgetRefusedWhenExhausted`, `alignDimension_spec`, `lenientLookup`.

### Octave (`octave/verify_octave.m`)

Numerical checks on the dumped production values (246 checks on the 2027-01-01 run):

- **Biquad** (3 920 designs = 7 responses x 14 frequencies x 8 Q values x 5 gains): every pole
  inside the unit circle; the production coefficients agree with an independent transcription of
  the Audio EQ Cookbook (`rbj()` in the script) to 4e-16 relative; the DC / Nyquist / centre
  magnitudes are within 9e-09 dB of the rated gain.
- **Fades**: every curve 0 -> 1, monotone, in 0..1; LINEAR and EXPONENTIAL + LOGARITHMIC pairs sum
  to 1, EQUAL_POWER pairs sum to 1 in power.
- **Easing**: 0..1, endpoints, monotone, `EASE_IN <= LINEAR <= EASE_OUT`, `EASE_IN_OUT` point-symmetric.
- **HSV**: `rgb(hsv(c)) == c` to 6e-07 (Float), h / s / v in 0..1, v = max, s = d / max.
- **Transition position**: every shape in 0..1; for the corner-anchored shapes the farthest layer
  corner sits at 1 (so the reveal uses the whole window — BUG-62's polygon fix).
- **Transition coverage**: nothing at progress 0, everything at progress 1, in 0..1, monotone in
  progress, outgoing + incoming = 1 at every point.
- **Auto-duck**: keyframes sorted, gain in `[dip, 1]`, unity outside the voice span.
- **Frame grid**: every dumped duration / start / index / PTS / total recomputed with exact
  integer arithmetic (`mod`-based ceiling and floor) must match exactly.

## What this does NOT cover

- GLSL shaders (`ShaderSources.kt`, `EffectToneShaders.kt`, ...): the checks run on the CPU twins;
  the shader twin equality is a device check (`DEV-16`).
- Android glue (Room, MediaCodec, Compose), threading, the render pipeline: no model exists.
- Floating-point error bounds of the effects beyond the sampled grids: Z3 / Lean prove the
  integer and real-number properties, not IEEE-754 rounding.

## Defect found by these checks

- **BUG-77** — `Biquad` stored its coefficients and state as `Float`. Near `z = 1` (a 10..20 Hz
  band at 48 kHz) the float spacing of `a1 ~ -2` (~6e-08) is comparable to `1 - cos(w0)` (~4e-07),
  so the pole moved and the pass-band magnitude drifted: 0.59 dB for a 10 Hz low-pass, 16.6 dB for
  a 10 Hz / Q 100 peaking band, and 0.11 dB for a 12 dB low shelf at 20 Hz — the lowest frequency
  the effect schema allows. The coefficients and state are `Double` now (`BiquadPrecisionTest`
  fails on the old code); the Octave stage keeps the bound at 1e-06 dB.
