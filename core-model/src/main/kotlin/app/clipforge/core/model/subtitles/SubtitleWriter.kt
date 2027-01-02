package app.clipforge.core.model.subtitles

/**
 * Serializes subtitle cues back to SRT or VTT text (spec §7: "support saving subtitles as an
 * independent SRT/VTT file").
 */
object SubtitleWriter {

    enum class Format { SRT, VTT }

    fun formatFor(fileName: String): Format =
        if (fileName.endsWith(".vtt", ignoreCase = true) ||
            fileName.endsWith(".webvtt", ignoreCase = true)
        ) {
            Format.VTT
        } else {
            Format.SRT
        }

    fun write(cues: List<SubtitleParser.Cue>, format: Format): String =
        StringBuilder().apply {
            if (format == Format.VTT) append("WEBVTT\n\n")
            cues.sortedBy { it.startUs }.forEachIndexed { index, cue ->
                if (format == Format.SRT) {
                    append(index + 1).append('\n')
                }
                append(usToTimestamp(cue.startUs, format))
                    .append(" --> ")
                    .append(usToTimestamp(cue.endUs, format))
                    .append('\n')
                    .append(cue.text.trim())
                    .append("\n\n")
            }
        }.toString().trimEnd('\n') + "\n"

    private fun usToTimestamp(us: Long, format: Format): String {
        // A negative instant (a cue trimmed before the timeline origin) is written as 0, not as
        // "-00:00:01" which no player parses.
        val totalMillis = us.coerceAtLeast(0L) / 1000
        val hours = totalMillis / 3_600_000
        val minutes = (totalMillis / 60_000) % 60
        val seconds = (totalMillis / 1000) % 60
        val millis = totalMillis % 1000
        val separator = if (format == Format.SRT) ',' else '.'
        // Locale.US: %d in locales with localized digits (Arabic, Persian…) produced
        // non-ASCII digits in SRT/VTT files, corrupting them for players.
        return "%02d:%02d:%02d%s%03d".format(
            java.util.Locale.US, hours, minutes, seconds, separator, millis,
        )
    }
}
