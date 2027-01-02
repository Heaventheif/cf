package app.clipforge.media.preview

import app.clipforge.media.preview.core.PreviewTuning

/** Scans the device decoder caps once and caches them (one store per preview controller). */
internal class PreviewDeviceCapsStore {
    @Volatile private var cached: PreviewTuning.DeviceCaps? = null

    /** Cached caps without scanning (safe from any thread). */
    fun peek(): PreviewTuning.DeviceCaps? = cached

    /** Returns the cached caps, scanning once under [lock] when unknown. */
    fun get(lock: Any): PreviewTuning.DeviceCaps {
        cached?.let { return it }
        return synchronized(lock) {
            cached ?: PreviewTuning.DeviceCaps(PreviewDeviceCaps.minHardwareDecoderInstances())
                .also { cached = it }
        }
    }
}
