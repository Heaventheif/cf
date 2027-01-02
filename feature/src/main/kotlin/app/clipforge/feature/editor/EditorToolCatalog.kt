package app.clipforge.feature.editor

import app.clipforge.feature.R

/** The sections tools are grouped by in the "More" grid. */
internal enum class ToolGroup {
    EDIT,
    ADJUST,
    STYLE,
    PROJECT,
}

/** One tool of the editor: an id (a [Tools] panel or an action) and its label resource. */
internal data class ToolSpec(val id: String, val label: Int, val group: ToolGroup)

/**
 * EditorToolCatalog: the ONE table deciding which tools belong to which selection. The contextual
 * strip, the "More" grid and the tool sheet all read it, so a clip kind is never offered a tool
 * that does not apply to it (audio has no crop, text has no volume). The list order IS the
 * priority: the most used tools come first and fill the strip.
 */
internal object EditorToolCatalog {
    /** The single add button (video / photo / text / subtitle file / music). */
    const val ADD = "add"
    /** The overflow entry shown when the strip cannot fit every tool. */
    const val MORE = "more"

    // Direct actions (no panel).
    const val SPLIT = "split"
    const val DELETE = "delete"
    const val DUPLICATE = "duplicate"
    const val RIPPLE_DELETE = "ripple_delete"
    const val FREEZE_FRAME = "freeze_frame"

    private val videoTools =
        listOf(
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRIM, R.string.trim, ToolGroup.EDIT),
            ToolSpec(Tools.AUDIO, R.string.volume, ToolGroup.ADJUST),
            ToolSpec(Tools.SPEED, R.string.speed, ToolGroup.ADJUST),
            ToolSpec(Tools.CROP, R.string.crop_frame, ToolGroup.ADJUST),
            ToolSpec(Tools.ROTATE, R.string.rotate, ToolGroup.ADJUST),
            ToolSpec(Tools.TRANSFORM, R.string.transform, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
            ToolSpec(DUPLICATE, R.string.duplicate_clip, ToolGroup.EDIT),
            ToolSpec(RIPPLE_DELETE, R.string.ripple, ToolGroup.EDIT),
            ToolSpec(FREEZE_FRAME, R.string.freeze_frame, ToolGroup.EDIT),
            ToolSpec(Tools.EFFECTS, R.string.effects, ToolGroup.STYLE),
            ToolSpec(Tools.TRANSITIONS, R.string.transition, ToolGroup.STYLE),
            ToolSpec(Tools.KEYFRAMES, R.string.keyframes, ToolGroup.STYLE),
            ToolSpec(Tools.LAYERS, R.string.blend_and_mask, ToolGroup.STYLE),
        )

    private val imageTools =
        listOf(
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRIM, R.string.trim, ToolGroup.EDIT),
            ToolSpec(Tools.CROP, R.string.crop_frame, ToolGroup.ADJUST),
            ToolSpec(Tools.ROTATE, R.string.rotate, ToolGroup.ADJUST),
            ToolSpec(Tools.TRANSFORM, R.string.transform, ToolGroup.ADJUST),
            ToolSpec(Tools.SPEED, R.string.speed, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
            ToolSpec(DUPLICATE, R.string.duplicate_clip, ToolGroup.EDIT),
            ToolSpec(RIPPLE_DELETE, R.string.ripple, ToolGroup.EDIT),
            ToolSpec(Tools.EFFECTS, R.string.effects, ToolGroup.STYLE),
            ToolSpec(Tools.TRANSITIONS, R.string.transition, ToolGroup.STYLE),
            ToolSpec(Tools.KEYFRAMES, R.string.keyframes, ToolGroup.STYLE),
            ToolSpec(Tools.LAYERS, R.string.blend_and_mask, ToolGroup.STYLE),
        )

    private val overlayTools =
        listOf(
            ToolSpec(Tools.TRANSFORM, R.string.transform, ToolGroup.ADJUST),
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRIM, R.string.trim, ToolGroup.EDIT),
            ToolSpec(Tools.CROP, R.string.crop_frame, ToolGroup.ADJUST),
            ToolSpec(Tools.ROTATE, R.string.rotate, ToolGroup.ADJUST),
            ToolSpec(Tools.SPEED, R.string.speed, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
            ToolSpec(DUPLICATE, R.string.duplicate_clip, ToolGroup.EDIT),
            ToolSpec(Tools.EFFECTS, R.string.effects, ToolGroup.STYLE),
            ToolSpec(Tools.TRANSITIONS, R.string.transition, ToolGroup.STYLE),
            ToolSpec(Tools.KEYFRAMES, R.string.keyframes, ToolGroup.STYLE),
            ToolSpec(Tools.LAYERS, R.string.blend_and_mask, ToolGroup.STYLE),
        )

