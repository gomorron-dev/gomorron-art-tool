package dev.gomorron.arttool.ui

import android.graphics.Matrix
import android.graphics.Paint
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.gomorron.arttool.AppViewModel
import dev.gomorron.arttool.Corner
import dev.gomorron.arttool.Guide
import dev.gomorron.arttool.camera.CameraRig
import dev.gomorron.arttool.camera.CameraStatus
import dev.gomorron.arttool.model.Geometry
import dev.gomorron.arttool.model.GridStyle
import dev.gomorron.arttool.model.Guides
import dev.gomorron.arttool.model.Pt
import dev.gomorron.arttool.model.Similarity
import dev.gomorron.arttool.model.SteadyMode
import dev.gomorron.arttool.model.TraceSettings
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The live camera. It is one composable shared by setup and Trace Mode, filling the whole window in
 * both, so entering Trace Mode neither restarts the camera nor shifts the guide by a pixel.
 */
@Composable
fun CameraLayer(vm: AppViewModel, rig: CameraRig, view: PreviewView, retry: Int, allowed: Boolean) {
    val owner = LocalLifecycleOwner.current
    val cam = vm.settings.camera
    LaunchedEffect(allowed, retry, cam.steady) { if (allowed) rig.bind(owner, view, cam.steady) }
    val live = rig.status == CameraStatus.Live
    LaunchedEffect(live, cam) { if (live) rig.apply(cam) }
    val follow = vm.settings.locked && cam.steady == SteadyMode.FOLLOW
    LaunchedEffect(follow) { rig.follow(follow) }
    AndroidView({ view }, Modifier.fillMaxSize().background(Color.Black).onSizeChanged {
        rig.viewWidth = it.width.toFloat()
        rig.viewHeight = it.height.toFloat()
    })
}

private class GuidePainter {
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun draw(scope: DrawScope, g: Guide, s: TraceSettings, drift: Similarity, fade: Float) = scope.drawIntoCanvas { c ->
        val b = g.bitmap
        val to = Geometry.quad(s.placement, b.width, b.height, scope.size.width, scope.size.height).map(drift::map)
        val from = Geometry.imageCorners(s.placement, b.width, b.height)
        // Without perspective three corners are enough and keep the matrix free of rounding skew.
        if (matrix.setPolyToPoly(flat(from), 0, flat(to), 0, if (s.placement.hasPerspective) 4 else 3)) {
            paint.alpha = (255 * s.opacity * fade).toInt().coerceIn(0, 255)
            c.nativeCanvas.drawBitmap(b, matrix, paint)
        }
    }

    private fun flat(p: List<Pt>) = FloatArray(8) { if (it % 2 == 0) p[it / 2].x else p[it / 2].y }
}

