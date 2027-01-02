# ClipForge — project report

**Current phase:** Editor UX redesign (phone-first, contextual tools, stable preview, single add button) — 2027-01-02.

## True now

- The editor is laid out in three vertical zones; the preview is the only elastic one and keeps
  its size while the timeline or a tool sheet is shown (see `ARCHITECTURE.md` D-UX-01).
- One add button (first strip cell while nothing is selected, also the empty-project action) adds
  video, photo, text, a subtitle file or music; overlays, stickers, draw, cutout and
  audio-from-video sit in the same sheet's secondary row (D-UX-02).
- The tool strip shows only the tools of the selected clip's kind (or the project tools), in equal
  cells that never scroll or overlap; the overflow cell opens a grouped "More" grid (D-UX-03).
- On-canvas frames and handles appear only while the Transform tool is open; tapping a movable
  layer on the preview opens it, tapping the main video merely selects it (D-UX-04).
- Timeline zoom is a `− 100% +` stepper in the timeline header; the percentage fits the whole
  project (D-UX-05).
- Transform sliders keep the clip's crop and flip (BUG-01 fixed in code, JVM verified).
- Long tool panels fold: audio (volume first, fades / effects folded), blend & mask (four folded
  groups), trim (frame nudges folded); the text panel shows three visible segments (D-UX-07).
- `:feature`, `:core-ui` and `:app` compile, detekt adds no finding, `depCheck` / `boundaryCheck`
  pass, and 104 JVM tests in 12 editor classes pass (`VERIFICATION.md`).

## Not true / unverified

- No device or emulator run: layout on real phones, RTL rendering, touch behaviour of the strip
  and sheets, and the preview's visual stability are **NOT VERIFIED** (`ISSUES.md` DEV-01…DEV-05).
- No APK/AAB was built, installed or signed (not requested).
- The full test suites of every module were not re-run; only the 12 editor classes listed in
  `VERIFICATION.md` were executed against the changed code.
- The pre-existing files touched by this phase already failed the ktfmt check before the change
  and still do (advisory policy); the new files conform (`VERIFICATION.md`).

## Work units

| ID | Unit | Status |
|---|---|---|
| WU-1 | Tool catalog (`EditorToolCatalog`): kind → tools, strip fitting, groups | DONE |
| WU-2 | Contextual strip, "More" grid, add sheet (`EditorToolStrip`, `AddTarget`) | DONE |
| WU-3 | Fixed-zone layout, timeline header, transport row (`EditorScreen`, `EditorLayout`, `TimelineHeader`) | DONE |
| WU-4 | Preview: handles only in Transform, preview tap rule, crop-safe sliders (`PipHandleOverlay`, `EditorPreviewStage`, `TransformPanel`, `EditorViewModel`) | DONE (JVM verified; device check open → DEV-01) |
| WU-5 | Strings (EN + AR), report set, tests | DONE |
| WU-6 | Pass 2: folding sections, simpler audio / layers / trim / subtitles / text panels | DONE (JVM verified; device check open → DEV-05) |

## Top blockers

- Device verification (`DEV-01`…`DEV-05`) needs a phone or emulator running Android 16 (minSdk 36).

## Links

`ARCHITECTURE.md` · `ISSUES.md` · `PITFALLS.md` · `VERIFICATION.md` · `CHANGES.md` · `HISTORY.md`
