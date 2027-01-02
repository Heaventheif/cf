# ClipForge — architecture snapshot

Modules (unchanged this phase): `:core-model` (pure Kotlin model + commands), `:core-ui` (theme
"Studio Graphite", `Cf*` / `Studio*` components), `:media` (GL preview + export engine, no UI
toolkit), `:data` (Room repository), `:feature` (editor, home, export, settings screens),
`:app` (composition root). Allowed edges are enforced by `./gradlew depCheck`; layer imports by
`./gradlew boundaryCheck`.

## Editor layout (phone portrait)

```
top bar        back · project name + autosave · export                 (fixed)
preview        the ONLY elastic zone; video letterboxed to the canvas  (constant per size)
transport      timecode · play · undo / redo · fullscreen              48dp
bottom zone    timeline header + timeline        OR  tool sheet        fixed: EditorLayout.zoneHeight
               contextual tool strip (always the last row)            76dp
```

`EditorLayout.zoneHeight` gives the zone everything left after a full-width 16:9 preview, never
more than half the height, clamped to 208–330dp. Because the zone height does not depend on
which of its two contents is shown, opening a tool never resizes the preview.

## Editor sources of this phase

| File | Responsibility |
|---|---|
| `editor/EditorToolCatalog.kt` | The one table: tools per clip kind, project tools, strip fitting, groups, clip-only panels |
| `editor/EditorLayout.kt` | Pure zone / cell / zoom arithmetic (JVM tested) |
| `editor/EditorToolStrip.kt` | The strip, the "More" grid, the add sheet, tool icons / labels |
| `editor/AddTarget.kt`, `editor/TimelineZoomControl.kt` | Small value types used across files |
| `editor/EditorMediaPickers.kt` | Every activity-result launcher of the add button + subtitle export |
| `editor/TimelineHeader.kt` | Zoom stepper, snap toggle, frame stepping |
| `editor/ToolSheet.kt` | Fixed-size dock for an open tool (kind chip, title, check, scrolling body) |
| `editor/EditorScreen.kt` | Zones, sheets, back order, launchers wiring |
| `editor/PipHandleOverlay.kt`, `editor/EditorPreviewStage.kt` | On-canvas frame only in Transform mode; tap rule |
| `core-ui/.../StudioComponents.kt` (`StudioCollapsibleSection`) | The folding group every long panel is built from |

## Binding decisions

- **D-UX-01 Stable preview.** The preview keeps its size in every editor mode; only fullscreen
  changes it. Any new bottom-row control must live inside the fixed zone or the timeline header.
- **D-UX-02 One add button.** All additions go through `AddTarget` and the add sheet; no per-type
  add buttons on the strip or beside the timeline.
- **D-UX-03 Tools follow the selection.** `EditorToolCatalog` is the only place that decides which
  tool a kind gets; the strip never scrolls — it drops to the "More" grid.
- **D-UX-04 Frames on demand.** On-canvas frames/handles exist only while the Transform tool is
  open (`UiState.activeTool == Tools.TRANSFORM`); a preview tap on a movable layer opens it.
- **D-UX-05 Zoom by percentage.** Timeline zoom is the `− % +` stepper (and pinch); property
  sliders (volume, opacity, speed) stay sliders.
- **D-UX-06 Transform sliders preserve fields they do not show.** `TransformPanel.live()` is
  built from the sampled transform, so crop and flip survive a slider drag and a reset.
- **D-UX-07 Long panels fold.** A panel with more than about three controls groups them in
  `StudioCollapsibleSection`s; a group in use opens at once and shows the accent dot while
  folded. Panels never carry add-media buttons — the single add button owns additions.

## Standing requirements

- `AGENT.md` governs every change: no release builds without authorization, tests live under
  `Tests/`, report content in English inside `documents/`.
- Accessibility: every strip cell, header button and add tile keeps a 48dp touch target and a
  text label or content description.
