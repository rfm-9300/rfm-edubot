package com.rfm.edubot.building

import com.rfm.edubot.building.model.CheckCorrection
import com.rfm.edubot.building.model.CheckItem
import com.rfm.edubot.building.model.CheckRef
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.IssueKind
import com.rfm.edubot.building.model.ItemChange
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.QualityKind
import com.rfm.edubot.building.model.QualityTemplate
import com.rfm.edubot.building.model.TemplateItem
import org.bson.types.ObjectId

/**
 * Quality control on a project: the company's templates of points to inspect, and the checks made from them. A point
 * gets a result, a note and photos; a non-conform point gets an issue with an owner and a day, so it is followed up;
 * and a check is signed off only when [QualityRules] say it is complete. A signed-off check is locked: it is changed
 * only by a correction that states its reason, and it can't be deleted.
 */
class QualityService(private val records: BuildingRecords) {
    private val issues = SiteIssueService(records)

    // ── Templates ────────────────────────────────────────────────────────────────────────────────

    suspend fun createTemplate(draft: TemplateDraft, stamp: Stamp): Outcome<QualityTemplate> {
        if (records.qualityTemplates.count() >= BuildingLimits.QUALITY_TEMPLATES) return conflict("too_many_templates")
        val base = QualityTemplate(tenantId = records.tenantId, name = "", createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now)
        val template = templateFrom(draft, base).orElse { return it.refused() }
        if (template.name.isBlank()) return invalid("name_required", "name")
        if (template.items.isEmpty()) return invalid("items_required", "items")
        records.qualityTemplates.insert(template)
        return Outcome.Done(template)
    }

    /** An edit that changes nothing writes nothing. The checks already made from the template keep their own points. */
    suspend fun updateTemplate(id: ObjectId, draft: TemplateDraft, stamp: Stamp): Outcome<QualityTemplate> {
        val template = records.qualityTemplates.findById(id) ?: return Outcome.NotFound
        val edited = templateFrom(draft, template).orElse { return it.refused() }
        if (edited.items.isEmpty()) return invalid("items_required", "items")
        if (edited == template) return Outcome.Done(template)
        val stored = records.qualityTemplates.replace(edited.copy(updatedAt = stamp.now)) ?: return Outcome.NotFound
        return Outcome.Done(stored)
    }

    suspend fun deleteTemplate(id: ObjectId): Boolean = records.qualityTemplates.delete(id)

    // ── Checks ───────────────────────────────────────────────────────────────────────────────────

