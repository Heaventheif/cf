package app.clipforge.core.model.rendering

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Aspect-preserving placement of the project canvas inside a render target whose pixel aspect
 * differs from it. The composition engine draws in normalized canvas units (the canvas is 1×1
 * with the PROJECT's physical aspect), so rendering it into a target of another aspect would
 * stretch the picture. The export has exactly this case: the encoder's alignment requirement
 * turns 1920×1080 into 1920×1088 (BUG-11). The fix is a centered viewport with the canvas
 * aspect; the remainder of the target keeps the canvas background color.
 */
object CanvasFit {

    /** A GL viewport rectangle in target pixels. */
    data class Viewport(val x: Int, val y: Int, val width: Int, val height: Int) {
        val isFull: Boolean get() = x == 0 && y == 0
    }

    /**
     * Aspect differences below this fraction of the output aspect are rounding noise (an even /
     * aligned size of the same picture), not a different shape: the full target is used so no
     * one-pixel bars appear on ordinary exports.
     */
    const val RELATIVE_TOLERANCE = 0.002

    /**
     * The centered viewport that shows a [canvasWidth]×[canvasHeight] picture undistorted in a
     * [outWidth]×[outHeight] target: the largest integer rectangle with the canvas aspect
     * (uniform scale, centered, rounded). Malformed inputs give the full target.
     */
    fun viewport(canvasWidth: Int, canvasHeight: Int, outWidth: Int, outHeight: Int): Viewport {
        val full = Viewport(0, 0, outWidth, outHeight)
        if (canvasWidth <= 0 || canvasHeight <= 0) return full
        if (outWidth <= 0 || outHeight <= 0) return full
        val canvasAspect = canvasWidth.toDouble() / canvasHeight
        val outAspect = outWidth.toDouble() / outHeight
        if (abs(canvasAspect - outAspect) <= RELATIVE_TOLERANCE * outAspect) return full
        val scale = min(outWidth.toDouble() / canvasAspect, outHeight.toDouble())
        val w = max(1, (canvasAspect * scale).roundToInt()).coerceAtMost(outWidth)
        val h = max(1, scale.roundToInt()).coerceAtMost(outHeight)
        return Viewport((outWidth - w) / 2, (outHeight - h) / 2, w, h)
    }
}
