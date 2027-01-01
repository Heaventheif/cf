package app.clipforge.feature.export

import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.ResolutionPresets

/**
 * ExportOptionsState: the Export screen's SELECTION logic as a pure reducer.
 * Quick defaults (collapsed view): 720p/1080p chips, "Auto" FPS, Medium quality, H.264, MP4 —
 * exactly as simple as before.
 */

/**
 * Hardware-encoder facts derived from MediaProber.deviceCapabilities(). [maxEncodePx] is the
 * H.264 codec's OWN bound (from its per-MIME encoder limits); [hevcMaxEncodePx] is H.265's
 * own. Neither ever borrows the other codec's ceiling: a codec with no limits of its own
 * (no hardware encoder for that MIME) gates as UNKNOWN, not as "the other codec's limit".
 */
data class ExportDeviceGate(
    /**
     * H.264's own LONG-SIDE encoder bound (maxOf the AVC encoder's max width/height —
     * orientation agnostic): a `1920×1080`-capped encoder accepts both `1920×1080` and
     * `1080×1920` outputs. Null = unknown (gate open).
     */
    val maxEncodePx: Int? = null,
    /**
     * The H.265 codec's own LONG-SIDE bound when known — never borrowed from H.264 (a VP9/HEVC
     * ceiling must not loosen/tighten another codec's gate). Null = H.265's own bound unknown.
     */
    val hevcMaxEncodePx: Int? = null,
    /** True only when MediaCodecList advertises a hardware video/hevc encoder. */
    val hevcSupported: Boolean = false,
    /**
     * The FULL per-MIME size limits (BUG-5 fix): the scalar bounds above gate PRESETS
     * (long side), but a `1920×1080`-capped encoder also refuses `1920×1920` — a square the
     * scalar alone happily allows while the repository's pre-flight (full
     * [app.clipforge.core.model.probe.VideoEncoderLimits.supportsSize]) rejects. Null per
     * codec = unknown; the gate then behaves exactly as before (open).
     */
    val avcLimits: app.clipforge.core.model.probe.VideoEncoderLimits? = null,
    val hevcLimits: app.clipforge.core.model.probe.VideoEncoderLimits? = null,
) {

    /**
     * The long-side bound gating the CURRENT codec selection ("H.264" / "H.265") — the codec's
     * OWN bound, never the other codec's: a codec whose bound is unknown gates as null
     * (unknown → offered), it does NOT silently fall back to the other codec's limit.
     */
    fun boundFor(codec: app.clipforge.core.model.export.ExportSettings.VideoCodec): Int? =
        if (codec == app.clipforge.core.model.export.ExportSettings.VideoCodec.H265) {
            hevcMaxEncodePx
        } else {
            maxEncodePx
        }

    /** The codec's own FULL size limits (both dimensions, either orientation) — null = unknown. */
    fun limitsFor(codec: app.clipforge.core.model.export.ExportSettings.VideoCodec): app.clipforge.core.model.probe.VideoEncoderLimits? =
        if (codec == app.clipforge.core.model.export.ExportSettings.VideoCodec.H265) {
            hevcLimits
        } else {
            avcLimits
        }
}

/**
 * Pre-flight advisories for the chosen combination: shown next to the estimated
 * size — never fatal, always honest.
 */
enum class ExportAdvisory {
    /** Estimate at or above [ExportOptionsState.LARGE_FILE_BYTES]. */
    LARGE_FILE,
    /** Pixel rate at or above [ExportOptionsState.HEAVY_PIXELS_PER_SECOND]. */
    HEAVY_ENCODE,
    /** Timeline duration at or above [ExportOptionsState.LONG_TIMELINE_US]. */
    LONG_TIMELINE,
}

