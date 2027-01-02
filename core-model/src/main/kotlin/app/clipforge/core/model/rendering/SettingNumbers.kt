package app.clipforge.core.model.rendering

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * ONE validator for every number that leaves a persisted project (clip extras JSON, effect
 * parameter maps) and reaches a render engine or a codec. Project files are untrusted input:
 * they arrive through imported archives, hand-edited JSON or lenient parsing, so NaN,
 * Infinity, negative values and huge magnitudes must never reach a GLSL uniform (a single
 * NaN uniform poisons the whole frame) or a MediaFormat.
 *
 * Policy: a NON-FINITE or unparseable value falls back to the default (there is no "nearest"
 * legal value to NaN); a finite value outside its legal range is CLAMPED to the nearest
 * bound — the closest legal setting to what the author intended.
 */
object SettingNumbers {

    /** [value] when finite, clamped into [range]; [fallback] otherwise. */
    fun finite(value: Double?, fallback: Double, range: ClosedFloatingPointRange<Double>): Double {
        if (value == null || !value.isFinite()) return fallback
        return value.coerceIn(range.start, range.endInclusive)
    }

    /**
     * The number stored under [field] of [obj] — a JSON number, or a numeric string such as
     * "NaN" (both are read through `toDoubleOrNull`) — validated by [finite]. Missing fields,
     * arrays, objects and booleans give [fallback].
     */
    fun field(obj: JsonElement?, field: String, fallback: Double, range: ClosedFloatingPointRange<Double>): Double {
        val primitive = (obj as? JsonObject)?.get(field) as? JsonPrimitive ?: return fallback
        return finite(primitive.content.toDoubleOrNull(), fallback, range)
    }

    /** A packed ARGB color masked to 32 bits: huge or negative magnitudes cannot smuggle bits into the uniform. */
    fun colorArgb(value: Long?, fallback: Long): Long {
        if (value == null) return fallback
        return value and 0xFFFFFFFFL
    }
}
