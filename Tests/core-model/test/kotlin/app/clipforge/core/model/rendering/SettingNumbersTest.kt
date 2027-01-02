package app.clipforge.core.model.rendering

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Every number that leaves a persisted project is validated by ONE rule: NaN / Infinity /
 * unparseable values become the default, finite values outside the range are clamped. The
 * decoders of chroma key, background removal and masks all route through it, so a hand-edited
 * or imported project can never push a NaN into a GLSL uniform.
 */
class SettingNumbersTest {

    @Test
    fun `non-finite and null values fall back to the default`() {
        assertEquals(0.35, SettingNumbers.finite(Double.NaN, 0.35, 0.0..1.0), 0.0)
        assertEquals(0.35, SettingNumbers.finite(Double.POSITIVE_INFINITY, 0.35, 0.0..1.0), 0.0)
        assertEquals(0.35, SettingNumbers.finite(Double.NEGATIVE_INFINITY, 0.35, 0.0..1.0), 0.0)
        assertEquals(0.35, SettingNumbers.finite(null, 0.35, 0.0..1.0), 0.0)
    }

    @Test
    fun `finite values are clamped into the range`() {
        assertEquals(1.0, SettingNumbers.finite(1.5, 0.5, 0.0..1.0), 0.0)
        assertEquals(0.0, SettingNumbers.finite(-3.0, 0.5, 0.0..1.0), 0.0)
        assertEquals(1e308, SettingNumbers.finite(1e308, 0.5, -1e308..1e308), 0.0)
        assertEquals(0.25, SettingNumbers.finite(0.25, 0.5, 0.0..1.0), 0.0)
        assertEquals(-1.0, SettingNumbers.finite(-7.0, 0.0, -1.0..1.0), 0.0)
    }

