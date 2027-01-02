package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.ui.components.StudioSegmentedControl
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState
import app.clipforge.feature.editor.ClipUi

// Keyframes panel: add at playhead, EDIT value & time,
// move in time, delete — per keyframe and per property.

/** Editing range of a transform property (sliders are built from this). */
private fun keyframeRange(property: Keyframe.KeyframeProperty): ClosedFloatingPointRange<Float> =
    when (property) {
        Keyframe.KeyframeProperty.SCALE -> 0.1f..3f
        Keyframe.KeyframeProperty.ROTATION -> -180f..180f
        else -> 0f..1f   // POSITION_X/Y, OPACITY are normalized 0..1
    }

private enum class KfFilter(val labelRes: Int) {
    ALL(R.string.keyframe_filter_all),
    POS(R.string.keyframe_filter_pos),
    SCALE(R.string.keyframe_filter_scale),
    ROT(R.string.keyframe_filter_rot),
    OPACITY(R.string.keyframe_filter_opacity),
}

/** Timeline clip kinds that carry transform keyframes and therefore get this panel. */
private val KEYFRAME_CLIP_KINDS = listOf("video", "image", "overlay")

@Composable
internal fun KeyframesPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    // Gating — the panel opens for every clip kind that carries transform keyframes, matching
    // the toolbar's tool list exactly: "video" and "image" (both VideoClips; the renderer
    // animates their transform keyframes) and "overlay" (a PiP image on an overlay track).
    if (sel == null || sel.kind !in KEYFRAME_CLIP_KINDS) {
        Hint(stringResource(R.string.select_video_clip_first))
        return
    }
    val keyframes = viewModel.selectedClipKeyframes()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // < ◆ > keyframe transport: seek the playhead between keyframes. Keyframe times are
        // CLIP-LOCAL, so the position and the seek target are both mapped through the clip's
        // timeline start (the old call mixed clip-local times with the ABSOLUTE playhead —
        // the prev/next diamonds jumped to wrong places for any clip not at 0:00).
        KeyframeTransportBar(
            keyframes,
            viewModel.currentPositionUs() - sel.timelineStartUs,
        ) { targetLocalUs -> viewModel.seekTo((sel.timelineStartUs + targetLocalUs).coerceAtLeast(0L)) }

        // Add at playhead (property chips)
        Text(stringResource(R.string.add_keyframe_at_playhead), style = MaterialTheme.typography.labelMedium)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            KeyframePropertyChip(stringResource(R.string.position_x), Keyframe.KeyframeProperty.POSITION_X, viewModel)
            KeyframePropertyChip(stringResource(R.string.position_y), Keyframe.KeyframeProperty.POSITION_Y, viewModel)
            KeyframePropertyChip(stringResource(R.string.scale), Keyframe.KeyframeProperty.SCALE, viewModel)
            KeyframePropertyChip(stringResource(R.string.rotation), Keyframe.KeyframeProperty.ROTATION, viewModel)
            KeyframePropertyChip(stringResource(R.string.opacity), Keyframe.KeyframeProperty.OPACITY, viewModel)
        }

        if (keyframes.isEmpty()) {
            Hint(stringResource(R.string.no_keyframes_yet))
            return@Column
        }

        // Property filter
        var filter by remember(sel.id) { mutableStateOf(KfFilter.ALL) }
        StudioSegmentedControl(
            options = KfFilter.entries.map { it to stringResource(it.labelRes) },
            selected = filter,
            onSelect = { filter = it },
        )

        val visible = keyframes.filter {
            when (filter) {
                KfFilter.POS -> it.property == Keyframe.KeyframeProperty.POSITION_X ||
                    it.property == Keyframe.KeyframeProperty.POSITION_Y
                KfFilter.SCALE -> it.property == Keyframe.KeyframeProperty.SCALE
                KfFilter.ROT -> it.property == Keyframe.KeyframeProperty.ROTATION
                KfFilter.OPACITY -> it.property == Keyframe.KeyframeProperty.OPACITY
                KfFilter.ALL -> true
            }
        }
        if (visible.isEmpty()) {
            Hint(stringResource(R.string.keyframes_note))
        }
        visible.forEach { kf ->
            KeyframeEditorRow(sel, kf, viewModel)
        }
    }
}

/** < ◆ > : seek the playhead directly to the previous / next keyframe. */
@Composable
private fun KeyframeTransportBar(
    keyframes: List<Keyframe>,
    positionUs: Long,
    onSeek: (Long) -> Unit,
) {
    if (keyframes.isEmpty()) return
    val studio = LocalStudioColors.current
    val times = keyframes.map { it.timeUs }.sorted()
    val prev = times.lastOrNull { it < positionUs - 1_000L }
    val next = times.firstOrNull { it > positionUs + 1_000L }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 8.dp),
    ) {
        IconButton(onClick = { prev?.let(onSeek) }, enabled = prev != null) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.previous_keyframe),
                tint = if (prev != null) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
            )
        }
        Text("◆", color = studio.keyframeDiamond, style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = { next?.let(onSeek) }, enabled = next != null) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.next_keyframe),
                tint = if (next != null) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
            )
        }
    }
}

