package app.clipforge.media.audio

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import app.clipforge.core.model.audio.AutoDuck

class AutoDuckTest {

    private val dip = 10.0.pow(-12.0 / 20.0)   // -12 dB

    private fun span(startUs: Long, endUs: Long) = AutoDuck.VoiceSpan(startUs, endUs)

    private fun values(kfs: List<Keyframe>) = kfs.map { it.value }
    private fun times(kfs: List<Keyframe>) = kfs.map { it.timeUs }

    // dB → multiplier

    @Test
    fun dipMultiplier_convertsDbToLinear() {
        assertEquals(1.0, AutoDuck.dipMultiplier(0.0), 1e-12)
        assertEquals(0.501187, AutoDuck.dipMultiplier(-6.0), 1e-6)
        assertEquals(0.251189, AutoDuck.dipMultiplier(-12.0), 1e-6)
        // Absurd positive dB cannot turn the envelope into a boost.
        assertEquals(1.0, AutoDuck.dipMultiplier(6.0), 0.0)
    }

    // envelope shape

    @Test
    fun noVoiceSpans_producesNoKeyframes() {
        assertTrue(AutoDuck.volumeKeyframes(0, 10_000_000L, emptyList()).isEmpty())
        // A voice entirely OUTSIDE the music clip neither ducks nor emits anything.
        assertTrue(AutoDuck.volumeKeyframes(0, 10_000_000L, listOf(span(-5_000_000, -1_000_000))).isEmpty())
        assertTrue(AutoDuck.volumeKeyframes(0, 10_000_000L, listOf(span(11_000_000, 15_000_000))).isEmpty())
    }

    @Test
    fun singleVoiceSpan_producesAttackHoldRelease() {
        val kfs = AutoDuck.volumeKeyframes(
            musicStartUs = 0, musicDurationUs = 10_000_000L,
            voiceSpansUs = listOf(span(3_000_000, 7_000_000)),
        )
        assertEquals(listOf(0L, 3_000_000L, 3_300_000L, 6_200_000L, 7_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip, 1.0, 1.0), values(kfs))
        assertTrue(kfs.all {
            it.property == Keyframe.KeyframeProperty.VOLUME &&
                it.interpolation == Keyframe.Interpolation.LINEAR
        })
    }

