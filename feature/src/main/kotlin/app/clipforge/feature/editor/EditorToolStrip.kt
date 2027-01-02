package app.clipforge.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Rotate90DegreesCcw
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.SyncAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R

/** The five things most users add; the rest sit in the sheet's secondary row. */
private val PRIMARY_ADDS =
    listOf(
        AddTarget.VIDEO,
        AddTarget.IMAGE,
        AddTarget.TEXT,
        AddTarget.SUBTITLE_FILE,
        AddTarget.MUSIC,
    )
private val SECONDARY_ADDS =
    listOf(
        AddTarget.OVERLAY,
        AddTarget.STICKERS,
        AddTarget.DRAW,
        AddTarget.CUTOUT,
        AddTarget.AUDIO_FROM_VIDEO,
    )

/** Tool ids that run at once instead of opening a panel. */
private val ACTION_IDS =
    setOf(
        EditorToolCatalog.SPLIT,
        EditorToolCatalog.DELETE,
        EditorToolCatalog.DUPLICATE,
        EditorToolCatalog.RIPPLE_DELETE,
        EditorToolCatalog.FREEZE_FRAME,
    )

/** Opens the panel of [id], or runs it when it is a direct action. */
internal fun runTool(id: String, viewModel: EditorViewModel) {
    when (id) {
        EditorToolCatalog.SPLIT -> viewModel.splitAtPlayhead()
        EditorToolCatalog.DELETE -> viewModel.deleteSelectedClip()
        EditorToolCatalog.DUPLICATE -> viewModel.duplicateSelectedClip()
        EditorToolCatalog.RIPPLE_DELETE -> viewModel.rippleDeleteSelectedClip()
        EditorToolCatalog.FREEZE_FRAME -> viewModel.freezeFrameAtPlayhead()
        else -> viewModel.openTool(id)
    }
}

