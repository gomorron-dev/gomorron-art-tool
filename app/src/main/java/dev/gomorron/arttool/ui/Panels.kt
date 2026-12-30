package dev.gomorron.arttool.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.gomorron.arttool.AppViewModel
import dev.gomorron.arttool.camera.CameraRig
import dev.gomorron.arttool.model.CameraSettings
import dev.gomorron.arttool.model.Crop
import dev.gomorron.arttool.model.Cutout
import dev.gomorron.arttool.model.Geometry
import dev.gomorron.arttool.model.GridStyle
import dev.gomorron.arttool.model.Guides
import dev.gomorron.arttool.model.ImageRecipe
import dev.gomorron.arttool.model.LineStyle
import dev.gomorron.arttool.model.Lines
import dev.gomorron.arttool.model.Look
import dev.gomorron.arttool.model.Placement
import dev.gomorron.arttool.model.Preset
import dev.gomorron.arttool.model.SteadyMode
import dev.gomorron.arttool.model.TraceSettings
import dev.gomorron.arttool.steady.PaperTracker
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private fun AppViewModel.image(key: String, f: (ImageRecipe) -> ImageRecipe) = edit(key) { it.copy(image = f(it.image)) }
private fun AppViewModel.look(key: String, f: (Look) -> Look) = image(key) { it.copy(look = f(it.look)) }
private fun AppViewModel.lines(key: String, f: (Lines) -> Lines) = image(key) { it.copy(lines = f(it.lines)) }
private fun AppViewModel.cutout(key: String, f: (Cutout) -> Cutout) = image(key) { it.copy(cutout = f(it.cutout)) }
private fun AppViewModel.guides(key: String, f: (Guides) -> Guides) = edit(key) { it.copy(guides = f(it.guides)) }
private fun AppViewModel.camera(key: String, f: (CameraSettings) -> CameraSettings) = edit(key) { it.copy(camera = f(it.camera)) }

/** The one door for placement buttons: does nothing while the guide is locked. */
fun AppViewModel.place(key: String, f: (Placement) -> Placement) = edit(key) { if (it.locked) it else it.copy(placement = f(it.placement)) }

/** Locks, or unlocks while keeping the guide exactly where paper-following has taken it. */
fun AppViewModel.setLocked(rig: CameraRig, on: Boolean) {
    val d = rig.drift
    edit("lock") { if (on) it.copy(locked = true) else settle(it, rig, d).copy(locked = false) }
}

private fun settle(s: TraceSettings, rig: CameraRig, d: dev.gomorron.arttool.model.Similarity) =
    if (rig.viewWidth <= 0) s else s.copy(placement = Geometry.absorb(s.placement, d, rig.viewWidth, rig.viewHeight))

