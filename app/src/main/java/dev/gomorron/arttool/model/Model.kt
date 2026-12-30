package dev.gomorron.arttool.model

import kotlinx.serialization.Serializable

/*
 * Everything a tracing session remembers. Every field has a default, so a session written by an
 * older version (or one with missing fields) still opens.
 */

@Serializable
data class Pt(val x: Float = 0f, val y: Float = 0f) {
    operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
    operator fun times(k: Float) = Pt(x * k, y * k)
}

/** Fractions of the source image. */
@Serializable
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val isFull get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f
}

@Serializable
data class Look(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val midtones: Float = 0f,
    val saturation: Float = 1f,
    val sharpen: Float = 0f,
    val smooth: Float = 0f,
    val grayscale: Boolean = false,
    val invert: Boolean = false,
    /** Pure black and white. */
    val mono: Boolean = false,
    val monoLevel: Float = 0f,
    /** 0 is off, otherwise the number of flat tones. */
    val tones: Int = 0,
    /** -1 shows every tone, otherwise only this one (0 is the darkest). */
    val toneOnly: Int = -1,
    /** ARGB, 0 is off. Dark areas take this colour. */
    val tint: Int = 0,
    /** Turns white paper transparent so only the marks cover the camera view. */
    val dropWhite: Boolean = false,
)

@Serializable
enum class LineStyle { OFF, INK, PENCIL, CONTOUR, SCAN }

@Serializable
data class Lines(
    val style: LineStyle = LineStyle.OFF,
    val detail: Float = 0.5f,
    val weight: Float = 0.35f,
    val despeckle: Float = 0.3f,
    val color: Int = 0xFF101418.toInt(),
    val clearPaper: Boolean = true,
)

/** A brush mark on the cutout, in source-image fractions. Radius is a fraction of the long side. */
@Serializable
data class Stroke(val points: List<Pt> = emptyList(), val radius: Float = 0.02f, val erase: Boolean = true)

@Serializable
data class Cutout(
    val enabled: Boolean = false,
    val tolerance: Float = 0.35f,
    val soften: Float = 0.3f,
    val enclosed: Boolean = false,
    val seeds: List<Pt> = emptyList(),
    val strokes: List<Stroke> = emptyList(),
)

@Serializable
data class ImageRecipe(
    val crop: Crop = Crop(),
    val quarterTurns: Int = 0,
    val look: Look = Look(),
    val lines: Lines = Lines(),
    val cutout: Cutout = Cutout(),
    /** 0 is off, otherwise squares along the long side, drawn into the reference itself. */
    val gridOnImage: Int = 0,
)

/**
 * Where the guide sits. Lengths are fractions of the view's short side, so a session keeps its
 * physical size and centre when the phone is turned or the session moves to another screen.
 */
@Serializable
data class Placement(
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 0.85f,
    val rotation: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    /** Perspective offsets for top-left, top-right, bottom-right, bottom-left; fractions of the long side. */
    val corners: List<Pt> = NO_CORNERS,
) {
    val hasPerspective get() = corners.any { it.x != 0f || it.y != 0f }

    companion object {
        val NO_CORNERS = List(4) { Pt() }
        const val MIN_SCALE = 0.05f
        const val MAX_SCALE = 12f
    }
}

@Serializable
enum class GridStyle { OFF, SQUARES, THIRDS, DIAGONALS }

@Serializable
data class Guides(
    val grid: GridStyle = GridStyle.OFF,
    val divisions: Int = 6,
    val center: Boolean = false,
    val outline: Boolean = false,
    val level: Boolean = true,
)

@Serializable
enum class SteadyMode { OFF, STABILIZE, FOLLOW }

@Serializable
data class CameraSettings(
    val zoom: Float = 1f,
    val torch: Boolean = false,
    /** -1..1 across the range the camera supports. */
    val exposure: Float = 0f,
    val holdExposure: Boolean = false,
    val steady: SteadyMode = SteadyMode.OFF,
)

/** How large one millimetre on the paper is, in view short sides, at the zoom it was measured at. */
@Serializable
data class Calibration(val unitsPerMm: Float = 0f, val zoom: Float = 1f)

@Serializable
data class TraceOptions(
    val volumeKeys: Boolean = false,
    val fullBrightness: Boolean = false,
    val bumpAlert: Boolean = false,
    /** Seconds for one fade out and back in; 0 is off. */
    val pulseSeconds: Int = 0,
)

@Serializable
data class TraceSettings(
    val image: ImageRecipe = ImageRecipe(),
    val placement: Placement = Placement(),
    val opacity: Float = 0.5f,
    val locked: Boolean = false,
    val guides: Guides = Guides(),
    val camera: CameraSettings = CameraSettings(),
    val calibration: Calibration = Calibration(),
    val trace: TraceOptions = TraceOptions(),
)

@Serializable
data class Session(
    val id: String,
    val name: String = "Untitled",
    val created: Long = 0,
    val updated: Long = 0,
    val tracedMs: Long = 0,
    val settings: TraceSettings = TraceSettings(),
    val deletedAt: Long = 0,
)

/** One-tap starting points. They replace the look and lines only, never crop, cutout or placement. */
enum class Preset(val label: String, val look: Look, val lines: Lines) {
    ORIGINAL("Original", Look(), Lines()),
    INK("Ink lines", Look(), Lines(style = LineStyle.INK)),
    PENCIL("Pencil", Look(), Lines(style = LineStyle.PENCIL)),
    CONTOUR("Contour", Look(), Lines(style = LineStyle.CONTOUR)),
    SCAN("Clean scan", Look(), Lines(style = LineStyle.SCAN)),
    MONO("Stencil", Look(mono = true, dropWhite = true), Lines()),
    VALUES("5 tones", Look(tones = 5), Lines()),
    GRAY("Grayscale", Look(grayscale = true, contrast = 0.15f), Lines()),
    BLUE("Blue pencil", Look(), Lines(style = LineStyle.INK, color = 0xFF1E88E5.toInt())),
    GLOW("On dark paper", Look(), Lines(style = LineStyle.INK, color = 0xFFFFFFFF.toInt())),
}
