package app.clipforge.core.model

/**
 * MediaEngine contract: the marker for the ENGINE FAMILY the app is built on. The concrete
 * facade (DefaultMediaEngine in :media) exposes every CAPABILITY as a thin PORT interface
 * (app.clipforge.media.api: MediaProbing, ExportServicePort, PreviewSession,
 * WaveformSource, ThumbnailSource, TextMeasurement, FrameExtractor, ResourceWatching) —
 * MediaCodec/Media3/OpenGL types stay encapsulated inside :media implementations, and the
 * app layers receive the ports through the composition root (AppDependencies), never the
 * concrete engine classes ("the UI never touches codecs directly").
 *
 * The pure model math the engines and the UI share (AutoFPS, EffectMath, KeyframeEvaluator,
 * BlendModes, ChromaKey, Masks, TimelineRenderPlan, ExportSettings, …) lives in this module,
 * decoupled from Android codec APIs.
 */
interface MediaEngine {
    /** Human-readable name of the engine implementation, for logs and debug screens. */
    val name: String
}
