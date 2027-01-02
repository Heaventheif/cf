package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TrackLockGate: the pure spec §8 gate extracted from EditorViewModel —
 * clip-mutating commands on a LOCKED or HIDDEN track are blocked, everything else runs freely.
 */
class TrackLockGateTest {

    private val clipA = VideoClip(
        id = "a", trackId = "track-1", sourceRef = "src-1",
        sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
    )

    private fun projectWith(
        locked: Boolean = false,
        hidden: Boolean = false,
        clips: List<VideoClip> = listOf(clipA),
    ) = TestProjects.sampleProject().copy(
        timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "track-1", clips = clips, locked = locked, hidden = hidden),
            ),
        ),
    )

    // Core semantics: locked blocks, unlocked+unhidden does not

    @Test
    fun `locked track blocks a clip edit`() {
        val project = projectWith(locked = true)
        assertTrue(TrackLockGate.isBlocked(MoveClipCommand("a", 1_000L), project))
        assertTrue(TrackLockGate.isBlocked(TrimClipCommand("a", 0L, 9_000_000L), project))
        assertTrue(TrackLockGate.isBlocked(SplitClipCommand("a", 1_000_000L), project))
        assertTrue(TrackLockGate.isBlocked(RippleDeleteClipCommand("a"), project))
        assertTrue(TrackLockGate.isBlocked(SetClipSpeedCommand("a", 2.0), project))
    }

    @Test
    fun `unlocked and unhidden track allows clip edits`() {
        val project = projectWith(locked = false, hidden = false)
        assertFalse(TrackLockGate.isBlocked(MoveClipCommand("a", 1_000L), project))
        assertFalse(TrackLockGate.isBlocked(RemoveClipCommand("a"), project))
    }

    @Test
    fun `hidden but unlocked track still blocks clip edits`() {
        // The gate refuses locked OR hidden tracks (hidden lanes skip preview
        // AND export, so edits on them are refused with the same error).
        val project = projectWith(hidden = true)
        assertTrue(TrackLockGate.isBlocked(MoveClipCommand("a", 1_000L), project))
        assertTrue(TrackLockGate.trackBlocksClipEdits(
            project.timeline.videoTracks.first().copy(locked = false, hidden = true)
        ))
        assertFalse(TrackLockGate.trackBlocksClipEdits(
            project.timeline.videoTracks.first().copy(locked = false, hidden = false)
        ))
    }

    // No session / unknown targets never block

    @Test
    fun `null project never blocks`() {
        assertFalse(TrackLockGate.isBlocked(MoveClipCommand("a", 1_000L), null))
    }

    @Test
    fun `unknown clip id is not blocked`() {
        val project = projectWith(locked = true)
        assertFalse(TrackLockGate.isBlocked(MoveClipCommand("nope", 1_000L), project))
    }

    @Test
    fun `clip whose track is missing from the timeline is not blocked`() {
        val orphan = VideoClip(
            id = "orphan", trackId = "missing-track", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 1_000_000L, timelineStartUs = 0L,
        )
        val project = projectWith(locked = true, clips = listOf(clipA, orphan))
        assertFalse(TrackLockGate.isBlocked(MoveClipCommand("orphan", 1_000L), project))
    }

    // Track / canvas / project commands pass freely

    @Test
    fun `track management commands pass freely even on locked tracks`() {
        val project = projectWith(locked = true)
        assertFalse(TrackLockGate.isBlocked(SetTrackFlagsCommand("track-1", locked = false), project))
        assertFalse(TrackLockGate.isBlocked(AddTrackCommand("overlay", "Logo"), project))
        assertFalse(TrackLockGate.isBlocked(
            SetCanvasCommand(app.clipforge.core.model.project.Canvas.AspectRatio.R1_1), project,
        ))
    }

    // Effect-id commands resolve the OWNING clip through effectIds

    @Test
    fun `effect parameter command on a locked clip is blocked`() {
        val clipWithFx = clipA.copy(effectIds = listOf("fx-1"))
        val project = projectWith(locked = true, clips = listOf(clipWithFx))
        val kf = app.clipforge.core.model.project.Keyframe(
            app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY, 0L, 0.5,
        )
        assertTrue(TrackLockGate.isBlocked(SetEffectParameterCommand("fx-1", "intensity", 0.5), project))
        assertTrue(TrackLockGate.isBlocked(SetEffectEnabledCommand("fx-1", false), project))
        assertTrue(TrackLockGate.isBlocked(AddEffectKeyframeCommand("fx-1", kf), project))
        assertTrue(TrackLockGate.isBlocked(RemoveEffectKeyframeCommand("fx-1", 0L), project))
    }

    @Test
    fun `effect command whose effect belongs to nobody is not blocked`() {
        val project = projectWith(locked = true)
        assertFalse(TrackLockGate.isBlocked(SetEffectParameterCommand("fx-unknown", "intensity", 0.5), project))
    }

    @Test
    fun `effect command on an unlocked clip is not blocked`() {
        val clipWithFx = clipA.copy(effectIds = listOf("fx-1"))
        val project = projectWith(locked = false, clips = listOf(clipWithFx))
        assertFalse(TrackLockGate.isBlocked(SetEffectParameterCommand("fx-1", "intensity", 0.5), project))
    }

    // Composites check every child (depth 1)

    @Test
    fun `composite is blocked when any child is blocked`() {
        val locked = projectWith(locked = true)
        val composite = CompositeCommand(
            "insert at playhead",
            listOf(MoveClipCommand("a", 0L), RemoveClipCommand("a")),
        )
        assertTrue(TrackLockGate.isBlocked(composite, locked))
    }

    @Test
    fun `composite of free children is not blocked`() {
        val free = projectWith(locked = false)
        val composite = CompositeCommand(
            "insert at playhead",
            listOf(MoveClipCommand("a", 0L), RemoveClipCommand("a")),
        )
        assertFalse(TrackLockGate.isBlocked(composite, free))
    }

    // Other track kinds + clip kinds follow the same rule

    @Test
    fun `locked subtitle track blocks a text-cue edit`() {
        val cue = TextClip(
            id = "cue-1", trackId = "sub-1", sourceRef = null,
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, text = "hi",
        )
        val project = TestProjects.sampleProject().copy(
            timeline = Timeline(
                subtitleTracks = listOf(SubtitleTrack(id = "sub-1", clips = listOf(cue), locked = true)),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(UpdateTextClipCommand("cue-1", text = "changed"), project))
    }

    @Test
    fun `locked audio track blocks volume and fade edits`() {
        val audioClip = AudioClip(
            id = "au-1", trackId = "audio-1", sourceRef = "asrc-1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
        )
        val project = TestProjects.sampleProject().copy(
            timeline = Timeline(
                audioTracks = listOf(AudioTrack(id = "audio-1", clips = listOf(audioClip), locked = true)),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(SetVolumeCommand("au-1", 0.5), project))
        assertTrue(TrackLockGate.isBlocked(SetFadeCommand("au-1", 100L, 100L), project))
        assertTrue(TrackLockGate.isBlocked(
            SetVolumeKeyframesCommand("au-1", listOf(
                app.clipforge.core.model.project.Keyframe(
                    app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME, 0L, 0.5,
                ),
            )),
            project,
        ))
    }

    @Test
    fun `detach audio command targets the video clip id`() {
        val project = projectWith(locked = true)
        assertTrue(TrackLockGate.isBlocked(DetachAudioCommand("a"), project))
    }

    // Sanity: effects list on the project is irrelevant to the gate

    @Test
    fun `gate only reads clips and tracks, not the effects registry`() {
        val project = projectWith(locked = false).copy(
            effects = listOf(EffectInstance(id = "fx-1", typeId = "effect.blur")),
        )
        assertFalse(TrackLockGate.isBlocked(SetEffectParameterCommand("fx-1", "intensity", 0.5), project))
    }

    // ───────────── Round 2: track-level & indirect commands are now gated ─────────────
    //
    // Each newly covered command: LOCKED target → blocked, UNLOCKED → allowed.

    private fun audioProject(locked: Boolean) = TestProjects.sampleProject().copy(
        timeline = Timeline(
            audioTracks = listOf(AudioTrack(id = "audio-1", locked = locked)),
        ),
    )

    @Test
    fun `mute track command is blocked on a locked audio track and allowed when unlocked`() {
        assertTrue(TrackLockGate.isBlocked(MuteTrackCommand("audio-1"), audioProject(locked = true)))
        assertFalse(TrackLockGate.isBlocked(MuteTrackCommand("audio-1"), audioProject(locked = false)))
    }

    @Test
    fun `delete range on track is blocked on a locked track and allowed when unlocked`() {
        assertTrue(TrackLockGate.isBlocked(
            DeleteRangeOnTrackCommand("track-1", 0L, 1_000L), projectWith(locked = true),
        ))
        assertFalse(TrackLockGate.isBlocked(
            DeleteRangeOnTrackCommand("track-1", 0L, 1_000L), projectWith(locked = false),
        ))
    }

    @Test
    fun `add video clip is blocked on a locked target track and allowed when unlocked`() {
        val source = app.clipforge.core.model.project.VideoSource(
            id = "v", uri = "u", displayName = "v.mp4", durationUs = 1_000L, width = 2, height = 2, fps = 30.0,
        )
        assertTrue(TrackLockGate.isBlocked(AddVideoClipCommand(source, trackId = "track-1"), projectWith(locked = true)))
        assertFalse(TrackLockGate.isBlocked(AddVideoClipCommand(source, trackId = "track-1"), projectWith(locked = false)))
    }

    @Test
    fun `add image clip is blocked on a locked target track and allowed when unlocked`() {
        val img = app.clipforge.core.model.project.ImageSource(
            id = "i", uri = "u", displayName = "i.jpg", width = 2, height = 2,
        )
        assertTrue(TrackLockGate.isBlocked(AddImageClipCommand(img, trackId = "track-1"), projectWith(locked = true)))
        assertFalse(TrackLockGate.isBlocked(AddImageClipCommand(img, trackId = "track-1"), projectWith(locked = false)))
    }

    @Test
    fun `add audio clip is blocked on a locked target track and allowed when unlocked`() {
        val src = app.clipforge.core.model.project.AudioSource(
            id = "a", uri = "u", displayName = "a.mp3", durationUs = 1_000L,
        )
        assertTrue(TrackLockGate.isBlocked(AddAudioClipCommand(src, trackId = "audio-1"), audioProject(locked = true)))
        assertFalse(TrackLockGate.isBlocked(AddAudioClipCommand(src, trackId = "audio-1"), audioProject(locked = false)))
    }

    @Test
    fun `add overlay clip is blocked on a locked overlay track and allowed when unlocked`() {
        val img = app.clipforge.core.model.project.ImageSource(
            id = "i", uri = "u", displayName = "i.jpg", width = 2, height = 2,
        )
        val overlayProject = TestProjects.sampleProject().copy(
            timeline = Timeline(
                overlayTracks = listOf(app.clipforge.core.model.project.OverlayTrack(id = "overlay-1", locked = true)),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(AddOverlayClipCommand(img, trackId = "overlay-1"), overlayProject))
        val unlocked = overlayProject.copy(
            timeline = overlayProject.timeline.copy(
                overlayTracks = listOf(app.clipforge.core.model.project.OverlayTrack(id = "overlay-1")),
            ),
        )
        assertFalse(TrackLockGate.isBlocked(AddOverlayClipCommand(img, trackId = "overlay-1"), unlocked))
    }

    @Test
    fun `add text clip is blocked on a locked text track and allowed when unlocked`() {
        val cmd = AddTextClipCommand("hello", trackId = "text-1", timelineStartUs = 0L)
        val locked = TestProjects.sampleProject().copy(
            timeline = Timeline(
                textTracks = listOf(app.clipforge.core.model.project.TextTrack(id = "text-1", locked = true)),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(cmd, locked))
        val unlocked = locked.copy(
            timeline = locked.timeline.copy(
                textTracks = listOf(app.clipforge.core.model.project.TextTrack(id = "text-1")),
            ),
        )
        assertFalse(TrackLockGate.isBlocked(cmd, unlocked))
    }

    @Test
    fun `import subtitles is blocked on a locked subtitle track and allowed when unlocked`() {
        val cue = app.clipforge.core.model.subtitles.SubtitleParser.Cue(0L, 1_000L, "hi")
        val cmd = ImportSubtitlesCommand(listOf(cue), trackId = "sub-1")
        val locked = TestProjects.sampleProject().copy(
            timeline = Timeline(
                subtitleTracks = listOf(SubtitleTrack(id = "sub-1", locked = true)),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(cmd, locked))
        val unlocked = locked.copy(
            timeline = locked.timeline.copy(
                subtitleTracks = listOf(SubtitleTrack(id = "sub-1")),
            ),
        )
        assertFalse(TrackLockGate.isBlocked(cmd, unlocked))
    }

    @Test
    fun `apply style to all subtitles is blocked when ANY subtitle track is locked`() {
        val cmd = ApplyStyleToAllSubtitlesCommand(app.clipforge.core.model.project.TextStyle())
        val withLockedLane = TestProjects.sampleProject().copy(
            timeline = Timeline(
                subtitleTracks = listOf(
                    SubtitleTrack(id = "sub-1"),
                    SubtitleTrack(id = "sub-2", locked = true),
                ),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(cmd, withLockedLane))
        val allUnlocked = withLockedLane.copy(
            timeline = withLockedLane.timeline.copy(
                subtitleTracks = listOf(SubtitleTrack(id = "sub-1"), SubtitleTrack(id = "sub-2")),
            ),
        )
        assertFalse(TrackLockGate.isBlocked(cmd, allUnlocked))
    }

    @Test
    fun `set transition duration is blocked when the owning clip's track is locked`() {
        // The command carries only the transition id: the gate resolves the OWNING clip
        // through transitionInId/transitionOutId and gates on that clip's track.
        val withTransition = clipA.copy(transitionOutId = "tr-1")
        val project = projectWith(locked = true, clips = listOf(withTransition)).copy(
            transitions = listOf(
                app.clipforge.core.model.project.TransitionInstance(id = "tr-1", typeId = "transition.fade"),
            ),
        )
        assertTrue(TrackLockGate.isBlocked(SetTransitionDurationCommand("tr-1", 500_000L), project))

        val unlocked = projectWith(locked = false, clips = listOf(withTransition)).copy(
            transitions = listOf(
                app.clipforge.core.model.project.TransitionInstance(id = "tr-1", typeId = "transition.fade"),
            ),
        )
        assertFalse(TrackLockGate.isBlocked(SetTransitionDurationCommand("tr-1", 500_000L), unlocked))
    }

    @Test
    fun `set transition duration for an unknown record is not blocked`() {
        // Nothing references the id: no owning clip, no track, no block (the free default).
        assertFalse(TrackLockGate.isBlocked(
            SetTransitionDurationCommand("tr-unknown", 500_000L), projectWith(locked = true),
        ))
    }

    @Test
    fun `add track command stays free - it targets no existing lane`() {
        // AddTrackCommand creates a NEW lane; the lock test above pins the other Add* family.
        assertFalse(TrackLockGate.isBlocked(AddTrackCommand("overlay", "Logo"), projectWith(locked = true)))
    }
}
