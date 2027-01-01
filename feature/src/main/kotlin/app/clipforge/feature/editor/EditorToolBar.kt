package app.clipforge.feature.editor

import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Rotate90DegreesCcw
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.SyncAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R
import app.clipforge.feature.editor.ClipUi
import kotlinx.coroutines.launch

@Composable
internal fun toolTitle(tool: String, state: UiState): String = when (tool) {
    Tools.TRIM -> stringResource(R.string.trim)
    Tools.SPEED -> stringResource(R.string.speed)
    Tools.CROP -> stringResource(R.string.crop_frame)
    Tools.DRAW -> stringResource(R.string.draw)
    Tools.STICKER -> stringResource(R.string.stickers)
    Tools.ROTATE -> stringResource(R.string.rotate)
    Tools.AUDIO -> stringResource(R.string.audio_and_volume)
    Tools.TEXT -> {
        val k = state.selectedClip?.kind
        if (k == "text" || k == "subtitle") stringResource(R.string.edit_text) else stringResource(R.string.add_text)
    }
    Tools.EFFECTS -> stringResource(R.string.effects)
    Tools.TRANSITIONS -> stringResource(R.string.transition)
    Tools.CANVAS -> stringResource(R.string.canvas)
    Tools.KEYFRAMES -> stringResource(R.string.keyframes)
    Tools.TRANSFORM -> stringResource(R.string.transform)
    Tools.LAYERS -> stringResource(R.string.blend_and_mask)
    Tools.MEDIA -> stringResource(R.string.media_bin)
    Tools.SUBTITLES -> stringResource(R.string.subtitles)
    Tools.TRACKS -> stringResource(R.string.tracks)
    else -> stringResource(R.string.tool)
}

// Contextual tool bar: the SELECTED clip's tools come FIRST; global tools
// follow behind a 1dp vertical divider.

@Composable
internal fun EditorToolBar(
    state: UiState,
    viewModel: EditorViewModel,
    onAddPip: () -> Unit,
) {
    val sel = state.selectedClip
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // What is selected, pinned at the start; tapping it deselects.
            if (sel != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .clickable { viewModel.selectClip(null) }
                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                ) {
                    Text(
                        stringResource(kindLabelOf(sel.kind)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                    )
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.deselect_clip),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
            }
            // Every tool on one strip that scrolls sideways (from the right in Arabic).
            BoxWithConstraints(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .widthIn(min = maxWidth),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    if (sel != null) {
                        PrimaryClipTools(sel, viewModel)
                        SecondaryClipTools(sel, viewModel)
                        PrimaryGlobalTools(state, viewModel, onAddPip, showSplit = false)
                    } else {
                        PrimaryGlobalTools(state, viewModel, onAddPip)
                    }
                    SecondaryGlobalTools(viewModel)
                }
            }
        }
    }
}

