package app.clipforge.feature.editor

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.MovieCreation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.clipforge.core.ui.components.CfEmptyState
import app.clipforge.core.ui.components.CfPrimaryButton
import app.clipforge.feature.R
import app.clipforge.feature.editor.panels.AudioPanel
import app.clipforge.feature.editor.panels.CanvasPanel
import app.clipforge.feature.editor.panels.CropPanel
import app.clipforge.feature.editor.panels.DrawPanel
import app.clipforge.feature.editor.panels.EffectsPanel
import app.clipforge.feature.editor.panels.KeyframesPanel
import app.clipforge.feature.editor.panels.LayersPanel
import app.clipforge.feature.editor.panels.MediaBinPanel
import app.clipforge.feature.editor.panels.RotatePanel
import app.clipforge.feature.editor.panels.SpeedPanel
import app.clipforge.feature.editor.panels.StickerPanel
import app.clipforge.feature.editor.panels.SubtitlesPanel
import app.clipforge.feature.editor.panels.TextPanel
import app.clipforge.feature.editor.panels.TracksPanel
import app.clipforge.feature.editor.panels.TransitionsPanel
import app.clipforge.feature.editor.panels.TransformPanel
import app.clipforge.feature.editor.panels.TrimPanel
import kotlinx.coroutines.flow.map

