package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.ExpiryAlerts
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.SupplierDocumentKind
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import org.bson.types.ObjectId

/** What a supplier's documents add up to, for the suppliers' list. */
data class SupplierDocumentSummary(
    val total: Int,
    /** Documents past their last valid day. */
    val expired: Int,
    /** Documents inside the first alert window: ending within 60 days, today's last day included. */
    val expiring: Int,
    /** The nearest day on which a document that hasn't ended yet ends. */
    val nextExpiry: LocalDate?,
)

/**
 * The papers suppliers gave the company, each with the day it stops being valid: insurances, licences, certificates,
 * clearances. A document keeps its file on the PDF volume; replacing or removing the file, or deleting the document,
 * takes the old file with it. Saving an expiry day counts as having seen where the document stands, so the watch
 * ([SupplierDocumentWatch], hourly) tells only about the next line it crosses (see [ExpiryAlerts]).
 */
class SupplierDocumentService(private val records: BuildingRecords, private val store: SupplierDocumentStore) {
    /** A file as the browser sent it, already checked by the route for its size; [type] was read from its first bytes. */
    class Upload(val bytes: ByteArray, val type: DocumentFileType, val name: String?)

    suspend fun add(supplierId: ObjectId?, draft: SupplierDocumentDraft, upload: Upload?, companySlug: String, stamp: Stamp): Outcome<SupplierDocument> {
        val supplier = supplierId?.let { records.suppliers.findById(it) } ?: return invalid("supplier_not_found")
        if (records.supplierDocuments.count(supplier.id) >= SupplierDocumentRepository.MAX_PER_SUPPLIER) return conflict("too_many_documents")
        val base = SupplierDocument(
            tenantId = records.tenantId, supplierId = supplier.id, kind = SupplierDocumentKind.OTHER, title = "",
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val parsed = documentFrom(draft, base).orElse { return it.refused() }
        if (parsed.title.isBlank()) return invalid("title_required", "title")
        val file = upload?.let { store.write(companySlug, supplier.id, it.bytes, it.type, it.name) }
        val stored = parsed.copy(file = file, alerted = ExpiryAlerts.step(parsed.daysLeft(stamp.today)))
        try {
            records.supplierDocuments.insert(stored)
        } catch (e: Exception) {
            store.delete(file)
            throw e
        }
        records.events.supplierDocumentAdded(stored, supplier)
        return Outcome.Done(stored)
    }

    /**
     * Any edit, a new file ([upload]) or taking the file away ([removeFile]); an edit that changes nothing writes
     * nothing. A new expiry day starts the alerts afresh from where the document stands on it.
     */
    suspend fun update(
        id: ObjectId, draft: SupplierDocumentDraft, upload: Upload?, removeFile: Boolean, companySlug: String, stamp: Stamp,
    ): Outcome<SupplierDocument> {
        val document = records.supplierDocuments.findById(id) ?: return Outcome.NotFound
        val supplier = records.suppliers.findById(document.supplierId) ?: return Outcome.NotFound
        val edited = documentFrom(draft, document).orElse { return it.refused() }
        if (edited.title.isBlank()) return invalid("title_required", "title")
        val alerted = if (edited.expiresOn != document.expiresOn) ExpiryAlerts.step(edited.daysLeft(stamp.today)) else document.alerted
        val newFile = upload?.let { store.write(companySlug, supplier.id, it.bytes, it.type, it.name) }
        val file = newFile ?: document.file.takeUnless { removeFile }
        val next = edited.copy(file = file, alerted = alerted)
        if (next == document) return Outcome.Done(document)
        val stored = records.supplierDocuments.replace(next.copy(updatedAt = stamp.now)) ?: run {
            store.delete(newFile)
            return Outcome.NotFound
        }
        if (file != document.file) store.delete(document.file)
        records.events.supplierDocumentUpdated(stored, supplier)
        return Outcome.Done(stored)
    }

    suspend fun delete(id: ObjectId): SupplierDocument? {
        val document = records.supplierDocuments.delete(id) ?: return null
        store.delete(document.file)
        records.suppliers.findById(document.supplierId)?.let { records.events.supplierDocumentDeleted(document, it) }
        return document
    }

    fun bytes(file: DocumentFile): ByteArray? = store.read(file)

    /** What each supplier's documents add up to on [today]; a supplier with none is left out. */
    suspend fun summaries(today: LocalDate): Map<ObjectId, SupplierDocumentSummary> =
        records.supplierDocuments.expiries().groupBy({ it.first }, { it.second }).mapValues { (_, days) ->
            val ahead = days.filterNotNull().filter { it >= today }
            SupplierDocumentSummary(
                total = days.size,
                expired = days.count { it != null && it < today },
                expiring = ahead.count { today.daysUntil(it) <= ExpiryAlerts.STEPS.first() },
                nextExpiry = ahead.minOrNull(),
            )
        }

    /** [base] with what [draft] says; an omitted field keeps [base]'s, a blank one clears it. */
    private fun documentFrom(draft: SupplierDocumentDraft, base: SupplierDocument): Parsed<SupplierDocument> {
        val kind = draft.kind?.let { enumOf<SupplierDocumentKind>(it) ?: return Parsed.Bad("invalid_kind", "kind") } ?: base.kind
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val reference = text(draft.reference, base.reference, BuildingLimits.DOCUMENT_REFERENCE, "reference_too_long").orElse { return it }
        val issuer = text(draft.issuer, base.issuer, BuildingLimits.NAME, "issuer_too_long").orElse { return it }
        val notes = text(draft.notes, base.notes, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
        val issuedOn = date(draft.issuedOn, base.issuedOn, "issuedOn").orElse { return it }
        val expiresOn = date(draft.expiresOn, base.expiresOn, "expiresOn").orElse { return it }
        if (issuedOn != null && expiresOn != null && expiresOn < issuedOn) return Parsed.Bad("expiry_before_issue", "expiresOn")
        return Parsed.Good(base.copy(kind = kind, title = title, reference = reference, issuer = issuer, notes = notes, issuedOn = issuedOn, expiresOn = expiresOn))
    }
}
