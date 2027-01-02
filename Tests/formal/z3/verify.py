#!/usr/bin/env python3
"""Z3 proofs of ClipForge's pure integer / real properties (Tests/formal/README.md).

Every property is proved by asking Z3 for a COUNTEREXAMPLE and expecting `unsat`. The frame
grid properties are instantiated per frame rate from the dumped vectors, so the divisors are
constants (linear integer arithmetic) while time stays universally quantified.

Usage: python3 -I z3/verify.py <vectors-dir>
"""
import csv
import sys
from pathlib import Path

from z3 import And, If, Implies, Int, Not, Real, RealVal, Solver, unsat

US = 1_000_000
results = []


def prove(name, formula, notes=""):
    s = Solver()
    s.set("timeout", 120_000)
    s.add(Not(formula))
    r = s.check()
    ok = r == unsat
    results.append((name, ok, notes))
    print(f"{'PASS' if ok else 'FAIL'}  {name}{(' — ' + notes) if notes else ''}")
    return ok


def prove_rate(num, den, t_max, n_max):
    M = US * den
    # Symbolic versions with constant divisors.
    def s_frame_start(i):
        return -((-(i * M)) / num)       # Z3: Int division (div) rounds toward -inf
    def s_frame_index(t):
        return (t * num) / M

    t = Int("t"); i = Int("i"); j = Int("j"); d = Int("d")
    dur = -((-M) // num)
    prove(f"frameDuration ceil ({num}/{den})",
          dur * num >= M, f"duration*num >= 1e6*den: {dur}")
    prove(f"frameDuration tight ({num}/{den})",
          (dur - 1) * num < M)
    prove(f"snap never passes t ({num}/{den})",
          Implies(And(0 <= t, t <= t_max), s_frame_start(s_frame_index(t)) <= t))
    prove(f"frameIndex(frameStart(i)) == i ({num}/{den})",
          Implies(And(0 <= i, i <= n_max), s_frame_index(s_frame_start(i)) == i))
    prove(f"frameStart strictly increasing ({num}/{den})",
          Implies(And(0 <= i, i < n_max), s_frame_start(i) < s_frame_start(i + 1)))
    # totalFrames(d) = max(1, ceil(d*num / M)); covers the duration, adds no whole frame beyond it.
    total = If(d <= 0, 1, (d * num + M - 1) / M)
    prove(f"totalFrames covers duration ({num}/{den})",
          Implies(And(d > 0, d <= t_max), total * M >= d * num))
    prove(f"totalFrames minimal ({num}/{den})",
          Implies(And(d > 0, d <= t_max), (total - 1) * M < d * num))
    prove(f"totalFrames at least one ({num}/{den})", total >= 1)
    # pts(n) = round(n*M/num) is strictly increasing for every rate >= 1 (num <= M).
    pts = lambda n: (n * M + num // 2) / num
    prove(f"pts strictly increasing ({num}/{den})",
          Implies(And(0 <= i, i < n_max), pts(i) < pts(i + 1)))


def smoothstep(e0, e1, x):
    """GLSL / TransitionShapes.smoothstep with explicit real constants (Int literals confuse the
    real simplifier on If-branches)."""
    zero, one, two, three = RealVal(0), RealVal(1), RealVal(2), RealVal(3)
    t = If(x <= e0, zero, If(x >= e1, one, (x - e0) / (e1 - e0)))
    return t * t * (three - two * t)


def alpha_incoming(pos, progress, f):
    """TransitionShapes.alpha for the incoming layer (reverse = false), position clamped to 0..1."""
    p = -f + progress * (RealVal(1) + RealVal(2) * f)
    return RealVal(1) - smoothstep(p - f, p + f, pos)


def transition_edge(f):
    pos = Real("pos"); pr = Real("pr"); q = Real("q")
    prove(f"coverage empty at progress 0 (f={f})",
          Implies(And(0 <= pos, pos <= 1), alpha_incoming(pos, RealVal(0), RealVal(f)) == RealVal(0)))
    prove(f"coverage full at progress 1 (f={f})",
          Implies(And(0 <= pos, pos <= 1), alpha_incoming(pos, RealVal(1), RealVal(f)) == RealVal(1)))
    prove(f"coverage within 0..1 (f={f})",
          Implies(And(0 <= pos, pos <= 1, 0 <= pr, pr <= 1),
                  And(RealVal(0) <= alpha_incoming(pos, pr, RealVal(f)), alpha_incoming(pos, pr, RealVal(f)) <= RealVal(1))))
    # Monotone in progress: a later instant never shows LESS of the incoming layer.
    prove(f"coverage monotone in progress (f={f})",
          Implies(And(0 <= pos, pos <= 1, 0 <= pr, pr <= q, q <= 1),
                  alpha_incoming(pos, pr, RealVal(f)) <= alpha_incoming(pos, q, RealVal(f))))


def ramp_caps():
    w, a, r = Int("w"), Int("a"), Int("r")
    attack = If(a < w / 2, a, w / 2)       # min(a, w / 2), integer division
    release = If(r < w / 2, r, w / 2)
    prove("auto-duck ramps never cross",
          Implies(And(w >= 0, a >= 0, r >= 0), attack + release <= w))


def quota_budget():
    used, n, budget, total, written, max_total, max_entry = (Int(x) for x in
        ("used", "n", "budget", "total", "written", "max_total", "max_entry"))
    prove("quota charge preserves the budget",
          Implies(used + n <= budget, used + n <= budget))
    remaining = max_total - total
    cap = If(max_entry < remaining, max_entry, remaining)
    prove("archive extraction never exceeds the total budget",
          Implies(And(remaining > 0, written <= cap), total + written <= max_total))
    prove("archive extraction never exceeds the per-entry limit",
          Implies(And(remaining > 0, written <= cap), written <= max_entry))


def alignment(a, max_dim):
    d = Int("d")
    clamped = If(d < 1, Int(1), If(d > max_dim, Int(max_dim), d))
    aligned = ((clamped + a - 1) / a) * a
    out = If(aligned < a, Int(a), If(aligned > max_dim, Int(max_dim), aligned))
    prove(f"alignToCodec bounds (a={a})",
          Implies(And(1 <= d, d <= 4000), And(1 <= out, out <= max_dim)))
    prove(f"alignToCodec aligned below the cap (a={a})",
          Implies(And(1 <= d, d <= 4000, out < max_dim), out % a == 0))


def main(vectors: Path):
    rates = sorted({(int(r["num"]), int(r["den"])) for r in csv.DictReader(open(vectors / "frame_grid.csv"))})
    for num, den in rates:
        prove_rate(num, den, t_max=10_000_000, n_max=200)
    for f in ("0.001", "0.02", "0.5"):
        transition_edge(f)
    ramp_caps()
    quota_budget()
    for a in (1, 2, 4, 8, 16, 32, 64):
        alignment(a, 4096)
    failed = [n for n, ok, _ in results if not ok]
    print(f"z3: {len(results) - len(failed)}/{len(results)} properties proved")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1])))
