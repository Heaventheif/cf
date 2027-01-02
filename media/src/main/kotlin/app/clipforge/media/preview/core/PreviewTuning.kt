package app.clipforge.media.preview.core

import app.clipforge.core.model.settings.AppSettings

/**
 * PreviewTuning — the PURE decision table that finally USES the
 * `AppSettings.previewQuality` × `AppSettings.performanceMode` the user saved.
 */
data class PreviewTuning(
    /** QualityGovernor base/ceiling: render scale (FULL 1.0 / HIGH .75 / MEDIUM .5 / LOW .35). */
    val baseQuality: QualityGovernor.Quality,
    /** Max presents per second while editing (NOT playing — playback pacing is untouched). */
    val editTimeMaxFps: Int,
    /** DecoderBudget hard cap; [DecoderBudget.compute] still clamps by device + governor step. */
    val decoderHardCap: Int,
    /** Preview render long-side bound (px); canvas aspect is kept. */
    val longSideMax: Int,
) {

    /** What the device's hardware decoders honestly support (null = unknown → conservative defaults). */
    data class DeviceCaps(val minHardwareDecoderInstances: Int? = null) {
        companion object { val UNKNOWN = DeviceCaps(null) }
    }

    companion object {

        /** Today's (pre-3.2) behaviour, bit for bit: the controller's cold-start tuning. */
        val DEFAULT = PreviewTuning(
            baseQuality = QualityGovernor.Quality.FULL,
            editTimeMaxFps = DEFAULT_EDIT_TIME_FPS,
            decoderHardCap = DecoderBudget.DEFAULT_HARD_CAP,
            longSideMax = DEFAULT_LONG_SIDE,
        )

        /** ANR fix: the pre-3.2 edit-time present cap. */
        const val DEFAULT_EDIT_TIME_FPS = 12

        /** [QualityGovernor.previewSize] default long-side bound (pre-3.2). */
        const val DEFAULT_LONG_SIDE = 1280

        /** Preview render bound when the user asks for HIGH preview quality. */
        const val HIGH_QUALITY_LONG_SIDE = 1920

        /**
         * The decision table above, as pure code. No Android imports, no I/O — every combination is
         * covered by PreviewTuningTest.
         */
        fun from(
            previewQuality: AppSettings.PreviewQuality,
            performanceMode: AppSettings.PerformanceMode,
            deviceCaps: DeviceCaps = DeviceCaps.UNKNOWN,
        ): PreviewTuning {
            // base quality: the render-scale ladder step; BATTERY steps one rung down (LOW 0.35, MEDIUM
            // 0.5) to cut pixel cost; BALANCED/QUALITY never penalise the user's picture ask.
            val baseQuality = when (previewQuality) {
                AppSettings.PreviewQuality.LOW ->
                    if (performanceMode == AppSettings.PerformanceMode.BATTERY) QualityGovernor.Quality.LOW
                    else QualityGovernor.Quality.MEDIUM
                AppSettings.PreviewQuality.MEDIUM, AppSettings.PreviewQuality.HIGH ->
                    if (performanceMode == AppSettings.PerformanceMode.BATTERY) QualityGovernor.Quality.MEDIUM
                    else QualityGovernor.Quality.FULL
            }

            // edit-time cap: 12 (today) at full scale, 24 when LOW halves the pixels (same throughput), 30
            // when the user opts into QUALITY — BATTERY stays on the conservative budget and never exceeds
            // 30 anywhere.
            val editTimeMaxFps = when (performanceMode) {
                AppSettings.PerformanceMode.QUALITY -> 30
                else -> if (previewQuality == AppSettings.PreviewQuality.LOW) 24 else DEFAULT_EDIT_TIME_FPS
            }

            // decoder hard cap: QUALITY keeps the full cap for every quality;
            // otherwise LOW (picture ask) or BATTERY (throughput ask) take one off.
            val decoderHardCap = when {
                performanceMode == AppSettings.PerformanceMode.QUALITY -> DecoderBudget.DEFAULT_HARD_CAP
                previewQuality == AppSettings.PreviewQuality.LOW ||
                    performanceMode == AppSettings.PerformanceMode.BATTERY -> 3
                else -> DecoderBudget.DEFAULT_HARD_CAP
            }

            // render resolution bound: HIGH's lever — the user's explicit picture
            // ask wins over the mode (BATTERY bounds fps/decoders, not sharpness).
            val longSideMax =
                if (previewQuality == AppSettings.PreviewQuality.HIGH) HIGH_QUALITY_LONG_SIDE
                else DEFAULT_LONG_SIDE

            // fold the device's honest ceiling (redundant with DecoderBudget.compute
            // by design — keeps the final count identical under defaults).
            val reported = deviceCaps.minHardwareDecoderInstances
            val folded =
                if (reported != null && reported > 0)
                    decoderHardCap.coerceAtMost(maxOf(1, reported - 1))
                else decoderHardCap

            return PreviewTuning(
                baseQuality = baseQuality,
                editTimeMaxFps = editTimeMaxFps,
                decoderHardCap = folded.coerceAtLeast(1),
                longSideMax = longSideMax,
            )
        }
    }
}
