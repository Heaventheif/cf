package app.clipforge.media.effects

import app.clipforge.core.model.project.Transform
import app.clipforge.media.rendering.gl.QuadMath
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WP3: the REAL KeyframedTransformEffect.getMatrix() (android.graphics.Matrix, mapPoints)
 * against the GL reference QuadMath.transform, in PIXELS, for 16:9, 9:16, 1:1 at
 * 0/30/45/90/-45 degrees, scale != 1 and a non-zero position. The JVM-only
 * KeyframedTransformAspectParityTest checks a hand-written TWIN (rotatedCornerNdc); this
 * test checks the production matrix itself — android.graphics.Matrix.setRotate and the
 * shader convention mat2(cos, -sin, sin, cos) transpose each other (opposite sign), which
 * a twin can never catch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeyframedTransformMatrixParityTest {

    private class Size(val w: Float, val h: Float) {
        val aspect: Float get() = w / h
    }

    private val sizes = listOf(Size(1920f, 1080f), Size(1080f, 1920f), Size(1080f, 1080f))
    private val angles = listOf(0f, 30f, 45f, 90f, -45f)

    /** The effect for the given params (position normalized 0..1, like the editor stores it). */
    private fun effect(rotationDeg: Float, scale: Float, posX: Float, posY: Float, aspect: Float) =
        KeyframedTransformEffect(
            base = Transform(
                positionX = posX, positionY = posY,
                scale = scale, rotationDegrees = rotationDeg,
            ),
            keyframes = emptyList(),
            clipTimelineStartUs = 0L,
            canvasAspect = aspect,
        )

    /** Corner destination in canvas PIXELS (y-down) under the REAL production matrix. */
    private fun matrixCornerPx(
        effect: KeyframedTransformEffect,
        ndcX: Float,
        ndcY: Float,
        size: Size,
    ): Pair<Float, Float> {
        val m = effect.getMatrix(0L)
        val pts = floatArrayOf(ndcX, ndcY)
        m.mapPoints(pts)
        // NDC (y up) → pixels (y down), same conversion both sides.
        return ((pts[0] + 1f) * 0.5f * size.w) to ((1f - pts[1]) * 0.5f * size.h)
    }

    /** Corner destination in canvas PIXELS (y-down) under the GL reference (QuadMath). */
    private fun glCornerPx(
        cornerX: Float,
        cornerY: Float,
        rotationDeg: Float,
        size: Size,
        scale: Float,
        ndcDx: Float,
        ndcDy: Float,
    ): Pair<Float, Float> {
        // QuadMath multiplies the corner by 0.5 internally; feed it the raw ±1 quad coords
        // (same as the renderer). The layer translation rides the dest rect origin.
        val posX = cornerX
        val posY = cornerY
        val destX = (1f - scale) * 0.5f + ndcDx * 0.5f
        // The GL y-up dest center is (positionX, 1 - positionY); matrixParamsAt encodes
        // ndcDx = (posX - 0.5) * 2 and ndcDy = (0.5 - posY) * 2.
        val destY = 0.5f + ndcDy * 0.5f - scale * 0.5f
        val v = QuadMath.transform(
            posX = posX, posY = posY,
            destX = destX, destY = destY,
            destW = scale, destH = scale,
            rotationDegrees = rotationDeg,
            aspect = size.aspect,
        )
        return (v.x * size.w) to ((1f - v.y) * size.h)
    }

    private fun assertParity(size: Size, rotationDeg: Float, scale: Float, posX: Float, posY: Float) {
        val e = effect(rotationDeg, scale, posX, posY, size.aspect)
        val p = e.matrixParamsAt(0L)
        for ((nx, ny) in listOf(-1f to -1f, 1f to -1f, -1f to 1f, 1f to 1f)) {
            val (mx, my) = matrixCornerPx(e, nx, ny, size)
            val (gx, gy) = glCornerPx(nx, ny, rotationDeg, size, scale, p.dx, p.dy)
            assertEquals(
                "rot=$rotationDeg ${size.w}x${size.h} scale=$scale pos=($posX,$posY) corner($nx,$ny) x",
                gx, mx, 0.5f,
            )
            assertEquals(
                "rot=$rotationDeg ${size.w}x${size.h} scale=$scale pos=($posX,$posY) corner($nx,$ny) y",
                gy, my, 0.5f,
            )
        }
    }

    @Test
    fun `real getMatrix matches QuadMath for every aspect angle scale and position`() {
        for (size in sizes) {
            for (angle in angles) {
                assertParity(size, angle, scale = 1f, posX = 0.5f, posY = 0.5f)
                assertParity(size, angle, scale = 0.7f, posX = 0.5f, posY = 0.5f)
                assertParity(size, angle, scale = 1.3f, posX = 0.35f, posY = 0.62f)
            }
        }
    }

    @Test
    fun `rotation direction matches the GL shader - 30 degrees moves the top-right corner the same way`() {
        val size = Size(1920f, 1080f)
        val e = effect(30f, 1f, 0.5f, 0.5f, size.aspect)
        val (mx, my) = matrixCornerPx(e, 1f, 1f, size)
        val (gx, gy) = glCornerPx(1f, 1f, 30f, size, 1f, 0f, 0f)
        // A pure sign flip (opposite direction) shows up as a huge delta here.
        assertEquals(gx, mx, 0.5f)
        assertEquals(gy, my, 0.5f)
    }
}
