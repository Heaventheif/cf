package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AacEncoderPlanTest {

    @Test
    fun firstAttemptIsTheHistoricalConfiguration() {
        val a = AacEncoderPlan.attempts.first()
        assertEquals(128_000, a.bitRate)
        assertEquals(16 * 1024, a.maxInputSize)
        assertTrue(!a.profileLc)
    }

    @Test
    fun attemptsAreDistinctAndIncludeAVariantWithoutMaxInputAndOneWithLc() {
        val list = AacEncoderPlan.attempts
        assertEquals(list.size, list.toSet().size)
        assertTrue(list.any { it.maxInputSize == null && !it.profileLc })
        assertTrue(list.any { it.profileLc })
        assertEquals(list.size, list.map { it.label }.toSet().size)
    }

    @Test
    fun candidateOrder_defaultFirst_thenStockEncoders_thenTheRest_noDuplicates() {
        val device = listOf("c2.mtk.aac.encoder", "c2.android.aac.encoder", "OMX.foo.aac.encoder")
        val order = AacEncoderPlan.candidateOrder(device)
        assertNull(order.first())
        assertEquals("c2.android.aac.encoder", order[1])
        assertEquals(listOf(null, "c2.android.aac.encoder", "c2.mtk.aac.encoder", "OMX.foo.aac.encoder"), order)
    }

    @Test
    fun candidateOrder_withNoListedEncoders_stillTriesTheSystemDefault() {
        assertEquals(listOf<String?>(null), AacEncoderPlan.candidateOrder(emptyList()))
    }

    @Test
    fun summarize_isBounded() {
        assertEquals("no AAC encoder available", AacEncoderPlan.summarize(emptyList()))
        assertEquals("a; b", AacEncoderPlan.summarize(listOf("a", "b")))
        assertEquals("a; b; c; +2 more", AacEncoderPlan.summarize(listOf("a", "b", "c", "d", "e")))
    }
}
