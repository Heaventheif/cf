package app.clipforge.feature.editor

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure layout arithmetic of the editor's phone layout (JVM-testable). The editor is three vertical
 * zones: the preview takes what is left, the transport row and the bottom zone are FIXED. The
 * bottom zone holds either the timeline + tool strip or a tool sheet + the same strip, so opening a
 * tool never changes the preview size.
 */
internal object EditorLayout {
    /** Transport row under the preview (timecode, play, undo / redo, fullscreen). */
    val transportHeight: Dp = 48.dp

    /** Timeline header row (zoom stepper, snap, frame step, tracks). */
    val timelineHeaderHeight: Dp = 48.dp

    /** The contextual tool strip: the last row of every mode. */
    val stripHeight: Dp = 76.dp

    /** Smallest usable bottom zone (header + one and a half lanes + strip). */
    val minZoneHeight: Dp = 208.dp

    /** Largest bottom zone; beyond this the preview gets the space. */
    val maxZoneHeight: Dp = 330.dp

    /** Narrowest tool cell (icon + caption) before the strip offers fewer cells. */
    val minCellWidth: Dp = 60.dp

    /** The leading "selected kind / deselect" cell. */
    val leadingCellWidth: Dp = 56.dp

    const val MIN_CELLS = 3
    const val MAX_CELLS = 6

    /**
     * The height of the fixed bottom zone. [availableHeightDp] is everything below the top bar;
     * [previewMinHeightDp] is what the preview must keep (a 16:9 frame at full width), and the
     * preview never gets less than half of what is left either way.
     */
    fun zoneHeight(availableHeightDp: Float, previewMinHeightDp: Float): Float =
        minOf(
                availableHeightDp - transportHeight.value - previewMinHeightDp,
                availableHeightDp * 0.5f,
            )
            .coerceIn(minZoneHeight.value, maxZoneHeight.value)

    /** The smallest preview height worth protecting: a 16:9 frame at the full [widthDp]. */
    fun previewMinHeight(widthDp: Float): Float = (widthDp * 9f / 16f).coerceAtLeast(180f)

    /**
     * How many equal tool cells fit beside the [leadingCellWidth] chip in [widthDp]; the result
     * drives the strip so it never scrolls and never overlaps.
     */
    fun stripCells(widthDp: Float, hasLeadingChip: Boolean): Int {
        val leading = if (hasLeadingChip) leadingCellWidth.value else 0f
        val cells = ((widthDp - leading) / minCellWidth.value).toInt()
        return cells.coerceIn(MIN_CELLS, MAX_CELLS)
    }

    /**
     * Zoom multiplier after one step of the `− / +` stepper: about 11 % per tap (multiplicative, so
     * the step grows with the zoom), with a floor so very small zoom levels still move.
     */
    fun stepZoom(zoom: Float, zoomIn: Boolean): Float {
        val scaled = if (zoomIn) zoom / ZOOM_STEP_FACTOR else zoom * ZOOM_STEP_FACTOR
        val stepped =
            if (zoomIn) maxOf(scaled, zoom + MIN_ZOOM_STEP) else minOf(scaled, zoom - MIN_ZOOM_STEP)
        return stepped.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    /** The whole timeline fits the viewport: the zoom multiplier for [durationUs]. */
    fun fitZoom(durationUs: Long, viewportPx: Float, basePxPerSecond: Float): Float =
        fitZoomMultiplier(durationUs, viewportPx, basePxPerSecond)

    /** Zoom shown as a rounded percentage (never 0 %). */
    fun zoomPercent(zoom: Float): Int = (zoom * 100f).toInt().coerceAtLeast(1)

    const val MIN_ZOOM = 0.1f
    const val MAX_ZOOM = 40f
    private const val ZOOM_STEP_FACTOR = 0.9f
    private const val MIN_ZOOM_STEP = 0.02f
}