/** One user intent on the export screen; [reduce] is the only way state changes. */
sealed interface ExportOptionsAction {
    data object ToggleAdvanced : ExportOptionsAction
    data class SetAdvanced(val visible: Boolean) : ExportOptionsAction
    data class SelectResolution(val label: String) : ExportOptionsAction
    data class SetCustomWidth(val text: String) : ExportOptionsAction
    data class SetCustomHeight(val text: String) : ExportOptionsAction
    data object ToggleAspectLock : ExportOptionsAction
    data class SelectAspect(val label: String) : ExportOptionsAction
    data class SelectFps(val value: String) : ExportOptionsAction
    data class SelectQuality(val label: String) : ExportOptionsAction
    data class SelectCodec(val label: String) : ExportOptionsAction
    data class SelectFormat(val label: String) : ExportOptionsAction
    data class CapabilitiesLoaded(val gate: ExportDeviceGate) : ExportOptionsAction
    data class CanvasLoaded(val width: Int, val height: Int) : ExportOptionsAction
}

/** The full export selection. */
data class ExportOptionsState(
    val advanced: Boolean = false,
    /** Preset label ("120p".."2160p") or [CUSTOM]. */
    val resolution: String = DEFAULT_RESOLUTION,
    val customWidth: String = "640",
    val customHeight: String = "360",
    val aspectLocked: Boolean = true,
    val activeAspect: String = "16:9",
    /** [FPS_AUTO] or one of [MANUAL_FPS_OPTIONS]. */
    val fps: String = FPS_AUTO,
    /** One of [QUALITY_LABELS] (the canonical English labels ExportSettings.parse expects). */
    val quality: String = DEFAULT_QUALITY,
    /** "H.264" or "H.265" ([CODEC_LABELS]). */
    val codec: String = DEFAULT_CODEC,
    /** "MP4" or "WAV" ([FORMAT_LABELS]); WAV = audio-only export. */
    val audioFormat: String = DEFAULT_FORMAT,
    /** Transient device gate; NOT saved across rotation (re-probed). */
    val gate: ExportDeviceGate = ExportDeviceGate(),
    /** Project canvas; null until loaded. NOT saved (re-read from the project). */
    val canvasWidth: Int? = null,
    val canvasHeight: Int? = null,
) {
    companion object {
        const val CUSTOM = "custom"
        const val FPS_AUTO = "Auto"

        // Quick defaults — derived from ExportSettings so there is one source of truth.
        val DEFAULT_RESOLUTION = "${ExportSettings.DEFAULT_SHORT_SIDE}p"
        val DEFAULT_QUALITY = ExportSettings.DEFAULT_QUALITY.label
        const val DEFAULT_CODEC = "H.264"
        const val DEFAULT_FORMAT = "MP4"

        /** Resolutions offered in the collapsed quick view. */
        val QUICK_RESOLUTIONS = listOf("720p", "1080p")

        /** Manual frame rates — mirrors [AutoFPS.MANUAL_OPTIONS]. */
        val MANUAL_FPS_OPTIONS: List<String> = AutoFPS.MANUAL_OPTIONS.map { it.toString() }

        val QUALITY_LABELS: List<String> = ExportSettings.Quality.entries.map { it.label }
        val CODEC_LABELS: List<String> = ExportSettings.VideoCodec.entries.map { it.label }
        val FORMAT_LABELS = listOf("MP4", "WAV")
        val ASPECT_LABELS: List<String> = ResolutionPresets.ASPECT_RATIOS.map { it.label }

        const val CUSTOM_MIN = 16
        const val CUSTOM_MAX = 8192

        /** Canvas used for projections while the project is still loading. */
        const val FALLBACK_CANVAS_WIDTH = 1920
        const val FALLBACK_CANVAS_HEIGHT = 1080

        // Advisory thresholds.
        const val LARGE_FILE_BYTES = 512L * 1024 * 1024
        const val HEAVY_PIXELS_PER_SECOND = 100_000_000L
        const val LONG_TIMELINE_US = 600L * 1_000_000

        /**
         * Restores the user's LAST export settings (repository.lastSettings) so a retry / re-entry
         * keeps the previous selection; null → quick defaults.
         */
        fun fromSettings(last: ExportSettings?): ExportOptionsState {
            if (last == null) return ExportOptionsState()
            val isCustom = last.customWidth != null && last.customHeight != null
            val preset = ResolutionPresets.ALL.firstOrNull { it.shortSide == last.shortSidePx }
            return ExportOptionsState(
                resolution = if (isCustom) CUSTOM else preset?.label ?: DEFAULT_RESOLUTION,
                customWidth = last.customWidth?.toString() ?: "640",
                customHeight = last.customHeight?.toString() ?: "360",
                fps = if (last.fpsMode == ExportSettings.FpsMode.AUTO) FPS_AUTO else last.fps.toString(),
                quality = last.quality.label,
                codec = last.codec.label,
                audioFormat = if (last.audioOnly) "WAV" else "MP4",
            )
        }
    }
}

