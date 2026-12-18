package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.math.roundToLong

/** What a package is bought as: goods and materials, or work given to a subcontractor. */
enum class PackageKind { PURCHASE, SUBCONTRACT }

/**
 * One line of a package: what is to be bought and how much. [budgetUnitCents] is what the budget allows per unit
 * (when someone knows); [contractLineId] is the line of the project's contract it buys, which is how the share of the
 * contract the packages cover is told.
 */
data class PackageItem(
    val id: String,
    val description: String,
    val unit: String,
    val quantity: Double,
    val budgetUnitCents: Long? = null,
    val contractLineId: String? = null,
) {
    val budgetCents: Long? get() = budgetUnitCents?.let { (quantity * it).roundToLong() }
}

/** Who supplies one item of a package: the price request whose offer won it. */
data class AwardChoice(val itemId: String, val requestId: ObjectId)

/** An award waits for an admin while it is above the company's approval limit, and is done once it is approved. */
enum class AwardStatus { PROPOSED, APPROVED }

/**
 * The decision of who supplies a package, item by item. [acknowledged] are the suppliers with a paper that had ended
 * that the person awarded to anyway; it stays written down. [decidedBy] is the admin who approved it, or the person
 * who awarded it when it needed nobody.
 */
data class PackageAward(
    val status: AwardStatus,
    val choices: List<AwardChoice>,
    val totalCents: Long,
    val proposedBy: String,
    val proposedAt: Instant,
    val note: String? = null,
    val acknowledged: List<ObjectId> = emptyList(),
    val decidedBy: String? = null,
    val decidedAt: Instant? = null,
)

/** An award an admin sent back, kept on the package (with why) until the next award is made. */
data class AwardRejection(val by: String, val at: Instant, val reason: String?, val proposedBy: String, val totalCents: Long)

/**
 * How far the hourly watch told the team about the deadline of a package's award: [key] is the day it was due (the
 * plan moves it) or `started` when the work began without an award, [level] is 1 (close) or 2 (passed).
 */
data class DeadlineAlert(val key: String, val level: Int)

/** Where a package stands, told from its requests, its award and its orders; none of it is stored. */
enum class PackageStatus { TO_CONSULT, CONSULTING, OFFERS_IN, IN_APPROVAL, AWARDED, CLOSED }

/**
 * A group of things a project buys together (a chapter of the budget): the lines to buy, the suppliers asked for a
 * price, and, in the end, who supplies each line. It is numbered per company (`PC-001`).
 */
data class PurchasePackage(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val number: String,
    val name: String,
    val kind: PackageKind = PackageKind.PURCHASE,
    val needBy: LocalDate? = null,
    val notes: String? = null,
    val items: List<PackageItem> = emptyList(),
    val award: PackageAward? = null,
    val rejection: AwardRejection? = null,
    /** The plan activity this package supplies (by id): the plan says by which day it has to be awarded ([ProcurementRules.awardDeadline]). */
    val activityId: String? = null,
    /** What the hourly watch last told the team about that deadline, so each step is said once. */
    val deadlineAlert: DeadlineAlert? = null,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val budgetCents: Long get() = items.sumOf { it.budgetCents ?: 0L }
}

enum class RequestStatus { SENT, RECEIVED, DECLINED }

/** Who typed an offer in: the team (it came by email or phone) or the supplier from their own link. */
enum class OfferVia { TEAM, SUPPLIER_LINK }

/** What a supplier asks per unit of one item. An item the offer has no line for is one the supplier did not price. */
data class OfferLine(val itemId: String, val unitPriceCents: Long)

/** What a supplier proposes for a package: prices, when it can deliver, how long it holds, and what is left out. */
data class Offer(
    val lines: List<OfferLine>,
    val leadTimeDays: Int? = null,
    val validUntil: LocalDate? = null,
    val exclusions: String? = null,
    val notes: String? = null,
    val receivedAt: Instant,
    val receivedBy: String,
    val via: OfferVia = OfferVia.TEAM,
    val proof: LinkProof? = null,
)

