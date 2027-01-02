package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure helpers for the image decode path — EXIF orientation → rotation degrees and the
 * sample-size rule. Extracted so the decision table is unit-testable without Android bitmaps.
 */
class ImageDecodeTest {

    // EXIF orientation table (constants from androidx.exifinterface)

    @Test
    fun normalOrientation_needsNoRotation() {
        assertNull(ImageDecode.exifRotationDegrees(1))    // ORIENTATION_NORMAL
        assertNull(ImageDecode.exifRotationDegrees(0))    // undefined/absent
        assertNull(ImageDecode.exifRotationDegrees(2))    // FLIP_HORIZONTAL
        assertNull(ImageDecode.exifRotationDegrees(4))    // FLIP_VERTICAL
    }

    @Test
    fun rotate90Orientations_rotate90() {
        assertEquals(90, ImageDecode.exifRotationDegrees(90))   // ROTATE_90 (legacy int)
        assertEquals(90, ImageDecode.exifRotationDegrees(6))    // TRANSPOSE
    }

    @Test
    fun rotate180Orientation_rotates180() {
        assertEquals(180, ImageDecode.exifRotationDegrees(180)) // ROTATE_180
        assertEquals(180, ImageDecode.exifRotationDegrees(3))   // ROTATE_180 (spec int)
    }

    @Test
    fun rotate270Orientations_rotate270() {
        assertEquals(270, ImageDecode.exifRotationDegrees(270)) // ROTATE_270 (legacy int)
        assertEquals(270, ImageDecode.exifRotationDegrees(8))   // TRANSVERSE
    }

    @Test
    fun rotatedBitmap_matchesTheImportPathsSwappedDimensions() {
        // The import path swaps w/h for these four orientations; the decode path must rotate the
        // pixels by the same rule, so a 4000x3000 photo with ROTATE_90 renders as 3000x4000 — model
        // and texture finally agree.
        listOf(90, 6, 270, 8).forEach { orientation ->
            val degrees = ImageDecode.exifRotationDegrees(orientation)!!
            val w = 4000; val h = 3000
            val (rw, rh) = if (degrees == 90 || degrees == 270) h to w else w to h
            assertEquals(3000, rw)
            assertEquals(4000, rh)
        }
    }

    // Sample-size rule (memory safety of the decode)

    @Test
    fun hugePhoto_samplesDownForA1080pCanvas() {
        // 4000x3000 photo, 1920x1080 canvas: sample 2 → 2000x1500 ≥ canvas.
        assertEquals(2, ImageDecode.sampleSize(4000, 3000, 1920))
    }

    @Test
    fun smallImage_isNotSampled() {
        assertEquals(1, ImageDecode.sampleSize(640, 480, 1920))
        assertEquals(1, ImageDecode.sampleSize(1920, 1080, 1920))
    }

    @Test
    fun degenerateInputs_fallBackToOne() {
        assertEquals(1, ImageDecode.sampleSize(0, 100, 1920))
        assertEquals(1, ImageDecode.sampleSize(100, 0, 1920))
        assertEquals(1, ImageDecode.sampleSize(100, 100, 0))
    }

    @Test
    fun twelveMpPhoto_neverFullyDecodesForPreview() {
        // 4000x3000 = 12MP → for a 1280x720 preview canvas it samples to
        // 1000x750 — a 48 MB RGBA upload becomes 3 MB.
        assertEquals(4, ImageDecode.sampleSize(4000, 3000, 1280))
    }

    // ImageDecoder migration (single-pass decode): setTargetSampleSize feeds on the size the
    // decoder reports, which for rotated EXIF images may be the PRE-rotation pair. The rule
    // must pick the SAME sample either way — it is symmetric in its axes.

    @Test
    fun `sampleSize is invariant under axis swap (rotated EXIF headers)`() {
        listOf(
            4000 to 3000, 4032 to 3024, 8000 to 6000, 1920 to 1080, 640 to 480,
        ).forEach { (w, h) ->
            assertEquals(
                "sample(w,h) must equal sample(h,w) for $w×$h",
                ImageDecode.sampleSize(w, h, 1920),
                ImageDecode.sampleSize(h, w, 1920),
            )
        }
        // And the concrete case the old decode-then-rotate path produced: a 4000×3000 photo
        // with ROTATE_90 decodes to 3000×4000 pixels; sample 2 in BOTH orders.
        assertEquals(2, ImageDecode.sampleSize(4000, 3000, 1920))
        assertEquals(2, ImageDecode.sampleSize(3000, 4000, 1920))
    }
}
