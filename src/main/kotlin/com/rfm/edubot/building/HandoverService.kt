package com.rfm.edubot.building

import com.rfm.edubot.building.model.CriticalOverride
import com.rfm.edubot.building.model.Handover
import com.rfm.edubot.building.model.HandoverKind
import com.rfm.edubot.building.model.HandoverOpenItem
import com.rfm.edubot.building.model.HandoverSignature
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.SiteIssue
import org.bson.types.ObjectId

/**
 * Handing a project's work to the client. A handover is a draft the team writes (what is reserved, which keys and
 * documents are delivered, how long the warranty runs) and then has signed on the screen by both sides. Signing needs
 * the work to have no critical issue open: an administrator can hand it over anyway by saying why, and the reason
 * stays on the record. What was still open at that moment is kept in the signature as the pending items the client
 * agreed to. A signed handover never changes and cannot be deleted.
 */
class HandoverService(private val records: BuildingRecords) {
    suspend fun create(projectId: ObjectId?, draft: HandoverDraft, stamp: Stamp): Outcome<Handover> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        val kind = draft.kind?.let { enumOf<HandoverKind>(it) ?: return invalid("invalid_kind", "kind") } ?: HandoverKind.PROVISIONAL
        val base = Handover(tenantId = records.tenantId, projectId = project.id, number = "", kind = kind, date = stamp.today, createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now)
        val handover = handoverFrom(draft, base).orElse { return it.refused() }
        if (records.handovers.count(project.id) >= HandoverLimits.PER_PROJECT) return conflict("too_many_handovers")
        val stored = handover.copy(number = records.handovers.nextNumber())
        records.handovers.insert(stored)
        return Outcome.Done(stored)
    }

    /** Edits a draft; a signed handover is locked. */
    suspend fun update(id: ObjectId, draft: HandoverDraft, stamp: Stamp): Outcome<Handover> {
        val handover = records.handovers.findById(id) ?: return Outcome.NotFound
        if (handover.isSigned) return conflict("signed_locked")
        val edited = handoverFrom(draft, handover.copy(updatedAt = stamp.now)).orElse { return it.refused() }
        return records.handovers.replace(handover, edited)?.let { Outcome.Done(it) } ?: conflict("conflict")
    }

    suspend fun delete(id: ObjectId): Outcome<Unit> {
        val handover = records.handovers.findById(id) ?: return Outcome.NotFound
        if (handover.isSigned) return conflict("signed_locked")
        return if (records.handovers.deleteDraft(handover.id)) Outcome.Done(Unit) else conflict("conflict")
    }

    /**
     * Signs the draft [id] for both sides, from where [proof] says. Nothing is signed while a critical issue of the
     * project is open, unless [HandoverSigning.overrideReason] says why it is handed over anyway: the route lets only
     * an administrator send one. The pending items (every issue not closed) go into the signature as they are now.
     */
    suspend fun sign(id: ObjectId, signing: HandoverSigning, proof: LinkProof?, stamp: Stamp): Outcome<Handover> {
        val handover = records.handovers.findById(id) ?: return Outcome.NotFound
        if (handover.isSigned) return conflict("already_signed")
        val project = records.projects.findById(handover.projectId) ?: return Outcome.NotFound
        val clientName = signing.clientName?.trim().orEmpty()
        val companyName = signing.companyName?.trim().orEmpty()
        if (clientName.isEmpty()) return invalid("client_name_required", "clientName")
        if (companyName.isEmpty()) return invalid("company_name_required", "companyName")
        if (clientName.length > BuildingLimits.NAME) return invalid("name_too_long", "clientName")
        if (companyName.length > BuildingLimits.NAME) return invalid("name_too_long", "companyName")
        val clientImage = SignatureImages.read(signing.clientSignature).orElse { return invalid(it.error, "clientSignature") } ?: return invalid("signature_required", "clientSignature")
        val companyImage = SignatureImages.read(signing.companySignature).orElse { return invalid(it.error, "companySignature") }
        val reason = signing.overrideReason?.trim().orEmpty()
        if (reason.length > BuildingLimits.NOTE) return invalid("reason_too_long", "overrideReason")
        val critical = records.issues.criticalOpen(project.id)
        if (critical.isNotEmpty() && reason.isEmpty()) return conflict("critical_open", critical.size.toString())
        val pending = records.issues.forProjects(listOf(project.id), listOf(IssueStatus.OPEN, IssueStatus.IN_PROGRESS, IssueStatus.RESOLVED)).pendingFirst()
        val signature = HandoverSignature(
            at = stamp.now, clientName = clientName, clientImage = clientImage, companyName = companyName, companyImage = companyImage,
            by = stamp.who, proof = proof,
            openItems = pending.take(HandoverLimits.OPEN_ITEMS).map { it.toOpenItem() }, openTotal = pending.size,
            override = if (critical.isEmpty()) null else CriticalOverride(stamp.who, reason, critical.size),
        )
        val stored = records.handovers.sign(handover, handover.copy(signature = signature, updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.handoverSigned(project, stored)
        return Outcome.Done(stored)
    }

    private fun handoverFrom(draft: HandoverDraft, base: Handover): Parsed<Handover> {
        val kind = draft.kind?.let { enumOf<HandoverKind>(it) ?: return Parsed.Bad("invalid_kind", "kind") } ?: base.kind
        val day = date(draft.date, base.date, "date").orElse { return it } ?: return Parsed.Bad("date_required", "date")
        val clientRepName = text(draft.clientRepName, base.clientRepName, BuildingLimits.NAME, "name_too_long").orElse { return it }
        val clientRepRole = text(draft.clientRepRole, base.clientRepRole, BuildingLimits.NAME, "role_too_long").orElse { return it }
        val companyRepName = text(draft.companyRepName, base.companyRepName, BuildingLimits.NAME, "name_too_long").orElse { return it }
        val reservations = lines(draft.reservations, base.reservations, "reservations").orElse { return it }
        val delivered = lines(draft.delivered, base.delivered, "delivered").orElse { return it }
        val warranty = when (val months = draft.warrantyMonths) {
            null -> base.warrantyMonths
            0 -> null
            in 1..HandoverLimits.MAX_WARRANTY_MONTHS -> months
            else -> return Parsed.Bad("invalid_warranty", "warrantyMonths")
        }
        val notes = text(draft.notes, base.notes, BuildingLimits.TEXT, "notes_too_long").orElse { return it }
        return Parsed.Good(
            base.copy(
                kind = kind, date = day, clientRepName = clientRepName, clientRepRole = clientRepRole, companyRepName = companyRepName,
                reservations = reservations, delivered = delivered, warrantyMonths = warranty, notes = notes,
            ),
        )
    }

    /** A list of lines as the screen sent it: trimmed, blanks dropped, a limited number of limited lines. */
    private fun lines(value: List<String>?, current: List<String>, field: String): Parsed<List<String>> {
        if (value == null) return Parsed.Good(current)
        val kept = value.map { it.trim() }.filter { it.isNotEmpty() }
        if (kept.size > HandoverLimits.LINES) return Parsed.Bad("too_many_lines", field)
        if (kept.any { it.length > HandoverLimits.LINE }) return Parsed.Bad("line_too_long", field)
        return Parsed.Good(kept)
    }

    /** Critical ones first, then the more urgent, then by number: the order the client reads them in. */
    private fun List<SiteIssue>.pendingFirst(): List<SiteIssue> =
        sortedWith(compareByDescending<SiteIssue> { it.critical }.thenByDescending { it.priority.ordinal }.thenBy { it.number })

    private fun SiteIssue.toOpenItem() = HandoverOpenItem(number, title, location, priority, critical, dueDate, status)
}
