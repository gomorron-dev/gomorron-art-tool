package dev.gomorron.arttool.steady

import dev.gomorron.arttool.model.Pt
import dev.gomorron.arttool.model.Similarity
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Upright grey camera frame. */
class GrayFrame(val width: Int, val height: Int, val v: ByteArray) {
    fun at(x: Int, y: Int) = v[y * width + x].toInt() and 255

    fun sample(x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, width - 1.001f)
        val cy = y.coerceIn(0f, height - 1.001f)
        val ix = cx.toInt()
        val iy = cy.toInt()
        val fx = cx - ix
        val fy = cy - iy
        val top = at(ix, iy) * (1 - fx) + at(ix + 1, iy) * fx
        val low = at(ix, iy + 1) * (1 - fx) + at(ix + 1, iy + 1) * fx
        return top * (1 - fy) + low * fy
    }
}

/**
 * Keeps the guide on the paper when the phone or the paper is nudged.
 *
 * Small textured patches from a reference frame are looked up in every new frame and a single
 * move/turn/scale is fitted to them. Comparing with the reference rather than the previous frame
 * means errors never add up. Patches covered by a hand disagree with the rest and are voted out;
 * if too few agree the last good answer is held, so the guide never leaps.
 */
class PaperTracker {
    enum class State { NEEDS_TEXTURE, TRACKING, HOLDING }

    var state = State.NEEDS_TEXTURE
        private set
    /** Reference-frame pixels to current-frame pixels. */
    var transform = Similarity.IDENTITY
        private set

    private var patches: List<Patch> = emptyList()
    private var reference: Thumb? = null
    private var size = 0 to 0
    private var lost = 0
    private val random = Random(7)

    private class Patch(val x: Int, val y: Int, val template: FloatArray)
    private class Match(val from: Pt, val to: Pt)

    fun reset() {
        patches = emptyList()
        reference = null
        transform = Similarity.IDENTITY
        state = State.NEEDS_TEXTURE
        lost = 0
    }

    fun update(f: GrayFrame): Similarity {
        if (size != f.width to f.height) {
            reset()
            size = f.width to f.height
        }
        if (patches.isEmpty()) {
            patches = choosePatches(f)
            if (patches.size < MIN_MATCHES) {
                patches = emptyList()
                state = State.NEEDS_TEXTURE
            } else {
                reference = Thumb(f)
                state = State.TRACKING
            }
            return transform
        }

        var found = fit(f, transform)
        if (found == null) {
            // A knock larger than the search window: find the rough shift on a tiny image, then refine.
            coarseShift(f)?.let { found = fit(f, it) }
        }
        val next = found
        if (next == null) {
            if (++lost >= 3) state = State.HOLDING
        } else {
            lost = 0
            state = State.TRACKING
            transform = settle(transform, next)
        }
        return transform
    }

    /** Ignores sub-pixel noise, eases small drifts, follows real movement at once. */
    private fun settle(old: Similarity, new: Similarity): Similarity {
        val w = size.first.toFloat()
        val h = size.second.toFloat()
        val move = listOf(Pt(0f, 0f), Pt(w, 0f), Pt(0f, h), Pt(w, h)).maxOf {
            val d = new.map(it) - old.map(it)
            hypot(d.x, d.y)
        }
        val k = when {
            move < 0.25f -> 0.04f
            move < 2f -> 0.04f + 0.7f * (move - 0.25f) / 1.75f
            else -> 1f
        }
        fun mix(a: Float, b: Float) = a + (b - a) * k
        return Similarity(mix(old.a, new.a), mix(old.b, new.b), mix(old.tx, new.tx), mix(old.ty, new.ty))
    }

    private fun fit(f: GrayFrame, guess: Similarity): Similarity? {
        val matches = patches.mapNotNull { find(f, it, guess) }
        if (matches.size < MIN_MATCHES) return null
        var best: List<Match> = emptyList()
        repeat(60) {
            val a = matches[random.nextInt(matches.size)]
            val b = matches[random.nextInt(matches.size)]
            val t = fromPair(a, b) ?: return@repeat
            val ok = matches.filter { error(t, it) < 1.2f }
            if (ok.size > best.size) best = ok
        }
        if (best.size < max(MIN_MATCHES, patches.size / 5)) return null
        val t = leastSquares(best) ?: return null
        return t.takeIf { it.scale in 0.6f..1.6f }
    }

