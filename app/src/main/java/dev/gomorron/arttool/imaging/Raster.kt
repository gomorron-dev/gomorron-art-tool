package dev.gomorron.arttool.imaging

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Straight-alpha ARGB pixels. Plain Kotlin, so the whole image engine is testable without a phone. */
class Raster(val width: Int, val height: Int, val px: IntArray = IntArray(width * height)) {
    init {
        require(width > 0 && height > 0 && px.size == width * height) { "Bad raster $width x $height" }
    }

    val longSide get() = max(width, height)
    operator fun get(x: Int, y: Int) = px[y * width + x]
}

/** One float per pixel, normally 0..1. */
class Plane(val width: Int, val height: Int, val v: FloatArray = FloatArray(width * height))

internal inline fun parallelRows(h: Int, crossinline body: (Int) -> Unit) {
    IntStream.range(0, h).parallel().forEach { body(it) }
}

internal fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
internal fun byte(v: Float) = v.roundToInt().coerceIn(0, 255)
internal fun lumaOf(c: Int) =
    (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255f

internal fun smoothstep(lo: Float, hi: Float, v: Float): Float {
    if (hi <= lo) return if (v >= lo) 1f else 0f
    val t = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/** Brightness as seen on white paper, so transparent areas count as white. */
internal fun lumaOnWhite(r: Raster): Plane {
    val out = Plane(r.width, r.height)
    parallelRows(r.height) { y ->
        for (i in y * r.width until (y + 1) * r.width) {
            val c = r.px[i]
            val a = (c ushr 24) / 255f
            out.v[i] = lumaOf(c) * a + 1 - a
        }
    }
    return out
}

/** Gaussian blur: an exact kernel for small radii, three box passes (constant cost) for large ones. */
internal fun blur(src: Plane, sigma: Float): Plane {
    if (sigma < 0.2f) return Plane(src.width, src.height, src.v.copyOf())
    if (sigma <= 2.5f) {
        val r = ceil(sigma * 3).toInt()
        val k = FloatArray(2 * r + 1) { val d = (it - r) / sigma; exp(-0.5f * d * d) }
        val sum = k.sum()
        for (i in k.indices) k[i] /= sum
        return transpose(convolveRows(transpose(convolveRows(src, k)), k))
    }
    val box = max(1, ((sqrt(4 * sigma * sigma + 1) - 1) / 2).roundToInt())
    var p = src
    repeat(3) { p = boxRows(p, box) }
    p = transpose(p)
    repeat(3) { p = boxRows(p, box) }
    return transpose(p)
}

private fun convolveRows(s: Plane, k: FloatArray): Plane {
    val out = Plane(s.width, s.height)
    val r = k.size / 2
    val w = s.width
    parallelRows(s.height) { y ->
        val o = y * w
        for (x in 0 until w) {
            var sum = 0f
            for (i in -r..r) sum += s.v[o + (x + i).coerceIn(0, w - 1)] * k[i + r]
            out.v[o + x] = sum
        }
    }
    return out
}

private fun boxRows(s: Plane, r: Int): Plane {
    val out = Plane(s.width, s.height)
    val w = s.width
    val n = 1f / (2 * r + 1)
    parallelRows(s.height) { y ->
        val o = y * w
        var sum = 0.0
        for (i in -r..r) sum += s.v[o + i.coerceIn(0, w - 1)]
        for (x in 0 until w) {
            out.v[o + x] = (sum * n).toFloat()
            sum += s.v[o + min(x + r + 1, w - 1)] - s.v[o + max(x - r, 0)]
        }
    }
    return out
}

private fun transpose(s: Plane): Plane {
    val out = Plane(s.height, s.width)
    parallelRows(s.height) { y -> for (x in 0 until s.width) out.v[x * s.height + y] = s.v[y * s.width + x] }
    return out
}

/** Clears connected groups of ink smaller than [minArea] pixels. */
internal fun despeckle(ink: Plane, minArea: Int) {
    if (minArea <= 1) return
    val w = ink.width
    val h = ink.height
    val seen = BooleanArray(w * h)
    val queue = IntArray(w * h)
    for (start in seen.indices) {
        if (seen[start] || ink.v[start] < 0.25f) continue
        var head = 0
        var tail = 0
        queue[tail++] = start
        seen[start] = true
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            for (ny in max(0, y - 1)..min(h - 1, y + 1)) for (nx in max(0, x - 1)..min(w - 1, x + 1)) {
                val j = ny * w + nx
                if (!seen[j] && ink.v[j] >= 0.25f) {
                    seen[j] = true
                    queue[tail++] = j
                }
            }
        }
        if (tail < minArea) for (q in 0 until tail) ink.v[queue[q]] = 0f
    }
}

/** The brightness that best separates dark from light (Otsu). */
internal fun otsu(p: Plane): Float {
    val hist = IntArray(256)
    for (v in p.v) hist[byte(v * 255)]++
    val total = p.v.size.toDouble()
    var sumAll = 0.0
    for (i in hist.indices) sumAll += i.toDouble() * hist[i]
    var sum = 0.0
    var count = 0.0
    var best = -1.0
    var first = 127
    var last = 127
    for (i in 0..255) {
        count += hist[i]
        if (count == 0.0 || count == total) continue
        sum += i.toDouble() * hist[i]
        val d = sum / count - (sumAll - sum) / (total - count)
        val between = count * (total - count) * d * d
        if (between > best * (1 + 1e-9)) {
            best = between
            first = i
            last = i
        } else if (abs(between - best) <= best * 1e-9) last = i
    }
    return (first + last) / 2f / 255f
}
