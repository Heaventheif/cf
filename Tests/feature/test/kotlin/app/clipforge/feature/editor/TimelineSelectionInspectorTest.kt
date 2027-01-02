package app.clipforge.feature.editor

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.BlendModes

/**
 * TimelineSelectionInspectorTest: the PURE projections extracted from
 * EditorViewModel — track lanes, clip UIs, active texts, subtitle cues, effect stacks and the
 * transform lookup — pinned so the extraction keeps the exact same semantics (order,
 * kind/label fallbacks, duration math).
 */
class TimelineSelectionInspectorTest {

    private val inspector = TimelineSelectionInspector()

    private fun baseProject(
        timeline: Timeline = Timeline(),
        sources: MediaSources = MediaSources(),
    ) = EditorProject(
        metadata = ProjectMetadata(projectId = "p1", name = "n", createdAt = 1L, updatedAt = 1L),
        mediaSources = sources,
        timeline = timeline,
    )

    private val videoSource = VideoSource(
        id = "v1", uri = "content://video/1", displayName = "main.mp4",
        durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
    )

    private val clipA = VideoClip(
        id = "a", trackId = "track-1", sourceRef = "v1",
        sourceInUs = 1_000_000L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
    )

    private val sources = MediaSources(
        videos = listOf(videoSource),
        images = listOf(
            ImageSource(id = "img1", uri = "content://img/1", displayName = "logo.png", width = 64, height = 64),
        ),
        audio = listOf(
            app.clipforge.core.model.project.AudioSource(
                id = "a1", uri = "content://audio/1", displayName = "voice.mp3", durationUs = 4_000_000L,
            ),
        ),
    )

    // trackLanes — order + flags

