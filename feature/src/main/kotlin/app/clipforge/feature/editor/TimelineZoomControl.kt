package app.clipforge.feature.editor

/** The timeline's zoom state and its three controls (stepper, fit, pinch), passed as one unit. */
internal class TimelineZoomControl(
    val zoom: Float,
    val onStep: (zoomIn: Boolean) -> Unit,
    val onFit: () -> Unit,
    val onPinch: (factor: Float) -> Unit,
)
