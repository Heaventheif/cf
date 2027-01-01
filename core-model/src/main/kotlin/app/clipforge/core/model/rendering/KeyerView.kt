package app.clipforge.core.model.rendering

/**
 * How a chroma-keyed layer is SHOWN in the preview: the keyed result (what the export renders),
 * its matte, the untouched picture, or the result over a checkerboard. A preview-only aid: it
 * travels in TransientOverride, never in the project, so no export can carry a diagnostic view.
 */
object KeyerView {
    const val RESULT = "result"
    const val MASK = "mask"
    const val ORIGINAL = "original"
    const val CHECKER = "checker"

    val ALL: List<String> = listOf(RESULT, MASK, ORIGINAL, CHECKER)

    /** [name] when it is a known view, else [RESULT]. */
    fun orResult(name: String?): String = if (name != null && name in ALL) name else RESULT
}
