package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3.12: re-entrant flushForStop — `onStop()` immediately followed by `onCleared()` must
 * produce ONE save, never two concurrent ones.
 */
class FlushForStopReentrancyTest {

    private fun newCoordinator() = SessionAutosaveCoordinator(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        defaultDebounceMs = 0L,
    )

    private fun projectWithPendingWork(coordinator: SessionAutosaveCoordinator) {
        runBlocking {
            coordinator.openSession("p1") { }
        }
        // LONG debounce: the pending work is still PENDING (not yet SAVING) when the
        // flushForStop calls below race each other — exactly the onStop/onCleared overlap.
        coordinator.scheduleAutosave(debounceMs = 60_000L) { }
    }

    @Test
    fun `second flushForStop while one is in flight joins it - exactly ONE save`() = runBlocking {
        val coordinator = newCoordinator()
        projectWithPendingWork(coordinator)

        val saves = java.util.concurrent.atomic.AtomicInteger(0)
        val firstSaveEntered = CompletableDeferred<Unit>()
        val releaseFirstSave = CompletableDeferred<Unit>()
        val gated: suspend (String) -> Unit = { _ ->
            saves.incrementAndGet()
            if (saves.get() == 1) firstSaveEntered.complete(Unit)
            releaseFirstSave.await()   // hold the in-flight save open
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = scope.launch { coordinator.flushForStop(save = gated) }
        withTimeout(2000) { firstSaveEntered.await() }   // flush #1 is INSIDE save()

        // The re-entrant second call (onCleared racing onStop): must JOIN the in-flight
        // flush — it BLOCKS until the first completes, and no SECOND save ever starts.
        val second = scope.launch { coordinator.flushForStop(save = gated) }
        kotlinx.coroutines.delay(100)   // let the second reach the join
        assertEquals(1, saves.get())     // still exactly one save in flight
        releaseFirstSave.complete(Unit)
        first.join()
        second.join()   // the joined call returns AFTER the shared flush completed

        assertEquals(1, saves.get())    // ONE save for the whole onStop+onCleared pair
        scope.cancel()
    }

    @Test
    fun `sequential flushForStop calls after the first completed run their own save`() = runBlocking {
        val coordinator = newCoordinator()
        projectWithPendingWork(coordinator)

        val saves = java.util.concurrent.atomic.AtomicInteger(0)
        val save: suspend (String) -> Unit = { _ -> saves.incrementAndGet() }

        withTimeout(1000) { coordinator.flushForStop(save = save) }
        // Not pending anymore (SAVED): a second flush is a no-op, no extra save.
        withTimeout(1000) { coordinator.flushForStop(save = save) }
        assertEquals(1, saves.get())
    }

    @Test
    fun `a joined flush reports the failure state once the in-flight flush exhausts retries`() = runBlocking {
        val coordinator = newCoordinator()
        projectWithPendingWork(coordinator)

        var attempts = 0
        val fail: suspend (String) -> Unit = { _ ->
            attempts++
            throw java.io.IOException("disk full")
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = scope.launch {
            coordinator.flushForStop(maxRetries = 2, backoffStepMs = 10L, save = fail)
        }
        // The re-entrant join lands while the first is between retries.
        withTimeout(2000) { coordinator.flushForStop(maxRetries = 2, backoffStepMs = 10L, save = fail) }
        first.join()

        // Retries counted ONCE for the pair (the join never re-ran them).
        assertEquals(2, attempts)
        assertEquals(SessionAutosaveCoordinator.State.ERROR, coordinator.state)
        scope.cancel()
    }
}

/**
 * P3.12: lane order preservation — AddTextClip/AddSubtitleCue/DetachAudio update tracks
 * IN PLACE; a NEW track appends; existing lanes keep their index.
 */
class InPlaceTrackUpdateTest {

    private fun base(): EditorProject {
        val text = TextClip(id = "t1", trackId = "text-1", sourceOutUs = 1_000_000L, text = "one")
        val video = VideoClip(
            id = "v1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L,
        )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = app.clipforge.core.model.project.MediaSources(
                videos = listOf(
                    VideoSource(
                        id = "src-1", uri = "content://media/1", displayName = "v1.mp4",
                        durationUs = 8_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
                    ),
                ),
            ),
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(video))),
                textTracks = listOf(
                    TextTrack(id = "text-1", clips = listOf(text)),
                    TextTrack(id = "text-2"),   // a LATER lane exists — order must not shuffle
                ),
                audioTracks = listOf(
                    AudioTrack(id = "music"),
                    AudioTrack(id = "voice"),
                ),
                subtitleTracks = listOf(SubtitleTrack(id = "subtitle-1")),
            ),
        )
    }

    @Test
    fun `adding a text clip keeps the existing lanes in order`() {
        val session = EditingSession(base())
        session.apply(
            AddTextClipCommand(text = "two", trackId = "text-1", timelineStartUs = 5_000_000L),
        )
        val ids = session.project.timeline.textTracks.map { it.id }
        assertEquals(listOf("text-1", "text-2"), ids)   // text-2 stays SECOND
    }

    @Test
    fun `adding a text clip to a NEW track appends it after existing lanes`() {
        val session = EditingSession(base())
        session.apply(
            AddTextClipCommand(text = "new", trackId = "text-9", timelineStartUs = 0L),
        )
        val ids = session.project.timeline.textTracks.map { it.id }
        assertEquals(listOf("text-1", "text-2", "text-9"), ids)
    }

    @Test
    fun `adding a subtitle cue to a NEW track appends it`() {
        val session = EditingSession(base())
        session.apply(
            AddSubtitleCueCommand(text = "hi", timelineStartUs = 0L, trackId = "subtitle-2"),
        )
        val ids = session.project.timeline.subtitleTracks.map { it.id }
        assertEquals(listOf("subtitle-1", "subtitle-2"), ids)
        assertTrue(
            session.project.timeline.subtitleTracks.any { it.clips.isNotEmpty() },
        )
    }

    @Test
    fun `detachAudio appends the detached track after existing audio lanes and keeps their order`() {
        val session = EditingSession(base())
        session.apply(DetachAudioCommand("v1"))
        val ids = session.project.timeline.audioTracks.map { it.id }
        // music, voice keep their positions; the detached lane appends LAST.
        assertEquals(listOf("music", "voice", DetachAudioCommand.DETACHED_TRACK_ID), ids)
    }

    @Test
    fun `a second detach updates the detached lane in place - order never changes`() {
        val session = EditingSession(base())
        // Two video clips on track-1 → two detaches.
        session.apply(addSecondClipCommand())
        session.apply(DetachAudioCommand("v1"))
        val orderAfterFirst = session.project.timeline.audioTracks.map { it.id }
        // The second clip's id is GENERATED (clip-src-2-<stamp>) — resolve it from the track.
        val v2Id = session.project.timeline.videoTracks
            .flatMap { it.clips }.single { it.id != "v1" }.id
        session.apply(DetachAudioCommand(v2Id))
        assertEquals(orderAfterFirst, session.project.timeline.audioTracks.map { it.id })
        // Two clips on the detached lane, sorted by timeline position.
        val detached = session.project.timeline.audioTracks.last()
        assertEquals(2, detached.clips.size)
        assertTrue(detached.clips.map { it.timelineStartUs } == detached.clips.map { it.timelineStartUs }.sorted())
    }

    /** Adds a second video clip beside v1 via the REAL command (v2 on track-1). */
    private fun addSecondClipCommand(): EditingCommand =
        AddVideoClipCommand(
            source = VideoSource(
                id = "src-2", uri = "content://media/2", displayName = "v2.mp4",
                durationUs = 8_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
            ),
            trackId = "track-1",
            timelineStartUs = 1_000_000L,
        )
}