    @Test
    fun `json fields read numbers and numeric strings and reject everything else`() {
        val obj = buildJsonObject {
            put("a", 0.4)
            put("nan", Double.NaN)
            put("inf", "Infinity")
            put("text", "not a number")
            put("neg", -0.5)
            put("big", 1e300)
            put("flag", true)
            put("arr", Json.parseToJsonElement("[0.5]"))
            put("obj", buildJsonObject { put("x", 0.5) })
        }
        assertEquals(0.4, SettingNumbers.field(obj, "a", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "nan", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "inf", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "text", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.0, SettingNumbers.field(obj, "neg", 0.9, 0.0..1.0), 0.0)
        assertEquals(1.0, SettingNumbers.field(obj, "big", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "flag", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "arr", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "obj", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(obj, "missing", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(JsonPrimitive("x"), "a", 0.9, 0.0..1.0), 0.0)
        assertEquals(0.9, SettingNumbers.field(null, "a", 0.9, 0.0..1.0), 0.0)
    }

    @Test
    fun `colors are masked to 32 bits and null keeps the default`() {
        assertEquals(0xFF123456L, SettingNumbers.colorArgb(0xFF123456L, 0L))
        assertEquals(0x12345678L, SettingNumbers.colorArgb(0x1_0000_1234_5678L, 0L))
        assertEquals(0xFFFFFFFFL, SettingNumbers.colorArgb(-1L + (1L shl 32), 0L))
        assertEquals(0x5678L, SettingNumbers.colorArgb(0x1_0000_5678L, 0L))
        assertEquals(0xFF000000L, SettingNumbers.colorArgb(null, 0xFF000000L))
    }

    @Test
    fun `chroma key decode rejects non-finite values and clamps the rest`() {
        // Built as a tree (a hand-edited lenient file with NaN literals reads the same way).
        val s = ChromaKey.decode(
            buildJsonObject {
                put("keyR", Double.NaN)
                put("keyG", 2.0)
                put("keyB", -1)
                put("tolerance", "Infinity")
                put("softness", 0.5)
                put("spillSuppression", 7)
                put("edgeShift", -9)
                put("edgeFeather", 0.25)
            },
        )!!
        assertEquals(0f, s.keyR, 1e-6f)        // NaN -> default
        assertEquals(1f, s.keyG, 1e-6f)        // 2.0 -> clamped to 1
        assertEquals(0f, s.keyB, 1e-6f)        // -1 -> clamped to 0
        assertEquals(0.35, s.tolerance, 1e-9)  // "Infinity" -> default
        assertEquals(0.5, s.softness, 1e-9)
        assertEquals(1.0, s.spillSuppression, 1e-9)
        assertEquals(-1.0, s.edgeShift, 1e-9)
        assertEquals(0.25, s.edgeFeather, 1e-9)
        // A non-numeric field keeps its default; a non-object is rejected as before.
        assertEquals(0.15, ChromaKey.decode(Json.parseToJsonElement("""{"keyR":[0,1],"softness":"x"}"""))!!.softness, 1e-9)
    }

    @Test
    fun `background removal decode rejects non-finite values clamps and masks the color`() {
        val s = BackgroundRemoval.decode(
            buildJsonObject {
                put("threshold", Double.NaN)
                put("edgeFeather", 3)
                put("edgeShift", 42)
                put("smoothing", "-Infinity")
                put("replacementColor", 1e30)
                put("backgroundBlur", -4)
                put("matteResolution", "ultra")
            },
        )!!
        assertEquals(0.5, s.threshold, 1e-9)
        assertEquals(1.0, s.edgeFeather, 1e-9)
        assertEquals(1.0, s.edgeShift, 1e-9)
        assertEquals(0.5, s.smoothing, 1e-9)
        assertEquals(0.0, s.backgroundBlur, 1e-9)
        assertEquals(BackgroundRemoval.MATTE_BALANCED, s.matteResolution)
        // 1e30 as a long is Long.MAX_VALUE -> masked to the low 32 bits, never a negative uniform.
        assertEquals(Long.MAX_VALUE and 0xFFFFFFFFL, s.replacementColor)
    }

    @Test
    fun `matte resolution presets map to longest sides and default when unknown`() {
        assertEquals(512, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_LOW))
        assertEquals(768, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_BALANCED))
        assertEquals(1024, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_HIGH))
        assertEquals(768, BackgroundRemoval.matteMaxSide("4k"))
        assertEquals(BackgroundRemoval.MATTE_HIGH, BackgroundRemoval.matteResolutionOf("high"))
        assertEquals(BackgroundRemoval.MATTE_BALANCED, BackgroundRemoval.matteResolutionOf(null))
        assertEquals(1024 to 576, BackgroundRemoval.Matte.sizeFor(3840, 2160, 1024))
        assertEquals(1024 to 512, BackgroundRemoval.Matte.sizeFor(100, 50, 1024))
        val s = BackgroundRemoval.decode(Json.parseToJsonElement("""{"matteResolution":"high"}"""))!!
        assertEquals(BackgroundRemoval.MATTE_HIGH, s.matteResolution)
        assertEquals(BackgroundRemoval.Settings(), BackgroundRemoval.decode(Json.parseToJsonElement("{}")))
    }

    @Test
    fun `mask decode rejects non-finite values and clamps the rest`() {
        val m = Masks.decode(
            buildJsonObject {
                put("shape", "rectangle")
                put("centerX", Double.NaN)
                put("centerY", 5)
                put("halfWidth", -2)
                put("halfHeight", 0.3)
                put("feather", 1e300)
                put("invert", 0)
            },
        )!!
        assertEquals(Masks.Mask.Shape.RECTANGLE, m.shape)
        assertEquals(0.5f, m.centerX, 1e-6f)
        assertEquals(1f, m.centerY, 1e-6f)
        assertEquals(0f, m.halfWidth, 1e-6f)
        assertEquals(0.3f, m.halfHeight, 1e-6f)
        assertEquals(1.0, m.feather, 1e-9)
        assertEquals(false, m.invert)
        assertNull(Masks.decode(Json.parseToJsonElement("""{"shape":"circle"}""")))
    }
}
