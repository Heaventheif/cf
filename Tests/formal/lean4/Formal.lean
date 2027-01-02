/-
Formal proofs for ClipForge's pure integer math (Tests/formal/README.md).

Proved with plain Lean 4 (core library only, no Mathlib). Every definition mirrors a
production function; the Kotlin `-floorDiv(-a, b)` idiom (ceiling division for `a ≥ 0`,
`b > 0`, exactly how `FrameTimeMath` documents it) is written here as `(a + b - 1) / b`.

  ceilDiv, frameDurationUs, frameStartUs, frameIndexAt, frameTimestampUs, totalFrames
      ↔ app.clipforge.core.model.timeline.FrameTimeMath
  rampSum_le_window           ↔ app.clipforge.core.model.audio.AutoDuck.Window (ramp caps)
  remainingBudget             ↔ app.clipforge.data.archive.ProjectArchiveIO.readStreaming (budget)
  alignDimension_spec         ↔ app.clipforge.core.model.export.EncoderConfigPolicy.alignDimension
  lenientLookup               ↔ app.clipforge.core.model.serialization.LenientEnumSerializer
-/

set_option autoImplicit false
set_option linter.unusedVariables false

/-! ### Ceiling division -/

def ceilDiv (a b : Nat) : Nat := (a + b - 1) / b

theorem ceilDiv_eq (a b : Nat) : ceilDiv a b = (a + b - 1) / b := rfl

/-- `q * b + r = a + b - 1` with `r < b`: the division identity in the form omega can use. -/
theorem ceilDiv_identity (a b : Nat) (hb : 0 < b) :
    ceilDiv a b * b + (a + b - 1) % b = a + b - 1 := by
  rw [ceilDiv_eq]
  have h := Nat.div_add_mod (a + b - 1) b
  rw [Nat.mul_comm] at h
  exact h

theorem ceilDiv_mod_lt (a b : Nat) (hb : 0 < b) : (a + b - 1) % b < b := Nat.mod_lt _ hb

/-- A ceiling multiple never sits below its argument (`frameDurationUs * num >= 1e6 * den`). -/
theorem ceilDiv_covers {a b : Nat} (hb : 0 < b) : a ≤ ceilDiv a b * b := by
  have hid := ceilDiv_identity a b hb
  have hlt := ceilDiv_mod_lt a b hb
  omega

/-- A ceiling multiple sits less than one divisor above a positive argument. -/
theorem ceilDiv_tight {a b : Nat} (hb : 0 < b) (ha : 0 < a) : ceilDiv a b * b < a + b := by
  have hid := ceilDiv_identity a b hb
  have hlt := ceilDiv_mod_lt a b hb
  have hcov := ceilDiv_covers (a := a) hb
  omega

theorem ceilDiv_mono {a a' b : Nat} (h : a ≤ a') : ceilDiv a b ≤ ceilDiv a' b := by
  unfold ceilDiv
  exact Nat.div_le_div_right (by omega)

theorem ceilDiv_zero (b : Nat) : ceilDiv 0 b = 0 := by
  unfold ceilDiv
  cases b with
  | zero => rfl
  | succ n =>
    show (0 + (n + 1) - 1) / (n + 1) = 0
    rw [Nat.zero_add]
    exact Nat.div_eq_of_lt (by show n + 1 - 1 < n + 1; omega)

/-! ### FrameTimeMath -/

/-- `M` is the number of microseconds a rate's denominator spans (`1e6 * den`). -/
abbrev microsPerSecond : Nat := 1_000_000

def frameDurationUs (num den : Nat) : Nat := ceilDiv (microsPerSecond * den) num
def frameStartUs (i num den : Nat) : Nat := ceilDiv (i * microsPerSecond * den) num
def frameIndexAt (t num den : Nat) : Nat := t * num / (microsPerSecond * den)
def frameTimestampUs (n num den : Nat) : Nat := (n * microsPerSecond * den + num / 2) / num
def totalFrames (d num den : Nat) : Nat := max 1 (ceilDiv (d * num) (microsPerSecond * den))

variable {num den : Nat}

theorem micros_pos (hden : 0 < den) : 0 < microsPerSecond * den := Nat.mul_pos (by decide) hden

/-- `frameDurationUs` is a whole-microsecond period that never steps past a frame boundary. -/
theorem frameDurationUs_covers (hnum : 0 < num) (hden : 0 < den) :
    microsPerSecond * den ≤ frameDurationUs num den * num :=
  ceilDiv_covers hnum

