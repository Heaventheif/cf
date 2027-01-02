package app.clipforge.feature.editor

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The exact JSON the editing tools write into `clip.extras` — the keys the renderer's
 * maskFor/chromaKeyFor/blendModeFor read back (RenderScene), so a rename here without the
 * decoder breaks effects silently.
 */
class ClipExtrasEncoderTest {

    private fun JsonObject.num(key: String): Double = (this[key] as JsonPrimitive).doubleOrNull!!
    private fun JsonObject.str(key: String): String = (this[key] as JsonPrimitive).content

    @Test
    fun nullInMeansNullOut_removeTheExtra() {
        assertNull(ClipExtrasEncoder.blendMode(null))
        assertNull(ClipExtrasEncoder.mask(null))
        assertNull(ClipExtrasEncoder.chromaKey(null))
    }

    @Test
    fun blendModeIsAPlainJsonString() {
        val e = ClipExtrasEncoder.blendMode(BlendModes.BlendMode.MULTIPLY) as JsonPrimitive
        assertEquals("MULTIPLY", e.content)
    }

    @Test
    fun maskEncodesEveryFieldTheRendererReads() {
        val obj = ClipExtrasEncoder.mask(
            Masks.Mask(Masks.Mask.Shape.RECTANGLE, 0.4f, 0.6f, 0.25f, 0.125f, 0.5, invert = true),
        ) as JsonObject
        assertEquals("RECTANGLE", obj.str("shape"))
        assertEquals(0.4, obj.num("centerX"), 1e-6)
        assertEquals(0.6, obj.num("centerY"), 1e-6)
        assertEquals(0.25, obj.num("halfWidth"), 1e-6)
        assertEquals(0.125, obj.num("halfHeight"), 1e-6)
        assertEquals(0.5, obj.num("feather"), 1e-9)
        assertEquals(1.0, obj.num("invert"), 0.0)
    }

    @Test
    fun ellipseMaskAndNonInvertedFlag() {
        val obj = ClipExtrasEncoder.mask(Masks.Mask(Masks.Mask.Shape.ELLIPSE)) as JsonObject
        assertEquals("ELLIPSE", obj.str("shape"))
        assertEquals(0.0, obj.num("invert"), 0.0)
    }

    @Test
    fun chromaKeyEncodesAllSixSettings() {
        val obj = ClipExtrasEncoder.chromaKey(
            ChromaKey.Settings(0.1f, 0.9f, 0.2f, tolerance = 0.4, softness = 0.2, spillSuppression = 0.7),
        ) as JsonObject
        assertEquals(
            setOf("keyR", "keyG", "keyB", "tolerance", "softness", "spillSuppression", "keyerVersion"),
            obj.keys,
        )
        assertEquals(0.9, obj.num("keyG"), 1e-6)
        assertEquals(0.4, obj.num("tolerance"), 1e-9)
        assertEquals(0.7, obj.num("spillSuppression"), 1e-9)
        assertEquals(2.0, obj.num("keyerVersion"), 1e-9)
    }

    @Test
    fun chromaKeyV1KeepsItsOldJsonAndV2WritesOnlyUsedControls() {
        val v1 = ClipExtrasEncoder.chromaKey(ChromaKey.Settings(keyerVersion = ChromaKey.KEYER_V1)) as JsonObject
        assertEquals(setOf("keyR", "keyG", "keyB", "tolerance", "softness", "spillSuppression"), v1.keys)
        assertEquals(ChromaKey.KEYER_V1, ChromaKey.decode(v1)!!.keyerVersion)
        val v2 = ClipExtrasEncoder.chromaKey(ChromaKey.Settings()) as JsonObject
        assertEquals(setOf("keyR", "keyG", "keyB", "tolerance", "softness", "spillSuppression", "keyerVersion"), v2.keys)
        val tuned = ClipExtrasEncoder.chromaKey(
            ChromaKey.Settings(strength = 2.5, shadow = 1.0, clipBlack = 0.1, clipWhite = 0.5, choke = -0.3, despill = 0.0),
        ) as JsonObject
        assertEquals(
            v2.keys + setOf("strength", "shadow", "clipBlack", "clipWhite", "choke", "despill"),
            tuned.keys,
        )
        val back = ChromaKey.decode(tuned)!!
        assertEquals(2.5, back.strength, 1e-9)
        assertEquals(1.0, back.shadow, 1e-9)
        assertEquals(-0.3, back.choke, 1e-9)
        assertEquals(0.0, back.despill, 1e-9)
    }

