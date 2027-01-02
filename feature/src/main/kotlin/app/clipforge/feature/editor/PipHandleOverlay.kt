package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import app.clipforge.feature.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.core.ui.theme.TimecodeDisplay
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.rendering.TransientOverride

// Direct on-canvas PiP manipulation: drag to MOVE, corner handle to RESIZE,
// top handle to ROTATE, two-finger pinch/rotate, tap to select/cycle overlapping layers.

/** Which gesture is in flight on the selection frame. */
private enum class PipDragMode { NONE, MOVE, RESIZE, ROTATE, PINCH }

/**
 * Live gesture state of [PipHandleOverlay]: sampled transform seeds, in-flight drag/pinch
 * coordinates, snap guides and the drag-mode state machine. Keeping it out of the composable
 * keeps the composition body small; every field is snapshot state where recomposition reads it.
 */
private class PipGestureController(initial: TransformUi, private val haptics: HapticFeedback) {
    // Live values during a gesture (seeded from the sampled state so the frame never jumps).
    var posX by mutableFloatStateOf(initial.positionX)
    var posY by mutableFloatStateOf(initial.positionY)
    var scl by mutableFloatStateOf(initial.scale)
    var rot by mutableFloatStateOf(initial.rotationDegrees)
    var mode by mutableStateOf(PipDragMode.NONE)
    // Magnetic snap: the guide POSITION caught on each axis (null = free) — drawing the guide
    // at the CAUGHT position (center crosshair OR safe margin) instead of always at 0.5 made
    // the 0.1/0.9 safe-margin snaps visible for the first time.
    var snapGuideX by mutableStateOf<Float?>(null)
    var snapGuideY by mutableStateOf<Float?>(null)
    private var lastSnapHaptic = false
    // Magnetic angle snap (rotation gestures): true while the angle sits on a cardinal.
    var angleSnapCaught by mutableStateOf(false)
    private var gestureStart by mutableStateOf(Offset.Zero)
    private var startPos by mutableStateOf(Offset.Zero)      // x,y as fractions
    private var startScale by mutableFloatStateOf(1f)
    private var startRot by mutableFloatStateOf(0f)

    /**
     * Re-syncs the seeds whenever the sampled transform changes AND no gesture is active. The
     * old remember(sel.id, t) re-seeded MID-DRAG too (a transient tick or keyframed playback
     * recomposition wiped the in-flight gesture coordinates despite the mode guard).
     */
    fun syncFrom(t: TransformUi) {
        if (mode == PipDragMode.NONE) {
            posX = t.positionX
            posY = t.positionY
            scl = t.scale
            rot = t.rotationDegrees
        }
    }

    fun livePreview(currentT: TransformUi, viewModel: EditorViewModel, selId: String) {
        val transform = (viewModel.selectedTransform() ?: Transform()).copy(
            positionX = posX.coerceIn(0f, 1f),
            positionY = posY.coerceIn(0f, 1f),
            scale = scl.coerceIn(0.1f, 3f),
            // wrap −180..180: Kotlin's % keeps the sign, so ((rot + 180) % 360) - 180 left angles
            // below −180 unwrapped (−540 stayed −540 → geometry snapped). mod() floors instead.
            rotationDegrees = PipHandleGeometry.normalizeAngleDeg(rot),
            opacity = currentT.opacity,
            fitMode = currentT.fitMode,
            cornerRadius = currentT.cornerRadius,
        )
        viewModel.updateTransient(TransientOverride(selId, transform = transform))
    }

    /** Magnetic alignment: snap near center / safe margins, remember the CAUGHT guide positions. */
    fun applyMagneticSnap() {
        val threshold = 0.012f
        val targetsX = listOf(0.5f, 0.1f, 0.9f)
        val targetsY = listOf(0.5f, 0.1f, 0.9f)
        val nearX = targetsX.firstOrNull { kotlin.math.abs(posX - it) < threshold }
        val nearY = targetsY.firstOrNull { kotlin.math.abs(posY - it) < threshold }
        if (nearX != null) posX = nearX
        if (nearY != null) posY = nearY
        val caught = nearX != null || nearY != null
        if (caught != lastSnapHaptic) {
            if (caught) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            lastSnapHaptic = caught
        }
        snapGuideX = nearX
        snapGuideY = nearY
    }

