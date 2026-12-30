package dev.gomorron.arttool

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.gomorron.arttool.data.ImageIO
import dev.gomorron.arttool.data.ImageProblem
import dev.gomorron.arttool.data.SessionStore
import dev.gomorron.arttool.imaging.Engine
import dev.gomorron.arttool.imaging.Raster
import dev.gomorron.arttool.model.History
import dev.gomorron.arttool.model.ImageRecipe
import dev.gomorron.arttool.model.Lines
import dev.gomorron.arttool.model.Look
import dev.gomorron.arttool.model.Session
import dev.gomorron.arttool.model.TraceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.File
import kotlin.math.max

enum class Screen { HOME, GUIDE, OPTIONS, SETUP, TRACE }
enum class Tab(val label: String) {
    PLACE("Place"), LOOK("Look"), LINES("Lines"), CUTOUT("Cutout"), CROP("Crop"), GUIDES("Guides"), CAMERA("Camera")
}
enum class Corner(val label: String) {
    TOP_LEFT("Top left"), TOP_RIGHT("Top right"), BOTTOM_LEFT("Bottom left"), BOTTOM_RIGHT("Bottom right")
}

/** The processed guide and the exact recipe it was made from. */
class Guide(val bitmap: Bitmap, val recipe: ImageRecipe, val final: Boolean)

class Notice(val text: String, val action: String? = null, val onAction: () -> Unit = {})

class AppViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = SessionStore(app.filesDir)
    private val prefs = app.getSharedPreferences("prefs", 0)
    // Saving must finish even when the screen that asked for it is gone.
    private val saver = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveLock = Mutex()

    var screen by mutableStateOf(Screen.HOME)
        private set
    var sessions by mutableStateOf<List<Session>?>(null)
        private set
    var trash by mutableStateOf<List<Session>>(emptyList())
        private set
    var session by mutableStateOf<Session?>(null)
        private set
    var settings by mutableStateOf(TraceSettings())
        private set
    var tab by mutableStateOf(Tab.PLACE)
        private set
    /** Plain-language description of a blocking job, or null. */
    var busy by mutableStateOf<String?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    var guide by mutableStateOf<Guide?>(null)
        private set
    /** The unprocessed picture at draft size, for the crop view. */
    var original by mutableStateOf<Bitmap?>(null)
        private set
    /** Set when the open session has no usable picture. */
    var pictureProblem by mutableStateOf<String?>(null)
        private set
    var removedShare by mutableStateOf(0f)
        private set
    var notice by mutableStateOf<Notice?>(null)
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var corner by mutableStateOf(Corner.entries.getOrElse(prefs.getInt(CORNER, 0)) { Corner.TOP_LEFT })
        private set
    val guideSeen get() = prefs.getBoolean(GUIDE_SEEN, false)

    private val history = History<TraceSettings>()
    private var job: Job? = null
    private var autosave: Job? = null
    private var traceStarted = 0L

    private class Source(val full: Raster, val draft: Raster)
    private data class Request(val source: Source, val recipe: ImageRecipe)
    private var source: Source? = null
    private val requests = MutableStateFlow<Request?>(null)
    private val fullEngine = Engine()
    private val draftEngine = Engine()

    init {
        viewModelScope.launch { requests.collectLatest { r -> if (r == null) working = false else process(r) } }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.purge() }
            refresh()
        }
        if (!guideSeen) screen = Screen.GUIDE
        // Android may have ended the app in the background: go back to the same session.
        saved.get<String>(OPEN)?.let { id ->
            open(id)
            if (saved.get<Boolean>(TRACING) == true) {
                saved[TRACING] = false
                notice = Notice("Tracing was interrupted. Everything is as you left it.")
            }
        }
    }

    // ---- Moving around ----

    fun show(s: Screen) {
        if (screen == Screen.GUIDE) prefs.edit { putBoolean(GUIDE_SEEN, true) }
        screen = s
    }

    /** Leaves the guide or options for wherever they were opened from. */
    fun back() = show(if (session != null) Screen.SETUP else Screen.HOME)

    fun setExitCorner(c: Corner) {
        corner = c
        prefs.edit { putInt(CORNER, c.ordinal) }
    }

    fun selectTab(t: Tab) {
        tab = t
        requestRender()
    }

    fun resumeLast() { prefs.getString(LAST, null)?.let(::open) }

    // ---- Sessions ----

    private suspend fun refresh() {
        val (a, b) = withContext(Dispatchers.IO) { store.all() to store.trash() }
        sessions = a
        trash = b
    }

    fun thumb(id: String): File = store.thumb(id)

    fun import(uri: Uri) = import({ "My tracing" }) { ImageIO.decode(getApplication<Application>().contentResolver, uri) }
    fun importSample() = import({ "Morning cup" }) { ImageIO.sample() }

    private fun import(name: () -> String, decode: () -> Bitmap) = blocking("Opening your picture") {
        val b = withContext(Dispatchers.IO) { decode() }
        busy = "Saving a private copy"
        val s = withContext(Dispatchers.IO) {
            val names = store.all().map { it.name }.toSet()
            val base = name()
            val unique = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in names }
            store.create(unique) { ImageIO.write(b, it) }
        }
        adopt(s)
        load(s.id)
    }

    /** Swaps the picture in the open session and keeps every other setting. */
    fun replacePicture(uri: Uri) {
        val s = session ?: return
        blocking("Opening your picture") {
            val b = withContext(Dispatchers.IO) { ImageIO.decode(getApplication<Application>().contentResolver, uri) }
            busy = "Saving a private copy"
            withContext(Dispatchers.IO) { store.replaceImage(s.id) { ImageIO.write(b, it) } }
            // Crop, taps and brush marks belong to the old picture.
            change(settings.copy(image = settings.image.copy(crop = ImageRecipe().crop, quarterTurns = 0, cutout = ImageRecipe().cutout)))
            history.clear()
            updateHistory()
            load(s.id)
        }
    }

    fun open(id: String) = blocking("Opening your session") {
        val s = withContext(Dispatchers.IO) { store.load(id) }
        if (s == null || s.deletedAt != 0L) {
            saved[OPEN] = null
            notice = Notice("That session could not be found.")
            screen = Screen.HOME
            refresh()
        } else {
            adopt(s)
            load(id)
        }
    }

    private fun adopt(s: Session) {
        session = s
        settings = s.settings
        saved[OPEN] = s.id
        prefs.edit { putString(LAST, s.id) }
        history.clear()
        updateHistory()
        guide = null
        original = null
        source = null
        requests.value = null
        pictureProblem = null
        tab = Tab.PLACE
        screen = Screen.SETUP
    }

    private suspend fun load(id: String) {
        busy = "Preparing the guide"
        pictureProblem = null
        try {
            val s = withContext(Dispatchers.IO) {
                val b = ImageIO.decode(store.image(id), workingSize())
                val k = ImageIO.DRAFT.toFloat() / max(b.width, b.height)
                val d = if (k >= 1) b else Bitmap.createScaledBitmap(b, max(1, (b.width * k).toInt()), max(1, (b.height * k).toInt()), true)
                val full = ImageIO.toRaster(b)
                Source(full, if (d === b) full else ImageIO.toRaster(d)) to d
            }
            source = s.first
            original = s.second
            requestRender()
        } catch (e: ImageProblem) {
            pictureProblem = e.message
        }
    }

    private fun workingSize(): Int {
        val heapMb = Runtime.getRuntime().maxMemory() / (1024 * 1024)
        return if (heapMb < 200) ImageIO.WORKING * 2 / 3 else ImageIO.WORKING
    }

    fun closeSession() {
        save()
        session = null
        saved[OPEN] = null
        source = null
        requests.value = null
        guide = null
        original = null
        screen = Screen.HOME
        viewModelScope.launch {
            autosave?.join()
            saveLock.withLock { }
            refresh()
        }
    }

    fun rename(id: String, name: String) {
        val clean = name.trim().take(80).ifEmpty { return }
        if (session?.id == id) {
            session = session?.copy(name = clean)
            save()
        } else quick { store.load(id)?.let { store.save(it.copy(name = clean)) } }
    }

    fun duplicate(id: String) = quick("Copy made") { store.duplicate(id) }
    fun restore(id: String) = quick { store.restore(id) }
    fun deleteForever(id: String) = quick("Deleted for good") { store.deleteForever(id) }

    fun delete(id: String) = viewModelScope.launch {
        if (attempt { store.moveToTrash(id) }) notice = Notice("Moved to Recently deleted", "Undo") { restore(id) }
        refresh()
    }

    private fun quick(done: String? = null, work: () -> Unit) {
        viewModelScope.launch {
            if (attempt(work) && done != null) notice = Notice(done)
            refresh()
        }
    }

    private suspend fun attempt(work: () -> Unit): Boolean = try {
        withContext(Dispatchers.IO) { saveLock.withLock { work() } }
        true
    } catch (e: IOException) {
        Log.w(TAG, "Storage problem", e)
        notice = Notice(STORAGE)
        false
    }

    private fun blocking(label: String, work: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            busy = label
            try {
                work()
            } catch (e: ImageProblem) {
                notice = Notice(e.message!!)
            } catch (e: IOException) {
                Log.w(TAG, "Storage problem", e)
                notice = Notice(STORAGE)
            } finally {
                // A newer job owns the label once this one has been replaced.
                if (job === currentCoroutineContext()[Job]) busy = null
            }
        }
    }

    // ---- Editing ----

    /** Every change goes through here. Changes sharing a [key] in quick succession undo as one. */
    fun edit(key: String, f: (TraceSettings) -> TraceSettings) {
        val next = f(settings)
        if (next == settings) return
        history.record(settings, key, System.currentTimeMillis())
        change(next)
    }

    fun undo() { history.undo(settings)?.let(::change) }
    fun redo() { history.redo(settings)?.let(::change) }

    private fun change(next: TraceSettings) {
        settings = next
        updateHistory()
        requestRender()
        autosave?.cancel()
        autosave = viewModelScope.launch {
            delay(700)
            save()
        }
    }

    private fun updateHistory() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    /** Safe to call at any time; also called whenever the app leaves the screen. */
    fun save() {
        val s = session?.copy(settings = settings) ?: return
        session = s
        val picture = guide?.takeIf { it.final && it.recipe == settings.image }?.bitmap
        saver.launch {
            saveLock.withLock {
                try {
                    store.save(s)
                    if (picture != null) ImageIO.writeThumb(picture, store.thumb(s.id))
                } catch (e: IOException) {
                    Log.w(TAG, "Could not save", e)
                    withContext(Dispatchers.Main) { if (session?.id == s.id) notice = Notice(STORAGE) }
                }
            }
        }
    }

    // ---- Processing ----

    val guideReady get() = guide?.let { it.final && it.recipe == settings.image } == true

    private fun requestRender() {
        val s = source ?: return
        // The cutout view shows the plain picture; tone and lines would hide what is being removed.
        val recipe = if (tab == Tab.CUTOUT && screen != Screen.TRACE) settings.image.copy(look = Look(), lines = Lines(), gridOnImage = 0) else settings.image
        requests.value = Request(s, recipe)
    }

    private var lastFullMs = 1000L

    private suspend fun process(r: Request) {
        if (guide?.let { it.final && it.recipe == r.recipe } == true) { working = false; return }
        working = true
        try {
            withContext(Dispatchers.Default) {
                val ctx = currentCoroutineContext()
                // Slow recipe: show a small version at once and the sharp one when the slider rests.
                if (lastFullMs > 90 && r.source.draft !== r.source.full) {
                    val d = ImageIO.toBitmap(draftEngine.render(r.source.draft, r.recipe) { ctx.ensureActive() })
                    withContext(Dispatchers.Main) { guide = Guide(d, r.recipe, false) }
                    delay(120)
                }
                val t = System.nanoTime()
                val b = ImageIO.toBitmap(fullEngine.render(r.source.full, r.recipe) { ctx.ensureActive() })
                lastFullMs = (System.nanoTime() - t) / 1_000_000
                withContext(Dispatchers.Main) {
                    guide = Guide(b, r.recipe, true)
                    removedShare = fullEngine.lastRemoved
                }
            }
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Out of memory while processing", e)
            if (r.source.full !== r.source.draft) {
                // Carry on at reduced size rather than losing the session.
                source = Source(r.source.draft, r.source.draft)
                notice = Notice("Memory is low, so the guide is shown in less detail.")
                requestRender()
            } else notice = Notice("There is not enough memory for this effect. Undo it or close other apps.")
        }
        working = false
    }

    fun export(uri: Uri) {
        val b = guide?.takeIf { guideReady }?.bitmap
        if (b == null) {
            notice = Notice("The guide is still being prepared. Try again in a moment.")
            return
        }
        quick("Guide saved as a picture") {
            val out = getApplication<Application>().contentResolver.openOutputStream(uri) ?: throw IOException("No output")
            out.use { if (!b.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not write") }
        }
    }

    // ---- Tracing ----

    fun enterTrace() {
        if (!guideReady) return
        edit("lock") { it.copy(locked = true) }
        save()
        traceStarted = System.currentTimeMillis()
        saved[TRACING] = true
        notice = null
        screen = Screen.TRACE
    }

    fun exitTrace(message: String? = null) {
        if (screen != Screen.TRACE) return
        session = session?.let { it.copy(tracedMs = it.tracedMs + max(0, System.currentTimeMillis() - traceStarted)) }
        saved[TRACING] = false
        tab = Tab.PLACE
        screen = Screen.SETUP
        save()
        message?.let { notice = Notice(it) }
    }

    /** Volume keys, when the user has turned them on. */
    fun stepOpacity(up: Boolean) =
        edit("opacity") { it.copy(opacity = (it.opacity + if (up) 0.05f else -0.05f).coerceIn(0.05f, 1f)) }

    val volumeKeysActive get() = screen == Screen.TRACE && settings.trace.volumeKeys

    private companion object {
        const val TAG = "ArtTool"
        const val OPEN = "open"
        const val TRACING = "tracing"
        const val LAST = "last"
        const val CORNER = "corner"
        const val GUIDE_SEEN = "guideSeen"
        const val STORAGE = "Could not save. The phone may be out of storage. Free some space and try again."
    }
}
