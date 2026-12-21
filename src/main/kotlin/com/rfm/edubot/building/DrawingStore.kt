package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.DrawingFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bson.types.ObjectId
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Tells a drawing's file apart by its first bytes: [HEAD] of them are enough for every format. */
object DrawingFiles {
    const val HEAD = 64 * 1024

    private val DWG_MARK = Regex("^AC\\d{4}")
    private val IFC_SCHEMA = Regex("FILE_SCHEMA\\s*\\(\\s*\\(\\s*'IFC", RegexOption.IGNORE_CASE)
    private const val STEP_MARK = "ISO-10303-21;"
    private const val DXF_COMMENT = "999"

    /** What [head] (the first bytes of a file) is, or null when it is none of the formats a drawing can be. */
    fun of(head: ByteArray): DrawingFormat? {
        val text = String(head, 0, minOf(head.size, HEAD), Charsets.ISO_8859_1).removePrefix(UTF8_BOM)
        return when {
            DWG_MARK.containsMatchIn(text.take(6)) -> DrawingFormat.DWG
            text.trimStart().startsWith(STEP_MARK) -> DrawingFormat.IFC.takeIf { IFC_SCHEMA.containsMatchIn(text) }
            isDxf(text) -> DrawingFormat.DXF
            else -> when (DocumentFileType.of(head)) {
                DocumentFileType.PDF -> DrawingFormat.PDF
                DocumentFileType.PNG -> DrawingFormat.PNG
                DocumentFileType.JPEG -> DrawingFormat.JPEG
                null -> null
            }
        }
    }

    /**
     * A DXF in text form: pairs of lines, a group code then its value, whose first pair that isn't a comment (`999`) opens a
     * section (`0` / `SECTION`). A binary DXF is not one of them: the viewer can't read it.
     */
    private fun isDxf(text: String): Boolean {
        val lines = text.lineSequence().map { it.trim() }.take(MAX_DXF_COMMENT_LINES).toList()
        var at = 0
        while (at + 1 < lines.size) {
            val code = lines[at]
            val value = lines[at + 1]
            if (code == DXF_COMMENT) { at += 2; continue }
            return code == "0" && value.equals("SECTION", ignoreCase = true)
        }
        return false
    }

    private const val UTF8_BOM = "\u00EF\u00BB\u00BF"
    private const val MAX_DXF_COMMENT_LINES = 40
}

/**
 * The files of a project's drawings, in the project's own folder on the PDF volume: `<root>/<slug>/building/<projectId>/drawings/`.
 * That is inside the folder the project's photos are in, so deleting the project takes its drawings with it.
 *
 * Drawings are large (a building's model can weigh tens of megabytes), so a file is never held in memory: [receive]
 * streams it into `<root>/<slug>/building/incoming/` while it counts and keeps its first bytes, which say what it is,
 * and [keep] moves it beside the project's other drawings once the service has stored the record.
 */
class DrawingStore(private val root: () -> String) {
    /** A file that arrived whole and is a drawing: where it waits, what it is, what it was called and its size. */
    class Incoming(val path: Path, val format: DrawingFormat, val name: String, val bytes: Long)

    sealed interface Received {
        data class Ok(val incoming: Incoming) : Received
        data object TooLarge : Received
        data object Empty : Received
        data object Unsupported : Received
    }

    /** Streams [source] to a file of its own; anything but [Received.Ok] leaves nothing on disk. */
    suspend fun receive(slug: String, source: InputStream, uploadedName: String?): Received = withContext(Dispatchers.IO) {
        val dir = Path.of(root(), slug, "building", INCOMING)
        Files.createDirectories(dir)
        val temp = dir.resolve("${ObjectId().toHexString()}.part")
        val head = ByteArrayOutputStream(DrawingFiles.HEAD)
        var total = 0L
        var tooLarge = false
        try {
            Files.newOutputStream(temp).use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_BYTES) { tooLarge = true; break }
                    if (head.size() < DrawingFiles.HEAD) head.write(buffer, 0, minOf(read, DrawingFiles.HEAD - head.size()))
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: Exception) {
            Files.deleteIfExists(temp)
            throw e
        }
        val format = if (tooLarge || total == 0L) null else DrawingFiles.of(head.toByteArray())
        when {
            tooLarge -> Received.TooLarge.also { Files.deleteIfExists(temp) }
            total == 0L -> Received.Empty.also { Files.deleteIfExists(temp) }
            format == null -> Received.Unsupported.also { Files.deleteIfExists(temp) }
            else -> Received.Ok(Incoming(temp, format, displayName(uploadedName, format), total))
        }
    }

    /** Moves [incoming] into the project's drawings folder, under a name of its own: the file a revision points at. */
    suspend fun keep(slug: String, projectId: ObjectId, incoming: Incoming): DocumentFile = withContext(Dispatchers.IO) {
        val dir = Path.of(root(), slug, "building", projectId.toHexString(), FOLDER)
        Files.createDirectories(dir)
        val path = dir.resolve("${ObjectId().toHexString()}.${incoming.format.extension}")
        Files.move(incoming.path, path, StandardCopyOption.ATOMIC_MOVE)
        DocumentFile(path.toString(), incoming.name, incoming.format.contentType, incoming.bytes)
    }

    /** Drops a file that arrived but was not kept (the request was refused). */
    fun discard(incoming: Incoming?) {
        incoming?.let { runCatching { Files.deleteIfExists(it.path) } }
    }

    /** Where [file] is on disk, while it is there. */
    fun path(file: DocumentFile): Path? = file.path.takeIf { it.isNotBlank() }?.let { Path.of(it) }?.takeIf { Files.isRegularFile(it) }

    fun delete(file: DocumentFile?) {
        if (file == null || file.path.isBlank()) return
        runCatching { Files.deleteIfExists(Path.of(file.path)) }
    }

    companion object {
        /** What one drawing's file may weigh: a building's whole model fits, a scan of every sheet at once does not. */
        const val MAX_BYTES = 100L * 1024 * 1024
        private const val BUFFER = 64 * 1024
        private const val FOLDER = "drawings"
        private const val INCOMING = "incoming"
        private const val MAX_NAME = 120

        /** The name a download carries: what the person called the file, cleaned, or `drawing.<ext>` when it had none. */
        fun displayName(uploaded: String?, format: DrawingFormat): String {
            val base = uploaded.orEmpty().substringAfterLast('/').substringAfterLast('\\')
                .filter { !it.isISOControl() && it != '"' }.trim()
            if (base.isEmpty() || base.all { it == '.' }) return "drawing.${format.extension}"
            if (base.length <= MAX_NAME) return base
            val dot = base.lastIndexOf('.')
            val extension = if (dot > 0 && base.length - dot <= 8) base.substring(dot) else ""
            return base.take(MAX_NAME - extension.length) + extension
        }
    }
}