    /** Magnetic ANGLE snap: cardinals at ±3°, one haptic tick per catch/release. */
    fun applyAngleSnap() {
        // Wrap FIRST: rot accumulates past ±180 across a long gesture (the delta is
        // seam-normalized but the SUM is not) — an unwrapped 181..359 broke both the snap
        // (nothing near ±90/180 by raw distance) and the HUD readout vs the wrapped value
        // livePreview() commits.
        rot = PipHandleGeometry.normalizeAngleDeg(rot)
        val near = CARDINAL_SNAP_ANGLES.firstOrNull {
            kotlin.math.abs(rot - it) <= ANGLE_SNAP_THRESHOLD_DEG
        }
        if (near != null) rot = near
        val caught = near != null
        if (caught != angleSnapCaught) {
            if (caught) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            angleSnapCaught = caught
        }
    }

    /** One-finger drag start: picks the gesture from the touch point in frame-local space. */
    fun beginDrag(
        start: Offset,
        g: PipHandleGeometry.Frame?,
        pinned: Boolean,
        hitPx: Float,
        viewModel: EditorViewModel,
        selId: String,
    ) {
        if (g == null) {
            mode = PipDragMode.NONE
            return
        }
        val rad = Math.toRadians(g.rotDeg.toDouble())
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        // Touch point in the frame's own (unrotated) space.
        val d = start - Offset(g.frameCenter.x, g.frameCenter.y)
        val local = Offset(d.x * cos + d.y * sin, -d.x * sin + d.y * cos)
        // Tiny element → smaller hit radius so its handles never swallow the body.
        val hit = kotlin.math.min(hitPx, kotlin.math.min(g.halfW, g.halfH) * 0.7f)
        val nearest = g.handles.minByOrNull { (local - Offset(it.x, it.y)).getDistance() }
        val rotate = !pinned &&
            (local - Offset(g.rotHandle.x, g.rotHandle.y)).getDistance() <= hitPx
        val resize = nearest != null &&
            (local - Offset(nearest.x, nearest.y)).getDistance() <= hit
        val move = !pinned && kotlin.math.abs(local.x) <= g.halfW + hit / 2f &&
            kotlin.math.abs(local.y) <= g.halfH + hit / 2f
        mode = when {
            rotate -> PipDragMode.ROTATE
            resize -> PipDragMode.RESIZE
            move -> PipDragMode.MOVE
            else -> PipDragMode.NONE
        }
        if (mode != PipDragMode.NONE) viewModel.beginTransient(selId)
        gestureStart = start
        startPos = Offset(posX, posY)
        startScale = scl
        startRot = rot
    }

    /** One-finger drag update: move / resize / rotate the live frame. */
    fun drag(
        change: PointerInputChange,
        s: IntSize,
        currentT: TransformUi,
        viewModel: EditorViewModel,
        selId: String,
    ) {
        if (mode == PipDragMode.NONE) return
        change.consume()
        // TOP-DOWN pivot — positionY = 0 is the canvas TOP; vertical drags ADD dy (dragging down moves
        // the layer down on screen).
        val pivot = Offset(startPos.x * s.width, startPos.y * s.height)
        when (mode) {
            PipDragMode.MOVE -> {
                val delta = PipHandleGeometry.moveDelta(
                    change.position.x - gestureStart.x,
                    change.position.y - gestureStart.y,
                    s.width.toFloat(), s.height.toFloat(),
                )
                posX = (startPos.x + delta.x).coerceIn(0f, 1f)
                posY = (startPos.y + delta.y).coerceIn(0f, 1f)
                applyMagneticSnap()
            }
            PipDragMode.RESIZE -> {
                val c = Offset(posX * s.width, posY * s.height)
                scl = PipHandleGeometry.scaledDistance(
                    (gestureStart - pivot).getDistance(),
                    (change.position - c).getDistance(),
                    startScale,
                ).coerceIn(0.1f, 3f)
            }
            PipDragMode.ROTATE -> {
                val c = Offset(posX * s.width, posY * s.height)
                val a0 = PipHandleGeometry.angleDeg(gestureStart.x - c.x, gestureStart.y - c.y)
                val a1 = PipHandleGeometry.angleDeg(change.position.x - c.x, change.position.y - c.y)
                rot = startRot + PipHandleGeometry.rotationDelta(a0, a1)
                applyAngleSnap()
            }
            else -> Unit
        }
        livePreview(currentT, viewModel, selId)
    }

    fun endDrag(viewModel: EditorViewModel) {
        if (mode != PipDragMode.NONE) viewModel.commitTransient()
        mode = PipDragMode.NONE
        snapGuideX = null
        snapGuideY = null
    }

