package app.clipforge.media.probe

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import app.clipforge.core.model.probe.VideoEncoderLimits
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult

/**
 * Probes media files with MediaExtractor/MediaMetadataRetriever and checks device support via
 * MediaCodecList (Adaptive Format Support). Never loads file contents into RAM; every resource
 * is released in finally.
 */
class MediaProber(private val context: Context) : app.clipforge.media.api.MediaProbing {

    override suspend fun probe(uriString: String): ProbeResult = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        try {
            retriever.setDataSource(context, uri)
            extractor.setDataSource(context, uri, null)

            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
            // Some containers omit duration metadata: -1 * 1000 became -1000 µs and flowed
            // into duration math as a NEGATIVE duration — clamp at 0 (unknown = 0).
            var durationUs = (durationMs * 1000).coerceAtLeast(0L)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val hasAudioMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                ?.equals("yes", ignoreCase = true) ?: false
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L

            var videoMime: String? = null
            var audioMime: String? = null
            var frameRate = 0.0
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                // Fallback when the container metadata has no duration: a zero-length clip is rejected.
                if (durationMs <= 0 && format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = maxOf(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                }
                when {
                    mime.startsWith("video/") -> {
                        videoMime = mime
                        frameRate = format.frameRateDoubleOr(default = 30.0)
                    }
                    mime.startsWith("audio/") -> audioMime = mime
                }
            }

            val fileBytes = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L)

            val caps = deviceCapabilities()
            val reason = unsupportedReason(videoMime, audioMime, caps)

