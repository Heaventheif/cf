package app.clipforge.core.model.serialization

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Nesting limits of a project file: an unknown key may hold anything, but not an abyss. */
class ProjectSerializationDepthTest {

    /** `[depth]` nested objects under one unknown root key: `{"deep":{"deep":{…}}}`. */
    private fun nested(depth: Int): String {
        val text = StringBuilder()
        repeat(depth) { text.append("{\"deep\":") }
        text.append("1")
        repeat(depth) { text.append('}') }
        return text.toString()
    }

    private fun envelopeWith(deepValue: String): String {
        val project = ProjectSerialization.serializeFile(TestProjects.sampleProject("D"))
        // Insert the unknown key as the first member of the project object: unknown keys of the
        // project are what `extras` preserves.
        val at = project.indexOf("\"project\":{")
        check(at >= 0)
        val insertAt = at + "\"project\":{".length
        return project.substring(0, insertAt) + "\"deepRoot\":" + deepValue + "," + project.substring(insertAt)
    }

    @Test
    fun `a deeply nested unknown key is refused with a reason instead of overflowing the stack`() {
        for (depth in listOf(65, 1_000, 100_000)) {
            val raw = envelopeWith(nested(depth))
            try {
                val restored = ProjectSerialization.deserializeFile(raw)
                ProjectSerialization.serializeFile(restored)
                fail("depth $depth must be refused")
            } catch (e: ProjectFormatException) {
                assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("nested"))
            }
        }
    }

    @Test
    fun `a normally nested unknown key still round-trips`() {
        val raw = envelopeWith(nested(40))
        val restored = ProjectSerialization.deserializeFile(raw)
        assertNotNull(restored.extras["deepRoot"])
    }
}