    fun cancelDrag(currentT: TransformUi, viewModel: EditorViewModel) {
        if (mode != PipDragMode.NONE) {
            viewModel.cancelTransient()
            posX = currentT.positionX; posY = currentT.positionY
            scl = currentT.scale; rot = currentT.rotationDegrees
        }
        mode = PipDragMode.NONE
        snapGuideX = null
        snapGuideY = null
    }
}

/**
 * Two-finger pinch/rotate on the selected layer: runs at the Initial pass and consumes once a
 * second finger lands, so the one-finger drag never sees the gesture.
 */
private suspend fun PointerInputScope.detectPipPinch(
    gesture: PipGestureController,
    selId: String,
    viewModel: EditorViewModel,
    pinned: () -> Boolean,
    currentT: () -> TransformUi,
) {
    // awaitEachGesture/awaitFirstDown are EXTENSIONS on AwaitPointerEventScope — they must be
    // called unqualified (imports at the top), like TimelineView's pinchToZoom.
    awaitEachGesture {
        awaitFirstDown(
            requireUnconsumed = false, pass = PointerEventPass.Initial,
        )
        var prevDist = 0f
        var prevAngle = 0f
        var gestureScale = 1f
        var gestureAngle = 0f
        var pinchActive = false
        var startSclLocal = 0f
        var startRotLocal = 0f
        var done = false
        while (!done) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                val p0 = pressed[0].position
                val p1 = pressed[1].position
                val d = (p0 - p1).getDistance()
                val a = PipHandleGeometry.angleDeg(p0.x - p1.x, p0.y - p1.y)
                if (!pinchActive) {
                    pinchActive = true
                    gestureScale = 1f
                    gestureAngle = 0f
                    startSclLocal = gesture.scl
                    startRotLocal = gesture.rot
                    gesture.mode = PipDragMode.PINCH
                    viewModel.beginTransient(selId)
                }
                if (prevDist > 0f && d > 0f) gestureScale *= d / prevDist
                if (prevDist > 0f) gestureAngle += PipHandleGeometry.rotationDelta(prevAngle, a)
                prevDist = d
                prevAngle = a
                gesture.scl = (startSclLocal * gestureScale).coerceIn(0.1f, 3f)
                if (!pinned()) {
                    gesture.rot = startRotLocal + gestureAngle
                    gesture.applyAngleSnap()
                }
                gesture.livePreview(currentT(), viewModel, selId)
                event.changes.forEach { it.consume() }
            } else if (pinchActive) {
                // Dropped below two fingers: the pinch is over — commit even if ONE finger is still down (the
                // remaining finger may start a fresh one-finger drag).
                viewModel.commitTransient()
                gesture.mode = PipDragMode.NONE
                done = true
            }
            if (event.changes.none { it.pressed }) done = true
        }
    }
}

/**
 * On-canvas manipulation of the selected layer: drag to move, handles to resize / rotate,
 * two-finger pinch. The frame and its handles are drawn ONLY while [handlesVisible] — the
 * Transform tool is open — so a plain selection never puts a frame over the preview; outside
 * that mode the overlay is just the tap layer that selects whatever is under the finger.
 */
