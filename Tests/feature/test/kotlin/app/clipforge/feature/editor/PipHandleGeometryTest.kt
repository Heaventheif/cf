package app.clipforge.feature.editor

import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.media.rendering.CompositionEngine
import app.clipforge.media.rendering.RenderScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PipHandleGeometryTest: the pure PiP selection-frame geometry must use the SAME top-down
 * convention as RenderScene.fitRect (positionY = 0 is the canvas TOP) — the old overlay
 * assumed GL bottom-up, drew the wireframe mirrored and moved vertical drags the wrong way.
 */
class PipHandleGeometryTest {

    private fun layer() = CompositionEngine.Layer(
        clipId = "c1",
        kind = CompositionEngine.Layer.Kind.VIDEO,
        z = 0,
        timelineStartUs = 0L,
        durationUs = 1_000_000L,
        transform = Transform(),
    )

    private fun sample(
        posX: Double, posY: Double, scale: Double = 1.0, rot: Double = 0.0,
    ) = KeyframeEvaluator.TransformSample(
        positionX = posX, positionY = posY, scale = scale,
        rotationDegrees = rot, opacity = 1.0,
    )

    /**
     * THE contract: the wireframe centre equals fitRect's centre × view size — for FIT/FILL/CROP,
     * 16:9 and 9:16 canvases, rotation 0/90/45, positionY at 0, 0.5 and 1.
     */
    @Test
    fun `wireframe centre equals fitRect centre times view size for all combos`() {
        val aspects = mapOf("16:9" to 16f / 9f, "9:16" to 9f / 16f)
        val sourceAspects = listOf(16f / 9f, 9f / 16f, 1f)
        val rotDegs = listOf(0f, 90f, 45f)
        val posesY = listOf(0f, 0.5f, 1f)
        val viewW = 1920f
        val viewH = 1080f
        for ((canvasName, canvasAspect) in aspects) {
            for (fit in Transform.FitMode.entries) {
                for (srcAspect in sourceAspects) {
                    for (rot in rotDegs) {
                        for (posY in posesY) {
                            val posX = 0.5f
                            // 1) The renderer's frame via RenderScene.fitRect.
                            val rect = RenderScene.fitRect(
                                layer(), sample(posX.toDouble(), posY.toDouble()),
                                fit, aspect = srcAspect.toDouble(),
                                canvasAspect = canvasAspect.toDouble(),
                            )
                            val cx = (rect.left + rect.right) / 2f
                            val cy = (rect.top + rect.bottom) / 2f
                            // 2) The overlay's frame via the pure geometry
                            //    (no contentRect → frame hugs the whole layer).
                            val frame = PipHandleGeometry.frameGeometry(
                                viewW = viewW, viewH = viewH,
                                posX = posX, posY = posY, scale = 1f, rotDeg = rot,
                                sourceAspect = srcAspect, fitMode = fit,
                                canvasAspect = canvasAspect,
                                contentRect = null, isText = false, cornerRadius = 0f,
                                padPx = 0f, minHalfPx = 0f, rotOffsetPx = 30f,
                            )
                            assertEquals("$canvasName/$fit/rot=$rot posY=$posY cx", cx * viewW, frame.frameCenter.x, 0.5f)
                            assertEquals("$canvasName/$fit/rot=$rot posY=$posY cy", cy * viewH, frame.frameCenter.y, 0.5f)
                        }
                    }
                }
            }
        }
    }

    /** posY = 0 puts the pivot at the view TOP (not the bottom). */
    @Test
    fun `positionY 0 is the top of the view`() {
        val frame = PipHandleGeometry.frameGeometry(
            viewW = 1000f, viewH = 500f,
            posX = 0.5f, posY = 0f, scale = 0.5f, rotDeg = 0f,
            sourceAspect = 1f, fitMode = Transform.FitMode.FIT, canvasAspect = 2f,
            contentRect = null, isText = false, cornerRadius = 0f,
            padPx = 0f, minHalfPx = 0f, rotOffsetPx = 30f,
        )
        assertEquals(500f, frame.pivot.x, 1e-4f)
        assertEquals(0f, frame.pivot.y, 1e-4f)
    }

    /** a drag of +dy moves the layer DOWN on screen. */
    @Test
    fun `positive dy drag moves the layer down on screen`() {
        val delta = PipHandleGeometry.moveDelta(
            dragDxPx = 0f, dragDyPx = +100f, viewW = 1000f, viewH = 500f,
        )
        assertEquals(0f, delta.x, 1e-6f)
        assertEquals(100f / 500f, delta.y, 1e-6f)   // posY INCREASES (top-down)
        // Same through the full gesture: start 0.5 + positive dy > 0.5.
        val newY = (0.5f + delta.y)
        assertTrue(newY > 0.5f)
    }

    /** A negative drag moves the layer up — symmetric sanity. */
    @Test
    fun `negative dy drag moves the layer up on screen`() {
        val delta = PipHandleGeometry.moveDelta(0f, -100f, 1000f, 500f)
        assertEquals(-100f / 500f, delta.y, 1e-6f)
    }