// Reducer — the ONLY way state changes.

/** Applies [action] and returns the next state; pure (no mutation, no side effects). */
fun ExportOptionsState.reduce(action: ExportOptionsAction): ExportOptionsState = when (action) {
    ExportOptionsAction.ToggleAdvanced -> copy(advanced = !advanced)
    is ExportOptionsAction.SetAdvanced -> copy(advanced = action.visible)
    is ExportOptionsAction.SelectResolution -> selectResolution(action.label)
    is ExportOptionsAction.SetCustomWidth -> withCustomWidth(action.text)
    is ExportOptionsAction.SetCustomHeight -> withCustomHeight(action.text)
    ExportOptionsAction.ToggleAspectLock -> copy(aspectLocked = !aspectLocked)
    is ExportOptionsAction.SelectAspect ->
        if (action.label in ExportOptionsState.ASPECT_LABELS) copy(activeAspect = action.label) else this
    is ExportOptionsAction.SelectFps ->
        if (action.value == ExportOptionsState.FPS_AUTO || action.value in ExportOptionsState.MANUAL_FPS_OPTIONS) {
            copy(fps = action.value)
        } else this
    is ExportOptionsAction.SelectQuality ->
        if (action.label in ExportOptionsState.QUALITY_LABELS) copy(quality = action.label) else this
    is ExportOptionsAction.SelectCodec -> selectCodec(action.label)
    is ExportOptionsAction.SelectFormat ->
        if (action.label in ExportOptionsState.FORMAT_LABELS) copy(audioFormat = action.label) else this
    is ExportOptionsAction.CapabilitiesLoaded -> withCapabilities(action.gate)
    is ExportOptionsAction.CanvasLoaded ->
        copy(canvasWidth = action.width, canvasHeight = action.height).withCapabilities(gate)
}

/** Preset labels the UI may offer for a known gate; unknown labels are ignored. */
private fun ExportOptionsState.selectResolution(label: String): ExportOptionsState {
    if (label == ExportOptionsState.CUSTOM) return copy(resolution = ExportOptionsState.CUSTOM)
    val preset = ResolutionPresets.byLabel(label) ?: return this
    // The chip is greyed in the UI when unavailable; the reducer enforces the
    // same rule so a disabled preset can never become the selection. The check is the
    // CURRENT CODEC's own bound (presetAvailable) — the old `maxEncodePx != null &&`
    // prefix bypassed codec-specific gates (e.g. an HEVC-only bound) whenever the
    // global maxEncodePx was still null.
    if (!presetAvailable(preset)) return this
    return copy(resolution = preset.label)
}/** H.265 is only selectable once the gate confirms a hardware HEVC encoder. */
private fun ExportOptionsState.selectCodec(label: String): ExportOptionsState {
    val codec = ExportSettings.VideoCodec.entries.firstOrNull { it.label == label } ?: return this
    if (codec == ExportSettings.VideoCodec.H265 && !gate.hevcSupported) return this
    return copy(codec = codec.label)
}

