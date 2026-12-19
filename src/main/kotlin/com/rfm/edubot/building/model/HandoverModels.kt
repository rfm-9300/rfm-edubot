package com.rfm.edubot.building.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.bson.types.ObjectId

/**
 * What the client takes the work over as. A [PROVISIONAL] handover starts the warranty and may leave reservations and
 * pending items; a [DEFINITIVE] one closes the works, usually after the warranty period or once the reservations are
 * cleared.
 */
enum class HandoverKind { PROVISIONAL, DEFINITIVE }

/** A drawn signature: a PNG as it came off the signing canvas. */
class SignatureImage(val png: ByteArray) {
    override fun equals(other: Any?) = other is SignatureImage && png.contentEquals(other.png)

    override fun hashCode() = png.contentHashCode()
}

/** One of the project's issues that was still not closed when the handover was signed: a pending item the client agreed to. */
data class HandoverOpenItem(
    val number: String,
    val title: String,
    val location: String?,
    val priority: IssuePriority,
    val critical: Boolean,
    val dueDate: LocalDate?,
    val status: IssueStatus,
)

/** An administrator's decision to hand the work over with critical items still open, and the [count] they left open. */
data class CriticalOverride(val by: String, val reason: String, val count: Int)

/**
 * How a handover was signed on the screen: who signed for each side, the drawn signatures, when, by whom the session
 * was run, and where it came from ([proof]: the connection's address and the browser). It is not a qualified digital
 * signature. [openItems] is the pending list the client agreed to, as it stood at that moment (cut short when it is
 * long: [openTotal] is how many there were); [override] says why critical items were left open, when they were.
 */
data class HandoverSignature(
    val at: Instant,
    val clientName: String,
    val clientImage: SignatureImage,
    val companyName: String,
    val companyImage: SignatureImage?,
    val by: String,
    val proof: LinkProof?,
    val openItems: List<HandoverOpenItem>,
    val openTotal: Int,
    val override: CriticalOverride?,
)

/**
 * The record of handing a project's work to the client (the *auto de receção*): what is reserved, which pending
 * items stay open, which keys and documents were delivered and how long the warranty runs. It is a draft the team
 * edits until it is signed on the screen; a signed handover never changes again.
 */
data class Handover(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    /** Per company: `AR-001`. */
    val number: String,
    val kind: HandoverKind,
    /** The company's day of the handover. */
    val date: LocalDate,
    val clientRepName: String? = null,
    val clientRepRole: String? = null,
    val companyRepName: String? = null,
    /** What the client reserves the right to claim, one line each. */
    val reservations: List<String> = emptyList(),
    /** The keys and documents handed over, one line each. */
    val delivered: List<String> = emptyList(),
    val warrantyMonths: Int? = null,
    val notes: String? = null,
    val signature: HandoverSignature? = null,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val isSigned: Boolean get() = signature != null

    /** The last day of the warranty: [warrantyMonths] after the handover day. */
    val warrantyEnds: LocalDate? get() = warrantyMonths?.takeIf { it > 0 }?.let { date.plus(it, DateTimeUnit.MONTH) }
}

/** What a paper of the final dossier is, in the order the dossier lists them. */
enum class DossierCategory { AS_BUILT, TESTS, CERTIFICATES, DATASHEETS, DECLARATIONS, MANUALS, WARRANTIES, PHOTOS, OTHER }

/**
 * One paper the final dossier of a project must hold (as-built drawings, test reports, certificates, datasheets,
 * manuals, warranties…). It is [isReceived] once the team has it, with or without the file itself kept here; an
 * item that is not [required] is listed but does not count as missing.
 */
data class DossierItem(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val title: String,
    val category: DossierCategory = DossierCategory.OTHER,
    val required: Boolean = true,
    /** Who is to supply it, when it is one of the company's suppliers. */
    val supplierId: ObjectId? = null,
    /** The day the team received it; none while it is missing. */
    val receivedOn: LocalDate? = null,
    val file: DocumentFile? = null,
    val notes: String? = null,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val isReceived: Boolean get() = receivedOn != null
}
