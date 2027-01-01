package app.clipforge.feature.editor.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioColorSwatches
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSegmentedControl
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.TextColors
import app.clipforge.feature.editor.ThinSlider
import kotlinx.coroutines.delay
import app.clipforge.feature.editor.UiState

private enum class TextTab { FONT, COLOUR, STROKE, TIME, ANIMATION }

private val TextFonts = listOf<String?>("sans", "serif", "monospace", "cursive")

/** Text colors offered for both TEXT fill and its stroke. */
private val StrokeColors = listOf("#000000", "#FFFFFF", "#FDD835", "#FF5252", "#40C4FF", "#69F0AE")

/** Localized display label for a font family id (null = system default). */
@Composable
private fun fontLabel(id: String?): String = when (id) {
    "sans" -> stringResource(R.string.font_sans)
    "serif" -> stringResource(R.string.font_serif)
    "monospace" -> stringResource(R.string.font_mono)
    "cursive" -> stringResource(R.string.font_script)
    else -> stringResource(R.string.font_default)
}

/** Text panel. */
@Composable
internal fun TextPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip?.takeIf { it.kind == "text" || it.kind == "subtitle" }
    // Local edits: remember(sel?.id) only — a key of sel.text would RESET the field (and the
    // caret) on every committed edit. External changes (Undo/Redo, another panel, a different
    // clip selected) sync in through the LaunchedEffect below, which only overwrites the local
    // value when it genuinely DIFFERS from it (the user's own keystroke commit echoes back the
    // same text and is skipped — the field is never rebuilt, the caret never jumps).
    var text by remember(sel?.id) { mutableStateOf(sel?.text ?: "") }
    var style by remember(sel?.id) {
        mutableStateOf(sel?.textStyle ?: TextStyle(fontSizeSp = 28f, bold = true))
    }
    var seconds by remember(sel?.id) {
        mutableFloatStateOf(((sel?.durationUs ?: 3_000_000L) / 1_000_000f).coerceIn(1f, 15f))
    }
    // Snapshot of the selection's current committed values, read inside the effects to decide
    // "external change" without re-launching on every field write.
    val selText = sel?.text
    val selStyle = sel?.textStyle
    val selDurationUs = sel?.durationUs
    // SEPARATE effects per field: a style-only commit (a font-size/stroke/shadow slider drag
    // runs UpdateTextClipCommand with text = null) changes ONLY selStyle — the old combined
    // effect relaunched on selStyle too and overwrote the user's UNCOMMITTED typing with the
    // stale selText. Each field now syncs only when ITS committed value changes.
    LaunchedEffect(sel?.id, selText) {
        val incomingText = selText ?: ""
        if (text != incomingText) text = incomingText
    }
    // Commit-then-undo can leave selText unchanged if the refresh raced, so also resync after a
    // real undo or redo — detected as the stack flags flipping (redo becoming available, or
    // undo becoming available again). An ordinary commit while redo is merely AVAILABLE used to
    // overwrite the user's uncommitted draft on every session revision.
    var lastStackFlags by remember(sel?.id) { mutableStateOf(state.canUndo to state.canRedo) }
    LaunchedEffect(state.sessionRevision, state.canUndo, state.canRedo) {
        val now = state.canUndo to state.canRedo
        val undoOrRedo = stackFlagsFlipped(lastStackFlags, now)
        lastStackFlags = now
        val incomingText = selText ?: ""
        if (undoOrRedo && text != incomingText) text = incomingText
    }
    LaunchedEffect(sel?.id, selStyle, state.sessionRevision, state.canUndo, state.canRedo) {
        val incomingStyle = selStyle ?: TextStyle(fontSizeSp = 28f, bold = true)
        if (style != incomingStyle) style = incomingStyle
    }
    // Duration syncs too: undo/redo of an UpdateTextClip with a different duration never
    // reached the seconds slider (nothing watched it before).
    LaunchedEffect(sel?.id, selDurationUs) {
        val incoming = ((selDurationUs ?: 3_000_000L) / 1_000_000f).coerceIn(1f, 15f)
        if (seconds != incoming) seconds = incoming
    }

    /** LIVE application to the real preview (undoable, one command each). */
    fun applyLive() {
        val target = sel ?: return
        // Drop any stranded typing/style TRANSIENT first: the committed command below is now
        // the truth, and a stale TransientOverride would keep overriding the preview until
        // the panel closes or the selection changes.
        viewModel.cancelTransient()
        viewModel.updateText(target.id, text.ifBlank { target.text ?: " " }, style, (seconds * 1_000_000).toLong())
    }

    /**
     * NO-BLIND-CONTROLS: while a style slider is DRAGGED, the live style streams to the
     * preview only (TransientOverride.textStyle — no project change, no history entry); the
     * release lands as ONE undoable UpdateTextClipCommand via commitTransient().
     */
    fun pushLiveStyle() {
        val target = sel ?: return
        viewModel.beginTransient(target.id)
        viewModel.updateTransient(
            TransientOverride(
                clipId = target.id,
                // Carry the uncommitted draft so a style drag never drops typed text from the preview.
                text = text.ifBlank { target.text ?: " " },
                textStyle = style,
            ),
        )
    }

    fun commitLiveStyle() {
        viewModel.commitTransient()
        val target = sel ?: return
        val draft = text.ifBlank { target.text ?: " " }
        if (draft != (target.text ?: "")) {
            // The style commit clears the transient; re-push the draft so the typed text stays visible.
            viewModel.beginTransient(target.id)
            viewModel.updateTransient(
                TransientOverride(clipId = target.id, text = draft, textStyle = style),
            )
        }
    }

    // Leaving the panel never strands a live text draft or style drag on the preview.
    DisposableEffect(sel?.id) {
        onDispose { viewModel.cancelTransient() }
    }

    // One options group at a time, so the whole panel fits without scrolling.
    var tab by rememberSaveable { mutableStateOf(TextTab.FONT) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextDraftRow(
            text = text,
            onText = { text = it },
            hasSelection = sel != null,
            onCommit = {
                val durationUs = (seconds * 1_000_000).toLong()
                if (sel != null) {
                    viewModel.cancelTransient()
                    viewModel.updateText(sel.id, text.trim(), style, durationUs)
                } else {
                    viewModel.addText(text.trim(), style, durationUs = durationUs)
                }
            },
        )

        // LIVE TYPING PREVIEW (Phase 3): each debounced keystroke streams the draft through
        // the transient channel (no command, no history) — the canvas shows what the user
        // types without waiting for the Update tap; the button still lands the real command.
        TextTypingPreview(viewModel, sel?.id, sel?.text, text, style)

        StudioSegmentedControl(
            options = listOf(
                TextTab.FONT to stringResource(R.string.font),
                TextTab.COLOUR to stringResource(R.string.colour),
                TextTab.STROKE to stringResource(R.string.stroke),
                TextTab.TIME to stringResource(R.string.duration_short),
                TextTab.ANIMATION to stringResource(R.string.text_animation),
            ),
            selected = tab,
            onSelect = { tab = it },
        )

        when (tab) {
            TextTab.FONT -> TextFontTab(
                style = style,
                onStyle = { style = it },
                onApply = { applyLive() },
                onLiveStyle = { pushLiveStyle() },
                onCommitStyle = { commitLiveStyle() },
            )
            TextTab.COLOUR -> TextColourTab(
                style = style,
                onStyle = { style = it },
                onApply = { applyLive() },
            )
            TextTab.STROKE -> TextStrokeTab(
                style = style,
                onStyle = { style = it },
                onApply = { applyLive() },
                onLiveStyle = { pushLiveStyle() },
                onCommitStyle = { commitLiveStyle() },
            )
            TextTab.TIME -> TextTimeTab(
                seconds = seconds,
                onSeconds = { seconds = it },
                onApply = { applyLive() },
            )
            TextTab.ANIMATION -> TextAnimationSection(
                settings = sel?.textAnimation,
                onChange = { viewModel.setTextAnimation(it) },
            )
        }
    }
}

