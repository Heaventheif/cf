package app.clipforge.media.rendering.gl.multipass

import android.opengl.GLES30
import app.clipforge.media.rendering.gl.ChromaKeyPass
import app.clipforge.media.rendering.gl.FboPool
import app.clipforge.media.rendering.gl.GlProgram
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A separable Gaussian blur as full-screen passes between pooled framebuffers: every iteration runs
 * one horizontal and one vertical pass, large radii blur a downsampled copy, and the composition
 * upsamples the result when it draws the layer. This is the quality a bounded single-pass kernel
 * cannot reach (the composition shader samples once per tap), for any effect that can afford an
 * intermediate texture.
 *
 * All calls run on the render thread that owns [pool]; [releaseGl] frees the programs.
 */
internal class SeparableGaussian(private val pool: FboPool) {
    private val blurProgram =
        GlProgram(ChromaKeyPass.QUAD_VERTEX, BLUR_FRAGMENT, "separable-gaussian")
    private val copyProgram =
        GlProgram(ChromaKeyPass.QUAD_VERTEX, COPY_FRAGMENT, "separable-gaussian-copy")
    private val unpremultiplyProgram =
        GlProgram(ChromaKeyPass.QUAD_VERTEX, UNPREMULTIPLY_FRAGMENT, "separable-gaussian-unpremultiply")
    private var compiled = false

    /**
     * Blurs the premultiplied [source] by [radiusTexels]. Returns the pooled target that holds the
     * result — possibly smaller than the source — which the caller hands back with
     * [FboPool.release] once it has drawn the layer.
     */
    fun blur(source: Int, width: Int, height: Int, radiusTexels: Float): FboPool.Fbo {
        ensureCompiled()
        val shrink = shrinkFactorFor(radiusTexels)
        val workWidth = max(1, width / shrink)
        val workHeight = max(1, height / shrink)
        val first = pool.acquire(workWidth, workHeight)
        val second = pool.acquire(workWidth, workHeight)
        try {
            copy(source, first, first.width, first.height)
            var input = first
            var output = second
            val iterations = iterationsFor(radiusTexels / shrink)
            val perIteration = radiusTexels / shrink / sqrt(iterations.toFloat())
            repeat(iterations) {
                // Horizontal: input → output; vertical: output → input. The result ends in `input`.
                blurPass(input.texture, output, perIteration / input.width, 0f)
                blurPass(output.texture, input, 0f, perIteration / input.height)
            }
            // The layer textures are straight alpha (the composition premultiplies when it
            // draws), so the blurred premultiplied result goes back to straight alpha.
            unpremultiply(input.texture, output)
            pool.release(input)
            return output
        } catch (e: Exception) {
            pool.release(first)
            pool.release(second)
            throw e
        }
    }

    fun releaseGl() {
        blurProgram.release()
        copyProgram.release()
        unpremultiplyProgram.release()
        pool.evictAll()
        compiled = false
    }

    private fun ensureCompiled() {
        if (compiled) return
        blurProgram.compile()
        copyProgram.compile()
        unpremultiplyProgram.compile()
        compiled = true
    }

    private fun copy(source: Int, target: FboPool.Fbo, width: Int, height: Int) {
        draw(copyProgram, source, target, width, height, 0f, 0f)
    }

    private fun blurPass(source: Int, target: FboPool.Fbo, stepX: Float, stepY: Float) {
        draw(blurProgram, source, target, target.width, target.height, stepX, stepY)
    }

    private fun unpremultiply(source: Int, target: FboPool.Fbo) {
        draw(unpremultiplyProgram, source, target, target.width, target.height, 0f, 0f)
    }

    private fun draw(
        program: GlProgram,
        source: Int,
        target: FboPool.Fbo,
        width: Int,
        height: Int,
        stepX: Float,
        stepY: Float,
    ) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.id)
        GLES30.glViewport(0, 0, width, height)
        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source)
        program.setInt("uSource", 0)
        program.setVec2("uStep", stepX, stepY)
        program.drawQuad()
    }

    companion object {
        /** Blur radius, in texels of the working copy, that one iteration spreads well. */
        const val RADIUS_PER_ITERATION = 4f
        const val MAX_ITERATIONS = 3

        /** Downsample by 2 (then 4) once the radius in working texels would need sparse taps. */
        fun shrinkFactorFor(radiusTexels: Float): Int =
            when {
                radiusTexels > 2 * RADIUS_PER_ITERATION * MAX_ITERATIONS -> 4
                radiusTexels > RADIUS_PER_ITERATION * MAX_ITERATIONS -> 2
                else -> 1
            }

        /**
         * Iterations whose squared radii add up to [radiusTexels] (variances of chained Gaussians
         * add).
         */
        internal fun iterationsFor(radiusTexels: Float): Int =
            ceil(radiusTexels / RADIUS_PER_ITERATION).toInt().coerceIn(1, MAX_ITERATIONS)

        /** Five texture reads with linear sampling: the classic nine-tap Gaussian weights. */
        val BLUR_FRAGMENT =
            """
            #version 300 es
            precision highp float;
            uniform sampler2D uSource;
            uniform vec2 uStep;
            in vec2 vUV;
            out vec4 outColor;
            void main() {
                vec4 c = texture(uSource, vUV) * 0.2270270270;
                vec2 o1 = uStep * 1.3846153846;
                vec2 o2 = uStep * 3.2307692308;
                c += texture(uSource, vUV + o1) * 0.3162162162;
                c += texture(uSource, vUV - o1) * 0.3162162162;
                c += texture(uSource, vUV + o2) * 0.0702702703;
                c += texture(uSource, vUV - o2) * 0.0702702703;
                outColor = c;
            }
            """
                .trimIndent()

        /** The working copy is premultiplied: a blur on straight alpha bleeds the colour of transparent texels into the edges. */
        val COPY_FRAGMENT =
            """
            #version 300 es
            precision highp float;
            uniform sampler2D uSource;
            uniform vec2 uStep;
            in vec2 vUV;
            out vec4 outColor;
            void main() {
                vec4 c = texture(uSource, vUV);
                outColor = vec4(c.rgb * c.a, c.a);
            }
            """
                .trimIndent()

        /** Back to straight alpha for a consumer that multiplies by alpha itself. */
        val UNPREMULTIPLY_FRAGMENT =
            """
            #version 300 es
            precision highp float;
            uniform sampler2D uSource;
            uniform vec2 uStep;
            in vec2 vUV;
            out vec4 outColor;
            void main() {
                vec4 c = texture(uSource, vUV);
                outColor = c.a > 0.0 ? vec4(c.rgb / c.a, c.a) : vec4(0.0);
            }
            """
                .trimIndent()
    }
}
