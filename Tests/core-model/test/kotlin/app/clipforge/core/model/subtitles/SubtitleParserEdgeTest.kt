package app.clipforge.core.model.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Subtitle files as found in the wild: missing blank lines, long durations, cue identifiers. */
class SubtitleParserEdgeTest {

    @Test
    fun `srt without blank lines between cues keeps the index out of the text`() {
        val srt =
            """
            1
            00:00:01,000 --> 00:00:02,000
            Hello
            2
            00:00:02,000 --> 00:00:03,000
            World
            """
                .trimIndent()

        val result = SubtitleParser.parse(srt)

        assertEquals(listOf("Hello", "World"), result.cues.map { it.text })
        assertEquals(listOf(1_000_000L, 2_000_000L), result.cues.map { it.startUs })
    }

    @Test
    fun `a numeric text line that is not followed by timing stays text`() {
        val srt =
            "1\n00:00:01,000 --> 00:00:02,000\n1962 was a good year\n\n2\n00:00:03,000 --> 00:00:04,000\n42\n"
        val result = SubtitleParser.parse(srt)
        assertEquals(listOf("1962 was a good year", "42"), result.cues.map { it.text })
    }

    @Test
    fun `three digit hours and vtt cue identifiers and settings parse`() {
        val vtt =
            "WEBVTT\n\nintro\n100:00:00.000 --> 100:00:05.250 line:90% position:50%\nLong video\n\n00:00:10.000 --> 00:00:11.000 align:start\nSecond\n"
        val result = SubtitleParser.parse(vtt)
        assertEquals(2, result.cues.size)
        assertEquals(100L * 3600 * 1_000_000, result.cues[1].startUs)
        assertEquals(5_250_000L + 100L * 3600 * 1_000_000, result.cues[1].endUs)
        assertEquals("Long video", result.cues[1].text)
        assertEquals(10_000_000L, result.cues[0].startUs)
    }

    @Test
    fun `writer never emits negative timestamps and round-trips`() {
        val cues =
            listOf(
                SubtitleParser.Cue(-5_000_000L, 1_000_000L, "Early"),
                SubtitleParser.Cue(2_000_000L, 3_500_000L, "Late"),
            )
        for (format in SubtitleWriter.Format.entries) {
            val text = SubtitleWriter.write(cues, format)
            assertTrue(text, !text.contains("-0"))
            val back = SubtitleParser.parse(text)
            // The negative start is clamped to 0 by the writer and survives the round trip.
            assertEquals(format.name, listOf(0L, 2_000_000L), back.cues.map { it.startUs })
            assertEquals(format.name, listOf("Early", "Late"), back.cues.map { it.text })
        }
    }

    @Test
    fun `garbage is skipped without throwing`() {
        val result =
            SubtitleParser.parse("\uFEFF\r\n\r\n-->\n00:00:01,000 -->\n99\nabc def\n01:02:03\n\n")
        assertEquals(0, result.cues.size)
        assertTrue(result.skippedLines > 0)
    }
}