/** Typing debounce: fast typing coalesces into one transient push per ~120 ms. */

/** Debounced live typing preview: streams the draft through the transient channel. */
@Composable
private fun TextTypingPreview(
    viewModel: EditorViewModel,
    targetId: String?,
    targetText: String?,
    text: String,
    style: TextStyle,
) {
    LaunchedEffect(targetId, text) {
        val id = targetId ?: return@LaunchedEffect
        if (text.trim() != targetText) {
            delay(TYPING_PREVIEW_DEBOUNCE_MS)
            viewModel.updateTransient(
                TransientOverride(
                    clipId = id,
                    text = text.ifBlank { " " },
                    textStyle = style,
                ),
            )
        } else {
            viewModel.cancelTransient()
        }
    }
}

/** Draft text field + add/update button of [TextPanel]. */
@Composable
private fun TextDraftRow(
    text: String,
    onText: (String) -> Unit,
    hasSelection: Boolean,
    onCommit: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            label = { Text(stringResource(R.string.your_text)) },
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
        FilledIconButton(
            onClick = onCommit,
            enabled = text.isNotBlank(),
        ) {
            Icon(
                if (hasSelection) Icons.Outlined.Check else Icons.Outlined.Add,
                contentDescription =
                    stringResource(if (hasSelection) R.string.update_text else R.string.add_at_playhead),
            )
        }
    }
}