/** The guide image and nothing else. State is read while drawing, so following the paper costs no recomposition. */
@Composable
fun GuideLayer(vm: AppViewModel, rig: CameraRig, pulseSeconds: Int = 0) {
    val painter = remember { GuidePainter() }
    val fade: State<Float> = if (pulseSeconds > 0) rememberInfiniteTransition(label = "pulse").animateFloat(
        1f, 0f, infiniteRepeatable(tween(pulseSeconds * 500, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
    ) else remember { mutableStateOf(1f) }
    Canvas(Modifier.fillMaxSize()) {
        vm.guide?.let { painter.draw(this, it, vm.settings, rig.drift, fade.value) }
    }
}

/** Alignment aids. Setup only. */
@Composable
fun GuidesLayer(guides: Guides) = Canvas(Modifier.fillMaxSize()) {
    val w = size.width
    val h = size.height
    fun line(a: Offset, b: Offset, strong: Boolean = false) {
        drawLine(Color.Black.copy(alpha = 0.45f), a, b, if (strong) 5f else 3.5f)
        drawLine(if (strong) Mark else Color.White.copy(alpha = 0.8f), a, b, if (strong) 2.5f else 1.3f)
    }
    when (guides.grid) {
        GridStyle.OFF -> Unit
        GridStyle.SQUARES -> {
            val step = minOf(w, h) / guides.divisions
            var k = 0.5f * (guides.divisions % 2)
            while (k * step < maxOf(w, h) / 2) {
                for (s in if (k == 0f) listOf(1) else listOf(-1, 1)) {
                    val x = w / 2 + s * k * step
                    val y = h / 2 + s * k * step
                    if (x in 0f..w) line(Offset(x, 0f), Offset(x, h))
                    if (y in 0f..h) line(Offset(0f, y), Offset(w, y))
                }
                k += 1f
            }
        }
        GridStyle.THIRDS -> for (i in 1..2) {
            line(Offset(w * i / 3, 0f), Offset(w * i / 3, h))
            line(Offset(0f, h * i / 3), Offset(w, h * i / 3))
        }
        GridStyle.DIAGONALS -> {
            line(Offset.Zero, Offset(w, h))
            line(Offset(w, 0f), Offset(0f, h))
        }
    }
    if (guides.center) {
        line(Offset(w / 2, 0f), Offset(w / 2, h), true)
        line(Offset(0f, h / 2), Offset(w, h / 2), true)
        drawCircle(Mark, 14.dp.toPx(), Offset(w / 2, h / 2), style = Stroke(2.5f))
    }
}

/** Frame around the guide, with handles when its perspective is being adjusted. */
@Composable
fun FrameLayer(vm: AppViewModel, rig: CameraRig, handles: Boolean) = Canvas(Modifier.fillMaxSize()) {
    val b = vm.guide?.bitmap ?: return@Canvas
    val q = Geometry.quad(vm.settings.placement, b.width, b.height, size.width, size.height).map(rig.drift::map)
    for (i in 0..3) {
        val p = q[i]
        val n = q[(i + 1) % 4]
        drawLine(Color.Black.copy(alpha = 0.4f), Offset(p.x, p.y), Offset(n.x, n.y), 5f)
        drawLine(Mark, Offset(p.x, p.y), Offset(n.x, n.y), 2f)
    }
    if (handles) for (p in q) {
        drawCircle(Color.Black.copy(alpha = 0.5f), 15.dp.toPx(), Offset(p.x, p.y))
        drawCircle(Mark, 12.dp.toPx(), Offset(p.x, p.y), style = Stroke(3.dp.toPx()))
    }
}

/** Drag, pinch and twist while unlocked; a tap sets the camera's focus. */
@Composable
fun PlaceGestures(vm: AppViewModel, corners: Boolean, onTap: (Offset) -> Unit) {
    val pinning = rememberUpdatedState(corners)
    val tap = rememberUpdatedState(onTap)
    Box(
        Modifier.fillMaxSize().semantics {
            contentDescription = if (vm.settings.locked) "Camera view. The guide is locked." else "Camera view. Drag to move the guide, pinch to resize, twist to rotate."
        }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                val key = "gesture${down.uptimeMillis}"
                val grabbed = vm.guide?.bitmap?.takeIf { pinning.value && !vm.settings.locked }?.let { b ->
                    Geometry.quad(vm.settings.placement, b.width, b.height, w, h)
                        .mapIndexed { i, p -> i to hypot(p.x - down.position.x, p.y - down.position.y) }
                        .minBy { it.second }.takeIf { it.second < 40.dp.toPx() }?.first
                }
                var moved = false
                var travel = Offset.Zero
                var zoomed = 1f
                var turned = 0f
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.changes.any { it.isConsumed }) break
                    if (e.changes.none { it.pressed }) {
                        if (!moved && e.changes.first().uptimeMillis - down.uptimeMillis < 400) tap.value(down.position)
                        break
                    }
                    val pan = e.calculatePan()
                    val zoom = e.calculateZoom()
                    val turn = e.calculateRotation()
                    if (!moved) {
                        travel += pan
                        zoomed *= zoom
                        turned += turn
                        moved = travel.getDistance() > viewConfiguration.touchSlop || abs(zoomed - 1) > 0.02f || abs(turned) > 1.5f
                        if (!moved) continue
                    }
                    // Locked means locked: nothing below this line can run.
                    if (vm.settings.locked) continue
                    if (grabbed != null) {
                        vm.edit(key) { it.copy(placement = Geometry.dragCorner(it.placement, grabbed, Pt(pan.x, pan.y), w, h)) }
                    } else {
                        val c = e.calculateCentroid(useCurrent = false)
                        if (c != Offset.Unspecified) vm.edit(key) {
                            it.copy(placement = Geometry.gesture(it.placement, Pt(c.x, c.y), Pt(pan.x, pan.y), zoom, turn, w, h))
                        }
                    }
                    e.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        },
    )
}

/**
 * Swallows every touch in Trace Mode. The only thing it reacts to is one finger resting in the
 * chosen corner for two seconds. Screen readers get a named exit action instead.
 */
@Composable
fun TraceTouchShield(corner: Corner, onExit: () -> Unit) {
    val exit = rememberUpdatedState(onExit)
    Box(
        Modifier.fillMaxSize().semantics {
            contentDescription = "Tracing view"
            customActions = listOf(CustomAccessibilityAction("Leave Trace Mode") { exit.value(); true })
        }.pointerInput(corner) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val zone = CORNER_ZONE.dp.toPx()
                val left = corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT
                val top = corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT
                fun inside(p: Offset) = (if (left) p.x < zone else p.x > size.width - zone) &&
                    (if (top) p.y < zone else p.y > size.height - zone)
                var valid = inside(down.position)
                try {
                    withTimeout(if (valid) HOLD_MS else Long.MAX_VALUE / 4) {
                        while (true) {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                            // A palm, a second finger or a slide out of the corner is not an exit.
                            if (e.changes.size > 1 || !inside(e.changes[0].position)) valid = false
                            if (e.changes.none { it.pressed }) break
                        }
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    if (valid) exit.value()
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                }
            }
        },
    )
}

const val CORNER_ZONE = 96
const val HOLD_MS = 2000L
