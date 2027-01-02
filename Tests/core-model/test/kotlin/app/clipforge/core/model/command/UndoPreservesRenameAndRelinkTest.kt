package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP1: undoing a snapshot-style command must NEVER revert a rename (metadata) done through
 * replaceProjectPreservingHistory, nor a relink (current URI of a source id present in both
 * the snapshot and the current project). The timeline/effects/transitions/canvas of the
 * snapshot are restored.
 */
class UndoPreservesRenameAndRelinkTest {

    private val video = VideoSource(
        id = "v1", uri = "content://old", displayName = "v.mp4",
        durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
    )
    private val image = ImageSource(
        id = "img1", uri = "content://img-old", displayName = "i.jpg", width = 4, height = 4,
    )
    private val audio = AudioSource(
        id = "a1", uri = "content://a-old", displayName = "a.mp3", durationUs = 5_000_000L,
    )

    private fun project(vararg clips: VideoClip) = EditorProject(
        metadata = ProjectMetadata(
            projectId = "p1", name = "Original", createdAt = 1L, updatedAt = 1L,
        ),
        mediaSources = MediaSources(videos = listOf(video), images = listOf(image), audio = listOf(audio)),
        timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = clips.toList()))),
    )

    private fun clip(id: String, startUs: Long = 0L, durationUs: Long = 4_000_000L) =
        VideoClip(
            id = id, trackId = "track-1", sourceRef = video.id,
            sourceInUs = 0L, sourceOutUs = durationUs, timelineStartUs = startUs,
        )

    /** rename through the session path (the production rename() does exactly this). */
    private fun renamed(project: EditorProject, name: String) =
        project.copy(metadata = project.metadata.copy(name = name))

    @Test
    fun `split then rename then undo keeps new name`() {
        val session = EditingSession(project(clip("c1")))
        session.apply(SplitClipCommand("c1", 2_000_000L))
        val splitResult = session.project
        session.replaceProjectPreservingHistory(renamed(splitResult, "New Name"))
        val undone = session.undo()
        assertEquals("New Name", undone.metadata.name)
        // The split IS reverted: the original single clip is back.
        assertEquals(1, undone.timeline.videoTracks[0].clips.size)
        assertEquals("c1", undone.timeline.videoTracks[0].clips[0].id)
        // redo consistent
        val redone = session.redo()
        assertEquals("New Name", redone.metadata.name)
        assertEquals(2, redone.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun `remove clip then relink then undo keeps relinked uri`() {
        val session = EditingSession(project(clip("c1"), clip("c2", startUs = 4_000_000L)))
        session.apply(RemoveClipCommand("c2"))
        val relinked = RelinkSourceCommand(video.id, "content://new").execute(session.project)
        session.replaceProjectPreservingHistory(relinked)
        val undone = session.undo()
        assertEquals("content://new", undone.mediaSources.videos.first { it.id == video.id }.uri)
        // clip c2 restored, c1 untouched
        assertEquals(2, undone.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun `undo of remove clip keeps a relink of another source`() {
        val session = EditingSession(project(clip("c1"), clip("c2", startUs = 4_000_000L)))
        session.apply(RemoveClipCommand("c2"))
        val relinked = RelinkSourceCommand("a1", "content://a-new").execute(session.project)
        session.replaceProjectPreservingHistory(relinked)
        val undone = session.undo()
        assertEquals("content://a-new", undone.mediaSources.audio.first { it.id == "a1" }.uri)
    }

    @Test
    fun `freeze frame undo removes only its own source`() {
        val otherImage = image.copy(id = "img2", uri = "content://img2-new")
        val session = EditingSession(
            project(clip("c1")).copy(
                mediaSources = MediaSources(
                    videos = listOf(video), images = listOf(image, otherImage), audio = listOf(audio),
                ),
            ),
        )
        session.apply(FreezeFrameCommand("c1", 1_000_000L, image.copy(id = "img-freeze", uri = "content://freeze")))
        assertEquals(3, session.project.timeline.videoTracks[0].clips.size)
        // Relink the OTHER image AFTER the freeze (current entry must win on undo).
        val relinked = RelinkSourceCommand("img2", "content://img2-latest").execute(session.project)
        session.replaceProjectPreservingHistory(relinked)
        val undone = session.undo()
        // The freeze's own image source is gone (undo removes only it)...
        assertTrue(undone.mediaSources.images.none { it.id == "img-freeze" })
        // ...the other image keeps the CURRENT (relinked) uri.
        assertEquals("content://img2-latest", undone.mediaSources.images.first { it.id == "img2" }.uri)
        // timeline: split + image clip reverted to the single original clip
        assertEquals(1, undone.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun `restored SnapshotCommand undo keeps relink and rename after simulated restart`() {
        val session = EditingSession(project(clip("c1")))
        session.apply(SplitClipCommand("c1", 2_000_000L))
        val states = session.undoSnapshot().states
        // Simulated restart: new session from the PERSISTED state, history rebuilt from snapshots.
        val restarted = EditingSession(states.last())
        restarted.restoreUndoStack(states)
        // After restart the user renames AND relinks, outside history.
        val current = RelinkSourceCommand(video.id, "content://new")
            .execute(restarted.project.copy(metadata = restarted.project.metadata.copy(name = "Renamed")))
        restarted.replaceProjectPreservingHistory(current)
        val undone = restarted.undo()
        assertEquals("Renamed", undone.metadata.name)
        assertEquals("content://new", undone.mediaSources.videos.first { it.id == video.id }.uri)
        assertEquals(1, undone.timeline.videoTracks[0].clips.size)
    }

    /** Every snapshot-style command found in the audit: rename + relink between execute and undo.
     *
     * Per-case PROJECTS (review: the old fixed two-clip-on-track-1 setup made
     * RemoveTrackCommand("track-1") a REFUSED no-op — non-empty tracks never snapshot —
     * so that case never exercised snapshot undo at all; MoveClipToTrackCommand likewise
     * targeted a nonexistent track-2). Cases needing a special timeline supply one. */
    @Test
    fun `parameterized every snapshot command preserves rename and relink`() {
        // SnapshotCommand is intentionally NOT listed: its before/after are deliberate full
        // states (test-only command); production's persisted path uses the structural
        // restore rule — covered by the simulated-restart test above.
        fun standardProject() = project(clip("c1", durationUs = 4_000_000L), clip("c2", startUs = 4_000_000L))
        // Clips on track-main + an EMPTY track-1: RemoveTrackCommand("track-1") now really
        // removes a track (and really snapshots).
        fun projectWithEmptyTrack1() = standardProject().copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-main",
                        clips = listOf(
                            clip("c1").copy(trackId = "track-main"),
                            clip("c2", startUs = 4_000_000L).copy(trackId = "track-main"),
                        ),
                    ),
                    VideoTrack(id = "track-1", clips = emptyList()),
                ),
            ),
        )
        // Standard timeline + a SECOND video track: MoveClipToTrackCommand targets a track
        // that exists (the old "track-2" did not — the command returned early).
        fun projectWithSecondTrack() = standardProject().copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", clips = listOf(clip("c1"), clip("c2", startUs = 4_000_000L))),
                    VideoTrack(id = "track-2", clips = emptyList()),
                ),
            ),
        )
        data class Case(
            val name: String,
            val project: EditorProject,
            val mutate: (EditingSession) -> Unit,
        )
        val snapshotCommands = listOf(
            Case("RemoveClipCommand", standardProject()) { s -> s.apply(RemoveClipCommand("c1")) },
            Case("SetVideoClipExtraCommand", standardProject()) { s -> s.apply(SetVideoClipExtraCommand("c1", "blendMode", null)) },
            Case("DetachAudioCommand", standardProject()) { s -> s.apply(DetachAudioCommand("c1")) },
            Case("ImportSubtitlesCommand", standardProject()) { s -> s.apply(ImportSubtitlesCommand(cues = emptyList())) },
            Case("ApplyStyleToAllSubtitlesCommand", standardProject()) { s -> s.apply(ApplyStyleToAllSubtitlesCommand(style = app.clipforge.core.model.project.TextStyle())) },
            Case("RemoveTrackCommand", projectWithEmptyTrack1()) { s ->
                // A track can only be removed when EMPTY — the clips sit on track-main in
                // this case's project, so the removal (and its snapshot) actually happens.
                s.apply(RemoveTrackCommand("track-1"))
            },
            Case("ShiftClipsRightCommand", standardProject()) { s -> s.apply(ShiftClipsRightCommand(0L, 1_000_000L)) },
            Case("DeleteRangeOnTrackCommand", standardProject()) { s -> s.apply(DeleteRangeOnTrackCommand("track-1", 0L, 1_000_000L)) },
            Case("SlipClipCommand", standardProject()) { s -> s.apply(SlipClipCommand("c1", 1_000_000L)) },
            Case("SlideClipCommand", standardProject()) { s -> s.apply(SlideClipCommand("c1", 1_000_000L)) },
            Case("MoveClipToTrackCommand", projectWithSecondTrack()) { s -> s.apply(MoveClipToTrackCommand("c1", "track-2")) },
            Case("SplitClipCommand", standardProject()) { s -> s.apply(SplitClipCommand("c1", 2_000_000L)) },
            Case("RippleDeleteClipCommand", standardProject()) { s -> s.apply(RippleDeleteClipCommand("c1")) },
            Case("RemoveEffectCommand", standardProject()) { s -> s.apply(RemoveEffectCommand("e1", "c1")) },
            Case("ReorderEffectCommand", standardProject()) { s -> s.apply(ReorderEffectCommand("e1", "c1", up = true)) },
            Case("CloseGapCommand", standardProject()) { s -> s.apply(CloseGapCommand("track-1", referenceUs = 0L)) },
        )
        val failures = mutableListOf<String>()
        for (case in snapshotCommands) {
            // TWO clips: removing c1 keeps its source referenced by c2, so the source has a
            // CURRENT entry whose relink must survive undo.
            val session = EditingSession(case.project)
            try {
                case.mutate(session)
                val mutated = RelinkSourceCommand(video.id, "content://new")
                    .execute(session.project.copy(metadata = session.project.metadata.copy(name = "Renamed")))
                session.replaceProjectPreservingHistory(mutated)
                val undone = session.undo()
                if (undone.metadata.name != "Renamed") failures += "${case.name}: name reverted to '${undone.metadata.name}'"
                val uri = undone.mediaSources.videos.firstOrNull { it.id == video.id }?.uri
                if (uri != "content://new") failures += "${case.name}: uri reverted to '$uri'"
            } catch (e: Exception) {
                failures += "${case.name}: threw ${e.javaClass.simpleName}: ${e.message}"
            }
        }
        assertTrue("Snapshot commands that revert rename/relink: $failures", failures.isEmpty())
    }

    /** Commands that own metadata/sources keep their OWN undo semantics. */
    @Test
    fun `commands owning metadata and sources keep their semantics`() {
        // RenameProjectCommand: undo restores the previous name.
        val session = EditingSession(project(clip("c1")))
        session.apply(RenameProjectCommand("Renamed"))
        assertEquals("Renamed", session.project.metadata.name)
        assertEquals("Original", session.undo().metadata.name)
        // RelinkSourceCommand: undo restores the previous uri.
        val session2 = EditingSession(project(clip("c1")))
        session2.apply(RelinkSourceCommand(video.id, "content://new"))
        assertEquals("content://new", session2.project.mediaSources.videos[0].uri)
        assertEquals("content://old", session2.undo().mediaSources.videos[0].uri)
        // AddVideoClipCommand: undo removes only the added clip/source.
        val session3 = EditingSession(project(clip("c1")))
        val other = video.copy(id = "v2", uri = "content://v2")
        session3.apply(AddVideoClipCommand(source = other, trackId = "track-1", timelineStartUs = 9_000_000L))
        val relinked = RelinkSourceCommand(video.id, "content://new").execute(session3.project)
        session3.replaceProjectPreservingHistory(relinked)
        val undone = session3.undo()
        assertTrue(undone.mediaSources.videos.none { it.id == "v2" })
        assertEquals("content://new", undone.mediaSources.videos.first { it.id == "v1" }.uri)
        assertEquals(1, undone.timeline.videoTracks[0].clips.size)
    }
}
