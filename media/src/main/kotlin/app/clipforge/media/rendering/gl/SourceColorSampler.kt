package app.clipforge.media.rendering.gl

import android.opengl.GLES30
import app.clipforge.media.rendering.RenderScene
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Maps a point of the preview canvas onto the SOURCE picture of a layer — the inverse of the
 * quad placement in CompositionRenderer.VERTEX_SHADER (position, scale, rotation in
 * pixel-proportional space) followed by the source crop. Pure math, shared by the key-colour
 * eyedropper and its test.
 */
object LayerHitTest {

    /**
     * Source coordinates (u, v in 0..1, v measured from the TOP of the source) of the canvas
     * point ([canvasX] right, [canvasY] down, both 0..1), or null when the point misses the layer.
     * [aspect] is the canvas width / height in pixels.
     */
    fun sourceUvAt(layer: RenderScene.Layer, canvasX: Float, canvasY: Float, aspect: Float): Pair<Float, Float>? {
        val rect = layer.rect
        val destW = rect.width
        val destH = rect.height
        if (destW <= 0f || destH <= 0f) return null
        // GL-normalized canvas: y up. The quad's centre is the rect's centre.
        val cx = rect.left + destW / 2f
        val cy = (1f - rect.bottom) + destH / 2f
        val px = canvasX - cx
        val py = (1f - canvasY) - cy
        // Into pixel-proportional space, then undo the rotation (the transpose of the forward matrix).
        val sx = px
        val sy = py / max(aspect, 1e-4f)
        val rad = Math.toRadians(layer.transform.rotationDegrees.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val qx = c * sx - s * sy
        val qy = (s * sx + c * sy) * aspect
        val posU = qx / (0.5f * destW)
        val posV = qy / (0.5f * destH)
        val u = (posU + 1f) / 2f
        val v = (posV + 1f) / 2f
        if (u !in 0f..1f || v !in 0f..1f) return null
        // The shader samples the source with the GL-oriented crop (y flipped against the model).
        val glV = (1f - layer.cropBottom) + v * (layer.cropBottom - layer.cropTop)
        return (layer.cropLeft + u * (layer.cropRight - layer.cropLeft)) to (1f - glV)
    }
}

/**
 * Reads colours out of the SOURCE picture of a layer (before any effect), for the chroma key
 * eyedropper: a small box under a point of the preview, or the border ring of the frame for the
 * automatic screen estimate. GL thread only; the layers of the last rendered frame are the
 * input, so what is sampled is exactly what the key will see.
 */
internal class SourceColorSampler(private val pool: FboPool, private val oes: OesCompositionRenderer) {

    private class Placed(val layer: RenderScene.Layer, val texture: CompositionRenderer.LayerTexture)

    private var placed: Map<String, Placed> = emptyMap()
    private var program: GlProgram? = null

    /** The layers of the frame just rendered (CompositionOrchestrator.renderFrame). */
    fun remember(layers: List<Pair<RenderScene.Layer, CompositionRenderer.LayerTexture>>) {
        placed = layers.associate { it.first.clipId to Placed(it.first, it.second) }
    }

    /**
     * Median colour (ARGB) of the source over a box of [radiusPx] around the canvas point
     * ([canvasX] right, [canvasY] down, 0..1), or null when the point misses the clip.
     */
    fun sampleBox(clipId: String, canvasX: Float, canvasY: Float, radiusPx: Int, width: Int, height: Int): Int? {
        val p = placed[clipId] ?: return null
        val uv = LayerHitTest.sourceUvAt(p.layer, canvasX, canvasY, width.toFloat() / height.coerceAtLeast(1))
            ?: return null
        val size = sourceSize(p, width, height)
        val px = (uv.first * size[0]).toInt()
        // v is measured from the top; GL reads from the bottom.
        val py = ((1f - uv.second) * size[1]).toInt()
        val x = (px - radiusPx).coerceAtLeast(0)
        val y = (py - radiusPx).coerceAtLeast(0)
        val w = min(radiusPx * 2 + 1, size[0] - x)
        val h = min(radiusPx * 2 + 1, size[1] - y)
        if (w <= 0 || h <= 0) return null
        val bytes = read(p, width, height, x, y, w, h) ?: return null
        return median(toPixels(bytes))
    }

