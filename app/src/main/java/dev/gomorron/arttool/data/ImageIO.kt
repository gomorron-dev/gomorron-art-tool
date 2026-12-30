package dev.gomorron.arttool.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import dev.gomorron.arttool.imaging.Raster
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** An image problem with a message that can be shown as it is. */
class ImageProblem(message: String, cause: Throwable? = null) : Exception(message, cause)

object ImageIO {
    /** Long side of the copy kept in a session: more detail than any phone screen shows. */
    const val STORED = 3000
    /** Long side used while tracing. */
    const val WORKING = 1800
    const val DRAFT = 640

    fun decode(resolver: ContentResolver, uri: Uri): Bitmap = decode(STORED) { ImageDecoder.createSource(resolver, uri) }

    fun decode(file: File, maxSide: Int): Bitmap {
        if (file.length() == 0L) throw ImageProblem("The saved picture is missing or empty.")
        return decode(maxSide) { ImageDecoder.createSource(file) }
    }

    private fun decode(maxSide: Int, source: () -> ImageDecoder.Source): Bitmap = try {
        try {
            decodeAt(source(), maxSide)
        } catch (_: OutOfMemoryError) {
            decodeAt(source(), maxSide / 2)
        }
    } catch (e: OutOfMemoryError) {
        throw ImageProblem("The phone ran out of memory opening this picture. Close other apps or choose a smaller picture.", e)
    } catch (e: ImageDecoder.DecodeException) {
        throw ImageProblem(
            when (e.error) {
                ImageDecoder.DecodeException.SOURCE_INCOMPLETE -> "This picture is incomplete. It may not have finished downloading."
                ImageDecoder.DecodeException.SOURCE_EXCEPTION -> "This picture could not be read. It may have been moved or deleted."
                else -> "This file is damaged, or it is not a picture type this phone can open. Try a JPEG, PNG or WebP."
            }, e,
        )
    } catch (e: FileNotFoundException) {
        throw ImageProblem("This picture is no longer available. It may have been moved or deleted.", e)
    } catch (e: SecurityException) {
        throw ImageProblem("The app no longer has permission to read this picture. Choose it again.", e)
    } catch (e: IOException) {
        throw ImageProblem("This file could not be opened as a picture. Try a JPEG, PNG or WebP.", e)
    } catch (e: RuntimeException) { // content providers from other apps can throw anything
        throw ImageProblem("The app that holds this picture did not hand it over. Save it to the phone and try again.", e)
    }

    // The decoder applies the photo's own rotation and scales while reading, so huge files never fully load.
    private fun decodeAt(source: ImageDecoder.Source, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val long = max(info.size.width, info.size.height)
            if (long > maxSide) {
                val k = maxSide.toFloat() / long
                d.setTargetSize(max(1, (info.size.width * k).roundToInt()), max(1, (info.size.height * k).roundToInt()))
            }
        }

    fun write(b: Bitmap, file: File) = file.outputStream().use {
        val ok = if (b.hasAlpha()) b.compress(Bitmap.CompressFormat.PNG, 100, it) else b.compress(Bitmap.CompressFormat.JPEG, 95, it)
        if (!ok) throw IOException("Could not write the picture")
        it.fd.sync()
    }

    fun writeThumb(b: Bitmap, file: File) {
        val k = 360f / max(b.width, b.height)
        val t = Bitmap.createBitmap(max(1, (b.width * k).toInt()), max(1, (b.height * k).toInt()), Bitmap.Config.ARGB_8888)
        Canvas(t).apply {
            drawBitmap(b, null, RectF(0f, 0f, t.width.toFloat(), t.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        file.outputStream().use { t.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    fun toRaster(b: Bitmap): Raster = Raster(b.width, b.height).also { b.getPixels(it.px, 0, b.width, 0, 0, b.width, b.height) }
    fun toBitmap(r: Raster): Bitmap = Bitmap.createBitmap(r.px, r.width, r.height, Bitmap.Config.ARGB_8888)

    /** Built-in practice picture: a morning cup in front of a sunrise. */
    fun sample(): Bitmap {
        val b = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun fill(color: String) { p.shader = null; p.style = Paint.Style.FILL; p.color = Color.parseColor(color) }
        fun line(color: String, w: Float) { p.shader = null; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = w; p.color = Color.parseColor(color) }
        c.drawColor(Color.parseColor("#F3EFE2"))
        line("#E08A1E", 16f)
        for (i in 0..12) {
            val a = Math.PI + Math.PI * i / 12
            val r2 = if (i % 2 == 0) 470f else 420f
            c.drawLine(600 + 350 * cos(a).toFloat(), 620 + 350 * sin(a).toFloat(), 600 + r2 * cos(a).toFloat(), 620 + r2 * sin(a).toFloat(), p)
        }
        fill("#F5C84B"); c.drawArc(RectF(300f, 320f, 900f, 920f), 180f, 180f, true, p)
        fill("#4F8A7B"); c.drawPath(Path().apply { moveTo(60f, 760f); lineTo(330f, 480f); lineTo(520f, 690f); lineTo(700f, 540f); lineTo(1140f, 760f); close() }, p)
        fill("#2D5F56"); c.drawRect(60f, 740f, 1140f, 790f, p)
        line("#8C3B2A", 46f); c.drawArc(RectF(690f, 760f, 930f, 960f), -80f, 180f, false, p)
        val cup = Path().apply { moveTo(360f, 700f); lineTo(800f, 700f); cubicTo(800f, 900f, 760f, 1040f, 680f, 1060f); lineTo(480f, 1060f); cubicTo(400f, 1040f, 360f, 900f, 360f, 700f); close() }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(360f, 0f, 800f, 0f, Color.parseColor("#D9694A"), Color.parseColor("#9C3F2B"), Shader.TileMode.CLAMP)
        c.drawPath(cup, p)
        fill("#F8E9D8"); c.drawOval(RectF(360f, 655f, 800f, 745f), p)
        fill("#4A2A1C"); c.drawOval(RectF(385f, 672f, 775f, 732f), p)
        fill("#B9AE94"); c.drawOval(RectF(300f, 1050f, 860f, 1100f), p)
        line("#7C7566", 12f)
        for (x in listOf(480f, 580f, 680f)) c.drawPath(Path().apply { moveTo(x, 640f); cubicTo(x - 50, 590f, x + 50, 550f, x, 500f) }, p)
        b.setHasAlpha(false)
        return b
    }
}
