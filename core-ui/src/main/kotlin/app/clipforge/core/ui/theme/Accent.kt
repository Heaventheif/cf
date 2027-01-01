package app.clipforge.core.ui.theme

import androidx.compose.ui.graphics.Color

// ClipForge design system — "Studio Graphite".
//
// Dark is the primary identity of a video editor: cool-tinted graphite surfaces in five
// distinct tonal steps (so every sheet, card, chip and field reads as its own layer), near-white
// primary text, a muted secondary text, and ONE accent that means "the thing you are acting on".
// Light is a true counterpart built from the same roles.

// ───────────────────────────────── Dark surfaces ─────────────────────────────────

/** App canvas: the deepest layer behind everything. */
val NeutralSurfaceDark = Color(0xFF0B0D10)
/** Bars, sheets and the tool dock. */
val SurfaceDarkBase = Color(0xFF0F1216)
/** Cards and grouped sections (one step above the sheet). */
val SurfaceDarkRaised = Color(0xFF151A21)
/** Nested elements: chips, inputs, timeline lanes, menu items on hover. */
val SurfaceDarkOverlay = Color(0xFF1C222B)
/** Text fields, the highest-emphasis containers. */
val SurfaceDarkPeak = Color(0xFF232B35)
/** The well behind the preview and the timeline lanes. */
val SurfaceDarkWell = Color(0xFF07090C)

// ───────────────────────────────── Dark text ─────────────────────────────────

val TextPrimaryDark = Color(0xFFF3F5F7)
val TextSecondaryDark = Color(0xFFA7B0BC)
val TextDisabledDark = Color(0xFF5C6672)

val OutlineDark = Color(0xFF262D37)        // hairlines / chip borders
val OutlineStrongDark = Color(0xFF343D49)  // borders that must survive glare

// ───────────────────────────────── Light ─────────────────────────────────

val NeutralSurfaceLight = Color(0xFFF6F7F9)
val SurfaceLightBase = Color(0xFFFFFFFF)
val SurfaceLightRaised = Color(0xFFF1F3F6)
val SurfaceLightOverlay = Color(0xFFE9ECF0)
val SurfaceLightPeak = Color(0xFFDFE4EA)

val TextPrimaryLight = Color(0xFF15181D)
val TextSecondaryLight = Color(0xFF5A6472)

// ───────────────────────────────── Accent ─────────────────────────────────

// Identity accent: Emerald (product decision #59), customizable in Settings (#44).
val EmeraldPrimary = Color(0xFF2ECC71)
val EmeraldOnPrimary = Color(0xFF003319)
val EmeraldPrimaryContainer = Color(0xFF173D2A)
val EmeraldOnPrimaryContainer = Color(0xFFB8F2C8)

/**
 * Accent palette options exposed to Settings (customizable accent, decision #44). Each accent
 * defines the tonal roles Material 3 needs for both dark and light themes.
 */
data class AccentPalette(
    val id: String,
    val displayName: String,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkPrimaryContainer: Color,
    val darkOnPrimaryContainer: Color,
    val lightPrimary: Color,
    val lightOnPrimary: Color,
    val lightPrimaryContainer: Color,
    val lightOnPrimaryContainer: Color,
)

val EmeraldAccent = AccentPalette(
    id = "emerald",
    displayName = "Emerald",
    darkPrimary = EmeraldPrimary,
    darkOnPrimary = EmeraldOnPrimary,
    darkPrimaryContainer = EmeraldPrimaryContainer,
    darkOnPrimaryContainer = EmeraldOnPrimaryContainer,
    lightPrimary = Color(0xFF0A8F4D),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFB8F2C8),
    lightOnPrimaryContainer = Color(0xFF00391C),
)

val OceanAccent = AccentPalette(
    id = "ocean",
    displayName = "Ocean",
    darkPrimary = Color(0xFF4DD8E6),
    darkOnPrimary = Color(0xFF00344F),
    darkPrimaryContainer = Color(0xFF123845),
    darkOnPrimaryContainer = Color(0xFFC5E7FF),
    lightPrimary = Color(0xFF006495),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFC9E6FF),
    lightOnPrimaryContainer = Color(0xFF001E31),
)

val AmethystAccent = AccentPalette(
    id = "amethyst",
    displayName = "Amethyst",
    darkPrimary = Color(0xFFCFBCFF),
    darkOnPrimary = Color(0xFF381E72),
    darkPrimaryContainer = Color(0xFF2A2340),
    darkOnPrimaryContainer = Color(0xFFE9DDFF),
    lightPrimary = Color(0xFF6750A4),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFEADDFF),
    lightOnPrimaryContainer = Color(0xFF21005D),
)

