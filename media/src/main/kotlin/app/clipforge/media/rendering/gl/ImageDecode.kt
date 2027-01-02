package app.clipforge.media.rendering.gl

/**
 * Pure helpers for the image decode path — EXIF orientation → rotation degrees and the
 * sample-size rule.
 */
object ImageDecode {

    fun exifRotationDegrees(orientation: Int): Int? = when (orientation) {
        90, 6 -> 90      // ORIENTATION_ROTATE_90 / ORIENTATION_TRANSPOSE
        180, 3 -> 180    // ORIENTATION_ROTATE_180
        270, 8 -> 270    // ORIENTATION_ROTATE_270 / ORIENTATION_TRANSVERSE
        else -> null
    }

    /**
     * Largest power-of-two sample size that still covers [maxSide] on both axes
     * (BitmapFactory.inSampleSize semantics) — the decode never up-samples and never loads a full
     * 12 MP photo for a 1080p canvas.
     */
    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= maxSide / 2 && height / (sample * 2) >= maxSide / 2) {
            sample *= 2
        }
        return sample
    }
}
