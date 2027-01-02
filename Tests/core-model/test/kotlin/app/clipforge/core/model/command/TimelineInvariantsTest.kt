package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Randomized edit sequences over CommandHistory (execute / undo / redo): whatever the order of
 * timeline commands, the project must keep its structural invariants after every step.
 */
class TimelineInvariantsTest {

    private val video =
        VideoSource(
            "src-v",
            "content://v/1",
            "v.mp4",
            10_000_000L,
            1920,
            1080,
            30.0,
            hasAudio = true,
        )
    private val audio = AudioSource("src-a", "content://a/1", "a.mp3", 8_000_000L)
    private val image = ImageSource("src-i", "content://i/1", "i.png", 640, 480)

    private val base: EditorProject =
        EditorProject(
            metadata = ProjectMetadata("p1", "test", 0L, 0L),
            mediaSources =
                app.clipforge.core.model.project.MediaSources(
                    videos = listOf(video),
                    audio = listOf(audio),
                    images = listOf(image),
                ),
            timeline =
                Timeline(
                    videoTracks =
                        listOf(
                            VideoTrack(
                                "v1",
                                clips =
                                    listOf(
                                        VideoClip("c1", "v1", "src-v", 0L, 4_000_000L, 0L),
                                        VideoClip(
                                            "c2",
                                            "v1",
                                            "src-v",
                                            4_000_000L,
                                            8_000_000L,
                                            5_000_000L,
                                        ),
                                    ),
                            ),
                            VideoTrack(
                                "v2",
                                clips =
                                    listOf(
                                        VideoClip(
                                            "c3",
                                            "v2",
                                            "src-v",
                                            1_000_000L,
                                            3_000_000L,
                                            1_000_000L,
                                        )
                                    ),
                            ),
                        ),
                    audioTracks =
                        listOf(
                            AudioTrack(
                                "a1",
                                clips = listOf(AudioClip("c4", "a1", "src-a", 0L, 6_000_000L, 0L)),
                            )
                        ),
                    textTracks =
                        listOf(
                            TextTrack(
                                "t1",
                                clips =
                                    listOf(
                                        TextClip(
                                            "c5",
                                            "t1",
                                            sourceOutUs = 2_000_000L,
                                            timelineStartUs = 500_000L,
                                        )
                                    ),
                            )
                        ),
                ),
            effects =
                listOf(
                    app.clipforge.core.model.project.EffectInstance("fx1", "effect.brightness"),
                    app.clipforge.core.model.project.EffectInstance("fx2", "effect.blur"),
                ),
        )

