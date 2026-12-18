package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.CheckDraft
import com.rfm.edubot.building.CheckItemDraft
import com.rfm.edubot.building.CorrectionDraft
import com.rfm.edubot.building.IssueDraft
import com.rfm.edubot.building.QualityRules
import com.rfm.edubot.building.TemplateDraft
import com.rfm.edubot.building.TemplateItemDraft
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.QualityTemplate
import com.rfm.edubot.building.model.SiteIssue
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Quality templates and checks over HTTP. On an edit an omitted field keeps what is stored and an empty string clears it.

@Serializable
internal data class TemplateItemRequest(val id: String? = null, val text: String? = null, val requirePhoto: Boolean? = null)

@Serializable
internal data class TemplateRequest(
    val name: String? = null,
    val kind: String? = null,
    val description: String? = null,
    val items: List<TemplateItemRequest>? = null,
) {
    fun toDraft() = TemplateDraft(name, kind, description, items?.map { TemplateItemDraft(it.id, it.text, it.requirePhoto) })
}

@Serializable
internal data class CheckItemRequest(
    val id: String? = null,
    val text: String? = null,
    val requirePhoto: Boolean? = null,
    val result: String? = null,
    val note: String? = null,
) {
    fun toDraft() = CheckItemDraft(id, text, requirePhoto, result, note)
}

@Serializable
internal data class CheckRequest(
    val templateId: String? = null,
    val title: String? = null,
    val kind: String? = null,
    val location: String? = null,
    val phaseId: String? = null,
    val date: String? = null,
    val inspectorId: String? = null,
    val items: List<CheckItemRequest>? = null,
    val notes: String? = null,
) {
    fun toDraft() = CheckDraft(templateId, title, kind, location, phaseId, date, inspectorId, items?.map { it.toDraft() }, notes)
}

@Serializable
internal data class CorrectionRequest(val reason: String? = null, val items: List<CheckItemRequest>? = null) {
    fun toDraft() = CorrectionDraft(reason, items?.map { it.toDraft() })
}

/** The follow-up of a non-conform point: who answers for it and by when are required; the rest is taken from the point and the check. */
@Serializable
internal data class NonConformityRequest(
    val title: String? = null,
    val description: String? = null,
    val priority: String? = null,
    val employeeId: String? = null,
    val supplierId: String? = null,
    val dueDate: String? = null,
) {
    fun toDraft() = IssueDraft(title = title, description = description, priority = priority, employeeId = employeeId, supplierId = supplierId, dueDate = dueDate)
}

@Serializable
internal data class TemplateItemDto(val id: String, val text: String, val requirePhoto: Boolean)

