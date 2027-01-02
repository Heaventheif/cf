package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.subtitles.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic ids on redo. Two DIFFERENT command instances must still get different ids
 * (re-importing the same file must not collide).
 */
class DeterministicIdsTest {

    private fun emptyProject() = TestProjects.sampleProject("Empty")
        .let { it.copy(timeline = Timeline(), mediaSources = app.clipforge.core.model.project.MediaSources()) }

    private fun videoSource() = VideoSource(
        id = "v1", uri = "content://media/v1", displayName = "v1.mp4",
        durationUs = 8_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
    )

    // execute -> undo -> redo yields the IDENTICAL project

    @Test
    fun `add video - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddVideoClipCommand(videoSource(), idGen = IdGenerator.counting())
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `add audio - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddAudioClipCommand(
            AudioSource("a1", "content://audio/a1", "music.mp3", 30_000_000L),
            idGen = IdGenerator.counting(),
        )
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `add image - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddImageClipCommand(
            ImageSource("img1", "content://images/img1", "logo.png", 512, 512),
            idGen = IdGenerator.counting(),
        )
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `add overlay - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddOverlayClipCommand(
            ImageSource("img1", "content://images/img1", "logo.png", 512, 512),
            idGen = IdGenerator.counting(),
        )
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `add text - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddTextClipCommand("hello", timelineStartUs = 0L, idGen = IdGenerator.counting())
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `add subtitle cue - undo - redo yields identical project`() {
        val session = EditingSession(emptyProject())
        val cmd = AddSubtitleCueCommand("cue", timelineStartUs = 1_000_000L, idGen = IdGenerator.counting())
        session.apply(cmd)
        val afterExecute = session.project
        session.undo()
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `import subtitles - undo - redo re-creates the same cue ids`() {
        val cues = listOf(
            SubtitleParser.Cue(0L, 2_000_000L, "first"),
            SubtitleParser.Cue(2_000_000L, 4_000_000L, "second"),
        )
        val session = EditingSession(emptyProject())
        val cmd = ImportSubtitlesCommand(cues, idGen = IdGenerator.counting())
        session.apply(cmd)
        val afterExecute = session.project
        val ids = afterExecute.timeline.subtitleTracks
            .flatMap { it.clips }.map { it.id }.sorted()
        assertEquals(2, ids.size)

        session.undo()
        assertTrue(session.project.timeline.subtitleTracks.flatMap { it.clips }.isEmpty())
        session.redo()
        assertEquals(afterExecute, session.project)
        // Same ids on redo — not a fresh batch.
        assertEquals(ids, session.project.timeline.subtitleTracks
            .flatMap { it.clips }.map { it.id }.sorted())
    }

    // two different command instances get different ids

    @Test
    fun `two different add commands still get different clip ids`() {
        val p = emptyProject()
        val first = AddTextClipCommand("a", timelineStartUs = 0L).execute(p)
        val second = AddTextClipCommand("a", timelineStartUs = 0L).execute(p)
        val firstId = first.timeline.textTracks.flatMap { it.clips }.map { it.id }
        val secondId = second.timeline.textTracks.flatMap { it.clips }.map { it.id }
        assertEquals(1, firstId.size)
        assertEquals(1, secondId.size)
        assertNotEquals(firstId[0], secondId[0])

        // Same for a batch import: two imports of the same file (each from an
        // empty project) never produce colliding cue ids.
        val cues = listOf(SubtitleParser.Cue(0L, 1_000_000L, "x"))
        val import1 = ImportSubtitlesCommand(cues).execute(p)
        val import2 = ImportSubtitlesCommand(cues).execute(p)
        val batch1 = import1.timeline.subtitleTracks.flatMap { it.clips }.map { it.id }.toSet()
        val batch2 = import2.timeline.subtitleTracks.flatMap { it.clips }.map { it.id }.toSet()
        assertTrue((batch1 intersect batch2).isEmpty())
    }

    // references stay valid across undo -> redo

    @Test
    fun `references survive undo - redo through the history`() {
        val session = EditingSession(emptyProject())
        val add = AddTextClipCommand("hello", timelineStartUs = 0L, idGen = IdGenerator.counting())
        session.apply(add)
        val addedId = session.project.timeline.textTracks.flatMap { it.clips }.single().id

        // A second command that REFERENCES the added clip's id.
        session.apply(UpdateTextClipCommand(clipId = addedId, text = "edited"))
        val afterBoth = session.project
        assertEquals("edited", session.project.timeline.textTracks
            .flatMap { it.clips }.single().text)

        session.undo()   // revert the edit
        session.undo()   // remove the clip (id is dropped)
        session.redo()   // re-add the clip — the SAME id must come back
        session.redo()   // re-apply the edit — must find that id again
        assertEquals(afterBoth, session.project)
    }

    @Test
    fun `composite redo keeps references valid`() {
        // Realistic flow: the VM learns the deterministic id by a scratch
        // execution, then wraps add + edit-of-that-clip into ONE undo entry.
        val gen = IdGenerator.counting()
        val add = AddTextClipCommand("hello", timelineStartUs = 0L, idGen = gen)
        val scratch = add.execute(emptyProject())
        val addedId = scratch.timeline.textTracks.flatMap { it.clips }.single().id

        val composite = CompositeCommand(
            "add + edit",
            listOf(add, UpdateTextClipCommand(clipId = addedId, text = "edited")),
        )
        val session = EditingSession(emptyProject())
        session.apply(composite)
        val afterBoth = session.project
        assertEquals("edited", afterBoth.timeline.textTracks
            .flatMap { it.clips }.single().text)
        assertEquals(addedId, afterBoth.timeline.textTracks
            .flatMap { it.clips }.single().id)

        session.undo()
        assertTrue(session.project.timeline.textTracks.flatMap { it.clips }.isEmpty())
        session.redo()
        assertEquals(afterBoth, session.project)
        // The reference survived: the clip with the pre-computed id exists.
        assertEquals(addedId, session.project.timeline.textTracks
            .flatMap { it.clips }.single().id)
    }
}
