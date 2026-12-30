package dev.gomorron.arttool.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.gomorron.arttool.AppViewModel
import dev.gomorron.arttool.model.Crop
import dev.gomorron.arttool.model.Geometry
import dev.gomorron.arttool.model.Pt
import kotlin.math.max
import kotlin.math.min
import dev.gomorron.arttool.model.Stroke as BrushStroke

/* Work surfaces for tools that touch the picture itself, away from the camera view. */

enum class CutTool(val label: String) { PICK("Tap backdrop"), ERASE("Erase"), RESTORE("Restore") }

private fun fit(w: Float, h: Float, iw: Float, ih: Float, pad: Float): Rect {
    val k = min((w - 2 * pad) / iw, (h - 2 * pad) / ih).coerceAtLeast(0.01f)
    return Rect(Offset((w - iw * k) / 2, (h - ih * k) / 2), Size(iw * k, ih * k))
}

private fun DrawScope.checker(r: Rect) = clipRect(r.left, r.top, r.right, r.bottom) {
    drawRect(Color(0xFFE9ECE8))
    val s = 10.dp.toPx()
    var y = max(0f, r.top)
    var row = 0
    while (y < min(r.bottom, size.height)) {
        var x = r.left + if (row % 2 == 0) 0f else s
        while (x < min(r.right, size.width)) {
            drawRect(Color(0xFFC9D0CB), Offset(x, y), Size(s, s))
            x += 2 * s
        }
        y += s
        row++
    }
}

@Composable
fun CutoutBench(vm: AppViewModel, tool: CutTool, brush: Float, modifier: Modifier) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    val path = remember { mutableStateListOf<Offset>() }
    val currentTool by rememberUpdatedState(tool)
    val currentBrush by rememberUpdatedState(brush)

    fun area(w: Float, h: Float): Rect? {
        val b = vm.guide?.bitmap ?: return null
        val r = fit(w, h, b.width.toFloat(), b.height.toFloat(), 24f)
        val c = Offset(w / 2, h / 2)
        return Rect(c + (r.topLeft - c) * zoom + shift, r.size * zoom)
    }
    // Brush size on screen, from a radius stored against the uncropped picture.
    fun radius(r: Rect): Float {
        val c = vm.settings.image.crop
        val o = vm.original ?: return 1f
        val cropLong = max((c.right - c.left) * o.width, (c.bottom - c.top) * o.height)
        return currentBrush * max(o.width, o.height) / cropLong * max(r.width, r.height)
    }

    Canvas(
        modifier.clipToBounds().semantics { contentDescription = "Picture. One finger uses the tool, two fingers zoom and move." }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    path.clear()
                    path += down.position
                    var moving = false
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.count { it.pressed } > 1) {
                            moving = true
                            path.clear()
                        }
                        if (e.changes.none { it.pressed }) break
                        if (moving) {
                            val c = e.calculateCentroid(false)
                            if (c != Offset.Unspecified) {
                                val next = (zoom * e.calculateZoom()).coerceIn(1f, 8f)
                                val mid = Offset(size.width / 2f, size.height / 2f)
                                val k = next / zoom
                                shift = if (next == 1f) Offset.Zero else (c - mid) * (1 - k) + shift * k + e.calculatePan()
                                zoom = next
                            }
                        } else if (currentTool != CutTool.PICK) {
                            val p = e.changes[0].position
                            if ((p - path.last()).getDistance() > 3f) path += p
                        }
                        e.changes.forEach { it.consume() }
                    }
                    val r = area(size.width.toFloat(), size.height.toFloat())
                    if (!moving && r != null && path.isNotEmpty()) {
                        val image = vm.settings.image
                        val points = path.map { Geometry.fromCropped(Pt((it.x - r.left) / r.width, (it.y - r.top) / r.height), image.crop, image.quarterTurns) }
                        val cut = image.cutout
                        val next = when (currentTool) {
                            CutTool.PICK -> if (r.contains(path[0])) cut.copy(seeds = cut.seeds + points[0]) else cut
                            else -> cut.copy(strokes = cut.strokes + BrushStroke(points, currentBrush, currentTool == CutTool.ERASE))
                        }
                        vm.edit("cut${down.uptimeMillis}") { it.copy(image = image.copy(cutout = next)) }
                    }
                    path.clear()
                }
            },
    ) {
        drawRect(Mat)
        val g = vm.guide ?: return@Canvas
        val r = area(size.width, size.height) ?: return@Canvas
        checker(r)
        drawImage(
            g.bitmap.asImageBitmap(), dstOffset = IntOffset(r.left.toInt(), r.top.toInt()),
            dstSize = IntSize(r.width.toInt().coerceAtLeast(1), r.height.toInt().coerceAtLeast(1)), filterQuality = FilterQuality.Medium,
        )
        if (currentTool != CutTool.PICK) {
            val color = if (currentTool == CutTool.ERASE) Color(0x99E53935) else Color(0x9900A878)
            val rad = radius(r)
            if (path.size == 1) drawCircle(color, rad, path[0])
            for (i in 1 until path.size) drawLine(color, path[i - 1], path[i], rad * 2, StrokeCap.Round)
        }
    }
}

