package app.clipforge.media.preview

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.AndroidJUnit4
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.SampleMedia
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * INSTRUMENTED tests of the real preview engine ([GlPreviewController]) on a device: EGL
 * window → async MediaCodec → master clock → AudioTrack → vsync loop.
 */
@RunWith(AndroidJUnit4::class)
class GlPreviewControllerInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var controller: GlPreviewController
    private lateinit var texture: SurfaceTexture
    private lateinit var surface: Surface
    private val files = mutableListOf<File>()

    @Before fun setUp() {
        controller = GlPreviewController(context)
        texture = SurfaceTexture(0).also { it.setDefaultBufferSize(320, 180) }
        surface = Surface(texture)
    }

    @After fun tearDown() {
        runCatching { controller.release() }
        runCatching { surface.release() }
        runCatching { texture.release() }
        files.forEach { it.delete() }
    }

    // helpers

    private fun sample(seconds: Int = 2): File = SampleMedia.generateVideo(context, seconds).also { files += it }

    /** [spans] = (sourceInUs, sourceOutUs, timelineStartUs) per clip, all from the same file [video]. */
    private fun projectOf(video: File, vararg spans: Triple<Long, Long, Long>): EditorProject {
        val base = TestProjects.sampleProject()
        val source = base.mediaSources.videos[0].copy(
            id = "src-1", uri = android.net.Uri.fromFile(video).toString(), displayName = video.name,
        )
        val track = VideoTrack(
            id = "track-1",
            clips = spans.mapIndexed { i, (inUs, outUs, startUs) ->
                VideoClip(
                    id = "clip-${i + 1}", trackId = "track-1", sourceRef = "src-1",
                    sourceInUs = inUs, sourceOutUs = outUs, timelineStartUs = startUs,
                )
            },
        )
        return base.copy(
            mediaSources = base.mediaSources.copy(videos = listOf(source)),
            timeline = base.timeline.copy(videoTracks = listOf(track)),
        )
    }

    private fun oneClip(video: File) = projectOf(video, Triple(0L, 2_000_000L, 0L))

    private fun await(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (cond()) return
            SystemClock.sleep(20)
        }
        throw AssertionError("timed out after ${timeoutMs}ms waiting for: $what\n--- diagnostics ---\n${controller.diagnostics()}")
    }

    private fun showFirstFrame(project: EditorProject) {
        controller.attachSurface(surface)
        controller.setProject(project)
        await("first frame presented") { controller.state.value.presentedFrames > 0 }
    }

    // tests

    @Test fun loadPlaySeekPauseRelease_isStable() {
        showFirstFrame(oneClip(sample()))
        controller.play()
        await("clock advances while playing") { controller.positionUs.value >= 300_000 }
        assertTrue(controller.state.value.isPlaying || controller.state.value.isStarting)
        controller.pause()
        await("paused") { !controller.state.value.isPlaying }

        controller.seekTo(1_000_000, precise = true)
        await("seek landed") { kotlin.math.abs(controller.positionUs.value - 1_000_000) < 40_000 }

        val before = controller.positionUs.value
        controller.stepFrames(1)
        await("frame step advanced") { controller.positionUs.value > before }

        controller.detachSurface()
        assertNull("no error expected on a healthy source", controller.state.value.error)
    }

    @Test fun playbackClock_isMonotonic_andRoughlyRealTime() {
        showFirstFrame(oneClip(sample(seconds = 3)))
        controller.play()
        await("playing") { controller.positionUs.value > 100_000 }
        val t0 = SystemClock.elapsedRealtime(); val p0 = controller.positionUs.value
        var last = p0
        while (SystemClock.elapsedRealtime() - t0 < 1_000) {
            val p = controller.positionUs.value
            assertTrue("position went backwards: $last -> $p", p >= last)
            last = p
            SystemClock.sleep(25)
        }
        val advancedMs = (last - p0) / 1000
        // Loose bounds: this proves "no stall / no runaway", precise sync is measured in phase P1.
        assertTrue("advanced $advancedMs ms in ~1000 ms", advancedMs in 600..1_500)
    }

    @Test fun playToEnd_stopsAtEnd() {
        showFirstFrame(oneClip(sample(seconds = 2)))
        controller.play()
        await("reaches the end and stops", timeoutMs = 8_000) {
            !controller.state.value.isPlaying && controller.positionUs.value >= 1_900_000
        }
    }

    @Test fun splitClipsOfOneFile_playThroughTheCut() {
        // Two contiguous clips of the SAME file (what "split" produces): decoder handoff, no re-seek.
        val v = sample(seconds = 2)
        showFirstFrame(projectOf(v, Triple(0L, 1_000_000L, 0L), Triple(1_000_000L, 2_000_000L, 1_000_000L)))
        controller.seekTo(700_000, precise = true)
        await("seek before the cut") { kotlin.math.abs(controller.positionUs.value - 700_000) < 40_000 }
        controller.play()
        await("clock passes the cut") { controller.positionUs.value > 1_300_000 }
        assertNull(controller.state.value.error)
    }

    @Test fun scrubbing_doesNotBacklog_andLandsOnLastTarget() {
        showFirstFrame(oneClip(sample(seconds = 2)))
        controller.setScrubbing(true)
        val rnd = java.util.Random(42)
        repeat(60) {
            controller.seekTo((rnd.nextInt(1_800) * 1_000L), precise = false)
            SystemClock.sleep(16)
        }
        controller.seekTo(1_200_000, precise = false)
        controller.setScrubbing(false)                       // finger lifted → exact seek
        await("lands on the last target", timeoutMs = 3_000) {
            kotlin.math.abs(controller.positionUs.value - 1_200_000) < 40_000
        }
        val frames = controller.state.value.presentedFrames
        await("picture keeps updating after scrub", timeoutMs = 3_000) { controller.state.value.presentedFrames > frames }
    }

    @Test fun surfaceDetachAndReattach_resumesFromTheSamePosition() {
        showFirstFrame(oneClip(sample()))
        controller.seekTo(800_000, precise = true)
        await("seek landed") { kotlin.math.abs(controller.positionUs.value - 800_000) < 40_000 }

        controller.detachSurface()
        val pos = controller.positionUs.value
        val frames = controller.state.value.presentedFrames

        controller.attachSurface(Surface(texture).also { newSurface -> surface.release(); surface = newSurface })
        await("a frame is presented after re-attach") { controller.state.value.presentedFrames > frames }
        assertTrue("position kept across re-attach", kotlin.math.abs(controller.positionUs.value - pos) < 40_000)
    }

    @Test fun corruptSource_isReported_notSwallowed() {
        val bad = File(context.cacheDir, "cf_corrupt_${SystemClock.uptimeMillis()}.mp4")
            .also { it.writeText("this is not a video"); files += it }
        controller.attachSurface(surface)
        controller.setProject(oneClip(bad))
        await("decode failure is surfaced", timeoutMs = 10_000) { controller.state.value.error != null }
        assertNotNull(controller.state.value.error)
        // The engine must stay usable after a bad clip.
        controller.pause()
        controller.seekTo(0, precise = true)
        assertFalse(controller.state.value.isPlaying)
    }

    @Test fun releaseWhilePlaying_andDoubleRelease_isSafe() {
        showFirstFrame(oneClip(sample()))
        controller.play()
        await("playing") { controller.positionUs.value > 100_000 }
        controller.release()
        controller.release()   // second release must be a harmless no-op
        assertFalse("a released engine must not report playing", controller.state.value.isPlaying)
    }

    @Test fun diagnostics_isAvailableForBugReports() {
        showFirstFrame(oneClip(sample()))
        controller.play()
        await("a stats window closed (≈1 s of playback)", timeoutMs = 5_000) {
            controller.diagnostics().contains("presented=")
        }
        val d = controller.diagnostics()
        assertTrue(d, d.contains("decoders="))
        assertEquals(true, d.contains("quality="))
    }
}
