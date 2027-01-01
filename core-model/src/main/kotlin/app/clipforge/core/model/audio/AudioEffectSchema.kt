package app.clipforge.core.model.audio

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.rendering.SettingNumbers

/**
 * AudioEffectSchema: the ONE definition of every audio effect — type id, display name,
 * parameters (key / range / default) and the panel group. Preview and export both build their
 * DSP chain from the [EffectInstance]s of a clip resolved through this schema, so the two
 * render identically by construction.
 *
 * Every effect exposes "intensity" (0..1, default 1) as its FIRST parameter: the dry/wet
 * crossfade of the whole effect (0 = the dry input, untouched). Effects that blend internally
 * (echo, reverb, distortion, ...) declare their own "wet" / "mix" parameter after it.
 */
// A declarative parameter table: the private builders are one-line Param factories (ARCH-25).
@Suppress("TooManyFunctions")
object AudioEffectSchema {

    /** Panel groups, in display order. */
    enum class Group { EQ, FILTER, DYNAMICS, ENHANCE, EFFECT }

    data class Param(
        val key: String,
        val displayName: String,
        val min: Double,
        val max: Double,
        val default: Double,
    )

    data class Spec(
        val typeId: String,
        val displayName: String,
        val params: List<Param>,
        val group: Group,
    )

    /** The shared first parameter of every audio effect: the dry/wet crossfade. */
    val INTENSITY: Param = Param(INTENSITY_KEY, "Intensity", 0.0, 1.0, 1.0)

    const val INTENSITY_KEY = "intensity"

    private fun p(key: String, name: String, min: Double, max: Double, default: Double) =
        Param(key, name, min, max, default)

    private fun mix() = p("mix", "Mix", 0.0, 1.0, 1.0)
    private fun wet(default: Double = 0.3) = p("wet", "Wet level", 0.0, 1.0, default)
    private fun delayMs(default: Double = 250.0) = p("delayMs", "Delay (ms)", 10.0, 1000.0, default)
    private fun feedback(default: Double = 0.35) = p("feedback", "Feedback", 0.0, 0.9, default)
    private fun rateHz(min: Double, max: Double, default: Double) =
        p("rateHz", "Rate (Hz)", min, max, default)
    private fun depthMs(max: Double, default: Double) = p("depthMs", "Depth (ms)", 0.0, max, default)
    private fun thresholdDb(min: Double, default: Double) =
        p("thresholdDb", "Threshold (dB)", min, 0.0, default)
    private fun ratio(max: Double, default: Double) = p("ratio", "Ratio", 1.0, max, default)
    private fun attackMs(default: Double = 10.0) = p("attackMs", "Attack (ms)", 1.0, 100.0, default)
    private fun releaseMs(min: Double = 10.0, default: Double = 100.0) =
        p("releaseMs", "Release (ms)", min, 1000.0, default)
    private fun targetDb(default: Double) = p("targetDb", "Target level (dB)", -30.0, 0.0, default)
    private fun speed(default: Double) = p("speed", "Speed", 0.1, 10.0, default)
    private fun gain(key: String, name: String, default: Double = 0.0) =
        p(key, name, -18.0, 18.0, default)

    /** Every gain band of a graphic EQ: a peaking biquad at an ISO centre frequency. */
    private fun bandEq(typeId: String, name: String, centresHz: List<Double>, keys: List<String>): Spec {
        require(keys.size == centresHz.size) { "$typeId: one key per band" }
        val params = listOf(INTENSITY) + centresHz.mapIndexed { i, hz ->
            val label = if (hz >= 1000.0) "${hz.toInt() / 1000} kHz" else "${hz.toInt()} Hz"
            gain(keys[i], "$label gain (dB)")
        }
        return Spec(typeId, name, params, Group.EQ)
    }

    /** Centre frequencies of the graphic EQs (ISO); the 10-band set ends below the 48 kHz Nyquist. */
    val BAND3_CENTRES_HZ: List<Double> = listOf(250.0, 1000.0, 4000.0)
    val BAND5_CENTRES_HZ: List<Double> = listOf(60.0, 250.0, 1000.0, 4000.0, 12000.0)
    val BAND10_CENTRES_HZ: List<Double> = listOf(
        31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
    )

    /** Parameter keys of the graphic EQ bands (declared before [all]: object init order). */
    val BAND3_KEYS: List<String> = listOf("lowGainDb", "midGainDb", "highGainDb")
    val BAND5_KEYS: List<String> =
        listOf("lowGainDb", "lowMidGainDb", "midGainDb", "highMidGainDb", "highGainDb")
    val BAND10_KEYS: List<String> = (1..10).map { "g$it" }

