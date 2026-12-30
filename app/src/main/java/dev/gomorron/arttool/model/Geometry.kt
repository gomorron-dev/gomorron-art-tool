package dev.gomorron.arttool.model

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** p -> (a -b; b a) p + t : rotation, uniform scale and translation. */
data class Similarity(val a: Float = 1f, val b: Float = 0f, val tx: Float = 0f, val ty: Float = 0f) {
    fun map(p: Pt) = Pt(a * p.x - b * p.y + tx, b * p.x + a * p.y + ty)
    val scale get() = hypot(a, b)
    val degrees get() = (atan2(b, a) * 180.0 / PI).toFloat()

    /** The transform that applies [first], then this one. */
    fun after(first: Similarity): Similarity {
        val t = map(Pt(first.tx, first.ty))
        return Similarity(a * first.a - b * first.b, b * first.a + a * first.b, t.x, t.y)
    }

    fun inverse(): Similarity {
        val d = a * a + b * b
        val ia = a / d
        val ib = -b / d
        return Similarity(ia, ib, -(ia * tx - ib * ty), -(ib * tx + ia * ty))
    }

    companion object {
        val IDENTITY = Similarity()
    }
}

object Geometry {
    /** Guide corners in view pixels: top-left, top-right, bottom-right, bottom-left. */
    fun quad(p: Placement, imageW: Int, imageH: Int, viewW: Float, viewH: Float): List<Pt> {
        val long = min(viewW, viewH) * p.scale
        val aspect = imageW.toFloat() / imageH
        val w = if (aspect >= 1f) long else long * aspect
        val h = if (aspect >= 1f) long / aspect else long
        val r = p.rotation * PI.toFloat() / 180f
        val c = cos(r)
        val s = sin(r)
        val center = center(p, viewW, viewH)
        val base = listOf(Pt(-w / 2, -h / 2), Pt(w / 2, -h / 2), Pt(w / 2, h / 2), Pt(-w / 2, h / 2))
        return base.mapIndexed { i, q ->
            val l = q + p.corners.getOrElse(i) { Pt() } * long
            Pt(l.x * c - l.y * s, l.x * s + l.y * c) + center
        }
    }

    fun center(p: Placement, viewW: Float, viewH: Float): Pt {
        val u = min(viewW, viewH)
        return Pt(viewW / 2 + p.x * u, viewH / 2 + p.y * u)
    }

    /** Image pixel corners in the order that lands on [quad]; mirroring swaps the image, never the frame. */
    fun imageCorners(p: Placement, w: Int, h: Int): List<Pt> {
        val l = if (p.flipH) w.toFloat() else 0f
        val r = w - l
        val t = if (p.flipV) h.toFloat() else 0f
        val b = h - t
        return listOf(Pt(l, t), Pt(r, t), Pt(r, b), Pt(l, b))
    }

    /** One step of a drag, pinch and twist around [centroid], all in view pixels. */
    fun gesture(p: Placement, centroid: Pt, pan: Pt, zoom: Float, degrees: Float, viewW: Float, viewH: Float): Placement {
        val scale = (p.scale * zoom).coerceIn(Placement.MIN_SCALE, Placement.MAX_SCALE)
        val z = scale / p.scale
        val r = degrees * PI.toFloat() / 180f
        val d = center(p, viewW, viewH) - centroid
        val c = centroid + Pt(d.x * cos(r) - d.y * sin(r), d.x * sin(r) + d.y * cos(r)) * z + pan
        return at(p, c, viewW, viewH).copy(scale = scale, rotation = normalize(p.rotation + degrees))
    }

    /** Folds a paper-following transform into the placement so unlocking does not make the guide jump. */
    fun absorb(p: Placement, t: Similarity, viewW: Float, viewH: Float): Placement =
        at(p, t.map(center(p, viewW, viewH)), viewW, viewH)
            .copy(scale = p.scale * t.scale, rotation = normalize(p.rotation + t.degrees))

