package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-2 regression tests: every test here guards a defect found by the second full-codebase
 * review and fixed in this round.
 */
class Round2RegressionTest {

    private fun emptyProject() = EditorProject(
        metadata = app.clipforge.core.model.project.ProjectMetadata("p", "test", 0L, 0L),
    )

    private fun videoSource(id: String = "v1") = VideoSource(
        id = id, uri = "content://video/$id", displayName = id,
        durationUs = 10_000_000L, width = 1280, height = 720, fps = 30.0,
    )

    private fun audioSource(id: String = "a1") = AudioSource(
        id = id, uri = "content://audio/$id", displayName = id, durationUs = 8_000_000L,
    )

    // C1: undo must remove ONLY the added clip, never sibling clips of the same source (and drop
    // the source only when truly unused)

    @Test
    fun undoAddVideoKeepsFirstClipOfSameSource() {
        val base = emptyProject()
        val first = AddVideoClipCommand(videoSource()).execute(base)
        assertEquals(1, first.timeline.videoTracks.first().clips.size)

        // Add a second cut of the SAME source through a session so its undo
        // is exercised the way the editor uses it.
        val session = EditingSession(first)
        session.apply(AddVideoClipCommand(videoSource()))
        assertEquals(2, session.project.timeline.videoTracks.first().clips.size)
        session.undo()
        val afterUndo = session.project
        assertEquals(
            "undo of the second add must keep the first clip",
            1, afterUndo.timeline.videoTracks.first().clips.size,
        )
        assertNotNull(
            "the source is still used by the first clip — must not be dropped",
            afterUndo.mediaSources.videos.firstOrNull { it.id == "v1" },
        )
    }

    @Test
    fun undoAddAudioKeepsFirstClipOfSameSource() {
        val base = emptyProject()
        val session = EditingSession(base)
        session.apply(AddAudioClipCommand(audioSource()))
        session.apply(AddAudioClipCommand(audioSource(), timelineStartUs = 1_000_000L))
        assertEquals(2, session.project.timeline.audioTracks.first().clips.size)
        session.undo()
        assertEquals(1, session.project.timeline.audioTracks.first().clips.size)
        assertTrue(session.project.timeline.audioTracks.flatMap { it.clips }.all { it.id.isNotEmpty() })
    }

    @Test
    fun undoAddOverlayKeepsSiblingOverlayAndSource() {
        val base = emptyProject()
        val img = ImageSource(id = "img1", uri = "content://img/1", displayName = "img", width = 100, height = 100)
        val session = EditingSession(base)
        session.apply(AddOverlayClipCommand(img))
        session.apply(AddOverlayClipCommand(img, timelineStartUs = 2_000_000L))
        session.undo()
        assertEquals(1, session.project.timeline.overlayTracks.first().clips.size)
        assertNotNull(session.project.mediaSources.images.firstOrNull { it.id == "img1" })
    }

    // C2: undo must not discard an explicit user canvas choice

    @Test
    fun undoAddVideoDoesNotResetExplicitCanvas() {
        val base = emptyProject()
        // User explicitly sets the canvas BEFORE adding any clip.
        val withCanvas = SetCanvasSizeCommand(1280, 720).execute(base)
        val src = videoSource() // 1280x720 — same as the explicit canvas!
        val session = EditingSession(withCanvas)
        session.apply(AddVideoClipCommand(src))
        session.undo()
        assertEquals(
            "undo must keep the user's explicit canvas choice",
            1280, session.project.canvas.width,
        )
        assertEquals(720, session.project.canvas.height)
    }

    @Test
    fun undoAddVideoRestoresAutoSetCanvas() {
        val base = emptyProject()
        assertEquals(AddVideoClipCommand.DEFAULT_CANVAS_SENTINEL.width, base.canvas.width)
        val session = EditingSession(base)
        session.apply(AddVideoClipCommand(videoSource()))
        assertEquals(1280, session.project.canvas.width) // auto-set from source
        session.undo()
        assertEquals(
            "auto-set canvas returns to the sentinel on undo",
            AddVideoClipCommand.DEFAULT_CANVAS_SENTINEL.width, session.project.canvas.width,
        )
    }

    // C3: removing a clip must not orphan its effects/transitions

    @Test
    fun removeClipDropsOrphanedEffectInstance() {
        val base = emptyProject()
        val withClip = AddVideoClipCommand(videoSource()).execute(base)
        val clipId = withClip.timeline.videoTracks.first().clips.first().id
        val fx = EffectInstance(id = "fx1", typeId = "brightness")
        val withEffect = AddEffectCommand(fx, clipId).execute(withClip)
        assertEquals(1, withEffect.effects.size)

        val afterRemove = RemoveClipCommand(clipId).execute(withEffect)
        assertTrue(
            "effect of a removed clip must not stay in the project",
            afterRemove.effects.none { it.id == "fx1" },
        )
    }

