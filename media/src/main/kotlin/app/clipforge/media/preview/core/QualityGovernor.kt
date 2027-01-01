package app.clipforge.media.preview.core

/**
 * QualityGovernor — adaptive preview quality with hysteresis. Downgrades react fast (2 bad
 * windows), upgrades are slow (6 good windows) and only while idle/stable, so quality never
 * oscillates visibly.
 */
class QualityGovernor(
    private val badWindowsToDowngrade: Int = 2,
    private val goodWindowsToUpgrade: Int = 6,
    private val dropRatioBad: Double = 0.08,
    private val dropRatioGood: Double = 0.01,
) {
    enum class Quality(val scale: Float, val decoderCap: Int) {
        FULL(1.0f, 6), HIGH(0.75f, 5), MEDIUM(0.5f, 4), LOW(0.35f, 3)
    }

    var quality: Quality = Quality.FULL
        private set

    /** The user-selected ceiling ([PreviewTuning.baseQuality]); adaptive steps never rise above it. */
    private var baseQuality: Quality = Quality.FULL

    private var thermalStatus = 0
    private var memoryPressure = false
    private var scrubbing = false
    private var bad = 0
    private var good = 0

    /** Best quality allowed by the environment (thermal / memory) and the user's previewQuality ceiling. */
    val ceiling: Quality
        get() {
            var c = when {
                thermalStatus >= 3 -> Quality.LOW
                thermalStatus == 2 -> Quality.MEDIUM
                thermalStatus == 1 -> Quality.HIGH
                else -> Quality.FULL
            }
            if (memoryPressure && c.ordinal < Quality.MEDIUM.ordinal) c = Quality.MEDIUM
            if (c.ordinal < baseQuality.ordinal) c = baseQuality    // the setting caps it
            return c
        }

    fun onThermalStatus(status: Int): Quality { thermalStatus = status; return clampToCeiling() }
    fun onMemoryPressure(pressed: Boolean): Quality { memoryPressure = pressed; return clampToCeiling() }
    fun setScrubbing(active: Boolean) { scrubbing = active }

    /**
     * Set the user's previewQuality as the governor base — the start step AND the ceiling adaptive
     * steps may never exceed.
     */
    fun setBaseQuality(base: Quality): Quality {
        baseQuality = base
        if (quality.ordinal < base.ordinal) quality = base
        return quality
    }

    fun onWindow(frames: Int, dropped: Int, avgRenderMs: Double, frameBudgetMs: Double): Quality {
        if (frames <= 0) return quality
        val ratio = dropped.toDouble() / (frames + dropped)
        val overloaded = ratio > dropRatioBad || avgRenderMs > 0.85 * frameBudgetMs
        val comfortable = ratio < dropRatioGood && avgRenderMs < 0.5 * frameBudgetMs
        when {
            overloaded -> { bad++; good = 0 }
            comfortable && !scrubbing -> { good++; bad = 0 }
            else -> { bad = 0; good = 0 }
        }
        if (bad >= badWindowsToDowngrade && quality != Quality.LOW) {
            quality = Quality.values()[quality.ordinal + 1]; bad = 0
        } else if (good >= goodWindowsToUpgrade && quality.ordinal > ceiling.ordinal) {
            quality = Quality.values()[quality.ordinal - 1]; good = 0
        }
        return clampToCeiling()
    }

    private fun clampToCeiling(): Quality {
        if (quality.ordinal < ceiling.ordinal) quality = ceiling
        return quality
    }

    companion object {
        /** Preview render size: canvas aspect kept, long side bounded, even dimensions. */
        fun previewSize(canvasW: Int, canvasH: Int, quality: Quality, longSideMax: Int = 1280): Pair<Int, Int> {
            val long = maxOf(canvasW, canvasH).toFloat()
            val s = minOf(1f, longSideMax / long) * quality.scale
            val w = ((canvasW * s).toInt() and 1.inv()).coerceAtLeast(2)
            val h = ((canvasH * s).toInt() and 1.inv()).coerceAtLeast(2)
            return w to h
        }
    }
}
