package app.clipforge.core.model.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleParserTest {

    @Test
    fun parsesStandardSrt() {
        val srt = """
            1
            00:00:01,000 --> 00:00:04,000
            Hello world

            2
            00:00:05,500 --> 00:00:07,250
            Second line
            continues here
        """.trimIndent()
        val result = SubtitleParser.parse(srt)
        assertEquals(2, result.cues.size)
        assertEquals(1_000_000L, result.cues[0].startUs)
        assertEquals(4_000_000L, result.cues[0].endUs)
        assertEquals("Hello world", result.cues[0].text)
        assertEquals("Second line\ncontinues here", result.cues[1].text)
        assertEquals(5_500_000L, result.cues[1].startUs)
        assertEquals(7_250_000L, result.cues[1].endUs)
    }

    @Test
    fun parsesVttWithHeaderAndSettings() {
        val vtt = """
            WEBVTT

            00:01.500 --> 00:04.000 line:90%
            VTT first cue

            00:05.000 --> 00:06.500
            VTT second cue
        """.trimIndent()
        val result = SubtitleParser.parse(vtt)
        assertEquals(2, result.cues.size)
        assertEquals(1_500_000L, result.cues[0].startUs)
        assertEquals("VTT first cue", result.cues[0].text)
    }

    @Test
    fun tolerant_crlfAndBomAndMissingIndexes() {
        val srt = "\uFEFF" + "00:00:01.000 --> 00:00:02.000\r\nDot timing\r\n\r\n00:00:03,000 --> 00:00:04,000\r\nNo index"
        val result = SubtitleParser.parse(srt)
        assertEquals(2, result.cues.size)
        assertEquals("Dot timing", result.cues[0].text)
        assertEquals("No index", result.cues[1].text)
    }

    @Test
    fun tolerant_skipsGarbageLines() {
        val srt = """
            random garbage line
            00:00:01,000 --> 00:00:02,000
            Real cue
        """.trimIndent()
        val result = SubtitleParser.parse(srt)
        assertEquals(1, result.cues.size)
        assertEquals("Real cue", result.cues[0].text)
        assertTrue(result.skippedLines >= 1)
    }

    @Test
    fun arabicText_preserved() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,000
            مرحبا بالعالم
        """.trimIndent()
        val result = SubtitleParser.parse(srt)
        assertEquals("مرحبا بالعالم", result.cues[0].text)
    }

    @Test
    fun invalidTimings_skipped() {
        val srt = """
            1
            00:00:05,000 --> 00:00:02,000
            End before start

            2
            00:00:01,000 --> 00:00:02,000
            Good cue
        """.trimIndent()
        val result = SubtitleParser.parse(srt)
        assertEquals(1, result.cues.size)
        assertEquals("Good cue", result.cues[0].text)
    }

    @Test
    fun twoHundredLines() {
        val builder = StringBuilder()
        repeat(200) { i ->
            val start = i * 3
            builder.append("${i + 1}\n")
            builder.append("00:%02d:%02d,000 --> 00:%02d:%02d,000\n".format(start / 60, start % 60, (start + 2) / 60, (start + 2) % 60))
            builder.append("Line ${i + 1}\n\n")
        }
        val result = SubtitleParser.parse(builder.toString())
        assertEquals(200, result.cues.size)
        // Sorted by start time.
        assertTrue(result.cues.zipWithNext().all { (a, b) -> a.startUs <= b.startUs })
    }

    @Test
    fun hoursOptional() {
        val srt = "00:10.000 --> 01:00.000\nNo hours"
        val result = SubtitleParser.parse(srt)
        assertEquals(10_000_000L, result.cues[0].startUs)
        assertEquals(60_000_000L, result.cues[0].endUs)
    }
}
