package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.DeviceLabel
import com.rfm.edubot.building.HandoverDraft
import com.rfm.edubot.building.HandoverSigning
import com.rfm.edubot.building.model.Handover
import com.rfm.edubot.building.model.HandoverOpenItem
import com.rfm.edubot.building.model.HandoverSignature
import com.rfm.edubot.building.model.Project
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Handovers over HTTP: the draft the team writes, and how it was signed on the screen. On an edit an omitted field keeps
// what is stored and an empty string or list clears it (a warranty of 0 months too).

@Serializable
internal data class HandoverRequest(
    /** `PROVISIONAL` or `DEFINITIVE`. */
    val kind: String? = null,
    val date: String? = null,
    val clientRepName: String? = null,
    val clientRepRole: String? = null,
    val companyRepName: String? = null,
    val reservations: List<String>? = null,
    val delivered: List<String>? = null,
    val warrantyMonths: Int? = null,
    val notes: String? = null,
) {
    fun toDraft() = HandoverDraft(kind, date, clientRepName, clientRepRole, companyRepName, reservations, delivered, warrantyMonths, notes)
}

/** The two drawn signatures are PNG pictures as base64 (or as a `data:image/png;base64,` address). */
@Serializable
internal data class HandoverSignRequest(
    val clientName: String? = null,
    val clientSignature: String? = null,
    val companyName: String? = null,
    val companySignature: String? = null,
    val overrideReason: String? = null,
) {
    fun toSigning() = HandoverSigning(clientName, clientSignature, companyName, companySignature, overrideReason)
}

@Serializable
internal data class HandoverOpenItemDto(
    val number: String,
    val title: String,
    val location: String?,
    val priority: String,
    val critical: Boolean,
    val dueDate: String?,
    val status: String,
)

@Serializable
internal data class HandoverOverrideDto(val by: String, val reason: String, val count: Int)

/** How it was signed: who for each side, when, from where, the pending items agreed to, and why critical ones were left open. */
@Serializable
internal data class HandoverSignatureDto(
    val at: String,
    val clientName: String,
    val companyName: String,
    val hasCompanySignature: Boolean,
    val signedBy: String,
    val ip: String?,
    val device: String?,
    val openItems: List<HandoverOpenItemDto>,
    val openTotal: Int,
    val override: HandoverOverrideDto?,
)

@Serializable
internal data class HandoverDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val kind: String,
    val signed: Boolean,
    val date: String,
    val clientRepName: String?,
    val clientRepRole: String?,
    val companyRepName: String?,
    val reservations: List<String>,
    val delivered: List<String>,
    val warrantyMonths: Int?,
    val warrantyEnds: String?,
    val notes: String?,
    val signature: HandoverSignatureDto?,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/**
 * A project's handovers, newest first, and the critical issues not closed that stand in the way of signing one.
 * [canOverride] says whether the person asking is an administrator, who can sign anyway by giving a reason.
 */
@Serializable
internal data class HandoverListDto(val handovers: List<HandoverDto>, val criticalOpen: List<IssueDto>, val canOverride: Boolean)

private fun HandoverOpenItem.dto() = HandoverOpenItemDto(number, title, location, priority.name, critical, dueDate?.toString(), status.name)

private fun HandoverSignature.dto() = HandoverSignatureDto(
    at = at.toString(),
    clientName = clientName,
    companyName = companyName,
    hasCompanySignature = companyImage != null,
    signedBy = by,
    ip = proof?.ip,
    device = DeviceLabel.of(proof?.userAgent),
    openItems = openItems.map { it.dto() },
    openTotal = openTotal,
    override = override?.let { HandoverOverrideDto(it.by, it.reason, it.count) },
)

internal fun Handover.dto(project: Project?) = HandoverDto(
    id = id.toHexString(),
    number = number,
    projectId = projectId.toHexString(),
    projectNumber = project?.number.orEmpty(),
    projectName = project?.name.orEmpty(),
    kind = kind.name,
    signed = isSigned,
    date = date.toString(),
    clientRepName = clientRepName,
    clientRepRole = clientRepRole,
    companyRepName = companyRepName,
    reservations = reservations,
    delivered = delivered,
    warrantyMonths = warrantyMonths,
    warrantyEnds = warrantyEnds?.toString(),
    notes = notes,
    signature = signature?.dto(),
    createdBy = createdBy,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)

internal suspend fun BuildingRecords.handoverList(projectId: ObjectId, today: LocalDate, canOverride: Boolean): HandoverListDto {
    val project = projects.findById(projectId)
    return HandoverListDto(handovers.forProject(projectId).map { it.dto(project) }, issueDtos(issues.criticalOpen(projectId), today), canOverride)
}

internal suspend fun BuildingRecords.handoverDto(handover: Handover): HandoverDto = handover.dto(projects.findById(handover.projectId))