    @Test
    fun `trackLanes lists video overlay audio text subtitle in order`() {
        val project = baseProject(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "v", name = "Video", clips = listOf(clipA))),
                overlayTracks = listOf(OverlayTrack(id = "o", name = "Logo")),
                audioTracks = listOf(AudioTrack(id = "a", name = "Audio", muted = true, locked = true)),
                textTracks = listOf(TextTrack(id = "t", name = "Text", hidden = true)),
                subtitleTracks = listOf(SubtitleTrack(id = "s", name = "Subs")),
            ),
        )
        val lanes = inspector.trackLanes(project)
        assertEquals(listOf("v", "o", "a", "t", "s"), lanes.map { it.trackId })
        assertEquals(listOf("video", "overlay", "audio", "text", "subtitle"), lanes.map { it.kind })
        // Only the audio lane carries muted; locked/hidden come from the model.
        assertEquals(listOf(false, false, true, false, false), lanes.map { it.muted })
        assertTrue(lanes[2].locked)
        assertTrue(lanes[3].hidden)
        assertFalse(lanes[0].locked)
    }

    // clipUis — kinds, labels, selection, volumes, source URIs

    @Test
    fun `clipUis projects video clip with label selection and source window`() {
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA)))),
            sources = sources,
        )
        val uis = inspector.clipUis(project, "a")
        assertEquals(1, uis.size)
        val ui = uis.first()
        assertEquals("a", ui.id)
        assertEquals("track-1", ui.trackId)
        assertEquals("main.mp4", ui.label)
        assertTrue(ui.selected)
        assertEquals(4_000_000L, ui.durationUs)       // (out-in)/speed
        assertEquals(1_000_000L, ui.sourceInUs)
        assertEquals(4_000_000L, ui.sourceDurationUs) // out − in
        assertEquals("content://video/1", ui.sourceUri)
        assertEquals(1.0, ui.volume, 1e-9)            // VideoClip.volume null → 1.0
    }

    @Test
    fun `clipUis marks only the selected clip`() {
        val b = clipA.copy(id = "b", timelineStartUs = 4_000_000L)
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA, b)))),
            sources = sources,
        )
        val uis = inspector.clipUis(project, "b")
        assertEquals(listOf(false, true), uis.map { it.selected })
    }

    @Test
    fun `video-track clip referencing an image source is an image kind`() {
        val still = VideoClip(
            id = "still", trackId = "track-1", sourceRef = "img1",
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
        )
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(still)))),
            sources = sources,
        )
        val ui = inspector.clipUis(project, null).single()
        assertEquals("image", ui.kind)
        assertEquals("logo.png", ui.label)
        assertEquals("content://img/1", ui.sourceUri)
    }

    @Test
    fun `unknown source falls back to the clip label`() {
        val orphan = VideoClip(
            id = "orphan", trackId = "track-1", sourceRef = "nope",
            sourceInUs = 0L, sourceOutUs = 1_000_000L, timelineStartUs = 0L,
        )
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(orphan)))),
            sources = sources,
        )
        val ui = inspector.clipUis(project, null).single()
        assertEquals("video", ui.kind)
        assertEquals("clip", ui.label)
        assertNull(ui.sourceUri)
    }

    @Test
    fun `audio clip volume fades and waveform uri project`() {
        val audioClip = AudioClip(
            id = "au", trackId = "audio-1", sourceRef = "a1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
            volume = 0.6, fadeInUs = 100L, fadeOutUs = 200L,
        )
        val project = baseProject(
            timeline = Timeline(audioTracks = listOf(AudioTrack(id = "audio-1", clips = listOf(audioClip)))),
            sources = sources,
        )
        val ui = inspector.clipUis(project, null).single()
        assertEquals("audio", ui.kind)
        assertEquals("voice.mp3", ui.label)
        assertEquals(0.6, ui.volume, 1e-9)
        assertEquals(100L, ui.fadeInUs)
        assertEquals("content://audio/1", ui.sourceUri)
        assertEquals(200L, ui.fadeOutUs)
    }

    @Test
    fun `detached audio falls back to the video source uri`() {
        // DetachAudioCommand keeps the VIDEO source id as the clip's sourceRef.
        val detached = AudioClip(
            id = "det", trackId = "audio-1", sourceRef = "v1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
        )
        val project = baseProject(
            timeline = Timeline(audioTracks = listOf(AudioTrack(id = "audio-1", clips = listOf(detached)))),
            sources = sources,
        )
        val ui = inspector.clipUis(project, null).single()
        assertEquals("main.mp4", ui.label)   // audio list misses → video list hits
        assertEquals("content://video/1", ui.sourceUri)
    }

    @Test
    fun `overlay text and subtitle clips project labels`() {
        val overlay = OverlayClip(id = "ov", trackId = "ov-1", sourceRef = "img1")
        val text = TextClip(
            id = "tx", trackId = "t-1", sourceInUs = 0L, sourceOutUs = 2_000_000L,
            timelineStartUs = 0L, text = "hello world title",
        )
        val sub = TextClip(
            id = "sb", trackId = "s-1", sourceInUs = 0L, sourceOutUs = 2_000_000L,
            timelineStartUs = 5_000_000L, text = "cue text",
        )
        val project = baseProject(
            timeline = Timeline(
                overlayTracks = listOf(OverlayTrack(id = "ov-1", clips = listOf(overlay))),
                textTracks = listOf(TextTrack(id = "t-1", clips = listOf(text))),
                subtitleTracks = listOf(SubtitleTrack(id = "s-1", clips = listOf(sub))),
            ),
            sources = sources,
        )
        val uis = inspector.clipUis(project, null)
        assertEquals(listOf("overlay", "text", "subtitle"), uis.map { it.kind })
        assertEquals("logo.png", uis[0].label)
        assertEquals("content://img/1", uis[0].sourceUri)
        // Text labels truncate to 20 chars; a text clip longer shows a prefix.
        assertEquals("hello world title", uis[1].label)
        assertEquals("cue text", uis[2].label)
        // Text clip duration = sourceOut − sourceIn (no speed math).
        assertEquals(2_000_000L, uis[1].durationUs)
    }

    // activeTextsAt — hidden tracks, enabled + position window

    @Test
    fun `activeTextsAt returns only visible enabled texts under the playhead`() {
        val t1 = TextClip(id = "t1", trackId = "tt", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, text = "one")
        val t2 = TextClip(id = "t2", trackId = "tt", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 5_000_000L, text = "two")
        val t3 = TextClip(id = "t3", trackId = "tt", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, text = "off", enabled = false)
        val hiddenTrack = TextTrack(id = "ht", clips = listOf(
            TextClip(id = "h", trackId = "ht", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, text = "hidden"),
        ), hidden = true)
        val project = baseProject(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "tt", clips = listOf(t1, t2, t3)), hiddenTrack)),
        )
        assertEquals(listOf("one"), inspector.activeTextsAt(project, 1_000_000L).map { it.text })
        assertEquals(listOf("two"), inspector.activeTextsAt(project, 5_999_999L).map { it.text })
        assertEquals(emptyList<String>(), inspector.activeTextsAt(project, 3_000_000L).map { it.text })
        assertEquals(emptyList<String>(), inspector.activeTextsAt(null, 0L))
    }

    @Test
    fun `activeTextsAt flags subtitle cues`() {
        val cue = TextClip(id = "c", trackId = "s", sourceInUs = 0L, sourceOutUs = 1_000_000L, timelineStartUs = 0L, text = "cue")
        val project = baseProject(
            timeline = Timeline(subtitleTracks = listOf(SubtitleTrack(id = "s", clips = listOf(cue)))),
        )
        val texts = inspector.activeTextsAt(project, 0L)
        assertEquals(1, texts.size)
        assertTrue(texts.first().subtitle)
        assertEquals("cue", texts.first().text)
    }

    // subtitleCues — sorted, durations, null project

    @Test
    fun `subtitleCues sorts by start and reports duration as out minus in`() {
        val later = TextClip(id = "c2", trackId = "s", sourceInUs = 0L, sourceOutUs = 1_500_000L, timelineStartUs = 6_000_000L, text = "second")
        val earlier = TextClip(id = "c1", trackId = "s", sourceInUs = 500_000L, sourceOutUs = 3_500_000L, timelineStartUs = 1_000_000L, text = "first")
        val project = baseProject(
            timeline = Timeline(subtitleTracks = listOf(SubtitleTrack(id = "s", clips = listOf(later, earlier)))),
        )
        val cues = inspector.subtitleCues(project)
        assertEquals(listOf("c1", "c2"), cues.map { it.id })
        assertEquals(1_000_000L, cues[0].startUs)
        assertEquals(3_000_000L, cues[0].durationUs)
        assertEquals(6_000_000L, cues[1].startUs)
        assertEquals(1_500_000L, cues[1].durationUs)
        assertTrue(inspector.subtitleCues(null).isEmpty())
    }

    // effectUis — schema labels, live values, min/max

    @Test
    fun `effectUis uses the schema display name and live parameter values`() {
        val fx = EffectInstance(
            id = "fx-1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.75),
        )
        val sel = clipA.copy(effectIds = listOf("fx-1"))
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(sel)))),
            sources = sources,
        ).copy(effects = listOf(fx))
        val uis = inspector.effectUis(project, sel)
        assertEquals(1, uis.size)
        assertEquals("Blur", uis.first().label)
        assertTrue(uis.first().enabled)
        val param = uis.first().params.single()
        assertEquals("intensity", param.key)
        assertEquals("Intensity", param.label)
        assertEquals(0.75, param.value, 1e-9)
        assertEquals(0.0, param.min, 1e-9)
        assertEquals(1.0, param.max, 1e-9)
    }

    @Test
    fun `effectUis falls back to the schema default when unset and to registry label`() {
        val fx = EffectInstance(id = "fx-2", typeId = "effect.brightness")
        val sel = clipA.copy(effectIds = listOf("fx-2"))
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(sel)))),
        ).copy(effects = listOf(fx))
        val ui = inspector.effectUis(project, sel).single()
        assertEquals("Brightness", ui.label)
        assertEquals(0.0, ui.params.single().value, 1e-9)  // schema default
    }

    // findClip + hasVideo

    @Test
    fun `findClip searches every track kind`() {
        val video = clipA
        val overlay = OverlayClip(id = "ov", trackId = "ov-1", sourceRef = "img1")
        val audio = AudioClip(id = "au", trackId = "a-1", sourceRef = "a1", sourceOutUs = 1_000_000L)
        val text = TextClip(id = "tx", trackId = "t-1", sourceOutUs = 1_000_000L, text = "x")
        val sub = TextClip(id = "sb", trackId = "s-1", sourceOutUs = 1_000_000L, text = "y")
        val project = baseProject(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(video))),
                overlayTracks = listOf(OverlayTrack(id = "ov-1", clips = listOf(overlay))),
                audioTracks = listOf(AudioTrack(id = "a-1", clips = listOf(audio))),
                textTracks = listOf(TextTrack(id = "t-1", clips = listOf(text))),
                subtitleTracks = listOf(SubtitleTrack(id = "s-1", clips = listOf(sub))),
            ),
        )
        assertEquals("a", inspector.findClip(project, "a")?.id)
        assertEquals("ov", inspector.findClip(project, "ov")?.id)
        assertEquals("au", inspector.findClip(project, "au")?.id)
        assertEquals("tx", inspector.findClip(project, "tx")?.id)
        assertEquals("sb", inspector.findClip(project, "sb")?.id)
        assertNull(inspector.findClip(project, "missing"))
    }

    @Test
    fun `hasVideo true for video image or overlay content`() {
        val withVideo = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA)))),
            sources = sources,
        )
        assertTrue(inspector.hasVideo(withVideo))

        val stillOnly = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(
                VideoClip(id = "still", trackId = "track-1", sourceRef = "img1", sourceOutUs = 1_000_000L),
            )))),
            sources = sources,
        )
        assertTrue(inspector.hasVideo(stillOnly))

        val overlayOnly = baseProject(
            timeline = Timeline(overlayTracks = listOf(
                OverlayTrack(id = "ov-1", clips = listOf(OverlayClip(id = "ov", trackId = "ov-1", sourceRef = "img1"))),
            )),
        )
        assertTrue(inspector.hasVideo(overlayOnly))

        val textOnly = baseProject(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "t-1", clips = listOf(
                TextClip(id = "tx", trackId = "t-1", sourceOutUs = 1_000_000L),
            )))),
        )
        assertFalse(inspector.hasVideo(textOnly))
        assertTrue(inspector.hasTextContent(textOnly))
        assertTrue(inspector.hasContent(textOnly))
        assertFalse(inspector.hasTextContent(withVideo))
    }

    // transformUiFor — text bounds lambda injection

    @Test
    fun `transformUiFor uses the injected text bounds lambda for text clips`() {
        val textClip = TextClip(
            id = "tx", trackId = "t-1", sourceInUs = 0L, sourceOutUs = 1_000_000L,
            timelineStartUs = 0L, text = "hello",
        )
        val project = baseProject(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "t-1", clips = listOf(textClip)))),
        )
        val withRect = TimelineSelectionInspector(textContentRect = { _, _, _, _ -> floatArrayOf(0.1f, 0.2f, 0.8f, 0.9f) })
        val ui = withRect.transformUiFor(project, "tx", 0L)
        assertNotNull(ui)
        assertTrue(ui!!.contentRect!!.contentEquals(floatArrayOf(0.1f, 0.2f, 0.8f, 0.9f)))
        assertTrue(ui.isText)
        // Default inspector: no bounds (whole layer).
        assertNull(inspector.transformUiFor(project, "tx", 0L)?.contentRect)
    }

    @Test
    fun `transformUiEquals compares by value through the inspector`() {
        val a = TransformUi(0.1f, 0.2f, 1f, 0f, 1f, 0f,
            app.clipforge.core.model.project.Transform.FitMode.FIT, 1f)
        val b = a.copy()
        assertTrue(inspector.transformUiEquals(a, b))
        assertFalse(inspector.transformUiEquals(a, null))
        assertTrue(inspector.transformUiEquals(null, null))
    }

    // Selection queries (extracted with R7b): sampled transform, keyframes, transitions, blend
    // mode, media bin, subtitle serialization

    @Test
    fun `sampledTransform samples keyframed video clips and falls back for others`() {
        val kfs = listOf(
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.SCALE, 0L, 0.5,
            ),
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.SCALE, 2_000_000L, 1.5,
            ),
        )
        val video = VideoClip(
            id = "a", trackId = "track-1", sourceRef = "v1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
            keyframes = kfs,
        )
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(video)))),
        )
        assertEquals(0.5f, inspector.sampledTransform(video, 0L)!!.scale, 1e-4f)
        assertEquals(1.0f, inspector.sampledTransform(video, 1_000_000L)!!.scale, 1e-4f)
        assertEquals(1.5f, inspector.sampledTransform(video, 2_000_000L)!!.scale, 1e-4f)
        // Non-video clip: the static transform.
        val text = TextClip(
            id = "t", trackId = "t-1", sourceInUs = 0L, sourceOutUs = 1_000_000L,
            transform = app.clipforge.core.model.project.Transform(scale = 0.9f),
        )
        assertEquals(0.9f, inspector.sampledTransform(text, 0L)!!.scale, 1e-5f)
        assertNull(inspector.sampledTransform(null, 0L))
    }

    @Test
    fun `keyframesOf returns the selected video clip's keyframes time-sorted`() {
        val kfs = listOf(
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.1,
            ),
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.SCALE, 0L, 0.5,
            ),
        )
        val video = VideoClip(
            id = "a", trackId = "track-1", sourceRef = "v1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, keyframes = kfs,
        )
        assertEquals(listOf(0L, 2_000_000L), inspector.keyframesOf(video).map { it.timeUs })
        assertTrue(inspector.keyframesOf(clipA).isEmpty())
        assertTrue(inspector.keyframesOf(null).isEmpty())
    }

    @Test
    fun `effectKeyframes are time-sorted and empty for unknown instances`() {
        val fx = EffectInstance(
            id = "fx-1", typeId = "effect.blur",
            keyframes = listOf(
                app.clipforge.core.model.project.Keyframe(
                    app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY, 2_000_000L, 0.9,
                ),
                app.clipforge.core.model.project.Keyframe(
                    app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY, 0L, 0.1,
                ),
            ),
        )
        val project = baseProject().copy(effects = listOf(fx))
        assertEquals(listOf(0L, 2_000_000L), inspector.effectKeyframes(project, "fx-1").map { it.timeUs })
        assertTrue(inspector.effectKeyframes(project, "nope").isEmpty())
        assertTrue(inspector.effectKeyframes(null, "fx-1").isEmpty())
    }

    @Test
    fun `selectedTransition resolves the clip's out-transition then in`() {
        val transition = app.clipforge.core.model.project.TransitionInstance(id = "tr-1", typeId = "transition.fade")
        val sel = clipA.copy(transitionOutId = "tr-1")
        val project = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(sel)))),
        ).copy(transitions = listOf(transition))
        assertEquals("tr-1", inspector.selectedTransition(project, "a")?.id)
        // In-transition used when out is null; null when neither/unknown.
        val inOnly = clipA.copy(id = "b", transitionInId = "tr-1")
        assertEquals("tr-1", inspector.selectedTransition(
            project.copy(timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(inOnly)))),
        ), "b")?.id)
        assertNull(inspector.selectedTransition(project, null))
        assertNull(inspector.selectedTransition(project, "unknown"))
        assertNull(inspector.selectedTransition(null, "a"))
    }

    @Test
    fun `blendModeOf reads the clip extras case-insensitively`() {
        val clip = VideoClip(
            id = "a", trackId = "track-1", sourceRef = "v1",
            sourceOutUs = 1_000_000L,
            extras = mapOf("blendMode" to kotlinx.serialization.json.JsonPrimitive("screen")),
        )
        assertEquals(
            app.clipforge.core.model.rendering.BlendModes.BlendMode.SCREEN,
            inspector.blendModeOf(clip),
        )
        assertNull(inspector.blendModeOf(clipA))
        assertNull(inspector.blendModeOf(null))
    }

    @Test
    fun `mediaBin lists every source with its kind`() {
        val project = baseProject(sources = sources)
        val bin = inspector.mediaBin(project)
        assertEquals(listOf("v1", "img1", "a1"), bin.map { it.sourceId })
        assertEquals(listOf("video", "image", "audio"), bin.map { it.kind })
        assertEquals(listOf("main.mp4", "logo.png", "voice.mp3"), bin.map { it.label })
        assertTrue(inspector.mediaBin(null).isEmpty())
    }

    @Test
    fun `subtitlesAsText serializes cues and is null without cues`() {
        val cue = TextClip(
            id = "c1", trackId = "s", sourceInUs = 1_000_000L, sourceOutUs = 3_000_000L,
            timelineStartUs = 1_000_000L, text = "hello",
        )
        val project = baseProject(
            timeline = Timeline(subtitleTracks = listOf(SubtitleTrack(id = "s", clips = listOf(cue)))),
        )
        val srt = inspector.subtitlesAsText(project, app.clipforge.core.model.subtitles.SubtitleWriter.Format.SRT)
        assertTrue(srt!!.contains("hello"))
        val vtt = inspector.subtitlesAsText(project, app.clipforge.core.model.subtitles.SubtitleWriter.Format.VTT)
        assertTrue(vtt!!.contains("hello"))
        assertNull(inspector.subtitlesAsText(baseProject(), app.clipforge.core.model.subtitles.SubtitleWriter.Format.SRT))
        assertNull(inspector.subtitlesAsText(null, app.clipforge.core.model.subtitles.SubtitleWriter.Format.SRT))
    }

    @Test
    fun `defaultParamsFor starts effects at a visible intensity`() {
        assertEquals(0.15, inspector.defaultParamsFor("effect.blur")["intensity"]!!, 1e-9)
        assertEquals(0.3, inspector.defaultParamsFor("effect.vignette")["intensity"]!!, 1e-9)
        assertEquals(0.2, inspector.defaultParamsFor("effect.brightness")["intensity"]!!, 1e-9)
        // Non-intensity schema (colorgrade): the schema's OWN defaults pass
        // through untouched — no intensity key is injected (actual semantics).
        val params = inspector.defaultParamsFor("effect.colorgrade")
        assertEquals(0.0, params["shadows"]!!, 1e-9)
        assertEquals(0.0, params["highlights"]!!, 1e-9)
        assertNull(params["intensity"])
    }

    // Studio redesign rich timeline-clip state (keyframe diamonds, transition badges, fx count)
    // surfaced from the SAME projections.

    @Test
    fun `clipUis surfaces keyframe times transitions and effect count`() {
        val keyframed = VideoClip(
            id = "kf", trackId = "track-1", sourceRef = "v1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
            keyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.SCALE, 500_000L, 1.0),
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.5),
            ),
            effectIds = listOf("fx1", "fx2"),
            transitionInId = "tr1", transitionOutId = "tr2",
        )
        val effects = listOf(
            EffectInstance(id = "fx1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.2)),
            // An effect with its own intensity keyframe ALSO becomes a diamond.
            EffectInstance(
                id = "fx2", typeId = "effect.brightness",
                keyframes = listOf(Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 1_000_000L, 0.4)),
            ),
        )
        val transitions = listOf(
            app.clipforge.core.model.project.TransitionInstance(id = "tr1", typeId = "transition.fade"),
            app.clipforge.core.model.project.TransitionInstance(id = "tr2", typeId = "transition.wipe"),
        )
        val project = baseProject(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(keyframed))),
            ),
        ).copy(effects = effects, transitions = transitions)

        val ui = inspector.clipUis(project, null).single()
        // Own transform keyframes + the brightness effect's keyframe, sorted.
        assertEquals(listOf(500_000L, 1_000_000L, 2_000_000L), ui.keyframeTimesUs)
        assertTrue(ui.hasTransitionIn)
        assertTrue(ui.hasTransitionOut)
        assertEquals(2, ui.effectCount)
        assertTrue(ui.enabled)
    }

    @Test
    fun `clipUis without special state stays clean`() {
        val project = baseProject(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA))),
            ),
        )
        val ui = inspector.clipUis(project, null).single()
        assertTrue(ui.keyframeTimesUs.isEmpty())
        assertFalse(ui.hasTransitionIn)
        assertFalse(ui.hasTransitionOut)
        assertEquals(0, ui.effectCount)
    }

    // ───────────────────── P2.11: hasContent (loaded-with-content) ─────────────────────

    @Test
    fun `hasContent true for audio-only projects - WAV export stays available`() {
        val audioOnly = baseProject(
            timeline = Timeline(audioTracks = listOf(AudioTrack(id = "a-1", clips = listOf(
                AudioClip(id = "au", trackId = "a-1", sourceRef = "a1", sourceOutUs = 1_000_000L),
            )))),
        )
        org.junit.Assert.assertFalse(inspector.hasVideo(audioOnly))
        org.junit.Assert.assertTrue(inspector.hasContent(audioOnly))
    }

    @Test
    fun `hasContent true for text or subtitle-only projects`() {
        val textOnly = baseProject(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "t-1", clips = listOf(
                TextClip(id = "tx", trackId = "t-1", sourceOutUs = 1_000_000L, text = "x"),
            )))),
        )
        org.junit.Assert.assertTrue(inspector.hasContent(textOnly))

        val subOnly = baseProject(
            timeline = Timeline(subtitleTracks = listOf(SubtitleTrack(id = "s-1", clips = listOf(
                TextClip(id = "sb", trackId = "s-1", sourceOutUs = 1_000_000L, text = "y"),
            )))),
        )
        org.junit.Assert.assertTrue(inspector.hasContent(subOnly))
    }

    @Test
    fun `hasContent false only for a truly empty timeline`() {
        val empty = baseProject(timeline = Timeline())
        org.junit.Assert.assertFalse(inspector.hasContent(empty))
        org.junit.Assert.assertFalse(inspector.hasVideo(empty))
    }

    @Test
    fun `hasContent true whenever hasVideo is true`() {
        val withVideo = baseProject(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA)))),
            sources = sources,
        )
        org.junit.Assert.assertTrue(inspector.hasContent(withVideo))
    }


    @Test
    fun `defaultParamsFor gives looks full strength and texture effects a clear start`() {
        assertEquals(1.0, inspector.defaultParamsFor("effect.look.noir")["intensity"]!!, 1e-9)
        assertEquals(1.0, inspector.defaultParamsFor("effect.look.goldenhour")["intensity"]!!, 1e-9)
        assertEquals(0.35, inspector.defaultParamsFor("effect.glow")["intensity"]!!, 1e-9)
        assertEquals(0.35, inspector.defaultParamsFor("effect.fisheye")["intensity"]!!, 1e-9)
        assertEquals(0.2, inspector.defaultParamsFor("effect.exposure")["intensity"]!!, 1e-9)
    }
}