/**
 * Editor screen, built as three vertical zones:
 *
 *  1. the preview — the only elastic zone, so it keeps one size while the editor is used;
 *  2. the transport row (fixed): timecode, play, undo / redo, fullscreen;
 *  3. the bottom zone (fixed): the timeline or an open tool sheet, always above the SAME
 *     contextual tool strip.
 *
 * One add button (the first strip cell while nothing is selected) adds video, photo, text,
 * a subtitle file or music; the strip then shows only the tools of the selected clip's kind.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    projectId: String?,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onMissingMedia: () -> Unit = {},
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val viewModel: EditorViewModel = viewModel(factory = EditorViewModel.factory(
        androidx.compose.ui.platform.LocalContext.current, deps,
    ))
    val uiState by viewModel.uiState.collectAsState()
    // LIVE 60 Hz playhead: read ONLY inside draw scopes / small transport composables so
    // playback redraws the playhead + updates the timecodes without recomposing the whole
    // editor tree (the 20 Hz UiState.positionUs tick was the recomposition storm's source).
    val livePosition by viewModel.livePositionUs.collectAsState()
    // The mapped Flow is remembered: a Flow operator called directly in composition builds a
    // new Flow on every recomposition, which restarts collection and resets the state below.
    val showPerfFlow = remember(deps.settingsRepository) {
        deps.settingsRepository.settings.map { it.showPreviewPerf }
    }
    val showPerf by showPerfFlow.collectAsState(
        initial = app.clipforge.core.model.settings.AppSettingsDefaults.SHOW_PREVIEW_PERF,
    )
    val pickers = rememberEditorMediaPickers(viewModel)

    LaunchedEffect(projectId) {
        viewModel.loadProject(projectId)
    }
    // Leaving the editor screen cancels any live drag — its transient preview override must never
    // outlive the screen that started it (no orphaned live values, nothing committed).
    DisposableEffect(Unit) {
        onDispose { viewModel.cancelTransient() }
    }
    // Flush pending edits when the app is backgrounded (ON_STOP) — the flush runs in the
    // REPOSITORY's scope, which outlives this ViewModel (process death may follow at any
    // moment after stop). This is the "edit, background, kill" survival path.
    val stopLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(stopLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) viewModel.onStop()
        }
        stopLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { stopLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // One-shot navigation: consume the event so the redirect cannot repeat.
    LaunchedEffect(Unit) {
        viewModel.missingMediaEvent.collect {
            onMissingMedia()
            viewModel.consumeMissingMedia()
        }
    }
    // Returning from RelinkScreen does NOT re-run LaunchedEffect(projectId) — same id — so a
    // project that was never actually loaded (missing media → early return) would stay on the
    // empty screen forever.
    val relinkLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(relinkLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                !viewModel.uiState.value.hasProject
            ) {
                viewModel.reloadAfterRelink()
            }
        }
        relinkLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { relinkLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // rememberSaveable — the timeline zoom and snap choices survive rotation and process death.
    var snapEnabled by rememberSaveable { mutableStateOf(true) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    // The timeline's REAL viewport width (window minus the track label column) —
    // "Fit" zoom derives from THIS, not a hardcoded width that only fits one phone.
    var timelineViewportPx by remember { mutableStateOf(0f) }
    // "Fit" needs the SAME pixel basis the timeline is laid out with: TimelineView gets
    // pxPerSecond = (60f * zoom).dp, so the base is 60.dp in pixels.
    val baseTimelinePxPerSecond = with(LocalDensity.current) { 60.dp.toPx() }

    // Fullscreen preview: immersive, video + transport only.
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(fullscreen) {
        val window = (view.context as? Activity)?.window
        if (window != null) {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, view)
            if (fullscreen) {
                controller.systemBarsBehavior =
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            // Leaving this state — toggled back OR leaving the editor while
            // still fullscreen — must always restore the system bars.
            if (fullscreen) {
                (view.context as? Activity)?.window?.let { w ->
                    androidx.core.view.WindowCompat.getInsetsController(w, view)
                        .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            }
        }
    }
    // The two modal sheets of the strip: the add sheet and the "More" grid.
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showMore by rememberSaveable { mutableStateOf(false) }

    fun add(target: AddTarget) {
        showAdd = false
        when (target) {
            AddTarget.TEXT -> viewModel.openTool(Tools.TEXT)
            AddTarget.STICKERS -> viewModel.openTool(Tools.STICKER)
            AddTarget.DRAW -> viewModel.openTool(Tools.DRAW)
            else -> pickers.launch(target)
        }
    }

    // Back: close a sheet → close the open tool → clear selection → exit fullscreen → leave.
    BackHandler {
        when {
            showAdd || showMore -> {
                showAdd = false
                showMore = false
            }
            uiState.activeTool != null -> viewModel.closeTool()
            uiState.selectedClipId != null -> viewModel.selectClip(null)
            fullscreen -> fullscreen = false
            else -> onBack()
        }
    }

    Scaffold(
        topBar = {
            EditorTopBar(
                uiState = uiState,
                onBack = onBack,
                onExport = onExport,
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // The preview keeps at least a full-width 16:9 frame; the zone takes the rest.
            val zoneHeight = EditorLayout.zoneHeight(
                maxHeight.value,
                EditorLayout.previewMinHeight(maxWidth.value),
            ).dp
            Column(modifier = Modifier.fillMaxSize()) {
                EditorPreviewStage(
                    uiState = uiState,
                    viewModel = viewModel,
                    showPerf = showPerf,
                    fullscreen = fullscreen,
                    onExitFullscreen = { fullscreen = false },
                )

                if (!uiState.hasProject) {
                    CfEmptyState(
                        icon = Icons.Outlined.MovieCreation,
                        title = stringResource(R.string.no_video_yet),
                        body = stringResource(R.string.editor_empty_timeline),
                        modifier = Modifier.weight(1f),
                    ) {
                        CfPrimaryButton(
                            text = stringResource(R.string.add_media),
                            onClick = { showAdd = true },
                            enabled = !uiState.importing,
                            icon = Icons.Default.Add,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else if (!fullscreen) {
                    EditorTransportRow(uiState, viewModel, onFullscreen = { fullscreen = true })
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(zoneHeight),
                    ) {
                        val tool = uiState.activeTool
                        if (tool == null) {
                            TimelineZone(
                                uiState = uiState,
                                viewModel = viewModel,
                                livePosition = livePosition,
                                zoomControl = TimelineZoomControl(
                                    zoom = zoom,
                                    onStep = { zoom = EditorLayout.stepZoom(zoom, it) },
                                    onFit = {
                                        zoom = EditorLayout.fitZoom(
                                            uiState.durationUs, timelineViewportPx, baseTimelinePxPerSecond,
                                        )
                                    },
                                    onPinch = { factor ->
                                        zoom = (zoom * factor).coerceIn(EditorLayout.MIN_ZOOM, EditorLayout.MAX_ZOOM)
                                    },
                                ),
                                snapEnabled = snapEnabled,
                                onToggleSnap = { snapEnabled = !snapEnabled },
                                onViewportWidth = { timelineViewportPx = it },
                                onAdd = { showAdd = true },
                                onMore = { showMore = true },
                            )
                        } else {
                            ToolZone(
                                tool = tool,
                                uiState = uiState,
                                viewModel = viewModel,
                                pickers = pickers,
                                onAdd = { showAdd = true },
                                onMore = { showMore = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddMediaSheet(
            onDismiss = { showAdd = false },
            onPick = { add(it) },
            importing = uiState.importing,
            cutoutBusy = pickers.cutoutBusy.value,
        )
    }
    if (showMore) {
        ToolPickerSheet(
            kind = uiState.selectedClip?.kind,
            onDismiss = { showMore = false },
            onPick = { id ->
                showMore = false
                runTool(id, viewModel)
            },
        )
    }
}

/** The bottom zone while browsing: zoom / snap header, the timeline, then the tool strip. */
@Composable
private fun TimelineZone(
    uiState: UiState,
    viewModel: EditorViewModel,
    livePosition: Long,
    zoomControl: TimelineZoomControl,
    snapEnabled: Boolean,
    onToggleSnap: () -> Unit,
    onViewportWidth: (Float) -> Unit,
    onAdd: () -> Unit,
    onMore: () -> Unit,
) {
    val timelineLabelWidthPx = with(LocalDensity.current) { TimelineStartInset.toPx() }
    val zoom = zoomControl.zoom
    Column(modifier = Modifier.fillMaxSize()) {
        TimelineHeader(
            zoomControl = zoomControl,
            snapEnabled = snapEnabled,
            onToggleSnap = onToggleSnap,
            onStepFrames = { viewModel.stepFramesPrecise(it) },
        )
        // The ruler is the primary scrub control; the single add button sits in the strip below.
        TimelineView(
            tracks = uiState.tracks,
            clips = uiState.clips,
            durationUs = uiState.durationUs,
            // Draw-phase playhead: playback redraws the line, never recomposes the tree.
            positionProvider = { livePosition },
            actions = TimelineActions(
                onSeek = { viewModel.seekTo(it) },
                onSelectClip = { viewModel.selectClip(it) },
                onMoveClip = { id, start -> viewModel.moveClip(id, start) },
                onTrimClip = { id, startDelta, endDelta ->
                    viewModel.trimClipByDelta(id, startDelta, endDelta)
                },
                // NO-BLIND-CONTROLS: dragging a timeline trim handle scrubs the
                // preview to the would-be edge (fast seek — scrubbing semantics).
                onPreviewTrimSeek = { targetUs -> viewModel.seekTo(targetUs) },
                // SCRUB SEEKS: ruler/trim-handle drags run fast sync-frame seeks
                // while held; release restores exact seeking.
                onScrubbing = { viewModel.scrubbing(it) },
                onMoveClipToTrack = { clipId, trackId ->
                    viewModel.moveClipToTrack(clipId, trackId)
                },
                // Pinch zoom — scale only, timing untouched.
                onPinchZoom = zoomControl.onPinch,
            ),
            modifier = Modifier
                .weight(1f)
                .onSizeChanged { size ->
                    // The lane viewport = timeline width MINUS the fixed label column —
                    // what "Fit" must fill.
                    onViewportWidth((size.width - timelineLabelWidthPx).coerceAtLeast(0f))
                },
            pxPerSecond = (60f * zoom).dp,
            options = TimelineOptions(
                follow = uiState.isPlaying,
                visuals = viewModel.timelineVisuals,
                // Duration badges appear once zoomed in.
                showClipDurations = zoom >= 1f,
                snapEnabled = snapEnabled,
            ),
        )
        EditorToolStrip(state = uiState, viewModel = viewModel, onAdd = onAdd, onMore = onMore)
    }
}

