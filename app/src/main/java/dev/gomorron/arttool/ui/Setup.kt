package dev.gomorron.arttool.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gomorron.arttool.AppViewModel
import dev.gomorron.arttool.Corner
import dev.gomorron.arttool.Screen
import dev.gomorron.arttool.Tab
import dev.gomorron.arttool.camera.CameraRig
import dev.gomorron.arttool.camera.CameraStatus
import dev.gomorron.arttool.camera.CameraTrouble
import dev.gomorron.arttool.camera.rememberTilt
import dev.gomorron.arttool.model.Calibration
import dev.gomorron.arttool.model.TraceOptions
import kotlin.math.hypot
import kotlin.math.min

private val Tab.icon
    get() = when (this) {
        Tab.PLACE -> Icons.Rounded.OpenWith
        Tab.LOOK -> Icons.Rounded.Tune
        Tab.LINES -> Icons.Rounded.Draw
        Tab.CUTOUT -> Icons.Rounded.ContentCut
        Tab.CROP -> Icons.Rounded.Crop
        Tab.GUIDES -> Icons.Rounded.GridOn
        Tab.CAMERA -> Icons.Rounded.PhotoCamera
    }

/** What stands between the user and a live view, with the way past it. */
class CameraAccess(val granted: Boolean, val blocked: Boolean, val ask: () -> Unit, val openSettings: () -> Unit, val retry: () -> Unit)

@Composable
fun SetupScreen(vm: AppViewModel, rig: CameraRig, view: PreviewView, access: CameraAccess) {
    var hidden by rememberSaveable { mutableStateOf(false) }
    var corners by rememberSaveable { mutableStateOf(false) }
    var measuring by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var tool by rememberSaveable { mutableStateOf(CutTool.PICK) }
    var brush by rememberSaveable { mutableFloatStateOf(0.02f) }
    val s = vm.settings
    val bench = vm.tab == Tab.CUTOUT || vm.tab == Tab.CROP
    val pinning = corners && vm.tab == Tab.PLACE && !s.locked

    BackHandler {
        when {
            measuring -> measuring = false
            hidden -> hidden = false
            else -> vm.closeSession()
        }
    }

    if (!bench) {
        GuidesLayer(s.guides)
        if (s.guides.outline || pinning) FrameLayer(vm, rig, pinning)
        if (!measuring) PlaceGestures(vm, pinning) { rig.focusAt(view, it.x, it.y) }
    }
    if (measuring) {
        MeasureOverlay(rig, s.camera.zoom, { measuring = false }) { c -> vm.edit("measure") { it.copy(calibration = c) }; measuring = false }
        return
    }
    if (hidden) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), Alignment.TopEnd) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
                IconAction(Icons.Rounded.Visibility, "Show tools") { hidden = false }
            }
        }
        return
    }

    val panel: @Composable (Modifier) -> Unit = { m ->
        ToolPanel(vm, rig, m, corners, { corners = it }, { measuring = true }, tool, { tool = it }, brush, { brush = it }) { asking = true }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = maxWidth > maxHeight && maxWidth > 560.dp
        val tall = maxHeight
        val work: @Composable (Modifier) -> Unit = { m ->
            Box(m) {
                when {
                    vm.pictureProblem != null -> PictureMissing(vm)
                    vm.tab == Tab.CROP -> CropBench(vm, Modifier.fillMaxSize())
                    vm.tab == Tab.CUTOUT -> CutoutBench(vm, tool, brush, Modifier.fillMaxSize())
                    else -> CameraMessages(rig, access)
                }
                if (!bench && s.guides.level && access.granted) LevelBadge(Modifier.align(Alignment.BottomStart).padding(12.dp))
                if (vm.working) Working(Modifier.align(Alignment.TopCenter).padding(8.dp))
            }
        }
        if (side) Row {
            Column(Modifier.weight(1f)) {
                TopBar(vm) { hidden = true }
                work(Modifier.weight(1f).fillMaxWidth())
            }
            panel(Modifier.width(380.dp).fillMaxHeight())
        } else Column {
            TopBar(vm) { hidden = true }
            work(Modifier.weight(1f).fillMaxWidth())
            panel(Modifier.fillMaxWidth().heightIn(max = tall * 0.5f))
        }
    }
    if (asking) TraceSheet(vm, rig, access) { asking = false }
}