@Composable
fun PlacePanel(vm: AppViewModel, rig: CameraRig, corners: Boolean, onCorners: (Boolean) -> Unit, onMeasure: () -> Unit) {
    val s = vm.settings
    val p = s.placement
    val free = !s.locked
    var fine by rememberSaveable { mutableStateOf(true) }
    val step = if (fine) 0.002f else 0.02f
    if (!free) Body("The guide is locked. Unlock it to move, resize or turn it.")
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.KeyboardArrowLeft, "Nudge left", free) { vm.place("nudge") { it.copy(x = it.x - step) } }
            Column {
                IconAction(Icons.Rounded.KeyboardArrowUp, "Nudge up", free) { vm.place("nudge") { it.copy(y = it.y - step) } }
                IconAction(Icons.Rounded.KeyboardArrowDown, "Nudge down", free) { vm.place("nudge") { it.copy(y = it.y + step) } }
            }
            IconAction(Icons.Rounded.KeyboardArrowRight, "Nudge right", free) { vm.place("nudge") { it.copy(x = it.x + step) } }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val k = if (fine) 1.005f else 1.05f
                IconAction(Icons.Rounded.Remove, "Smaller", free) { vm.place("size") { it.copy(scale = (it.scale / k).coerceAtLeast(Placement.MIN_SCALE)) } }
                Text(percent(p.scale), Modifier.width(52.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconAction(Icons.Rounded.Add, "Larger", free) { vm.place("size") { it.copy(scale = (it.scale * k).coerceAtMost(Placement.MAX_SCALE)) } }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val d = if (fine) 0.1f else 1f
                IconAction(Icons.AutoMirrored.Rounded.RotateLeft, "Turn left", free) { vm.place("turn") { it.copy(rotation = Geometry.normalize(it.rotation - d)) } }
                Text(String.format(Locale.getDefault(), "%.1f°", p.rotation), Modifier.width(52.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconAction(Icons.AutoMirrored.Rounded.RotateRight, "Turn right", free) { vm.place("turn") { it.copy(rotation = Geometry.normalize(it.rotation + d)) } }
            }
        }
    }
    Chips(listOf(true to "Fine steps", false to "Big steps"), fine, free) { fine = it }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Tool(Icons.Rounded.Flip, "Mirror", active = p.flipH, enabled = free) { vm.place("flipH") { it.copy(flipH = !it.flipH) } }
        Tool(Icons.Rounded.SwapVert, "Flip", active = p.flipV, enabled = free) { vm.place("flipV") { it.copy(flipV = !it.flipV) } }
        Tool(Icons.AutoMirrored.Rounded.RotateRight, "Turn 90°", enabled = free) { vm.place("turn90") { it.copy(rotation = Geometry.normalize(it.rotation + 90)) } }
        Tool(Icons.Rounded.CenterFocusStrong, "Centre", enabled = free) { vm.place("centre") { it.copy(x = 0f, y = 0f) } }
        Tool(Icons.Rounded.RestartAlt, "Reset", enabled = free) { vm.edit("reset") { it.copy(placement = Placement(), opacity = TraceSettings().opacity) } }
    }
    SwitchRow("Match the paper's perspective", corners, "Drag the four corners onto the paper when the phone looks at it from an angle.", free, onCorners)
    if (p.hasPerspective) TextButton({ vm.place("square") { it.copy(corners = Placement.NO_CORNERS) } }, enabled = free) { Text("Make the corners square again") }
    HorizontalDivider()
    Heading("Real size")
    val b = vm.guide?.bitmap
    val size = b?.let { Geometry.paperSizeMm(s, it.width, it.height) }
    if (b == null || size == null) {
        Body("Measure something on your paper once, and the app can draw the guide at an exact size in centimetres.")
    } else {
        Body(String.format(Locale.getDefault(), "The guide is %.1f × %.1f cm on the paper.", size.first / 10, size.second / 10))
        var width by rememberSaveable { mutableStateOf("") }
        val mm = width.replace(',', '.').toFloatOrNull()?.times(10)?.takeIf { it in 5f..5000f }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                width, { width = it.take(6) }, Modifier.weight(1f), label = { Text("Width in cm") }, singleLine = true, enabled = free,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Button({ mm?.let { m -> Geometry.scaleForWidthMm(s, m, b.width, b.height)?.let { k -> vm.place("real") { it.copy(scale = k) } } } }, enabled = free && mm != null) { Text("Set size") }
        }
    }
    OutlinedButton(onMeasure) { Text(if (size == null) "Measure the paper" else "Measure again") }
}

