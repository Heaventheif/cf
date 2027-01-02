package app.clipforge.core.model.feature

/**
 * EffectCapabilities: the central, model-level capability table declaring which export backend
 * can render each effect type. GL_ONLY: no Transformer rendering exists → the router must
 * force GL.
 */
object EffectCapabilities {

    enum class BackendSupport { TRANSFORMER_NATIVE, TRANSFORMER_CUSTOM_SHADER, GL_ONLY }

    private val support: Map<String, BackendSupport> =
        EffectParameterSchema.all.associate { it.typeId to it.backend }

    /** Backend support for a known effect type, or null when unknown. */
    fun supportFor(typeId: String): BackendSupport? = support[typeId]

    fun isKnown(typeId: String): Boolean = support.containsKey(typeId)

    /** True when the Transformer export path can render this effect type. */
    fun transformerCanRender(typeId: String): Boolean =
        support[typeId]?.let {
            it == BackendSupport.TRANSFORMER_NATIVE || it == BackendSupport.TRANSFORMER_CUSTOM_SHADER
        } == true
}
