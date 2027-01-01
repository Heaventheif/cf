package app.clipforge.feature.export

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.clipforge.core.ui.components.CfAlertDialog
import app.clipforge.feature.R

/**
 * Export Screen: quick default + "Advanced". COLLAPSED = the same simplicity as before: a
 * 720p/1080p chip row, "Auto" FPS, Medium quality, H.264, MP4 and one Export button.
 *
 * Phase 2: this Composable is the composition root for the screen. The export state mapping
 * lives in [toUiState], pure form decisions in [project], and the screen sections in
 * ExportScreenSections.kt; the non-UI actions live in ExportActions.kt.
 */
@Composable
fun ExportScreen(
    projectId: String,
    onBack: () -> Unit,
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val context = LocalContext.current
    // Phase 1.2: the ONE repository from the composition root — injected, not statically looked up.
    val repository = remember { deps.exportRepository }
    // Entering the screen for a project clears any terminal state left by a DIFFERENT project.
    LaunchedEffect(projectId) {
        repository.ensureProjectScope(projectId)
    }
    val rawState by repository.state.collectAsState()
    // Pure projection: foreign-project outcomes are masked to IDLE for this screen.
    val state = rawState.toUiState(projectId)

    // The ONE source of selection truth: a pure reducer state. rememberSaveable (not remember):
    // the expanded/collapsed flag and every chip choice must survive rotation.
    var options by rememberSaveable(stateSaver = ExportOptionsSaver) {
        mutableStateOf(ExportOptionsState.fromSettings(repository.lastSettings))
    }
    val dispatch: (ExportOptionsAction) -> Unit = { action ->
        options = options.reduce(action)
    }

    // Project facts (canvas + rendered duration) and the auto-FPS label for the estimate.
    var projectInfo by remember { mutableStateOf<ExportProjectInfo?>(null) }
    LaunchedEffect(projectId) {
        runCatching {
            val info = loadProjectInfo(repository, projectId) ?: return@LaunchedEffect
            projectInfo = info
            dispatch(ExportOptionsAction.CanvasLoaded(info.facts.canvasWidth, info.facts.canvasHeight))
        }
    }

    // Device capabilities gate the offered options — the same per-MIME bounds the repository's
    // pre-flight uses, so a greyed chip is a chip the export would refuse.
    LaunchedEffect(Unit) {
        runCatching {
            dispatch(ExportOptionsAction.CapabilitiesLoaded(loadDeviceGate(deps.mediaProber)))
        }
    }

    // ── Pure projections (recomputed on recomposition — cheap, no effects) ──
    val form = remember(options, projectInfo) {
        options.project(projectInfo?.facts)
    }
    val estimateText = form.estimateBytes?.let { formatSize(it) }

    // Small panel that SLIDES DOWN from the top over a dimmed editor; tap outside to close —
    // EXCEPT while an encode is RUNNING (the user must explicitly Cancel or Minimize).
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }

    // The export runs in a FOREGROUND SERVICE: popping this screen NEVER cancels it.
    // While RUNNING, Back asks once ("keep exporting in the background?").
    var confirmBack by remember { mutableStateOf(false) }
    BackHandler(enabled = state.running) {
        confirmBack = true
    }
    if (confirmBack) {
        CfAlertDialog(
            onDismissRequest = { confirmBack = false },
            title = stringResource(R.string.export_back_confirm_title),
            text = stringResource(R.string.export_back_confirm_text),
            confirmLabel = stringResource(R.string.export_back_confirm_leave),
            onConfirm = {
                confirmBack = false
                onBack()   // leave: the foreground service keeps exporting
            },
            dismissLabel = stringResource(R.string.cancel),
        )
    }

    // Notification permission banner — POST_NOTIFICATIONS must be granted or the export
    // foreground notification (progress + cancel) is invisible.
    var notificationsGranted by remember { mutableStateOf(true) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { notificationsGranted = it }
    // Re-checked on every resume: the user may have just changed it in system Settings.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        fun refresh() {
            notificationsGranted =
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        refresh()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Live output spec pill text: one scannable line.
    val specResolution = if (options.resolution == ExportOptionsState.CUSTOM) {
        "${options.customWidth}×${options.customHeight}"
    } else {
        options.resolution
    }
    val specFps = if (options.fps == ExportOptionsState.FPS_AUTO) {
        projectInfo?.autoFpsLabel ?: stringResource(R.string.export_fps_auto)
    } else {
        options.fps
    }
    val specText =
        "$specResolution · ${stringResource(R.string.fps_value, specFps)} · " +
            stringResource(codecResOf(options.codec)) + " · " +
            stringResource(formatResOf(options.audioFormat)) +
            (estimateText?.let { " · ~$it" } ?: "")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.60f))
            .clickable(
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                enabled = !state.running,
                onClick = onBack,
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        ) {
            // Flat studio sheet: 1dp outline, no tonal elevation, crisp 8dp bottom corners.
            Surface(
                shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false) {},   // taps inside the panel never close it
            ) {
                // Never more than half the screen: header and Start stay put, the middle scrolls.
                val maxPanelHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
                Column(
                    modifier = Modifier
                        .statusBarsPadding()
                        .heightIn(max = maxPanelHeight)
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ExportPanelHeader(onClose = {
                        if (state.running) confirmBack = true else onBack()
                    })

                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Another project's export is running: Start is disabled and this says WHY.
                        if (state.otherProjectRunning) {
                            Text(
                                stringResource(R.string.export_other_running),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        ExportSpecPill(specText)

                        if (!notificationsGranted) {
                            ExportNotificationBanner(onEnable = {
                                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            })
                        }

                        // The export form is shown whenever no export is RUNNING — including
                        // after a terminal result — so the user can change options and export again.
                        if (!state.running) {
                            ExportOptionsForm(
                                options = options,
                                onAction = dispatch,
                                projection = form,
                            )
                        }

                        when (state.phase) {
                            ExportRepository.State.IDLE -> Unit

                            ExportRepository.State.RUNNING -> ExportRunningStatus(
                                state = state,
                                onMinimize = onBack,
                                onCancel = {
                                    context.startService(
                                        Intent(context, ExportService::class.java)
                                            .setAction(ExportService.ACTION_CANCEL),
                                    )
                                },
                            )

                            ExportRepository.State.COMPLETED -> ExportCompletedStatus(
                                state = state,
                                onDone = {
                                    // Leave the screen CLEAN so the next visit starts fresh.
                                    repository.reset()
                                    onBack()
                                },
                                onOpen = { uri, isAudio -> openOutput(context, uri, isAudio) },
                                onShare = { uri, isAudio -> shareOutput(context, uri, isAudio) },
                            )

                            ExportRepository.State.FAILED -> ExportFailedStatus(state)

                            ExportRepository.State.CANCELLED -> ExportCancelledStatus()
                        }
                    }

                    // The start action stays available after a terminal result too: starting a
                    // new export replaces the old terminal state with RUNNING.
                    if (!state.running) {
                        ExportStartButton(
                            enabled = form.canStart && !state.otherProjectRunning,
                            onClick = { launchExport(context, projectId, options) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Saves the SELECTION across rotation/process death; the transient device gate is
 * deliberately NOT saved — it is re-probed (MediaProber caches) and re-dispatched.
 */
private val ExportOptionsSaver: Saver<ExportOptionsState, Any> = listSaver(
    save = {
        listOf(
            it.advanced, it.resolution, it.customWidth, it.customHeight,
            it.aspectLocked, it.activeAspect, it.fps, it.quality, it.codec, it.audioFormat,
        )
    },
    restore = { values ->
        ExportOptionsState(
            advanced = values[0] as Boolean,
            resolution = values[1] as String,
            customWidth = values[2] as String,
            customHeight = values[3] as String,
            aspectLocked = values[4] as Boolean,
            activeAspect = values[5] as String,
            fps = values[6] as String,
            quality = values[7] as String,
            codec = values[8] as String,
            audioFormat = values[9] as String,
        )
    },
)
