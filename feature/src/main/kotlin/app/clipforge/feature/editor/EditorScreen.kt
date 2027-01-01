package app.clipforge.feature.editor

import androidx.compose.material.icons.filled.Add
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.MovieCreation
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.clipforge.core.ui.components.CfEmptyState
import app.clipforge.core.ui.components.CfPrimaryButton
import app.clipforge.feature.R
import app.clipforge.feature.editor.panels.AudioPanel
import app.clipforge.feature.editor.panels.CanvasPanel
import app.clipforge.feature.editor.panels.CropPanel
import app.clipforge.feature.editor.panels.DrawPanel
import app.clipforge.feature.editor.panels.StickerPanel
import app.clipforge.feature.editor.panels.RotatePanel
import app.clipforge.feature.editor.panels.EffectsPanel
import app.clipforge.feature.editor.panels.KeyframesPanel
import app.clipforge.feature.editor.panels.LayersPanel
import app.clipforge.feature.editor.panels.MediaBinPanel
import app.clipforge.feature.editor.panels.SpeedPanel
import app.clipforge.feature.editor.panels.SubtitlesPanel
import app.clipforge.feature.editor.panels.TextPanel
import app.clipforge.feature.editor.panels.TracksPanel
import app.clipforge.feature.editor.panels.TransitionsPanel
import app.clipforge.feature.editor.panels.TrimPanel
import app.clipforge.feature.editor.panels.TransformPanel
import kotlinx.coroutines.flow.map

/** Ruler (26dp) plus three 40dp tracks. */
private val TimelineMaxHeight = 240.dp

