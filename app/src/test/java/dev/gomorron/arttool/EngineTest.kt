package dev.gomorron.arttool

import dev.gomorron.arttool.imaging.*
import dev.gomorron.arttool.model.*
import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    private val white = -1
    private val black = 0xFF000000.toInt()
    private val red = 0xFFCC2020.toInt()

    private fun raster(w: Int, h: Int, f: (Int, Int) -> Int) = Raster(w, h, IntArray(w * h) { f(it % w, it / w) })
    private fun alpha(c: Int) = c ushr 24
    private fun square(bg: Int = white, fg: Int = black) =
        raster(200, 200) { x, y -> if (x in 60..139 && y in 60..139) fg else bg }

    private fun lines(style: LineStyle) = Engine().render(square(), ImageRecipe(lines = Lines(style = style)))

    @Test fun defaultRecipeLeavesPixelsAlone() {
        val r = square()
        assertArrayEquals(r.px, Engine().render(r, ImageRecipe()).px)
    }

    @Test fun lineStylesKeepOutlineAndDropFlatAreas() {
        for (s in listOf(LineStyle.INK, LineStyle.CONTOUR)) {
            val out = lines(s)
            assertTrue("$s edge", (56..64).any { alpha(out[it, 100]) > 180 })
            assertEquals("$s paper", 0, alpha(out[15, 15]))
            assertEquals("$s inside", 0, alpha(out[100, 100]))
        }
    }

    @Test fun contourIsConnectedAroundTheShape() {
        val out = lines(LineStyle.CONTOUR)
        for (y in 66..134) assertTrue("gap at $y", (55..65).any { alpha(out[it, y]) > 100 })
    }

    @Test fun pencilKeepsEdge() {
        val out = lines(LineStyle.PENCIL)
        assertTrue((56..66).any { alpha(out[it, 100]) > 60 })
        assertTrue(alpha(out[15, 15]) < 5)
    }

    @Test fun scanSurvivesUnevenLight() {
        // A stroke that is lighter on the bright side than the paper is on the dark side.
        val r = raster(400, 300) { x, y ->
            val paper = 90 + x * 160 / 400
            val v = if (y in 148..151) paper * 6 / 10 else paper
            argb(255, v, v, v)
        }
        val out = Engine().render(r, ImageRecipe(lines = Lines(style = LineStyle.SCAN)))
        for (x in listOf(40, 200, 360)) {
            assertTrue("stroke $x", alpha(out[x, 150]) > 180)
            assertTrue("paper $x", alpha(out[x, 60]) < 20)
        }
    }

    @Test fun despeckleRemovesDotsButKeepsLines() {
        val p = Plane(100, 100)
        p.v[50 * 100 + 50] = 1f
        for (x in 10..60) p.v[20 * 100 + x] = 1f
        despeckle(p, 10)
        assertEquals(0f, p.v[50 * 100 + 50], 0f)
        assertEquals(1f, p.v[20 * 100 + 30], 0f)
    }

    @Test fun lineColourIsUsedAndOpaquePaperStaysOpaque() {
        val blue = 0xFF1E88E5.toInt()
        val out = Engine().render(square(), ImageRecipe(lines = Lines(style = LineStyle.INK, color = blue)))
        assertTrue(out.px.filter { alpha(it) > 0 }.all { it and 0xFFFFFF == blue and 0xFFFFFF })
        val solid = Engine().render(square(), ImageRecipe(lines = Lines(style = LineStyle.INK, clearPaper = false)))
        assertTrue(solid.px.all { alpha(it) == 255 })
    }

    @Test fun monochromeHasOnlyTwoValues() {
        val g = raster(256, 40) { x, _ -> argb(255, x, 255 - x, x) }
        val out = Engine().render(g, ImageRecipe(look = Look(mono = true)))
        assertEquals(setOf(white, black), out.px.toSet())
    }

    @Test fun tonesQuantiseAndIsolate() {
        val g = raster(256, 10) { x, _ -> argb(255, x, x, x) }
        assertEquals(4, Engine().render(g, ImageRecipe(look = Look(tones = 4))).px.toSet().size)
        val one = Engine().render(g, ImageRecipe(look = Look(tones = 4, toneOnly = 0)))
        assertEquals(64, (0 until 256).count { alpha(one[it, 5]) > 0 })
        val lightest = Engine().render(g, ImageRecipe(look = Look(tones = 4, toneOnly = 3, dropWhite = true)))
        assertEquals(64, (0 until 256).count { alpha(lightest[it, 5]) > 0 })
    }

    @Test fun invertBrightnessGreyAndDropWhite() {
        val inv = Engine().render(square(), ImageRecipe(look = Look(invert = true)))
        assertEquals(black, inv[5, 5]); assertEquals(white, inv[100, 100])
        val grey = Engine().render(square(fg = red), ImageRecipe(look = Look(grayscale = true)))[100, 100]
        assertTrue((grey shr 16 and 255) == (grey and 255))
        val mid = raster(9, 9) { _, _ -> argb(255, 100, 100, 100) }
        assertTrue(Engine().render(mid, ImageRecipe(look = Look(brightness = 0.3f)))[4, 4] and 255 > 100)
        val drop = Engine().render(square(fg = red), ImageRecipe(look = Look(dropWhite = true)))
        assertEquals(0, alpha(drop[5, 5])); assertTrue(alpha(drop[100, 100]) > 200)
    }

    @Test fun cutoutRemovesBackdropOnly() {
        val e = Engine()
        val r = raster(200, 200) { x, y ->
            if (x in 60..139 && y in 60..139) red else argb(255, 200 + x % 5, 205 + y % 5, 210)
        }
        val out = e.render(r, ImageRecipe(cutout = Cutout(enabled = true)))
        assertEquals(0, alpha(out[10, 10])); assertEquals(255, alpha(out[100, 100]))
        assertEquals(0.84f, e.lastRemoved, 0.03f)
    }

    @Test fun cutoutHolesNeedOptInOrATap() {
        val ring = raster(200, 200) { x, y ->
            if (x in 40..159 && y in 40..159 && !(x in 80..119 && y in 80..119)) red else white
        }
        fun hole(c: Cutout) = alpha(Engine().render(ring, ImageRecipe(cutout = c))[100, 100])
        assertEquals(255, hole(Cutout(enabled = true)))
        assertEquals(0, hole(Cutout(enabled = true, enclosed = true)))
        assertEquals(0, hole(Cutout(enabled = true, seeds = listOf(Pt(0.5f, 0.5f)))))
    }

    @Test fun brushErasesAndRestoresInPlaceAfterCropAndTurn() {
        val r = square(fg = red)
        val c = Cutout(enabled = true, strokes = listOf(Stroke(listOf(Pt(0.4f, 0.4f)), 0.03f)))
        val recipe = ImageRecipe(crop = Crop(0.25f, 0.25f, 0.75f, 0.75f), quarterTurns = 1, cutout = c)
        val out = Engine().render(r, recipe)
        val at = Geometry.toCropped(Pt(0.4f, 0.4f), recipe.crop, 1)
        assertEquals(0, alpha(out[(at.x * out.width).toInt(), (at.y * out.height).toInt()]))
        assertEquals(255, alpha(out[50, 50]))
        val back = c.copy(strokes = c.strokes + Stroke(listOf(Pt(0.4f, 0.4f)), 0.03f, erase = false))
        val undone = Engine().render(r, recipe.copy(cutout = back))
        assertEquals(255, alpha(undone[(at.x * out.width).toInt(), (at.y * out.height).toInt()]))
    }

    @Test fun cropAndTurnMovePixelsLikeTheGeometrySays() {
        val r = raster(40, 20) { x, y -> argb(255, x, y, 0) }
        for (t in 0..3) {
            val crop = Crop(0.25f, 0.5f, 1f, 1f)
            val out = Engine.cropAndTurn(r, crop, t)
            val src = Pt((30 + 0.5f) / 40, (12 + 0.5f) / 20)
            val p = Geometry.toCropped(src, crop, t)
            assertEquals("turn $t", argb(255, 30, 12, 0), out[(p.x * out.width).toInt(), (p.y * out.height).toInt()])
            val b = Geometry.fromCropped(p, crop, t)
            assertEquals(src.x, b.x, 1e-4f); assertEquals(src.y, b.y, 1e-4f)
        }
    }

    @Test fun degenerateSizesDoNotCrash() {
        for ((w, h) in listOf(1 to 1, 1 to 50, 3 to 2)) for (s in LineStyle.entries) {
            Engine().render(
                raster(w, h) { _, _ -> red },
                ImageRecipe(Crop(0.4f, 0.4f, 0.6f, 0.6f), 1, Look(sharpen = 1f, smooth = 1f, tones = 3), Lines(s), Cutout(true), 4),
            )
        }
    }

    @Test fun transparentPixelsCountAsPaper() {
        val r = raster(100, 100) { x, _ -> if (x < 50) 0 else white }
        val out = Engine().render(r, ImageRecipe(lines = Lines(style = LineStyle.INK)))
        assertTrue(out.px.all { alpha(it) == 0 })
    }
}
