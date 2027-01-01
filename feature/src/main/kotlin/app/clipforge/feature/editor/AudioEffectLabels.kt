package app.clipforge.feature.editor

import app.clipforge.feature.R

/**
 * The ONLY audio-effect knowledge that lives in :feature: the compile-time mapping from the
 * audio schema's type ids and parameter keys to their LOCALIZED string resources. A mapping,
 * not logic — the display names of the schema itself are the English fallback.
 */
object AudioEffectLabels {

    private val effectLabels: Map<String, Int> = mapOf(
        // EQ
        "audio.eq.lowshelf" to R.string.audio_eq_lowshelf,
        "audio.eq.highshelf" to R.string.audio_eq_highshelf,
        "audio.eq.peaking" to R.string.audio_eq_peaking,
        "audio.eq.bassboost" to R.string.audio_eq_bassboost,
        "audio.eq.trebleboost" to R.string.audio_eq_trebleboost,
        "audio.eq.band3" to R.string.audio_eq_band3,
        "audio.eq.band5" to R.string.audio_eq_band5,
        "audio.eq.band10" to R.string.audio_eq_band10,
        // Filters
        "audio.filter.highpass" to R.string.audio_filter_highpass,
        "audio.filter.lowpass" to R.string.audio_filter_lowpass,
        "audio.filter.bandpass" to R.string.audio_filter_bandpass,
        "audio.filter.notch" to R.string.audio_filter_notch,
        // Dynamics
        "audio.dynamics.compressor" to R.string.audio_dynamics_compressor,
        "audio.dynamics.limiter" to R.string.audio_dynamics_limiter,
        "audio.dynamics.expander" to R.string.audio_dynamics_expander,
        "audio.dynamics.gate" to R.string.audio_dynamics_gate,
        "audio.dynamics.agc" to R.string.audio_dynamics_agc,
        // Enhance
        "audio.enhance.noisereduction" to R.string.audio_enhance_noisereduction,
        "audio.enhance.humremoval" to R.string.audio_enhance_humremoval,
        "audio.enhance.clickremoval" to R.string.audio_enhance_clickremoval,
        "audio.enhance.deesser" to R.string.audio_enhance_deesser,
        "audio.enhance.voice" to R.string.audio_enhance_voice,
        "audio.enhance.stereowiden" to R.string.audio_enhance_stereowiden,
        "audio.enhance.loudnorm" to R.string.audio_enhance_loudnorm,
        "audio.enhance.peaknorm" to R.string.audio_enhance_peaknorm,
        "audio.enhance.mono" to R.string.audio_enhance_mono,
        "audio.enhance.channels" to R.string.audio_enhance_channels,
        // Effects
        "audio.fx.echo" to R.string.audio_fx_echo,
        "audio.fx.reverb" to R.string.audio_fx_reverb,
        "audio.fx.delay" to R.string.audio_fx_delay,
        "audio.fx.chorus" to R.string.audio_fx_chorus,
        "audio.fx.flanger" to R.string.audio_fx_flanger,
        "audio.fx.phaser" to R.string.audio_fx_phaser,
        "audio.fx.distortion" to R.string.audio_fx_distortion,
        "audio.fx.overdrive" to R.string.audio_fx_overdrive,
        "audio.fx.bitcrusher" to R.string.audio_fx_bitcrusher,
        "audio.fx.robot" to R.string.audio_fx_robot,
        "audio.fx.telephone" to R.string.audio_fx_telephone,
        "audio.fx.radio" to R.string.audio_fx_radio,
        "audio.fx.vinyl" to R.string.audio_fx_vinyl,
        "audio.fx.underwater" to R.string.audio_fx_underwater,
    )

    /** Parameter keys are shared across effects, so one label per key covers every slider. */
    private val paramLabels: Map<String, Int> = mapOf(
        "mode" to R.string.audio_param_mode,
        "intensity" to R.string.audio_param_intensity,
        "mix" to R.string.audio_param_mix,
        "wet" to R.string.audio_param_wet,
        "delayMs" to R.string.audio_param_delay_ms,
        "feedback" to R.string.audio_param_feedback,
        "rateHz" to R.string.audio_param_rate_hz,
        "depthMs" to R.string.audio_param_depth_ms,
        "thresholdDb" to R.string.audio_param_threshold_db,
        "ratio" to R.string.audio_param_ratio,
        "attackMs" to R.string.audio_param_attack_ms,
        "releaseMs" to R.string.audio_param_release_ms,
        "targetDb" to R.string.audio_param_target_db,
        "speed" to R.string.audio_param_speed,
        "gainDb" to R.string.audio_param_gain_db,
        "freq" to R.string.audio_param_freq,
        "q" to R.string.audio_param_q,
        "amountDb" to R.string.audio_param_amount_db,
        "amount" to R.string.audio_param_amount,
        "sensitivity" to R.string.audio_param_sensitivity,
        "width" to R.string.audio_param_width,
        "size" to R.string.audio_param_size,
        "damp" to R.string.audio_param_damp,
        "drive" to R.string.audio_param_drive,
        "bits" to R.string.audio_param_bits,
        "sampleRateHz" to R.string.audio_param_sample_rate_hz,
        "noise" to R.string.audio_param_noise,
        "crackle" to R.string.audio_param_crackle,
        "rangeDb" to R.string.audio_param_range_db,
        "lowGainDb" to R.string.audio_param_low_gain_db,
        "midGainDb" to R.string.audio_param_mid_gain_db,
        "highGainDb" to R.string.audio_param_high_gain_db,
        "lowMidGainDb" to R.string.audio_param_low_mid_gain_db,
        "highMidGainDb" to R.string.audio_param_high_mid_gain_db,
        "g1" to R.string.audio_param_g1,
        "g2" to R.string.audio_param_g2,
        "g3" to R.string.audio_param_g3,
        "g4" to R.string.audio_param_g4,
        "g5" to R.string.audio_param_g5,
        "g6" to R.string.audio_param_g6,
        "g7" to R.string.audio_param_g7,
        "g8" to R.string.audio_param_g8,
        "g9" to R.string.audio_param_g9,
        "g10" to R.string.audio_param_g10,
    )

    fun effectResOf(typeId: String): Int? = effectLabels[typeId]

    fun paramResOf(key: String): Int? = paramLabels[key]
}