    /**
     * Median colour (ARGB) of the border ring of the clip's source frame: the automatic estimate
     * of the screen colour, on the usual assumption that the screen fills the edges.
     */
    fun sampleBorder(clipId: String): Int? {
        val p = placed[clipId] ?: return null
        val side = BORDER_SAMPLE_SIDE
        val bytes = readScaled(p, side) ?: return null
        val pixels = toPixels(bytes)
        val ring = ArrayList<IntArray>(side * 4)
        val inset = (side * BORDER_FRACTION).toInt().coerceAtLeast(1)
        for (y in 0 until side) for (x in 0 until side) {
            // Distance to the nearest frame edge, in texels of the reduced picture.
            val edge = min(min(x, y), min(side - 1 - x, side - 1 - y))
            if (edge < inset) ring += pixels[y * side + x]
        }
        return median(ring)
    }

    fun release() {
        program?.release()
        program = null
        placed = emptyMap()
    }

    /** The 2D texture size of the layer's source ([w, h]): the converted frame for video. */
    private fun sourceSize(p: Placed, width: Int, height: Int): IntArray =
        if (p.texture.oes) {
            val (w, h) = MuxPlan.oesScratchSize(p.layer.rect.width, p.layer.rect.height, width, height)
            intArrayOf(w, h)
        } else {
            intArrayOf(if (p.texture.texW > 0) p.texture.texW else width, if (p.texture.texH > 0) p.texture.texH else height)
        }

    /** RGBA bytes of a region of the source picture, read from the same texture the shader samples. */
    private fun read(p: Placed, width: Int, height: Int, x: Int, y: Int, w: Int, h: Int): ByteArray? {
        val size = sourceSize(p, width, height)
        var scratch: FboPool.Fbo? = null
        var tempFbo = 0
        try {
            val fbo: Int
            if (p.texture.oes) {
                scratch = pool.acquire(size[0], size[1])
                if (p.texture.texMatrix != null) {
                    oes.convertTo2D(p.texture.id, scratch.id, size[0], size[1], p.texture.texMatrix)
                } else {
                    oes.convertTo2D(p.texture.id, scratch.id, size[0], size[1])
                }
                fbo = scratch.id
            } else {
                val ids = IntArray(1)
                GLES30.glGenFramebuffers(1, ids, 0)
                tempFbo = ids[0]
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, tempFbo)
                GLES30.glFramebufferTexture2D(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, p.texture.id, 0,
                )
                if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) return null
                fbo = tempFbo
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            val buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(x, y, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
            return ByteArray(w * h * 4).also { buffer.get(it) }
        } finally {
            if (tempFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(tempFbo), 0)
            scratch?.let { pool.release(it) }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** RGBA bytes of the whole source picture reduced to [side] x [side] texels. */
    private fun readScaled(p: Placed, side: Int): ByteArray? {
        val scratch = pool.acquire(side, side)
        try {
            if (p.texture.oes) {
                if (p.texture.texMatrix != null) {
                    oes.convertTo2D(p.texture.id, scratch.id, side, side, p.texture.texMatrix)
                } else {
                    oes.convertTo2D(p.texture.id, scratch.id, side, side)
                }
            } else {
                val prog = program ?: GlProgram(DOWNSCALE_VERTEX, DOWNSCALE_FRAGMENT).also { it.compile(); program = it }
                GLES30.glDisable(GLES30.GL_BLEND)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scratch.id)
                GLES30.glViewport(0, 0, side, side)
                prog.use()
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, p.texture.id)
                prog.setInt("uTexture", 0)
                prog.drawQuad()
            }
            val buffer = ByteBuffer.allocateDirect(side * side * 4).order(ByteOrder.nativeOrder())
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scratch.id)
            GLES30.glReadPixels(0, 0, side, side, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
            return ByteArray(side * side * 4).also { buffer.get(it) }
        } finally {
            pool.release(scratch)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** RGBA bytes -> one (r, g, b, a) entry per pixel, components 0..255. */
    private fun toPixels(bytes: ByteArray): List<IntArray> =
        (0 until bytes.size / 4).map { i -> IntArray(4) { c -> bytes[i * 4 + c].toInt() and 0xFF } }

    private fun median(pixels: List<IntArray>): Int {
        fun channel(index: Int): Int {
            val values = pixels.map { it[index] }.sorted()
            return values[values.size / 2]
        }
        return (0xFF shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
    }

    companion object {
        private const val BORDER_SAMPLE_SIDE = 64
        private const val BORDER_FRACTION = 0.08

        private val DOWNSCALE_VERTEX = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            out vec2 vUV;
            void main() {
                vUV = aUV;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()

        private val DOWNSCALE_FRAGMENT = """
            #version 300 es
            precision mediump float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            out vec4 fragColor;
            void main() {
                fragColor = texture(uTexture, vUV);
            }
        """.trimIndent()
    }
}
