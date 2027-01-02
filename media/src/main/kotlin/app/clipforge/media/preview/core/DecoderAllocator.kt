package app.clipforge.media.preview.core

/**
 * DecoderAllocator — decides WHICH clips own a hardware decoder right now. This policy is pure
 * and runs every tick on the render thread; it only returns *decisions*, the Android side
 * executes them on decoder threads.
 */
class DecoderAllocator(
    private val prerollHorizonUs: Long = 1_500_000L,
    private val warmGraceMs: Long = 2_000L,
    /** B.sourceIn may differ from A.sourceOut by at most this to count as contiguous. */
    private val contiguityToleranceUs: Long = 50_000L,
    /** The decoder must be parked within this distance of A's end to be inherited. */
    private val parkedNearEndUs: Long = 250_000L,
) {
    enum class Role { ACTIVE, PREROLL }

    /** A decoder that currently exists. */
    data class Resident(
        val clip: ClipSpec,
        val lastUsedMs: Long,
        /** Last source time requested from this decoder. */
        val lastSourceUs: Long,
    )

    data class Open(val clip: ClipSpec, val role: Role)
    data class Handoff(val fromClipId: String, val to: ClipSpec)

    data class Plan(
        val open: List<Open>,
        val handoffs: List<Handoff>,
        val close: List<String>,
        /** Active clips that could NOT get a decoder (budget). */
        val refused: List<String>,
        val active: List<String>,
        val prerolling: List<String>,
    ) {
        val degraded: Boolean get() = refused.isNotEmpty()

        companion object {
            val EMPTY = Plan(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    fun plan(
        t: Long,
        playing: Boolean,
        timeline: PreviewTimeline,
        resident: Map<String, Resident>,
        budget: Int,
        nowMs: Long,
    ): Plan {
        val cap = budget.coerceAtLeast(1)
        val activeClips = timeline.activeAt(t)                       // base layer first
        val prerollCandidates = if (playing) {
            timeline.startingWithin(t, prerollHorizonUs).filter { c -> activeClips.none { it.id == c.id } }
        } else {
            // Paused / scrubbing: only a very short look-ahead — the user may press play any moment.
            timeline.startingWithin(t, 250_000L).filter { c -> activeClips.none { it.id == c.id } }
        }

        // A clip that merely CONTINUES an active clip (same file, same speed, source-contiguous,
        // adjacent in time — i.e. the result of a split) must not pre-open a second decoder: it will
        // inherit the first one's decoder the moment the first clip ends (handoff below).
        fun continuesActive(b: ClipSpec) = activeClips.any { a ->
            a.id != b.id && a.mediaKey == b.mediaKey && a.speed == b.speed &&
                kotlin.math.abs(a.sourceOutUs - b.sourceInUs) <= contiguityToleranceUs &&
                kotlin.math.abs(a.endUs - b.startUs) <= contiguityToleranceUs
        }
        val prerollClips = prerollCandidates.filterNot { continuesActive(it) }

        // active, within budget (base layer first)
        val keptActive = activeClips.take(cap)
        val refused = activeClips.drop(cap).map { it.id }

        // pre-roll, within the remaining budget
        val room = cap - keptActive.size
        val keptPreroll = prerollClips.take(room.coerceAtLeast(0))

        val desired = LinkedHashMap<String, Pair<ClipSpec, Role>>()
        keptActive.forEach { desired[it.id] = it to Role.ACTIVE }
        keptPreroll.forEach { desired[it.id] = it to Role.PREROLL }

        // A resident decoder whose clip now points at a DIFFERENT source file (relink / replace)
        // is useless: close it and treat the clip as not resident so it is re-opened.
        val stale = resident.values
            .filter { r -> desired[r.clip.id]?.first?.mediaKey?.let { it != r.clip.mediaKey } == true }
            .map { it.clip.id }
            .toSet()
        val live = resident.filterKeys { it !in stale }

        // handoffs: a needed-but-missing clip inherits a parked decoder of the same stream
        val handoffs = ArrayList<Handoff>()
        val consumedDonors = HashSet<String>()
        for ((id, pair) in desired) {
            if (id in live) continue
            val b = pair.first
            val donor = live.values
                .filter { it.clip.id !in desired && it.clip.id !in consumedDonors }
                .filter { it.clip.mediaKey == b.mediaKey && it.clip.speed == b.speed }
                .filter { kotlin.math.abs(it.clip.sourceOutUs - b.sourceInUs) <= contiguityToleranceUs }
                .filter { kotlin.math.abs(it.lastSourceUs - it.clip.sourceOutUs) <= parkedNearEndUs }
                .minByOrNull { kotlin.math.abs(it.clip.sourceOutUs - b.sourceInUs) }
            if (donor != null) {
                consumedDonors += donor.clip.id
                handoffs += Handoff(donor.clip.id, b)
            }
        }
        val handedTo = handoffs.map { it.to.id }.toSet()

        // what to open
        val open = desired.values
            .filter { (c, _) -> c.id !in live && c.id !in handedTo }
            .map { (c, role) -> Open(c, role) }

        // keep warm / evict (final resident count <= cap by construction) Donors are renamed into
        // their handoff target, so they are neither closed nor "warm".
        val close = ArrayList<String>(stale)
        var spare = cap - desired.size
        val warmCandidates = live.values
            .filter { it.clip.id !in desired && it.clip.id !in consumedDonors }
            .sortedByDescending { it.lastUsedMs }
        for (r in warmCandidates) {
            val fresh = nowMs - r.lastUsedMs <= warmGraceMs
            if (spare > 0 && fresh) spare-- else close += r.clip.id
        }

        return Plan(
            open = open,
            handoffs = handoffs,
            close = close.distinct(),
            refused = refused,
            active = keptActive.map { it.id },
            prerolling = keptPreroll.map { it.id },
        )
    }
}