    @Test
    fun keyframeBakeValue_picksTheSampledPropertyAndSkipsUnauthorableOnes() {
        val s = KeyframeEvaluator.TransformSample(
            positionX = 0.1, positionY = 0.2, scale = 1.5, rotationDegrees = 30.0, opacity = 0.8,
        )
        assertEquals(0.1, keyframeBakeValue(Keyframe.KeyframeProperty.POSITION_X, s)!!, 0.0)
        assertEquals(0.2, keyframeBakeValue(Keyframe.KeyframeProperty.POSITION_Y, s)!!, 0.0)
        assertEquals(1.5, keyframeBakeValue(Keyframe.KeyframeProperty.SCALE, s)!!, 0.0)
        assertEquals(30.0, keyframeBakeValue(Keyframe.KeyframeProperty.ROTATION, s)!!, 0.0)
        assertEquals(0.8, keyframeBakeValue(Keyframe.KeyframeProperty.OPACITY, s)!!, 0.0)
        assertNull(keyframeBakeValue(Keyframe.KeyframeProperty.EFFECT_INTENSITY, s))
        assertNull(keyframeBakeValue(Keyframe.KeyframeProperty.VOLUME, s))
        // every enum entry is handled (a new property must make a decision here)
        assertTrue(Keyframe.KeyframeProperty.entries.all { runCatching { keyframeBakeValue(it, s) }.isSuccess })
    }


    @Test
    fun chromaKeyEdgeControlsAreWrittenOnlyWhenUsed() {
        val defaults = ClipExtrasEncoder.chromaKey(ChromaKey.Settings(keyerVersion = ChromaKey.KEYER_V1)) as JsonObject
        assertEquals(setOf("keyR", "keyG", "keyB", "tolerance", "softness", "spillSuppression"), defaults.keys)
        val edged = ClipExtrasEncoder.chromaKey(
            ChromaKey.Settings(keyerVersion = ChromaKey.KEYER_V1, edgeShift = -0.2, edgeFeather = 0.4),
        ) as JsonObject
        assertEquals(defaults.keys + setOf("edgeShift", "edgeFeather"), edged.keys)
        assertEquals(-0.2, edged.num("edgeShift"), 1e-9)
        assertEquals(0.4, edged.num("edgeFeather"), 1e-9)
        // Round trip through the renderer's decoder.
        val back = ChromaKey.decode(edged)!!
        assertEquals(-0.2, back.edgeShift, 1e-9)
        assertEquals(0.4, back.edgeFeather, 1e-9)
        assertEquals(0.35, back.tolerance, 1e-9)
    }

    @Test
    fun backgroundRemovalEncodesEverySettingAndRoundTrips() {
        val settings = app.clipforge.core.model.rendering.BackgroundRemoval.Settings(
            threshold = 0.6, edgeFeather = 0.1, edgeShift = 0.2, smoothing = 0.25, invert = true,
            replacement = app.clipforge.core.model.rendering.BackgroundRemoval.REPLACE_BLUR,
            replacementColor = 0xFF123456, backgroundBlur = 0.8,
            matteResolution = app.clipforge.core.model.rendering.BackgroundRemoval.MATTE_HIGH,
        )
        val obj = ClipExtrasEncoder.backgroundRemoval(settings) as JsonObject
        assertEquals(
            setOf("threshold", "edgeFeather", "edgeShift", "smoothing", "invert", "replacement",
                "replacementColor", "backgroundBlur", "matteResolution"),
            obj.keys,
        )
        assertEquals("blur", (obj["replacement"] as JsonPrimitive).content)
        assertEquals(settings, app.clipforge.core.model.rendering.BackgroundRemoval.decode(obj))
        assertNull(ClipExtrasEncoder.backgroundRemoval(null))
    }
}
