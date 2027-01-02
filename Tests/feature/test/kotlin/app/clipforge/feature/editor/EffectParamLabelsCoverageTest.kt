package app.clipforge.feature.editor

import org.junit.Assert.assertTrue
import org.junit.Test

/** Every extra video-effect parameter has a localized label. */
class EffectParamLabelsCoverageTest {
    @Test
    fun `every extra parameter key has a localized label`() {
        assertTrue(EffectParamLabels.coversSchema())
    }
}
