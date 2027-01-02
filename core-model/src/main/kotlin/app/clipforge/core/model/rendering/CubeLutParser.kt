package app.clipforge.core.model.rendering

/**
 * Reader and writer of the `.cube` 3D LUT format (Adobe / IRIDAS): `TITLE`, `LUT_3D_SIZE`,
 * `DOMAIN_MIN` / `DOMAIN_MAX` keywords, `#` comments and one `red green blue` line per grid point,
 * red varying fastest. Unknown keywords are skipped so a file written by another tool still loads.
 */
object CubeLutParser {

    class CubeFormatException(message: String) : IllegalArgumentException(message)

    private fun fail(message: String): Nothing = throw CubeFormatException(message)

    /**
     * Parses [text]; a file that is not a 3D LUT raises [CubeFormatException] with the line number.
     * The table size is checked the moment it is read and the values land in a pre-sized array, so
     * a file that declares a huge size, or carries more values than it declared, is refused after
     * reading one line instead of after buffering the rest of the file.
     */
    fun parse(text: String): Lut3D {
        var size = -1
        var title: String? = null
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        var values = FloatArray(0)
        var count = 0
        text.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val parts = line.split(Regex("\\s+"))
            val lineNumber = index + 1
            when (parts[0].uppercase()) {
                "TITLE" -> title = line.substringAfter(' ').trim().ifEmpty { null }
                "LUT_1D_SIZE" ->
                    fail(
                        "Line $lineNumber: a 1D LUT is not supported, only 3D LUTs (.cube LUT_3D_SIZE)."
                    )
                "LUT_3D_SIZE" -> {
                    size =
                        parts.getOrNull(1)?.toIntOrNull()
                            ?: fail("Line $lineNumber: LUT_3D_SIZE has no number.")
                    if (size < Lut3D.MIN_SIZE || size > Lut3D.MAX_SIZE) {
                        fail("LUT_3D_SIZE $size is outside ${Lut3D.MIN_SIZE}..${Lut3D.MAX_SIZE}.")
                    }
                    values = FloatArray(size * size * size * 3)
                    count = 0
                }
                "DOMAIN_MIN",
                "DOMAIN_MAX" -> {
                    val target = if (parts[0].uppercase() == "DOMAIN_MIN") domainMin else domainMax
                    for (c in 0..2) {
                        target[c] =
                            parts.getOrNull(c + 1)?.toFloatOrNull()
                                ?: fail("Line $lineNumber: ${parts[0]} needs three numbers.")
                    }
                }
                else -> {
                    if (parts.size != 3)
                        fail("Line $lineNumber: expected three numbers, found ${parts.size}.")
                    if (size < 0) fail("Line $lineNumber: values before LUT_3D_SIZE.")
                    if (count + 3 > values.size) {
                        fail("Line $lineNumber: more values than a $size x $size x $size LUT has.")
                    }
                    for (p in parts) {
                        val value = p.toFloatOrNull()
                        if (value == null || !value.isFinite()) fail("Line $lineNumber: '$p' is not a number.")
                        values[count++] = value
                    }
                }
            }
        }
        if (size < 0) fail("LUT_3D_SIZE is missing.")
        if (count != values.size) {
            fail("Expected ${values.size} values for a $size x $size x $size LUT, found $count.")
        }
        if ((0..2).any { domainMin[it] != 0f || domainMax[it] != 1f }) {
            fail("A DOMAIN other than 0.0 0.0 0.0 .. 1.0 1.0 1.0 is not supported.")
        }
        return Lut3D(size, values)
    }

    /** The `.cube` text of [lut]; round-trips through [parse] to an equal table. */
    fun write(lut: Lut3D, title: String = "ClipForge"): String {
        val out = StringBuilder(lut.size * lut.size * lut.size * 24)
        out.append("TITLE \"").append(title.replace("\"", "'")).append("\"\n")
        out.append("# Created by ClipForge\n")
        out.append("LUT_3D_SIZE ").append(lut.size).append('\n')
        out.append("DOMAIN_MIN 0.0 0.0 0.0\n")
        out.append("DOMAIN_MAX 1.0 1.0 1.0\n")
        var p = 0
        // One blank line after every blue plane (size rows of size points), as reference writers do.
        for (k in 0 until lut.size) {
            repeat(lut.size) { p = writeRow(out, lut.rgb, p, lut.size) }
            if (k < lut.size - 1) out.append('\n')
        }
        return out.toString()
    }

    /**
     * Writes the [size] grid points of one row starting at data offset [p]; returns the offset
     * after it.
     */
    private fun writeRow(out: StringBuilder, rgb: FloatArray, p: Int, size: Int): Int {
        var i = p
        repeat(size) {
            out.append(fmt(rgb[i++]))
                .append(' ')
                .append(fmt(rgb[i++]))
                .append(' ')
                .append(fmt(rgb[i++]))
                .append('\n')
        }
        return i
    }

    /** Nine significant digits: the fewest that read back as the same float every time. */
    private fun fmt(v: Float): String = String.format(java.util.Locale.ROOT, "%.9g", v)
}