    /** Handles: 4 corners (+ side points), rotation handle above the frame. */
    @Test
    fun `handle positions and rotation handle are anchored to the frame`() {
        val frame = PipHandleGeometry.frameGeometry(
            viewW = 1000f, viewH = 500f,
            posX = 0.5f, posY = 0.5f, scale = 1f, rotDeg = 0f,
            sourceAspect = 2f, fitMode = Transform.FitMode.FIT, canvasAspect = 2f,
            contentRect = null, isText = false, cornerRadius = 0f,
            padPx = 0f, minHalfPx = 0f, rotOffsetPx = 30f,
        )
        // Full-size layer on a 2:1 canvas, source 2:1 → layer is 1000×500 px.
        assertEquals(1000f, frame.halfW * 2f, 1f)
        assertEquals(500f, frame.halfH * 2f, 1f)
        // First four handles are the corners.
        assertEquals(-frame.halfW, frame.handles[0].x, 1e-4f)
        assertEquals(-frame.halfH, frame.handles[0].y, 1e-4f)
        assertEquals(frame.halfW, frame.handles[1].x, 1e-4f)
        assertEquals(frame.halfH, frame.handles[2].y, 1e-4f)
        // 8 handles for a picture layer (4 corners + 4 side points).
        assertEquals(8, frame.handles.size)
        // Rotation handle sits ABOVE the frame top edge by the offset.
        assertEquals(-frame.halfH - 30f, frame.rotHandle.y, 1e-4f)
        assertEquals(0f, frame.rotHandle.x, 1e-4f)
    }

    /** Text frames get 6 handles and a fixed corner radius. */
    @Test
    fun `text frame has six handles`() {
        val frame = PipHandleGeometry.frameGeometry(
            viewW = 1000f, viewH = 500f,
            posX = 0.5f, posY = 0.5f, scale = 1f, rotDeg = 0f,
            sourceAspect = 2f, fitMode = Transform.FitMode.FIT, canvasAspect = 2f,
            contentRect = floatArrayOf(0.2f, 0.3f, 0.8f, 0.7f),
            isText = true, cornerRadius = 0f,
            padPx = 6f, minHalfPx = 22f, rotOffsetPx = 30f,
        )
        assertEquals(6, frame.handles.size)
        assertEquals(4f, frame.cornerPx, 1e-4f)
    }

    /** contentRect shifts the drawn frame to the element's real content. */
    @Test
    fun `contentRect hugs the frame to the content`() {
        val frame = PipHandleGeometry.frameGeometry(
            viewW = 1000f, viewH = 500f,
            posX = 0.5f, posY = 0.5f, scale = 1f, rotDeg = 0f,
            sourceAspect = 2f, fitMode = Transform.FitMode.FIT, canvasAspect = 2f,
            contentRect = floatArrayOf(0.5f, 0.5f, 1f, 1f),   // bottom-right quadrant
            isText = false, cornerRadius = 0f,
            padPx = 0f, minHalfPx = 0f, rotOffsetPx = 30f,
        )
        // Layer is 500px square; content occupies the bottom-right quarter.
        assertEquals(750f, frame.frameCenter.x, 1e-4f)
        assertEquals(375f, frame.frameCenter.y, 1e-4f)
    }

    /** layerSize mirrors RenderScene.fitRect's FIT/FILL/CROP math. */
    @Test
    fun `layerSize mirrors fitRect fit math`() {
        val aspects = listOf(16f / 9f, 9f / 16f, 1f)
        for (canvasAspect in listOf(16f / 9f, 9f / 16f)) {
            for (srcAspect in aspects) {
                for (fit in Transform.FitMode.entries) {
                    val rect = RenderScene.fitRect(
                        layer(), sample(0.5, 0.5), fit,
                        aspect = srcAspect.toDouble(), canvasAspect = canvasAspect.toDouble(),
                    )
                    val size = PipHandleGeometry.layerSize(srcAspect, fit, 1f, canvasAspect)
                    assertEquals("$fit/$srcAspect/$canvasAspect w", rect.width, size.x, 1e-4f)
                    assertEquals("$fit/$srcAspect/$canvasAspect h", rect.height, size.y, 1e-4f)
                }
            }
        }
    }

    /** Rotation of the frame centre around the pivot follows the layer rotation. */
    @Test
    fun `rotated content offset rotates around the pivot`() {
        // Content in the bottom-right quadrant; rotating 90° moves it to the
        // bottom-LEFT (top-down screen space): x offset +250 → −250, y stays +250.
        val frame = PipHandleGeometry.frameGeometry(
            viewW = 1000f, viewH = 1000f,
            posX = 0.5f, posY = 0.5f, scale = 1f, rotDeg = 90f,
            sourceAspect = 1f, fitMode = Transform.FitMode.FIT, canvasAspect = 1f,
            contentRect = floatArrayOf(0.5f, 0.5f, 1f, 1f),
            isText = false, cornerRadius = 0f,
            padPx = 0f, minHalfPx = 0f, rotOffsetPx = 30f,
        )
        assertEquals(250f, frame.frameCenter.x, 1e-3f)   // was +250 → rotates to −250
        assertEquals(750f, frame.frameCenter.y, 1e-3f)
    }

    /** Scale from distances: the resize gesture math is unchanged. */
    @Test
    fun `scaledDistance grows with the current distance`() {
        assertEquals(1.5f, PipHandleGeometry.scaledDistance(100f, 150f, 1f), 1e-4f)
        assertEquals(0.5f, PipHandleGeometry.scaledDistance(200f, 100f, 1f), 1e-4f)
        // Degenerate zero distances never divide by zero.
        assertEquals(1f, PipHandleGeometry.scaledDistance(0f, 0f, 1f), 1e-4f)
    }
}