@Composable
private fun TopBar(vm: AppViewModel, onHide: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::replacePicture) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { it?.let(vm::export) }
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start)).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back to sessions") { vm.closeSession() }
            Text(vm.session?.name.orEmpty(), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            IconAction(Icons.AutoMirrored.Rounded.Undo, "Undo", vm.canUndo) { vm.undo() }
            IconAction(Icons.AutoMirrored.Rounded.Redo, "Redo", vm.canRedo) { vm.redo() }
            IconAction(Icons.Rounded.VisibilityOff, "Hide tools", onClick = onHide)
            Box {
                IconAction(Icons.Rounded.MoreVert, "More") { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    fun item(run: () -> Unit) = { menu = false; run() }
                    DropdownMenuItem({ Text("Rename") }, item { renaming = true })
                    DropdownMenuItem({ Text("Change picture") }, item { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                    DropdownMenuItem({ Text("Save guide as picture") }, item { export.launch("${vm.session?.name ?: "guide"}.png") }, enabled = vm.guideReady)
                    DropdownMenuItem({ Text("How to set up") }, item { vm.show(Screen.GUIDE) })
                    DropdownMenuItem({ Text("Options") }, item { vm.show(Screen.OPTIONS) })
                }
            }
        }
    }
    if (renaming) vm.session?.let { s -> RenameDialog(s.name, { renaming = false }) { vm.rename(s.id, it) } }
}

@Composable
private fun ToolPanel(
    vm: AppViewModel, rig: CameraRig, modifier: Modifier, corners: Boolean, onCorners: (Boolean) -> Unit, onMeasure: () -> Unit,
    tool: CutTool, onTool: (CutTool) -> Unit, brush: Float, onBrush: (Float) -> Unit, onTrace: () -> Unit,
) = Surface(modifier, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
    val s = vm.settings
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End)).imePadding()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.spacedBy(2.dp)) {
            for (t in Tab.entries) Tool(t.icon, t.label, active = vm.tab == t, enabled = vm.pictureProblem == null) { vm.selectTab(t) }
        }
        key(vm.tab) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                Arrangement.spacedBy(10.dp),
            ) {
                when (vm.tab) {
                    Tab.PLACE -> PlacePanel(vm, rig, corners, onCorners, onMeasure)
                    Tab.LOOK -> LookPanel(vm)
                    Tab.LINES -> LinesPanel(vm)
                    Tab.CUTOUT -> CutoutPanel(vm, tool, onTool, brush, onBrush)
                    Tab.CROP -> CropPanel(vm)
                    Tab.GUIDES -> GuidesPanel(vm)
                    Tab.CAMERA -> CameraPanel(vm, rig)
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 8.dp)) {
            SliderRow("Guide opacity", s.opacity, 0.05f..1f, percent(s.opacity)) { v -> vm.edit("opacity") { it.copy(opacity = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ vm.setLocked(rig, !s.locked) }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                    Icon(if (s.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (s.locked) "Unlock guide" else "Lock guide")
                }
                Button(onTrace, Modifier.weight(1f), enabled = vm.pictureProblem == null, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Enter Trace Mode", maxLines = 1) }
            }
        }
    }
}

