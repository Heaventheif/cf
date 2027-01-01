package app.clipforge.media.audio.dsp

import app.clipforge.core.model.audio.AudioEffectSchema
import app.clipforge.core.model.project.EffectInstance

/**
 * Builds the DSP processor of one audio [EffectInstance]. Parameters are resolved through
 * [AudioEffectSchema] (validated: never NaN, always in range). An unknown type id, or one
 * without a renderer, gives null — the chain skips it instead of crashing.
 */
/** Resolves one validated parameter of the effect being built. */
private typealias Value = (String) -> Double

internal object AudioDspFactory {

    /** Type id -> builder; one row per audio effect (the registry pattern of the shader catalog). */
    private val BUILDERS: Map<String, (Value) -> AudioDspProcessor?> = mapOf(
        // ---- EQ
        "audio.eq.lowshelf" to { v -> LowShelfEq(v("freq"), v("gainDb")) },
        "audio.eq.highshelf" to { v -> HighShelfEq(v("freq"), v("gainDb")) },
        "audio.eq.peaking" to { v -> PeakingEq(v("freq"), v("q"), v("gainDb")) },
        "audio.eq.bassboost" to { v -> BassBoostEq(v("gainDb")) },
        "audio.eq.trebleboost" to { v -> TrebleBoostEq(v("gainDb")) },
        "audio.eq.band3" to { v -> graphic(AudioEffectSchema.BAND3_CENTRES_HZ, AudioEffectSchema.BAND3_KEYS, 0.7, v) },
        "audio.eq.band5" to { v -> graphic(AudioEffectSchema.BAND5_CENTRES_HZ, AudioEffectSchema.BAND5_KEYS, 0.8, v) },
        "audio.eq.band10" to { v -> graphic(AudioEffectSchema.BAND10_CENTRES_HZ, AudioEffectSchema.BAND10_KEYS, 1.4, v) },

        // ---- Filters
        "audio.filter.highpass" to { v -> HighPassFilter(v("freq"), v("q")) },
        "audio.filter.lowpass" to { v -> LowPassFilter(v("freq"), v("q")) },
        "audio.filter.bandpass" to { v -> BandPassFilter(v("freq"), v("q")) },
        "audio.filter.notch" to { v -> NotchFilter(v("freq"), v("q")) },

        // ---- Dynamics
        "audio.dynamics.compressor" to { v -> FeedForwardCompressor(v("thresholdDb"), v("ratio"), v("attackMs"), v("releaseMs")) },
        "audio.dynamics.limiter" to { v -> Limiter(v("thresholdDb"), v("releaseMs")) },
        "audio.dynamics.expander" to { v -> Expander(v("thresholdDb"), v("ratio"), v("attackMs"), v("releaseMs")) },
        "audio.dynamics.gate" to { v -> Gate(v("thresholdDb"), v("attackMs"), v("releaseMs"), v("rangeDb")) },
        "audio.dynamics.agc" to { v -> AutoGain(v("targetDb"), v("speed")) },

        // ---- Enhance
        "audio.enhance.noisereduction" to { v -> NoiseReduction(v("amountDb")) },
        "audio.enhance.humremoval" to { v -> HumRemoval(v("freq"), v("q")) },
        "audio.enhance.clickremoval" to { v -> ClickRemoval(v("sensitivity")) },
        "audio.enhance.deesser" to { v -> Deesser(v("freq"), v("amountDb")) },
        "audio.enhance.voice" to { v -> VoiceEnhancer(v("amount")) },
        "audio.enhance.stereowiden" to { v -> StereoWidener(v("width")) },
        "audio.enhance.loudnorm" to { v -> LoudNormalizer(v("targetDb"), v("speed")) },
        "audio.enhance.peaknorm" to { v -> PeakNormalizer(v("targetDb")) },
        "audio.enhance.mono" to { _ -> MonoDownmix() },
        "audio.enhance.channels" to { v -> ChannelControl(v("mode").toInt()) },

        // ---- Effects
        "audio.fx.echo" to { v -> Echo(v("delayMs"), v("feedback"), v("wet")) },
        "audio.fx.reverb" to { v -> Reverb(v("size"), v("damp"), v("wet")) },
        "audio.fx.delay" to { v -> Delay(v("delayMs"), v("feedback"), v("wet")) },
        "audio.fx.chorus" to { v -> Chorus(v("rateHz"), v("depthMs"), v("wet")) },
        "audio.fx.flanger" to { v -> Flanger(v("rateHz"), v("depthMs"), v("feedback"), v("wet")) },
        "audio.fx.phaser" to { v -> Phaser(v("rateHz"), v("wet")) },
        "audio.fx.distortion" to { v -> Distortion(v("drive"), v("mix")) },
        "audio.fx.overdrive" to { v -> Overdrive(v("drive")) },
        "audio.fx.bitcrusher" to { v -> Bitcrusher(v("bits"), v("sampleRateHz"), v("mix")) },
        "audio.fx.robot" to { v -> Robot(v("freq"), v("mix")) },
        "audio.fx.telephone" to { v -> Telephone(v("mix")) },
        "audio.fx.radio" to { v -> Radio(v("noise"), v("mix")) },
        "audio.fx.vinyl" to { v -> Vinyl(v("noise"), v("crackle"), v("mix")) },
        "audio.fx.underwater" to { v -> Underwater(v("mix")) },
    )

    init {
        val unrendered = AudioEffectSchema.all.map { it.typeId }.filterNot { it in BUILDERS }
        check(unrendered.isEmpty()) { "audio effects without a DSP renderer: $unrendered" }
    }

    fun processorFor(effect: EffectInstance): AudioDspProcessor? {
        val builder = BUILDERS[effect.typeId] ?: return null
        return builder { key -> AudioEffectSchema.valueOf(effect, key) }
    }

    private fun graphic(
        centresHz: List<Double>,
        keys: List<String>,
        q: Double,
        v: Value,
    ): GraphicEq = GraphicEq(centresHz, keys.map(v), q)
}
