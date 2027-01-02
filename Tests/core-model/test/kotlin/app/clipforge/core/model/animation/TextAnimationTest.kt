package app.clipforge.core.model.animation

import app.clipforge.core.model.command.SetTextAnimationCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text animations sample deterministically, round-trip through the clip extras and undo cleanly. */
class TextAnimationTest {

    @Test
    fun `no settings or an inactive setting is the identity`() {
        assertEquals(TextAnimation.Sample(), TextAnimationSampler.sampleAt(null, 100L, 1_000L))
        assertEquals(TextAnimation.Sample(), TextAnimationSampler.sampleAt(TextAnimation.Settings(), 100L, 1_000L))
        assertFalse(TextAnimation.isActive(null))
        assertFalse(TextAnimation.isActive(TextAnimation.Settings()))
    }

    @Test
    fun `every entrance starts invisible and rests at the identity`() {
        for (kind in TextAnimation.Entrance.entries) {
            val s = TextAnimation.Settings(entrance = kind, inDurationUs = 1_000L)
            val start = TextAnimationSampler.sampleAt(s, 0L, 10_000L)
            val end = TextAnimationSampler.sampleAt(s, 1_000L, 10_000L)
            if (kind != TextAnimation.Entrance.NONE && kind != TextAnimation.Entrance.TYPEWRITER) {
                assertEquals("$kind starts invisible", 0.0, start.opacity, 1e-9)
            }
            assertEquals("$kind rests", TextAnimation.Sample(), end)
        }
        val typewriter = TextAnimation.Settings(entrance = TextAnimation.Entrance.TYPEWRITER, inDurationUs = 1_000L)
        assertEquals(
            "typewriter shows nothing first", "",
            TextAnimation.visibleText("hello", TextAnimationSampler.sampleAt(typewriter, 0L, 10_000L).visibleFraction),
        )
        assertEquals(
            "typewriter shows everything at the end", "hello",
            TextAnimation.visibleText("hello", TextAnimationSampler.sampleAt(typewriter, 1_000L, 10_000L).visibleFraction),
        )
    }

    @Test
    fun `every exit ends invisible and starts at the identity`() {
        for (kind in TextAnimation.Exit.entries) {
            val s = TextAnimation.Settings(exit = kind, outDurationUs = 1_000L)
            val start = TextAnimationSampler.sampleAt(s, 0L, 10_000L)
            val end = TextAnimationSampler.sampleAt(s, 10_000L, 10_000L)
            if (kind != TextAnimation.Exit.NONE && kind != TextAnimation.Exit.TYPEWRITER) {
                assertEquals("$kind ends invisible", 0.0, end.opacity, 1e-9)
            }
            assertEquals("$kind starts at rest", TextAnimation.Sample(), start)
        }
    }

    @Test
    fun `loops stay finite bounded and never change the resting opacity much`() {
        for (kind in TextAnimation.Loop.entries) {
            val s = TextAnimation.Settings(loop = kind)
            for (t in listOf(0L, 17L, 250_000L, 999_999L)) {
                val sample = TextAnimationSampler.sampleAt(s, t, 1_000_000L)
                listOf(sample.opacity, sample.offsetX, sample.offsetY, sample.scale, sample.rotationDegrees).forEach {
                    assertTrue("$kind $it", it.isFinite())
                }
                assertTrue("$kind offset", kotlin.math.abs(sample.offsetX) < 0.1 && kotlin.math.abs(sample.offsetY) < 0.1)
                assertTrue("$kind opacity", sample.opacity > 0.3 && sample.opacity <= 1.0)
            }
        }
        val pulse = TextAnimationSampler.sampleAt(TextAnimation.Settings(loop = TextAnimation.Loop.PULSE), 250_000L, 1_000_000L)
        assertTrue(pulse.scale > 1.0)
    }

    @Test
    fun `settings round-trip through the clip extras and the command undoes`() {
        val settings = TextAnimation.Settings(
            entrance = TextAnimation.Entrance.SLIDE, exit = TextAnimation.Exit.ZOOM, loop = TextAnimation.Loop.FLOAT,
            inDurationUs = 300_000L, loopSpeed = 1.5,
        )
        val clip = TextClip(id = "t1", trackId = "tr", text = "hi")
        val project = EditorProject(
            metadata = ProjectMetadata("p", "p", 0L, 0L),
            timeline = app.clipforge.core.model.project.Timeline(textTracks = listOf(TextTrack("tr", clips = listOf(clip)))),
        )
        val cmd = SetTextAnimationCommand("t1", settings)
        val applied = cmd.execute(project)
        val stored = (applied.timeline.textTracks[0].clips[0] as TextClip)
        assertEquals(settings, TextAnimation.decode(stored))
        assertTrue(TextAnimation.isActive(TextAnimation.decode(stored)))
        assertEquals(project, cmd.undo(applied))
        // Removing restores a clip without the entry.
        val removed = SetTextAnimationCommand("t1", null).execute(applied)
        assertNull(TextAnimation.decode(removed.timeline.textTracks[0].clips[0] as TextClip))
        // Malformed extras decode as "no animation".
        assertNull(TextAnimation.decode(clip.copy(extras = mapOf(TextAnimation.EXTRA_KEY to kotlinx.serialization.json.JsonPrimitive("x")))))
    }

    @Test
    fun `typewriter steps over whole grapheme clusters - Arabic marks and emoji stay intact`() {
        // Arabic with combining marks (4 clusters), a skin-tone emoji (2 UTF-16 units, 1 cluster),
        // a flag (2 units, 1 cluster) and a ZWJ family (5 units, 1 cluster on ICU / recent JDKs).
        val arabic = "\u0645\u064F\u062D\u064E\u0645\u0651\u062F"
        assertEquals(4, TextAnimation.graphemeCount(arabic))
        assertEquals(1, TextAnimation.graphemeCount("\uD83D\uDC4D\uD83C\uDFFD"))
        val flag = "\uD83C\uDDF8\uD83C\uDDE6"
        assertTrue(TextAnimation.graphemeCount(flag) in 1..2)
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertTrue(TextAnimation.graphemeCount(family) in 1..3)

        // Every prefix of a 4-cluster text ends on a cluster boundary: the mark never detaches.
        val steps = (1..4).map { TextAnimation.visibleText(arabic, it / 4.0) }
        assertEquals(listOf("\u0645\u064F", "\u0645\u064F\u062D\u064E", "\u0645\u064F\u062D\u064E\u0645\u0651", arabic), steps)
        // Fractions below one cluster show nothing; a whole-text fraction returns the text.
        assertEquals("", TextAnimation.visibleText(arabic, 0.0))
        assertEquals("", TextAnimation.visibleText(arabic, 0.2))
        assertEquals(arabic, TextAnimation.visibleText(arabic, null))
        // No prefix ever ends between the two halves of a surrogate pair.
        for (i in 0..20) {
            val prefix = TextAnimation.visibleText("$family$flag \uD83D\uDC4D\uD83C\uDFFD ok", i / 20.0)
            if (prefix.isNotEmpty()) {
                val last = prefix.last()
                assertFalse("half surrogate at $i", Character.isHighSurrogate(last))
            }
        }
    }
}

