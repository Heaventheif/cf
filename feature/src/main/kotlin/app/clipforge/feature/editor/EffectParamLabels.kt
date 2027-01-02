package app.clipforge.feature.editor

import app.clipforge.feature.R

/** Localized labels of the video effects' extra parameters (the intensity keeps the schema name). */
object EffectParamLabels {

    private val labels: Map<String, Int> = mapOf(
        "angle" to R.string.vparam_angle,
        "balance" to R.string.vparam_balance,
        "black" to R.string.vparam_black,
        "blocks" to R.string.vparam_blocks,
        "blue" to R.string.vparam_blue,
        "blues" to R.string.vparam_blues,
        "cyans" to R.string.vparam_cyans,
        "gain" to R.string.vparam_gain,
        "gainB" to R.string.vparam_gainB,
        "gainG" to R.string.vparam_gainG,
        "gainR" to R.string.vparam_gainR,
        "gamma" to R.string.vparam_gamma,
        "green" to R.string.vparam_green,
        "greens" to R.string.vparam_greens,
        "highlightHue" to R.string.vparam_highlightHue,
        "highlights" to R.string.vparam_highlights,
        "hue" to R.string.vparam_hue,
        "lift" to R.string.vparam_lift,
        "liftB" to R.string.vparam_liftB,
        "liftG" to R.string.vparam_liftG,
        "liftR" to R.string.vparam_liftR,
        "lightness" to R.string.vparam_lightness,
        "magentas" to R.string.vparam_magentas,
        "radius" to R.string.vparam_radius,
        "range" to R.string.vparam_range,
        "red" to R.string.vparam_red,
        "reds" to R.string.vparam_reds,
        "roundness" to R.string.vparam_roundness,
        "saturation" to R.string.vparam_saturation,
        "shadowHue" to R.string.vparam_shadowHue,
        "shadows" to R.string.vparam_shadows,
        "softness" to R.string.vparam_softness,
        "targetHue" to R.string.vparam_targetHue,
        "temperature" to R.string.vparam_temperature,
        "tint" to R.string.vparam_tint,
        "white" to R.string.vparam_white,
        "yellows" to R.string.vparam_yellows,
    )

    /** Localized label resource for a parameter [key], or null (the schema displayName is the fallback). */
    fun paramResOf(key: String): Int? = labels[key]

    /** Every extra parameter key the schema defines has a localized label. */
    fun coversSchema(): Boolean =
        app.clipforge.core.model.feature.EffectParameterSchema.all.flatMap { it.params }.filter { it.key != "intensity" }
            .all { paramResOf(it.key) != null }
}
