package app.clipforge.core.model.feature

/**
 * In-process registry for features, tools, effects and transitions. String ids + metadata; no
 * external plugins are ever loaded (offline product rule).
 */
object FeatureRegistry {

    enum class Kind { EFFECT, TRANSITION, TOOL, EXPORT_PATH }

    data class FeatureInfo(
        val id: String,
        val kind: Kind,
        val displayName: String,
        val parameters: Map<String, ParameterSpec> = emptyMap(),
    )

    data class ParameterSpec(
        val key: String,
        val displayName: String,
        val min: Double,
        val max: Double,
        val default: Double,
    )

    private val features = LinkedHashMap<String, FeatureInfo>()

    fun register(info: FeatureInfo) {
        require(info.id.isNotBlank()) { "feature id must not be blank" }
        features[info.id] = info
    }

    fun get(id: String): FeatureInfo? = features[id]

    fun all(): List<FeatureInfo> = features.values.toList()

    fun byKind(kind: Kind): List<FeatureInfo> = features.values.filter { it.kind == kind }

    fun clear() = features.clear()

    // Built-in baseline registrations (plan DERIVED from the schema)

    /**
     * The effect list is DERIVED from [EffectParameterSchema] — the single definition of ids,
     * display names, parameter keys, ranges and defaults. Ids and serialized names are unchanged —
     * saved projects load exactly as before.
     */
    fun registerDefaults() {
        registerEffectDefaults()
        registerTransitionDefaults()
    }

    /** Every effect of the schema (ids, names and parameter specs carried over verbatim). */
    fun registerEffectDefaults() {
        for (spec in EffectParameterSchema.all) {
            register(
                FeatureInfo(
                    id = spec.typeId,
                    kind = Kind.EFFECT,
                    displayName = spec.displayName,
                    parameters = spec.params.associate { p ->
                        p.key to ParameterSpec(p.key, p.displayName, p.min, p.max, p.default)
                    },
                ),
            )
        }
    }

    /** Every transition of the transition catalog (one duration parameter each). */
    fun registerTransitionDefaults() {
        for (spec in app.clipforge.core.model.transition.TransitionCatalog.all) {
            register(
                FeatureInfo(
                    id = spec.typeId,
                    kind = Kind.TRANSITION,
                    displayName = spec.displayName,
                    parameters = mapOf(
                        "durationMs" to ParameterSpec("durationMs", "Duration (ms)", 100.0, 2000.0, 500.0),
                    ),
                ),
            )
        }
    }
}
