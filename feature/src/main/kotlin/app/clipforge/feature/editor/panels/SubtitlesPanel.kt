package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.clipforge.feature.editor.lazyKeys
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.ui.theme.TimecodeMicro
import app.clipforge.feature.R
import app.clipforge.feature.editor.TimeDirection
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.TextColors
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState
import app.clipforge.feature.editor.SubtitleCueUi

// Subtitles panel: import SRT/VTT, list cues, edit
// text/timing, add cues, style all cues, save as an independent SRT/VTT file.

@Composable
internal fun SubtitlesPanel(
    state: UiState,
    viewModel: EditorViewModel,
    onImport: () -> Unit,
    onSaveVtt: () -> Unit,
    onSaveSrt: () -> Unit,
) {
    val cues = viewModel.subtitleCues()
    // The cue being edited (null = none selected in this panel).
    var editingId by remember { mutableStateOf<String?>(null) }
    // SEGMENTED SUB-TABS (Phase 3): "Add cue" and "Style all cues" used to be items at the
    // BOTTOM of the cue list — with 200 imported cues the user scrolled the whole list just
    // to reach them. Three tabs keep every action one tap away.
    var tab by rememberSaveable { mutableStateOf(0) }
    // Keys stay unique even if an imported project repeats a cue id.
    val cueKeys = remember(cues) { cues.lazyKeys { it.id } }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item {
            app.clipforge.core.ui.components.StudioSegmentedControl(
                options = listOf(
                    0 to stringResource(R.string.subtitles_tab_cues),
                    1 to stringResource(R.string.subtitles_tab_add),
                    2 to stringResource(R.string.subtitles_tab_style),
                ),
                selected = tab,
                onSelect = { tab = it },
            )
        }
        when (tab) {
            0 -> {
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(onClick = onImport, enabled = !state.importing, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Subtitles, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.importing) stringResource(R.string.importing) else stringResource(R.string.import_srt_vtt), maxLines = 1)
                        }
                        if (cues.isNotEmpty()) {
                            OutlinedButton(onClick = onSaveVtt) {
                                Text(stringResource(R.string.save_vtt), maxLines = 1)
                            }
                            OutlinedButton(onClick = onSaveSrt) {
                                Text(stringResource(R.string.save_srt), maxLines = 1)
                            }
                        }
                    }
                }
                if (cues.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.no_subtitles_yet),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // LazyColumn: 200+ cues never freeze the UI.
                    itemsIndexed(cues, key = { index, _ -> cueKeys[index] }) { _, cue ->
                        val editing = cue.id == editingId
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (editing) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .clickable { editingId = if (editing) null else cue.id }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${formatTimeUs(cue.startUs)} → ${formatTimeUs(cue.startUs + cue.durationUs)}",
                                    style = TimecodeMicro,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (editing) {
                                    IconButton(onClick = { viewModel.deleteSubtitleCue(cue.id); editingId = null }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = stringResource(R.string.delete_cue),
                                        )
                                    }
                                }
                            }
                            Text(
                                cue.text,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (editing) 6 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (editing) {
                                SubtitleCueEditor(cue, viewModel, playheadUs = viewModel::currentPositionUs)
                            }
                        }
                    }
                }
            }
            1 -> item { AddSubtitleCueSection(viewModel) }
            else -> item { SubtitleStyleSection(viewModel) }
        }
    }
}

/** Inline editor for one cue: text + PRECISION time controls. */
@Composable
private fun SubtitleCueEditor(
    cue: SubtitleCueUi,
    viewModel: EditorViewModel,
    /** Read at tap time: the playhead moves without recomposing this editor. */
    playheadUs: () -> Long,
) {
    var text by remember(cue.id, cue.text) { mutableStateOf(cue.text) }
    var startUs by remember(cue.id, cue.startUs) { mutableStateOf(cue.startUs) }
    var durationUs by remember(cue.id, cue.durationUs) { mutableStateOf(cue.durationUs) }

    fun commit() = viewModel.updateSubtitleCue(
        cue.id, text = text.trim(), startUs = startUs, durationUs = durationUs,
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.cue_text)) },
            minLines = 1,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        // Start time: precision nudges (no 600s slider)
        Text(
            stringResource(R.string.cue_start, formatTimeUs(startUs)),
            style = MaterialTheme.typography.labelMedium,
        )
        PrecisionTimeRow(
            onNudge = { startUs = (startUs + it).coerceAtLeast(0L) },
            onSnap = {
                startUs = playheadUs()
                commit()
            },
            snapLabel = stringResource(R.string.snap_start_to_playhead),
        )
        // Duration: precision nudges + end snap
        Text(
            stringResource(R.string.cue_duration, formatTimeUs(durationUs)),
            style = MaterialTheme.typography.labelMedium,
        )
        PrecisionTimeRow(
            onNudge = { durationUs = (durationUs + it).coerceIn(MIN_SUBTITLE_DURATION_US, 600_000_000L) },
            onSnap = {
                durationUs = (playheadUs() - startUs).coerceAtLeast(MIN_SUBTITLE_DURATION_US)
                commit()
            },
            snapLabel = stringResource(R.string.snap_end_to_playhead),
        )
        Button(
            onClick = { commit() },
            enabled = text.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.update_cue)) }
    }
}