/**
 * Capabilities arrived (possibly AFTER the user already picked): coerce the selection to
 * something the device can actually encode — a beyond-cap preset snaps DOWN to the largest
 * preset that fits, H.265 without an encoder falls back to H.264.
 */
private fun ExportOptionsState.withCapabilities(newGate: ExportDeviceGate): ExportOptionsState {
    var next = copy(gate = newGate)
    val chosen = ResolutionPresets.byLabel(resolution)
    // Unknown gate offers everything, so it never coerces.
    if (chosen != null && !next.presetAvailable(chosen)) {
        val best = ResolutionPresets.ALL
            .filter { next.presetAvailable(it) }
            .maxByOrNull { it.shortSide }
        if (best != null) next = next.copy(resolution = best.label)
    }
    if (codec == ExportSettings.VideoCodec.H265.label && !newGate.hevcSupported) {
        next = next.copy(codec = ExportSettings.VideoCodec.H264.label)
    }
    return next
}

/** Largest side a custom export may name; anything above it is a typing accident, not a size. */
private const val MAX_CUSTOM_DIMENSION = 16_384L

/** Typing width; with the aspect lock on, height follows the active aspect. */
private fun ExportOptionsState.withCustomWidth(text: String): ExportOptionsState {
    val v = text.toIntOrNull()
    val ar = ResolutionPresets.ASPECT_RATIOS.firstOrNull { it.label == activeAspect }
    return if (aspectLocked && v != null && ar != null) {
        copy(customWidth = text, customHeight = even(scaled(v, ar.height, ar.width)).toString())
    } else {
        copy(customWidth = text)
    }
}

/** Typing height; with the aspect lock on, width follows the active aspect. */
private fun ExportOptionsState.withCustomHeight(text: String): ExportOptionsState {
    val v = text.toIntOrNull()
    val ar = ResolutionPresets.ASPECT_RATIOS.firstOrNull { it.label == activeAspect }
    return if (aspectLocked && v != null && ar != null) {
        copy(customWidth = even(scaled(v, ar.width, ar.height)).toString(), customHeight = text)
    } else {
        copy(customHeight = text)
    }
}

/** [v] scaled by [num] / [den] in 64-bit, bounded by [MAX_CUSTOM_DIMENSION]. */
private fun scaled(v: Int, num: Int, den: Int): Int =
    (v.toLong() * num / den).coerceIn(0L, MAX_CUSTOM_DIMENSION).toInt()

private fun even(n: Int): Int = if (n % 2 == 0) n else n + 1

// Projections — pure functions the Composable renders from.

/** Builds the [ExportSettings] the repository/export service will consume. */
fun ExportOptionsState.toSettings(): ExportSettings {
    val isCustom = resolution == ExportOptionsState.CUSTOM
    return ExportSettings.parse(
        resolution,
        fps,
        quality,
        codec,
        audioFormat,
        // ONLY the custom resolution carries custom dimensions: leftover custom fields
        // must never override a preset's short side.
        customWidth = if (isCustom) customWidth.toIntOrNull() else null,
        customHeight = if (isCustom) customHeight.toIntOrNull() else null,
    )
}

/** May the preset be offered? Unknown gate → offered (greyed only by facts, never by a guess). */
fun ExportOptionsState.presetAvailable(preset: ResolutionPresets.Preset): Boolean {
    val selected = ExportSettings.VideoCodec.entries.first { it.label == codec }
    val cap = gate.boundFor(selected) ?: return true
    val w = canvasWidth
    val h = canvasHeight
    // Canvas not loaded yet: fall back to the 16:9 example size.
    if (w == null || h == null) return maxOf(preset.exampleWidth, preset.exampleHeight) <= cap
    return copy(resolution = preset.label).toSettings()
        .sizeProblem(w, h, maxSupported = cap, encoderLimits = gate.limitsFor(selected)) == null
}