    /** A check of [projectId]'s work, starting with the points of the draft's template (copied) unless it types its own. */
    suspend fun create(projectId: ObjectId?, draft: CheckDraft, stamp: Stamp): Outcome<QualityCheck> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        if (records.qualityChecks.count(project.id) >= BuildingLimits.CHECKS) return conflict("too_many_checks")
        val template = draft.templateId?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            objectIdOrNull(raw)?.let { records.qualityTemplates.findById(it) } ?: return invalid("template_not_found", "templateId")
        }
        val base = QualityCheck(
            tenantId = records.tenantId, projectId = project.id, number = "", title = template?.name.orEmpty(),
            kind = template?.kind ?: QualityKind.CHECKLIST, templateId = template?.id, date = stamp.today,
            items = template?.items?.map { CheckItem(newLineId(), it.text, it.requirePhoto) }.orEmpty(),
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val check = checkFrom(draft, base, project).orElse { return it.refused() }
        if (check.title.isBlank()) return invalid("title_required", "title")
        if (check.items.isEmpty()) return invalid("items_required", "items")
        val stored = check.copy(number = records.qualityChecks.nextNumber())
        records.qualityChecks.insert(stored)
        records.events.qualityCheckCreated(stored, project)
        return Outcome.Done(stored)
    }

    /** The whole form of an open check: its facts and its points (a point sent back with its id keeps its issue). */
    suspend fun update(id: ObjectId, draft: CheckDraft, stamp: Stamp): Outcome<QualityCheck> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(check.projectId) ?: return Outcome.NotFound
        if (!check.isOpen) return conflict("signed_off")
        val edited = checkFrom(draft, check, project).orElse { return it.refused() }
        if (edited.items.isEmpty()) return invalid("items_required", "items")
        if (edited == check) return Outcome.Done(check)
        val stored = records.qualityChecks.replace(check, edited.copy(updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.qualityCheckUpdated(stored, project)
        return Outcome.Done(stored)
    }

    /**
     * The inspector's answer for one point of an open check: its result and its note, saved as they are given. It is
     * the quick path the phone uses on site, so it appends nothing to the history; the signature and the corrections do.
     */
    suspend fun answer(id: ObjectId, itemId: String, draft: CheckItemDraft, stamp: Stamp): Outcome<QualityCheck> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        val item = check.items.firstOrNull { it.id == itemId } ?: return Outcome.NotFound
        if (!check.isOpen) return conflict("signed_off")
        val result = draft.result?.let { enumOf<CheckResult>(it) ?: return invalid("invalid_result", "result") } ?: item.result
        val note = text(draft.note, item.note, BuildingLimits.NOTE, "note_too_long").orElse { return it.refused() }
        if (result == item.result && note == item.note) return Outcome.Done(check)
        val next = check.copy(items = check.items.map { if (it.id == itemId) it.copy(result = result, note = note) else it }, updatedAt = stamp.now)
        return Outcome.Done(records.qualityChecks.replace(check, next) ?: return conflict("conflict"))
    }

    /** Only a check that is still open: a signed-off one is a record of what was found, and stays. Its photos stay in the gallery. */
    suspend fun delete(id: ObjectId): Outcome<Unit> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        if (!check.isOpen) return conflict("signed_off")
        if (!records.qualityChecks.deleteOpen(id)) return conflict("signed_off")
        records.photos.detachCheck(id)
        records.projects.findById(check.projectId)?.let { records.events.qualityCheckDeleted(check, it) }
        return Outcome.Done(Unit)
    }

    /** Signs an open check off, once [QualityRules] find nothing in the way; what is in the way is in the refusal's detail. */
    suspend fun signOff(id: ObjectId, stamp: Stamp): Outcome<QualityCheck> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(check.projectId) ?: return Outcome.NotFound
        if (!check.isOpen) return conflict("signed_off")
        val evidence = evidence(check)
        val blockers = QualityRules.blockers(check, evidence.photoItems, evidence.photos, evidence.liveIssues)
        if (blockers.isNotEmpty()) return conflict("sign_off_blocked", blockers.joinToString(","))
        val signed = check.copy(status = CheckStatus.SIGNED_OFF, signedOffAt = stamp.now, signedOffBy = stamp.who, updatedAt = stamp.now)
        val stored = records.qualityChecks.replace(check, signed) ?: return conflict("conflict")
        records.events.qualityCheckSignedOff(stored, project)
        return Outcome.Done(stored)
    }

    /**
     * Corrects a signed-off check: some points' results or notes, with the reason, which stays in the check's history
     * with what changed, who did it and when. A point can't go back to pending, a correction that changes nothing is
     * refused, and the corrected check must still satisfy the photo and covered-work rules.
     */
    suspend fun correct(id: ObjectId, draft: CorrectionDraft, stamp: Stamp): Outcome<QualityCheck> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(check.projectId) ?: return Outcome.NotFound
        if (check.isOpen) return conflict("not_signed_off")
        val reason = draft.reason?.trim().orEmpty()
        if (reason.isEmpty()) return invalid("reason_required", "reason")
        if (reason.length > BuildingLimits.CORRECTION_REASON) return invalid("reason_too_long", "reason")
        if (check.corrections.size >= BuildingLimits.CORRECTIONS) return conflict("too_many_corrections")
        var items = check.items
        val changes = ArrayList<ItemChange>()
        for (change in draft.items.orEmpty()) {
            val item = items.firstOrNull { it.id == change.id } ?: return invalid("item_not_found", "items")
            val result = change.result?.let { raw -> enumOf<CheckResult>(raw)?.takeIf { it != CheckResult.PENDING } ?: return invalid("invalid_result", "items") } ?: item.result
            val note = text(change.note, item.note, BuildingLimits.NOTE, "note_too_long").orElse { return it.refused() }
            if (result == item.result && note == item.note) continue
            changes += ItemChange(item.id, item.text, item.result, result)
            items = items.map { if (it.id == item.id) it.copy(result = result, note = note) else it }
        }
        if (changes.isEmpty()) return invalid("nothing_to_correct", "items")
        val corrected = check.copy(items = items, corrections = check.corrections + CheckCorrection(stamp.now, stamp.who, reason, changes), updatedAt = stamp.now)
        val evidence = evidence(corrected)
        val blockers = QualityRules.blockers(corrected, evidence.photoItems, evidence.photos, evidence.liveIssues, corrected = true)
        if (blockers.isNotEmpty()) return conflict("correction_blocked", blockers.joinToString(","))
        val stored = records.qualityChecks.replace(check, corrected) ?: return conflict("conflict")
        records.events.qualityCheckCorrected(stored, project, changes.size)
        return Outcome.Done(stored)
    }

    /**
     * Raises the issue that follows a non-conform point up, with the [draft]'s owner (an employee or a supplier) and
     * day, both required: a non-conformity nobody owns and no date is ever due is no follow-up. The issue is titled
     * with the point, placed where the check was, and remembers where it came from; the point remembers the issue.
     * Allowed on a signed-off check too: it adds the follow-up to the finding, and changes none of what was found.
     */
    suspend fun raiseNonConformity(id: ObjectId, itemId: String, draft: IssueDraft, stamp: Stamp): Outcome<QualityCheck> {
        val check = records.qualityChecks.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(check.projectId) ?: return Outcome.NotFound
        val item = check.items.firstOrNull { it.id == itemId } ?: return Outcome.NotFound
        if (item.result != CheckResult.NON_CONFORM) return conflict("item_not_non_conform")
        item.issueId?.let { existing -> records.issues.findById(existing)?.let { return conflict("item_has_issue", it.number) } }
        if (draft.employeeId.isNullOrBlank() && draft.supplierId.isNullOrBlank()) return invalid("owner_required", "employeeId")
        if (draft.dueDate.isNullOrBlank()) return invalid("due_date_required", "dueDate")
        val wording = listOfNotNull(item.text.takeIf { it.length > BuildingLimits.NAME }, item.note).joinToString("\n\n").ifEmpty { null }
        val asIssue = draft.copy(
            title = draft.title?.takeIf { it.isNotBlank() } ?: titleOf(item.text),
            description = draft.description ?: wording,
            location = draft.location ?: check.location,
            phaseId = draft.phaseId ?: check.phaseId,
            kind = draft.kind ?: IssueKind.DEFECT.name,
            status = null,
        )
        val issue = when (val created = issues.create(project.id, asIssue, stamp, CheckRef(check.id, item.id))) {
            is Outcome.Done -> created.value
            is Outcome.Refused -> return created
            Outcome.NotFound -> return Outcome.NotFound
        }
        val linked = check.copy(items = check.items.map { if (it.id == itemId) it.copy(issueId = issue.id) else it }, updatedAt = stamp.now)
        val stored = records.qualityChecks.replace(check, linked)
        if (stored == null) {
            // Somebody changed the check meanwhile: take the issue back, so asking again looks at what they wrote.
            records.issues.delete(issue.id)
            return conflict("conflict")
        }
        return Outcome.Done(stored)
    }

    /** What the check has gathered that [QualityRules] look at. */
    private suspend fun evidence(check: QualityCheck): Evidence {
        val photos = records.photos.forChecks(listOf(check.id))
        val liveIssues = records.issues.byIds(check.items.mapNotNull { it.issueId }).keys
        return Evidence(photos.mapNotNull { it.checkItemId }.toSet(), photos.size, liveIssues)
    }

    private class Evidence(val photoItems: Set<String>, val photos: Int, val liveIssues: Set<ObjectId>)

    /** A point as a title: whole while it fits, else cut at the limit with an ellipsis (the issue keeps the whole text in its description). */
    private fun titleOf(text: String): String =
        if (text.length <= BuildingLimits.NAME) text else text.take(BuildingLimits.NAME - 1).trimEnd() + "…"

    private suspend fun checkFrom(draft: CheckDraft, base: QualityCheck, project: Project): Parsed<QualityCheck> {
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val kind = draft.kind?.let { enumOf<QualityKind>(it) ?: return Parsed.Bad("invalid_kind", "kind") } ?: base.kind
        val location = text(draft.location, base.location, BuildingLimits.NAME, "location_too_long").orElse { return it }
        val notes = text(draft.notes, base.notes, BuildingLimits.TEXT, "notes_too_long").orElse { return it }
        val day = date(draft.date, base.date, "date").orElse { return it } ?: return Parsed.Bad("date_required", "date")
        val phaseId = when (val raw = draft.phaseId?.trim()) {
            null -> base.phaseId
            "" -> null
            else -> raw.takeIf { id -> project.phases.any { it.id == id } } ?: return Parsed.Bad("phase_not_found", "phaseId")
        }
        val inspectorId = when (val raw = draft.inspectorId?.trim()) {
            null -> base.inspectorId
            "" -> null
            else -> objectIdOrNull(raw)?.takeIf { records.employees.findById(it) != null } ?: return Parsed.Bad("employee_not_found", "inspectorId")
        }
        val items = draft.items?.let { itemsFrom(it, base.items).orElse { bad -> return bad } } ?: base.items
        return Parsed.Good(base.copy(title = title, kind = kind, location = location, notes = notes, date = day, phaseId = phaseId, inspectorId = inspectorId, items = items))
    }

    /** A point sent back with its id keeps its issue; one without a known id is new. Blank ones are dropped. */
    private fun itemsFrom(drafts: List<CheckItemDraft>, current: List<CheckItem>): Parsed<List<CheckItem>> {
        val known = current.associateBy { it.id }
        val taken = HashSet<String>()
        val list = ArrayList<CheckItem>(drafts.size)
        for (draft in drafts) {
            val before = draft.id?.let { known[it] }?.takeIf { taken.add(it.id) }
            val text = (draft.text?.trim() ?: before?.text)?.takeIf { it.isNotEmpty() } ?: continue
            if (text.length > BuildingLimits.CHECK_ITEM_TEXT) return Parsed.Bad("item_text_too_long", "items")
            val result = draft.result?.let { enumOf<CheckResult>(it) ?: return Parsed.Bad("invalid_result", "items") } ?: before?.result ?: CheckResult.PENDING
            val note = text(draft.note, before?.note, BuildingLimits.NOTE, "note_too_long").orElse { return it }
            list += CheckItem(before?.id ?: newLineId(), text, draft.requirePhoto ?: before?.requirePhoto ?: false, result, note, before?.issueId)
        }
        if (list.size > BuildingLimits.CHECK_ITEMS) return Parsed.Bad("too_many_items", "items")
        return Parsed.Good(list)
    }

    private fun templateFrom(draft: TemplateDraft, base: QualityTemplate): Parsed<QualityTemplate> {
        val name = draft.name?.trim() ?: base.name
        if (draft.name != null && name.isEmpty()) return Parsed.Bad("name_required", "name")
        if (name.length > BuildingLimits.NAME) return Parsed.Bad("name_too_long", "name")
        val kind = draft.kind?.let { enumOf<QualityKind>(it) ?: return Parsed.Bad("invalid_kind", "kind") } ?: base.kind
        val description = text(draft.description, base.description, BuildingLimits.NOTE, "description_too_long").orElse { return it }
        val items = draft.items?.let { drafts ->
            val known = base.items.associateBy { it.id }
            val taken = HashSet<String>()
            val list = ArrayList<TemplateItem>(drafts.size)
            for (item in drafts) {
                val before = item.id?.let { known[it] }?.takeIf { taken.add(it.id) }
                val text = (item.text?.trim() ?: before?.text)?.takeIf { it.isNotEmpty() } ?: continue
                if (text.length > BuildingLimits.CHECK_ITEM_TEXT) return Parsed.Bad("item_text_too_long", "items")
                list += TemplateItem(before?.id ?: newLineId(), text, item.requirePhoto ?: before?.requirePhoto ?: false)
            }
            if (list.size > BuildingLimits.TEMPLATE_ITEMS) return Parsed.Bad("too_many_items", "items")
            list
        } ?: base.items
        return Parsed.Good(base.copy(name = name, kind = kind, description = description, items = items))
    }
}