    /** Moves perspective corner [index] by a drag in view pixels. */
    fun dragCorner(p: Placement, index: Int, drag: Pt, viewW: Float, viewH: Float): Placement {
        val long = min(viewW, viewH) * p.scale
        val r = -p.rotation * PI.toFloat() / 180f
        val local = Pt(drag.x * cos(r) - drag.y * sin(r), drag.x * sin(r) + drag.y * cos(r)) * (1 / long)
        val moved = p.copy(corners = p.corners.mapIndexed { i, c -> if (i == index) c + local else c })
        // A folded quad has no usable projection, so refuse the step that would create one.
        return if (isConvex(quad(moved, 1000, 1000, viewW, viewH))) moved else p
    }

    fun isConvex(q: List<Pt>): Boolean {
        var sign = 0
        for (i in q.indices) {
            val a = q[i]
            val b = q[(i + 1) % q.size]
            val c = q[(i + 2) % q.size]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross * cross < 1f) return false
            val s = if (cross > 0) 1 else -1
            if (sign != 0 && s != sign) return false
            sign = s
        }
        return true
    }

    fun normalize(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** Guide width and height on the paper in millimetres, or null before calibration. */
    fun paperSizeMm(s: TraceSettings, imageW: Int, imageH: Int): Pair<Float, Float>? {
        val perMm = perMm(s) ?: return null
        val long = s.placement.scale / perMm
        return if (imageW >= imageH) long to long * imageH / imageW else long * imageW / imageH to long
    }

    /** Scale that makes the guide [widthMm] wide on the paper. */
    fun scaleForWidthMm(s: TraceSettings, widthMm: Float, imageW: Int, imageH: Int): Float? {
        val perMm = perMm(s) ?: return null
        val longMm = if (imageW >= imageH) widthMm else widthMm * imageH / imageW
        return (longMm * perMm).coerceIn(Placement.MIN_SCALE, Placement.MAX_SCALE)
    }

    private fun perMm(s: TraceSettings): Float? =
        s.calibration.takeIf { it.unitsPerMm > 0 && it.zoom > 0 }?.let { it.unitsPerMm * s.camera.zoom / it.zoom }

    /** Source-image fractions to fractions of the cropped and turned image, and back. */
    fun toCropped(p: Pt, crop: Crop, turns: Int): Pt {
        val x = (p.x - crop.left) / (crop.right - crop.left)
        val y = (p.y - crop.top) / (crop.bottom - crop.top)
        return when (turns.mod(4)) {
            1 -> Pt(1 - y, x)
            2 -> Pt(1 - x, 1 - y)
            3 -> Pt(y, 1 - x)
            else -> Pt(x, y)
        }
    }

    fun fromCropped(p: Pt, crop: Crop, turns: Int): Pt {
        val q = when (turns.mod(4)) {
            1 -> Pt(p.y, 1 - p.x)
            2 -> Pt(1 - p.x, 1 - p.y)
            3 -> Pt(1 - p.y, p.x)
            else -> p
        }
        return Pt(crop.left + q.x * (crop.right - crop.left), crop.top + q.y * (crop.bottom - crop.top))
    }

    private fun at(p: Placement, center: Pt, viewW: Float, viewH: Float): Placement {
        val u = min(viewW, viewH)
        // The centre stays on screen so the guide can never be lost.
        val limX = viewW / u / 2
        val limY = viewH / u / 2
        return p.copy(
            x = ((center.x - viewW / 2) / u).coerceIn(-limX, limX),
            y = ((center.y - viewH / 2) / u).coerceIn(-limY, limY),
        )
    }
}

/** Undo and redo. Rapid edits with the same key (one slider drag) become a single step. */
class History<T>(private val limit: Int = 60, private val mergeMs: Long = 900) {
    private val undo = ArrayDeque<T>()
    private val redo = ArrayDeque<T>()
    private var lastKey: String? = null
    private var lastAt = 0L

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun record(before: T, key: String, now: Long) {
        if (key != lastKey || now - lastAt > mergeMs || undo.isEmpty()) {
            undo.addLast(before)
            if (undo.size > limit) undo.removeFirst()
        }
        redo.clear()
        lastKey = key
        lastAt = now
    }

    fun undo(current: T): T? = undo.removeLastOrNull()?.also { redo.addLast(current); lastKey = null }
    fun redo(current: T): T? = redo.removeLastOrNull()?.also { undo.addLast(current); lastKey = null }
    fun clear() {
        undo.clear()
        redo.clear()
        lastKey = null
    }
}
