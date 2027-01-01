package app.clipforge.feature.editor

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * PipHandleGeometry: the PURE math behind the PiP selection frame — layer rect in view pixels,
 * handle positions and drag→transform deltas.
 */
object PipHandleGeometry {

    /** Minimal 2D point (keeps this file free of Compose types). */
    data class Point(val x: Float, val y: Float)

    /**
     * Layer size (w, h) on the normalized canvas — mirrors RenderScene.fitRect's FIT/FILL/CROP
     * math for the layer's own source aspect and the canvas aspect, times the sampled [scale].
     */
    fun layerSize(
        sourceAspect: Float,
        fitMode: app.clipforge.core.model.project.Transform.FitMode,
        scale: Float,
        canvasAspect: Float,
    ): Point {
        val aspect = sourceAspect.coerceIn(0.3f, 3f)
        val w: Float
        val h: Float
        when (fitMode) {
            app.clipforge.core.model.project.Transform.FitMode.FIT -> {
                if (aspect >= canvasAspect) {
                    w = 1f; h = canvasAspect / aspect
                } else {
                    h = 1f; w = aspect / canvasAspect
                }
            }
            app.clipforge.core.model.project.Transform.FitMode.CROP -> {
                // P2.9 parity: CROP covers the canvas but the drawn rect is CLAMPED INSIDE
                // (the overflow is expressed through the source crop window, not the rect) —
                // the selection frame matches RenderScene.fitRect's CROP exactly.
                if (aspect >= canvasAspect) {
                    h = 1f; w = kotlin.math.min(aspect / canvasAspect, 1f)
                } else {
                    w = 1f; h = kotlin.math.min(canvasAspect / aspect, 1f)
                }
            }
            app.clipforge.core.model.project.Transform.FitMode.FILL -> {
                // FILL covers the canvas; the overflowing side is drawn (crop happens at the
                // canvas edge, not in the rect).
                if (aspect >= canvasAspect) {
                    h = 1f; w = aspect / canvasAspect
                } else {
                    w = 1f; h = canvasAspect / aspect
                }
            }
        }
        return Point(w * scale, h * scale)
    }

    /** The drawn selection frame for a layer, all values in VIEW pixels, top-down. */
    data class Frame(
        /** Layer centre in view px — the point scale/rotation act around. */
        val pivot: Point,
        val rotDeg: Float,
        /** Centre of the DRAWN frame (content centre rotated with the layer). */
        val frameCenter: Point,
        val halfW: Float,
        val halfH: Float,
        /** Handle positions as offsets from [frameCenter] (unrotated space). */
        val handles: List<Point>,
        /** Rotation handle offset from [frameCenter] (above the frame). */
        val rotHandle: Point,
        /** Rounded-corner radius in px (text frames get a fixed small radius). */
        val cornerPx: Float,
    )

    /** Frame geometry in view px. */
    fun frameGeometry(
        viewW: Float,
        viewH: Float,
        posX: Float,
        posY: Float,
        scale: Float,
        rotDeg: Float,
        sourceAspect: Float,
        fitMode: app.clipforge.core.model.project.Transform.FitMode,
        canvasAspect: Float,
        contentRect: FloatArray?,
        isText: Boolean,
        cornerRadius: Float,
        padPx: Float,
        minHalfPx: Float,
        rotOffsetPx: Float,
    ): Frame {
        val size = layerSize(sourceAspect, fitMode, scale, canvasAspect)
        val wPx = size.x * viewW
        val hPx = size.y * viewH
        val r = contentRect ?: floatArrayOf(0f, 0f, 1f, 1f)
        val pad = if (isText) padPx else 0f
        val halfW = max((r[2] - r[0]) * wPx / 2f + pad, minHalfPx)
        val halfH = max((r[3] - r[1]) * hPx / 2f + pad, minHalfPx)
        // Content centre relative to the layer centre, then rotated with the layer.
        val ox = ((r[0] + r[2]) / 2f - 0.5f) * wPx
        val oy = ((r[1] + r[3]) / 2f - 0.5f) * hPx
        val rad = Math.toRadians(rotDeg.toDouble())
        val cos = cos(rad).toFloat()
        val sin = sin(rad).toFloat()
        // TOP-DOWN pivot: positionY = 0 is the canvas TOP (RenderScene.fitRect).
        val pivot = Point(posX * viewW, posY * viewH)
        val frameCenter = Point(pivot.x + ox * cos - oy * sin, pivot.y + ox * sin + oy * cos)
        val corners = listOf(
            Point(-halfW, -halfH), Point(halfW, -halfH),
            Point(halfW, halfH), Point(-halfW, halfH),
        )
        val handles = if (isText) {
            corners + listOf(Point(-halfW, 0f), Point(halfW, 0f))                        // 6 points
        } else {
            corners + listOf(
                Point(0f, -halfH), Point(halfW, 0f),
                Point(0f, halfH), Point(-halfW, 0f),
            )                                                            // 8 points
        }
        val corner = if (isText) 4f else cornerRadius.coerceIn(0f, 0.5f) * kotlin.math.min(wPx, hPx)
        return Frame(
            pivot, rotDeg, frameCenter, halfW, halfH, handles,
            Point(0f, -halfH - rotOffsetPx), corner,
        )
    }

    // Drag → transform deltas (top-down: +dy on screen = +posY)

    /** MOVE delta in normalized canvas coords for a pixel drag. */
    fun moveDelta(dragDxPx: Float, dragDyPx: Float, viewW: Float, viewH: Float): Point =
        Point(dragDxPx / viewW, dragDyPx / viewH)

    /**
     * RESIZE: scale by distance-to-pivot vs the gesture-start distance — correct at any rotation,
     * for corner AND side handles.
     */
    fun scaledDistance(startDistPx: Float, currentDistPx: Float, startScale: Float): Float {
        val d0 = max(startDistPx, 1f)
        val d1 = max(currentDistPx, 1f)
        return startScale * d1 / d0
    }

    /**
     * Signed rotation delta between two [angleDeg] readings, NORMALIZED into −180..180:
     * atan2 jumps from +179° to −179° when the finger crosses the seam — the naive
     * difference reported −358° for a +2° turn (and +358° for −2°), spinning the layer
     * the wrong way at the seam. [startAngleDeg]/[currentAngleDeg] come from atan2(y, x)
     * in top-down screen space.
     */
    fun rotationDelta(startAngleDeg: Float, currentAngleDeg: Float): Float =
        (currentAngleDeg - startAngleDeg + 180f).mod(360f) - 180f

    /** atan2 in degrees (top-down screen space: y grows downward). */
    fun angleDeg(dx: Float, dy: Float): Float =
        Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()

    /**
     * Wraps any rotation into the canonical −180..180 range (weak-test fix: the overlay's
     * liveValues/angle-snap wrap now lives HERE and is tested against the production helper).
     */
    fun normalizeAngleDeg(rotDeg: Float): Float = (rotDeg + 180f).mod(360f) - 180f
}