/** FONT tab: family dropdown, style pills and the live-previewed font-size slider. */
@Composable
private fun TextFontTab(
    style: TextStyle,
    onStyle: (TextStyle) -> Unit,
    onApply: () -> Unit,
    onLiveStyle: () -> Unit,
    onCommitStyle: () -> Unit,
) {
        StudioDropdown(
            label = stringResource(R.string.font),
            options = (listOf<String?>(null) + TextFonts).map { it to fontLabel(it) },
            selected = style.fontFamily,
            onSelect = {
                onStyle(style.copy(fontFamily = it))
                onApply()
            },
        )
        // Style pills
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = style.bold,
                onClick = {
                    onStyle(style.copy(bold = !style.bold))
                    onApply()
                },
                label = { Text(stringResource(R.string.bold)) },
            )
            FilterChip(
                selected = style.backgroundColorHex != null,
                onClick = {
                    onStyle(style.copy(
                        backgroundColorHex = if (style.backgroundColorHex == null) "#99000000" else null,
                    ))
                    onApply()
                },
                label = { Text(stringResource(R.string.box)) },
            )
            // RTL paragraph direction (Arabic/mixed lines) — honored by the
            // burn-in renderer (TextRenderer) in preview AND export.
            FilterChip(
                selected = style.rtl,
                onClick = {
                    onStyle(style.copy(rtl = !style.rtl))
                    onApply()
                },
                label = { Text(stringResource(R.string.rtl_text)) },
            )
        }

        StudioSliderRow(
            label = stringResource(R.string.font),
            value = style.fontSizeSp,
            onValueChange = {
                // P4.17 kept: the undoable command still lands ONCE on release. The drag is
                // no longer blind though — the live style streams to the preview through the
                // transient override channel (no history, no autosave).
                onStyle(style.copy(fontSizeSp = it))
                onLiveStyle()
            },
            onValueChangeFinished = { onCommitStyle() },
            valueRange = 12f..96f,
            defaultValue = 28f,
            formatValue = { "${it.toInt()} sp" },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 12f..96f)
        }
}

/** COLOUR tab: fill swatches and alignment. */
@Composable
private fun TextColourTab(
    style: TextStyle,
    onStyle: (TextStyle) -> Unit,
    onApply: () -> Unit,
) {
        // Fill colour
        StudioColorSwatches(
            colors = TextColors,
            selectedHex = style.colorHex,
            onSelect = {
                // TextStyle.colorHex is non-null; "none" keeps the current colour.
                it?.let { hex -> onStyle(style.copy(colorHex = hex)) }
                onApply()
            },
        )

        // Alignment: segmented control
        StudioSegmentedControl(
            options = listOf(
                app.clipforge.core.model.project.TextStyle.TextAlignment.START to stringResource(R.string.align_start),
                app.clipforge.core.model.project.TextStyle.TextAlignment.CENTER to stringResource(R.string.align_center),
                app.clipforge.core.model.project.TextStyle.TextAlignment.END to stringResource(R.string.align_end),
            ),
            selected = style.alignment,
            onSelect = {
                onStyle(style.copy(alignment = it))
                onApply()
            },
        )
}

/** STROKE tab: stroke width/colour and shadow sliders. */
@Composable
private fun TextStrokeTab(
    style: TextStyle,
    onStyle: (TextStyle) -> Unit,
    onApply: () -> Unit,
    onLiveStyle: () -> Unit,
    onCommitStyle: () -> Unit,
) {
        // Stroke (width slider + colour swatches)
        StudioSliderRow(
            label = stringResource(R.string.stroke),
            value = style.strokeWidthPx,
            onValueChange = {
                onStyle(style.copy(
                    strokeWidthPx = it,
                    strokeColorHex = if (it > 0f) (style.strokeColorHex ?: "#000000") else style.strokeColorHex,
                ))
                onLiveStyle()
            },
            onValueChangeFinished = { onCommitStyle() },
            valueRange = 0f..20f,
            defaultValue = 0f,
            formatValue = { "${it.toInt()} px" },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..20f)
        }
        StudioColorSwatches(
            colors = StrokeColors,
            selectedHex = style.strokeColorHex,
            allowNone = true,
            onSelect = {
                val next = style.copy(strokeColorHex = it)
                onStyle(
                    if (it != null && style.strokeWidthPx <= 0f) next.copy(strokeWidthPx = 4f)
                    else next,
                )
                onApply()
            },
        )

        // Shadow
        StudioSliderRow(
            label = stringResource(R.string.shadow),
            value = style.shadowRadiusPx,
            onValueChange = {
                onStyle(style.copy(shadowRadiusPx = it))
                onLiveStyle()
            },
            onValueChangeFinished = { onCommitStyle() },
            valueRange = 0f..24f,
            defaultValue = 0f,
            formatValue = { "${it.toInt()} px" },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..24f)
        }
}

/** TIME tab: clip duration slider. */
@Composable
private fun TextTimeTab(
    seconds: Float,
    onSeconds: (Float) -> Unit,
    onApply: () -> Unit,
) {
        // Duration
        StudioSliderRow(
            label = stringResource(R.string.duration_short),
            value = seconds,
            onValueChange = { onSeconds(it) },
            onValueChangeFinished = { onApply() },
            valueRange = 1f..15f,
            defaultValue = 3f,
            formatValue = { "%.1f s".format(it) },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 1f..15f)
        }
}

/** True when the (canUndo, canRedo) flags show an undo or a redo happened between [before] and [now]. */
internal fun stackFlagsFlipped(before: Pair<Boolean, Boolean>, now: Pair<Boolean, Boolean>): Boolean =
    (!before.second && now.second) || (!before.first && now.first)

private const val TYPING_PREVIEW_DEBOUNCE_MS = 120L
