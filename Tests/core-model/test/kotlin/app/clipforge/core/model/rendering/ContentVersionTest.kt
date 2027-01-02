package app.clipforge.core.model.rendering

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** ContentVersion: stable 64-bit digest that separates values of different types. */
class ContentVersionTest {

    @Test
    fun `same parts give the same version and different parts differ`() {
        val a = ContentVersion.of("text", 12, 1.5f, true, null)
        assertEquals(a, ContentVersion.of("text", 12, 1.5f, true, null))
        assertNotEquals(a, ContentVersion.of("text", 12, 1.5f, false, null))
        assertNotEquals(a, ContentVersion.of("text", 13, 1.5f, true, null))
        assertNotEquals(a, ContentVersion.of("Text", 12, 1.5f, true, null))
        assertNotEquals(ContentVersion.of("ab"), ContentVersion.of("ba"))
    }

    @Test
    fun `scalar types with equal bit patterns no longer collide`() {
        // Before the type tag every one of these absorbed the same 64-bit word.
        assertNotEquals(ContentVersion.of(1), ContentVersion.of(1L))
        assertNotEquals(ContentVersion.of(0), ContentVersion.of(0L))
        assertNotEquals(ContentVersion.of(false), ContentVersion.of(0))
        assertNotEquals(
            ContentVersion.of(1.4012985e-45f),
            ContentVersion.of(1),
        ) // Float raw bits == 1
        assertNotEquals(ContentVersion.of(null), ContentVersion.of(0x5851F42D4C957F2DL))
        assertNotEquals(ContentVersion.of(null), ContentVersion.of(false))
        assertNotEquals(ContentVersion.of(listOf(1, 2)), ContentVersion.of(listOf(1L, 2L)))
    }

    @Test
    fun `collections depend on order and structure`() {
        assertNotEquals(ContentVersion.of(listOf(1, 2)), ContentVersion.of(listOf(2, 1)))
        assertNotEquals(ContentVersion.of(listOf(1, 2)), ContentVersion.of(listOf(1, 2, 3)))
        assertNotEquals(ContentVersion.of(mapOf("a" to 1)), ContentVersion.of(mapOf("a" to 2)))
        assertNotEquals(ContentVersion.of(listOf(1)), ContentVersion.of(1))
        assertNotEquals(ContentVersion.of(listOf("a")), ContentVersion.of("a"))
    }

    @Test
    fun `all bits avalanche`() {
        val base = ContentVersion.of(0L)
        assertNotEquals(base, ContentVersion.of(1L))
        assertNotEquals(base, ContentVersion.of(1L shl 32))
        assertNotEquals(base, ContentVersion.of(Long.MIN_VALUE))
    }
}
