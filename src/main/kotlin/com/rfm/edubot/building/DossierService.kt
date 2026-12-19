package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.DossierCategory
import com.rfm.edubot.building.model.DossierItem
import org.bson.types.ObjectId

/**
 * What a project's final dossier holds: [required] papers must be there for it to be complete, of which
 * [requiredReceived] are; [missing] are the required ones still not received. Papers that are not required are
 * counted in [total] and [received] only.
 */
data class DossierCounts(val total: Int, val required: Int, val received: Int, val requiredReceived: Int, val missing: Int) {
    /** There is something required and all of it has been received. */
    val isComplete: Boolean get() = required > 0 && missing == 0

    companion object {
        fun of(items: List<DossierItem>) = DossierCounts(
            total = items.size,
            required = items.count { it.required },
            received = items.count { it.isReceived },
            requiredReceived = items.count { it.required && it.isReceived },
            missing = items.count { it.required && !it.isReceived },
        )
    }
}

/** The papers a final dossier usually holds, in the company's language, to start a list from. */
internal object DossierTemplate {
    fun lines(locale: String): List<Pair<DossierCategory, String>> =
        DossierCategory.entries.filter { it != DossierCategory.OTHER }.map { it to BuildingCopy.t(locale, "dossier.usual.${it.name}") }
}

/**
 * A project's final dossier: the list of papers it must hold (as-built drawings, test reports, certificates, datasheets,
 * declarations of performance, manuals, warranties, photographs), put together during the work. Each paper is missing or
 * received, with or without its file kept here (a PDF, a JPEG or a PNG), and says which supplier is to give it.
 */
class DossierService(private val records: BuildingRecords, private val store: DossierStore) {
    /** A file the team sent: its bytes, what they are (read from the first bytes, never from the name) and the name it had. */
    class Upload(val bytes: ByteArray, val type: DocumentFileType, val name: String?)

    suspend fun create(projectId: ObjectId?, draft: DossierItemDraft, upload: Upload?, companySlug: String, stamp: Stamp): Outcome<DossierItem> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        val base = DossierItem(tenantId = records.tenantId, projectId = project.id, title = "", createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now)
        val item = itemFrom(draft, base).orElse { return it.refused() }
        if (item.title.isBlank()) return invalid("title_required", "title")
        if (records.dossier.count(project.id) >= DossierLimits.ITEMS) return conflict("too_many_items")
        val file = upload?.let { store.write(companySlug, project.id, it.bytes, it.type, it.name) }
        // A paper whose file is here has been received, on the day it was put here unless the team said another.
        val stored = item.copy(file = file, receivedOn = item.receivedOn ?: stamp.today.takeIf { file != null })
        runCatching { records.dossier.insert(stored) }.onFailure { store.delete(file) }.getOrThrow()
        return Outcome.Done(stored)
    }

    /** Edits a paper. A new [upload] replaces its file; [removeFile] takes the file away; the old file goes once the change is stored. */
    suspend fun update(id: ObjectId, draft: DossierItemDraft, upload: Upload?, removeFile: Boolean, companySlug: String, stamp: Stamp): Outcome<DossierItem> {
        val item = records.dossier.findById(id) ?: return Outcome.NotFound
        val edited = itemFrom(draft, item).orElse { return it.refused() }
        if (edited.title.isBlank()) return invalid("title_required", "title")
        val newFile = upload?.let { store.write(companySlug, item.projectId, it.bytes, it.type, it.name) }
        val file = newFile ?: item.file.takeUnless { removeFile }
        // A paper that keeps a file is here: without a day (new file or old) it is today.
        val next = edited.copy(file = file, receivedOn = edited.receivedOn ?: stamp.today.takeIf { file != null }, updatedAt = stamp.now)
        val stored = records.dossier.replace(item, next) ?: run {
            store.delete(newFile)
            return conflict("conflict")
        }
        if (file != item.file) store.delete(item.file)
        return Outcome.Done(stored)
    }

    suspend fun delete(id: ObjectId): DossierItem? {
        val item = records.dossier.delete(id) ?: return null
        store.delete(item.file)
        return item
    }

    /** Adds the papers a final dossier usually holds that the list doesn't have yet (by title); how many were added. */
    suspend fun addUsual(projectId: ObjectId, locale: String, stamp: Stamp): Outcome<Int> {
        val project = records.projects.findById(projectId) ?: return Outcome.NotFound
        val existing = records.dossier.forProject(project.id)
        val have = existing.map { it.title.lowercase() }.toMutableSet()
        var added = 0
        for ((category, title) in DossierTemplate.lines(locale)) {
            if (existing.size + added >= DossierLimits.ITEMS) break
            if (!have.add(title.lowercase())) continue
            records.dossier.insert(
                DossierItem(tenantId = records.tenantId, projectId = project.id, title = title, category = category, createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now),
            )
            added++
        }
        return Outcome.Done(added)
    }

    fun bytes(file: DocumentFile): ByteArray? = store.read(file)

    private suspend fun itemFrom(draft: DossierItemDraft, base: DossierItem): Parsed<DossierItem> {
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val category = draft.category?.let { enumOf<DossierCategory>(it) ?: return Parsed.Bad("invalid_category", "category") } ?: base.category
        val supplierId = when (val raw = draft.supplierId?.trim()) {
            null -> base.supplierId
            "" -> null
            else -> objectIdOrNull(raw)?.takeIf { records.suppliers.findById(it) != null } ?: return Parsed.Bad("supplier_not_found", "supplierId")
        }
        val receivedOn = date(draft.receivedOn, base.receivedOn, "receivedOn").orElse { return it }
        val notes = text(draft.notes, base.notes, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
        return Parsed.Good(base.copy(title = title, category = category, required = draft.required ?: base.required, supplierId = supplierId, receivedOn = receivedOn, notes = notes))
    }
}