    @Test
    fun removeClipKeepsEffectStillUsedByAnotherClip() {
        val base = emptyProject()
        val withA = AddVideoClipCommand(videoSource()).execute(base)
        val withB = AddVideoClipCommand(videoSource()).execute(withA)
        val ids = withB.timeline.videoTracks.first().clips.map { it.id }
        val fx = EffectInstance(id = "fx1", typeId = "brightness")
        // Attach the effect to the clip that will SURVIVE the removal.
        val withEffect = AddEffectCommand(fx, ids[1]).execute(withB)
        val afterRemove = RemoveClipCommand(ids[0]).execute(withEffect)
        assertTrue(
            "effect still referenced by the surviving clip must stay",
            afterRemove.effects.any { it.id == "fx1" },
        )
    }

    // C4: re-importing subtitles must not create colliding ids

    @Test
    fun doubleSubtitleImportHasNoIdCollisions() {
        val cues = listOf(
            app.clipforge.core.model.subtitles.SubtitleParser.Cue(0L, 2_000_000L, "one"),
            app.clipforge.core.model.subtitles.SubtitleParser.Cue(2_000_000L, 4_000_000L, "two"),
        )
        val base = emptyProject()
        val once = ImportSubtitlesCommand(cues).execute(base)
        val twice = ImportSubtitlesCommand(cues).execute(once)
        val ids = twice.timeline.subtitleTracks.first().clips.map { it.id }
        assertEquals(4, ids.size)
        assertEquals("subtitle clip ids must be unique across imports", 4, ids.toSet().size)
    }

    // C5: clearing a range must split EVERY full-range straddler

    @Test
    fun deleteRangeSplitsAllStraddlers() {
        // Build two OVERLAPPING clips that both span the entire range [2s, 4s).
        val src = videoSource()
        val base = emptyProject()
        val withA = AddVideoClipCommand(src, timelineStartUs = 0L).execute(base)
        val aId = withA.timeline.videoTracks.first().clips.first().id
        // Move A's window so a second clip can coexist, then add B over it.
        val withB = AddVideoClipCommand(src, timelineStartUs = 0L).execute(withA)
        val ids = withB.timeline.videoTracks.first().clips.map { it.id }
        assertEquals(2, ids.size)
        // Trim both to [0, 6s) then clear [2s, 4s) on track-1.
        val cleared = DeleteRangeOnTrackCommand("track-1", 2_000_000L, 4_000_000L).execute(withB)
        val clips = cleared.timeline.videoTracks.first().clips
        // Every surviving clip must be OUTSIDE the cleared range: none may
        // extend past 2s with data loss beyond the range.
        clips.forEach { c ->
            val end = c.timelineStartUs + c.durationOnTimelineUs
            assertTrue(
                "clip ${c.id} (${c.timelineStartUs}us..${end}us) must not straddle into the cleared range",
                end <= 2_000_000L || c.timelineStartUs >= 4_000_000L,
            )
        }
    }

    // C6: text edit must not renormalize a trimmed clip's window

    @Test
    fun updateTextKeepsTrimmedSourceWindow() {
        val base = emptyProject()
        val withText = AddTextClipCommand(text = "hi", timelineStartUs = 0L, durationUs = 5_000_000L).execute(base)
        val id = withText.timeline.textTracks.first().clips.first().id
        val trimmed = TrimClipCommand(id, 2_000_000L, 5_000_000L).execute(withText)
        val clipBefore = trimmed.timeline.textTracks.first().clips.first { it.id == id }
        assertEquals(2_000_000L, clipBefore.sourceInUs)
        assertEquals(5_000_000L, clipBefore.sourceOutUs)

        // Edit ONLY the text; the window must stay (2s, 5s).
        val edited = UpdateTextClipCommand(clipId = id, text = "hello").execute(trimmed)
        val clipAfter = edited.timeline.textTracks.first().clips.first { it.id == id }
        assertEquals("text edit must not reset the in-point", 2_000_000L, clipAfter.sourceInUs)
        assertEquals("text edit must not reset the out-point", 5_000_000L, clipAfter.sourceOutUs)
    }

    @Test
    fun updateTextUndoRestoresExactWindow() {
        val base = emptyProject()
        val withText = AddTextClipCommand(text = "hi", timelineStartUs = 0L, durationUs = 5_000_000L).execute(base)
        val id = withText.timeline.textTracks.first().clips.first().id
        val trimmed = TrimClipCommand(id, 2_000_000L, 5_000_000L).execute(withText)
        val cmd = UpdateTextClipCommand(clipId = id, text = "hello", durationUs = 1_000_000L)
        val edited = cmd.execute(trimmed)
        val undone = cmd.undo(edited)
        val clip = undone.timeline.textTracks.first().clips.first { it.id == id }
        assertEquals(2_000_000L, clip.sourceInUs)
        assertEquals(5_000_000L, clip.sourceOutUs)
        assertEquals("hi", clip.text)
    }

