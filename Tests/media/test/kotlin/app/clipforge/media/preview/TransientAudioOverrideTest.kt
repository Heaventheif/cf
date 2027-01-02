package app.clipforge.media.preview

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TransientAudioOverrideTest: the preview audio-source adapter applies a live volume drag to
 * the dragged clip's gain ONLY, while the sources' identity keys stay byte-identical —
 * dragging a fader changes the GAIN, never the decoder (no restart, no re-seek).
 */
class TransientAudioOverrideTest {

    private fun projectWithAudio(volume: Double = 0.8) = TestProjects.sampleProject().let { p ->
        p.copy(
            mediaSources = p.mediaSources.copy(
                audio = listOf(AudioSource(id = "src-a", uri = "content://audio/1", displayName = "music.mp3", durationUs = 10_000_000L)),
            ),
            timeline = p.timeline.copy(
                audioTracks = listOf(
                    AudioTrack(
                        id = "track-a",
                        clips = listOf(
                            AudioClip(
                                id = "clip-a", trackId = "track-a", sourceRef = "src-a",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L,
                                timelineStartUs = 0L, volume = volume,
                            ),
                        ),
                    ),
                ),
            ),
        )
    }

    private fun plan(project: app.clipforge.core.model.project.EditorProject) =
        TimelineRenderPlan.fromProject(project)

    @Test
    fun `volume override changes only the dragged clip's preview gain`() {
        val project = projectWithAudio()
        val pl = plan(project)
        // Baseline: the video clip contributes its default volume 1.0
        // (volume null = follow video), the audio clip its own 0.8.
        val plain = audioSourcesFor(project, pl)
        val video = plain.first { it.spec.id.startsWith("0:") }
        val audio = plain.first { it.spec.id.startsWith("1:") }
        assertEquals(1.0, video.spec.volume, 1e-9)
        assertEquals(0.8, audio.spec.volume, 1e-9)

        // Live drag of the VIDEO clip's volume: only that gain changes.
        val dragged = audioSourcesFor(project, pl, TransientOverride("clip-1", volume = 0.25f))
        assertEquals(0.25, dragged.first { it.spec.id.startsWith("0:") }.spec.volume, 1e-9)
        assertEquals(0.8, dragged.first { it.spec.id.startsWith("1:") }.spec.volume, 1e-9)

        // Live drag of the AUDIO clip's volume: only that gain changes.
        val draggedAudio = audioSourcesFor(project, pl, TransientOverride("clip-a", volume = 1.5f))
        assertEquals(1.0, draggedAudio.first { it.spec.id.startsWith("0:") }.spec.volume, 1e-9)
        assertEquals(1.5, draggedAudio.first { it.spec.id.startsWith("1:") }.spec.volume, 1e-9)
    }

    @Test
    fun `volume override never restarts decoding - identity keys unchanged`() {
        val project = projectWithAudio()
        val pl = plan(project)
        for (clipId in listOf("clip-1", "clip-a")) {
            val plain = audioSourcesFor(project, pl)
            val dragged = audioSourcesFor(project, pl, TransientOverride(clipId, volume = 0.25f))
            assertEquals(plain.map { it.key }, dragged.map { it.key })
            assertEquals(plain.map { it.spec.id }, dragged.map { it.spec.id })
        }
    }

    @Test
    fun `no override or null volume yields the project volumes`() {
        val project = projectWithAudio()
        val pl = plan(project)
        val expected = audioSourcesFor(project, pl)
        // Explicit null override and an override WITHOUT volume are inert.
        assertEquals(
            expected.map { it.spec.volume },
            audioSourcesFor(project, pl, TransientOverride("clip-1")).map { it.spec.volume },
        )
        // A transform-only drag must not change any gain either.
        assertEquals(
            expected.map { it.spec.volume },
            audioSourcesFor(
                project, pl,
                TransientOverride("clip-1", transform = app.clipforge.core.model.project.Transform(positionX = 0.1f)),
            ).map { it.spec.volume },
        )
        assertTrue(expected.isNotEmpty())
    }
}
