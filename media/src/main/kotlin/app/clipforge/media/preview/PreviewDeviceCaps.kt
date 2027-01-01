package app.clipforge.media.preview

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat

/** Reads what this device's hardware video decoders can do (cached by the controller). */
internal object PreviewDeviceCaps {
    private val MIMES = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)

    /** MediaCodecInfo.isHardwareAccelerated is API 29+ — always available at minSdk 36. */
    private fun isHardware(info: MediaCodecInfo): Boolean = info.isHardwareAccelerated

    /**
     * Smallest `getMaxSupportedInstances()` over the hardware decoders of AVC and HEVC, or null
     * when the device exposes none (software only / unknown) — callers then use the conservative
     * default.
     */
    fun minHardwareDecoderInstances(): Int? = runCatching {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && isHardware(it) }
        val perMime = MIMES.mapNotNull { mime ->
            infos.filter { info -> info.supportedTypes.any { it.equals(mime, true) } }
                .maxOfOrNull { info -> info.getCapabilitiesForType(mime).maxSupportedInstances }
        }
        perMime.minOrNull()
    }.getOrNull()
}