    private fun project(): EditorProject {
        val p = base
        val tracks =
            p.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c -> c.copy(effectIds = listOf("fx1")) })
            }
        return p.copy(timeline = p.timeline.copy(videoTracks = tracks))
    }

    private fun clips(p: EditorProject): List<Clip> =
        sequenceOf(
                p.timeline.videoTracks,
                p.timeline.audioTracks,
                p.timeline.textTracks,
                p.timeline.subtitleTracks,
                p.timeline.overlayTracks,
            )
            .flatten()
            .flatMap { it.clips }
            .toList()

    private fun trackIdsOf(p: EditorProject) = tracks(p).map { it.id }

    private fun tracks(p: EditorProject) =
        sequenceOf(
                p.timeline.videoTracks,
                p.timeline.audioTracks,
                p.timeline.textTracks,
                p.timeline.subtitleTracks,
                p.timeline.overlayTracks,
            )
            .flatten()
            .toList()

    private fun check(p: EditorProject, where: String) {
        val all = clips(p)
        val ids = all.map { it.id }
        val dupes = ids.groupBy { it }.filterValues { it.size > 1 }.keys
        assertEquals("$where: duplicate clip ids $dupes", ids.size, ids.toSet().size)
        val trackIds = tracks(p).map { it.id }
        assertEquals("$where: duplicate track ids", trackIds.size, trackIds.toSet().size)
        for (c in all) {
            assertTrue("$where: ${c.id} starts at ${c.timelineStartUs}", c.timelineStartUs >= 0L)
            assertTrue(
                "$where: ${c.id} source window ${c.sourceInUs}..${c.sourceOutUs}",
                c.sourceOutUs >= c.sourceInUs,
            )
            assertTrue(
                "$where: ${c.id} duration ${c.durationOnTimelineUs}",
                c.durationOnTimelineUs >= 0L,
            )
            assertTrue("$where: ${c.id} speed ${c.speed}", c.speed.isFinite())
            if (c is VideoClip || c is AudioClip) {
                assertTrue(
                    "$where: ${c.id} speed ${c.speed} outside the legal range",
                    c.speed in SetClipSpeedCommand.MIN_SPEED..SetClipSpeedCommand.MAX_SPEED,
                )
                assertTrue("$where: ${c.id} volume ${volumeOf(c)}", volumeOf(c).isFinite())
            }
            val owner = tracks(p).firstOrNull { it.id == c.trackId }
            assertTrue(
                "$where: ${c.id} sits on a track it does not belong to (${c.trackId})",
                owner?.clips?.any { it.id == c.id } == true,
            )
            assertTrue(
                "$where: ${c.id} references unknown effects ${c.effectIds}",
                c.effectIds.all { id -> p.effects.any { it.id == id } },
            )
            for (k in
                (c as? VideoClip)?.keyframes.orEmpty() +
                    (c as? AudioClip)?.volumeKeyframes.orEmpty()) {
                assertTrue("$where: ${c.id} keyframe value ${k.value}", k.value.isFinite())
            }
        }
        for (t in tracks(p)) assertTrue("$where: ${t.id} clip count", t.clips.size >= 0)
    }

    private fun volumeOf(c: Clip): Double =
        when (c) {
            is VideoClip -> c.volume ?: 1.0
            is AudioClip -> c.volume
            else -> 1.0
        }

    @Test
    fun `random edit sequences keep the structural invariants through execute undo and redo`() {
        for (seed in 1L..25L) {
            val rnd = Random(seed)
            val history = EditingSession(project())
            var counter = 0L
            val idGen = IdGenerator { counter++ }
            repeat(60) { step ->
                val p = history.project
                check(p, "seed $seed before step $step")
                val all = clips(p)
                if (all.isEmpty()) {
                    // Nothing left to edit: only track commands apply, and they must hold too.
                    history.apply(
                        if (trackIdsOf(p).size > 1) RemoveTrackCommand(trackIdsOf(p).random(rnd))
                        else AddTrackCommand("video", "V", idGen)
                    )
                    check(history.project, "seed $seed empty-timeline step $step")
                    return@repeat
                }
                val videoClips = all.filterIsInstance<VideoClip>()
                val trackIds = trackIdsOf(p)
                val clip = all.random(rnd)
                val vclip = videoClips.randomOrNull(rnd) ?: clip
                val start = clip.timelineStartUs
                val end = start + clip.durationOnTimelineUs
                val span = clip.sourceOutUs - clip.sourceInUs
                val command: EditingCommand =
                    when (rnd.nextInt(16)) {
                        0 ->
                            SplitClipCommand(
                                clip.id,
                                (start + 1..(end - 1).coerceAtLeast(start + 1)).random(rnd),
                                idGen,
                            )
                        1 -> {
                            val a = (0L..span).random(rnd)
                            val b = (0L..span).random(rnd)
                            TrimClipCommand(
                                clip.id,
                                clip.sourceInUs + minOf(a, b),
                                clip.sourceInUs + maxOf(a, b),
                                idGen,
                            )
                        }
                        2 ->
                            SetClipSpeedCommand(
                                clip.id,
                                listOf(
                                        0.25,
                                        0.5,
                                        1.0,
                                        2.0,
                                        4.0,
                                        -3.0,
                                        100.0,
                                        Double.NaN,
                                        Double.POSITIVE_INFINITY,
                                    )
                                    .random(rnd),
                            )
                        3 ->
                            MoveClipCommand(
                                clip.id,
                                listOf(-5L, 0L, (0L..20_000_000L).random(rnd)).random(rnd),
                            )
                        4 -> RippleDeleteClipCommand(clip.id)
                        5 -> DuplicateClipCommand(clip.id, idGen)
                        6 -> CloseGapCommand(trackIds.random(rnd), (0L..20_000_000L).random(rnd))
                        7 -> SlipClipCommand(clip.id, (-5_000_000L..5_000_000L).random(rnd))
                        8 -> SlideClipCommand(clip.id, (-5_000_000L..5_000_000L).random(rnd))
                        9 -> MoveClipToTrackCommand(clip.id, trackIds.random(rnd))
                        10 -> {
                            val a = (0L..20_000_000L).random(rnd)
                            val b = (0L..20_000_000L).random(rnd)
                            DeleteRangeOnTrackCommand(
                                trackIds.random(rnd),
                                minOf(a, b),
                                maxOf(a, b),
                            )
                        }
                        11 -> SetClipEnabledCommand(clip.id, rnd.nextBoolean())
                        12 -> RemoveClipCommand(clip.id)
                        13 ->
                            if (vclip is VideoClip)
                                FreezeFrameCommand(
                                    vclip.id,
                                    (vclip.timelineStartUs + 1..(vclip.timelineStartUs +
                                                    vclip.durationOnTimelineUs - 1)
                                                .coerceAtLeast(vclip.timelineStartUs + 1))
                                        .random(rnd),
                                    image,
                                    (100_000L..2_000_000L).random(rnd),
                                    idGen,
                                )
                            else {
                                SetClipEnabledCommand(clip.id, true)
                            }
                        14 ->
                            SetTrackFlagsCommand(
                                trackIds.random(rnd),
                                rnd.nextBoolean(),
                                rnd.nextBoolean(),
                            )
                        else ->
                            listOf(
                                    { AddTrackCommand("video", "V", idGen) },
                                    { AddTrackCommand("audio", "A", idGen) },
                                    { AddTrackCommand("text", "T", idGen) },
                                    {
                                        if (trackIds.size > 1)
                                            RemoveTrackCommand(trackIds.random(rnd))
                                        else SetTrackFlagsCommand(trackIds.first(), false, false)
                                    },
                                )
                                .random(rnd)()
                    }
                history.apply(command)
                check(history.project, "seed $seed after step $step ($command)")
                when (rnd.nextInt(4)) {
                    0 -> {
                        history.undo()
                        check(history.project, "seed $seed undo step $step ($command)")
                    }
                    1 -> {
                        history.undo()
                        history.redo()
                        check(history.project, "seed $seed redo step $step ($command)")
                    }
                }
            }
        }
    }

    @Test
    fun `a non-finite speed request is refused`() {
        val p = project()
        assertEquals(p, SetClipSpeedCommand("c1", Double.NaN).execute(p))
        assertEquals(
            4.0,
            SetClipSpeedCommand("c1", 99.0).execute(p).timeline.videoTracks[0].clips[0].speed,
            0.0,
        )
        assertEquals(
            0.25,
            SetClipSpeedCommand("c1", -7.0).execute(p).timeline.videoTracks[0].clips[0].speed,
            0.0,
        )
    }
}
