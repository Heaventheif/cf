package app.clipforge.media.effects

import androidx.media3.effect.Brightness
import androidx.media3.effect.GlEffect
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.clipforge.core.model.effects.EffectMath

/**
 * Brightness parity between the two export backends (Transformer vs GL) and the preview, on
 * 8-bit pixels. The GL/preview reference is EffectMath (the CPU twin of the EffectShaders GLSL
 * `color.rgb + uEff`, clamped); the Transformer value is computed from the matrix of the REAL
 * Media3 [Brightness] effect that `EffectTranslation.toMedia3Effects` emits — the same matrix
 * DefaultShaderProgram multiplies every pixel by. No GPU here: the GLSL itself is not executed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportBrightnessParityTest {

    private fun brightness(intensity: Double) =
        EffectInstance(id = "b", typeId = "effect.brightness", parameters = mapOf("intensity" to intensity))

    /** What the Transformer does to one channel: the 4x4 RGB matrix times (r, g, b, 1), clamped. */
    private fun transformerChannel(matrix: FloatArray, r: Float, g: Float, b: Float, col: Int): Float =
        (matrix[0 + col] * r + matrix[4 + col] * g + matrix[8 + col] * b + matrix[12 + col]).coerceIn(0f, 1f)

    private fun assertParity(intensity: Double, v8: Int) {
        val v = v8 / 255f
        val effects = EffectTranslation.toMedia3Effects(listOf(brightness(intensity)))
        assertEquals(1, effects.size)
        val media3 = effects.single() as Brightness
        val matrix = media3.getMatrix(0L, false)

        val (gr, gg, gb) = EffectMath.applyChain(v, v, v, listOf(brightness(intensity)))
        for (col in 0 until 3) {
            val transformer = transformerChannel(matrix, v, v, v, col)
            val gl = listOf(gr, gg, gb)[col]
            assertEquals("channel $col, input $v8/255, intensity $intensity", gl, transformer, 1e-4f)
        }

        // Black must move: with a gain it stayed at 0 (the bug); with an offset it lands on
        // clamp(intensity) * 255 in 8-bit (negative offsets clamp to black).
        if (v8 == 0) {
            val black = transformerChannel(matrix, 0f, 0f, 0f, 0)
            assertEquals(Math.round(intensity.toFloat().coerceIn(0f, 1f) * 255f), Math.round(black * 255f))
        }
    }

    @Test
    fun `plus 0_2 on black - both backends lift black to 51`() {
        assertParity(0.2, 0)
    }

    @Test
    fun `plus 0_2 on mid-gray - both backends give 179`() {
        assertParity(0.2, 128)
        // Gain would give round(128 × 1.2) = 154; the offset gives round((128/255 + 0.2) × 255) = 179.
        assertEquals(154, Math.round(128f * 1.2f))
        assertEquals(179, Math.round((128f / 255f + 0.2f) * 255f))
    }

    @Test
    fun `minus 0_3 on mid-gray darkens by the same offset on both backends`() {
        assertParity(-0.3, 128)
        assertParity(-0.3, 0)
    }

    @Test
    fun `clamping saturates identically above white`() {
        assertParity(0.9, 200)
        assertParity(1.0, 128)
    }

    @Test
    fun `translation emits one additive Brightness effect with the chain intensity`() {
        val effects: List<GlEffect> = EffectTranslation.toMedia3Effects(listOf(brightness(0.35)))
        val b = effects.single() as Brightness
        // A pure translation of the given size on every channel: the input passes through
        // untouched (unit step in → unit step out) and black moves by exactly the offset.
        val m = b.getMatrix(1_000_000L, false)
        for (col in 0 until 3) {
            val unit = FloatArray(3).also { it[col] = 1f }
            // (1 + 0.35) clamps to white, so the step measures out at 1 − 0.35.
            assertEquals(
                0.65f,
                transformerChannel(m, unit[0], unit[1], unit[2], col) - transformerChannel(m, 0f, 0f, 0f, col),
                1e-5f,
            )
            assertEquals(0.35f, transformerChannel(m, 0f, 0f, 0f, col), 1e-6f)
        }
    }
}
