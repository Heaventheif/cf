@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.clipforge.feature.export

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.ResolutionPresets
import app.clipforge.core.ui.components.CfInlineNotice
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.core.ui.components.CfOutlinedButton
import app.clipforge.core.ui.components.CfPrimaryButton
import app.clipforge.core.ui.components.CfTonalButton
import app.clipforge.core.ui.components.StudioSegmentedControl
import app.clipforge.core.ui.theme.TimecodeFormat
import app.clipforge.feature.R

/** Drag handle, then the "Export" title + close button (guarded by the caller while RUNNING). */
@Composable
internal fun ExportPanelHeader(onClose: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        // The grabber says "this is a sheet you can pull away" before anything else does.
        Box(
            Modifier
                .padding(bottom = 10.dp)
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(R.string.export),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.close))
            }
        }
    }
}

/** Live output summary: one centered card. */
@Composable
internal fun ExportSpecPill(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            textAlign = TextAlign.Center,
        )
    }
}

/** POST_NOTIFICATIONS banner: the foreground notification is invisible without it. */
@Composable
internal fun ExportNotificationBanner(onEnable: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Icon(
            Icons.Outlined.Notifications,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(18.dp),
        )
        Text(
            stringResource(R.string.export_notifications_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onEnable) { Text(stringResource(R.string.enable)) }
    }
}

