package dev.gomorron.arttool.imaging

import dev.gomorron.arttool.model.Crop
import dev.gomorron.arttool.model.Cutout
import dev.gomorron.arttool.model.Geometry
import dev.gomorron.arttool.model.ImageRecipe
import dev.gomorron.arttool.model.LineStyle
import dev.gomorron.arttool.model.Lines
import dev.gomorron.arttool.model.Look
import dev.gomorron.arttool.model.Pt
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Turns a source image and a recipe into the guide: crop and turn, cutout, tone, lines, grid.
 * Strengths scale with image size, so a quick low-resolution draft looks like the final result.
 */
class Engine {
    /** Fraction of the picture removed by the last cutout, for warning about unusable results. */
    @Volatile var lastRemoved = 0f
        private set

    private var maskKey: Any? = null
    private var maskCache: Plane? = null

    fun render(src: Raster, recipe: ImageRecipe, check: () -> Unit = {}): Raster {
        var r = cropAndTurn(src, recipe.crop, recipe.quarterTurns)
        check()
        if (recipe.cutout.enabled) {
            r = applyMask(r, mask(src, r, recipe))
            check()
        } else lastRemoved = 0f
        r = applyLook(r, recipe.look, check)
        check()
        if (recipe.lines.style != LineStyle.OFF) r = extractLines(r, recipe.lines, check)
        check()
        return if (recipe.gridOnImage > 0) drawGrid(r, recipe.gridOnImage) else r
    }

    private fun mask(src: Raster, r: Raster, recipe: ImageRecipe): Plane {
        val key = listOf(System.identityHashCode(src), recipe.crop, recipe.quarterTurns, recipe.cutout)
        synchronized(this) { maskCache?.takeIf { maskKey == key }?.let { return it } }
        val seeds = recipe.cutout.seeds.map { Geometry.toCropped(it, recipe.crop, recipe.quarterTurns) }
        val m = cutoutMask(r, recipe.cutout, seeds)
        lastRemoved = 1f - m.v.average().toFloat()
        // Strokes are stored against the uncropped image; keep their size as well as their place.
        val brush = src.longSide.toFloat()
        for (s in recipe.cutout.strokes) {
            paint(m, s.points.map { Geometry.toCropped(it, recipe.crop, recipe.quarterTurns) }, s.radius * brush, s.erase)
        }
        synchronized(this) { maskKey = key; maskCache = m }
        return m
    }