/-- One period is never a whole microsecond longer than needed. -/
theorem frameDurationUs_tight (hnum : 0 < num) (hden : 0 < den) :
    frameDurationUs num den * num < microsPerSecond * den + num :=
  ceilDiv_tight hnum (micros_pos hden)

/-- Frame starts strictly increase for every rate up to 1 000 000 fps. -/
theorem frameStartUs_strict_mono (hnum : 0 < num) (hden : 0 < den)
    (hle : num ≤ microsPerSecond * den) (i : Nat) :
    frameStartUs i num den < frameStartUs (i + 1) num den := by
  have hcov := ceilDiv_covers (a := (i + 1) * microsPerSecond * den) (b := num) hnum
  have hid := ceilDiv_identity (i * microsPerSecond * den) num hnum
  have hlt := ceilDiv_mod_lt (i * microsPerSecond * den) num hnum
  have hsplit : (i + 1) * microsPerSecond * den = i * microsPerSecond * den + microsPerSecond * den := by
    rw [Nat.add_mul, Nat.one_mul, Nat.add_mul]
  unfold frameStartUs
  -- c1 * num ≤ i M + num - 1 < i M + M den = (i + 1) M ≤ c2 * num, then cancel num
  have hmul : ceilDiv (i * microsPerSecond * den) num * num <
      ceilDiv ((i + 1) * microsPerSecond * den) num * num := by omega
  exact Nat.lt_of_mul_lt_mul_right hmul

/-- Snapping never moves past `t`: the start of the frame containing `t` is at or before `t`. -/
theorem snapToFrame_le (hnum : 0 < num) (hden : 0 < den) (t : Nat) :
    frameStartUs (frameIndexAt t num den) num den ≤ t := by
  have hM := micros_pos hden
  have hid := ceilDiv_identity (frameIndexAt t num den * microsPerSecond * den) num hnum
  have hlt := ceilDiv_mod_lt (frameIndexAt t num den * microsPerSecond * den) num hnum
  have hself : frameIndexAt t num den * (microsPerSecond * den) ≤ t * num :=
    Nat.div_mul_le_self (t * num) (microsPerSecond * den)
  have hself' : frameIndexAt t num den * microsPerSecond * den ≤ t * num := by
    rw [← Nat.mul_assoc] at hself; exact hself
  unfold frameStartUs
  -- q * num ≤ k * M + num - 1 ≤ t * num + num - 1 < (t + 1) * num  ⇒  q < t + 1
  have hq : frameIndexAt t num den * microsPerSecond * den + num - 1 < (t + 1) * num := by
    rw [Nat.succ_mul]; omega
  apply Nat.lt_succ_iff.mp
  exact (Nat.div_lt_iff_lt_mul hnum).2 hq

/-- Round trip: the frame index of a frame start is that frame. -/
theorem frameIndexAt_frameStartUs (hnum : 0 < num) (hden : 0 < den)
    (hle : num ≤ microsPerSecond * den) (i : Nat) :
    frameIndexAt (frameStartUs i num den) num den = i := by
  have hM := micros_pos hden
  have hcov := ceilDiv_covers (a := i * microsPerSecond * den) (b := num) hnum
  have hid := ceilDiv_identity (i * microsPerSecond * den) num hnum
  have hlt := ceilDiv_mod_lt (i * microsPerSecond * den) num hnum
  have hsplit : (i + 1) * microsPerSecond * den = i * microsPerSecond * den + microsPerSecond * den := by
    rw [Nat.add_mul, Nat.one_mul, Nat.add_mul]
  unfold frameIndexAt frameStartUs
  -- i * (M * den) ≤ q * num  and  q * num < (i + 1) * (M * den), then cancel.
  have hid := ceilDiv_identity (i * microsPerSecond * den) num hnum
  have hlt := ceilDiv_mod_lt (i * microsPerSecond * den) num hnum
  have hlow : i * (microsPerSecond * den) ≤ ceilDiv (i * microsPerSecond * den) num * num :=
    calc i * (microsPerSecond * den)
        = i * microsPerSecond * den := (Nat.mul_assoc i microsPerSecond den).symm
      _ ≤ _ := hcov
  have e1 : (i + 1) * (microsPerSecond * den) = (i + 1) * microsPerSecond * den :=
    (Nat.mul_assoc (i + 1) microsPerSecond den).symm
  have e2 : (i + 1) * microsPerSecond * den = i * microsPerSecond * den + microsPerSecond * den := by
    rw [Nat.add_mul, Nat.one_mul, Nat.add_mul]
  have hhigh : ceilDiv (i * microsPerSecond * den) num * num < (i + 1) * (microsPerSecond * den) := by
    rw [e1, e2]
    omega
  exact Nat.div_eq_of_lt_le (k := i) hlow hhigh

