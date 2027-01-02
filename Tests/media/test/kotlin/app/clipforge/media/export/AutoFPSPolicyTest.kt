package app.clipforge.media.export

import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.timeline.Fps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AutoFPS policy: deterministic, duration-weighted, tested. */
class AutoFPSPolicyTest {

    private fun project(
        sources: List<VideoSource>,
        tracks: List<VideoTrack> = emptyList(),
    ) = EditorProject(
        metadata = ProjectMetadata("p", "n", 0, 0),
        mediaSources = app.clipforge.core.model.project.MediaSources(videos = sources),
        timeline = app.clipforge.core.model.project.Timeline(videoTracks = tracks),
    )

    private fun src(id: String, fps: Double) =
        VideoSource(id, "content://$id", id, 10_000_000, 1920, 1080, fps)

    private fun clip(id: String, sourceId: String, trackId: String = "t1",
                     startUs: Long, endUs: Long) = VideoClip(
        id = id, trackId = trackId, sourceRef = sourceId,
        sourceInUs = 0, sourceOutUs = endUs - startUs, timelineStartUs = startUs,
    )

    @Test
    fun emptyProject_defaultsTo30() {
        val d = AutoFPS.resolve(project(emptyList()))
        assertEquals(Fps.of(30), d.fps)
        assertTrue(d.fallback)
    }

    @Test
    fun imageOnlyProject_defaultsTo30() {
        // No video sources at all — only an IMAGE clip on the video track (the old test passed an
        // empty list, identical to emptyProject_defaultsTo30 and never exercised the image path).
        val image = app.clipforge.core.model.project.ImageSource(
            id = "img-1", uri = "content://img/1", displayName = "a.jpg", width = 1000, height = 1000,
        )
        val p = EditorProject(
            metadata = ProjectMetadata("p", "n", 0, 0),
            mediaSources = app.clipforge.core.model.project.MediaSources(images = listOf(image)),
            timeline = app.clipforge.core.model.project.Timeline(
                videoTracks = listOf(VideoTrack("t1", clips = listOf(clip("c-img", "img-1", startUs = 0, endUs = 5_000_000)))),
            ),
        )
        val d = AutoFPS.resolve(p)
        assertEquals(Fps.of(30), d.fps)
        assertTrue(d.fallback)
    }

    @Test
    fun singleVideoSource_usesItsRate() {
        val p = project(
            listOf(src("v1", 25.0)),
            listOf(VideoTrack("t1", clips = listOf(clip("c1", "v1", startUs = 0, endUs = 8_000_000)))),
        )
        assertEquals(Fps.of(25), AutoFPS.resolve(p).fps)
    }

    @Test
    fun dominantGroupWins_byDurationWeight() {
        // 6 s of 30 fps vs 30 s of 24 fps → 24 wins.
        val p = project(
            listOf(src("a", 30.0), src("b", 24.0)),
            listOf(
                VideoTrack("t1", clips = listOf(
                    clip("c1", "a", startUs = 0, endUs = 6_000_000),
                    clip("c2", "b", startUs = 6_000_000, endUs = 36_000_000),
                )),
            ),
        )
        assertEquals(Fps.of(24), AutoFPS.resolve(p).fps)
    }

    @Test
    fun tie_prefersLowerTrackIndex() {
        val p = project(
            listOf(src("a", 24.0), src("b", 30.0)),
            listOf(
                VideoTrack("t1", clips = listOf(clip("c1", "a", startUs = 0, endUs = 5_000_000))),
                VideoTrack("t2", clips = listOf(clip("c2", "b", "t2", startUs = 0, endUs = 5_000_000))),
            ),
        )
        assertEquals(Fps.of(24), AutoFPS.resolve(p).fps)
    }

    @Test
    fun tie_sameTrack_prefersEarlierStart() {
        val p = project(
            listOf(src("a", 24.0), src("b", 30.0)),
            listOf(
                VideoTrack("t1", clips = listOf(
                    clip("c2", "b", startUs = 0, endUs = 5_000_000),
                    clip("c1", "a", startUs = 5_000_000, endUs = 10_000_000),
                )),
            ),
        )
        // Equal weights; b starts earlier on the same track → 30.
        assertEquals(Fps.of(30), AutoFPS.resolve(p).fps)
    }

    @Test
    fun ntscSources_resolveToExactRationalRates() {
        assertEquals(Fps.NTSC_29_97, AutoFPS.rationalOf(29.97))
        assertEquals(Fps.NTSC_23_976, AutoFPS.rationalOf(23.976))
        assertEquals(Fps.NTSC_59_94, AutoFPS.rationalOf(59.94))

        val p = project(
            listOf(src("ntsc", 29.97)),
            listOf(VideoTrack("t1", clips = listOf(clip("c1", "ntsc", startUs = 0, endUs = 8_000_000)))),
        )
        assertEquals(Fps.NTSC_29_97, AutoFPS.resolve(p).fps)
    }

    @Test
    fun oddRates_stayRationalIntegers() {
        assertEquals(Fps.of(27), AutoFPS.rationalOf(27.3))
        assertEquals(Fps.of(50), AutoFPS.rationalOf(50.0))
    }

    @Test
    fun unreliableProbeRates_areExcluded() {
        // fps = 0 (probe failure) must not corrupt the weighting.
        val p = project(
            listOf(src("bad", 0.0), src("good", 25.0)),
            listOf(
                VideoTrack("t1", clips = listOf(
                    clip("c1", "bad", startUs = 0, endUs = 100_000_000),
                    clip("c2", "good", startUs = 0, endUs = 1_000_000),
                )),
            ),
        )
        assertEquals(Fps.of(25), AutoFPS.resolve(p).fps)
    }

    @Test
    fun hiddenTracks_doNotCount() {
        val p = project(
            listOf(src("a", 60.0)),
            listOf(VideoTrack("t1", clips = listOf(clip("c1", "a", startUs = 0, endUs = 9_000_000)), hidden = true)),
        )
        val d = AutoFPS.resolve(p)
        assertEquals(Fps.of(30), d.fps)
        assertTrue(d.fallback)
    }

    @Test
    fun missingSourceRef_isIgnored() {
        val p = project(
            listOf(src("a", 24.0)),
            listOf(VideoTrack("t1", clips = listOf(clip("c1", "ghost", startUs = 0, endUs = 9_000_000)))),
        )
        assertEquals(Fps.of(30), AutoFPS.resolve(p).fps)
    }

    @Test
    fun encoderValidation_capsToSupported() {
        assertEquals(30, AutoFPS.validateAgainstEncoder(60, 30))
        assertEquals(60, AutoFPS.validateAgainstEncoder(60, 120))
        assertEquals(24, AutoFPS.validateAgainstEncoder(24, null))   // unknown → untouched
    }

    @Test
    fun manualOptions_areOrderedSaneRates() {
        assertEquals(listOf(12, 15, 20, 24, 25, 30, 50, 60), AutoFPS.MANUAL_OPTIONS)
    }
}