/** H.265 is offered only when a hardware HEVC encoder exists (unknown → no). */
fun ExportOptionsState.hevcAvailable(): Boolean = gate.hevcSupported

/** Both custom fields parse into the codec-safe range 16..8192. */
fun ExportOptionsState.customValid(): Boolean {
    val w = customWidth.toIntOrNull() ?: return false
    val h = customHeight.toIntOrNull() ?: return false
    return w in ExportOptionsState.CUSTOM_MIN..ExportOptionsState.CUSTOM_MAX &&
        h in ExportOptionsState.CUSTOM_MIN..ExportOptionsState.CUSTOM_MAX
}

/**
 * The blocker that would fail the repository's validation, or null when the export may start:
 * the honest [ExportSettings.sizeProblem] text for the REAL canvas — the codec's OWN
 * long-side bound (never another codec's), exactly as the repository's pre-flight gates it.
 * The FULL per-MIME limits ride along when known (BUG-5): the scalar long-side gate alone
 * would let a `1920×1080`-capped encoder accept a `1920×1920` custom size that the
 * repository's pre-flight then refuses — the UI must grey Start for the same sizes the
 * export itself would reject.
 */
fun ExportOptionsState.startProblem(canvasWidth: Int?, canvasHeight: Int?): String? {
    if (toSettings().audioOnly) return null
    val codec = ExportSettings.VideoCodec.entries.first { it.label == this.codec }
    val bound = gate.boundFor(codec)
    if (bound == null || canvasWidth == null || canvasHeight == null) return null
    return toSettings().sizeProblem(
        canvasWidth,
        canvasHeight,
        maxSupported = bound,
        encoderLimits = gate.limitsFor(codec),
    )
}

/** True when the user may press Start: valid custom size + no size problem. */
fun ExportOptionsState.canStart(canvasWidth: Int?, canvasHeight: Int?): Boolean {
    if (resolution == ExportOptionsState.CUSTOM && !customValid()) return false
    return startProblem(canvasWidth, canvasHeight) == null
}

/** Honest size estimate for the REAL canvas/duration (settings estimators). */
fun ExportOptionsState.estimatedSizeBytes(
    canvasWidth: Int?,
    canvasHeight: Int?,
    durationUs: Long,
): Long = toSettings().estimatedSizeBytes(
    canvasWidth ?: ExportOptionsState.FALLBACK_CANVAS_WIDTH,
    canvasHeight ?: ExportOptionsState.FALLBACK_CANVAS_HEIGHT,
    durationUs,
)

/**
 * Advisories for the chosen combination. Audio-only (WAV) exports skip the
 * encoder-heat advisory — no video is rendered.
 */
fun ExportOptionsState.advisories(
    canvasWidth: Int?,
    canvasHeight: Int?,
    durationUs: Long,
): List<ExportAdvisory> {
    val out = mutableListOf<ExportAdvisory>()
    if (durationUs >= ExportOptionsState.LONG_TIMELINE_US) out += ExportAdvisory.LONG_TIMELINE
    if (estimatedSizeBytes(canvasWidth, canvasHeight, durationUs) >= ExportOptionsState.LARGE_FILE_BYTES) {
        out += ExportAdvisory.LARGE_FILE
    }
    val settings = toSettings()
    if (!settings.audioOnly) {
        val w = canvasWidth ?: ExportOptionsState.FALLBACK_CANVAS_WIDTH
        val h = canvasHeight ?: ExportOptionsState.FALLBACK_CANVAS_HEIGHT
        val (ow, oh) = settings.outputSize(w, h)
        if (ow.toLong() * oh * settings.effectiveNominalFps >= ExportOptionsState.HEAVY_PIXELS_PER_SECOND) {
            out += ExportAdvisory.HEAVY_ENCODE
        }
    }
    return out
}
