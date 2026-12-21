package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.Drawing
import com.rfm.edubot.building.model.DrawingDiscipline
import com.rfm.edubot.building.model.DrawingRevision
import org.bson.types.ObjectId
import java.nio.file.Path

/** A drawing's own fields as the dashboard sends them; null keeps what is there, blank clears what may be empty. */
data class DrawingDraft(
    val code: String? = null,
    val title: String? = null,
    val discipline: String? = null,
    val notes: String? = null,
)

/** What goes with a new revision's file: its label (the next one when blank) and a note on what changed. */
data class RevisionDraft(val label: String? = null, val note: String? = null)

internal object DrawingLimits {
    const val PER_PROJECT = 500
    const val REVISIONS = 50
    const val CODE = 40
    const val LABEL = 20
}

/**
 * A project's drawings: plans, sections, site surveys and building models, each kept with every revision sent, so the
 * team sees the one that stands and can still open the ones before it. The file arrives on disk before the service sees
 * it ([DrawingStore.receive]); the service moves it beside the project's other drawings only once the record can be
 * stored, and a file that wasn't kept is removed.
 */
class DrawingService(private val records: BuildingRecords, private val store: DrawingStore) {

    /** A new drawing, with [incoming] as its first revision. */
    suspend fun create(
        projectId: ObjectId?, draft: DrawingDraft, revision: RevisionDraft, incoming: DrawingStore.Incoming?, companySlug: String, stamp: Stamp,
    ): Outcome<Drawing> = discardingOnRefusal(incoming) {
        val project = projectId?.let { records.projects.findById(it) } ?: return@discardingOnRefusal invalid("project_not_found")
        incoming ?: return@discardingOnRefusal invalid("file_required", "file")
        val base = Drawing(tenantId = records.tenantId, projectId = project.id, title = "", revisions = emptyList(), createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now)
        val fields = drawingFrom(draft, base).orElse { return@discardingOnRefusal it.refused() }
        val drawing = fields.copy(title = fields.title.ifBlank { titleFromFileName(incoming.name) })
        val label = labelFrom(revision.label, emptyList()).orElse { return@discardingOnRefusal it.refused() }
        val note = text(revision.note, null, BuildingLimits.NOTE, "note_too_long").orElse { return@discardingOnRefusal it.refused() }
        if (records.drawings.count(project.id) >= DrawingLimits.PER_PROJECT) return@discardingOnRefusal conflict("too_many_drawings")
        val file = store.keep(companySlug, project.id, incoming)
        val stored = drawing.copy(revisions = listOf(DrawingRevision(label = label, format = incoming.format, file = file, note = note, uploadedBy = stamp.who, uploadedAt = stamp.now)))
        runCatching { records.drawings.insert(stored) }.onFailure { store.delete(file) }.getOrThrow()
        Outcome.Done(stored)
    }

    /** Edits the drawing's number, title, specialty and notes; its revisions stay as they are. */
    suspend fun update(id: ObjectId, draft: DrawingDraft, stamp: Stamp): Outcome<Drawing> {
        val drawing = records.drawings.findById(id) ?: return Outcome.NotFound
        val edited = drawingFrom(draft, drawing).orElse { return it.refused() }
        if (edited.title.isBlank()) return invalid("title_required", "title")
        return records.drawings.replace(drawing, edited.copy(updatedAt = stamp.now))?.let { Outcome.Done(it) } ?: conflict("conflict")
    }

    /** [incoming] becomes the drawing's current revision; the ones before it stay. */
    suspend fun addRevision(id: ObjectId, revision: RevisionDraft, incoming: DrawingStore.Incoming?, companySlug: String, stamp: Stamp): Outcome<Drawing> =
        discardingOnRefusal(incoming) {
            val drawing = records.drawings.findById(id) ?: return@discardingOnRefusal Outcome.NotFound
            incoming ?: return@discardingOnRefusal invalid("file_required", "file")
            if (drawing.revisions.size >= DrawingLimits.REVISIONS) return@discardingOnRefusal conflict("too_many_revisions")
            val label = labelFrom(revision.label, drawing.revisions).orElse { return@discardingOnRefusal it.refused() }
            if (drawing.revisions.any { it.label.equals(label, ignoreCase = true) }) return@discardingOnRefusal conflict("revision_exists", "label")
            val note = text(revision.note, null, BuildingLimits.NOTE, "note_too_long").orElse { return@discardingOnRefusal it.refused() }
            val file = store.keep(companySlug, drawing.projectId, incoming)
            val added = DrawingRevision(label = label, format = incoming.format, file = file, note = note, uploadedBy = stamp.who, uploadedAt = stamp.now)
            val stored = records.drawings.replace(drawing, drawing.copy(revisions = drawing.revisions + added, updatedAt = stamp.now)) ?: run {
                store.delete(file)
                return@discardingOnRefusal conflict("conflict")
            }
            Outcome.Done(stored)
        }