/** One editable keyframe: value slider + time slider + easing + delete. */
@Composable
private fun KeyframeEditorRow(
    sel: ClipUi,
    kf: Keyframe,
    viewModel: EditorViewModel,
) {
    val range = keyframeRange(kf.property)
    // Local drag state: committed as ONE undoable command on release.
    var value by remember(kf) { mutableFloatStateOf(kf.value.toFloat()) }
    var timeS by remember(kf) { mutableFloatStateOf(kf.timeUs / 1_000_000f) }
    // NO-BLIND KEYFRAMES (Phase 3): the first drag tick SCRUBS the playhead to this
    // keyframe's own frame — the edit is never made against a picture from elsewhere.
    var scrubbing by remember(kf) { mutableStateOf(false) }
    fun beginKfScrub() {
        if (!scrubbing) {
            scrubbing = true
            viewModel.scrubbing(true)
            viewModel.seekTo((sel.timelineStartUs + kf.timeUs).coerceAtLeast(0L))
        }
    }
    fun endKfScrub() {
        if (scrubbing) {
            scrubbing = false
            viewModel.scrubbing(false)
        }
    }
    val maxTimeS = (sel.durationUs / 1_000_000f).coerceAtLeast(0.1f)
    // M28: localized property name instead of the raw English enum name.
    val nameRes = when (kf.property) {
        Keyframe.KeyframeProperty.POSITION_X -> R.string.position_x
        Keyframe.KeyframeProperty.POSITION_Y -> R.string.position_y
        Keyframe.KeyframeProperty.SCALE -> R.string.scale
        Keyframe.KeyframeProperty.ROTATION -> R.string.rotation
        Keyframe.KeyframeProperty.OPACITY -> R.string.opacity
        else -> null
    }
    val name = nameRes?.let { stringResource(it) }
        ?: kf.property.name.lowercase().replace('_', ' ')

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${name.replaceFirstChar { it.uppercase() }} @ ${formatTimeUs(kf.timeUs)}",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { viewModel.removeKeyframe(sel.id, kf) }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.remove_keyframe))
            }
        }
        Text(stringResource(R.string.keyframe_value, "%.2f".format(value)), style = MaterialTheme.typography.labelMedium)
        ThinSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = {
                value = it
                beginKfScrub()
            },
            onValueChangeFinished = {
                endKfScrub()
                viewModel.updateKeyframe(sel.id, kf, kf.copy(value = value.toDouble()))
            },
            valueRange = range,
        )
        Text(stringResource(R.string.keyframe_time, "%.2f".format(timeS)), style = MaterialTheme.typography.labelMedium)
        ThinSlider(
            value = timeS.coerceIn(0f, maxTimeS),
            onValueChange = {
                timeS = it
                beginKfScrub()
                // Scrub along with the candidate time.
                viewModel.seekTo((sel.timelineStartUs + timeS * 1_000_000f).toLong())
            },
            onValueChangeFinished = {
                endKfScrub()
                val newTime = (timeS * 1_000_000f).toLong().coerceIn(0L, sel.durationUs)
                if (newTime != kf.timeUs) {
                    viewModel.updateKeyframe(sel.id, kf, kf.copy(timeUs = newTime))
                }
            },
            valueRange = 0f..maxTimeS,
        )
        // Motion curve: one segmented control instead of 4 chips.
        StudioSegmentedControl(
            options = listOf(
                Keyframe.Interpolation.LINEAR to stringResource(R.string.interp_linear),
                Keyframe.Interpolation.EASE_IN to stringResource(R.string.interp_ease_in),
                Keyframe.Interpolation.EASE_OUT to stringResource(R.string.interp_ease_out),
                Keyframe.Interpolation.EASE_IN_OUT to stringResource(R.string.interp_ease_in_out),
            ),
            selected = kf.interpolation,
            onSelect = { interp ->
                if (kf.interpolation != interp) {
                    viewModel.updateKeyframe(sel.id, kf, kf.copy(interpolation = interp))
                }
            },
        )
    }
}

@Composable
private fun KeyframePropertyChip(
    label: String,
    property: Keyframe.KeyframeProperty,
    viewModel: EditorViewModel,
) {
    FilterChip(
        selected = false,
        onClick = { viewModel.addKeyframeAtPlayhead(property) },
        label = { Text(label) },
    )
}