val AmberAccent = AccentPalette(
    id = "amber",
    displayName = "Amber",
    darkPrimary = Color(0xFFFFB868),
    darkOnPrimary = Color(0xFF4A2800),
    darkPrimaryContainer = Color(0xFF3D2A14),
    darkOnPrimaryContainer = Color(0xFFFFDDB8),
    lightPrimary = Color(0xFF8B5000),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFFFDCBC),
    lightOnPrimaryContainer = Color(0xFF2C1600),
)

val AccentPalettes = listOf(EmeraldAccent, OceanAccent, AmethystAccent, AmberAccent)

fun accentById(id: String): AccentPalette = AccentPalettes.firstOrNull { it.id == id } ?: EmeraldAccent

// ───────────────────────────────── Studio semantic palette ─────────────────────────────────
// Functional NLE colors that MUST stay distinct from each other and from the Material
// `primary` / `secondary` / `tertiary` roles.

/** The palette used by [LocalStudioColors]; dark/light variants. */
data class StudioColors(
    /** Playhead + active selection: the accent itself. */
    val playhead: Color,
    /** Magnetic snap guide: high-contrast amber/gold, never == playhead. */
    val snapGuide: Color,
    /** PiP rotation handle: distinct cyan/teal, never == frame border. */
    val rotationHandle: Color,
    /** Keyframe diamonds on the timeline + < ◆ > transport. */
    val keyframeDiamond: Color,
    /** Thermal / memory-pressure warnings (error stays for real failures). */
    val warning: Color,
    /** Clip body fills + borders per timeline kind (studio-muted tones). */
    val clipVideoFill: Color,
    val clipVideoBorder: Color,
    val clipImageFill: Color,
    val clipImageBorder: Color,
    val clipAudioFill: Color,
    val clipAudioBorder: Color,
    val clipTextFill: Color,
    val clipTextBorder: Color,
    val clipSubtitleFill: Color,
    val clipSubtitleBorder: Color,
    /** Disabled-clip dim alpha applied on top of the kind fill. */
    val disabledAlpha: Float = 0.38f,
    /** Timeline lane backgrounds (alternating) and the group separator. */
    val laneA: Color,
    val laneB: Color,
    val laneGroupDivider: Color,
    /** The ruler strip behind the time labels. */
    val rulerBackground: Color,
)

val StudioColorsDark = StudioColors(
    playhead = EmeraldPrimary,
    snapGuide = Color(0xFFFFB300),
    rotationHandle = Color(0xFF38BDF8),
    keyframeDiamond = Color(0xFFFBBF24),
    warning = Color(0xFFF59E0B),
    clipVideoFill = Color(0xFF1F3A30),
    clipVideoBorder = Color(0xFF2F6B54),
    clipImageFill = Color(0xFF2A2840),
    clipImageBorder = Color(0xFF4B4770),
    clipAudioFill = Color(0xFF1C2F3A),
    clipAudioBorder = Color(0xFF2C566B),
    clipTextFill = Color(0xFF3A2F20),
    clipTextBorder = Color(0xFF6B5636),
    clipSubtitleFill = Color(0xFF2F2536),
    clipSubtitleBorder = Color(0xFF554363),
    laneA = Color(0xFF0E1116),
    laneB = Color(0xFF11151B),
    laneGroupDivider = Color(0xFF2A323D),
    rulerBackground = Color(0xFF0B0E12),
)

val StudioColorsLight = StudioColors(
    playhead = Color(0xFF0A8F4D),
    snapGuide = Color(0xFFB45309),
    rotationHandle = Color(0xFF0284C7),
    keyframeDiamond = Color(0xFFCA8A04),
    warning = Color(0xFFEA580C),
    clipVideoFill = Color(0xFFD6EBE0),
    clipVideoBorder = Color(0xFF8FBFA6),
    clipImageFill = Color(0xFFDFDDF0),
    clipImageBorder = Color(0xFFA29DCB),
    clipAudioFill = Color(0xFFD3E4EC),
    clipAudioBorder = Color(0xFF8FB5C8),
    clipTextFill = Color(0xFFEDE2CB),
    clipTextBorder = Color(0xFFBDA574),
    clipSubtitleFill = Color(0xFFE7E0EC),
    clipSubtitleBorder = Color(0xFFB3A3BF),
    laneA = Color(0xFFEDF0F3),
    laneB = Color(0xFFF3F5F7),
    laneGroupDivider = Color(0xFFC9D0D8),
    rulerBackground = Color(0xFFE6EAEF),
)