@Serializable
internal data class TemplateDto(
    val id: String,
    val name: String,
    val kind: String,
    val description: String?,
    val items: List<TemplateItemDto>,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/** The issue raised for a non-conform point, as the check shows it. */
@Serializable
internal data class CheckIssueDto(
    val id: String,
    val number: String,
    val title: String,
    val status: String,
    val priority: String,
    val overdue: Boolean,
    val dueDate: String?,
    val assigneeName: String?,
)

@Serializable
internal data class CheckItemDto(
    val id: String,
    val text: String,
    val requirePhoto: Boolean,
    val result: String,
    val note: String?,
    val photoCount: Int,
    /** The issue raised for it, while it exists. */
    val issue: CheckIssueDto?,
)

@Serializable
internal data class ItemChangeDto(val itemId: String, val text: String, val from: String, val to: String)

@Serializable
internal data class CorrectionDto(val at: String, val by: String, val reason: String, val changes: List<ItemChangeDto>)

/** One check as a project's list shows it: what it found, without its points. */
@Serializable
internal data class CheckRowDto(
    val id: String,
    val number: String,
    val title: String,
    val kind: String,
    val status: String,
    val date: String,
    val location: String?,
    val inspectorName: String?,
    val items: Int,
    val conform: Int,
    val nonConform: Int,
    val notApplicable: Int,
    val pending: Int,
    /** Non-conform points whose issue is open, or has not been raised yet. */
    val openNonConformities: Int,
    val photoCount: Int,
    val corrected: Boolean,
    val signedOffAt: String?,
)

/** A project's checks, the open ones first, and the figures the tab shows. */
@Serializable
internal data class QualityListDto(val checks: List<CheckRowDto>, val open: Int, val signedOff: Int, val openNonConformities: Int)

@Serializable
internal data class CheckDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val title: String,
    val kind: String,
    val status: String,
    val templateId: String?,
    val templateName: String?,
    val location: String?,
    val phaseId: String?,
    val phaseName: String?,
    val date: String,
    val inspectorId: String?,
    val inspectorName: String?,
    val items: List<CheckItemDto>,
    val notes: String?,
    val conform: Int,
    val nonConform: Int,
    val notApplicable: Int,
    val pending: Int,
    val openNonConformities: Int,
    /** Its evidence: the photos of the check as a whole and of each point (`checkItemId`). */
    val photos: List<PhotoDto>,
    /** Why it can't be signed off yet (an open check), as codes: `pending_items`, `non_conformity_missing`, `photo_missing`, `hidden_work_not_conform`, `no_items`. */
    val blockers: List<String>,
    val signedOffAt: String?,
    val signedOffBy: String?,
    val corrections: List<CorrectionDto>,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

internal fun QualityTemplate.dto() = TemplateDto(
    id = id.toHexString(),
    name = name,
    kind = kind.name,
    description = description,
    items = items.map { TemplateItemDto(it.id, it.text, it.requirePhoto) },
    createdBy = createdBy,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)

private fun SiteIssue.asCheckIssue(today: LocalDate, assignee: String?) =
    CheckIssueDto(id.toHexString(), number, title, status.name, priority.name, isOverdue(today), dueDate?.toString(), assignee)

/** A non-conform point still needs following up while its issue is open or has not been raised. */
private fun openNonConformities(check: QualityCheck, issuesById: Map<ObjectId, SiteIssue>): Int = check.items.count { item ->
    item.result == CheckResult.NON_CONFORM && (item.issueId?.let { issuesById[it] }?.let { it.status == IssueStatus.OPEN || it.status == IssueStatus.IN_PROGRESS } ?: true)
}

internal suspend fun BuildingRecords.checkRows(list: List<QualityCheck>): List<CheckRowDto> {
    if (list.isEmpty()) return emptyList()
    val inspectors = employees.findByIds(list.mapNotNull { it.inspectorId }).mapValues { it.value.name }
    val issuesById = issues.byIds(list.flatMap { check -> check.items.mapNotNull { it.issueId } })
    val photoCounts = photos.forChecks(list.map { it.id }).groupingBy { it.checkId }.eachCount()
    return list.map { check ->
        CheckRowDto(
            id = check.id.toHexString(),
            number = check.number,
            title = check.title,
            kind = check.kind.name,
            status = check.status.name,
            date = check.date.toString(),
            location = check.location,
            inspectorName = check.inspectorId?.let { inspectors[it] },
            items = check.items.size,
            conform = check.count(CheckResult.CONFORM),
            nonConform = check.count(CheckResult.NON_CONFORM),
            notApplicable = check.count(CheckResult.NOT_APPLICABLE),
            pending = check.count(CheckResult.PENDING),
            openNonConformities = openNonConformities(check, issuesById),
            photoCount = photoCounts[check.id] ?: 0,
            corrected = check.corrections.isNotEmpty(),
            signedOffAt = check.signedOffAt?.toString(),
        )
    }
}

/** The checks of [projectId]: those not signed off first, then the latest signed off, with the tab's figures. */
internal suspend fun BuildingRecords.qualityList(projectId: ObjectId): QualityListDto {
    val all = qualityChecks.forProject(projectId)
    val rows = checkRows(all.filter { it.status == CheckStatus.OPEN } + all.filter { it.status == CheckStatus.SIGNED_OFF })
    return QualityListDto(rows, open = rows.count { it.status == CheckStatus.OPEN.name }, signedOff = rows.count { it.status == CheckStatus.SIGNED_OFF.name }, openNonConformities = rows.sumOf { it.openNonConformities })
}

internal suspend fun BuildingRecords.checkDto(check: QualityCheck, today: LocalDate): CheckDto {
    val project = projects.findById(check.projectId)
    val issuesById = issues.byIds(check.items.mapNotNull { it.issueId })
    val staff = employees.findByIds(listOfNotNull(check.inspectorId) + issuesById.values.mapNotNull { it.employeeId })
    val vendors = suppliers.findByIds(issuesById.values.mapNotNull { it.supplierId })
    val checkPhotos = photos.forChecks(listOf(check.id))
    val photoCounts = checkPhotos.groupingBy { it.checkItemId }.eachCount()
    val template = check.templateId?.let { qualityTemplates.findById(it) }
    val blockers = if (check.status == CheckStatus.OPEN) {
        QualityRules.blockers(check, checkPhotos.mapNotNull { it.checkItemId }.toSet(), checkPhotos.size, issuesById.keys)
    } else {
        emptyList()
    }
    return CheckDto(
        id = check.id.toHexString(),
        number = check.number,
        projectId = check.projectId.toHexString(),
        projectNumber = project?.number.orEmpty(),
        projectName = project?.name.orEmpty(),
        title = check.title,
        kind = check.kind.name,
        status = check.status.name,
        templateId = template?.id?.toHexString(),
        templateName = template?.name,
        location = check.location,
        phaseId = check.phaseId,
        phaseName = check.phaseId?.let { id -> project?.phases?.firstOrNull { it.id == id }?.name },
        date = check.date.toString(),
        inspectorId = check.inspectorId?.toHexString(),
        inspectorName = check.inspectorId?.let { staff[it]?.name },
        items = check.items.map { item ->
            val issue = item.issueId?.let { issuesById[it] }
            CheckItemDto(
                id = item.id,
                text = item.text,
                requirePhoto = item.requirePhoto,
                result = item.result.name,
                note = item.note,
                photoCount = photoCounts[item.id] ?: 0,
                issue = issue?.asCheckIssue(today, issue.employeeId?.let { staff[it]?.name } ?: issue.supplierId?.let { vendors[it]?.name }),
            )
        },
        notes = check.notes,
        conform = check.count(CheckResult.CONFORM),
        nonConform = check.count(CheckResult.NON_CONFORM),
        notApplicable = check.count(CheckResult.NOT_APPLICABLE),
        pending = check.count(CheckResult.PENDING),
        openNonConformities = openNonConformities(check, issuesById),
        photos = checkPhotos.map { it.dto() },
        blockers = blockers,
        signedOffAt = check.signedOffAt?.toString(),
        signedOffBy = check.signedOffBy,
        corrections = check.corrections.map { c -> CorrectionDto(c.at.toString(), c.by, c.reason, c.changes.map { ItemChangeDto(it.itemId, it.text, it.from.name, it.to.name) }) },
        createdBy = check.createdBy,
        createdAt = check.createdAt.toString(),
        updatedAt = check.updatedAt.toString(),
    )
}