            ProbeResult(
                uri = uriString,
                durationUs = durationUs,
                width = width,
                height = height,
                fps = frameRate,
                videoMimeType = videoMime,
                audioMimeType = audioMime,
                rotationDegrees = rotation,
                bitrate = bitrate,
                hasAudio = hasAudioMeta || audioMime != null,
                fileBytes = fileBytes,
                decoderHardwareAccelerated = videoMime?.let { caps.canHardwareDecode(it) },
                unsupportedReason = reason,
            )
        } catch (e: IOException) {
            ProbeResult(
                uri = uriString, durationUs = 0, width = 0, height = 0, fps = 0.0,
                videoMimeType = null, audioMimeType = null, rotationDegrees = 0,
                bitrate = 0, hasAudio = false, fileBytes = 0,
                unsupportedReason = "File cannot be opened or is not valid media.",
            )
        } catch (e: Exception) {
            ProbeResult(
                uri = uriString, durationUs = 0, width = 0, height = 0, fps = 0.0,
                videoMimeType = null, audioMimeType = null, rotationDegrees = 0,
                bitrate = 0, hasAudio = false, fileBytes = 0,
                unsupportedReason = "Unsupported or corrupted file: ${e.message ?: e.javaClass.simpleName}",
            )
        } finally {
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }
    }

    /** Cached snapshot of MediaCodecList capabilities. */
    @Volatile
    private var cachedCaps: DeviceCapabilities? = null

    override fun deviceCapabilities(): DeviceCapabilities {
        cachedCaps?.let { return it }
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val hwDecoders = mutableSetOf<String>()
        val hwEncoders = mutableSetOf<String>()
        val swEncoders = mutableSetOf<String>()
        val swDecoders = mutableSetOf<String>()
        // M19: start at 0 — the old 1920x1080 seed claimed a bound even on a device with no (or
        // only smaller) hardware encoders. A real hardware encoder raises these.
        var maxW = 0
        var maxH = 0
        val perMime = mutableMapOf<String, VideoEncoderLimits>()
        for (info in list.codecInfos) {
            // Hardware by the platform's own flag (minSdk 36) — the old name-prefix heuristic
            // (OMX.google / c2.android) misclassified OEM software codecs with unusual names.
            val hardware = info.isHardwareAccelerated
            for (type in info.supportedTypes) {
                try {
                    val caps = info.getCapabilitiesForType(type)
                    val mime = caps.mimeType
                    if (info.isEncoder) {
                        if (!hardware) {
                            swEncoders += mime
                        } else {
                            hwEncoders += mime
                            val video = caps.videoCapabilities
                            if (video != null) {
                                val w = video.supportedWidths.upper
                                val h = video.supportedHeights.upper
                                // The smallest size an encoder accepts too: a pre-flight check
                                // must refuse a 16 px export that no encoder can encode.
                                val minW = video.supportedWidths.lower.takeIf { it >= 1 } ?: 0
                                val minH = video.supportedHeights.lower.takeIf { it >= 1 } ?: 0
                                // Aggregate across ALL hardware encoders (legacy scalar pair)…
                                maxW = maxOf(maxW, w)
                                maxH = maxOf(maxH, h)
                                // …and keep the WIDEST per-MIME bound: merging with minOf let
                                // a weaker SECONDARY encoder of the same MIME cap the whole
                                // MIME (a 1080p secondary AVC encoder capped a 4K primary).
                                // The lower bound merges the other way: what ONE encoder of
                                // the MIME accepts is exportable.
                                perMime.merge(mime, VideoEncoderLimits(w, h, minW, minH)) { a, b ->
                                    // 0 means "no lower bound reported": the reported one wins.
                                    fun lower(x: Int, y: Int) = if (x > 0 && y > 0) minOf(x, y) else maxOf(x, y)
                                    VideoEncoderLimits(
                                        maxOf(a.maxWidth, b.maxWidth),
                                        maxOf(a.maxHeight, b.maxHeight),
                                        lower(a.minWidth, b.minWidth),
                                        lower(a.minHeight, b.minHeight),
                                    )
                                }
                            }
                        }
                    } else {
                        // Only REAL hardware decoders count here: software decoders belong
                        // to canDecode's union, not to canHardwareDecode.
                        // Software decoders are collected so import accepts what the device can really play.
                        if (hardware) hwDecoders += mime else swDecoders += mime
                    }
                } catch (_: Exception) {
                    // Skip malformed codec entries defensively.
                }
            }
        }
        return DeviceCapabilities(
            hwDecoders, hwEncoders, maxW, maxH,
            softwareDecoderMimeTypes = DeviceCapabilities.DEFAULT_SOFTWARE_DECODERS + swDecoders,
            softwareEncoderMimeTypes = swEncoders,
            perMimeEncoderLimits = perMime,
        )
            .also { cachedCaps = it }
    }

    companion object {
        /**
         * Clear, user-presentable reasons — no stack traces.
         *
         * DECODER-only gate: this verdict is about IMPORT (can this device PLAY the file?).
         * Encoding limits never reject imported media — a device happily decodes 4K on a
         * 1080p-encoder phone, and software decode is an acceptable fallback; hardware
         * encoder resolution caps belong to the export pre-flight, not here.
         */
        fun unsupportedReason(
            videoMime: String?,
            audioMime: String?,
            caps: DeviceCapabilities,
        ): String? = when {
            videoMime == null && audioMime == null ->
                "No audio or video track found in this file."
            videoMime != null && !caps.canDecode(videoMime) ->
                "This device has no decoder for ${videoMime.removePrefix("video/")}."
            // M19: an unsupported audio codec used to import silently and fail at export.
            audioMime != null && !caps.canDecode(audioMime) ->
                "This device has no decoder for ${audioMime.removePrefix("audio/")}."
            else -> null
        }

        /**
         * Encoder-side verdict for EXPORT configurations: used by the export pre-flight, never
         * for import validation. A missing hardware encoder is a WARNING (software encoding is
         * the fallback), and the hardware encoder's resolution cap bounds what can be encoded.
         */
        fun encoderUnsupportedReason(
            videoMime: String,
            width: Int,
            height: Int,
            caps: DeviceCapabilities,
        ): String? = when {
            !caps.canHardwareEncode(videoMime) && !caps.hasSoftwareEncoder(videoMime) ->
                "This device has no encoder for ${videoMime.removePrefix("video/")}."
            // Orientation-aware bound: either (w<=maxW && h<=maxH) or the rotated pair —
            // never maxOf(w,h) vs minOf(maxW,maxH), which rejected 1920×1080 on a 1920×1080 encoder.
            caps.canHardwareEncode(videoMime) && !caps.canHardwareEncodeSize(videoMime, width, height) &&
                !caps.hasSoftwareEncoder(videoMime) ->
                "Resolution ${width}x${height} exceeds what this device can encode."
            else -> null
        }
    }
}

/**
 * The ONE int-OR-float KEY_FRAME_RATE reader. Uses getValueTypeForKey (API 36) to branch
 * on the STORED type instead of catching ClassCastException — many encoders store the
 * frame rate as a FLOAT (23.976, 59.94), and the exception-based path silently fell back
 * to the default without ever reading the float value.
 */
internal fun MediaFormat.frameRateDoubleOr(default: Double = 30.0): Double {
    if (!containsKey(MediaFormat.KEY_FRAME_RATE)) return default
    return when (getValueTypeForKey(MediaFormat.KEY_FRAME_RATE)) {
        MediaFormat.TYPE_INTEGER -> getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
        MediaFormat.TYPE_FLOAT -> getFloat(MediaFormat.KEY_FRAME_RATE).toDouble()
        MediaFormat.TYPE_LONG -> getLong(MediaFormat.KEY_FRAME_RATE).toDouble()
        else -> default
    }
}
