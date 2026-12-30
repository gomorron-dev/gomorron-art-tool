package dev.gomorron.arttool.ui

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gomorron.arttool.AppViewModel
import dev.gomorron.arttool.Corner
import dev.gomorron.arttool.Screen
import dev.gomorron.arttool.model.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(vm: AppViewModel) {
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::import) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }
    var showTrash by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Session?>(null) }
    var destroying by remember { mutableStateOf<Session?>(null) }
    BackHandler(showTrash) { showTrash = false }

    LazyVerticalGrid(
        GridCells.Adaptive(152.dp), Modifier.fillMaxSize().mat(),
        contentPadding = WindowInsets.safeDrawing.add(WindowInsets(16.dp, 8.dp, 16.dp, 24.dp)).asPaddingValues(),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gomorron Art-Tool", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    IconAction(Icons.AutoMirrored.Rounded.HelpOutline, "How to set up") { vm.show(Screen.GUIDE) }
                    IconAction(Icons.Rounded.Settings, "Options") { vm.show(Screen.OPTIONS) }
                }
                Body("Pick a picture, lay it over your paper through the camera, and draw.")
                Button({ gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Choose a picture", style = MaterialTheme.typography.titleMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton({ files.launch(arrayOf("image/*")) }, Modifier.weight(1f)) { Text("From files") }
                    OutlinedButton({ vm.importSample() }, Modifier.weight(1f)) { Text("Try a sample") }
                }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (showTrash) "Recently deleted" else "Your sessions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (showTrash || vm.trash.isNotEmpty()) TextButton({ showTrash = !showTrash }) { Text(if (showTrash) "Back to sessions" else "Recently deleted (${vm.trash.size})") }
                }
                val list = if (showTrash) vm.trash else vm.sessions
                when {
                    list == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    showTrash -> Body(if (list.isEmpty()) "Nothing here." else "Sessions are removed for good after 30 days.")
                    list.isEmpty() -> Body("Nothing saved yet. Each picture you choose becomes a session here, with its position and settings, and saves itself as you work.")
                }
            }
        }
        items(if (showTrash) vm.trash else vm.sessions.orEmpty(), { it.id }) { s ->
            SessionCard(vm, s, showTrash, { renaming = s }, { destroying = s })
        }
    }
    renaming?.let { s -> RenameDialog(s.name, { renaming = null }) { vm.rename(s.id, it) } }
    destroying?.let { s ->
        AlertDialog(
            { destroying = null }, title = { Text("Delete “${s.name}” for good?") }, text = { Text("Its picture copy and settings are removed from this phone. This can't be undone.") },
            confirmButton = { TextButton({ vm.deleteForever(s.id); destroying = null }) { Text("Delete for good", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ destroying = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun SessionCard(vm: AppViewModel, s: Session, trashed: Boolean, onRename: () -> Unit, onDestroy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val picture by produceState<ImageBitmap?>(null, s.id, s.updated) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(vm.thumb(s.id).path)?.asImageBitmap() }
    }
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.clickable(!trashed, "Open ${s.name}") { vm.open(s.id) }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.1f).background(if (s.settings.image.lines.color == -1) Color(0xFF26302E) else Paper), Alignment.Center) {
                picture?.let { Image(it, null, Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit) }
                    ?: Text("No preview", color = Color(0xFF50625D), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    val minutes = s.tracedMs / 60000
                    Text(
                        if (minutes > 0) "$minutes min traced" else DateUtils.getRelativeTimeSpanString(s.updated).toString(),
                        maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconAction(Icons.Rounded.MoreVert, "Actions for ${s.name}") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        fun item(run: () -> Unit): () -> Unit = { menu = false; run() }
                        if (trashed) {
                            DropdownMenuItem({ Text("Restore") }, item { vm.restore(s.id) })
                            DropdownMenuItem({ Text("Delete for good") }, item(onDestroy))
                        } else {
                            DropdownMenuItem({ Text("Rename") }, item(onRename))
                            DropdownMenuItem({ Text("Duplicate") }, item { vm.duplicate(s.id) })
                            DropdownMenuItem({ Text("Delete") }, item { vm.delete(s.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RenameDialog(name: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(name) }
    AlertDialog(
        onClose, title = { Text("Rename session") }, text = { OutlinedTextField(text, { text = it.take(80) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ onDone(text); onClose() }, enabled = text.isNotBlank()) { Text("Rename") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
fun OptionsScreen(vm: AppViewModel) {
    BackHandler { vm.back() }
    Column(Modifier.fillMaxSize().mat().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { vm.back() }
            Text("Options", style = MaterialTheme.typography.headlineSmall)
        }
        Heading("Corner that ends Trace Mode")
        Body("Choose a corner your drawing hand stays away from.")
        Column { Corner.entries.chunked(2).forEach { row -> Chips(row.map { it to it.label }, vm.corner, onPick = vm::setExitCorner) } }
        Body(exitHelp(vm.corner))
        HorizontalDivider()
        Heading("Privacy")
        Body("This app has no internet permission, so it cannot send anything anywhere. Pictures you choose are copied into the app's private storage. The camera view is never saved. Uninstalling the app deletes your sessions.")
    }
}

private class Page(val title: String, val text: String, val art: DrawScope.() -> Unit)

private val ink = Paper
private fun DrawScope.u(v: Float) = v * size.minDimension / 100
private fun DrawScope.o(x: Float, y: Float) = center + Offset(u(x), u(y))
private fun DrawScope.ln(x1: Float, y1: Float, x2: Float, y2: Float, c: Color = ink) = drawLine(c, o(x1, y1), o(x2, y2), u(1.4f), StrokeCap.Round)
private fun DrawScope.box(x: Float, y: Float, w: Float, h: Float, c: Color = ink, r: Float = 2f) = drawRoundRect(c, o(x, y), Size(u(w), u(h)), CornerRadius(u(r)), Stroke(u(1.4f)))
private fun DrawScope.sun(x: Float, y: Float, r: Float, c: Color) {
    drawArc(c, 180f, 180f, false, o(x - r, y - r), Size(u(2 * r), u(2 * r)), style = Stroke(u(1.4f), cap = StrokeCap.Round))
    ln(x - r * 1.6f, y, x + r * 1.6f, y, c)
    ln(x, y - r * 1.4f, x, y - r * 1.8f, c)
}

private val pages = listOf(
    Page("Trace through your phone", "The camera shows your real paper. The app lays your picture on top, half see-through. You look at the screen and draw on the paper.") {
        box(-32f, 10f, 64f, 30f); box(-14f, -36f, 28f, 50f, Mark, 4f); sun(0f, -6f, 7f, Mark); sun(0f, 32f, 5f, ink)
    },
    Page("Rest the phone on something solid", "Use a phone stand, a glass, or a stack of books at each side with the phone across. Aim for 20 to 40 cm above the paper, with room for your hand below.") {
        box(-40f, 0f, 16f, 34f); box(24f, 0f, 16f, 34f); ln(-40f, 11f, -24f, 11f); ln(24f, 11f, 40f, 11f); ln(-40f, 22f, -24f, 22f); ln(24f, 22f, 40f, 22f)
        box(-30f, -7f, 60f, 5f, Mark, 2f); ln(-46f, 36f, 46f, 36f); ln(0f, 2f, -14f, 34f, Mark.copy(alpha = 0.5f)); ln(0f, 2f, 14f, 34f, Mark.copy(alpha = 0.5f))
    },
    Page("Fix the paper and light it", "Tape the corners down. Put a lamp to the side, opposite your drawing hand, so the phone and your hand don't shade the paper.") {
        rotate(-6f) { box(-22f, -10f, 44f, 44f); for ((x, y) in listOf(-22f to -10f, 22f to -10f, -22f to 34f, 22f to 34f)) box(x - 4, y - 2, 8f, 4f, Mark, 1f) }
        ln(34f, -34f, 24f, -22f, Mark); ln(42f, -28f, 28f, -18f, Mark); drawCircle(Mark, u(6f), o(42f, -38f), style = Stroke(u(1.4f)))
    },
    Page("Prepare the picture", "Under Lines, pull out just the outlines. Under Look, make it monochrome or split it into shading steps. Cutout removes the background, Crop trims it.") {
        box(-42f, -20f, 36f, 40f); sun(-24f, 6f, 9f, ink); drawCircle(ink, u(3f), o(-14f, -10f)); box(6f, -20f, 36f, 40f, Mark); sun(24f, 6f, 9f, Mark)
        ln(-3f, 0f, 3f, 0f); ln(1f, -2f, 3f, 0f); ln(1f, 2f, 3f, 0f)
    },
    Page("Line it up, then lock it", "Drag, pinch and twist the guide onto your paper. The arrows make tiny moves. When it fits, lock it so a stray touch can't shift it.") {
        box(-26f, -30f, 52f, 60f); sun(0f, 4f, 12f, Mark); box(-7f, 14f, 14f, 11f, Mark); drawArc(Mark, 180f, 180f, false, o(-4f, 8f), Size(u(8f), u(12f)), style = Stroke(u(1.4f)))
        ln(-40f, 0f, -32f, 0f); ln(32f, 0f, 40f, 0f); ln(0f, -44f, 0f, -36f); ln(0f, 36f, 0f, 44f)
    },
    Page("Keep it steady", "If things might get nudged, open Camera and choose Follow paper. The guide then sticks to the paper. It needs something to look at, so pencil a few small crosses near the paper's corners.") {
        rotate(8f) { box(-26f, -26f, 52f, 52f); for ((x, y) in listOf(-18f to -18f, 18f to -18f, -18f to 18f, 18f to 18f)) { ln(x - 3, y, x + 3, y, Mark); ln(x, y - 3, x, y + 3, Mark) }; sun(0f, 6f, 9f, Mark) }
    },
    Page("Trace, then leave quietly", "Trace Mode shows only your paper and the guide, and keeps the screen awake. To leave, press Back twice, or hold one finger in the top left corner for two seconds. You can pick another corner in Options.") {
        box(-20f, -38f, 40f, 76f, ink, 5f); sun(0f, 6f, 10f, ink)
        for (r in listOf(4f, 8f, 12f)) drawArc(Mark, 0f, 90f, false, o(-20f - r, -38f - r), Size(u(2 * r), u(2 * r)), style = Stroke(u(1.4f)))
    },
)

@Composable
fun GuideScreen(vm: AppViewModel) {
    val state = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    BackHandler { if (state.currentPage > 0) scope.launch { state.animateScrollToPage(state.currentPage - 1) } else vm.back() }
    Column(Modifier.fillMaxSize().mat().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("${state.currentPage + 1} of ${pages.size}", Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ vm.back() }) { Text("Skip") }
        }
        HorizontalPager(state, Modifier.weight(1f)) { i ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                val art = @Composable { m: Modifier -> Canvas(m) { pages[i].art(this) } }
                val words = @Composable { m: Modifier ->
                    Column(m.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        Text(pages[i].title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text(pages[i].text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (maxWidth > maxHeight) Row(verticalAlignment = Alignment.CenterVertically) { art(Modifier.weight(1f).fillMaxHeight()); words(Modifier.weight(1f)) }
                else Column { art(Modifier.weight(1.2f).fillMaxWidth()); words(Modifier.weight(1f).fillMaxWidth()) }
            }
        }
        val last = state.currentPage == pages.lastIndex
        Button({ if (last) vm.back() else scope.launch { state.animateScrollToPage(state.currentPage + 1) } }, Modifier.fillMaxWidth().padding(20.dp).heightIn(min = 52.dp)) {
            Text(if (last) "Got it" else "Next")
        }
    }
}
