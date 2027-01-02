package app.clipforge.media.cache

import java.io.File

/**
 * P3.15: bounded disk-cache pruning, shared by the media module's disk caches
 * (ThumbnailProvider's timeline-thumbs, WaveformProvider's waveforms).
 *
 * The policy: after a new cache file lands, the directory is pruned to [maxTotalBytes] by
 * LRU on lastModified (oldest deleted first; ties broken by name for determinism). A
 * [pruneEvery] write interval keeps the directory scan off the hot path — the prune runs
 * only every N-th write, and when it runs it must bring the total at or below the cap
 * (plus the just-written file, which is never a prune candidate).
 *
 * Pure JVM logic over [File]s — unit-testable without Android.
 */
object DiskCachePruner {

    /** The default cap for the media caches (256 MiB — filmstrips + waveforms combined). */
    const val DEFAULT_MAX_TOTAL_BYTES: Long = 256L * 1024 * 1024

    /** Prune at most once every N writes (the scan is cheap but not free). */
    const val DEFAULT_PRUNE_EVERY: Int = 16

    /**
     * Prunes [dir] to at most [maxTotalBytes]: LRU by lastModified, oldest first, never
     * deleting [protectedFile] (the just-written cache entry). Returns the bytes freed.
     * Never throws (a corrupt file's length()/lastModified() degrade to 0).
     */
    fun prune(
        dir: File,
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        protectedFile: File? = null,
    ): Long {
        val files = runCatching { dir.listFiles()?.filter { it.isFile } }.getOrNull()
            ?: return 0L
        if (files.isEmpty()) return 0L

        var total = 0L
        val withSizes = ArrayList<Pair<File, Long>>(files.size)
        for (f in files) {
            val len = runCatching { f.length() }.getOrDefault(0L)
            withSizes += f to len
            total += len
        }
        if (total <= maxTotalBytes) return 0L

        // Oldest first (lastModified; ties by name for deterministic eviction).
        val ordered = withSizes.sortedWith(
            compareBy({ runCatching { it.first.lastModified() }.getOrDefault(0L) }, { it.first.name }),
        )
        var freed = 0L
        var remaining = total
        for ((f, len) in ordered) {
            if (remaining <= maxTotalBytes) break
            if (protectedFile != null && f.absolutePath == protectedFile.absolutePath) continue
            if (runCatching { f.delete() }.getOrDefault(false)) {
                freed += len
                remaining -= len
            }
        }
        return freed
    }

    /**
     * The write-count gate: true when a prune should run now (every [pruneEvery]-th write).
     * [writeCounter] is the caller's monotonically increasing write count AFTER this write.
     */
    fun shouldPrune(writeCounter: Long, pruneEvery: Int = DEFAULT_PRUNE_EVERY): Boolean =
        pruneEvery > 0 && writeCounter % pruneEvery == 0L
}