    private fun error(t: Similarity, m: Match): Float {
        val d = t.map(m.from) - m.to
        return hypot(d.x, d.y)
    }

    private fun fromPair(m: Match, n: Match): Similarity? {
        val f = n.from - m.from
        val g = n.to - m.to
        val d = f.x * f.x + f.y * f.y
        if (d < 900) return null
        val a = (f.x * g.x + f.y * g.y) / d
        val b = (f.x * g.y - f.y * g.x) / d
        return Similarity(a, b, m.to.x - a * m.from.x + b * m.from.y, m.to.y - b * m.from.x - a * m.from.y)
    }

    private fun leastSquares(ms: List<Match>): Similarity? {
        val n = ms.size
        val fx = ms.sumOf { it.from.x.toDouble() } / n
        val fy = ms.sumOf { it.from.y.toDouble() } / n
        val gx = ms.sumOf { it.to.x.toDouble() } / n
        val gy = ms.sumOf { it.to.y.toDouble() } / n
        var d = 0.0
        var sa = 0.0
        var sb = 0.0
        for (m in ms) {
            val x = m.from.x - fx
            val y = m.from.y - fy
            val u = m.to.x - gx
            val v = m.to.y - gy
            d += x * x + y * y
            sa += x * u + y * v
            sb += x * v - y * u
        }
        if (d < 1) return null
        val a = sa / d
        val b = sb / d
        return Similarity(a.toFloat(), b.toFloat(), (gx - a * fx + b * fy).toFloat(), (gy - b * fx - a * fy).toFloat())
    }

    /** Best normalised correlation of one patch near its predicted place, to a fraction of a pixel. */
    private fun find(f: GrayFrame, p: Patch, guess: Similarity): Match? {
        val c = guess.map(Pt(p.x.toFloat(), p.y.toFloat()))
        if (c.x < R || c.y < R || c.x > f.width - R || c.y > f.height - R) return null
        val span = R + SEARCH
        val side = 2 * span + 1
        // Undo the predicted turn and scale while sampling, so a rotated paper still matches.
        val win = FloatArray(side * side)
        for (y in -span..span) for (x in -span..span) {
            win[(y + span) * side + x + span] =
                f.sample(c.x + guess.a * x - guess.b * y, c.y + guess.b * x + guess.a * y)
        }
        val n = 2 * SEARCH + 1
        val score = FloatArray(n * n)
        var best = 0
        for (oy in 0 until n) for (ox in 0 until n) {
            var sum = 0f
            var sq = 0f
            var dot = 0f
            var t = 0
            for (y in 0 until D) {
                val o = (oy + y) * side + ox
                for (x in 0 until D) {
                    val v = win[o + x]
                    sum += v
                    sq += v * v
                    dot += v * p.template[t++]
                }
            }
            val variance = sq - sum * sum / (D * D)
            val i = oy * n + ox
            score[i] = if (variance < 60f) 0f else dot / sqrt(variance)
            if (score[i] > score[best]) best = i
        }
        if (score[best] < 0.75f) return null
        val bx = best % n
        val by = best / n
        if (bx == 0 || by == 0 || bx == n - 1 || by == n - 1) return null
        val dx = bx - SEARCH + peak(score[best - 1], score[best], score[best + 1])
        val dy = by - SEARCH + peak(score[best - n], score[best], score[best + n])
        return Match(
            Pt(p.x.toFloat(), p.y.toFloat()),
            Pt(c.x + guess.a * dx - guess.b * dy, c.y + guess.b * dx + guess.a * dy),
        )
    }

    private fun peak(l: Float, c: Float, r: Float): Float {
        val d = l - 2 * c + r
        return if (abs(d) < 1e-6f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f)
    }

