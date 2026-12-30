package dev.gomorron.arttool

import dev.gomorron.arttool.model.*
import dev.gomorron.arttool.steady.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class TrackerTest {
    private val w = 240
    private val h = 320

    /** Paper with pencil marks on a grainy desk, as a function so it can be viewed from anywhere. */
    private val marks = Random(3).let { r -> List(70) { Triple(r.nextFloat() * 300 - 30, r.nextFloat() * 380 - 30, 2f + r.nextFloat() * 5) } }
    private fun world(p: Pt): Float {
        var v = 215f + 12 * sin(p.x / 23) * cos(p.y / 31)
        for ((mx, my, r) in marks) v -= 150 * (r + 1 - max(abs(p.x - mx), abs(p.y - my))).coerceIn(0f, 1f)
        return v.coerceIn(0f, 255f)
    }

    private fun frame(t: Similarity, seed: Int, noise: Float = 3f, hand: Boolean = false, gain: Float = 1f): GrayFrame {
        val inv = t.inverse()
        val r = Random(seed)
        return GrayFrame(w, h, ByteArray(w * h) {
            val x = it % w
            val y = it / w
            val v = if (hand && x > 110 && y > 150) 120f + 25 * sin((x + seed * 7) / 5f) * sin(y / 4f) else world(inv.map(Pt(x.toFloat(), y.toFloat())))
            (v * gain + (r.nextFloat() - 0.5f) * 2 * noise).toInt().coerceIn(0, 255).toByte()
        })
    }

    private fun move(dx: Float, dy: Float, deg: Float = 0f, s: Float = 1f): Similarity {
        val a = deg * PI.toFloat() / 180
        val c = Pt(w / 2f, h / 2f)
        val r = Similarity(s * cos(a), s * sin(a))
        val m = r.map(c)
        return r.copy(tx = c.x - m.x + dx, ty = c.y - m.y + dy)
    }

    private fun error(a: Similarity, b: Similarity) = listOf(Pt(20f, 20f), Pt(220f, 20f), Pt(20f, 300f), Pt(220f, 300f))
        .maxOf { val d = a.map(it) - b.map(it); hypot(d.x, d.y) }

    @Test fun stillCameraDoesNotJitter() {
        val t = PaperTracker()
        repeat(25) { t.update(frame(Similarity.IDENTITY, it)) }
        assertEquals(PaperTracker.State.TRACKING, t.state)
        assertTrue("drift ${error(t.transform, Similarity.IDENTITY)}", error(t.transform, Similarity.IDENTITY) < 0.15f)
    }

    @Test fun followsMoveTurnAndZoom() {
        val t = PaperTracker()
        t.update(frame(Similarity.IDENTITY, 0))
        var goal = Similarity.IDENTITY
        for (i in 1..20) {
            goal = move(i * 1.2f, -i * 0.8f, i * 0.4f, 1 + i * 0.003f)
            t.update(frame(goal, i))
        }
        repeat(12) { t.update(frame(goal, 50 + it)) }
        assertTrue("error ${error(t.transform, goal)}", error(t.transform, goal) < 0.7f)
    }

    @Test fun ignoresAMovingHandAndChangingLight() {
        val t = PaperTracker()
        t.update(frame(Similarity.IDENTITY, 0))
        repeat(20) { t.update(frame(Similarity.IDENTITY, it + 1, hand = true, gain = 1 - it * 0.01f)) }
        assertTrue(error(t.transform, Similarity.IDENTITY) < 0.4f)
        val nudge = move(3f, 2f)
        repeat(15) { t.update(frame(nudge, it + 40, hand = true)) }
        assertTrue("error ${error(t.transform, nudge)}", error(t.transform, nudge) < 0.7f)
    }

    @Test fun recoversFromAKnock() {
        val t = PaperTracker()
        t.update(frame(Similarity.IDENTITY, 0))
        val knock = move(34f, -27f, 1f)
        repeat(15) { t.update(frame(knock, it + 1)) }
        assertTrue("error ${error(t.transform, knock)}", error(t.transform, knock) < 0.8f)
    }

    @Test fun holdsWhenCoveredThenResumes() {
        val t = PaperTracker()
        t.update(frame(Similarity.IDENTITY, 0))
        val m = move(4f, 3f)
        repeat(12) { t.update(frame(m, it + 1)) }
        val before = t.transform
        repeat(8) { t.update(GrayFrame(w, h, ByteArray(w * h) { 20 })) }
        assertEquals(PaperTracker.State.HOLDING, t.state)
        assertEquals(before, t.transform)
        t.update(frame(m, 30))
        assertEquals(PaperTracker.State.TRACKING, t.state)
    }

    @Test fun blankPaperIsReportedNotGuessed() {
        val t = PaperTracker()
        repeat(4) { s -> t.update(GrayFrame(w, h, Random(s).let { r -> ByteArray(w * h) { (200 + r.nextInt(4)).toByte() } })) }
        assertEquals(PaperTracker.State.NEEDS_TEXTURE, t.state)
        assertEquals(Similarity.IDENTITY, t.transform)
    }

    @Test fun viewMappingScalesWithThePreview() {
        val v = PaperTracker.toView(Similarity(tx = 10f, ty = 0f), 240, 320, 1080f, 2400f)
        assertEquals(75f, v.tx, 0.01f); assertEquals(0f, v.ty, 0.01f)
        val turn = PaperTracker.toView(move(0f, 0f, 10f), 240, 320, 1080f, 2400f)
        val c = turn.map(Pt(540f, 1200f))
        assertEquals(540f, c.x, 0.05f); assertEquals(1200f, c.y, 0.05f)
    }
}