/** The export form shown whenever no export is RUNNING. */
@Composable
internal fun ExportOptionsForm(
    options: ExportOptionsState,
    onAction: (ExportOptionsAction) -> Unit,
    projection: ExportFormProjection,
) {
    // ── Quick export (collapsed): 720p/1080p, Auto FPS, Medium ──
    if (!options.advanced) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ExportOptionsState.QUICK_RESOLUTIONS.forEach { label ->
                val preset = ResolutionPresets.byLabel(label) ?: return@forEach
                FilterChip(
                    selected = options.resolution == label,
                    onClick = { onAction(ExportOptionsAction.SelectResolution(label)) },
                    label = { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    enabled = options.presetAvailable(preset),
                    modifier = Modifier.weight(1f).height(44.dp),
                )
            }
        }
    }

    // ── The Advanced toggle (state survives rotation) ──
    TextButton(onClick = { onAction(ExportOptionsAction.ToggleAdvanced) }) {
        val chevron by animateFloatAsState(
            targetValue = if (options.advanced) 180f else 0f,
            label = "advanced-chevron",
        )
        Icon(
            Icons.Filled.ExpandMore,
            contentDescription = stringResource(R.string.export_advanced),
            modifier = Modifier.rotate(chevron),
        )
        Text(stringResource(R.string.export_advanced))
    }

    AnimatedVisibility(
        visible = options.advanced,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        ExportAdvancedOptions(options, onAction)
    }

    // ── Honest advisories: large file / hot device / long export ──
    projection.advisories.forEach { advisory ->
        Text(
            stringResource(
                when (advisory) {
                    ExportAdvisory.LARGE_FILE -> R.string.export_warn_large_file
                    ExportAdvisory.HEAVY_ENCODE -> R.string.export_warn_heavy
                    ExportAdvisory.LONG_TIMELINE -> R.string.export_warn_long
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Start is NEVER offered for an export that would fail validation: the exact problem
    // is shown instead.
    if (!projection.canStart) {
        when {
            projection.customBad -> Text(
                stringResource(R.string.custom_size_invalid),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            projection.startProblem != null -> Text(
                projection.startProblem,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Advanced export options (resolution, FPS, quality, codec, format). */
@Composable
private fun ExportAdvancedOptions(
    options: ExportOptionsState,
    onAction: (ExportOptionsAction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ExportCard {
        // ── Resolution: 120p..2160p + custom entry ──
        SectionLabel(stringResource(R.string.resolution))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            ResolutionPresets.ALL.forEach { preset ->
                FilterChip(
                    selected = options.resolution == preset.label,
                    onClick = { onAction(ExportOptionsAction.SelectResolution(preset.label)) },
                    label = { Text(preset.label) },
                    enabled = options.presetAvailable(preset),
                )
            }
            FilterChip(
                selected = options.resolution == ExportOptionsState.CUSTOM,
                onClick = { onAction(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM)) },
                label = { Text(stringResource(R.string.custom)) },
            )
        }
        // Greyed-with-reason: presets the encoder cannot take. The bound is
        // the CURRENT codec's own (boundFor) — the old hardcoded maxEncodePx
        // showed H.264's ceiling while the user had H.265 selected.
        val cap = options.gate.boundFor(
            ExportSettings.VideoCodec.entries.first { it.label == options.codec },
        )
        if (cap != null) {
            val unavailable = ResolutionPresets.ALL.filter { !options.presetAvailable(it) }
            if (unavailable.isNotEmpty()) {
                Text(
                    stringResource(
                        R.string.export_gate_encoder_limit,
                        cap,
                        unavailable.joinToString { it.label },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (options.resolution == ExportOptionsState.CUSTOM) {
            CustomResolutionEntry(
                width = options.customWidth,
                height = options.customHeight,
                aspectLocked = options.aspectLocked,
                activeAspect = options.activeAspect,
                onWidth = { onAction(ExportOptionsAction.SetCustomWidth(it)) },
                onHeight = { onAction(ExportOptionsAction.SetCustomHeight(it)) },
                onToggleLock = { onAction(ExportOptionsAction.ToggleAspectLock) },
                onAspect = { onAction(ExportOptionsAction.SelectAspect(it)) },
            )
            if (!options.customValid()) {
                Text(
                    stringResource(R.string.custom_size_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        }
        ExportCard {
        // ── Frame rate: Auto + the manual options ──
        SectionLabel(stringResource(R.string.frame_rate))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            FilterChip(
                selected = options.fps == ExportOptionsState.FPS_AUTO,
                onClick = { onAction(ExportOptionsAction.SelectFps(ExportOptionsState.FPS_AUTO)) },
                label = { Text(stringResource(R.string.export_fps_auto)) },
            )
            ExportOptionsState.MANUAL_FPS_OPTIONS.forEach { rate ->
                FilterChip(
                    selected = options.fps == rate,
                    onClick = { onAction(ExportOptionsAction.SelectFps(rate)) },
                    label = { Text(rate) },
                )
            }
        }

        }
        ExportCard {
        // ── Quality: segmented control ──
        SectionLabel(stringResource(R.string.quality))
        StudioSegmentedControl(
            options = ExportOptionsState.QUALITY_LABELS.map {
                it to stringResource(qualityResOf(it))
            },
            selected = options.quality,
            onSelect = { onAction(ExportOptionsAction.SelectQuality(it)) },
        )

        }
        ExportCard {
        // ── Codec: segmented; H.265 only with a hardware HEVC encoder ──
        SectionLabel(stringResource(R.string.codec))
        StudioSegmentedControl(
            options = ExportOptionsState.CODEC_LABELS.map {
                it to stringResource(codecResOf(it))
            },
            selected = options.codec,
            onSelect = { onAction(ExportOptionsAction.SelectCodec(it)) },
            disabledKeys = if (options.hevcAvailable()) emptySet()
            else setOf(ExportSettings.VideoCodec.H265.label),
        )
        if (!options.hevcAvailable()) {
            Text(
                stringResource(R.string.export_gate_hevc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        }
        ExportCard {
        // ── Format: MP4 / WAV segmented ──
        SectionLabel(stringResource(R.string.audio_format))
        StudioSegmentedControl(
            options = ExportOptionsState.FORMAT_LABELS.map {
                it to stringResource(formatResOf(it))
            },
            selected = options.audioFormat,
            onSelect = { onAction(ExportOptionsAction.SelectFormat(it)) },
        )
        }
    }
}

/** RUNNING body: progress, elapsed/ETA, backend, warnings and the two guarded actions. */
@Composable
internal fun ExportRunningStatus(
    state: ExportUiState,
    onMinimize: () -> Unit,
    onCancel: () -> Unit,
) {
    // LIVE ELAPSED + ETA: a 1 s ticker recomputes both from startedAtMs + progress.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val elapsedS = ((nowMs - state.startedAtMs).coerceAtLeast(0L)) / 1_000L
    val etaS = if (state.progress > 0.02f) {
        ((elapsedS / state.progress) * (1f - state.progress)).toLong()
    } else {
        null
    }
    fun mmss(totalS: Long): String = TimecodeFormat.minSec(totalS)
    LinearProgressIndicator(
        progress = { state.progress },
        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            stringResource(R.string.export_elapsed, mmss(elapsedS)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        etaS?.let {
            Text(
                stringResource(R.string.export_eta, mmss(it)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Text(state.message)
    // Users fear that leaving cancels the export — say it plainly.
    Text(
        stringResource(R.string.export_running_back_warning),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        exportBackendLabelRes(state.backend)?.let { stringResource(it) } ?: "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    state.warnings.forEach { w ->
        Text(
            w,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // Explicit choices — Minimize (the encode keeps running via the foreground service) or Cancel.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CfOutlinedButton(
            text = stringResource(R.string.minimize_to_background),
            onClick = onMinimize,
            modifier = Modifier.weight(1f),
        )
        CfOutlinedButton(
            text = stringResource(R.string.cancel),
            onClick = onCancel,
            modifier = Modifier.weight(1f),
            destructive = true,
        )
    }
}

/** COMPLETED body: result notice, warnings, open/share actions and Done. */
@Composable
internal fun ExportCompletedStatus(
    state: ExportUiState,
    onDone: () -> Unit,
    onOpen: (uri: String, isAudio: Boolean) -> String?,
    onShare: (uri: String, isAudio: Boolean) -> String?,
) {
    CfInlineNotice(stringResource(R.string.export_complete), CfNoticeKind.SUCCESS)
    // A video saved WITHOUT sound must never look like a clean success.
    if (state.audioMissing) {
        CfInlineNotice(stringResource(R.string.export_audio_missing), CfNoticeKind.ERROR)
    }
    // Every warning (duration drift, audio reason, ...) is shown next to the completed file.
    state.warnings.forEach { w ->
        Text(
            w,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    state.outputFileUri?.let { uri ->
        // P3.14: the ACTUAL exported format (the options panel can be flipped after completion).
        val isAudio = state.isAudioOnly
        // P4.19: open/share failures are USER-VISIBLE.
        var openShareError by remember(uri) { mutableStateOf<String?>(null) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CfTonalButton(
                text = stringResource(if (isAudio) R.string.open_audio else R.string.open_video),
                onClick = { openShareError = onOpen(uri, isAudio) },
                icon = Icons.AutoMirrored.Filled.OpenInNew,
                modifier = Modifier.weight(1f),
            )
            CfOutlinedButton(
                text = stringResource(R.string.share),
                onClick = { openShareError = onShare(uri, isAudio) },
                modifier = Modifier.weight(1f),
            )
        }
        openShareError?.let { err ->
            Text(
                err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    CfPrimaryButton(
        text = stringResource(R.string.done),
        onClick = onDone,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** FAILED body: localized error message (stable code first, raw reason fallback). */
@Composable
internal fun ExportFailedStatus(state: ExportUiState) {
    CfInlineNotice(stringResource(R.string.export_failed), CfNoticeKind.ERROR)
    val messageRes = exportErrorRes(state.errorCode)
    Text(
        messageRes?.let { stringResource(it) }
            ?: state.errorReason
            ?: stringResource(R.string.unknown_error),
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        stringResource(R.string.project_safe_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** CANCELLED body. */
@Composable
internal fun ExportCancelledStatus() {
    CfInlineNotice(stringResource(R.string.export_cancelled), CfNoticeKind.INFO)
}

/** Compact Start Export action (available whenever no export is RUNNING). */
@Composable
internal fun ExportStartButton(enabled: Boolean, onClick: () -> Unit) {
    CfPrimaryButton(
        text = stringResource(R.string.start_export),
        onClick = onClick,
        enabled = enabled,
        icon = Icons.Outlined.FileUpload,
        modifier = Modifier.fillMaxWidth().height(52.dp),
    )
}

/** One titled group of export options. */
@Composable
private fun ExportCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Custom resolution entry: width/height fields, aspect-ratio lock and the common ratio chips. */
@Composable
private fun CustomResolutionEntry(
    width: String,
    height: String,
    aspectLocked: Boolean,
    activeAspect: String,
    onWidth: (String) -> Unit,
    onHeight: (String) -> Unit,
    onToggleLock: () -> Unit,
    onAspect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // NUMERIC KEYBOARD + isError: a non-numeric value flags red.
            OutlinedTextField(
                value = width,
                onValueChange = onWidth,
                label = { Text(stringResource(R.string.width)) },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
                isError = invalidCustomDimension(width),
                modifier = Modifier.width(110.dp),
            )
            Text("×")
            OutlinedTextField(
                value = height,
                onValueChange = onHeight,
                label = { Text(stringResource(R.string.height)) },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
                isError = invalidCustomDimension(height),
                modifier = Modifier.width(110.dp),
            )
            FilterChip(
                selected = aspectLocked,
                onClick = onToggleLock,
                label = { Text(stringResource(if (aspectLocked) R.string.aspect_locked else R.string.aspect_free)) },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ResolutionPresets.ASPECT_RATIOS.forEach { ar ->
                FilterChip(
                    selected = activeAspect == ar.label,
                    onClick = { onAspect(ar.label) },
                    label = { Text(ar.label) },
                )
            }
        }
    }
}