@Composable
internal fun PipHandleOverlay(
    state: UiState,
    viewModel: EditorViewModel,
    canvasAspect: Float,
    handlesVisible: Boolean = true,
) {
    val t = state.selectedTransformUi
    val sel = state.selectedClip
    if (t == null || sel == null || !showsFrame(sel.kind, handlesVisible)) {
        CanvasTapLayer(viewModel)
        return
    }

    // M21: the pointerInput lambdas are keyed on sel.id only, so they keep the first composition's
    // `t`. currentT always reads the LATEST sampled transform (opacity/corner/position edits made
    // while the clip stays selected must not be overwritten by stale drag values).
    val currentT by rememberUpdatedState(t)
    // The canvas clip can be resized but never moved or rotated.
    val pinned by rememberUpdatedState(sel.id == state.canvasClipId)
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val studio = LocalStudioColors.current
    // Seeded ONCE per SELECTION (remember(sel.id)); LaunchedEffect(t) re-syncs the seeds
    // whenever the sampled transform changes AND no gesture is active.
    val gesture = remember(sel.id) { PipGestureController(t, haptics) }
    LaunchedEffect(t) { gesture.syncFrom(t) }

    val padPx = with(density) { TEXT_FRAME_PAD_DP.dp.toPx() }
    val minHalfPx = with(density) { FRAME_MIN_HALF_DP.dp.toPx() }
    val rotOffsetPx = with(density) { ROT_HANDLE_OFFSET_DP.dp.toPx() }
    val hitPx = with(density) { HANDLE_HIT_RADIUS_DP.dp.toPx() }

    // LIVE geometry (follows posX/scl/rot while dragging).
    val s0 = canvasSize
    val geom = if (s0 == IntSize.Zero) null else PipHandleGeometry.frameGeometry(
        viewW = s0.width.toFloat(),
        viewH = s0.height.toFloat(),
        posX = gesture.posX, posY = gesture.posY, scale = gesture.scl, rotDeg = gesture.rot,
        sourceAspect = t.sourceAspect, fitMode = t.fitMode, canvasAspect = canvasAspect,
        contentRect = t.contentRect, isText = t.isText, cornerRadius = t.cornerRadius,
        padPx = padPx, minHalfPx = minHalfPx, rotOffsetPx = rotOffsetPx,
    )
    val geomState = rememberUpdatedState(geom)

    val frameColor = studio.playhead
    val rotColor = studio.rotationHandle   // distinct from the frame

    Box(modifier = Modifier
        .fillMaxSize()
        .onSizeChanged { canvasSize = it }
        // Two-finger pinch/rotate on the selected layer: runs at the Initial pass and
        // consumes once a second finger lands, so the one-finger drag below never sees the gesture.
        .pointerInput(sel.id) {
            detectPipPinch(gesture, sel.id, viewModel, { pinned }, { currentT })
        }
        // Tap: select/cycle overlapping layers at the point; empty → deselect.
        .pointerInput(sel.id) {
            detectTapGestures { tap ->
                val s = canvasSize.takeIf { it != IntSize.Zero } ?: return@detectTapGestures
                viewModel.tapLayerAtCanvasPoint(
                    x = (tap.x / s.width).coerceIn(0f, 1f),
                    y = (tap.y / s.height).coerceIn(0f, 1f),
                )
            }
        }
        // One-finger frame gestures: move / resize / rotate via the handles.
        .pointerInput(sel.id) {
            detectDragGestures(
                onDragStart = { start ->
                    gesture.beginDrag(start, geomState.value, pinned, hitPx, viewModel, sel.id)
                },
                onDrag = { change, _ ->
                    val s = canvasSize.takeIf { it != IntSize.Zero } ?: size
                    gesture.drag(change, s, currentT, viewModel, sel.id)
                },
                onDragEnd = { gesture.endDrag(viewModel) },
                onDragCancel = { gesture.cancelDrag(currentT, viewModel) },
            )
        },
    ) {
        val g = geom
        if (g != null) {
            PipSelectionCanvas(
                g = g,
                pinned = pinned,
                frameColor = frameColor,
                rotColor = rotColor,
                snapGuideX = gesture.snapGuideX,
                snapGuideY = gesture.snapGuideY,
                studio = studio,
            )
            PipGestureHud(
                mode = gesture.mode,
                posX = gesture.posX,
                posY = gesture.posY,
                scl = gesture.scl,
                rot = gesture.rot,
                angleSnapCaught = gesture.angleSnapCaught,
                studio = studio,
            )
        }
    }
}

/** True when the frame with its handles may be drawn: the Transform tool is open on a layer. */
private fun showsFrame(kind: String, handlesVisible: Boolean): Boolean =
    handlesVisible && isPipLayer(kind)

/** True when [kind] is a layer type that gets on-canvas PiP handles. */
private fun isPipLayer(kind: String): Boolean =
    kind == "video" || kind == "image" || kind == "overlay" || kind == "text" || kind == "subtitle"

/** Tap layer for the preview in every mode: selects the layer under the finger (empty = deselect). */
@Composable
private fun CanvasTapLayer(viewModel: EditorViewModel) {
    // Without ANY installed gesture, tapping a video/text/overlay layer directly on the canvas
    // did nothing until it was selected from the timeline first. The canvas stays tappable in
    // every mode — tap selects the layer under the finger (empty space deselects) via the same
    // hit-test used while a frame is shown.
    val layerTapDescription = stringResource(R.string.a11y_preview_layer_tap)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = layerTapDescription }
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    viewModel.tapLayerAtCanvasPoint(
                        x = (tap.x / size.width).coerceIn(0f, 1f),
                        y = (tap.y / size.height).coerceIn(0f, 1f),
                    )
                }
            },
    )
}