@Composable
private fun Working(modifier: Modifier) = Surface(modifier.semantics { liveRegion = LiveRegionMode.Polite }, RoundedCornerShape(20.dp), MaterialTheme.colorScheme.surface) {
    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text("Updating the guide", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Message(title: String, text: String, actions: @Composable RowScope.() -> Unit) = Box(Modifier.fillMaxSize().padding(16.dp), Alignment.Center) {
    Surface(Modifier.widthIn(max = 420.dp), RoundedCornerShape(14.dp), MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Body(text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
    }
}

@Composable
private fun CameraMessages(rig: CameraRig, access: CameraAccess) {
    val status = rig.status
    when {
        !access.granted -> Message(
            "Show your paper through the camera",
            if (access.blocked) "Camera access is turned off for this app. Open settings, choose Permissions, then Camera, and allow it. Your setup stays as it is."
            else "The app uses the rear camera to show the paper under your phone, so the picture can be laid over it. The camera view is never recorded or sent anywhere.",
        ) {
            if (access.blocked) Button(access.openSettings) { Text("Open settings") } else Button(access.ask) { Text("Allow camera") }
        }
        status is CameraStatus.Problem -> Message(status.trouble.title, status.trouble.help) {
            if (status.trouble != CameraTrouble.NO_CAMERA) Button(access.retry) { Text("Try again") }
        }
        status == CameraStatus.Starting -> {
            // Slow phones need a moment; say so only when it is noticeable.
            var slow by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(600); slow = true }
            if (slow) Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Starting the camera…") }
        }
    }
}

@Composable
private fun PictureMissing(vm: AppViewModel) {
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::replacePicture) }
    Message("This session's picture can't be opened", "${vm.pictureProblem} Choose a picture to carry on; your position, style and camera settings are kept.") {
        Button({ gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Choose picture") }
    }
}

@Composable
private fun LevelBadge(modifier: Modifier) {
    val tilt by rememberTilt()
    val t = tilt ?: return
    val good = t.degrees <= 1.5f
    val c = if (good) Color(0xFF7BE0B0) else Mark
    Surface(
        modifier.clearAndSetSemantics { contentDescription = if (good) "Phone is level" else "Phone is tilted ${t.degrees} degrees" },
        RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
    ) {
        Row(Modifier.padding(6.dp).padding(end = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Canvas(Modifier.size(34.dp)) {
                drawCircle(c, size.minDimension / 2 - 2f, style = Stroke(3f))
                drawCircle(c, size.minDimension / 6, style = Stroke(2f))
                val r = size.minDimension / 2
                val k = min(1f, 0.8f / maxOf(0.001f, hypot(t.x, t.y) * 3))
                drawCircle(c, 5.dp.toPx(), center + Offset(t.x, t.y) * (3 * r * k))
            }
            Text(if (good) "Level" else "${t.degrees}°", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun MeasureOverlay(rig: CameraRig, zoom: Float, onCancel: () -> Unit, onDone: (Calibration) -> Unit) {
    var a by remember { mutableStateOf<Offset?>(null) }
    var b by remember { mutableStateOf<Offset?>(null) }
    var which by remember { mutableIntStateOf(0) }
    var length by rememberSaveable { mutableStateOf("") }
    Canvas(
        Modifier.fillMaxSize().semantics { contentDescription = "Drag the two markers to the ends of something you can measure" }.pointerInput(Unit) {
            detectDragGestures({ p -> which = if ((p - (a ?: p)).getDistance() < (p - (b ?: p)).getDistance()) 0 else 1 }) { c, d ->
                c.consume()
                fun keep(o: Offset) = Offset(o.x.coerceIn(0f, size.width.toFloat()), o.y.coerceIn(0f, size.height.toFloat()))
                if (which == 0) a = a?.let { keep(it + d) } else b = b?.let { keep(it + d) }
            }
        },
    ) {
        val p = a ?: Offset(size.width * 0.2f, size.height * 0.35f)
        val q = b ?: Offset(size.width * 0.8f, size.height * 0.35f)
        drawLine(Color.Black.copy(alpha = 0.5f), p, q, 7f)
        drawLine(Mark, p, q, 3f)
        for (o in listOf(p, q)) {
            drawCircle(Color.Black.copy(alpha = 0.35f), 22.dp.toPx(), o)
            drawCircle(Mark, 20.dp.toPx(), o, style = Stroke(5f))
            drawLine(Mark, o - Offset(26f, 0f), o + Offset(26f, 0f), 2f)
            drawLine(Mark, o - Offset(0f, 26f), o + Offset(0f, 26f), 2f)
        }
    }
    LaunchedEffect(Unit) {
        if (a == null) a = Offset(rig.viewWidth * 0.2f, rig.viewHeight * 0.35f)
        if (b == null) b = Offset(rig.viewWidth * 0.8f, rig.viewHeight * 0.35f)
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), Alignment.BottomCenter) {
        Surface(Modifier.widthIn(max = 480.dp).padding(12.dp), RoundedCornerShape(14.dp), MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
                Heading("Measure something on the paper")
                Body("Put a ruler or bank card on the paper. Drag the markers to its ends and enter the length. A bank card is 8.56 cm long.")
                OutlinedTextField(length, { length = it.take(6) }, Modifier.fillMaxWidth(), label = { Text("Length in cm") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                val mm = length.replace(',', '.').toFloatOrNull()?.times(10)?.takeIf { it in 2f..5000f }
                val px = a?.let { p -> b?.let { (it - p).getDistance() } } ?: 0f
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ onDone(Calibration(px / min(rig.viewWidth, rig.viewHeight) / mm!!, zoom)) }, enabled = mm != null && px > 40) { Text("Save measurement") }
                    TextButton(onCancel) { Text("Cancel") }
                }
            }
        }
    }
}

fun exitHelp(c: Corner) = "Trace Mode hides every button. To leave, press Back twice, or hold one finger in the ${c.label.lowercase()} corner for two seconds. The phone buzzes when it works."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TraceSheet(vm: AppViewModel, rig: CameraRig, access: CameraAccess, onClose: () -> Unit) {
    val o = vm.settings.trace
    fun set(f: (TraceOptions) -> TraceOptions) = vm.edit("trace") { it.copy(trace = f(it.trace)) }
    // Cutout works on the plain picture; go back to the real guide before tracing.
    LaunchedEffect(Unit) { if (vm.tab == Tab.CUTOUT) vm.selectTab(Tab.PLACE) }
    val live = access.granted && rig.status == CameraStatus.Live
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp), Arrangement.spacedBy(10.dp)) {
            Text("Before you start", style = MaterialTheme.typography.titleLarge)
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) {
                Text(exitHelp(vm.corner), Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Check(live, if (live) "Camera is live" else "Waiting for the camera")
            Check(vm.guideReady, if (vm.guideReady) "Guide is ready" else "Preparing the guide")
            Check(true, "Guide will be locked and the screen stays on")
            HorizontalDivider()
            SwitchRow("Volume keys change opacity", o.volumeKeys) { v -> set { it.copy(volumeKeys = v) } }
            SwitchRow("Full screen brightness", o.fullBrightness) { v -> set { it.copy(fullBrightness = v) } }
            SwitchRow("Buzz if the phone is bumped", o.bumpAlert, "So you can check the alignment before drawing on.") { v -> set { it.copy(bumpAlert = v) } }
            Heading("Fade the guide in and out")
            Body("Lets you compare your drawing with the guide without touching the phone.")
            Chips(listOf(0 to "Off", 3 to "Every 3 s", 6 to "Every 6 s", 12 to "Every 12 s"), o.pulseSeconds) { v -> set { it.copy(pulseSeconds = v) } }
            Button({ onClose(); vm.enterTrace() }, Modifier.fillMaxWidth(), enabled = live && vm.guideReady) { Text("Start tracing") }
        }
    }
}

@Composable
private fun Check(ok: Boolean, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    if (ok) Icon(Icons.Rounded.Check, null, tint = Color(0xFF7BE0B0)) else CircularProgressIndicator(Modifier.size(24.dp).padding(3.dp), strokeWidth = 2.dp)
    Text(text)
}