    /**
     * Takes a revision away, for one sent by mistake; its file goes with it. The only revision a drawing has can't go:
     * deleting the drawing is how that is done.
     */
    suspend fun deleteRevision(id: ObjectId, revisionId: ObjectId, stamp: Stamp): Outcome<Drawing> {
        val drawing = records.drawings.findById(id) ?: return Outcome.NotFound
        val revision = drawing.revisions.firstOrNull { it.id == revisionId } ?: return Outcome.NotFound
        if (drawing.revisions.size == 1) return conflict("last_revision")
        val stored = records.drawings.replace(drawing, drawing.copy(revisions = drawing.revisions - revision, updatedAt = stamp.now)) ?: return conflict("conflict")
        store.delete(revision.file)
        return Outcome.Done(stored)
    }

    /** The drawing that was deleted, with every revision's file. */
    suspend fun delete(id: ObjectId): Drawing? {
        val drawing = records.drawings.delete(id) ?: return null
        drawing.revisions.forEach { store.delete(it.file) }
        return drawing
    }

    fun path(file: DocumentFile): Path? = store.path(file)

    /** Runs [block]; when it doesn't keep [incoming] (a refusal, or an error), the file that arrived is removed. */
    private inline fun <T> discardingOnRefusal(incoming: DrawingStore.Incoming?, block: () -> Outcome<T>): Outcome<T> =
        try {
            block()
        } finally {
            // After a kept file moved, its incoming path is gone and this does nothing.
            store.discard(incoming)
        }

    private fun drawingFrom(draft: DrawingDraft, base: Drawing): Parsed<Drawing> {
        val title = draft.title?.trim() ?: base.title
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val code = text(draft.code, base.code, DrawingLimits.CODE, "code_too_long").orElse { return Parsed.Bad(it.error, "code") }
        val discipline = draft.discipline?.takeIf { it.isNotBlank() }?.let { enumOf<DrawingDiscipline>(it) ?: return Parsed.Bad("invalid_discipline", "discipline") }
            ?: base.discipline
        val notes = text(draft.notes, base.notes, BuildingLimits.NOTE, "notes_too_long").orElse { return Parsed.Bad(it.error, "notes") }
        return Parsed.Good(base.copy(code = code, title = title, discipline = discipline, notes = notes))
    }

    internal companion object {
        /** A revision's label as typed, or the one after the drawing's last when blank (`0` for the first). */
        fun labelFrom(raw: String?, revisions: List<DrawingRevision>): Parsed<String> {
            val typed = raw?.trim().orEmpty()
            if (typed.length > DrawingLimits.LABEL) return Parsed.Bad("label_too_long", "label")
            if (typed.isNotEmpty()) return Parsed.Good(typed)
            val taken = revisions.map { it.label.lowercase() }.toSet()
            var next = revisions.lastOrNull()?.let { nextLabel(it.label) } ?: FIRST_LABEL
            var guard = revisions.size
            while (next.lowercase() in taken) next = (++guard).toString()
            return Parsed.Good(next)
        }

        /** `3` → `4`, `03` → `04`, `B` → `C`, `R2` → `R3`; anything else gets `-1` after it. */
        fun nextLabel(previous: String): String {
            val digits = previous.takeLastWhile { it.isDigit() }
            if (digits.isNotEmpty() && digits.length <= MAX_DIGITS) {
                val number = (digits.toLong() + 1).toString().padStart(digits.length, '0')
                return previous.dropLast(digits.length) + number
            }
            if (previous.length == 1 && previous[0].isLetter() && previous[0].lowercaseChar() in 'a'..'y') return (previous[0] + 1).toString()
            return "$previous-1".take(DrawingLimits.LABEL)
        }

        /** The title a drawing gets from its file when none was typed: the name without its extension. */
        fun titleFromFileName(name: String): String {
            val dot = name.lastIndexOf('.')
            val base = (if (dot > 0) name.substring(0, dot) else name).replace('_', ' ').trim()
            return base.take(BuildingLimits.NAME).ifBlank { name.take(BuildingLimits.NAME) }
        }

        private const val FIRST_LABEL = "0"
        private const val MAX_DIGITS = 9
    }
}