    /** THE definition list. Adding an effect = one entry here + its DSP processor + a string resource. */
    val all: List<Spec> = listOf(
        // ---- EQ
        Spec(
            "audio.eq.lowshelf", "Low shelf",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 20.0, 1000.0, 200.0), gain("gainDb", "Gain (dB)", 6.0)),
            Group.EQ,
        ),
        Spec(
            "audio.eq.highshelf", "High shelf",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 2000.0, 20000.0, 6000.0), gain("gainDb", "Gain (dB)", 6.0)),
            Group.EQ,
        ),
        Spec(
            "audio.eq.peaking", "Peaking EQ",
            listOf(
                INTENSITY,
                p("freq", "Frequency (Hz)", 20.0, 20000.0, 1000.0),
                p("q", "Q factor", 0.1, 10.0, 1.0),
                gain("gainDb", "Gain (dB)", 6.0),
            ),
            Group.EQ,
        ),
        Spec(
            "audio.eq.bassboost", "Bass boost",
            listOf(INTENSITY, p("gainDb", "Gain (dB)", 0.0, 18.0, 6.0)),
            Group.EQ,
        ),
        Spec(
            "audio.eq.trebleboost", "Treble boost",
            listOf(INTENSITY, p("gainDb", "Gain (dB)", 0.0, 18.0, 6.0)),
            Group.EQ,
        ),
        bandEq("audio.eq.band3", "3-band EQ", BAND3_CENTRES_HZ, BAND3_KEYS),
        bandEq("audio.eq.band5", "5-band EQ", BAND5_CENTRES_HZ, BAND5_KEYS),
        bandEq("audio.eq.band10", "10-band EQ", BAND10_CENTRES_HZ, BAND10_KEYS),

        // ---- Filters
        Spec(
            "audio.filter.highpass", "High-pass filter",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 20.0, 2000.0, 120.0), p("q", "Q factor", 0.1, 10.0, 0.7)),
            Group.FILTER,
        ),
        Spec(
            "audio.filter.lowpass", "Low-pass filter",
            listOf(
                INTENSITY, p("freq", "Frequency (Hz)", 200.0, 20000.0, 8000.0),
                p("q", "Q factor", 0.1, 10.0, 0.7),
            ),
            Group.FILTER,
        ),
        Spec(
            "audio.filter.bandpass", "Band-pass filter",
            listOf(
                INTENSITY, p("freq", "Frequency (Hz)", 20.0, 20000.0, 1000.0),
                p("q", "Q factor", 0.1, 10.0, 1.0),
            ),
            Group.FILTER,
        ),
        Spec(
            "audio.filter.notch", "Notch filter",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 20.0, 20000.0, 100.0), p("q", "Q factor", 0.1, 10.0, 4.0)),
            Group.FILTER,
        ),

        // ---- Dynamics
        Spec(
            "audio.dynamics.compressor", "Compressor",
            listOf(INTENSITY, thresholdDb(-60.0, -18.0), ratio(20.0, 4.0), attackMs(), releaseMs()),
            Group.DYNAMICS,
        ),
        Spec(
            "audio.dynamics.limiter", "Limiter",
            listOf(INTENSITY, thresholdDb(-24.0, -1.0), releaseMs()),
            Group.DYNAMICS,
        ),
        Spec(
            "audio.dynamics.expander", "Expander",
            listOf(INTENSITY, thresholdDb(-80.0, -40.0), ratio(8.0, 2.0), attackMs(), releaseMs()),
            Group.DYNAMICS,
        ),
        Spec(
            "audio.dynamics.gate", "Noise gate",
            listOf(
                INTENSITY, thresholdDb(-80.0, -50.0), attackMs(), releaseMs(),
                p("rangeDb", "Range (dB)", 0.0, 60.0, 30.0),
            ),
            Group.DYNAMICS,
        ),
        Spec(
            "audio.dynamics.agc", "Auto gain",
            listOf(INTENSITY, targetDb(-12.0), speed(2.0)),
            Group.DYNAMICS,
        ),

        // ---- Enhance
        Spec(
            "audio.enhance.noisereduction", "Noise reduction (simple)",
            listOf(INTENSITY, p("amountDb", "Reduction (dB)", 0.0, 24.0, 6.0)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.humremoval", "Hum removal",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 50.0, 150.0, 50.0), p("q", "Q factor", 4.0, 30.0, 10.0)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.clickremoval", "Click removal",
            listOf(INTENSITY, p("sensitivity", "Sensitivity", 0.0, 1.0, 0.5)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.deesser", "De-esser",
            listOf(
                INTENSITY, p("freq", "Frequency (Hz)", 2000.0, 12000.0, 6000.0),
                p("amountDb", "Reduction (dB)", 0.0, 18.0, 6.0),
            ),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.voice", "Voice enhance",
            listOf(INTENSITY, p("amount", "Amount", 0.0, 1.0, 0.5)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.stereowiden", "Stereo widen",
            listOf(INTENSITY, p("width", "Width", 0.0, 2.0, 1.3)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.loudnorm", "Loudness normalize",
            listOf(INTENSITY, targetDb(-16.0), speed(1.0)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.peaknorm", "Peak normalize",
            listOf(INTENSITY, targetDb(-1.0)),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.mono", "Mono downmix", listOf(INTENSITY),
            Group.ENHANCE,
        ),
        Spec(
            "audio.enhance.channels", "Channel control",
            listOf(INTENSITY, p("mode", "Channel mode", 0.0, 3.0, 0.0)),
            Group.ENHANCE,
        ),

        // ---- Effects
        Spec(
            "audio.fx.echo", "Echo",
            listOf(INTENSITY, delayMs(), feedback(), wet()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.reverb", "Reverb",
            listOf(
                INTENSITY, p("size", "Room size", 0.0, 1.0, 0.6),
                p("damp", "Damping", 0.0, 1.0, 0.4), wet(),
            ),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.delay", "Delay",
            listOf(INTENSITY, delayMs(), feedback(), wet(0.5)),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.chorus", "Chorus",
            listOf(INTENSITY, rateHz(0.1, 5.0, 0.8), depthMs(10.0, 3.0), wet()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.flanger", "Flanger",
            listOf(INTENSITY, rateHz(0.05, 3.0, 0.3), depthMs(5.0, 2.0), feedback(), wet()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.phaser", "Phaser",
            listOf(INTENSITY, rateHz(0.05, 3.0, 0.3), wet()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.distortion", "Distortion",
            listOf(INTENSITY, p("drive", "Drive", 1.0, 20.0, 4.0), mix()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.overdrive", "Overdrive",
            listOf(INTENSITY, p("drive", "Drive", 1.0, 10.0, 3.0)),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.bitcrusher", "Bit crusher",
            listOf(
                INTENSITY, p("bits", "Bit depth", 2.0, 16.0, 8.0),
                p("sampleRateHz", "Sample rate (Hz)", 1000.0, 48000.0, 8000.0), mix(),
            ),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.robot", "Robot voice",
            listOf(INTENSITY, p("freq", "Frequency (Hz)", 20.0, 200.0, 50.0), mix()),
            Group.EFFECT,
        ),
        Spec("audio.fx.telephone", "Telephone", listOf(INTENSITY, mix()), Group.EFFECT),
        Spec(
            "audio.fx.radio", "Radio",
            listOf(INTENSITY, p("noise", "Noise", 0.0, 1.0, 0.1), mix()),
            Group.EFFECT,
        ),
        Spec(
            "audio.fx.vinyl", "Vinyl",
            listOf(
                INTENSITY, p("noise", "Noise", 0.0, 1.0, 0.15),
                p("crackle", "Crackle", 0.0, 1.0, 0.4), mix(),
            ),
            Group.EFFECT,
        ),
        Spec("audio.fx.underwater", "Underwater", listOf(INTENSITY, mix()), Group.EFFECT),
    )

    private val byId: Map<String, Spec> = all.associateBy { it.typeId }

    fun specFor(typeId: String): Spec? = byId[typeId]

    fun isKnown(typeId: String): Boolean = byId.containsKey(typeId)

    /** Every effect listed under [group], in definition order. */
    fun inGroup(group: Group): List<Spec> = all.filter { it.group == group }

    /** Panel group of a known effect, or null. */
    fun groupOf(typeId: String): Group? = byId[typeId]?.group

    /** Every audio effect type id. */
    val typeIds: Set<String> get() = byId.keys

    /** Default parameter map for a new instance of [typeId] (empty for an unknown id). */
    fun defaultsFor(typeId: String): Map<String, Double> =
        byId[typeId]?.params?.associate { it.key to it.default } ?: emptyMap()

    /**
     * One parameter of [effect], validated against the schema: a non-finite value (NaN or
     * Infinity from a lenient or hand-edited project file) gives the schema default, a finite
     * value outside the parameter's range is clamped to it. An ABSENT parameter stays null; a
     * parameter the schema does not know is returned as it is when finite, null otherwise.
     */
    fun paramOf(effect: EffectInstance, key: String): Double? {
        val value = effect.parameters[key] ?: return null
        val spec = byId[effect.typeId]?.params?.firstOrNull { it.key == key }
            ?: return value.takeIf { it.isFinite() }
        return SettingNumbers.finite(value, spec.default, spec.min..spec.max)
    }

    /** [paramOf] with the schema default filled in for an ABSENT parameter (0 for unknown keys). */
    fun valueOf(effect: EffectInstance, key: String): Double =
        paramOf(effect, key)
            ?: byId[effect.typeId]?.params?.firstOrNull { it.key == key }?.default
            ?: 0.0
}