@Composable
fun LookPanel(vm: AppViewModel) {
    val l = vm.settings.image.look
    val current = Preset.entries.firstOrNull { it.look == l && it.lines == vm.settings.image.lines }
    Heading("Quick styles")
    Chips(Preset.entries.map { it to it.label }, current) { p -> vm.image("preset") { it.copy(look = p.look, lines = p.lines) } }
    SliderRow("Brightness", l.brightness, -1f..1f, signed(l.brightness)) { v -> vm.look("brightness") { it.copy(brightness = v) } }
    SliderRow("Contrast", l.contrast, -1f..1f, signed(l.contrast)) { v -> vm.look("contrast") { it.copy(contrast = v) } }
    SliderRow("Midtones", l.midtones, -1f..1f, signed(l.midtones)) { v -> vm.look("midtones") { it.copy(midtones = v) } }
    SliderRow("Colour strength", l.saturation, 0f..2f, percent(l.saturation), !l.grayscale && !l.mono && l.tones == 0) { v -> vm.look("saturation") { it.copy(saturation = v) } }
    SliderRow("Sharpen", l.sharpen, 0f..1f, percent(l.sharpen)) { v -> vm.look("sharpen") { it.copy(sharpen = v) } }
    SliderRow("Smooth", l.smooth, 0f..1f, percent(l.smooth)) { v -> vm.look("smooth") { it.copy(smooth = v) } }
    SwitchRow("Grayscale", l.grayscale) { v -> vm.look("grayscale") { it.copy(grayscale = v) } }
    SwitchRow("Invert", l.invert, "Swaps light and dark.") { v -> vm.look("invert") { it.copy(invert = v) } }
    SwitchRow("Monochrome", l.mono, "Pure black and white, like a stencil.") { v -> vm.look("mono") { it.copy(mono = v, tones = if (v) 0 else it.tones) } }
    if (l.mono) SliderRow("Black amount", l.monoLevel, -1f..1f, signed(l.monoLevel)) { v -> vm.look("monoLevel") { it.copy(monoLevel = v) } }
    SwitchRow("See-through whites", l.dropWhite, "Only the dark parts cover your paper.") { v -> vm.look("dropWhite") { it.copy(dropWhite = v) } }
    HorizontalDivider()
    Heading("Shading steps")
    Body("Reduces the picture to a few flat tones. Pick one tone to shade just that layer.")
    Chips(listOf(0 to "Off") + (2..8).map { it to "$it" }, l.tones) { n -> vm.look("tones") { it.copy(tones = n, toneOnly = -1, mono = if (n > 0) false else it.mono) } }
    if (l.tones > 0) Chips(
        listOf(-1 to "All tones") + (0 until l.tones).map { it to when (it) { 0 -> "Darkest"; l.tones - 1 -> "Lightest"; else -> "Tone ${it + 1}" } }, l.toneOnly,
    ) { n -> vm.look("toneOnly") { it.copy(toneOnly = n) } }
    HorizontalDivider()
    Heading("Colour filter")
    Swatches(listOf(0 to "No colour filter") + INKS.drop(2), l.tint) { c -> vm.look("tint") { it.copy(tint = c) } }
    TextButton({ vm.image("resetLook") { it.copy(look = Look()) } }, enabled = l != Look()) { Text("Reset look") }
}

@Composable
fun LinesPanel(vm: AppViewModel) {
    val l = vm.settings.image.lines
    Heading("Pull out the lines")
    Chips(
        listOf(LineStyle.OFF to "Off", LineStyle.INK to "Ink", LineStyle.PENCIL to "Pencil", LineStyle.CONTOUR to "Contour", LineStyle.SCAN to "Clean scan"), l.style,
    ) { v -> vm.lines("style") { it.copy(style = v) } }
    Body(
        when (l.style) {
            LineStyle.OFF -> "Shows the picture as it is. Choose a style to keep only its lines."
            LineStyle.INK -> "Expressive outlines. Good for photos and illustrations."
            LineStyle.PENCIL -> "Soft lines that keep some shading. Good for portraits."
            LineStyle.CONTOUR -> "One thin, even line along each edge. Good for transferring shapes."
            LineStyle.SCAN -> "For photos of drawings. Removes shadows and keeps the strokes."
        },
    )
    if (l.style == LineStyle.OFF) return
    SliderRow("Detail", l.detail, 0f..1f, percent(l.detail)) { v -> vm.lines("detail") { it.copy(detail = v) } }
    SliderRow(if (l.style == LineStyle.PENCIL) "Shading width" else "Line weight", l.weight, 0f..1f, percent(l.weight)) { v -> vm.lines("weight") { it.copy(weight = v) } }
    if (l.style != LineStyle.PENCIL) SliderRow("Remove specks", l.despeckle, 0f..1f, percent(l.despeckle)) { v -> vm.lines("despeckle") { it.copy(despeckle = v) } }
    Heading("Line colour")
    Swatches(INKS, l.color) { c -> vm.lines("lineColor") { it.copy(color = c) } }
    SwitchRow("See-through paper", l.clearPaper, "Shows only the lines over your paper.") { v -> vm.lines("clearPaper") { it.copy(clearPaper = v) } }
}

