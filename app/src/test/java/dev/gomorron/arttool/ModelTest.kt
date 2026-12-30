package dev.gomorron.arttool

import dev.gomorron.arttool.data.SessionStore
import dev.gomorron.arttool.model.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GeometryTest {
    private val vw = 1080f
    private val vh = 2400f

    private fun assertNear(a: List<Pt>, b: List<Pt>, tol: Float = 0.05f) = a.zip(b).forEach { (p, q) ->
        assertEquals(p.x, q.x, tol); assertEquals(p.y, q.y, tol)
    }

    @Test fun keepsProportions() {
        val q = Geometry.quad(Placement(scale = 1f, rotation = 33f), 1600, 900, vw, vh)
        val w = (q[1] - q[0]).let { kotlin.math.hypot(it.x, it.y) }
        val h = (q[3] - q[0]).let { kotlin.math.hypot(it.x, it.y) }
        assertEquals(1080f, w, 0.1f); assertEquals(16f / 9, w / h, 0.001f)
    }

    @Test fun mirroringNeverMovesTheFrame() {
        val p = Placement(x = 0.1f, rotation = 20f)
        assertEquals(Geometry.quad(p, 400, 300, vw, vh), Geometry.quad(p.copy(flipH = true, flipV = true), 400, 300, vw, vh))
        assertEquals(Pt(400f, 0f), Geometry.imageCorners(p.copy(flipH = true), 400, 300)[0])
    }

    @Test fun pointUnderThePinchStaysPut() {
        val p = Placement(x = 0.1f, y = -0.2f, scale = 0.7f, rotation = 15f)
        val c = Geometry.quad(p, 300, 300, vw, vh)[0]
        val q = Geometry.gesture(p, c, Pt(), 1.5f, 25f, vw, vh)
        assertNear(listOf(c), listOf(Geometry.quad(q, 300, 300, vw, vh)[0]), 0.5f)
    }

    @Test fun unlockingAfterFollowingDoesNotJump() {
        val p = Placement(x = 0.1f, y = 0.1f, scale = 0.6f, rotation = 170f, corners = List(4) { Pt(0.01f * it, 0.02f) })
        val a = 0.3f
        val t = Similarity(1.1f * cos(a), 1.1f * sin(a), 40f, -25f)
        assertNear(
            Geometry.quad(p, 400, 300, vw, vh).map(t::map),
            Geometry.quad(Geometry.absorb(p, t, vw, vh), 400, 300, vw, vh), 0.5f,
        )
        assertEquals(a * 180 / PI.toFloat(), t.degrees, 0.01f)
    }

    @Test fun cornerDragFollowsFingerAndRefusesFolding() {
        val p = Placement(rotation = 40f)
        val q = Geometry.dragCorner(p, 2, Pt(30f, 20f), vw, vh)
        val d = Geometry.quad(q, 500, 500, vw, vh)[2] - Geometry.quad(p, 500, 500, vw, vh)[2]
        assertEquals(30f, d.x, 0.05f); assertEquals(20f, d.y, 0.05f)
        assertEquals(p, Geometry.dragCorner(p, 0, Geometry.quad(p, 5, 5, vw, vh).let { it[2] - it[0] } * 1.2f, vw, vh))
    }

    @Test fun similarityInverseAndOrder() {
        val t = Similarity(0.8f, 0.4f, 12f, -7f)
        assertNear(listOf(Pt(3f, 9f)), listOf(t.after(t.inverse()).map(Pt(3f, 9f))), 1e-3f)
    }

    @Test fun realSizeAccountsForZoom() {
        // 100 mm measured as half the view's short side at 1x.
        val s = TraceSettings(calibration = Calibration(0.005f, 1f), placement = Placement(scale = 1f))
        assertEquals(200f, Geometry.paperSizeMm(s, 1000, 500)!!.first, 0.01f)
        assertEquals(100f, Geometry.paperSizeMm(s, 1000, 500)!!.second, 0.01f)
        val zoomed = s.copy(camera = CameraSettings(zoom = 2f))
        assertEquals(100f, Geometry.paperSizeMm(zoomed, 1000, 500)!!.first, 0.01f)
        assertEquals(0.75f, Geometry.scaleForWidthMm(s, 150f, 1000, 500)!!, 1e-4f)
        assertNull(Geometry.paperSizeMm(TraceSettings(), 10, 10))
    }

    @Test fun historyMergesOneDrag() {
        val h = History<Int>()
        h.record(0, "a", 0); h.record(1, "a", 100); h.record(2, "b", 200)
        assertEquals(2, h.undo(3)); assertEquals(0, h.undo(2)); assertNull(h.undo(0))
        assertEquals(2, h.redo(0)); assertEquals(3, h.redo(2))
    }
}

class SessionStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1000L
    private val store by lazy { SessionStore(tmp.root) { now } }
    private fun make(name: String = "Cat") = store.create(name) { it.writeText("img") }
    private fun file(id: String, n: String) = File(tmp.root, "sessions/$id/$n")

    @Test fun everySettingSurvivesARoundTrip() {
        val settings = TraceSettings(
            ImageRecipe(
                Crop(0.1f, 0.2f, 0.9f, 0.8f), 3,
                Look(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, true, true, true, 0.7f, 5, 2, 0x11223344, true),
                Lines(LineStyle.CONTOUR, 0.1f, 0.2f, 0.3f, 5, false),
                Cutout(true, 0.1f, 0.2f, true, listOf(Pt(0.1f, 0.2f)), listOf(Stroke(listOf(Pt(0.3f, 0.4f)), 0.05f, false))), 8,
            ),
            Placement(0.1f, 0.2f, 0.3f, 44f, true, true, List(4) { Pt(it * 0.01f, 0.02f) }), 0.33f, true,
            Guides(GridStyle.DIAGONALS, 9, true, true, false), CameraSettings(2f, true, 0.5f, true, SteadyMode.FOLLOW),
            Calibration(0.01f, 2f), TraceOptions(true, true, true, 4),
        )
        val s = store.save(make().copy(settings = settings, tracedMs = 77))
        assertEquals(s, SessionStore(tmp.root).load(s.id))
    }

    @Test fun incompleteAndFutureJsonStillOpens() {
        val s = make()
        file(s.id, "session.json").writeText("""{"id":"x","name":"Old","settings":{"opacity":0.7,"newThing":1,"camera":{"steady":"WARP"}}}""")
        val l = store.load(s.id)!!
        assertEquals("Old", l.name); assertEquals(s.id, l.id)
        assertEquals(0.7f, l.settings.opacity, 0f); assertEquals(SteadyMode.OFF, l.settings.camera.steady)
    }

    @Test fun damagedJsonFallsBackToBackupThenDefaults() {
        val s = make(); store.save(s.copy(name = "Second"))
        file(s.id, "session.json").writeText("{ half")
        assertEquals("Cat", store.load(s.id)!!.name)
        file(s.id, "session.bak").delete()
        assertEquals("Recovered session", store.load(s.id)!!.name)
    }

    @Test fun trashRestoreDuplicatePurge() {
        val s = make(); val d = store.duplicate(s.id)!!
        assertNotEquals(s.id, d.id); assertEquals("Cat copy", d.name); assertEquals("img", store.image(d.id).readText())
        store.moveToTrash(s.id)
        assertEquals(listOf(d.id), store.all().map { it.id }); assertEquals(listOf(s.id), store.trash().map { it.id })
        store.restore(s.id); assertEquals(2, store.all().size)
        store.moveToTrash(s.id); now += SessionStore.TRASH_MS + 1; store.purge()
        assertTrue(store.trash().isEmpty()); assertNull(store.load(s.id)); assertEquals(1, store.all().size)
    }

    @Test fun failedImportLeavesNothingAndFailedReplaceKeepsOld() {
        try { store.create("x") { throw IOException("no") }; fail() } catch (_: IOException) {}
        assertTrue(store.all().isEmpty()); assertEquals(0, File(tmp.root, "sessions").list()!!.size)
        val s = make()
        try { store.replaceImage(s.id) { throw IOException("no") }; fail() } catch (_: IOException) {}
        assertEquals("img", store.image(s.id).readText())
        store.image(s.id).delete(); assertFalse(store.hasImage(s.id)); assertNotNull(store.load(s.id))
    }

    @Test fun lateAutosaveCannotReviveADeletedSession() {
        val s = make(); store.deleteForever(s.id)
        try { store.save(s); fail() } catch (_: IOException) {}
        assertNull(store.load(s.id))
    }
}
