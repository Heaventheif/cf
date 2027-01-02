package app.clipforge.core.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ThemeProductionTest: production coverage for the :core-ui theme contract — the accent
 * palette invariants Settings and both themes rely on.
 */
class ThemeProductionTest {

    @Test
    fun accentIdsAreUniqueAndNamesNotBlank() {
        val ids = AccentPalettes.map { it.id }
        assertEquals(AccentPalettes.size, ids.toSet().size)
        AccentPalettes.forEach { assertTrue(it.displayName.isNotBlank()) }
    }

    @Test
    fun unknownAccentIdFallsBackToTheProductDefault() {
        assertEquals(EmeraldAccent, accentById("does-not-exist"))
        assertEquals(EmeraldAccent, accentById(""))
        assertEquals(OceanAccent, accentById("ocean"))
        assertEquals(EmeraldAccent, accentById("emerald"))
    }

    /** Both theme variants define readable primary/on-primary pairs. */
    @Test
    fun everyAccentDefinesDarkAndLightPairs() {
        AccentPalettes.forEach { accent ->
            assertNotEquals(
                "dark on-primary must contrast the dark primary (${accent.id})",
                accent.darkPrimary,
                accent.darkOnPrimary,
            )
            assertNotEquals(
                "light on-primary must contrast the light primary (${accent.id})",
                accent.lightPrimary,
                accent.lightOnPrimary,
            )
            // Containers never collapse onto their primaries (M3 requires a
            // distinct container tone for every scheme).
            assertNotEquals(accent.darkPrimaryContainer, accent.darkPrimary)
            assertNotEquals(accent.lightPrimaryContainer, accent.lightPrimary)
        }
    }

    /** The product's base surfaces follow the Studio Graphite design spec (2026-12-31). */
    @Test
    fun baseSurfacesMatchTheDesignSpec() {
        assertEquals(Color(0xFF0B0D10), NeutralSurfaceDark)
        assertEquals(Color(0xFF151A21), SurfaceDarkRaised)
        assertEquals(Color(0xFF1C222B), SurfaceDarkOverlay)
        assertEquals(Color(0xFF232B35), SurfaceDarkPeak)
        // Tonal steps must ASCEND with the surface level (cards > background).
        assertTrue(SurfaceDarkRaised.toArgb() > NeutralSurfaceDark.toArgb())
        assertTrue(SurfaceDarkOverlay.toArgb() > SurfaceDarkRaised.toArgb())
    }

    /** Text hierarchy: primary text is near-white, secondary is clearly dimmer. */
    @Test
    fun textHierarchyIsOrdered() {
        assertTrue(TextPrimaryDark.toArgb() > TextSecondaryDark.toArgb())
        // Outline roles are dark greys below even the second surface.
        assertTrue(OutlineDark.toArgb() < OutlineStrongDark.toArgb())
    }

    // Studio redesign the semantic NLE palette (LocalStudioColors).

    /** Functional signals must be distinguishable from each other. */
    @Test
    fun studioFunctionalColorsArePairwiseDistinct() {
        val palettes = listOf(StudioColorsDark, StudioColorsLight)
        palettes.forEach { p ->
            val roles = mapOf(
                "playhead" to p.playhead,
                "snapGuide" to p.snapGuide,
                "rotationHandle" to p.rotationHandle,
                "keyframeDiamond" to p.keyframeDiamond,
                "warning" to p.warning,
            )
            // No two functional roles may collide.
            roles.entries.forEach { (nameA, a) ->
                roles.entries.forEach { (nameB, b) ->
                    if (nameA < nameB) {
                        assertNotEquals("studio colors '$nameA' == '$nameB'", a, b)
                    }
                }
            }
        }
    }

    /** Timeline clip bodies per kind must not collapse onto each other. */
    @Test
    fun studioClipKindFillsAreDistinguishable() {
        listOf(StudioColorsDark, StudioColorsLight).forEach { p ->
            val fills = listOf(
                p.clipVideoFill, p.clipImageFill, p.clipAudioFill,
                p.clipTextFill, p.clipSubtitleFill,
            )
            for (i in fills.indices) {
                for (j in i + 1 until fills.size) {
                    assertNotEquals(fills[i], fills[j])
                }
            }
            // Fill / border pairs stay in the same tonal family (border ≠ fill).
            assertNotEquals(p.clipVideoFill, p.clipVideoBorder)
            assertNotEquals(p.clipAudioFill, p.clipAudioBorder)
        }
    }

    /** The disabled dim keeps SOME visibility without hiding the clip. */
    @Test
    fun studioDisabledAlphaIsVisibleButClearlyDim() {
        listOf(StudioColorsDark.disabledAlpha, StudioColorsLight.disabledAlpha).forEach { a ->
            assertTrue(a > 0.2f)
            assertTrue(a < 0.6f)
        }
    }

    /** Typography split: transport clock readable, micro stays compact. */
    @Test
    fun timecodeScalesAreSplitIntentionally() {
        assertTrue(
            "TimecodeDisplay must be readable at arm's length (>11sp)",
            TimecodeDisplay.fontSize.value > 11f,
        )
        assertTrue(TimecodeDisplay.fontSize.value > TimecodeMicro.fontSize.value)
        assertTrue(TimecodeMicro.fontSize.value >= 10f)
        // The pre-split 9sp style must not be the transport size.
        assertTrue(TimecodeMicro.fontSize.value > 9f)
        // Tool captions were raised above the unreadable 9sp.
        val small = ClipForgeTypography.labelSmall
        assertTrue(small.fontSize.value >= 10.5f)
    }
}
