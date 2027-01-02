package app.clipforge.core.model.subtitles

/**
 * Tolerant SRT / VTT parser: handles mixed line endings (CRLF/LF/CR), different time formats
 * (comma/dot/none), BOM, encoding (caller supplies a decoded String), missing indices, and
 * stray blank lines.
 */
object SubtitleParser {

    data class Cue(
        val startUs: Long,
        val endUs: Long,
        val text: String,
    )

    data class ParseResult(
        val cues: List<Cue>,
        val skippedLines: Int,
    ) {
        val isEmpty: Boolean get() = cues.isEmpty()
    }

    fun parse(content: String): ParseResult {
        val normalized = content
            .replace("\uFEFF", "")            // BOM
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val isVtt = normalized.trimStart().startsWith("WEBVTT")
        val body = if (isVtt) normalized.substringAfter("\n\n", normalized) else normalized

        val cues = mutableListOf<Cue>()
        var skipped = 0
        val lines = body.split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            // Skip pure index lines (SRT) and empty lines.
            if (line.isEmpty() || line.all { it.isDigit() }) { i++; continue }
            val timing = parseTimingLine(line)
            if (timing == null) { skipped++; i++; continue }
            val (startUs, endUs) = timing
            // Collect text lines until blank line or next timing line.
            val textLines = mutableListOf<String>()
            i++
            while (i < lines.size) {
                val candidate = lines[i].trimEnd()
                if (candidate.isBlank()) break
                val trimmed = candidate.trim()
                if (parseTimingLine(trimmed) != null) break
                // An SRT index line that directly precedes the next timing line (files without a
                // blank line between cues are common): it belongs to the NEXT cue, not to this text.
                if (trimmed.all { it.isDigit() } && i + 1 < lines.size && parseTimingLine(lines[i + 1].trim()) != null) break
                textLines += candidate
                i++
            }
            val text = textLines.joinToString("\n").trim()
            if (text.isNotEmpty() && endUs > startUs) {
                cues += Cue(startUs, endUs, text)
            } else {
                skipped++
            }
        }
        return ParseResult(cues.sortedBy { it.startUs }, skipped)
    }

    // "00:00:01,500 --> 00:00:04,000" | "01:02.500 --> 01:05.250" | "00:00:01.500" variants
    private val TIMING = Regex(
        """(\d{1,3}:)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})\s*-->\s*(\d{1,3}:)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})"""
    )

    private fun parseTimingLine(line: String): Pair<Long, Long>? {
        // Strip VTT cue settings after the timestamps ("... line:90%" etc.)
        val match = TIMING.find(line) ?: return null
        val g = match.groupValues
        val startUs = timeToUs(g[1], g[2], g[3], g[4])
        val endUs = timeToUs(g[5], g[6], g[7], g[8])
        return startUs to endUs
    }

    private fun timeToUs(h: String?, m: String, s: String, ms: String): Long {
        val hours = h?.trimEnd(':')?.ifEmpty { "0" }?.toLongOrNull() ?: 0L
        val minutes = m.toLongOrNull() ?: 0L
        val seconds = s.toLongOrNull() ?: 0L
        val millis = ms.padEnd(3, '0').toLongOrNull() ?: 0L
        return ((hours * 3600 + minutes * 60 + seconds) * 1000 + millis) * 1000
    }
}
