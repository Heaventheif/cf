# ClipForge — open issues

Grouped by category, newest first. Severity H / M / L. Every row carries component, path +
symbol, evidence, expected behaviour, cause, status and next action (fields are merged in the
short form where a value is obvious).

## DEV — needs a device or emulator

| ID | Sev | Component · path | Finding | Status · next action |
|---|---|---|---|---|
| DEV-01 | H | Editor layout · `feature/.../editor/EditorScreen.kt` (`BoxWithConstraints` → `EditorLayout.zoneHeight`) | The fixed-zone layout is only proven by arithmetic (`EditorLayoutTest`) and compilation; on-device zone heights, the letterboxed preview size and the tool-sheet body height on 360×640 and 411×891 phones are unobserved. Expected: the preview keeps one size in every mode and at least one lane stays visible. | OPEN — run on an Android 16 device/emulator at both sizes; record the measured dp values in `VERIFICATION.md`. |
| DEV-02 | M | Tool strip · `editor/EditorToolStrip.kt` | Cells are `EditorLayout.stripCells`-wide (≥60dp) with one-line captions; Arabic captions ("استخراج الصوت…") may ellipsize in the strip and in add tiles (two lines allowed). | OPEN — check Arabic captions on device; shorten labels if any ellipsizes in the strip. |
| DEV-03 | M | Preview overlays · `editor/PipHandleOverlay.kt` (`handlesVisible`), `EditorViewModel.tapLayerAtCanvasPoint` | JVM tests prove the tap rule's state changes; the gesture feel (tap vs. drag discrimination with the new tap-only layer) is unverified on a touchscreen. | OPEN — device check: tap a text/overlay layer → Transform opens with handles; tap the main video → selection only; tap empty lane → deselect. |
| DEV-05 | M | Folded panels · `editor/panels/*` (`StudioCollapsibleSection`) | The fold / unfold behaviour is JVM verified on Robolectric; the folded headers' look, the accent dot and the body height of the three-segment text panel on a 360×640 phone are unobserved. | OPEN — device check: open Audio / Blend & mask / Trim on a small phone; every header visible without scrolling, the text panel's Text segment scrolls at most a little. |
| DEV-04 | L | Modal sheets · `EditorToolStrip.kt` (`AddMediaSheet`, `ToolPickerSheet`) | `ModalBottomSheet` inset handling with edge-to-edge (targetSdk 36 enforces it) is unverified on device. | OPEN — device check: the add sheet clears the navigation bar; Back closes it. |

## BUG

| ID | Sev | Component · path | Finding | Status · next action |
|---|---|---|---|---|
| BUG-01 | H | Transform panel · `editor/panels/TransformPanel.kt` (`live()`) | Evidence: `live()` built a fresh `Transform` (crop = full frame, flip = false) for every slider drag and the reset, so moving a cropped clip committed a transform that lost its crop and flip. Expected: sliders change only what they show. Cause: constructor defaults. | IMPLEMENTED, JVM VERIFIED (`PanelRoundFixesTest` 7/7 after the change) — a device check of a cropped PiP clip stays open under DEV-03. |

## DEBT

| ID | Sev | Component · path | Finding | Status · next action |
|---|---|---|---|---|
| DEBT-01 | L | Resources · `feature/src/main/res/values*/strings.xml` | Closed in pass 2: `view_options`, `add_pip`, `add_music_from_device` and `import_srt_vtt` were removed once unreferenced. | CLOSED (no code change beyond the removal) — archive at phase end. |
| DEBT-02 | L | Formatting · pre-existing editor files | The seven pre-existing files touched this phase failed the ktfmt check before the change and still do (project policy: advisory). | OPEN — reformat in a separately scoped formatting unit. |
| DEBT-03 | L | Layout · landscape / tablets | `EditorLayout` targets portrait phones; in landscape the zone falls to its 208dp minimum and the preview becomes short. | OPEN — decide whether the editor should lock portrait or get a two-pane layout. |

## TEST

| ID | Sev | Component · path | Finding | Status · next action |
|---|---|---|---|---|
| TEST-01 | L | Editor UI · `Tests/feature/test/.../editor/` | No Compose UI test drives the strip / add sheet / "More" grid or the text panel's three segments (panels' folded sections are covered by `PanelSectionsTest`). | OPEN — add a Robolectric compose test that selects a clip and asserts the strip's cells by label. |
