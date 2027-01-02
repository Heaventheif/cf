package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEFECT #1 regression (reported in review): InsertAtPlayheadCommand carries only a trackId (no
 * clip id), so TrackLockGate.isBlocked never matched it — an "insert" onto a LOCKED or HIDDEN
 * target track slipped past the gate and split/shifted/added clips there anyway.
 */
class InsertPlacementTrackLockTest {

    private fun project(trackLocked: Boolean = false, trackHidden: Boolean = false): EditorProject {
        val base = TestProjects.sampleProject()
        val straddler = VideoClip(
            id = "c1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
        )
        return base.copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", clips = listOf(straddler), locked = trackLocked, hidden = trackHidden),
                ),
            ),
        )
    }

    private fun insertCommand() = InsertAtPlayheadCommand(
        trackId = "track-1",
        startUs = 5_000_000L,
        newClipDurationUs = 4_000_000L,
        add = AddVideoClipCommand(
            source = VideoSource(
                id = "src-new", uri = "u", displayName = "n", durationUs = 4_000_000L,
                width = 2, height = 2, fps = 30.0,
            ),
            timelineStartUs = 5_000_000L,
        ),
    )

    @Test
    fun gateBlocksInsertOnLockedTrack() {
        val p = project(trackLocked = true)
        assertTrue(TrackLockGate.isBlocked(insertCommand(), p))
    }

    @Test
    fun gateBlocksInsertOnHiddenTrack() {
        val p = project(trackHidden = true)
        assertTrue(TrackLockGate.isBlocked(insertCommand(), p))
    }

    @Test
    fun gateAllowsInsertOnUnprotectedTrack() {
        val p = project()
        assertFalse(TrackLockGate.isBlocked(insertCommand(), p))
    }

    @Test
    fun gateBlocksInsertWrappedInComposite() {
        val p = project(trackLocked = true)
        val composite = CompositeCommand("insert flow", listOf(insertCommand()))
        assertTrue(TrackLockGate.isBlocked(composite, p))
    }

    @Test
    fun commandRefusedOnLockedTrack_projectUnchanged() {
        // The gate refusing is the ViewModel's contract ("error shown, nothing runs"); the
        // belt-and-braces command-side check mirrors CloseGapCommand: a locked target track
        // means the insert is a no-op.
        val p = project(trackLocked = true)
        val out = insertCommand().execute(p)
        assertEquals(p, out)
    }

    @Test
    fun commandRefusedOnHiddenTrack_projectUnchanged() {
        val p = project(trackHidden = true)
        val out = insertCommand().execute(p)
        assertEquals(p, out)
    }

    @Test
    fun audioInsertOnOtherTrackStillNeedsItsTrackFree() {
        // Same gate coverage for the audio-insert shape: locked audio-1 blocks it.
        val base = TestProjects.sampleProject()
        val p = base.copy(
            timeline = Timeline(
                audioTracks = listOf(
                    app.clipforge.core.model.project.AudioTrack(
                        id = "audio-1", clips = emptyList(), locked = true,
                    ),
                ),
            ),
        )
        val audioInsert = InsertAtPlayheadCommand(
            trackId = "audio-1", startUs = 1_000_000L, newClipDurationUs = 2_000_000L,
            add = AddAudioClipCommand(
                source = AudioSource(id = "asrc", uri = "u", displayName = "a", durationUs = 2_000_000L),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(audioInsert, p))
    }
}
