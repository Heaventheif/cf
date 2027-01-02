package app.clipforge.data.settings

import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.settings.AppSettingsDefaults

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure-logic checks on settings defaults (DataStore itself needs instrumentation). */
class AppSettingsTest {
    @Test
    fun defaults_followProductDecisions() {
        assertEquals(AppSettings.ThemeMode.AUTO, AppSettingsDefaults.THEME_MODE)
        assertEquals("emerald", AppSettingsDefaults.ACCENT_ID)   // decision #59
        assertEquals(AppSettings.PreviewQuality.MEDIUM, AppSettingsDefaults.PREVIEW_QUALITY)
        assertEquals(AppSettings.PerformanceMode.BALANCED, AppSettingsDefaults.PERFORMANCE_MODE)
    }
}
