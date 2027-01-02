# ClipForge — changes (current phase: editor UX redesign, 2027-01-02 — pass 2 appended)

Paths under `feature/src/main/kotlin/app/clipforge/feature/editor/` unless noted.

| File | Change |
|---|---|
| `EditorToolCatalog.kt` | NEW. The single table of tools per clip kind (video, image, overlay, audio, text, subtitle) and project tools; strip fitting with the `More` overflow; grouping; clip-only predicate. |
| `EditorLayout.kt` | NEW. Pure arithmetic: zone height, preview minimum, strip cell count, zoom stepping / percent / fit. |
| `AddTarget.kt` | NEW. What the single add button adds (10 targets with labels). |
| `TimelineZoomControl.kt` | NEW. Zoom value + its three callbacks, passed as one unit. |
| `EditorToolStrip.kt` | NEW (replaces `EditorToolBar.kt`). Contextual strip with equal cells (add button first when nothing is selected, selection chip with deselect, active-tool highlight, playhead-aware Split), the "More" grid, the add sheet, tool icons / labels / titles, `runTool`. |
| `EditorToolBar.kt` | DELETED. Its scrolling mixed toolbar, the PiP / music / text / subtitle / sticker / draw / cutout buttons and the in-sheet pill switcher are superseded by the strip, the add sheet and the "More" grid. |
| `EditorMediaPickers.kt` | NEW. Every activity-result launcher of the editor (video, photo, overlay, music, audio-from-video, subtitle file, cutout, subtitle export VTT/SRT) and the persistable-grant helper, moved out of `EditorScreen`. |
| `TimelineHeader.kt` | NEW. `− 100% +` zoom stepper (percentage = fit), snap toggle, frame stepping — replaces the zoom / snap / frame items of the old transport menu. |
| `ToolSheet.kt` | Header shows the edited kind as a chip plus the title; the pill switcher and the navigation-bar padding are removed; the sheet takes the height of the editor's bottom zone instead of a 180–340dp content range. |
| `EditorTransportRow.kt` | Only timecode, play, undo / redo, fullscreen; the `⋮` view menu and its zoom / snap parameters are gone. |
| `EditorPreviewStage.kt` | The floating Tracks button is removed (Tracks is a project tool in the strip); the layer frame overlay receives `handlesVisible = activeTool == TRANSFORM`; doc of the stable-zone contract. |
| `PipHandleOverlay.kt` | New `handlesVisible` parameter: outside Transform mode only the tap layer is installed and nothing is drawn; taps go through `tapLayerAtCanvasPoint`; `UnselectedPipTapLayer` renamed `CanvasTapLayer`. |
| `EditorViewModel.kt` | NEW `tapLayerAtCanvasPoint(x, y)`: selects the layer under the tap and opens the Transform tool for a movable layer. |
| `EditorScreen.kt` | Rewritten as three zones (preview / transport / fixed bottom zone); `TimelineZone` (header + timeline + strip) and `ToolZone` (sheet + strip); the add and "More" modal sheets; back order sheet → tool → selection → fullscreen → leave; the timeline FAB is removed; launchers come from `rememberEditorMediaPickers`. |
| `panels/TransformPanel.kt` | `live()` is built from the sampled transform (crop and flip survive slider drags and reset — BUG-01); drag hint under the Arrange tab for movable clips. |
| `../res/values/strings.xml`, `values-ar/strings.xml` | +10 strings each: add sheet title / subtitle file / overlay / more row, four tool-group titles, transform drag hint, timeline zoom level description. |
| `Tests/feature/test/.../editor/EditorToolCatalogTest.kt` | NEW, 15 tests: kind → tool membership, uniqueness, strip fitting and overflow, grouping, spec lookup, clip-only set. |
| `Tests/feature/test/.../editor/EditorLayoutTest.kt` | NEW, 9 tests: zone height floors / cap, preview minimum, strip cells, zoom stepping, percent, fit parity. |
| `Tests/feature/test/.../editor/EditorPreviewTapTest.kt` | NEW, 3 Robolectric tests: movable-layer tap opens Transform, main-video tap does not, cycling tap keeps it open. |
| `documents/*` | NEW report set (the project had none). |

## Pass 2 — folded panels (2027-01-02)

| File | Change |
|---|---|
| `core-ui/.../components/StudioComponents.kt` | NEW `StudioCollapsibleSection`: a 48dp folding header (title, accent dot while a used group is folded, optional trailing action) around a group of controls. |
| `core-ui/src/main/res/values*/strings.xml` | +2 strings each: the section's expanded / collapsed state description. |
| `editor/panels/AudioPanel.kt` | Rewritten: volume + presets first; the two add-music buttons are gone (the add button owns them); fades and audio effects are folded groups that open at once when the clip uses them; signature is now `(state, viewModel)`. |
| `editor/panels/LayersPanel.kt` | Four folded groups instead of one long column: blend mode, mask, chroma key, background removal — each with its "remove" action in the header, open at once when in use. |
| `editor/panels/ChromaKeySection.kt`, `BackgroundRemovalSection.kt` | Their own title / divider lines are gone (the folding header carries them). |
| `editor/panels/TrimPanel.kt` | The eight frame-nudge buttons sit in a folded "Frame-level trim" group (closed by default). |
| `editor/panels/SubtitlesPanel.kt` | The import button is gone (the add button owns it); signature loses `onImport` and `state`. |
| `editor/panels/TextPanel.kt` | Three visible segments — Text (family, pills, size, duration), Style (colour, alignment, stroke, shadow), Animation — instead of a five-way dropdown; duration moved from its own tab into Text. |
| `editor/EditorScreen.kt` | Call sites follow the new `AudioPanel` / `SubtitlesPanel` signatures. |
| `feature/src/main/res/values*/strings.xml` | +`fades`, +`text_style_tab`; −`view_options`, −`add_pip`, −`add_music_from_device`, −`import_srt_vtt` (all unreferenced now). |
| `Tests/feature/test/.../editor/PanelSectionsTest.kt` | NEW, 6 Robolectric tests: headers fold / unfold, a used group opens at once, audio panel starts on volume, no import buttons. |