    /** The strongest corner in each cell of a grid, so matches cover the whole view. */
    private fun choosePatches(f: GrayFrame): List<Patch> {
        val cols = 8
        val rows = max(4, (cols * f.height.toFloat() / f.width).toInt())
        val margin = R + 3
        val out = ArrayList<Pair<Float, Patch>>()
        for (r in 0 until rows) for (c in 0 until cols) {
            var best = 0f
            var bx = 0
            var by = 0
            val y1 = min(f.height - margin, (r + 1) * f.height / rows)
            val x1 = min(f.width - margin, (c + 1) * f.width / cols)
            var y = max(margin, r * f.height / rows)
            while (y < y1) {
                var x = max(margin, c * f.width / cols)
                while (x < x1) {
                    val s = corner(f, x, y)
                    if (s > best) { best = s; bx = x; by = y }
                    x += 2
                }
                y += 2
            }
            if (best > 350f) out += best to Patch(bx, by, template(f, bx, by))
        }
        return out.sortedByDescending { it.first }.take(48).map { it.second }
    }

    /** Smaller eigenvalue of the gradient matrix: high only where the texture pins both directions. */
    private fun corner(f: GrayFrame, cx: Int, cy: Int): Float {
        var xx = 0f
        var yy = 0f
        var xy = 0f
        for (y in cy - 3..cy + 3) for (x in cx - 3..cx + 3) {
            val gx = (f.at(x + 1, y) - f.at(x - 1, y)) * 0.5f
            val gy = (f.at(x, y + 1) - f.at(x, y - 1)) * 0.5f
            xx += gx * gx
            yy += gy * gy
            xy += gx * gy
        }
        return (xx + yy - sqrt((xx - yy) * (xx - yy) + 4 * xy * xy)) / 2
    }

    private fun template(f: GrayFrame, cx: Int, cy: Int): FloatArray {
        val t = FloatArray(D * D)
        var i = 0
        for (y in -R..R) for (x in -R..R) t[i++] = f.at(cx + x, cy + y).toFloat()
        val mean = t.average().toFloat()
        var sq = 0f
        for (k in t.indices) { t[k] -= mean; sq += t[k] * t[k] }
        val n = 1 / sqrt(max(sq, 1f))
        for (k in t.indices) t[k] *= n
        return t
    }

    private class Thumb(f: GrayFrame) {
        val w = f.width / K
        val h = f.height / K
        val v = FloatArray(w * h) { i ->
            var s = 0
            for (y in 0 until K) for (x in 0 until K) s += f.at(i % w * K + x, i / w * K + y)
            s / (K * K).toFloat()
        }

        companion object { const val K = 8 }
    }

    private fun coarseShift(f: GrayFrame): Similarity? {
        val a = reference ?: return null
        val b = Thumb(f)
        val rx = a.w / 3
        val ry = a.h / 3
        var best = 0.5f
        var shift: Pt? = null
        for (dy in -ry..ry) for (dx in -rx..rx) {
            var n = 0
            var sa = 0f
            var sb = 0f
            var aa = 0f
            var bb = 0f
            var ab = 0f
            for (y in max(0, -dy) until min(a.h, a.h - dy)) for (x in max(0, -dx) until min(a.w, a.w - dx)) {
                val p = a.v[y * a.w + x]
                val q = b.v[(y + dy) * a.w + x + dx]
                sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q; n++
            }
            val va = aa - sa * sa / n
            val vb = bb - sb * sb / n
            if (va < 1 || vb < 1) continue
            val s = (ab - sa * sb / n) / sqrt(va * vb)
            if (s > best) { best = s; shift = Pt(dx.toFloat(), dy.toFloat()) }
        }
        return shift?.let { Similarity(1f, 0f, it.x * Thumb.K, it.y * Thumb.K) }
    }

    companion object {
        private const val R = 5
        private const val D = 2 * R + 1
        private const val SEARCH = 6
        private const val MIN_MATCHES = 8

        /** Maps a tracker transform into view pixels for a preview scaled to fill the view. */
        fun toView(t: Similarity, frameW: Int, frameH: Int, viewW: Float, viewH: Float): Similarity {
            val s = max(viewW / frameW, viewH / frameH)
            val v = Similarity(s, 0f, (viewW - frameW * s) / 2, (viewH - frameH * s) / 2)
            return v.after(t).after(v.inverse())
        }
    }
}
