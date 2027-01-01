package app.clipforge.media.rendering.gl

import kotlin.math.cos
import kotlin.math.sin

/**
 * QuadMath: the pure-Kotlin twin of the vertex-shader quad math and the
 * effect-kernel texel step.
 */
object QuadMath {

    data class Vec2(val x: Float, val y: Float)

    /**
     * Destination position of one quad corner on the normalized canvas — the same math as
     * VERTEX_SHADER
     */
    fun transform(
        posX: Float,
        posY: Float,
        destX: Float,
        destY: Float,
        destW: Float,
        destH: Float,
        rotationDegrees: Float,
        aspect: Float,
    ): Vec2 {
        val rad = Math.toRadians(rotationDegrees.toDouble())
        val cos = cos(rad).toFloat()
        val sin = sin(rad).toFloat()
        // GLSL: mat2(cos, -sin, sin, cos) * v == (cos * v.x + sin * v.y, -sin * v.x + cos * v.y)
        val centeredX = posX * 0.5f * destW
        val centeredY = posY * 0.5f * destH
        val squareX = centeredX
        val squareY = centeredY / aspect
        val rotatedX = cos * squareX + sin * squareY
        val rotatedY = -sin * squareX + cos * squareY
        val backX = rotatedX
        val backY = rotatedY * aspect
        val centerX = destX + destW * 0.5f
        val centerY = destY + destH * 0.5f
        return Vec2(backX + centerX, backY + centerY)
    }

    /**
     * One source texel in normalized texture space: kernels must step by `1 /
     * textureWidth` / `1 / textureHeight`, NOT by `1 / cropSpan` — crop spans are UV units (~1.0),
     * so the old value made blur/sharpen step a whole texture per tap.
     */
    fun texelStep(texW: Int, texH: Int): Vec2 =
        Vec2(1f / texW.coerceAtLeast(1), 1f / texH.coerceAtLeast(1))

    /** The pure twin of the shader's `cornerAlpha()` SDF, for JVM unit tests. */
    fun cornerSdf(
        uvX: Float,
        uvY: Float,
        rectW: Float,
        rectH: Float,
        radiusPp: Float,
        aspect: Float,
    ): Float {
        val pX = (uvX - 0.5f) * rectW * aspect
        val pY = (uvY - 0.5f) * rectH
        val halfX = rectW * 0.5f * aspect
        val halfY = rectH * 0.5f
        val qX = kotlin.math.abs(pX) - halfX + radiusPp
        val qY = kotlin.math.abs(pY) - halfY + radiusPp
        val maxX = kotlin.math.max(qX, 0f)
        val maxY = kotlin.math.max(qY, 0f)
        return kotlin.math.sqrt(maxX * maxX + maxY * maxY) +
            kotlin.math.min(kotlin.math.max(qX, qY), 0f) - radiusPp
    }

    /**
     * Helper — the corner radius CompositionRenderer must pass as uCorner: the fraction
     * of the layer's SHORTER side, converted into the PIXEL-PROPORTIONAL units the SDF
     * measures in (x scaled by [aspect]). The shorter side is therefore compared AFTER
     * the aspect scaling: min(width·aspect, height). The old min(width, height)-then-
     * conditionally-scale picked the wrong side for layers that are narrower in NORMALIZED
     * units but wider in PIXELS (e.g. 500×400 px on 1920×1080), inflating the radius past
     * the actual shorter half-side and distorting the corners.
     */
    fun cornerRadiusPp(
        cornerFrac: Float,
        rectW: Float,
        rectH: Float,
        aspect: Float,
    ): Float {
        val frac = cornerFrac.coerceIn(0f, 0.5f)
        return frac * kotlin.math.min(rectW * aspect, rectH)
    }
}
