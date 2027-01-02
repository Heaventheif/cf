package app.clipforge.media

import android.content.Context
import app.clipforge.core.model.MediaEngine
import app.clipforge.media.api.AudioMixdownPort
import app.clipforge.media.api.ExportServicePort
import app.clipforge.media.api.FrameExtractor
import app.clipforge.media.api.MediaProbing
import app.clipforge.media.api.PreviewSession
import app.clipforge.media.api.TextMeasurement
import app.clipforge.media.api.ThumbnailSource
import app.clipforge.media.api.WaveformSource
import app.clipforge.media.export.ExportBackends
import app.clipforge.media.export.OutputValidator
import app.clipforge.media.preview.GlPreviewController
import app.clipforge.media.probe.MediaProber

/**
 * Aggregate MediaEngine implementation — the ONLY place the presentation layer obtains engine
 * parts from. Phase 1: every factory returns the engine PORT (interface) from
 * app.clipforge.media.api, never the concrete class — Media3/MediaCodec/OpenGL internals stay
 * encapsulated inside :media, and callers stay swappable/testable.
 *
 * The engine is STATELESS per capability except where noted; the composition root
 * (AppDependencies) decides lifetimes: process-wide singletons for probing/export/validation,
 * per-editor instances for preview/monitor.
 */
object DefaultMediaEngine : MediaEngine {
    override val name: String = "ClipForge Hybrid Engine (Media3 1.11.1)"

    /** The editor preview session (ExoPlayer decode + GL composition pipeline). */
    fun previewController(context: Context): PreviewSession =
        GlPreviewController(context.applicationContext)

    /** File probing + device codec capabilities (MediaMetadataRetriever/MediaCodecList). */
    fun prober(context: Context): MediaProbing =
        MediaProber(context.applicationContext)

    /** The unified export engine with the Transformer and GL-composition backends wired. */
    fun exportEngine(context: Context): ExportServicePort =
        ExportBackends.engine(context.applicationContext)

    /** Text bitmap rendering + bounds measurement (preview and export share it). */
    fun textRenderer(context: Context): TextMeasurement =
        app.clipforge.media.rendering.TextRenderer(context.applicationContext)

    /** Freeze-frame extraction as a ready-made service. */
    fun freezeFrameExtractor(context: Context): FrameExtractor =
        app.clipforge.media.rendering.gl.FreezeFrameExtractor(context.applicationContext)

    /** Timeline video thumbnails with the caller's disk cache dir. */
    fun thumbnailProvider(
        context: Context,
        diskCacheDir: java.io.File,
    ): ThumbnailSource =
        app.clipforge.media.source.ThumbnailProvider(context.applicationContext, diskCacheDir)

    /** Audio waveform peaks with the caller's cache dir. */
    fun waveformProvider(cacheDir: java.io.File): WaveformSource =
        app.clipforge.media.audio.WaveformProvider(cacheDir)

    /** Audio mixdown for the audio-only (WAV) export path. */
    fun audioMixdown(context: Context): AudioMixdownPort =
        app.clipforge.media.export.DefaultAudioMixdown(context.applicationContext)

    /** Export output validation (duration / tracks / frame rate). */
    fun outputValidator(context: Context): OutputValidator =
        OutputValidator(context.applicationContext)
}