/** A supplier asked for a price on a package, and what they answered. One per supplier and package. */
data class PriceRequest(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val packageId: ObjectId,
    val supplierId: ObjectId,
    val status: RequestStatus = RequestStatus.SENT,
    val replyBy: LocalDate? = null,
    val offer: Offer? = null,
    val declinedNote: String? = null,
    /** Who said no and how: the team for the supplier, or the supplier from their link with where it came from. */
    val declinedBy: String? = null,
    val declinedVia: OfferVia = OfferVia.TEAM,
    val declinedProof: LinkProof? = null,
    val sentBy: String,
    val sentAt: Instant,
    val updatedAt: Instant,
)

/** Where an order stands before its goods arrive; the team moves it by hand. */
enum class OrderStage { ORDERED, DRAWINGS, MEASURES_CHECK, MANUFACTURING, DISPATCHED }

enum class OrderStatus { OPEN, CLOSED, CANCELLED }

/** One line of an order: [itemId] is the package item it buys, copied with its words so the order reads on its own. */
data class OrderLine(
    val id: String,
    val itemId: String,
    val description: String,
    val unit: String,
    val quantity: Double,
    val unitPriceCents: Long,
) {
    val totalCents: Long get() = (quantity * unitPriceCents).roundToLong()
}

data class DeliveryLine(val lineId: String, val quantity: Double)

/** Goods that arrived, in whole or in part: the day, the delivery note's number and what came of each line. */
data class Delivery(
    val id: String,
    val date: LocalDate,
    val reference: String?,
    val lines: List<DeliveryLine>,
    val notes: String?,
    val by: String,
    val at: Instant,
)

/** An invoice the supplier sent for an order, set against what was ordered and what arrived. */
data class OrderInvoice(
    val id: String,
    val number: String,
    val date: LocalDate,
    val amountCents: Long,
    val notes: String?,
    val by: String,
    val at: Instant,
)

/**
 * What a project asked a supplier to deliver: the lines of the package they won, at the prices they offered. It is
 * numbered per company (`EC-001`). Deliveries and invoices are recorded on it; [installedOn] is the day the goods were
 * put to use, which closes the loop the way the plan sees it.
 */
data class PurchaseOrder(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val packageId: ObjectId,
    val number: String,
    val supplierId: ObjectId,
    val kind: PackageKind = PackageKind.PURCHASE,
    val lines: List<OrderLine>,
    val notes: String? = null,
    val expectedOn: LocalDate? = null,
    val stage: OrderStage = OrderStage.ORDERED,
    val status: OrderStatus = OrderStatus.OPEN,
    val installedOn: LocalDate? = null,
    val deliveries: List<Delivery> = emptyList(),
    val invoices: List<OrderInvoice> = emptyList(),
    /** The expected day the hourly watch last told the team this order was late for; a new expected day starts it over. */
    val lateAlertedFor: LocalDate? = null,
    val issuedBy: String,
    val issuedAt: Instant,
    val closedAt: Instant? = null,
    val cancelledAt: Instant? = null,
    val updatedAt: Instant,
) {
    val totalCents: Long get() = lines.sumOf { it.totalCents }
    val isOpen: Boolean get() = status == OrderStatus.OPEN

    /** How much of [lineId] has arrived, over every delivery. */
    fun delivered(lineId: String): Double = deliveries.sumOf { d -> d.lines.filter { it.lineId == lineId }.sumOf { it.quantity } }

    /** What has arrived, at the order's prices. */
    val deliveredCents: Long get() = lines.sumOf { (delivered(it.id) * it.unitPriceCents).roundToLong() }
    val invoicedCents: Long get() = invoices.sumOf { it.amountCents }
}

/** The company's rules for buying: above [approvalLimitCents] an award waits for an admin; an expired paper can block one. */
data class ProcurementSettings(
    val tenantId: ObjectId,
    val approvalLimitCents: Long? = null,
    val blockExpiredDocuments: Boolean = false,
    val updatedAt: Instant? = null,
    val updatedBy: String? = null,
)