    @Test
    fun generatedKeyframes_reproduceTheEnvelopeExactly() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(3_000_000, 7_000_000)),
        )
        // Mid-attack, held dip, mid-release — evaluated by the SAME engine
        // preview/export use, so the keyframes ARE the envelope.
        assertEquals((1.0 + dip) / 2, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.VOLUME, 3_150_000L, 1.0), 1e-9)
        assertEquals(dip, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.VOLUME, 5_000_000L, 1.0), 1e-12)
        assertEquals((dip + 1.0) / 2, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.VOLUME, 6_600_000L, 1.0), 1e-9)
        assertEquals(1.0, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.VOLUME, 100_000L, 1.0), 0.0)
    }

    @Test
    fun adjacentVoiceSpans_mergeIntoOneContinuousDip() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(3_000_000, 4_000_000), span(4_000_000, 6_000_000)),
        )
        assertEquals(listOf(0L, 3_000_000L, 3_300_000L, 5_200_000L, 6_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip, 1.0, 1.0), values(kfs))
    }

    @Test
    fun disjointVoiceSpans_produceSeparateDips() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(2_000_000, 3_000_000), span(5_000_000, 6_000_000)),
        )
        // Windows are 1s each: attack capped 0.3s, release capped 0.5s.
        assertEquals(listOf(0L, 2_000_000L, 2_300_000L, 2_500_000L, 3_000_000L,
            5_000_000L, 5_300_000L, 5_500_000L, 6_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip, 1.0, 1.0, dip, dip, 1.0, 1.0), values(kfs))
    }

    @Test
    fun voiceShorterThanAttackPlusRelease_limitsRampsToHalfTheSpan() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(3_000_000, 3_400_000)),   // 0.4s span
        )
        assertEquals(listOf(0L, 3_000_000L, 3_200_000L, 3_400_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, 1.0, 1.0), values(kfs))
    }

    @Test
    fun zeroAttackAndRelease_dipImmediately() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(3_000_000, 7_000_000)),
            AutoDuck.Params(attackUs = 0, releaseUs = 0),
        )
        // Zero-length ramps are steps, represented by 1 µs keyframe pairs.
        assertEquals(listOf(0L, 3_000_000L, 3_000_001L, 6_999_999L, 7_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip, 1.0, 1.0), values(kfs))
    }

    // voices that straddle the music clip

    @Test
    fun voiceCoveringTheWholeClip_dipsFromStartToEnd() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(-1_000_000, 11_000_000)),
        )
        assertEquals(listOf(0L, 10_000_000L), times(kfs))
        assertEquals(listOf(dip, dip), values(kfs))
    }

    @Test
    fun voiceStartedBeforeTheClip_dipsAlreadyInTrackAtClipStart() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(-1_000_000, 2_000_000)),
        )
        assertEquals(listOf(0L, 1_200_000L, 2_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(dip, dip, 1.0, 1.0), values(kfs))
    }

    @Test
    fun voiceEndingAfterTheClip_staysDippedAtClipEnd() {
        val kfs = AutoDuck.volumeKeyframes(
            0, 10_000_000L, listOf(span(8_000_000, 12_000_000)),
        )
        assertEquals(listOf(0L, 8_000_000L, 8_300_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip), values(kfs))
    }

    @Test
    fun musicClipPlacedOffZero_keyframesAreClipLocal() {
        // Music 5s..15s; voice 8s..10s → local window 3s..5s.
        val kfs = AutoDuck.volumeKeyframes(
            musicStartUs = 5_000_000, musicDurationUs = 10_000_000L,
            voiceSpansUs = listOf(span(8_000_000, 10_000_000)),
        )
        assertEquals(listOf(0L, 3_000_000L, 3_300_000L, 4_200_000L, 5_000_000L, 10_000_000L), times(kfs))
        assertEquals(listOf(1.0, 1.0, dip, dip, 1.0, 1.0), values(kfs))
    }

    @Test
    fun envelopeThroughSharedGain_ducksTheMusicUnderTheVoice() {
        // End-to-end sanity: the generated keyframes flow through the ONE
        // gain curve both engines use, composed over a static volume.
        val kfs = AutoDuck.volumeKeyframes(0, 10_000_000L, listOf(span(3_000_000, 7_000_000)))
        val gainAt5s = VolumeGainCurve.gainAt(5_000_000.0, 10_000_000L, 0.8, 0L, 0L, kfs)
        assertEquals(0.8 * dip, gainAt5s, 1e-12)
        val gainAt1s = VolumeGainCurve.gainAt(1_000_000.0, 10_000_000L, 0.8, 0L, 0L, kfs)
        assertEquals(0.8, gainAt1s, 0.0)
    }

    // voice span collection

    private fun projectWithVoices(): EditorProject {
        val videoWithAudio = VideoSource("vsrc", "u1", "v.mp4", 10_000_000L, 1920, 1080, 30.0, hasAudio = true)
        val videoWithoutAudio = VideoSource("vsrc2", "u2", "s.mp4", 10_000_000L, 1920, 1080, 30.0, hasAudio = false)
        val audioSrc = AudioSource("asrc", "u3", "music.mp3", 10_000_000L)
        return EditorProject(
            metadata = app.clipforge.core.model.serialization.TestProjects.sampleProject().metadata,
            mediaSources = app.clipforge.core.model.project.MediaSources(
                videos = listOf(videoWithAudio, videoWithoutAudio),
                audio = listOf(audioSrc),
            ),
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(id = "vt", clips = listOf(
                        VideoClip(id = "vid", trackId = "vt", sourceRef = "vsrc",
                            sourceOutUs = 10_000_000L, timelineStartUs = 0L),
                        VideoClip(id = "vid2", trackId = "vt", sourceRef = "vsrc2",
                            sourceOutUs = 10_000_000L, timelineStartUs = 0L),
                    )),
                ),
                audioTracks = listOf(
                    AudioTrack(id = "at", clips = listOf(
                        AudioClip(id = "music", trackId = "at", sourceRef = "asrc",
                            sourceOutUs = 10_000_000L, timelineStartUs = 0L),
                        AudioClip(id = "voice", trackId = "at", sourceRef = "asrc",
                            sourceInUs = 1_000_000L, sourceOutUs = 5_000_000L,
                            timelineStartUs = 0L),
                    )),
                    AudioTrack(id = "at2", muted = true, clips = listOf(
                        AudioClip(id = "mutedVoice", trackId = "at2", sourceRef = "asrc",
                            sourceOutUs = 10_000_000L, timelineStartUs = 0L),
                    )),
                ),
            ),
        )
    }

    @Test
    fun voiceSpans_includeOtherAudibleClips_excludeSelfMutedAndAudioless() {
        val project = projectWithVoices()
        val plan = TimelineRenderPlan.fromProject(project)
        val spans = AutoDuck.voiceSpans(project, plan, exceptClipId = "music")

        // The music clip itself is excluded; the other audio clip and the
        // video WITH audio are included.
        assertEquals(
            listOf(AutoDuck.VoiceSpan(0, 4_000_000), AutoDuck.VoiceSpan(0, 10_000_000)),
            spans,
        )
    }

    @Test
    fun voiceSpans_excludeMutedOrSilentSources() {
        val project = projectWithVoices().let { p ->
            // Mute the "voice" clip itself and silence the video-with-audio.
            p.copy(timeline = p.timeline.copy(
                audioTracks = p.timeline.audioTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> if (c.id == "voice") c.copy(muted = true) else c })
                },
                videoTracks = p.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> if (c.id == "vid") c.copy(volume = 0.0) else c })
                },
            ))
        }
        val plan = TimelineRenderPlan.fromProject(project)
        val spans = AutoDuck.voiceSpans(project, plan, exceptClipId = "music")
        assertTrue(spans.isEmpty())
    }
}
