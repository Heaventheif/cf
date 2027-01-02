package app.clipforge.core.model.animation

import app.clipforge.core.model.project.TextClip
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * TextAnimation: entrance, exit and continuous motion of a text clip, stored in the clip's
 * extras under [EXTRA_KEY] and sampled by RenderScene for preview AND export (one formula).
 * Everything is a multiplier / offset on the layer transform, so it composes with the clip's
 * own transform and keyframes.
 */
object TextAnimation {

    const val EXTRA_KEY = "textAnimation"

    /** Entrance animations (run over [Settings.inDurationUs] from the clip start). */
    enum class Entrance { NONE, FADE, SLIDE, ZOOM, POP, BOUNCE, ROTATE, FLIP, TYPEWRITER, BLUR, TRACKING }

    /** Exit animations (run over [Settings.outDurationUs] before the clip end). */
    enum class Exit { NONE, FADE, SLIDE, ZOOM, POP, BOUNCE, ROTATE, FLIP, TYPEWRITER, BLUR }

    /** Continuous motion (loops over the whole clip). */
    enum class Loop { NONE, FLOAT, WAVE, PULSE, SWING, WOBBLE, SHAKE, BREATHING, FLICKER, GLITCH, BOUNCE, ROTATE }

    @Serializable
    data class Settings(
        val entrance: Entrance = Entrance.NONE,
        val exit: Exit = Exit.NONE,
        val loop: Loop = Loop.NONE,
        val inDurationUs: Long = 600_000L,
        val outDurationUs: Long = 600_000L,
        /** Loop speed multiplier, 0.25..4 (1 = the designed tempo). */
        val loopSpeed: Double = 1.0,
    )

    /** The sampled animation of one instant: multipliers on opacity / scale, offsets in layer units, degrees. */
    data class Sample(
        val opacity: Double = 1.0,
        val offsetX: Double = 0.0,
        val offsetY: Double = 0.0,
        val scale: Double = 1.0,
        val rotationDegrees: Double = 0.0,
        /** Fraction of the leading characters visible (typewriter), or null for the whole text. */
        val visibleFraction: Double? = null,
        /** Horizontal squeeze of the layer (flip / tracking), 0..1. */
        val scaleX: Double = 1.0,
    ) {
        /** Combines two partial samples: opacities / scales multiply, offsets and rotations add. */
        internal fun merge(b: Sample): Sample = Sample(
            opacity = opacity * b.opacity,
            offsetX = offsetX + b.offsetX,
            offsetY = offsetY + b.offsetY,
            scale = scale * b.scale,
            rotationDegrees = rotationDegrees + b.rotationDegrees,
            visibleFraction = listOfNotNull(visibleFraction, b.visibleFraction).minOrNull(),
            scaleX = scaleX * b.scaleX,
        )
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** The clip's animation settings, or null when it has none (older files decode as none). */
    fun decode(clip: TextClip): Settings? = decode(clip.extras[EXTRA_KEY])

    fun decode(element: kotlinx.serialization.json.JsonElement?): Settings? {
        if (element !is kotlinx.serialization.json.JsonObject) return null
        return runCatching { json.decodeFromJsonElement(Settings.serializer(), element) }.getOrNull()
    }

    fun encode(settings: Settings): kotlinx.serialization.json.JsonObject =
        json.encodeToJsonElement(Settings.serializer(), settings) as kotlinx.serialization.json.JsonObject

    /** True when [settings] changes anything at all. */
    fun isActive(settings: Settings?): Boolean =
        settings != null && (
            settings.entrance != Entrance.NONE || settings.exit != Exit.NONE || settings.loop != Loop.NONE
            )

    /**
     * The text to DRAW for a typewriter entrance / exit: the leading [visibleFraction] of [text],
     * cut at GRAPHEME boundaries (a user-perceived character), never inside a surrogate pair, an
     * Arabic base letter and its combining mark, or a multi-code-unit emoji.
     */
    fun visibleText(text: String, visibleFraction: Double?): String {
        if (visibleFraction == null) return text
        val bounds = graphemeEnds(text)
        if (bounds.isEmpty()) return text
        val count = (visibleFraction.coerceIn(0.0, 1.0) * bounds.size).toInt()
        return if (count <= 0) "" else text.substring(0, bounds[count - 1])
    }

    /** Number of grapheme clusters of [text] (the steps of a typewriter animation). */
    fun graphemeCount(text: String): Int = graphemeEnds(text).size

    private const val BOUNDARY_CACHE_LIMIT = 64

    /** End offsets of the grapheme clusters of a text; the typewriter asks for the same text every frame. */
    private val boundaryCache = LinkedHashMap<String, IntArray>(16, 0.75f, true)

    private fun graphemeEnds(text: String): IntArray = synchronized(boundaryCache) {
        boundaryCache[text]?.let { return it }
        val iterator = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        iterator.setText(text)
        val ends = ArrayList<Int>()
        var boundary = iterator.first()
        while (boundary != java.text.BreakIterator.DONE) {
            boundary = iterator.next()
            if (boundary != java.text.BreakIterator.DONE) ends += boundary
        }
        val trimmed = ends.toIntArray()
        boundaryCache[text] = trimmed
        while (boundaryCache.size > BOUNDARY_CACHE_LIMIT) {
            boundaryCache.remove(boundaryCache.keys.first())
        }
        trimmed
    }
}
