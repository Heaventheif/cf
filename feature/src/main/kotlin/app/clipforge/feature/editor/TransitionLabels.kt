package app.clipforge.feature.editor

import app.clipforge.core.model.transition.TransitionCatalog
import app.clipforge.feature.R

/**
 * The ONLY transition-list knowledge that lives in :feature: the compile-time mapping from the
 * catalog's transition type ids to their LOCALIZED string resources.
 */
object TransitionLabels {

    private val labels: Map<String, Int> = mapOf(
        "transition.fade" to R.string.transition_fade,
        "transition.dissolve" to R.string.transition_dissolve,
        "transition.slide" to R.string.transition_slide,
        "transition.zoom" to R.string.transition_zoom,
        "transition.wipe" to R.string.transition_wipe,
        "transition.blur" to R.string.effect_blur,
        "transition.cinematic" to R.string.transition_cinematic,
        "transition.push" to R.string.transition_push,
        "transition.push.up" to R.string.transition_push_up,
        "transition.parallax" to R.string.transition_parallax,
        "transition.whip" to R.string.transition_whip,
        "transition.fastpan" to R.string.transition_fastpan,
        "transition.roll" to R.string.transition_roll,
        "transition.splitpush" to R.string.transition_splitpush,
        "transition.zoom.through" to R.string.transition_zoom_through,
        "transition.zoom.punch" to R.string.transition_zoom_punch,
        "transition.zoom.rotate" to R.string.transition_zoom_rotate,
        "transition.zoom.whip" to R.string.transition_zoom_whip,
        "transition.zoom.pull" to R.string.transition_zoom_pull,
        "transition.zoom.dynamic" to R.string.transition_zoom_dynamic,
        "transition.circle" to R.string.transition_circle,
        "transition.diamond" to R.string.transition_diamond,
        "transition.polygon" to R.string.transition_polygon,
        "transition.iris.open" to R.string.transition_iris_open,
        "transition.iris.close" to R.string.transition_iris_close,
        "transition.wipe.up" to R.string.transition_wipe_up,
        "transition.wipe.diagonal" to R.string.transition_wipe_diagonal,
        "transition.wipe.clock" to R.string.transition_wipe_clock,
        "transition.wipe.radial" to R.string.transition_wipe_radial,
        "transition.wipe.spiral" to R.string.transition_wipe_spiral,
        "transition.checkerboard" to R.string.transition_checkerboard,
        "transition.blinds" to R.string.transition_blinds,
        "transition.shutter" to R.string.transition_shutter,
        "transition.grid" to R.string.transition_grid,
        "transition.crosssplit" to R.string.transition_crosssplit,
        "transition.splitreveal" to R.string.transition_splitreveal,
        "transition.flash" to R.string.transition_flash,
        "transition.lightleak" to R.string.transition_lightleak,
        "transition.filmburn" to R.string.transition_filmburn,
        "transition.glitch" to R.string.transition_glitch,
        "transition.shake" to R.string.transition_shake,
        "transition.vhs" to R.string.transition_vhs,
        "transition.rgb.split" to R.string.transition_rgb_split,
        "transition.chevron" to R.string.transition_chevron,
        "transition.heart" to R.string.transition_heart,
        "transition.star" to R.string.transition_star,
        "transition.honeycomb" to R.string.transition_honeycomb,
        "transition.ellipse" to R.string.transition_ellipse,
        "transition.stripes" to R.string.transition_stripes,
        "transition.zigzag" to R.string.transition_zigzag,
        "transition.barndoor" to R.string.transition_barndoor,
        "transition.barndoor.vertical" to R.string.transition_barndoor_vertical,
        "transition.box.open" to R.string.transition_box_open,
        "transition.box.close" to R.string.transition_box_close,
        "transition.blinds.horizontal" to R.string.transition_blinds_horizontal,
        "transition.triangle" to R.string.transition_triangle,
        "transition.flip" to R.string.transition_flip,
        "transition.spin" to R.string.transition_spin,
        "transition.push.diagonal" to R.string.transition_push_diagonal,
        "transition.crosszoom" to R.string.transition_crosszoom,
        "transition.zoom.spin" to R.string.transition_zoom_spin,
        "transition.signal" to R.string.transition_signal,
        "transition.lensflare" to R.string.transition_lensflare,
    )

    /** Localized label resource for [typeId], or null (the catalog displayName is the fallback). */
    fun labelResOf(typeId: String): Int? = labels[typeId]

    /** Every transition the catalog defines has a localized label. */
    fun coversCatalog(): Boolean = TransitionCatalog.all.all { labelResOf(it.typeId) != null }
}