/-- The export grid always has at least one frame. -/
theorem totalFrames_pos (d : Nat) : 0 < totalFrames d num den := by
  unfold totalFrames; omega

/-- The grid covers the whole duration. -/
theorem totalFrames_covers (hnum : 0 < num) (hden : 0 < den) (d : Nat) :
    d * num ≤ totalFrames d num den * (microsPerSecond * den) := by
  have hM := micros_pos hden
  have h := ceilDiv_covers (a := d * num) (b := microsPerSecond * den) hM
  have hmax := Nat.mul_le_mul_right (microsPerSecond * den) (Nat.le_max_right 1 (ceilDiv (d * num) (microsPerSecond * den)))
  unfold totalFrames
  omega

/-- The grid adds no whole frame beyond a positive duration. -/
theorem totalFrames_minimal (d : Nat) (hnum : 0 < num) (hden : 0 < den) (hd : 0 < d) :
    (totalFrames d num den - 1) * (microsPerSecond * den) < d * num := by
  have hM := micros_pos hden
  have hpos : 0 < d * num := Nat.mul_pos hd hnum
  have h := ceilDiv_tight (a := d * num) (b := microsPerSecond * den) hM hpos
  have hcov := ceilDiv_covers (a := d * num) (b := microsPerSecond * den) hM
  have hone : 1 ≤ ceilDiv (d * num) (microsPerSecond * den) := by
    have := (Nat.le_div_iff_mul_le hM (x := 1) (y := d * num + microsPerSecond * den - 1)).2
    rw [ceilDiv_eq]; omega
  unfold totalFrames
  have himax : max 1 (ceilDiv (d * num) (microsPerSecond * den)) = ceilDiv (d * num) (microsPerSecond * den) :=
    Nat.max_eq_right hone
  rw [himax]
  have hsplit : (ceilDiv (d * num) (microsPerSecond * den) - 1) * (microsPerSecond * den) =
      ceilDiv (d * num) (microsPerSecond * den) * (microsPerSecond * den) - microsPerSecond * den := by
    rw [Nat.sub_mul, Nat.one_mul]
  omega

/-- The output PTS grid is strictly increasing for every rate up to 1 000 000 fps. -/
theorem frameTimestampUs_strict_mono (hnum : 0 < num) (hden : 0 < den)
    (hle : num ≤ microsPerSecond * den) (n : Nat) :
    frameTimestampUs n num den < frameTimestampUs (n + 1) num den := by
  have hM := micros_pos hden
  have hsplit : (n + 1) * microsPerSecond * den = n * microsPerSecond * den + microsPerSecond * den := by
    rw [Nat.add_mul, Nat.one_mul, Nat.add_mul]
  -- q1 = pts(n+1): q1 * num + r = (n+1) M + num/2, r < num
  have hid := Nat.div_add_mod ((n + 1) * microsPerSecond * den + num / 2) num
  rw [Nat.mul_comm num] at hid
  have hlt : ((n + 1) * microsPerSecond * den + num / 2) % num < num := Nat.mod_lt _ hnum
  unfold frameTimestampUs
  apply (Nat.div_lt_iff_lt_mul hnum).2
  -- q1 * num = (n + 1) M + num/2 - r ≥ n M + M + num/2 - (num - 1) > n M + num/2
  omega

/-! ### Auto-duck: the two ramps never cross -/

/-- `min attack (w / 2) + min release (w / 2) ≤ w` for every window and ramp request. -/
theorem rampSum_le_window (w attack release : Nat) :
    min attack (w / 2) + min release (w / 2) ≤ w := by
  omega

/-! ### Archive import: the streaming budget is never exceeded -/