    private val audioTools =
        listOf(
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRIM, R.string.trim, ToolGroup.EDIT),
            ToolSpec(Tools.AUDIO, R.string.volume, ToolGroup.ADJUST),
            ToolSpec(Tools.SPEED, R.string.speed, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
            ToolSpec(DUPLICATE, R.string.duplicate_clip, ToolGroup.EDIT),
        )

    private val textTools =
        listOf(
            ToolSpec(Tools.TEXT, R.string.edit_text, ToolGroup.EDIT),
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRANSFORM, R.string.transform, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
            ToolSpec(DUPLICATE, R.string.duplicate_clip, ToolGroup.EDIT),
        )

    private val subtitleTools =
        listOf(
            ToolSpec(Tools.SUBTITLES, R.string.edit_cues, ToolGroup.EDIT),
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.TRANSFORM, R.string.transform, ToolGroup.ADJUST),
            ToolSpec(DELETE, R.string.delete, ToolGroup.EDIT),
        )

    /** Project-wide tools shown while nothing is selected (the add button leads the strip). */
    private val globalTools =
        listOf(
            ToolSpec(SPLIT, R.string.split, ToolGroup.EDIT),
            ToolSpec(Tools.CANVAS, R.string.canvas, ToolGroup.PROJECT),
            ToolSpec(Tools.STICKER, R.string.stickers, ToolGroup.PROJECT),
            ToolSpec(Tools.SUBTITLES, R.string.subtitles, ToolGroup.PROJECT),
            ToolSpec(Tools.TRACKS, R.string.tracks, ToolGroup.PROJECT),
            ToolSpec(Tools.DRAW, R.string.draw, ToolGroup.PROJECT),
            ToolSpec(Tools.MEDIA, R.string.media_bin, ToolGroup.PROJECT),
        )

    /** Every tool that applies to a clip of [kind], most used first. */
    fun toolsForKind(kind: String?): List<ToolSpec> =
        when (kind) {
            "video" -> videoTools
            "image" -> imageTools
            "overlay" -> overlayTools
            "audio" -> audioTools
            "text" -> textTools
            "subtitle" -> subtitleTools
            else -> emptyList()
        }

    /** The project tools, most used first. */
    fun globalTools(): List<ToolSpec> = globalTools

    /** Panels that only make sense for the SELECTED clip; they close when it is deselected. */
    private val CLIP_ONLY =
        setOf(
            Tools.TRIM,
            Tools.CROP,
            Tools.ROTATE,
            Tools.SPEED,
            Tools.TRANSFORM,
            Tools.EFFECTS,
            Tools.TRANSITIONS,
            Tools.KEYFRAMES,
            Tools.LAYERS,
        )

    /** True for a panel that cannot work without a selected clip. */
    fun isClipOnly(toolId: String): Boolean = toolId in CLIP_ONLY

    /** The spec of [id] across every list (null for an unknown id). */
    fun spec(id: String): ToolSpec? =
        videoTools.firstOrNull { it.id == id }
            ?: imageTools.firstOrNull { it.id == id }
            ?: overlayTools.firstOrNull { it.id == id }
            ?: audioTools.firstOrNull { it.id == id }
            ?: textTools.firstOrNull { it.id == id }
            ?: subtitleTools.firstOrNull { it.id == id }
            ?: globalTools.firstOrNull { it.id == id }

    /** [toolsForKind] grouped by section, in [ToolGroup] order; empty sections are skipped. */
    fun groupedTools(kind: String?): List<Pair<ToolGroup, List<ToolSpec>>> {
        val all = if (kind == null) globalTools else toolsForKind(kind)
        return ToolGroup.entries
            .map { group -> group to all.filter { it.group == group } }
            .filter { it.second.isNotEmpty() }
    }

    /**
     * The ids the strip shows for [kind] (null = nothing selected) in [slots] equal cells. Without
     * a selection the first cell is [ADD]; whenever the list does not fit, the last cell becomes
     * [MORE] instead of hiding tools on a scrolling row.
     */
    fun stripTools(kind: String?, slots: Int): List<String> {
        val capacity = slots.coerceAtLeast(0)
        return if (kind == null) {
            listOf(ADD) + fit(globalTools().map { it.id }, capacity - 1)
        } else {
            fit(toolsForKind(kind).map { it.id }, capacity)
        }
    }

    /** [ids] when they fit in [capacity] cells, else the first `capacity - 1` plus [MORE]. */
    private fun fit(ids: List<String>, capacity: Int): List<String> =
        when {
            capacity <= 0 -> emptyList()
            ids.size <= capacity -> ids
            capacity == 1 -> listOf(MORE)
            else -> ids.take(capacity - 1) + MORE
        }
}