@Composable
fun CutoutPanel(vm: AppViewModel, tool: CutTool, onTool: (CutTool) -> Unit, brush: Float, onBrush: (Float) -> Unit) {
    val c = vm.settings.image.cutout
    if (!c.enabled) {
        Heading("Remove the background")
        Body("The app finds the colours around the edge of the picture and clears them. It works best on plain backdrops; busy photos may need tapping and brushing. Everything happens on this phone, and your original picture is kept.")
        Button({ vm.cutout("cutOn") { it.copy(enabled = true) } }) { Text("Remove background") }
        return
    }
    if (vm.guideReadyForCutout) when {
        vm.removedShare > 0.97f -> Body("Almost everything was removed. Lower Reach, or put the background back.", color = MaterialTheme.colorScheme.error)
        vm.removedShare < 0.005f -> Body("No plain backdrop was found. Raise Reach, or tap the area you want gone.", color = MaterialTheme.colorScheme.error)
    }
    Chips(CutTool.entries.map { it to it.label }, tool, onPick = onTool)
    if (tool == CutTool.PICK) Body("Tap any background area that is still there. Pinch to zoom in.")
    else SliderRow("Brush size", brush, 0.004f..0.08f, percent(brush / 0.08f), onChange = onBrush)
    SliderRow("Reach", c.tolerance, 0f..1f, percent(c.tolerance)) { v -> vm.cutout("tolerance") { it.copy(tolerance = v) } }
    SliderRow("Soft edge", c.soften, 0f..1f, percent(c.soften)) { v -> vm.cutout("soften") { it.copy(soften = v) } }
    SwitchRow("Clear enclosed areas too", c.enclosed, "Such as the gap inside a handle.") { v -> vm.cutout("enclosed") { it.copy(enclosed = v) } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ vm.cutout("clearMarks") { it.copy(seeds = emptyList(), strokes = emptyList()) } }, enabled = c.seeds.isNotEmpty() || c.strokes.isNotEmpty()) { Text("Clear my edits") }
        TextButton({ vm.cutout("cutOff") { it.copy(enabled = false) } }) { Text("Put background back") }
    }
}

private val AppViewModel.guideReadyForCutout get() = guide?.let { it.final && it.recipe.cutout == settings.image.cutout } == true

@Composable
fun CropPanel(vm: AppViewModel) {
    val o = vm.original ?: return
    val turns = vm.settings.image.quarterTurns
    val aspect = if (turns.mod(2) == 0) o.width.toFloat() / o.height else o.height.toFloat() / o.width
    Heading("Crop to a shape")
    val a4 = 1.41421f
    Chips(listOf(0f to "Whole picture", 1f to "Square", 1 / a4 to "A4 upright", a4 to "A4 wide", 0.8f to "4:5", 4 / 3f to "4:3", 16 / 9f to "16:9"), null) { ratio ->
        vm.image("cropShape") {
            it.copy(
                crop = if (ratio == 0f) Crop() else {
                    val w = min(1f, ratio / aspect)
                    val h = min(1f, aspect / ratio)
                    cropFromShown(Rect((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2), it.quarterTurns)
                },
            )
        }
    }
    Heading("Turn the picture")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tool(Icons.AutoMirrored.Rounded.RotateLeft, "Left") { vm.image("quarter") { it.copy(quarterTurns = (it.quarterTurns + 3).mod(4)) } }
        Tool(Icons.AutoMirrored.Rounded.RotateRight, "Right") { vm.image("quarter") { it.copy(quarterTurns = (it.quarterTurns + 1).mod(4)) } }
    }
    Body("Drag the corners or edges of the frame. Nothing is thrown away; you can change the crop later.")
}

