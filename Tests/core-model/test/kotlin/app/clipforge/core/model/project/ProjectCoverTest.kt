package app.clipforge.core.model.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure selection of the cover frame: the FIRST visual clip of a project (earliest start on a
 * non-hidden video track, ties by track then clip order), with the clip's in-point as the
 * extracted frame time.
 */
class ProjectCoverTest {

    private fun us(seconds: Long) = seconds * 1_000_000

    private fun videoClip(
        clipId: String,
        trackId: String = "track-1",
        sourceId: String = "src-v",
        startUs: Long = 0L,
        inUs: Long = 0L,
        endUs: Long = us(5),
    ) = VideoClip(
        id = clipId,
        trackId = trackId,
        sourceRef = sourceId,
        sourceInUs = inUs,
        sourceOutUs = endUs,
        timelineStartUs = startUs,
    )

    private fun project(
        tracks: List<VideoTrack> = emptyList(),
        videos: List<VideoSource> = listOf(
            VideoSource("src-v", "content://video/main", "v", us(30), 1920, 1080, 30.0)
        ),
        images: List<ImageSource> = emptyList(),
    ) = EditorProject(
        metadata = ProjectMetadata("p1", "n", 0, 0),
        mediaSources = MediaSources(videos = videos, images = images),
        timeline = Timeline(videoTracks = tracks),
    )

    @Test
    fun `no visual media yields no cover`() {
        assertNull(firstVisualClip(project()))                                  // no tracks
        assertNull(firstVisualClip(project(tracks = listOf(VideoTrack("track-1")))))            // track, no clips
        assertNull(
            firstVisualClip(
                project(
                    tracks = listOf(VideoTrack("track-1", clips = listOf(videoClip("c1", sourceId = "src-audio")))),
                    videos = emptyList(),
                )
            )                                                                    // clip ref matches no visual source
        )
    }

    @Test
    fun `first video clip gives uri and its in-point`() {
        val clip = videoClip("c1", startUs = us(2), inUs = us(3))
        val cover = firstVisualClip(project(tracks = listOf(VideoTrack("track-1", clips = listOf(clip)))))
        assertNotNull(cover)
        assertEquals("content://video/main", cover!!.sourceUri)
        assertEquals(us(3), cover.sourceInUs)                     // frame AT the in-point
        assertEquals(ProjectCoverKind.VIDEO, cover.kind)
    }

    @Test
    fun `earliest start wins over track or clip order`() {
        val later = videoClip("c1", startUs = us(10), inUs = us(20))
        val earlier = videoClip("c2", trackId = "track-2", sourceId = "src-v", startUs = us(1), inUs = us(1))
        val cover = firstVisualClip(
            project(
                tracks = listOf(
                    VideoTrack("track-1", clips = listOf(later)),
                    VideoTrack("track-2", clips = listOf(earlier)),
                )
            )
        )
        assertNotNull(cover)
        assertEquals(us(1), cover!!.sourceInUs)      // the EARLIER clip, despite track-1 order
    }

    @Test
    fun `same start ties break by track order then clip order`() {
        val second = videoClip("c2", trackId = "track-2", sourceId = "src-v", startUs = us(1), inUs = us(7))
        val first = videoClip("c1", startUs = us(1), inUs = us(9))
        val cover = firstVisualClip(
            project(
                tracks = listOf(
                    VideoTrack("track-1", clips = listOf(first)),
                    VideoTrack("track-2", clips = listOf(second)),
                )
            )
        )
        assertEquals(us(9), cover?.sourceInUs)
    }

    @Test
    fun `hidden tracks and disabled clips are skipped`() {
        val hidden = videoClip("c1", trackId = "track-hidden", startUs = 0L, inUs = us(1))
        val disabled = videoClip("c2", trackId = "track-1", startUs = us(1), inUs = us(2)).let {
            it.copy(enabled = false)
        }
        val visible = videoClip("c3", trackId = "track-2", startUs = us(5), inUs = us(4))
        val cover = firstVisualClip(
            project(
                tracks = listOf(
                    VideoTrack("track-1", clips = listOf(disabled)),
                    VideoTrack("track-2", clips = listOf(visible)),
                    VideoTrack("track-hidden", clips = listOf(hidden), hidden = true),
                )
            )
        )
        assertEquals(us(4), cover?.sourceInUs)
    }

    @Test
    fun `image clip yields IMAGE kind at time zero`() {
        val image = VideoClip(
            id = "c-img",
            trackId = "track-1",
            sourceRef = "src-i",
            sourceInUs = 0L,
            sourceOutUs = us(4),
            timelineStartUs = us(3),
        )
        val cover = firstVisualClip(
            project(
                tracks = listOf(VideoTrack("track-1", clips = listOf(image))),
                videos = emptyList(),
                images = listOf(ImageSource("src-i", "content://image/pic", "i", 4000, 3000)),
            )
        )
        assertNotNull(cover)
        assertEquals("content://image/pic", cover!!.sourceUri)
        assertEquals(0L, cover.sourceInUs)
        assertEquals(ProjectCoverKind.IMAGE, cover.kind)
    }
}