@Composable
internal fun toolTitle(tool: String, state: UiState): String =
    when (tool) {
        Tools.TRIM -> stringResource(R.string.trim)
        Tools.SPEED -> stringResource(R.string.speed)
        Tools.CROP -> stringResource(R.string.crop_frame)
        Tools.DRAW -> stringResource(R.string.draw)
        Tools.STICKER -> stringResource(R.string.stickers)
        Tools.ROTATE -> stringResource(R.string.rotate)
        Tools.AUDIO -> stringResource(R.string.audio_and_volume)
        Tools.TEXT -> {
            val k = state.selectedClip?.kind
            if (k == "text" || k == "subtitle") stringResource(R.string.edit_text)
            else stringResource(R.string.add_text)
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

/** The strip caption of a tool: short enough for one line in a 60dp cell. */
internal fun toolLabel(toolId: String): Int =
    when (toolId) {
        Tools.LAYERS -> R.string.mask
        else -> EditorToolCatalog.spec(toolId)?.label ?: R.string.tool
    }

internal fun kindLabelOf(kind: String): Int =
    when (kind) {
        "video" -> R.string.track_video
        "image" -> R.string.kind_photo
        "overlay" -> R.string.track_logo
        "audio" -> R.string.track_music
        "text" -> R.string.text
        else -> R.string.track_subs
    }

internal fun toolIcon(toolId: String): ImageVector =
    when (toolId) {
        EditorToolCatalog.SPLIT -> Icons.Outlined.ContentCut
        EditorToolCatalog.DELETE -> Icons.Outlined.Delete
        EditorToolCatalog.DUPLICATE -> Icons.Outlined.ContentCopy
        EditorToolCatalog.RIPPLE_DELETE -> Icons.Outlined.DeleteSweep
        EditorToolCatalog.FREEZE_FRAME -> Icons.Outlined.AcUnit
        EditorToolCatalog.ADD -> Icons.Default.Add
        Tools.TRIM -> Icons.Outlined.Crop
        Tools.CROP -> Icons.Outlined.AspectRatio
        Tools.AUDIO -> Icons.AutoMirrored.Outlined.VolumeUp
        Tools.SPEED -> Icons.Outlined.Speed
        Tools.TRANSFORM -> Icons.Outlined.OpenInFull
        Tools.ROTATE -> Icons.Outlined.Rotate90DegreesCcw
        Tools.EFFECTS -> Icons.Outlined.AutoFixHigh
        Tools.TRANSITIONS -> Icons.Outlined.SyncAlt
        Tools.KEYFRAMES -> Icons.Outlined.Timeline
        Tools.LAYERS -> Icons.Outlined.Layers
        Tools.TEXT -> Icons.Outlined.TextFields
        Tools.SUBTITLES -> Icons.Outlined.Subtitles
        Tools.CANVAS -> Icons.Outlined.Wallpaper
        Tools.STICKER -> Icons.Outlined.EmojiEmotions
        Tools.DRAW -> Icons.Outlined.Brush
        Tools.TRACKS -> Icons.Outlined.ViewAgenda
        Tools.MEDIA -> Icons.Outlined.Inventory2
        else -> Icons.Outlined.MoreHoriz
    }

/** The icon of a clip kind (the strip's selection chip and the tool sheet's header). */
internal fun kindIcon(kind: String): ImageVector =
    when (kind) {
        "video" -> Icons.Outlined.Movie
        "image" -> Icons.Outlined.Image
        "overlay" -> Icons.Outlined.PictureInPictureAlt
        "audio" -> Icons.Outlined.MusicNote
        "text" -> Icons.Outlined.TextFields
        else -> Icons.Outlined.Subtitles
    }

private fun addIcon(target: AddTarget): ImageVector =
    when (target) {
        AddTarget.VIDEO -> Icons.Outlined.Movie
        AddTarget.IMAGE -> Icons.Outlined.Image
        AddTarget.TEXT -> Icons.Outlined.TextFields
        AddTarget.SUBTITLE_FILE -> Icons.Outlined.Subtitles
        AddTarget.MUSIC -> Icons.Outlined.MusicNote
        AddTarget.OVERLAY -> Icons.Outlined.PictureInPictureAlt
        AddTarget.STICKERS -> Icons.Outlined.EmojiEmotions
        AddTarget.DRAW -> Icons.Outlined.Brush
        AddTarget.CUTOUT -> Icons.Outlined.AutoFixHigh
        AddTarget.AUDIO_FROM_VIDEO -> Icons.Outlined.AudioFile
    }

@Composable
private fun groupTitle(group: ToolGroup): String =
    when (group) {
        ToolGroup.EDIT -> stringResource(R.string.tool_group_edit)
        ToolGroup.ADJUST -> stringResource(R.string.tool_group_adjust)
        ToolGroup.STYLE -> stringResource(R.string.tool_group_style)
        ToolGroup.PROJECT -> stringResource(R.string.tool_group_project)
    }

/**
 * The contextual tool strip: the LAST row of the editor in every mode, so the tools never move. It
 * shows only the tools of the current selection (the add button first while nothing is selected) in
 * as many equal cells as the width allows — the row never scrolls, never overlaps, and the last
 * cell opens the "More" grid when tools do not fit.
 */
@Composable
internal fun EditorToolStrip(
    state: UiState,
    viewModel: EditorViewModel,
    onAdd: () -> Unit,
    onMore: () -> Unit,
) {
    val sel = state.selectedClip
    val activeTool = state.activeTool
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(EditorLayout.stripHeight)) {
            val cells = EditorLayout.stripCells(maxWidth.value, hasLeadingChip = sel != null)
            val ids = remember(sel?.kind, cells) { EditorToolCatalog.stripTools(sel?.kind, cells) }
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sel != null) {
                    SelectionChip(
                        kind = sel.kind,
                        onDeselect = {
                            viewModel.selectClip(null)
                            // A tool that edits the selection leaves with it.
                            if (activeTool != null && EditorToolCatalog.isClipOnly(activeTool))
                                viewModel.closeTool()
                        },
                        modifier = Modifier.width(EditorLayout.leadingCellWidth),
                    )
                }
                ids.forEach { id ->
                    when (id) {
                        EditorToolCatalog.ADD ->
                            ToolCell(
                                icon = Icons.Default.Add,
                                label = stringResource(R.string.add_media),
                                emphasized = true,
                                enabled = !state.importing,
                                onClick = onAdd,
                                modifier = Modifier.weight(1f),
                            )
                        EditorToolCatalog.MORE ->
                            ToolCell(
                                icon = Icons.Outlined.MoreHoriz,
                                label = stringResource(R.string.more_tools),
                                onClick = onMore,
                                modifier = Modifier.weight(1f),
                            )
                        EditorToolCatalog.SPLIT ->
                            SplitCell(
                                selected = sel,
                                clips = state.clips,
                                viewModel = viewModel,
                                modifier = Modifier.weight(1f),
                            )
                        else ->
                            ToolCell(
                                icon = toolIcon(id),
                                label = stringResource(toolLabel(id)),
                                // A panel tool reads as active while its sheet is open; actions
                                // never do.
                                selected = id !in ACTION_IDS && id == activeTool,
                                onClick = { runTool(id, viewModel) },
                                modifier = Modifier.weight(1f),
                            )
                    }
                }
            }
        }
    }
}

/**
 * Split follows the playhead: enabled while the playhead is inside the selected clip (any clip when
 * nothing is selected). Its own live-position observer keeps the rest of the strip still.
 */
