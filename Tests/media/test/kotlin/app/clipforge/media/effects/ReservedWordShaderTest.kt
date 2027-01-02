package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.media.rendering.gl.ShaderSources
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * GLSL ES 3.00 reserves words such as `half` and `fixed`. Using one as an identifier compiles on
 * no driver ("L0003: Keyword 'half' is reserved" on a Mali device, 2026-12-31) and, when it sits
 * in the base composition shader, takes the whole preview down. The grammar parser used on the
 * host does not know reserved words, so this test checks every generated shader text for them.
 */
class ReservedWordShaderTest {

    private val reserved = listOf(
        "half", "fixed", "superp", "partition", "active", "common", "partition", "resource", "filter",
        "sizeof", "cast", "namespace", "using", "this", "template", "goto", "inline", "noinline",
        "volatile", "public", "static", "extern", "external", "interface", "long", "short",
        "unsigned", "input", "output", "hvec2", "hvec3", "hvec4", "fvec2", "fvec3", "fvec4",
        "sampler3DRect", "dvec2", "dvec3", "dvec4",
    )

    private fun stripped(shader: String): String =
        shader.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")

    private fun assertNoReservedWords(name: String, shader: String) {
        val code = stripped(shader)
        for (word in reserved) {
            // A declaration (`float half =`) or a use (`half`, `+ half)`) — any identifier use.
            val asIdentifier = Regex("(?<![\\w.])$word(?![\\w])")
            assertFalse("$name uses the reserved word '$word' as an identifier", asIdentifier.containsMatchIn(code))
        }
    }

    @Test
    fun `the base composition shader uses no reserved word`() {
        assertNoReservedWords("plain", ShaderSources.compositionFragmentShader())
    }

    @Test
    fun `no effect shader uses a reserved word`() {
        for (spec in EffectParameterSchema.all) {
            val params = spec.params.associate { it.key to it.default }
            val chain = listOf(EffectInstance(id = "e", typeId = spec.typeId, parameters = params + ("intensity" to 0.5)))
            val generated = EffectShaders.generate(chain)
            assertNoReservedWords(spec.typeId, generated.declarations + "\n" + generated.body)
            assertNoReservedWords("transformer ${spec.typeId}", CustomShaderEffect.fragmentShaderFor(chain))
        }
    }
}