/-- `entryCap = min maxEntry (maxTotal - total)` and `written ≤ entryCap` keep the total in budget. -/
theorem remainingBudget (total written maxTotal maxEntry : Nat)
    (htotal : total ≤ maxTotal) (hwritten : written ≤ min maxEntry (maxTotal - total)) :
    total + written ≤ maxTotal ∧ written ≤ maxEntry := by
  have h1 := Nat.le_trans hwritten (Nat.min_le_right _ _)
  have h2 := Nat.le_trans hwritten (Nat.min_le_left _ _)
  omega

/-- `remaining <= 0` refuses the entry: no byte is written, the total stays in budget. -/
theorem budgetRefusedWhenExhausted (total maxTotal : Nat) (h : maxTotal - total = 0) :
    ∀ written : Nat, written ≤ maxTotal - total → written = 0 := by
  intro written hw
  omega

/-! ### Codec alignment -/

/-- Alignment floors at the alignment, caps at `maxDim`, and stays a multiple below the cap. -/
theorem alignDimension_spec (d a maxDim : Nat) (ha : 1 ≤ a) (hd1 : 1 ≤ d)
    (hmax : a ≤ maxDim) :
    1 ≤ max a (min maxDim ((d + a - 1) / a * a)) ∧
      max a (min maxDim ((d + a - 1) / a * a)) ≤ maxDim ∧
      (max a (min maxDim ((d + a - 1) / a * a)) < maxDim →
        max a (min maxDim ((d + a - 1) / a * a)) % a = 0) := by
  have hq : (d + a - 1) / a * a ≤ d + a - 1 := Nat.div_mul_le_self _ _
  have hdm0 := Nat.div_add_mod (d + a - 1) a
  rw [Nat.mul_comm] at hdm0
  have hmod : (d + a - 1) % a < a := Nat.mod_lt _ ha
  -- rounds up: d ≤ q * a
  have hge : d ≤ (d + a - 1) / a * a := by
    rcases Nat.lt_or_ge ((d + a - 1) / a * a) d with hlt | hge
    · exfalso
      omega
    · exact hge
  have hq1 : 1 ≤ (d + a - 1) / a := by
    apply (Nat.le_div_iff_mul_le (k := a) (x := 1) (y := d + a - 1) (by omega)).2
    omega
  have hamul : a ≤ (d + a - 1) / a * a :=
    calc a = 1 * a := (Nat.one_mul a).symm
      _ ≤ (d + a - 1) / a * a := Nat.mul_le_mul_right a hq1
  refine ⟨Nat.le_trans ha (Nat.le_max_left _ _), ?_, ?_⟩
  · exact Nat.max_le.2 ⟨hmax, Nat.min_le_left _ _⟩
  · intro hlt
    have halt : (d + a - 1) / a * a < maxDim := by
      rcases Nat.lt_or_ge ((d + a - 1) / a * a) maxDim with hlt | hge
      · exact hlt
      · exfalso
        have hcap : min maxDim ((d + a - 1) / a * a) = maxDim := Nat.min_eq_left hge
        -- here the cap binds, so the result is `max a maxDim`, which is at least `maxDim`
        rw [hcap] at hlt
        exact absurd (Nat.le_max_right a maxDim) (Nat.not_le.mpr hlt)
    rw [Nat.min_eq_right (Nat.le_of_lt halt), Nat.max_eq_right hamul]
    exact Nat.mul_mod_left _ _

/-! ### Lenient enum decoding -/

/-- A name that is not in the known list decodes to the fallback. -/
theorem lenientLookup {α : Type} [DecidableEq α] (fallback name : α) (known : List α)
    (h : name ∉ known) :
    ((known.find? (· == name)).getD fallback) = fallback := by
  have hnone : known.find? (· == name) = none := by
    apply List.find?_eq_none.2
    intro x hx hpx
    have hxe : x = name := by simpa using hpx
    apply h
    exact hxe ▸ hx
  simp [hnone]

/-! ### No unproved assumptions -/

#print axioms ceilDiv_covers
#print axioms ceilDiv_tight
#print axioms frameDurationUs_covers
#print axioms frameDurationUs_tight
#print axioms frameStartUs_strict_mono
#print axioms snapToFrame_le
#print axioms frameIndexAt_frameStartUs
#print axioms totalFrames_pos
#print axioms totalFrames_covers
#print axioms totalFrames_minimal
#print axioms frameTimestampUs_strict_mono
#print axioms rampSum_le_window
#print axioms remainingBudget
#print axioms budgetRefusedWhenExhausted
#print axioms alignDimension_spec
#print axioms lenientLookup