    // C7: trim bounds must never crash nor create invalid windows

    @Test
    fun trimWithNegativeOutPointDoesNotCrash() {
        val base = emptyProject()
        val withClip = AddVideoClipCommand(videoSource()).execute(base)
        val id = withClip.timeline.videoTracks.first().clips.first().id
        val result = TrimClipCommand(id, 0L, -5L).execute(withClip) // used to throw IllegalArgumentException
        val clip = result.timeline.videoTracks.first().clips.first()
        assertTrue(clip.sourceOutUs > clip.sourceInUs)
        assertTrue(clip.sourceInUs >= 0)
    }

    @Test
    fun trimOutPointClampedToSourceDuration() {
        val base = emptyProject()
        val src = videoSource() // 10s
        val withClip = AddVideoClipCommand(src).execute(base)
        val id = withClip.timeline.videoTracks.first().clips.first().id
        val result = TrimClipCommand(id, 0L, Long.MAX_VALUE).execute(withClip)
        val clip = result.timeline.videoTracks.first().clips.first()
        assertTrue("out-point must be clamped to the source duration", clip.sourceOutUs <= src.durationUs)
    }

    // C8: undo of a parameter set on an ABSENT key must remove it

    @Test
    fun undoOfAbsentParameterRemovesKey() {
        val base = emptyProject()
        val withClip = AddVideoClipCommand(videoSource()).execute(base)
        val clipId = withClip.timeline.videoTracks.first().clips.first().id
        val fx = EffectInstance(id = "fx1", typeId = "brightness", parameters = emptyMap())
        val withEffect = AddEffectCommand(fx, clipId).execute(withClip)

        val cmd = SetEffectParameterCommand("fx1", "amount", 0.7)
        val edited = cmd.execute(withEffect)
        assertEquals(0.7, edited.effects.first { it.id == "fx1" }.parameters["amount"]!!, 1e-9)

        val undone = cmd.undo(edited)
        assertNull(
            "undo must REMOVE a key that was absent before the edit",
            undone.effects.first { it.id == "fx1" }.parameters["amount"],
        )
    }

    @Test
    fun undoOfPresentParameterRestoresValue() {
        val base = emptyProject()
        val withClip = AddVideoClipCommand(videoSource()).execute(base)
        val clipId = withClip.timeline.videoTracks.first().clips.first().id
        val fx = EffectInstance(id = "fx1", typeId = "brightness", parameters = mapOf("amount" to 0.3))
        val withEffect = AddEffectCommand(fx, clipId).execute(withClip)

        val cmd = SetEffectParameterCommand("fx1", "amount", 0.9)
        val edited = cmd.execute(withEffect)
        val undone = cmd.undo(edited)
        assertEquals(0.3, undone.effects.first { it.id == "fx1" }.parameters["amount"]!!, 1e-9)
    }

    // D3-adjacent: coordinator state must survive a failing save

    @Test
    fun autosaveCoordinatorSurvivesFailingSave() {
        kotlinx.coroutines.runBlocking {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
            val coordinator = SessionAutosaveCoordinator(scope, 0L)
            coordinator.openSession("p1") { }
            coordinator.scheduleAutosave(save = { throw java.io.IOException("disk full") })
            // Give the (unconfined, zero-delay) task a chance to run its failure path.
            kotlinx.coroutines.delay(50)
            // The coordinator must not be wedged in SAVING: a failed save is retryable.
            assertTrue(coordinator.state != SessionAutosaveCoordinator.State.SAVING)
            // And a subsequent save must still be issued.
            val before = coordinator.savesIssued
            coordinator.saveNow { }
            assertEquals(before + 1, coordinator.savesIssued)
            scope.cancel()
        }
    }

    // C1 helper: verify redo restores the second clip

    @Test
    fun undoThenRedoAddVideoRoundTrips() {
        val base = emptyProject()
        val session = EditingSession(base)
        session.apply(AddVideoClipCommand(videoSource()))
        session.apply(AddVideoClipCommand(videoSource()))
        session.undo()
        assertEquals(1, session.project.timeline.videoTracks.first().clips.size)
        session.redo()
        assertEquals(2, session.project.timeline.videoTracks.first().clips.size)
        assertFalse(session.project.mediaSources.videos.isEmpty())
    }
}

private fun kotlinx.coroutines.CoroutineScope.cancel() {
    coroutineContext[kotlinx.coroutines.Job]?.cancel()
}
