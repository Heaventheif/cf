# ClipForge — history

Append-only. One entry per phase; facts are never rewritten.

## 2027-01-02 — Editor UX redesign (phone-first)

- **Scope:** simpler, phone-sized editor: stable preview, contextual tool strip per clip kind,
  one add button (video / photo / text / subtitle file / music), zoom as `− 100% +`, on-canvas
  frames only while transforming, crop-safe transform sliders.
- **Changed:** 9 new source files, 7 modified, 1 deleted (`EditorToolBar.kt`), 10 strings ×2
  locales, 3 test classes — see `CHANGES.md`.
- **Verified:** L1 (detekt no new finding, ktfmt on new files, depCheck, boundaryCheck) and L2
  (feature + app compile, 82 JVM tests / 9 editor classes) — `VERIFICATION.md`. L3–L5 not run.
- **Closed this phase:** BUG-01 (transform sliders dropped crop / flip) — fixed in
  `TransformPanel.live()`, evidence `PanelRoundFixesTest` 7/7 and V-08.
- **Open:** DEV-01…DEV-04 (device checks), DEBT-01…03, TEST-01 — `ISSUES.md`.

## 2027-01-02 — Editor UX redesign, pass 2 (folded panels)

- **Scope:** simpler tool panels: `StudioCollapsibleSection` (core-ui), audio panel without
  add buttons and with folded fades / effects, four folded groups in blend & mask, folded
  frame nudges in trim, subtitles panel without the import button, text panel as three visible
  segments; four unreferenced strings removed.
- **Verified:** L1 (detekt on core-ui + feature, ktfmt on the new test) and L2 (compile, 104
  JVM tests / 12 editor classes) — `VERIFICATION.md` V-12…V-16. L3–L5 not run.
- **Open:** DEV-01…DEV-05, DEBT-02, DEBT-03, TEST-01 — `ISSUES.md`.
