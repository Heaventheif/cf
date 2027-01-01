@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.clipforge.media.effects


import android.graphics.Matrix
import androidx.media3.effect.MatrixTransformation
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * KeyframedTransformEffect: renders the project's keyframed position/ scale/rotation into the
 * Media3 TRANSFORMER export path through a [MatrixTransformation] — Media3 asks for the matrix
 * at each frame's presentation time, we sample the SAME [KeyframeEvaluator] the GL composition
 * path samples (one evaluator, one behaviour, no divergence).
 *
 * ROTATION runs in PIXEL-PROPORTIONAL space exactly like the GL path (QuadMath.transform /
 * VERTEX_SHADER): scale(1, 1/aspect) → rotate → scale(1, aspect). Rotating raw NDC units —
 * where x and y are equal — on a non-square canvas shears the layer (one x-unit of a 16:9
 * canvas is ~1.78 y-units in pixels); the aspect compensation keeps the rotation rigid and
 * the two backends in pixel parity.
 *
 * @param canvasAspect canvas width / height (1920/1080 for 16:9). 1f (square) makes the
 *   compensation a no-op.
 */
class KeyframedTransformEffect(
    private val base: Transform,
    private val keyframes: List<Keyframe>,
    private val clipTimelineStartUs: Long,
    private val canvasAspect: Float = 1f,
) : MatrixTransformation {

    /**
     * Pure sampling (unit-testable): the matrix for presentation time. [presentationTimeUs] is
     * the composition timeline time Media3 hands per-item effects (gaps included — see
     * `TransformerExportService.itemEffectPresentationTimeUs`), so the keyframe clock is
     * clip-local: presentation time minus the clip's timeline start.
     */
    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val p = matrixParamsAt(presentationTimeUs)
        val m = Matrix()
        m.setTranslate(p.dx, p.dy)
        if (p.rotation != 0f) {
            val r = Matrix()
            // scale(1, 1/aspect) → rotate → scale(1, aspect), the VERTEX_SHADER/QuadMath
            // sequence — PRE-concatenated onto the translate like the old r.setRotate.
            // SIGN: android.graphics.Matrix.setRotate is [cos −sin; sin cos] while the GL
            // shader's mat2(cos, −sin, sin, cos) — as a column-major mat2 — is its TRANSPOSE:
            // x' = cos·x + sin·y, y' = −sin·x + cos·y. The two rotate in OPPOSITE
            // directions; the GL path is the reference (it is what the preview shows), so
            // the matrix rotation is NEGATED to match (WP3).
            r.setScale(1f, 1f / canvasAspect)
            val rot = Matrix()
            rot.setRotate(-p.rotation)
            r.postConcat(rot)
            r.postScale(1f, canvasAspect)
            m.preConcat(r)
        }
        if (p.scale != 1f) {
            val s = Matrix()
            s.setScale(p.scale, p.scale)
            m.preConcat(s)
        }
        // Opacity is NOT expressible as a matrix — applied by the caller
        // through AlphaScale (sampled the same way; see buildAlphaFor).
        return m
    }

    /** JVM-testable decomposition of the matrix at [presentationTimeUs]. */
    fun matrixParamsAt(presentationTimeUs: Long): MatrixParams {
        val sampled = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
            keyframes = keyframes,
            base = base,
            timeUs = presentationTimeUs - clipTimelineStartUs,
        )
        return MatrixParams(
            dx = ((sampled.positionX - 0.5) * 2).toFloat(),
            dy = ((0.5 - sampled.positionY) * 2).toFloat(),   // GL texture Y is down; flip.
            rotation = sampled.rotationDegrees.toFloat(),
            scale = sampled.scale.toFloat(),
        )
    }

    /** Pure decomposition (unit-testable without android.graphics.Matrix). */
    data class MatrixParams(val dx: Float, val dy: Float, val rotation: Float, val scale: Float)

    companion object {
        /** Pure: alpha (0..1) at presentation time for AlphaScale wiring. */
        fun alphaFor(
            base: Transform,
            keyframes: List<Keyframe>,
            clipTimelineStartUs: Long,
            presentationTimeUs: Long,
        ): Float {
            val sampled = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
                keyframes = keyframes,
                base = base,
                timeUs = presentationTimeUs - clipTimelineStartUs,
            )
            return sampled.opacity.coerceIn(0.0, 1.0).toFloat()
        }
    }
}