/** Picks a photo, cuts out its subject and adds it as a layer. */
@Composable
private fun RemoveBackgroundButton(state: UiState, viewModel: EditorViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Tied to this composable: leaving the toolbar cancels a removal still in flight.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val failed = stringResource(R.string.remove_background_failed)
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val cut = removeBackground(context, uri)
                busy = false
                if (cut != null) {
                    viewModel.importPip(cut)
                } else {
                    android.widget.Toast.makeText(context, failed, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    ToolButton(
        Icons.Outlined.AutoFixHigh,
        stringResource(R.string.remove_background),
        enabled = !busy && !state.importing,
    ) {
        picker.launch(
            androidx.activity.result.PickVisualMediaRequest(
                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
            ),
        )
    }
}

/** The few actions used on almost every edit of the selected clip. */
@Composable
private fun PrimaryClipTools(sel: ClipUi, viewModel: EditorViewModel) {
    val split: @Composable () -> Unit = {
        ToolButton(Icons.Outlined.ContentCut, stringResource(R.string.split)) {
            viewModel.splitAtPlayhead()
        }
    }
    val trim: @Composable () -> Unit = {
        ToolButton(Icons.Outlined.Crop, stringResource(R.string.trim)) {
            viewModel.openTool(Tools.TRIM)
        }
    }
    val volume: @Composable () -> Unit = {
        ToolButton(
            Icons.AutoMirrored.Outlined.VolumeUp,
            stringResource(R.string.volume),
        ) {
            viewModel.openTool(Tools.AUDIO)
        }
    }
    val transform: @Composable () -> Unit = {
        ToolButton(Icons.Outlined.OpenInFull, stringResource(R.string.transform)) {
            viewModel.openTool(Tools.TRANSFORM)
        }
    }
    if (sel.kind == "video" || sel.kind == "image" || sel.kind == "overlay") {
        ToolButton(Icons.Outlined.AspectRatio, stringResource(R.string.crop_frame)) {
            viewModel.openTool(Tools.CROP)
        }
        ToolButton(Icons.Outlined.Wallpaper, stringResource(R.string.green_screen)) {
            // Starts from the green preset; the panel tunes colour and tolerance.
            if (viewModel.selectedChromaKey() == null) {
                viewModel.setChromaKey(app.clipforge.core.model.rendering.ChromaKey.Settings())
            }
            viewModel.openTool(Tools.LAYERS)
        }
        ToolButton(Icons.Outlined.Rotate90DegreesCcw, stringResource(R.string.rotate)) {
            viewModel.openTool(Tools.ROTATE)
        }
    }
    when (sel.kind) {
        "video", "image" -> {
            split()
            trim()
            volume()
        }
        "overlay" -> {
            trim()
            transform()
        }
        "audio" -> {
            split()
            trim()
            volume()
        }
        "text", "subtitle" -> {
            ToolButton(
                Icons.Outlined.TextFields,
                if (sel.kind == "text") stringResource(R.string.edit_text)
                else stringResource(R.string.edit_cues),
            ) {
                viewModel.openTool(if (sel.kind == "text") Tools.TEXT else Tools.SUBTITLES)
            }
            split()
            transform()
        }
    }
    ToolButton(Icons.Outlined.Delete, stringResource(R.string.delete)) {
        viewModel.deleteSelectedClip()
    }
}

/**
 * The selected clip's remaining tools. KEYFRAMES applies to every clip that carries transform
 * keyframes: video and still clips on a video track, and PiP images on an overlay track (their
 * position, size, rotation and opacity animate over time). The TRANSFORM slider panel stays a
 * video / still tool: a PiP image is placed with the on-canvas handles.
 */
@Composable
private fun SecondaryClipTools(sel: ClipUi, viewModel: EditorViewModel) {
    val panel: @Composable (ImageVector, Int, String) -> Unit = { icon, label, tool ->
        ToolButton(icon, stringResource(label)) { viewModel.openTool(tool) }
    }
    val visual = sel.kind == "video" || sel.kind == "image" || sel.kind == "overlay"
    if (visual || sel.kind == "audio") {
        panel(Icons.Outlined.Speed, R.string.speed, Tools.SPEED)
    }
    if (visual) {
        if (sel.kind != "overlay") {
            panel(Icons.Outlined.OpenInFull, R.string.transform, Tools.TRANSFORM)
        }
        panel(Icons.Outlined.Timeline, R.string.keyframes, Tools.KEYFRAMES)
        panel(Icons.Outlined.Tune, R.string.effects, Tools.EFFECTS)
        panel(Icons.Outlined.SyncAlt, R.string.transition, Tools.TRANSITIONS)
        panel(Icons.Outlined.Layers, R.string.blend_and_mask, Tools.LAYERS)
    }
    ToolButton(Icons.Outlined.ContentCopy, stringResource(R.string.duplicate_clip)) {
        viewModel.duplicateSelectedClip()
    }
    if (sel.kind == "video") {
        ToolButton(Icons.Outlined.AcUnit, stringResource(R.string.freeze_frame)) {
            viewModel.freezeFrameAtPlayhead()
        }
    }
    if (visual) {
        ToolButton(Icons.Outlined.DeleteSweep, stringResource(R.string.ripple)) {
            viewModel.rippleDeleteSelectedClip()
        }
    }
}

/** Add media, text and music; Split (when shown) is disabled when the playhead is over no clip. */
@Composable
private fun PrimaryGlobalTools(
    state: UiState,
    viewModel: EditorViewModel,
    onAddPip: () -> Unit,
    showSplit: Boolean = true,
) {
    ToolButton(Icons.Outlined.AspectRatio, stringResource(R.string.canvas)) {
        viewModel.openTool(Tools.CANVAS)
    }
    ToolButton(Icons.Outlined.MusicNote, stringResource(R.string.track_music)) {
        viewModel.openTool(Tools.AUDIO)
    }
    ToolButton(Icons.Outlined.TextFields, stringResource(R.string.text)) {
        viewModel.openTool(Tools.TEXT)
    }
    ToolButton(Icons.Outlined.VideoLibrary, stringResource(R.string.add_pip), onClick = onAddPip)
    ToolButton(Icons.Outlined.EmojiEmotions, stringResource(R.string.stickers)) {
        viewModel.openTool(Tools.STICKER)
    }
    ToolButton(Icons.Outlined.Brush, stringResource(R.string.draw)) {
        viewModel.openTool(Tools.DRAW)
    }
    RemoveBackgroundButton(state, viewModel)
    if (showSplit) {
        // Split works with the playhead inside ANY clip even without a selection.
        // derivedStateOf: recompose only when the answer flips, not on every playhead tick.
        val position = viewModel.livePositionUs.collectAsState()
        val clips by rememberUpdatedState(state.clips)
        val playheadInsideClip by remember {
            derivedStateOf {
                val pos = position.value
                clips.any { it.timelineStartUs <= pos && pos < it.timelineStartUs + it.durationUs }
            }
        }
        ToolButton(
            Icons.Outlined.ContentCut,
            stringResource(R.string.split),
            enabled = playheadInsideClip,
        ) {
            viewModel.splitAtPlayhead()
        }
    }
}

/** Less frequent project-wide tools. */
@Composable
private fun SecondaryGlobalTools(
    viewModel: EditorViewModel,
) {
    val panel: @Composable (ImageVector, Int, String) -> Unit = { icon, label, tool ->
        ToolButton(icon, stringResource(label)) { viewModel.openTool(tool) }
    }
    panel(Icons.Outlined.Subtitles, R.string.subtitles, Tools.SUBTITLES)
    panel(Icons.Outlined.Inventory2, R.string.media_bin, Tools.MEDIA)
}

/**
 * Compact tool-pill switcher pinned INSIDE the open tool sheet: switching Trim → Speed →
 * Effects → Transform is ONE tap instead of Close → scroll the bar → re-open. The pills mirror
 * the ContextualTools panel sets (actions like Delete/Split stay on the main bar) plus the
 * always-available global panels.
 */
@Composable
internal fun ToolSheetSwitcher(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    val activeTool = state.activeTool
    // Panel tools relevant to the selected clip's kind (mirrors ContextualTools).
    val contextual: List<Pair<String, Int>> = when (sel?.kind) {
        "video", "image" -> listOf(
            Tools.CROP to R.string.crop_frame,
            Tools.ROTATE to R.string.rotate,
            Tools.TRIM to R.string.trim,
            Tools.SPEED to R.string.speed,
            Tools.TRANSFORM to R.string.transform,
            Tools.AUDIO to R.string.volume,
            Tools.EFFECTS to R.string.effects,
            Tools.TRANSITIONS to R.string.transition,
            Tools.KEYFRAMES to R.string.keyframes,
            Tools.LAYERS to R.string.blend_and_mask,
        )
        "overlay" -> listOf(
            Tools.CROP to R.string.crop_frame,
            Tools.ROTATE to R.string.rotate,
            Tools.TRIM to R.string.trim,
            Tools.SPEED to R.string.speed,
            Tools.TRANSFORM to R.string.transform,
            Tools.EFFECTS to R.string.effects,
            Tools.TRANSITIONS to R.string.transition,
            Tools.LAYERS to R.string.blend_and_mask,
        )
        "audio" -> listOf(
            Tools.AUDIO to R.string.volume,
            Tools.SPEED to R.string.speed,
            Tools.TRIM to R.string.trim,
        )
        "text" -> listOf(Tools.TEXT to R.string.edit_text, Tools.TRANSFORM to R.string.transform)
        "subtitle" -> listOf(Tools.SUBTITLES to R.string.edit_cues, Tools.TRANSFORM to R.string.transform)
        else -> emptyList()
    }
    // Always-available global panels — reachable from the sheet without closing it.
    val globals = listOf(
        Tools.TEXT to R.string.text,
        Tools.SUBTITLES to R.string.subtitles,
        Tools.AUDIO to R.string.audio_and_volume,
        Tools.CANVAS to R.string.canvas,
        Tools.TRACKS to R.string.tracks,
        Tools.MEDIA to R.string.media_bin,
    )
    val options = (contextual + globals).distinctBy { it.first }
    val listState = rememberLazyListState()
    // Keep the open tool in view. The row follows the layout direction, so Arabic starts at the right.
    LaunchedEffect(activeTool, options.size) {
        val index = options.indexOfFirst { it.first == activeTool }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { it.first }) { (tool, label) ->
            FilterChip(
                selected = tool == activeTool,
                onClick = { viewModel.openTool(tool) },
                label = { Text(stringResource(label)) },
            )
        }
    }
}

@Composable
private fun kindLabelOf(kind: String): Int = when (kind) {
    "video" -> R.string.track_video
    "image" -> R.string.kind_photo
    "overlay" -> R.string.track_logo
    "audio" -> R.string.track_music
    "text" -> R.string.text
    else -> R.string.track_subs
}

/**
 * One tool: the icon on a 44dp tile (a tinted container while enabled, transparent while
 * disabled) with the caption beneath. The tile reads as a button, not as loose iconography.
 */
@Composable
private fun ToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val color = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Column(
        modifier = Modifier
            .width(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh
                    else MaterialTheme.colorScheme.surfaceContainer,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (enabled) MaterialTheme.colorScheme.primary else color,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