@Composable
fun GuidesPanel(vm: AppViewModel) {
    val g = vm.settings.guides
    Heading("Lines over the camera")
    Body("These help you line things up here. They disappear in Trace Mode.")
    Chips(listOf(GridStyle.OFF to "Off", GridStyle.SQUARES to "Squares", GridStyle.THIRDS to "Thirds", GridStyle.DIAGONALS to "Diagonals"), g.grid) { v -> vm.guides("grid") { it.copy(grid = v) } }
    if (g.grid == GridStyle.SQUARES) SliderRow("Squares across", g.divisions.toFloat(), 2f..16f, "${g.divisions}", steps = 13) { v -> vm.guides("divisions") { it.copy(divisions = Math.round(v)) } }
    SwitchRow("Centre lines", g.center) { v -> vm.guides("center") { it.copy(center = v) } }
    SwitchRow("Frame around the guide", g.outline) { v -> vm.guides("outline") { it.copy(outline = v) } }
    SwitchRow("Level", g.level, "Shows when the phone is parallel to the table or wall.") { v -> vm.guides("level") { it.copy(level = v) } }
    HorizontalDivider()
    Heading("Grid on the picture")
    Body("Draws squares into the guide itself, so they stay visible while you trace. Useful for the grid method.")
    val n = vm.settings.image.gridOnImage
    Chips(listOf(0, 3, 4, 6, 8, 10, 12, 16).map { it to if (it == 0) "Off" else "$it" }, n) { v -> vm.image("imageGrid") { it.copy(gridOnImage = v) } }
}

@Composable
fun CameraPanel(vm: AppViewModel, rig: CameraRig) {
    val c = vm.settings.camera
    Heading("Steadying")
    fun mode(m: SteadyMode) {
        val d = rig.drift
        vm.edit("steady") { settle(it, rig, d).copy(camera = it.camera.copy(steady = m)) }
    }
    Chips(listOf(SteadyMode.OFF to "Off", SteadyMode.STABILIZE to "Smooth camera", SteadyMode.FOLLOW to "Follow paper"), c.steady, onPick = ::mode)
    Body(
        when (c.steady) {
            SteadyMode.OFF -> "Best when the phone is on a solid stand."
            SteadyMode.STABILIZE -> if (rig.canStabilize) "Evens out small shakes from a wobbly stand. The view may zoom in slightly." else "This phone's camera does not offer smoothing. Try Follow paper."
            SteadyMode.FOLLOW -> when {
                !vm.settings.locked -> "Keeps the guide stuck to the paper if the phone or paper is nudged. It starts when you lock the guide."
                rig.tracking == PaperTracker.State.TRACKING -> "Following the paper."
                rig.tracking == PaperTracker.State.HOLDING -> "The paper is covered or has moved out of view. The guide is holding its place."
                rig.tracking == PaperTracker.State.NEEDS_TEXTURE -> "Not enough detail to follow. Draw a few small crosses near the paper's corners, or improve the light."
                else -> "Looking for the paper…"
            }
        },
    )
    if (rig.maxZoom > rig.minZoom) SliderRow("Camera zoom", c.zoom, max(rig.minZoom, 0.5f)..rig.maxZoom, String.format(Locale.getDefault(), "%.1f×", c.zoom)) { v -> vm.camera("zoom") { it.copy(zoom = v) } }
    if (rig.hasExposure) SliderRow("Camera brightness", c.exposure, -1f..1f, signed(c.exposure)) { v -> vm.camera("exposure") { it.copy(exposure = v) } }
    SwitchRow("Hold exposure", c.holdExposure, "Stops the view brightening and darkening as your hand moves in.") { v -> vm.camera("hold") { it.copy(holdExposure = v) } }
    if (rig.hasTorch) SwitchRow("Light", c.torch, "Uses the phone's flash. It warms the phone and drains the battery.") { v -> vm.camera("torch") { it.copy(torch = v) } }
    Body("Tap the camera view to focus on the paper. Focus then stays put.")
}