/** Editor screen. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(
    projectId: String?,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onMissingMedia: () -> Unit = {},
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val context = LocalContext.current
    val viewModel: EditorViewModel = viewModel(factory = EditorViewModel.factory(context, deps))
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
    val showPerf by showPerfFlow.collectAsState(initial = app.clipforge.core.model.settings.AppSettingsDefaults.SHOW_PREVIEW_PERF)

    /**
     * Area H: take the persistable read grant for a picked media URI WITHOUT assuming it was
     * granted. A failed take (SecurityException from a provider that does not issue persistable
     * grants, a cloud URI, an already-exhausted grant) is RECORDED — the media still imports and
     * plays THIS session (the picker's transient grant covers it), but the relink/missing-media
     * flow now has a logged signal that the reference may not survive the restart, instead of the
     * old silent swallow that marked the row persistable regardless of the take's outcome.
     * Import itself is never blocked by this failure (same media-selection behavior as before).
     */
    fun takePersistableGrantOrRecordFailure(uri: android.net.Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // The uri stays out of the log: it can carry a private path or a signed token.
            android.util.Log.w(
                "ClipForgeMedia",
                "Persistable URI permission NOT granted (scheme ${uri.scheme?.lowercase() ?: "none"}) — the media " +
                    "imports now, but may need relinking after a restart. (${e.javaClass.simpleName})",
            )
        }
    }

    LaunchedEffect(projectId) {
        viewModel.loadProject(projectId)
    }
    // Leaving the editor screen cancels any live drag — its transient preview override must never
    // outlive the screen that started it (no orphaned live values, nothing committed).
    DisposableEffect(Unit) {
        onDispose { viewModel.cancelTransient() }
    }
    // DEFECT #9: flush pending edits when the app is backgrounded (ON_STOP) — the flush runs
    // in the REPOSITORY's scope, which outlives this ViewModel (process death may follow at
    // any moment after stop). This is the "edit, background, kill" survival path.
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
    // empty "No video yet" screen forever.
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

    val pickVideo = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            takePersistableGrantOrRecordFailure(uri)
            viewModel.importVideo(uri)
        }
    }
    // Add video or image to the main track at the playhead (works in a project that already has clips).
    val pickMainMedia = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            takePersistableGrantOrRecordFailure(uri)
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            if (mime.startsWith("video/")) viewModel.importVideo(uri) else viewModel.importImage(uri)
        }
    }
    // Low #11: removed the dead pickImage launcher (images go through pickPip).
    // PIP: one picker for video OR image (replaces the separate add-video / add-image buttons).
    val pickPip = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            takePersistableGrantOrRecordFailure(uri)
            viewModel.importPip(uri)
        }
    }
    val pickAudio = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableGrantOrRecordFailure(uri)
            viewModel.importAudio(uri)
        }
    }
    // Spec §7: import SRT/VTT subtitle files.
    val pickSubtitles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableGrantOrRecordFailure(uri)
            viewModel.importSubtitles(uri)
        }
    }
    // Spec §7: save the edited cues as an independent SRT/VTT file.
    val saveSubtitlesFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/vtt")
    ) { uri ->
        if (uri != null) viewModel.saveSubtitlesTo(uri)
    }
    val saveSubtitlesSrtFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-subrip")
    ) { uri ->
        if (uri != null) viewModel.saveSubtitlesTo(uri)
    }
    val launchVideoPicker = {
        pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
    }
    val launchPipPicker = {
        pickPip.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }

    // rememberSaveable — the timeline zoom choice survives rotation and process death (remember
    // lost it).
    var snapEnabled by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    var zoom by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(1f) }
    // The timeline's REAL viewport width (window minus the track label column) —
    // "Fit" zoom derives from THIS, not a hardcoded 360f that only fits one phone.
    var timelineViewportPx by remember { mutableStateOf(0f) }
    val timelineLabelWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { TimelineStartInset.toPx() }
    // "Fit" needs the SAME pixel basis the timeline is laid out with: TimelineView gets
    // pxPerSecond = (60f * zoom).dp, so the base is 60.dp in pixels (raw 60f was 2–3.5× off).
    val baseTimelinePxPerSecond =
        with(androidx.compose.ui.platform.LocalDensity.current) { 60.dp.toPx() }

    // Fullscreen preview: immersive, video + transport only.
    var fullscreen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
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

    // Back: close the open panel → clear selection → exit fullscreen → leave.
    BackHandler {
        when {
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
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
                        text = if (uiState.importing) stringResource(R.string.importing) else stringResource(R.string.import_video),
                        onClick = { launchVideoPicker() },
                        enabled = !uiState.importing,
                        icon = Icons.Default.Add,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                // SINGLE SCRUBBER (Phase 3): the redundant 48dp scrub lane above the transport
                // bar is GONE — the timeline RULER is the primary scrub control in normal
                // mode (the space it took used to crush the timeline to a sliver behind open
                // tool sheets). Fullscreen carries its own slim scrub in the overlay above.
                if (!fullscreen) {
                    // Compact two-zone transport (fixes the 578dp overflow) Left: stacked tabular timecodes
                    // (position over duration) + frame/fps badge — the whole zone is ~72dp so the strip fits 360dp
                    // phones with the timecode fully visible.
                    EditorTransportRow(
                        uiState = uiState,
                        viewModel = viewModel,
                        snapEnabled = snapEnabled,
                        onToggleSnap = { snapEnabled = !snapEnabled },
                        onZoomBy = { factor -> zoom = (zoom * factor).coerceIn(0.1f, 40f) },
                        onZoomFit = {
                            zoom = fitZoomMultiplier(uiState.durationUs, timelineViewportPx, baseTimelinePxPerSecond)
                        },
                        onFullscreen = { fullscreen = true },
                    )

                    // Tool strip sits above the timeline; an open tool panel replaces it below.
                    if (uiState.activeTool == null) {
                        EditorToolBar(
                            state = uiState,
                            viewModel = viewModel,
                            onAddPip = { launchPipPicker() },
                        )
                    }

                    // Timeline (also inside the !fullscreen guard — fullscreen replaces the
                    // whole strip with the on-canvas transport overlay).
                    val addButton: @Composable () -> Unit = {
                        // The accent, like every other primary action in the app (it used to be a
                        // hardcoded pink that matched nothing else on screen).
                        androidx.compose.material3.SmallFloatingActionButton(
                            onClick = {
                                if (!uiState.importing) {
                                    pickMainMedia.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                    )
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_media))
                        }
                    }
                    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!rtl) addButton()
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
                            onPinchZoom = { factor -> zoom = (zoom * factor).coerceIn(0.1f, 40f) },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(
                                (RulerHeight + TrackHeight * uiState.tracks.size.coerceAtLeast(1) + 8.dp)
                                    .coerceAtMost(
                                        (LocalConfiguration.current.screenHeightDp * 0.28f).dp
                                            .coerceIn(90.dp, TimelineMaxHeight),
                                    ),
                            )
                            .onSizeChanged { size ->
                                // U3: the lane viewport = timeline width MINUS the fixed label
                                // column (64dp) — what "Fit" must fill.
                                timelineViewportPx =
                                    (size.width - timelineLabelWidthPx).coerceAtLeast(0f)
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
                        if (rtl) addButton()
                    }
                }

                // The open tool's panel (never over the fullscreen preview).
                val tool = uiState.activeTool
                if (tool != null && !fullscreen) {
                    ToolSheet(
                        title = toolTitle(tool, uiState),
                        toolKey = tool,
                        // Panels that own a LazyColumn (Subtitles, Media Bin) must NOT be nested
                        // inside the sheet's verticalScroll — "infinity maximum height" crash.
                        scrollable = tool != Tools.SUBTITLES && tool != Tools.MEDIA,
                        // One-tap panel hopping without closing the sheet (Phase 3).
                        toolSwitcher = { ToolSheetSwitcher(uiState, viewModel) },
                        onClose = { viewModel.closeTool() },
                    ) {
                        when (tool) {
                            Tools.TRIM -> TrimPanel(uiState, viewModel)
                            Tools.CROP -> CropPanel(uiState, viewModel)
                            Tools.DRAW -> DrawPanel(uiState, viewModel)
                            Tools.STICKER -> StickerPanel(viewModel)
                            Tools.ROTATE -> RotatePanel(uiState, viewModel)
                            Tools.SPEED -> SpeedPanel(uiState, viewModel)
                            Tools.AUDIO -> AudioPanel(
                                uiState,
                                viewModel,
                                // The audio importer takes only the audio track of a video.
                                onPickVideoForAudio = { pickAudio.launch(arrayOf("video/*")) },
                            ) {
                                pickAudio.launch(arrayOf("audio/*"))
                            }
                            Tools.TEXT -> TextPanel(uiState, viewModel)
                            Tools.EFFECTS -> EffectsPanel(uiState, viewModel)
                            Tools.TRANSITIONS -> TransitionsPanel(uiState, viewModel)
                            Tools.CANVAS -> CanvasPanel(uiState, viewModel)
                            Tools.KEYFRAMES -> KeyframesPanel(uiState, viewModel)
                            Tools.TRANSFORM -> TransformPanel(uiState, viewModel)
                            Tools.LAYERS -> LayersPanel(uiState, viewModel)
                            Tools.MEDIA -> MediaBinPanel(uiState, viewModel)
                            Tools.SUBTITLES -> SubtitlesPanel(uiState, viewModel, {
                                pickSubtitles.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream"))
                            }, {
                                saveSubtitlesFile.launch("subtitles.vtt")
                            }, {
                                saveSubtitlesSrtFile.launch("subtitles.srt")
                            })
                            Tools.TRACKS -> TracksPanel(uiState, viewModel)
                        }
                    }
                }
            }
        }
    }

}
