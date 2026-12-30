package dev.gomorron.arttool.data

import dev.gomorron.arttool.model.Session
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * One folder per session: session.json, the image copy and a thumbnail. Plain java.io, so it is testable.
 * JSON is written to a temporary file and renamed, with the previous version kept as a backup.
 */
class SessionStore(root: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val live = File(root, "sessions")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    fun image(id: String) = File(dir(id), "image")
    fun thumb(id: String) = File(dir(id), "thumb.webp")
    fun hasImage(id: String) = image(id).length() > 0

    /** [writeImage] fills the image file; nothing is left behind if it fails. */
    @Synchronized
    fun create(name: String, settings: Session = Session(""), writeImage: (File) -> Unit): Session {
        val now = clock()
        val s = settings.copy(id = UUID.randomUUID().toString(), name = name, created = now, updated = now, tracedMs = 0, deletedAt = 0)
        try {
            if (!dir(s.id).mkdirs()) throw IOException("Could not create session folder")
            writeImage(image(s.id))
            write(s)
        } catch (e: Throwable) {
            dir(s.id).deleteRecursively()
            throw e
        }
        return s
    }

    @Synchronized
    fun save(s: Session): Session = s.copy(updated = clock()).also(::write)

    fun load(id: String): Session? {
        val d = dir(id)
        if (!d.isDirectory) return null
        return read(File(d, JSON)) ?: read(File(d, BACKUP))
            // Settings are gone but the picture is not: keep the session, starting from defaults.
            ?: if (hasImage(id)) Session(id, "Recovered session", d.lastModified(), d.lastModified()) else null
    }

    fun all(): List<Session> = folders().mapNotNull { load(it.name) }.filter { it.deletedAt == 0L }.sortedByDescending { it.updated }
    fun trash(): List<Session> = folders().mapNotNull { load(it.name) }.filter { it.deletedAt != 0L }.sortedByDescending { it.deletedAt }

    @Synchronized
    fun duplicate(id: String): Session? {
        val s = load(id) ?: return null
        val copy = create("${s.name} copy", s) { if (hasImage(id)) image(id).copyTo(it, overwrite = true) }
        if (thumb(id).exists()) thumb(id).copyTo(thumb(copy.id), overwrite = true)
        return copy
    }

    @Synchronized
    fun moveToTrash(id: String) { load(id)?.let { write(it.copy(deletedAt = clock())) } }

    @Synchronized
    fun restore(id: String) { load(id)?.let { write(it.copy(deletedAt = 0)) } }

    @Synchronized
    fun deleteForever(id: String) { dir(id).deleteRecursively() }

    fun purge(olderThanMs: Long = TRASH_MS) =
        trash().filter { clock() - it.deletedAt > olderThanMs }.forEach { deleteForever(it.id) }

    /** Swaps the picture without risking the old one if the new one fails. */
    @Synchronized
    fun replaceImage(id: String, writeImage: (File) -> Unit) {
        val next = File(dir(id), "image.new")
        try {
            writeImage(next)
            if (next.length() == 0L) throw IOException("Empty image")
            moveOver(next, image(id))
        } finally {
            next.delete()
        }
    }

    private fun folders() = live.listFiles { f -> f.isDirectory }.orEmpty().toList()

    private fun dir(id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' }) { "Bad session id" }
        return File(live, id)
    }

    private fun read(f: File): Session? = try {
        json.decodeFromString<Session>(f.readText()).copy(id = f.parentFile!!.name)
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) { // includes SerializationException
        null
    }

    private fun write(s: Session) {
        val d = dir(s.id)
        // A deleted session must not come back as an empty shell because of a late autosave.
        if (!d.isDirectory) throw IOException("Session no longer exists")
        val tmp = File(d, "session.tmp")
        tmp.outputStream().use { o ->
            o.write(json.encodeToString(Session.serializer(), s).toByteArray())
            o.fd.sync()
        }
        val main = File(d, JSON)
        if (read(main) != null) main.copyTo(File(d, BACKUP), overwrite = true)
        moveOver(tmp, main)
    }

    private fun moveOver(from: File, to: File) {
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private const val JSON = "session.json"
        private const val BACKUP = "session.bak"
        const val TRASH_MS = 30L * 24 * 60 * 60 * 1000
    }
}