/** The crop is edited on the turned picture and stored against the original one. */
fun cropToShown(c: Crop, turns: Int): Rect {
    val a = Geometry.toCropped(Pt(c.left, c.top), Crop(), turns)
    val b = Geometry.toCropped(Pt(c.right, c.bottom), Crop(), turns)
    return Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
}

fun cropFromShown(r: Rect, turns: Int): Crop {
    val a = Geometry.fromCropped(Pt(r.left, r.top), Crop(), turns)
    val b = Geometry.fromCropped(Pt(r.right, r.bottom), Crop(), turns)
    return Crop(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
}

@Composable
fun CropBench(vm: AppViewModel, modifier: Modifier) {
    val bitmap = vm.original ?: return
    val turns = vm.settings.image.quarterTurns.mod(4)
    val iw = (if (turns % 2 == 0) bitmap.width else bitmap.height).toFloat()
    val ih = (if (turns % 2 == 0) bitmap.height else bitmap.width).toFloat()
    var grab by remember { mutableStateOf(0 to 0) }
    var key by remember { mutableStateOf("") }
    Canvas(
        modifier.clipToBounds().semantics { contentDescription = "Crop frame. Drag a corner or edge, or drag inside to move it." }
            .pointerInput(turns, bitmap) {
                detectDragGestures(
                    onDragStart = { p ->
                        key = "crop${System.nanoTime()}"
                        val a = fit(size.width.toFloat(), size.height.toFloat(), iw, ih, 28.dp.toPx())
                        val c = cropToShown(vm.settings.image.crop, turns)
                        val x = (p.x - a.left) / a.width
                        val y = (p.y - a.top) / a.height
                        val tx = 32.dp.toPx() / a.width
                        val ty = 32.dp.toPx() / a.height
                        fun side(v: Float, lo: Float, hi: Float, t: Float): Int {
                            val dl = kotlin.math.abs(v - lo)
                            val dh = kotlin.math.abs(v - hi)
                            return if (min(dl, dh) > t) 0 else if (dl < dh) -1 else 1
                        }
                        grab = side(x, c.left, c.right, tx) to side(y, c.top, c.bottom, ty)
                    },
                    onDrag = { change, d ->
                        change.consume()
                        val a = fit(size.width.toFloat(), size.height.toFloat(), iw, ih, 28.dp.toPx())
                        val dx = d.x / a.width
                        val dy = d.y / a.height
                        vm.edit(key) { s ->
                            val c = cropToShown(s.image.crop, turns)
                            val small = 0.05f
                            val r = if (grab == 0 to 0) {
                                c.translate(dx.coerceIn(-c.left, 1 - c.right), dy.coerceIn(-c.top, 1 - c.bottom))
                            } else Rect(
                                if (grab.first < 0) (c.left + dx).coerceIn(0f, c.right - small) else c.left,
                                if (grab.second < 0) (c.top + dy).coerceIn(0f, c.bottom - small) else c.top,
                                if (grab.first > 0) (c.right + dx).coerceIn(c.left + small, 1f) else c.right,
                                if (grab.second > 0) (c.bottom + dy).coerceIn(c.top + small, 1f) else c.bottom,
                            )
                            s.copy(image = s.image.copy(crop = cropFromShown(r, turns)))
                        }
                    },
                )
            },
    ) {
        drawRect(Mat)
        val a = fit(size.width, size.height, iw, ih, 28.dp.toPx())
        checker(a)
        withTransform({
            translate(a.center.x, a.center.y)
            rotate(90f * turns, Offset.Zero)
        }) {
            val w = if (turns % 2 == 0) a.width else a.height
            val h = if (turns % 2 == 0) a.height else a.width
            drawImage(bitmap.asImageBitmap(), dstOffset = IntOffset((-w / 2).toInt(), (-h / 2).toInt()), dstSize = IntSize(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1)))
        }
        val c = cropToShown(vm.settings.image.crop, turns)
        val r = Rect(a.left + c.left * a.width, a.top + c.top * a.height, a.left + c.right * a.width, a.top + c.bottom * a.height)
        val shade = Color(0xB3081A19)
        drawRect(shade, a.topLeft, Size(a.width, r.top - a.top))
        drawRect(shade, Offset(a.left, r.bottom), Size(a.width, a.bottom - r.bottom))
        drawRect(shade, Offset(a.left, r.top), Size(r.left - a.left, r.height))
        drawRect(shade, Offset(r.right, r.top), Size(a.right - r.right, r.height))
        for (i in 1..2) {
            drawLine(Color.White.copy(alpha = 0.5f), Offset(r.left + r.width * i / 3, r.top), Offset(r.left + r.width * i / 3, r.bottom), 1f)
            drawLine(Color.White.copy(alpha = 0.5f), Offset(r.left, r.top + r.height * i / 3), Offset(r.right, r.top + r.height * i / 3), 1f)
        }
        drawRect(Mark, r.topLeft, r.size, style = Stroke(2.dp.toPx()))
        for (p in listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight)) drawCircle(Mark, 9.dp.toPx(), p)
    }
}