/** −0.5s | −0.1s | +0.1s | +0.5s + one snap-to-playhead button. */
@Composable
private fun PrecisionTimeRow(
    onNudge: (Long) -> Unit,
    onSnap: () -> Unit,
    snapLabel: String,
) {
    TimeDirection {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            OutlinedButton(onClick = { onNudge(-500_000L) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("−0.5s", style = TimecodeMicro)
            }
            OutlinedButton(onClick = { onNudge(-100_000L) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("−0.1s", style = TimecodeMicro)
            }
            OutlinedButton(onClick = { onNudge(100_000L) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("+0.1s", style = TimecodeMicro)
            }
            OutlinedButton(onClick = { onNudge(500_000L) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("+0.5s", style = TimecodeMicro)
            }
            TextButton(onClick = onSnap) {
                Text(snapLabel, maxLines = 1)
            }
        }
    }
}

/** Adds one new cue at the playhead (spec §7: "add cues"). */
@Composable
private fun AddSubtitleCueSection(viewModel: EditorViewModel) {
    var text by remember { mutableStateOf("") }
    var durationS by remember { mutableFloatStateOf(2f) }
    Text(stringResource(R.string.add_cue_at_playhead), style = MaterialTheme.typography.labelMedium)
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(stringResource(R.string.new_cue_text)) },
        minLines = 1,
        maxLines = 3,
        modifier = Modifier.fillMaxWidth(),
    )
    app.clipforge.core.ui.components.StudioSliderRow(
        label = stringResource(R.string.cue_duration, formatTimeUs((durationS * 1_000_000f).toLong())),
        value = durationS,
        onValueChange = { durationS = it },
        valueRange = 0.5f..15f,
        defaultValue = 2f,
        formatValue = { "%.1f s".format(it) },
    ) { v, onChange, _ ->
        app.clipforge.feature.editor.ThinSlider(
            value = v, onValueChange = onChange, valueRange = 0.5f..15f,
        )
    }
    Button(
        onClick = {
            viewModel.addSubtitleCue(text, (durationS * 1_000_000f).toLong())
            text = ""
        },
        enabled = text.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.add_cue)) }
}

/** Styling applied to every cue (spec §7: font size, colour, background). */
@Composable
private fun SubtitleStyleSection(viewModel: EditorViewModel) {
    val cues = viewModel.subtitleCues()
    if (cues.isEmpty()) {
        // M25: show an empty-state hint instead of a blank panel.
        Text(
            stringResource(R.string.no_subtitles_yet),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val base = cues.first().style
    // M25: key on the base STYLE, not the cue count — undo/redo of a style change kept the
    // stale field values because the count did not change.
    var size by remember(base) { mutableFloatStateOf(base.fontSizeSp) }
    var bold by remember(base) { mutableStateOf(base.bold) }
    var boxed by remember(base) { mutableStateOf(base.backgroundColorHex != null) }
    var colorHex by remember(base) { mutableStateOf(base.colorHex) }

    Text(stringResource(R.string.style_all_cues), style = MaterialTheme.typography.labelMedium)
    app.clipforge.core.ui.components.StudioSliderRow(
        label = stringResource(R.string.cue_font_size, size.toInt()),
        value = size,
        onValueChange = { size = it },
        valueRange = 12f..72f,
        defaultValue = base.fontSizeSp,
        formatValue = { "${it.toInt()} sp" },
    ) { v, onChange, _ ->
        app.clipforge.feature.editor.ThinSlider(
            value = v, onValueChange = onChange, valueRange = 12f..72f,
        )
    }
    app.clipforge.core.ui.components.StudioColorSwatches(
        colors = TextColors,
        selectedHex = colorHex,
        onSelect = { colorHex = it ?: base.colorHex },   // "none" falls back to the base colour
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = bold, onClick = { bold = !bold }, label = { Text(stringResource(R.string.bold)) })
        FilterChip(
            selected = boxed,
            onClick = { boxed = !boxed },
            label = { Text(stringResource(R.string.background_box)) },
        )
    }
    Button(
        onClick = {
            // base.copy: a brand-new TextStyle wiped rtl, fontFamily, stroke and shadow
            // from EVERY cue (particularly damaging for Arabic subtitles).
            viewModel.styleAllSubtitles(
                base.copy(
                    fontSizeSp = size, bold = bold, colorHex = colorHex,
                    backgroundColorHex = if (boxed) "#99000000" else null,
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.apply_to_all_cues)) }
}

/** Same minimum cue duration as TrackCaptionController (M25: was 200 ms here, 500 ms there). */
private const val MIN_SUBTITLE_DURATION_US = 500_000L