/** The bottom zone while a tool is open: the tool sheet over the SAME strip, which stays put. */
@Composable
private fun ToolZone(
    tool: String,
    uiState: UiState,
    viewModel: EditorViewModel,
    pickers: EditorMediaPickers,
    onAdd: () -> Unit,
    onMore: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        ToolSheet(
            title = toolTitle(tool, uiState),
            toolKey = tool,
            kind = uiState.selectedClip?.kind,
            // Panels that own a LazyColumn (Subtitles, Media Bin) must NOT be nested
            // inside the sheet's verticalScroll — "infinity maximum height" crash.
            scrollable = tool != Tools.SUBTITLES && tool != Tools.MEDIA,
            onClose = { viewModel.closeTool() },
            modifier = Modifier.weight(1f),
        ) {
            when (tool) {
                Tools.TRIM -> TrimPanel(uiState, viewModel)
                Tools.CROP -> CropPanel(uiState, viewModel)
                Tools.DRAW -> DrawPanel(uiState, viewModel)
                Tools.STICKER -> StickerPanel(viewModel)
                Tools.ROTATE -> RotatePanel(uiState, viewModel)
                Tools.SPEED -> SpeedPanel(uiState, viewModel)
                Tools.AUDIO -> AudioPanel(uiState, viewModel)
                Tools.TEXT -> TextPanel(uiState, viewModel)
                Tools.EFFECTS -> EffectsPanel(uiState, viewModel)
                Tools.TRANSITIONS -> TransitionsPanel(uiState, viewModel)
                Tools.CANVAS -> CanvasPanel(uiState, viewModel)
                Tools.KEYFRAMES -> KeyframesPanel(uiState, viewModel)
                Tools.TRANSFORM -> TransformPanel(uiState, viewModel)
                Tools.LAYERS -> LayersPanel(uiState, viewModel)
                Tools.MEDIA -> MediaBinPanel(uiState, viewModel)
                Tools.SUBTITLES -> SubtitlesPanel(
                    viewModel,
                    pickers.subtitleExport.asVtt,
                    pickers.subtitleExport.asSrt,
                )
                Tools.TRACKS -> TracksPanel(uiState, viewModel)
            }
        }
        EditorToolStrip(state = uiState, viewModel = viewModel, onAdd = onAdd, onMore = onMore)
    }
}
