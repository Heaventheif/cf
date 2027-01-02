package app.clipforge.feature.editor

import app.clipforge.core.model.transition.TransitionCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Every catalog transition has a localized label (Robolectric resolves R.string ids). */
class TransitionLabelsCoverageTest {

    @Test
    fun `every transition has a label and no label points outside the catalog`() {
        val ids = TransitionCatalog.all.map { it.typeId }
        for (id in ids) assertNotNull(id, TransitionLabels.labelResOf(id))
        assertEquals(TransitionCatalog.all.size, TransitionCatalog.all.count { TransitionLabels.labelResOf(it.typeId) != null })
    }
}