/** Draws the PiP selection frame, magnetic guides, rotation stem and resize handles. */
@Composable
private fun PipSelectionCanvas(
    g: PipHandleGeometry.Frame,
    pinned: Boolean,
    frameColor: Color,
    rotColor: Color,
    snapGuideX: Float?,
    snapGuideY: Float?,
    studio: app.clipforge.core.ui.theme.StudioColors,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.5.dp.toPx()
        val frameCenter = Offset(g.frameCenter.x, g.frameCenter.y)
        val topLeft = frameCenter - Offset(g.halfW, g.halfH)
        // Magnetic alignment guides AT THE CAUGHT POSITION — the studio snap color,
        // only while snapped (center crosshair OR the 10%/90% safe margins, which were
        // previously snapped invisibly with no line drawn).
        snapGuideX?.let { x ->
            drawLine(
                color = studio.snapGuide.copy(alpha = 0.8f),
                start = Offset(size.width * x, 0f),
                end = Offset(size.width * x, size.height),
                strokeWidth = 1.5.dp.toPx(),
            )
        }
        snapGuideY?.let { y ->
            drawLine(
                color = studio.snapGuide.copy(alpha = 0.8f),
                start = Offset(0f, size.height * y),
                end = Offset(size.width, size.height * y),
                strokeWidth = 1.5.dp.toPx(),
            )
        }
        rotate(g.rotDeg, pivot = frameCenter) {
            // Frame hugging the element.
            drawRoundRect(
                color = frameColor,
                topLeft = topLeft,
                size = androidx.compose.ui.geometry.Size(g.halfW * 2f, g.halfH * 2f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(g.cornerPx),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
            )
            // Stem + rotation handle above the frame — its OWN color.
            if (!pinned) {
                val stemFrom = frameCenter + Offset(0f, -g.halfH)
                val rotPos = frameCenter + Offset(g.rotHandle.x, g.rotHandle.y)
                drawLine(rotColor, stemFrom, rotPos, strokeWidth = stroke)
                drawCircle(rotColor, radius = 9.dp.toPx(), center = rotPos)
                drawCircle(Color.White, radius = 9.dp.toPx(), center = rotPos,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke))
                drawCircle(Color.White, radius = 2.5.dp.toPx(), center = rotPos)
                // Resize handles: round corners, pill-shaped side points.
            }
            g.handles.forEachIndexed { i, h ->
                val c = frameCenter + Offset(h.x, h.y)
                if (i < 4) {
                    drawCircle(Color.White, radius = 6.dp.toPx(), center = c)
                    drawCircle(frameColor, radius = 6.dp.toPx(), center = c,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke))
                } else {
                    val horizontal = h.y != 0f           // top / bottom side point
                    val w = (if (horizontal) 14.dp else 6.dp).toPx()
                    val hh = (if (horizontal) 6.dp else 14.dp).toPx()
                    drawRoundRect(
                        Color.White, topLeft = c - Offset(w / 2f, hh / 2f),
                        size = androidx.compose.ui.geometry.Size(w, hh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                    )
                    drawRoundRect(
                        frameColor, topLeft = c - Offset(w / 2f, hh / 2f),
                        size = androidx.compose.ui.geometry.Size(w, hh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                    )
                }
            }
        }
    }
}

/** Live HUD badge: what the gesture is doing (caught cardinal angle highlighted). */
@Composable
private fun BoxScope.PipGestureHud(
    mode: PipDragMode,
    posX: Float,
    posY: Float,
    scl: Float,
    rot: Float,
    angleSnapCaught: Boolean,
    studio: app.clipforge.core.ui.theme.StudioColors,
) {
    val hud = when (mode) {
        PipDragMode.MOVE -> "X: ${(posX * 100).toInt()}% · Y: ${(posY * 100).toInt()}%"
        PipDragMode.RESIZE, PipDragMode.PINCH -> "%.2f×".format(scl)
        PipDragMode.ROTATE -> "${rot.toInt()}°"
        PipDragMode.NONE -> null
    }
    if (hud != null) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (mode == PipDragMode.ROTATE && angleSnapCaught) {
                        studio.snapGuide.copy(alpha = 0.30f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f)
                    },
                )
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                hud,
                style = TimecodeDisplay,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private const val FRAME_MIN_HALF_DP = 22f      // smallest frame half-size: handles stay usable
private const val TEXT_FRAME_PAD_DP = 6f       // breathing room around the words
private const val HANDLE_HIT_RADIUS_DP = 26f
private const val ROT_HANDLE_OFFSET_DP = 30f

/** Cardinal angles (deg) the rotation snaps to within [ANGLE_SNAP_THRESHOLD_DEG]. */
private val CARDINAL_SNAP_ANGLES = listOf(-180f, -90f, 0f, 90f, 180f)
private const val ANGLE_SNAP_THRESHOLD_DEG = 3f