@Composable
private fun SplitCell(
    selected: ClipUi?,
    clips: List<ClipUi>,
    viewModel: EditorViewModel,
    modifier: Modifier,
) {
    val position by viewModel.livePositionUs.collectAsState()
    val liveClips by rememberUpdatedState(clips)
    val enabled by
        remember(selected) {
            derivedStateOf {
                val pos = position
                if (selected != null) {
                    selected.timelineStartUs <= pos &&
                        pos < selected.timelineStartUs + selected.durationUs
                } else {
                    liveClips.any {
                        it.timelineStartUs <= pos && pos < it.timelineStartUs + it.durationUs
                    }
                }
            }
        }
    ToolCell(
        icon = Icons.Outlined.ContentCut,
        label = stringResource(R.string.split),
        enabled = enabled,
        onClick = { viewModel.splitAtPlayhead() },
        modifier = modifier,
    )
}

/** The leading cell while a clip is selected: its kind, and a tap deselects it. */
@Composable
private fun SelectionChip(kind: String, onDeselect: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = stringResource(kindLabelOf(kind))
    val deselect = stringResource(R.string.deselect_clip)
    Column(
        modifier =
            modifier
                .heightIn(min = 64.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onDeselect)
                .semantics(mergeDescendants = true) { contentDescription = "$label, $deselect" }
                .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(scheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                kindIcon(kind),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Box(
                Modifier.align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(scheme.onSurfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = null,
                    tint = scheme.surface,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** One strip cell: an icon tile over a one-line caption; the whole cell is the button. */
@Composable
private fun ToolCell(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    selected: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tile =
        when {
            !enabled -> scheme.surfaceContainer
            emphasized -> scheme.primary
            selected -> scheme.primaryContainer
            else -> scheme.surfaceContainerHigh
        }
    val tint =
        when {
            !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.38f)
            emphasized -> scheme.onPrimary
            selected -> scheme.onPrimaryContainer
            else -> scheme.primary
        }
    Column(
        modifier =
            modifier
                .heightIn(min = 64.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .semantics { role = Role.Button }
                .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(if (emphasized) 44.dp else 40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tile),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.38f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

private const val GRID_COLUMNS = 4

/** A grid row: [count] equal cells, each a [RowScope] slot, so tiles never overlap. */
@Composable
private fun GridRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

/** The add sheet of the single "+" button: five primary tiles, then the rarer additions. */
@Composable
internal fun AddMediaSheet(
    onDismiss: () -> Unit,
    onPick: (AddTarget) -> Unit,
    importing: Boolean,
    cutoutBusy: Boolean,
) {
    EditorSheet(onDismiss) {
        Text(stringResource(R.string.add_media_title), style = MaterialTheme.typography.titleMedium)
        GridRow {
            PRIMARY_ADDS.forEach { target ->
                AddTile(target, enabled = !importing, modifier = Modifier.weight(1f)) {
                    onPick(target)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Text(
            stringResource(R.string.add_media_more),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        GridRow {
            SECONDARY_ADDS.forEach { target ->
                val enabled = !importing && !(cutoutBusy && target == AddTarget.CUTOUT)
                AddTile(target, enabled = enabled, modifier = Modifier.weight(1f)) {
                    onPick(target)
                }
            }
        }
    }
}

/** The "More" grid: every tool of the current selection, grouped by what it does. */
@Composable
internal fun ToolPickerSheet(
    kind: String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    EditorSheet(onDismiss) {
        val title = stringResource(R.string.more_tools)
        val heading = if (kind == null) title else "$title · ${stringResource(kindLabelOf(kind))}"
        Text(heading, style = MaterialTheme.typography.titleMedium)
        EditorToolCatalog.groupedTools(kind).forEach { (group, tools) ->
            Text(
                groupTitle(group),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
            tools.chunked(GRID_COLUMNS).forEach { rowTools ->
                GridRow {
                    rowTools.forEach { spec ->
                        ToolCell(
                            icon = toolIcon(spec.id),
                            label = stringResource(spec.label),
                            onClick = { onPick(spec.id) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(GRID_COLUMNS - rowTools.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * The shared modal of the add sheet and the "More" grid: the tool sheet's top radius and surface,
 * then the caller's rows over a scrolling column.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

/** One add tile: a larger icon tile with a two-line caption; a direct child of a [GridRow]. */
@Composable
private fun AddTile(target: AddTarget, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .heightIn(min = 72.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .semantics { role = Role.Button }
                .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(52.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (enabled) scheme.surfaceContainerHigh else scheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                addIcon(target),
                contentDescription = null,
                tint = if (enabled) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.38f),
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            stringResource(target.label),
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.38f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
