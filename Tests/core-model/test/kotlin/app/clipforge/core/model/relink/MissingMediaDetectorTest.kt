package app.clipforge.core.model.relink

import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingMediaDetectorTest {

    @Test
    fun detect_reportsMissingSources() {
        val project = TestProjects.sampleProject().let {
            it.copy(mediaSources = it.mediaSources.copy(
                videos = it.mediaSources.videos + it.mediaSources.videos[0].copy(
                    id = "v-gone", uri = "content://gone", displayName = "gone.mp4"
                )
            ))
        }
        val missing = MissingMediaDetector.detect(project) { uri -> uri != "content://gone" }
        assertEquals(1, missing.size)
        assertEquals("v-gone", missing[0].sourceRef)
        assertEquals("gone.mp4", missing[0].displayName)
    }

    @Test
    fun detect_allPresent_noMissing() {
        val project = TestProjects.sampleProject()
        assertTrue(MissingMediaDetector.detect(project) { true }.isEmpty())
    }

    @Test
    fun suggest_byExactNameIgnoringCaseAndSpaces() {
        val missing = MissingSource("s1", "My Video.MP4", "content://old", 10_000_000L)
        val candidates = listOf(
            RelinkCandidate("other.mp4", "content://a", 10_000_000L, 100),
            RelinkCandidate("my video.mp4", "content://b", 99_000_000L, 100),
        )
        assertEquals("content://b", MissingMediaDetector.suggest(missing, candidates)?.uri)
    }

    @Test
    fun suggest_byDurationWhenNameDiffers() {
        val missing = MissingSource("s1", "renamed.mp4", "content://old", 10_000_000L)
        val candidates = listOf(
            RelinkCandidate("a.mp4", "content://a", 3_000_000L, 100),
            RelinkCandidate("b.mp4", "content://b", 10_400_000L, 100),
        )
        assertEquals("content://b", MissingMediaDetector.suggest(missing, candidates)?.uri)
    }

    @Test
    fun suggest_noCandidates_returnsNull() {
        val missing = MissingSource("s1", "x.mp4", "content://old", 1_000L)
        assertNull(MissingMediaDetector.suggest(missing, emptyList()))
    }

    @Test
    fun detect_reportsTheRightMediaKindPerSource() {
        // The relink picker filters by kind — video/image/audio must be distinguishable from the
        // detector's output.
        val base = TestProjects.sampleProject()
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = base.mediaSources.videos,
                images = listOf(
                    app.clipforge.core.model.project.ImageSource(
                        id = "i1", uri = "content://img", displayName = "logo.png",
                        width = 10, height = 10,
                    ),
                ),
                audio = listOf(
                    app.clipforge.core.model.project.AudioSource(
                        id = "a1", uri = "content://aud", displayName = "music.mp3",
                        durationUs = 1_000_000L,
                    ),
                ),
            ),
        )
        val missing = MissingMediaDetector.detect(project) { false }
        assertEquals(3, missing.size)
        assertEquals(MediaKind.VIDEO, missing.first { it.sourceRef == "src-1" }.kind)
        assertEquals(MediaKind.IMAGE, missing.first { it.sourceRef == "i1" }.kind)
        assertEquals(MediaKind.AUDIO, missing.first { it.sourceRef == "a1" }.kind)
    }
}