    companion object {
        fun cropAndTurn(src: Raster, crop: Crop, turns: Int): Raster {
            val x0 = (crop.left * src.width).roundToInt().coerceIn(0, src.width - 1)
            val y0 = (crop.top * src.height).roundToInt().coerceIn(0, src.height - 1)
            val w = ((crop.right * src.width).roundToInt() - x0).coerceIn(1, src.width - x0)
            val h = ((crop.bottom * src.height).roundToInt() - y0).coerceIn(1, src.height - y0)
            val t = turns.mod(4)
            if (t == 0 && w == src.width && h == src.height) return src
            val out = if (t % 2 == 0) Raster(w, h) else Raster(h, w)
            parallelRows(out.height) { y ->
                for (x in 0 until out.width) {
                    val sx: Int
                    val sy: Int
                    when (t) {
                        1 -> { sx = y; sy = h - 1 - x }
                        2 -> { sx = w - 1 - x; sy = h - 1 - y }
                        3 -> { sx = w - 1 - y; sy = x }
                        else -> { sx = x; sy = y }
                    }
                    out.px[y * out.width + x] = src.px[(y0 + sy) * src.width + x0 + sx]
                }
            }
            return out
        }

        // ---- Tone ----

        fun applyLook(r: Raster, l: Look, check: () -> Unit = {}): Raster {
            if (l == Look()) return r
            var cur = r
            if (l.smooth > 0) cur = smooth(cur, l.smooth * cur.longSide / 250f)
            check()
            if (l.sharpen > 0) cur = sharpen(cur, l.sharpen)
            check()

            val lut = FloatArray(256) { i ->
                var v = i / 255f
                v = v.toDouble().pow(2.0.pow(-1.5 * l.midtones)).toFloat()
                val gain = if (l.contrast >= 0) 1 + 3 * l.contrast else 1 + 0.9f * l.contrast
                v = (v - 0.5f) * gain + 0.5f + l.brightness * 0.6f
                (if (l.invert) 1 - v else v) * 255f
            }
            val gray = l.grayscale || l.mono || l.tones > 0 || l.tint != 0
            val out = Raster(cur.width, cur.height)
            parallelRows(cur.height) { y ->
                for (i in y * cur.width until (y + 1) * cur.width) {
                    val c = cur.px[i]
                    var rr = lut[c shr 16 and 255]
                    var g = lut[c shr 8 and 255]
                    var b = lut[c and 255]
                    if (gray || l.saturation != 1f) {
                        val m = 0.299f * rr + 0.587f * g + 0.114f * b
                        val s = if (gray) 0f else l.saturation
                        rr = m + (rr - m) * s
                        g = m + (g - m) * s
                        b = m + (b - m) * s
                    }
                    out.px[i] = argb(c ushr 24, byte(rr), byte(g), byte(b))
                }
            }
            check()
            if (l.mono) {
                val cut = (otsu(lumaOnWhite(out)) + l.monoLevel * 0.45f).coerceIn(0.02f, 0.98f)
                mapGray(out) { v, a -> a to if (v < cut) 0f else 1f }
            } else if (l.tones > 1) {
                val n = l.tones
                mapGray(out) { v, a ->
                    val band = min(n - 1, (v * n).toInt())
                    (if (l.toneOnly in 0 until n && band != l.toneOnly) 0 else a) to band / (n - 1f)
                }
            }
            val showingOneTone = l.tones > 1 && l.toneOnly in 0 until l.tones && !l.mono
            // A single tone is its own shape; removing "white" from it could erase the lightest band entirely.
            if (l.dropWhite && !showingOneTone) dropWhite(out)
            if (l.tint != 0) tint(out, l.tint, solid = l.dropWhite || showingOneTone)
            return out
        }

        private inline fun mapGray(r: Raster, crossinline f: (Float, Int) -> Pair<Int, Float>) {
            // Grey input has 256 values, so evaluate each once instead of allocating per pixel.
            val shade = IntArray(256)
            val keep = BooleanArray(256)
            for (i in 0..255) {
                val (a, v) = f(i / 255f, 255)
                shade[i] = byte(v * 255)
                keep[i] = a != 0
            }
            parallelRows(r.height) { y ->
                for (i in y * r.width until (y + 1) * r.width) {
                    val c = r.px[i]
                    val v = c and 255
                    r.px[i] = argb(if (keep[v]) c ushr 24 else 0, shade[v], shade[v], shade[v])
                }
            }
        }

        private fun dropWhite(r: Raster) = parallelRows(r.height) { y ->
            for (i in y * r.width until (y + 1) * r.width) {
                val c = r.px[i]
                val red = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                // Remove as much white as the colour contains, then restore the colour underneath.
                val cover = (255 - min(red, min(g, b))) / 255f
                r.px[i] = if (cover < 0.02f) 0 else argb(
                    byte((c ushr 24) * cover),
                    byte(255 - (255 - red) / cover), byte(255 - (255 - g) / cover), byte(255 - (255 - b) / cover),
                )
            }
        }

        private fun tint(r: Raster, color: Int, solid: Boolean) = parallelRows(r.height) { y ->
            val tr = color shr 16 and 255
            val tg = color shr 8 and 255
            val tb = color and 255
            for (i in y * r.width until (y + 1) * r.width) {
                val c = r.px[i]
                val v = if (solid) 0f else (c and 255) / 255f
                r.px[i] = argb(c ushr 24, byte(tr + (255 - tr) * v), byte(tg + (255 - tg) * v), byte(tb + (255 - tb) * v))
            }
        }

        private fun smooth(r: Raster, sigma: Float): Raster {
            // Weight by alpha so a cutout's hidden background does not bleed into its edge.
            val a = Plane(r.width, r.height, FloatArray(r.px.size) { (r.px[it] ushr 24) / 255f })
            val alpha = blur(a, sigma)
            val ch = listOf(16, 8, 0).map { s ->
                blur(Plane(r.width, r.height, FloatArray(r.px.size) { (r.px[it] shr s and 255) * a.v[it] }), sigma)
            }
            return Raster(r.width, r.height, IntArray(r.px.size) {
                val k = alpha.v[it]
                if (k < 1e-3f) r.px[it]
                else argb(r.px[it] ushr 24, byte(ch[0].v[it] / k), byte(ch[1].v[it] / k), byte(ch[2].v[it] / k))
            })
        }

        private fun sharpen(r: Raster, amount: Float): Raster {
            val l = lumaOnWhite(r)
            val soft = blur(l, max(0.8f, r.longSide / 900f))
            return Raster(r.width, r.height, IntArray(r.px.size) {
                val c = r.px[it]
                val d = (l.v[it] - soft.v[it]) * amount * 3f * 255f
                argb(c ushr 24, byte((c shr 16 and 255) + d), byte((c shr 8 and 255) + d), byte((c and 255) + d))
            })
        }

        // ---- Lines ----

        fun extractLines(r: Raster, l: Lines, check: () -> Unit = {}): Raster {
            val luma = lumaOnWhite(r)
            val unit = r.longSide / 1000f
            check()
            val ink = when (l.style) {
                LineStyle.INK -> ink(luma, l, unit)
                LineStyle.PENCIL -> pencil(luma, l, unit)
                LineStyle.CONTOUR -> contour(luma, l, unit)
                LineStyle.SCAN -> scan(luma, l, unit)
                LineStyle.OFF -> return r
            }
            check()
            if (l.style != LineStyle.PENCIL) despeckle(ink, (l.despeckle * l.despeckle * 260 * unit * unit).roundToInt())
            val cr = l.color shr 16 and 255
            val cg = l.color shr 8 and 255
            val cb = l.color and 255
            // A pale line on white paper would vanish, so solid paper turns dark for light ink.
            val paper = if (lumaOf(l.color) > 0.7f) 24 else 255
            return Raster(r.width, r.height, IntArray(r.px.size) {
                val k = ink.v[it].coerceIn(0f, 1f)
                if (l.clearPaper) argb(byte(255 * k), cr, cg, cb)
                else argb(255, byte(paper + (cr - paper) * k), byte(paper + (cg - paper) * k), byte(paper + (cb - paper) * k))
            })
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        /** Pixels darker than their surroundings at line scale: outlines of shapes and existing strokes alike. */
        private fun ink(l: Plane, o: Lines, unit: Float): Plane {
            val s = max(0.55f, lerp(0.5f, 3.2f, o.weight) * unit)
            val near = blur(l, s)
            val far = blur(l, s * 1.8f)
            val t = lerp(0.075f, 0.006f, o.detail.pow(0.7f))
            return Plane(l.width, l.height, FloatArray(l.v.size) { smoothstep(t * 0.6f, t * 1.5f, far.v[it] - near.v[it]) })
        }

        /** Dodge blend: keeps soft shading as well as edges. */
        private fun pencil(l: Plane, o: Lines, unit: Float): Plane {
            val fine = blur(l, 0.6f * unit)
            val soft = blur(l, max(1f, lerp(2f, 16f, o.weight) * unit))
            val gain = lerp(1f, 4.5f, o.detail)
            return Plane(l.width, l.height, FloatArray(l.v.size) {
                ((1 - (fine.v[it] + 0.02f) / (soft.v[it] + 0.02f)) * gain - 0.03f).coerceIn(0f, 1f)
            })
        }

        /** Canny-style: one thin, connected line along each edge, then thickened to the chosen weight. */
        private fun contour(l: Plane, o: Lines, unit: Float): Plane {
            val w = l.width
            val h = l.height
            val s = blur(l, max(0.8f, 1.5f * unit)).v
            val mag = FloatArray(w * h)
            val dir = ByteArray(w * h)
            parallelRows(h) { y ->
                if (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val i = y * w + x
                    val gx = s[i - w + 1] + 2 * s[i + 1] + s[i + w + 1] - s[i - w - 1] - 2 * s[i - 1] - s[i + w - 1]
                    val gy = s[i + w - 1] + 2 * s[i + w] + s[i + w + 1] - s[i - w - 1] - 2 * s[i - w] - s[i - w + 1]
                    mag[i] = hypot(gx, gy)
                    dir[i] = ((atan2(gy, gx) / Math.PI.toFloat() * 4 + 8.5f).toInt() % 4).toByte()
                }
            }
            // Gradients shrink as resolution grows; compensate so the slider means the same thing.
            val high = lerp(0.55f, 0.05f, o.detail.pow(0.6f)) / max(1f, unit)
            val low = high * 0.4f
            val step = intArrayOf(1, w + 1, w, w - 1)
            val state = ByteArray(w * h)
            val queue = IntArray(w * h)
            var tail = 0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                val m = mag[i]
                if (m < low) continue
                val d = step[dir[i].toInt()]
                if (m > mag[i - d] && m >= mag[i + d]) {
                    state[i] = 1
                    if (m >= high) { state[i] = 2; queue[tail++] = i }
                }
            }
            var head = 0
            while (head < tail) {
                val i = queue[head++]
                for (dy in -1..1) for (dx in -1..1) {
                    val j = i + dy * w + dx
                    if (j in state.indices && state[j].toInt() == 1) { state[j] = 2; queue[tail++] = j }
                }
            }
            val line = Plane(w, h, FloatArray(w * h) { if (state[it].toInt() == 2) 1f else 0f })
            val sigma = max(0.5f, lerp(0.5f, 2.6f, o.weight) * unit)
            val fat = blur(line, sigma)
            // A one-pixel line blurred by sigma peaks at 1/(sigma*sqrt(2*pi)).
            val peak = min(1f, 0.399f / sigma)
            return Plane(w, h, FloatArray(w * h) { smoothstep(peak * 0.3f, peak * 0.7f, fat.v[it]) })
        }

        /** Local threshold for photos of drawings: evens out shadows and keeps strokes solid. */
        private fun scan(l: Plane, o: Lines, unit: Float): Plane {
            val fine = blur(l, 0.5f * unit)
            val paper = blur(l, 28f * unit)
            val cut = lerp(0.62f, 0.95f, o.detail) + (o.weight - 0.35f) * 0.08f
            return Plane(l.width, l.height, FloatArray(l.v.size) {
                1 - smoothstep(cut - 0.08f, cut + 0.03f, fine.v[it] / max(0.05f, paper.v[it]))
            })
        }

        // ---- Cutout ----

        /** 1 keeps, 0 removes. Learns the backdrop from the border and taps, then floods inwards. */
        fun cutoutMask(r: Raster, c: Cutout, seeds: List<Pt>): Plane {
            val w = r.width
            val h = r.height
            val border = ArrayList<Int>(2 * (w + h))
            for (x in 0 until w) { border += x; border += (h - 1) * w + x }
            for (y in 1 until h - 1) { border += y * w; border += y * w + w - 1 }

            val taps = seeds.filter { it.x in 0f..1f && it.y in 0f..1f }.map {
                min(h - 1, (it.y * h).toInt()) * w + min(w - 1, (it.x * w).toInt())
            }
            val palette = borderColours(r, border) + taps.map { lab(averageAround(r, it)) }
            val tol = 4f + c.tolerance * c.tolerance * 90f
            val tol2 = tol * tol
            // 32 levels per channel is finer than the tolerance and makes the Lab lookup a table.
            val near = ByteArray(32768)
            parallelRows(32768) { q ->
                val col = lab(argb(255, (q shr 10) * 255 / 31, (q shr 5 and 31) * 255 / 31, (q and 31) * 255 / 31))
                if (palette.any { p ->
                        val dl = (p[0] - col[0]) * 0.8f // forgive shadows a little
                        val da = p[1] - col[1]
                        val db = p[2] - col[2]
                        dl * dl + da * da + db * db < tol2
                    }) near[q] = 1
            }
            fun isBackdrop(i: Int): Boolean {
                val p = r.px[i]
                return (p ushr 24) < 16 ||
                    near[((p shr 19 and 31) shl 10) or ((p shr 11 and 31) shl 5) or (p shr 3 and 31)].toInt() == 1
            }

            val m = Plane(w, h)
            if (c.enclosed) {
                parallelRows(h) { y -> for (i in y * w until (y + 1) * w) m.v[i] = if (isBackdrop(i)) 0f else 1f }
            } else {
                m.v.fill(1f)
                val queue = IntArray(w * h)
                var tail = 0
                fun visit(i: Int) {
                    if (m.v[i] == 1f && isBackdrop(i)) { m.v[i] = 0f; queue[tail++] = i }
                }
                border.forEach(::visit)
                taps.forEach(::visit)
                var head = 0
                while (head < tail) {
                    val i = queue[head++]
                    val x = i % w
                    if (x > 0) visit(i - 1)
                    if (x < w - 1) visit(i + 1)
                    if (i >= w) visit(i - w)
                    if (i < w * (h - 1)) visit(i + w)
                }
            }
            if (c.soften > 0) {
                val b = blur(m, max(0.6f, c.soften * 3f * r.longSide / 1000f))
                // Bias inwards, which hides the fringe of backdrop colour around the subject.
                parallelRows(h) { y -> for (i in y * w until (y + 1) * w) m.v[i] = smoothstep(0.35f, 0.85f, b.v[i]) }
            }
            return m
        }

        /** Up to four colours, each covering a real share of the border. */
        private fun borderColours(r: Raster, border: List<Int>): List<FloatArray> {
            val labs = border.filter { (r.px[it] ushr 24) >= 16 }.map { lab(r.px[it]) }.toMutableList()
            val floor = max(1, (border.size * 0.10f).toInt())
            val found = ArrayList<FloatArray>()
            while (found.size < 4 && labs.size >= floor) {
                val best = labs.groupBy {
                    Triple((it[0] / 12).roundToInt(), (it[1] / 12).roundToInt(), (it[2] / 12).roundToInt())
                }.maxBy { it.value.size }.value
                val mean = FloatArray(3) { k -> best.map { it[k] }.average().toFloat() }
                val close = labs.filter { distance(it, mean) < 14f }
                if (close.size < floor) break
                found += FloatArray(3) { k -> close.map { it[k] }.average().toFloat() }
                labs.removeAll { distance(it, mean) < 14f }
            }
            return found
        }

        private fun distance(a: FloatArray, b: FloatArray): Float {
            val x = a[0] - b[0]
            val y = a[1] - b[1]
            val z = a[2] - b[2]
            return kotlin.math.sqrt(x * x + y * y + z * z)
        }

        private fun averageAround(r: Raster, i: Int): Int {
            val cx = i % r.width
            val cy = i / r.width
            var n = 0
            var a = 0
            var b = 0
            var c = 0
            for (y in max(0, cy - 2)..min(r.height - 1, cy + 2)) for (x in max(0, cx - 2)..min(r.width - 1, cx + 2)) {
                val p = r[x, y]
                a += p shr 16 and 255
                b += p shr 8 and 255
                c += p and 255
                n++
            }
            return argb(255, a / n, b / n, c / n)
        }

        internal fun lab(c: Int): FloatArray {
            fun lin(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
            val r = lin(c shr 16 and 255)
            val g = lin(c shr 8 and 255)
            val b = lin(c and 255)
            val x = f((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047)
            val y = f(0.2126 * r + 0.7152 * g + 0.0722 * b)
            val z = f((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883)
            return floatArrayOf((116 * y - 16).toFloat(), (500 * (x - y)).toFloat(), (200 * (y - z)).toFloat())
        }

        /** Paints a round brush along [points] (fractions of the mask) with a soft one-pixel rim. */
        fun paint(m: Plane, points: List<Pt>, radius: Float, erase: Boolean) {
            if (points.isEmpty()) return
            val p = points.map { Pt(it.x * m.width, it.y * m.height) }
            for (k in 0 until max(1, p.size - 1)) {
                val a = p[k]
                val b = p.getOrElse(k + 1) { a }
                val dx = b.x - a.x
                val dy = b.y - a.y
                val len2 = dx * dx + dy * dy
                val y0 = max(0, (min(a.y, b.y) - radius - 1).toInt())
                val y1 = min(m.height - 1, (max(a.y, b.y) + radius + 1).toInt())
                val x0 = max(0, (min(a.x, b.x) - radius - 1).toInt())
                val x1 = min(m.width - 1, (max(a.x, b.x) + radius + 1).toInt())
                for (y in y0..y1) for (x in x0..x1) {
                    val px = x + 0.5f - a.x
                    val py = y + 0.5f - a.y
                    val t = if (len2 == 0f) 0f else ((px * dx + py * dy) / len2).coerceIn(0f, 1f)
                    val cover = (radius + 0.5f - hypot(px - t * dx, py - t * dy)).coerceIn(0f, 1f)
                    if (cover > 0) {
                        val i = y * m.width + x
                        m.v[i] = if (erase) min(m.v[i], 1 - cover) else max(m.v[i], cover)
                    }
                }
            }
        }

        private fun applyMask(r: Raster, m: Plane) = Raster(r.width, r.height, IntArray(r.px.size) {
            val c = r.px[it]
            (byte((c ushr 24) * m.v[it]) shl 24) or (c and 0xFFFFFF)
        })

        // ---- Grid ----

        /** Squares counted along the long side, dark with a light rim so they read on any picture. */
        fun drawGrid(r: Raster, divisions: Int): Raster {
            val cell = r.longSide.toFloat() / divisions
            val half = max(0.5f, r.longSide / 1600f)
            val out = Raster(r.width, r.height)
            fun near(v: Int, size: Int): Float {
                val k = ((v + 0.5f) / cell).roundToInt() * cell
                return min(abs(v + 0.5f - k), min(v + 0.5f, size - v - 0.5f))
            }
            parallelRows(r.height) { y ->
                val dy = near(y, r.height)
                for (x in 0 until r.width) {
                    val d = min(dy, near(x, r.width))
                    out.px[y * r.width + x] = when {
                        d <= half -> argb(255, 0, 60, 70)
                        d <= half * 2.2f -> argb(255, 235, 250, 250)
                        else -> r.px[y * r.width + x]
                    }
                }
            }
            return out
        }
    }
}
