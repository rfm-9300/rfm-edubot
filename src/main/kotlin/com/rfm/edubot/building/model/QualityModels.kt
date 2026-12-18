package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId

/** What a check is for: a routine inspection of work, or the last look at work that is about to be covered. */
enum class QualityKind { CHECKLIST, HIDDEN_WORK }

/** What the inspector found at one point of a check; a new point is [PENDING]. */
enum class CheckResult { PENDING, CONFORM, NON_CONFORM, NOT_APPLICABLE }

enum class CheckStatus { OPEN, SIGNED_OFF }

/** One point a template asks about. With [requirePhoto] a check can't be signed off until the point has a photo. */
data class TemplateItem(val id: String, val text: String, val requirePhoto: Boolean = false)

/**
 * A list of points a company inspects again and again (the reinforcement before a pour, a waterproofing test). Each
 * check made from it gets its own copy of the points, so editing a template never changes a check already made.
 */
data class QualityTemplate(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val name: String,
    val kind: QualityKind = QualityKind.CHECKLIST,
    val description: String? = null,
    val items: List<TemplateItem> = emptyList(),
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** A point of a check; [issueId] is the non-conformity raised from it, once there is one. */
data class CheckItem(
    val id: String,
    val text: String,
    val requirePhoto: Boolean = false,
    val result: CheckResult = CheckResult.PENDING,
    val note: String? = null,
    val issueId: ObjectId? = null,
)

/** One point of a signed-off check that a correction changed; [from] equals [to] when only its note changed. */
data class ItemChange(val itemId: String, val text: String, val from: CheckResult, val to: CheckResult)

/** A signed-off check is only changed with a reason, and the reason stays with it: who, when, why and what changed. */
data class CheckCorrection(val at: Instant, val by: String, val reason: String, val changes: List<ItemChange>)

/**
 * An inspection of a project's work: the points of a template (or typed one by one), a result and a note for each,
 * photos of them, and the issue raised for each non-conformity. Once signed off it is locked: it can only be corrected
 * with a reason, and it can't be deleted.
 */
data class QualityCheck(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val number: String,
    val title: String,
    val kind: QualityKind = QualityKind.CHECKLIST,
    val templateId: ObjectId? = null,
    /** Where on the work it was done: a floor, a block, a room, as typed. */
    val location: String? = null,
    val phaseId: String? = null,
    val date: LocalDate,
    val inspectorId: ObjectId? = null,
    val items: List<CheckItem> = emptyList(),
    val notes: String? = null,
    val status: CheckStatus = CheckStatus.OPEN,
    val signedOffAt: Instant? = null,
    val signedOffBy: String? = null,
    val corrections: List<CheckCorrection> = emptyList(),
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val isOpen: Boolean get() = status == CheckStatus.OPEN

    fun count(result: CheckResult): Int = items.count { it.result == result }
}

/** Where a non-conformity came from: the point of the check it was raised from. */
data class CheckRef(val checkId: ObjectId, val itemId: String)
