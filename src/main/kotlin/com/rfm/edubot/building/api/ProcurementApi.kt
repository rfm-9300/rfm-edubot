package com.rfm.edubot.building.api

import com.rfm.edubot.building.AskDraft
import com.rfm.edubot.building.AwardChoiceDraft
import com.rfm.edubot.building.AwardTiming
import com.rfm.edubot.building.AwardDraft
import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.DeclineDraft
import com.rfm.edubot.building.DeliveryDraft
import com.rfm.edubot.building.DeliveryLineDraft
import com.rfm.edubot.building.FromContractDraft
import com.rfm.edubot.building.InvoiceDraft
import com.rfm.edubot.building.OfferDraft
import com.rfm.edubot.building.OfferLineDraft
import com.rfm.edubot.building.OrderDraft
import com.rfm.edubot.building.PackageDraft
import com.rfm.edubot.building.PackageItemDraft
import com.rfm.edubot.building.ProcurementRules
import com.rfm.edubot.building.ProcurementSettingsDraft
import com.rfm.edubot.building.RejectDraft
import com.rfm.edubot.building.ScheduledActivity
import com.rfm.edubot.building.plannedActivities
import com.rfm.edubot.building.model.OfferVia
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PackageStatus
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.ProcurementSettings
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.RequestStatus
import com.rfm.edubot.building.model.SupplierDocumentState
import com.rfm.edubot.crm.model.Supplier
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Purchasing over HTTP. On an edit an omitted field keeps what is stored and an empty string clears it. Money is in cents.

@Serializable
internal data class PackageItemRequest(
    val id: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val quantity: Double? = null,
    val budgetUnitEur: Double? = null,
) {
    fun toDraft() = PackageItemDraft(id, description, unit, quantity, budgetUnitEur)
}

@Serializable
internal data class PackageRequest(
    val name: String? = null,
    val kind: String? = null,
    val needBy: String? = null,
    val notes: String? = null,
    val items: List<PackageItemRequest>? = null,
    /** The plan activity the package supplies; empty takes the link away. */
    val activityId: String? = null,
) {
    fun toDraft() = PackageDraft(name, kind, needBy, notes, items?.map { it.toDraft() }, activityId)
}

@Serializable
internal data class FromContractRequest(val lineIds: List<String>? = null, val name: String? = null, val kind: String? = null) {
    fun toDraft() = FromContractDraft(lineIds, name, kind)
}

@Serializable
internal data class AskRequest(val supplierIds: List<String>? = null, val replyBy: String? = null) {
    fun toDraft() = AskDraft(supplierIds, replyBy)
}

@Serializable
internal data class OfferLineRequest(val itemId: String? = null, val unitPriceEur: Double? = null)

@Serializable
internal data class OfferRequest(
    val lines: List<OfferLineRequest>? = null,
    val leadTimeDays: Int? = null,
    val validUntil: String? = null,
    val exclusions: String? = null,
    val notes: String? = null,
) {
    fun toDraft() = OfferDraft(lines?.map { OfferLineDraft(it.itemId, it.unitPriceEur) }, leadTimeDays, validUntil, exclusions, notes)
}

@Serializable
internal data class DeclineRequest(val note: String? = null) {
    fun toDraft() = DeclineDraft(note)
}

/** A supplier's offer typed in their own link: the offer, and the name of the person who sends it. */
@Serializable
internal data class SupplierOfferRequest(
    val name: String = "",
    val lines: List<OfferLineRequest>? = null,
    val leadTimeDays: Int? = null,
    val validUntil: String? = null,
    val exclusions: String? = null,
    val notes: String? = null,
) {
    fun toDraft() = OfferDraft(lines?.map { OfferLineDraft(it.itemId, it.unitPriceEur) }, leadTimeDays, validUntil, exclusions, notes)
}

@Serializable
internal data class SupplierDeclineRequest(val name: String = "", val note: String? = null) {
    fun toDraft() = DeclineDraft(note)
}

@Serializable
internal data class AwardChoiceRequest(val itemId: String? = null, val requestId: String? = null)

@Serializable
internal data class AwardRequest(val choices: List<AwardChoiceRequest>? = null, val note: String? = null, val acknowledgeExpired: Boolean? = null) {
    fun toDraft() = AwardDraft(choices?.map { AwardChoiceDraft(it.itemId, it.requestId) }, note, acknowledgeExpired)
}

@Serializable
internal data class RejectRequest(val reason: String? = null) {
    fun toDraft() = RejectDraft(reason)
}

@Serializable
internal data class OrderRequest(
    val stage: String? = null,
    val expectedOn: String? = null,
    val notes: String? = null,
    val installedOn: String? = null,
) {
    fun toDraft() = OrderDraft(stage, expectedOn, notes, installedOn)
}

@Serializable
internal data class DeliveryLineRequest(val lineId: String? = null, val quantity: Double? = null)

@Serializable
internal data class DeliveryRequest(
    val date: String? = null,
    val reference: String? = null,
    val lines: List<DeliveryLineRequest>? = null,
    val notes: String? = null,
) {
    fun toDraft() = DeliveryDraft(date, reference, lines?.map { DeliveryLineDraft(it.lineId, it.quantity) }, notes)
}

@Serializable
internal data class InvoiceRequest(
    val number: String? = null,
    val date: String? = null,
    val amountEur: Double? = null,
    val notes: String? = null,
) {
    fun toDraft() = InvoiceDraft(number, date, amountEur, notes)
}

@Serializable
internal data class ProcurementSettingsRequest(val approvalLimitEur: Double? = null, val blockExpiredDocuments: Boolean? = null) {
    fun toDraft() = ProcurementSettingsDraft(approvalLimitEur, blockExpiredDocuments)
}

// ── What the dashboard reads ─────────────────────────────────────────────────────────────────────

@Serializable
internal data class PackageItemDto(
    val id: String,
    val description: String,
    val unit: String,
    val quantity: Double,
    val budgetUnitCents: Long?,
    val budgetCents: Long?,
    val contractLineId: String?,
)

@Serializable
internal data class OfferLineDto(val itemId: String, val unitPriceCents: Long)

@Serializable
internal data class OfferDto(
    val lines: List<OfferLineDto>,
    /** What the lines it priced come to at the package's quantities. */
    val totalCents: Long,
    val priced: Int,
    /** Whether it priced every line of the package, which is what can be set against another offer as a whole. */
    val complete: Boolean,
    val leadTimeDays: Int?,
    val validUntil: String?,
    val exclusions: String?,
    val notes: String?,
    val receivedAt: String,
    val receivedBy: String,
    val via: String,
    /** Where an offer typed from the supplier's link came from: the address and the browser. The team sees it; the supplier never gets it back. */
    val ip: String? = null,
    val device: String? = null,
)

@Serializable
internal data class PriceRequestDto(
    val id: String,
    val supplierId: String,
    val supplierName: String,
    val supplierArchived: Boolean,
    val status: String,
    val replyBy: String?,
    /** Still unanswered after the day the supplier was asked to answer by. */
    val overdue: Boolean,
    val sentBy: String,
    val sentAt: String,
    val offer: OfferDto?,
    val declinedNote: String?,
    val declinedBy: String? = null,
    val declinedVia: String? = null,
    val declinedIp: String? = null,
    val declinedDevice: String? = null,
    /** The supplier's own link, when they have one, and their phone: what the team needs to send them the request. */
    val supplierLinkToken: String? = null,
    val supplierPhone: String? = null,
    /** Papers of the supplier past their last day, and ending soon: what an award should know. */
    val expiredDocuments: Int,
    val expiringDocuments: Int,
)

/**
 * What a supplier's own link shows of a price request: what is asked of them and what they answered. Never what the
 * company expects to pay, what the others offered, the team's notes or how the package is decided.
 */
@Serializable
internal data class SupplierRequestDto(
    val id: String,
    val packageNumber: String,
    val packageName: String,
    val kind: String,
    val projectNumber: String,
    val projectName: String,
    val address: String?,
    val needBy: String?,
    val replyBy: String?,
    /** Still unanswered after the day they were asked to answer by. */
    val overdue: Boolean,
    /** `SENT` (waiting for them), `RECEIVED` (they answered) or `DECLINED`. */
    val status: String,
    /** Whether they can still answer, or change their answer: the company hasn't started to decide the package. */
    val open: Boolean,
    val items: List<SupplierRequestItemDto>,
    val offer: SupplierOfferDto?,
    val declinedNote: String?,
)

@Serializable
internal data class SupplierRequestItemDto(val id: String, val description: String, val unit: String, val quantity: Double)

/** The supplier's own offer, as they sent it. */
@Serializable
internal data class SupplierOfferDto(
    val lines: List<OfferLineDto>,
    val totalCents: Long,
    val priced: Int,
    val leadTimeDays: Int?,
    val validUntil: String?,
    val exclusions: String?,
    val notes: String?,
    val receivedAt: String,
    val receivedBy: String?,
)

@Serializable
internal data class AwardChoiceDto(val itemId: String, val requestId: String)

@Serializable
internal data class AwardDto(
    val status: String,
    val choices: List<AwardChoiceDto>,
    val totalCents: Long,
    val proposedBy: String,
    val proposedAt: String,
    val note: String?,
    /** The suppliers with an expired paper that the person awarded to anyway. */
    val acknowledged: List<String>,
    val decidedBy: String?,
    val decidedAt: String?,
)

@Serializable
internal data class RejectionDto(val by: String, val at: String, val reason: String?, val proposedBy: String, val totalCents: Long)

@Serializable
internal data class ProcurementSettingsDto(
    val approvalLimitCents: Long?,
    val blockExpiredDocuments: Boolean,
    val updatedBy: String?,
    val updatedAt: String?,
)

@Serializable
internal data class PackageRowDto(
    val id: String,
    val number: String,
    val name: String,
    val kind: String,
    val status: String,
    val items: Int,
    val budgetCents: Long,
    val needBy: String?,
    val asked: Int,
    val offers: Int,
    val awardCents: Long?,
    val awardStatus: String?,
    val orders: Int,
    /** The plan activity it supplies ("3.2 · Partitions"), and where it stands against the plan: see [PackageDto.awardTiming]. */
    val activity: String?,
    val awardBy: String?,
    val awardDays: Int?,
    val awardTiming: String?,
)

@Serializable
internal data class OrderRowDto(
    val id: String,
    val number: String,
    val packageId: String,
    val packageNumber: String,
    val packageName: String,
    val supplierId: String,
    val supplierName: String,
    val kind: String,
    /** One word for where it is: `CANCELLED`, `CLOSED`, `INSTALLED`, `DELIVERED`, `PART_DELIVERED`, or the stage it is at. */
    val state: String,
    val status: String,
    val totalCents: Long,
    val deliveredCents: Long,
    val invoicedCents: Long,
    /** What doesn't agree between what was ordered, delivered and invoiced (`invoice_over_delivered`, `invoice_over_order`, `to_invoice`), or `matched`. */
    val flags: List<String>,
    val expectedOn: String?,
    val late: Boolean,
    val installedOn: String?,
    val issuedAt: String,
)

@Serializable
internal data class PackageDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val name: String,
    val kind: String,
    val status: String,
    val needBy: String?,
    val notes: String?,
    /** The plan activity it supplies, when it supplies one the plan still has. */
    val activityId: String?,
    val activityCode: String?,
    val activityName: String?,
    /** The day the plan says its award is due, the days left (negative once past) and `DONE`, `OK`, `NEAR`, `OVERDUE` or `NO_DATE`. */
    val awardBy: String?,
    val awardDays: Int?,
    val awardTiming: String?,
    val items: List<PackageItemDto>,
    val budgetCents: Long,
    val requests: List<PriceRequestDto>,
    /** For each line, the request whose offer prices it lowest (of two the same, the one answered first). */
    val cheapest: Map<String, String>,
    val award: AwardDto?,
    val rejection: RejectionDto?,
    val orders: List<OrderRowDto>,
    val settings: ProcurementSettingsDto,
    /** How many offers it takes to compare; fewer is allowed, and said. */
    val recommendedOffers: Int,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
internal data class OrderLineDto(
    val id: String,
    val itemId: String,
    val description: String,
    val unit: String,
    val quantity: Double,
    val unitPriceCents: Long,
    val totalCents: Long,
    val delivered: Double,
    val pending: Double,
)

@Serializable
internal data class DeliveryLineDto(val lineId: String, val quantity: Double)

@Serializable
internal data class DeliveryDto(
    val id: String,
    val date: String,
    val reference: String?,
    val lines: List<DeliveryLineDto>,
    val notes: String?,
    val by: String,
    val at: String,
)

@Serializable
internal data class InvoiceDto(
    val id: String,
    val number: String,
    val date: String,
    val amountCents: Long,
    val notes: String?,
    val by: String,
    val at: String,
)

@Serializable
internal data class OrderDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val packageId: String,
    val packageNumber: String,
    val packageName: String,
    val supplierId: String,
    val supplierName: String,
    val supplierPhone: String?,
    val kind: String,
    val state: String,
    val stage: String,
    val status: String,
    /** `NONE`, `PARTIAL` or `FULL`: how much of what was ordered has arrived. */
    val delivery: String,
    val notes: String?,
    val expectedOn: String?,
    val late: Boolean,
    val installedOn: String?,
    val lines: List<OrderLineDto>,
    val deliveries: List<DeliveryDto>,
    val invoices: List<InvoiceDto>,
    val orderedCents: Long,
    val deliveredCents: Long,
    val invoicedCents: Long,
    val flags: List<String>,
    val issuedBy: String,
    val issuedAt: String,
    val closedAt: String?,
    val cancelledAt: String?,
    val updatedAt: String,
)

/** A line of the project's contract no package buys yet. */
@Serializable
internal data class UncoveredLineDto(val id: String, val description: String, val unit: String, val quantity: Double, val totalCents: Long)

/** How much of the contract the packages buy: by value, so a small line weighs what it is worth. */
@Serializable
internal data class CoverageDto(
    val contractCents: Long,
    val coveredCents: Long,
    val pct: Double,
    val lines: Int,
    val coveredLines: Int,
    val uncovered: List<UncoveredLineDto>,
)

@Serializable
internal data class PurchasingTotalsDto(
    val packages: Int,
    /** Packages with no award yet. */
    val toAward: Int,
    /** Packages with an award waiting for an admin. */
    val inApproval: Int,
    val openOrders: Int,
    val lateOrders: Int,
    /** What the orders that count (not cancelled) come to, what arrived of it, and what suppliers invoiced for it. */
    val orderedCents: Long,
    val deliveredCents: Long,
    val invoicedCents: Long,
    /** Packages with no approved award that the plan says are close to the day it is due, or past it. */
    val deadlines: Int,
)

/** One activity of the project's plan, for choosing which one a package supplies. */
@Serializable
internal data class PlanActivityDto(
    val id: String,
    val code: String,
    val name: String,
    val state: String,
    /** The day a purchase for it has to be awarded by, and the days from today to it (negative once past); null for an activity without a lead time or already begun. */
    val awardBy: String?,
    val awardDays: Int?,
    val leadDays: Int?,
)

/** A project's Purchasing tab. */
@Serializable
internal data class PurchasingDto(
    val packages: List<PackageRowDto>,
    val orders: List<OrderRowDto>,
    val coverage: CoverageDto,
    val totals: PurchasingTotalsDto,
    val settings: ProcurementSettingsDto,
    /** The activities of the project's plan, in its order. */
    val activities: List<PlanActivityDto>,
    /** Whether the person asking can approve or send back an award, and change the company's rules for buying. */
    val admin: Boolean,
)

internal fun ProcurementSettings.dto() = ProcurementSettingsDto(approvalLimitCents, blockExpiredDocuments, updatedBy, updatedAt?.toString())

private fun PurchasePackage.row(requests: List<PriceRequest>, orders: List<PurchaseOrder>, activity: ScheduledActivity?, today: LocalDate): PackageRowDto {
    val deadline = ProcurementRules.awardDeadline(this, activity, today)
    return PackageRowDto(
        id = id.toHexString(),
        number = number,
        name = name,
        kind = kind.name,
        status = ProcurementRules.status(this, requests, orders).name,
        items = items.size,
        budgetCents = budgetCents,
        needBy = needBy?.toString(),
        asked = requests.size,
        offers = requests.count { it.status == RequestStatus.RECEIVED },
        awardCents = award?.totalCents,
        awardStatus = award?.status?.name,
        orders = orders.count { it.status != OrderStatus.CANCELLED },
        activity = activity?.let { "${it.activity.code} · ${it.activity.name}" },
        awardBy = deadline?.awardBy?.toString(),
        awardDays = deadline?.daysLeft,
        awardTiming = deadline?.timing?.name,
    )
}

private fun PurchaseOrder.row(pack: PurchasePackage, supplier: Supplier?, today: LocalDate): OrderRowDto {
    val match = ProcurementRules.match(this)
    return OrderRowDto(
        id = id.toHexString(),
        number = number,
        packageId = pack.id.toHexString(),
        packageNumber = pack.number,
        packageName = pack.name,
        supplierId = supplierId.toHexString(),
        supplierName = supplier?.name.orEmpty(),
        kind = kind.name,
        state = ProcurementRules.state(this),
        status = status.name,
        totalCents = match.orderedCents,
        deliveredCents = match.deliveredCents,
        invoicedCents = match.invoicedCents,
        flags = match.flags,
        expectedOn = expectedOn?.toString(),
        late = ProcurementRules.isLate(this, today),
        installedOn = installedOn?.toString(),
        issuedAt = issuedAt.toString(),
    )
}

private fun coverage(project: Project, packages: List<PurchasePackage>): CoverageDto {
    val covered = packages.flatMap { pack -> pack.items.mapNotNull { it.contractLineId } }.toSet()
    val contract = project.contract
    val coveredCents = contract.filter { it.id in covered }.sumOf { it.totalCents }
    val total = project.contractCents
    return CoverageDto(
        contractCents = total,
        coveredCents = coveredCents,
        pct = if (total > 0) coveredCents.toDouble() / total * 100 else 0.0,
        lines = contract.size,
        coveredLines = contract.count { it.id in covered },
        uncovered = contract.filter { it.id !in covered }.map { UncoveredLineDto(it.id, it.description, it.unit, it.quantity, it.totalCents) },
    )
}

/** [projectId]'s packages and orders with the figures of its Purchasing tab; null when there is no such project. */
internal suspend fun BuildingRecords.purchasing(projectId: ObjectId, today: LocalDate, admin: Boolean): PurchasingDto? {
    val project = projects.findById(projectId) ?: return null
    val packs = purchasePackages.forProject(projectId)
    val requests = priceRequests.forPackages(packs.map { it.id }).groupBy { it.packageId }
    val orders = purchaseOrders.forProject(projectId)
    val ordersByPack = orders.groupBy { it.packageId }
    val vendors = suppliers.findByIds(orders.map { it.supplierId })
    val packsById = packs.associateBy { it.id }
    val plan = plannedActivities(project, today)
    val planById = plan.associateBy { it.activity.id }
    val rows = packs.map { it.row(requests[it.id].orEmpty(), ordersByPack[it.id].orEmpty(), planById[it.activityId], today) }
    val live = orders.filter { it.status != OrderStatus.CANCELLED }
    val totals = PurchasingTotalsDto(
        packages = packs.size,
        toAward = rows.count { it.status == PackageStatus.TO_CONSULT.name || it.status == PackageStatus.CONSULTING.name || it.status == PackageStatus.OFFERS_IN.name },
        inApproval = rows.count { it.status == PackageStatus.IN_APPROVAL.name },
        openOrders = orders.count { it.isOpen },
        lateOrders = orders.count { ProcurementRules.isLate(it, today) },
        orderedCents = live.sumOf { it.totalCents },
        deliveredCents = live.sumOf { it.deliveredCents },
        invoicedCents = live.sumOf { it.invoicedCents },
        deadlines = rows.count { it.awardTiming == AwardTiming.NEAR.name || it.awardTiming == AwardTiming.OVERDUE.name },
    )
    return PurchasingDto(
        packages = rows,
        orders = orders.mapNotNull { order -> packsById[order.packageId]?.let { order.row(it, vendors[order.supplierId], today) } },
        coverage = coverage(project, packs),
        totals = totals,
        settings = procurementSettings.get().dto(),
        activities = plan.map {
            PlanActivityDto(it.activity.id, it.activity.code, it.activity.name, it.state.name, it.awardBy?.toString(), it.awardBy?.let { day -> today.daysUntil(day) }, it.activity.leadDays)
        },
        admin = admin,
    )
}

/**
 * The price requests [supplier]'s link shows: those still being decided, and those of a package since decided that
 * were answered or changed after [since], as they left them. The waiting ones come first.
 */
internal suspend fun BuildingRecords.supplierRequestsDto(supplier: Supplier, today: LocalDate, since: Instant): List<SupplierRequestDto> {
    val requests = priceRequests.forSupplier(supplier.id)
    if (requests.isEmpty()) return emptyList()
    val packs = purchasePackages.byIds(requests.map { it.packageId })
    val projectsById = projects.byIds(requests.map { it.projectId }).associateBy { it.id }
    return requests.mapNotNull { request ->
        val pack = packs[request.packageId] ?: return@mapNotNull null
        val project = projectsById[request.projectId] ?: return@mapNotNull null
        val open = pack.award == null
        if (!open && request.updatedAt < since) return@mapNotNull null
        SupplierRequestDto(
            id = request.id.toHexString(),
            packageNumber = pack.number,
            packageName = pack.name,
            kind = pack.kind.name,
            projectNumber = project.number,
            projectName = project.name,
            address = project.address,
            needBy = pack.needBy?.toString(),
            replyBy = request.replyBy?.toString(),
            overdue = request.status == RequestStatus.SENT && open && request.replyBy?.let { it < today } == true,
            status = request.status.name,
            open = open,
            items = pack.items.map { SupplierRequestItemDto(it.id, it.description, it.unit, it.quantity) },
            offer = request.offer?.let { offer ->
                val totals = ProcurementRules.totals(pack, offer)
                SupplierOfferDto(
                    lines = offer.lines.map { OfferLineDto(it.itemId, it.unitPriceCents) },
                    totalCents = totals.totalCents,
                    priced = totals.priced,
                    leadTimeDays = offer.leadTimeDays,
                    validUntil = offer.validUntil?.toString(),
                    exclusions = offer.exclusions,
                    notes = offer.notes,
                    receivedAt = offer.receivedAt.toString(),
                    // The team's stamp is the staff member's e-mail address: only a name the supplier typed is theirs to see.
                    receivedBy = offer.receivedBy.takeIf { offer.via == OfferVia.SUPPLIER_LINK },
                )
            },
            declinedNote = request.declinedNote,
        )
    }.sortedWith(compareBy<SupplierRequestDto> { if (it.open && it.status == RequestStatus.SENT.name) 0 else 1 })
}

internal suspend fun BuildingRecords.packageDto(pack: PurchasePackage, today: LocalDate): PackageDto {
    val project = projects.findById(pack.projectId)
    val requests = priceRequests.forPackage(pack.id)
    val orders = purchaseOrders.forPackage(pack.id)
    val vendors = suppliers.findByIds(requests.map { it.supplierId } + orders.map { it.supplierId })
    val links = supplierLinks.forSuppliers(requests.map { it.supplierId })
    val papers = requests.map { it.supplierId }.distinct().associateWith { supplierDocuments.forSupplier(it).map { doc -> doc.state(today) } }
    val cheapest = pack.items.mapNotNull { item -> ProcurementRules.cheapest(requests, item.id)?.let { item.id to it.toHexString() } }.toMap()
    val activity = pack.activityId?.let { id -> project?.let { plannedActivities(it, today) }?.firstOrNull { it.activity.id == id } }
    val deadline = ProcurementRules.awardDeadline(pack, activity, today)
    return PackageDto(
        id = pack.id.toHexString(),
        number = pack.number,
        projectId = pack.projectId.toHexString(),
        projectNumber = project?.number.orEmpty(),
        projectName = project?.name.orEmpty(),
        name = pack.name,
        kind = pack.kind.name,
        status = ProcurementRules.status(pack, requests, orders).name,
        needBy = pack.needBy?.toString(),
        notes = pack.notes,
        activityId = pack.activityId.takeIf { activity != null },
        activityCode = activity?.activity?.code,
        activityName = activity?.activity?.name,
        awardBy = deadline?.awardBy?.toString(),
        awardDays = deadline?.daysLeft,
        awardTiming = deadline?.timing?.name,
        items = pack.items.map { PackageItemDto(it.id, it.description, it.unit, it.quantity, it.budgetUnitCents, it.budgetCents, it.contractLineId) },
        budgetCents = pack.budgetCents,
        requests = requests.map { request ->
            val vendor = vendors[request.supplierId]
            val states = papers[request.supplierId].orEmpty()
            PriceRequestDto(
                id = request.id.toHexString(),
                supplierId = request.supplierId.toHexString(),
                supplierName = vendor?.name.orEmpty(),
                supplierArchived = vendor?.archivedAt != null,
                status = request.status.name,
                replyBy = request.replyBy?.toString(),
                overdue = request.status == RequestStatus.SENT && request.replyBy?.let { it < today } == true,
                sentBy = request.sentBy,
                sentAt = request.sentAt.toString(),
                offer = request.offer?.let { offer ->
                    val totals = ProcurementRules.totals(pack, offer)
                    OfferDto(
                        lines = offer.lines.map { OfferLineDto(it.itemId, it.unitPriceCents) },
                        totalCents = totals.totalCents,
                        priced = totals.priced,
                        complete = totals.complete,
                        leadTimeDays = offer.leadTimeDays,
                        validUntil = offer.validUntil?.toString(),
                        exclusions = offer.exclusions,
                        notes = offer.notes,
                        receivedAt = offer.receivedAt.toString(),
                        receivedBy = offer.receivedBy,
                        via = offer.via.name,
                        ip = offer.proof?.ip,
                        device = offer.proof?.userAgent,
                    )
                },
                declinedNote = request.declinedNote,
                declinedBy = request.declinedBy,
                declinedVia = request.declinedBy?.let { request.declinedVia.name },
                declinedIp = request.declinedProof?.ip,
                declinedDevice = request.declinedProof?.userAgent,
                supplierLinkToken = links[request.supplierId]?.token,
                supplierPhone = vendor?.phone,
                expiredDocuments = states.count { it == SupplierDocumentState.EXPIRED },
                expiringDocuments = states.count { it == SupplierDocumentState.EXPIRING },
            )
        },
        cheapest = cheapest,
        award = pack.award?.let { award ->
            AwardDto(
                status = award.status.name,
                choices = award.choices.map { AwardChoiceDto(it.itemId, it.requestId.toHexString()) },
                totalCents = award.totalCents,
                proposedBy = award.proposedBy,
                proposedAt = award.proposedAt.toString(),
                note = award.note,
                acknowledged = award.acknowledged.mapNotNull { vendors[it]?.name },
                decidedBy = award.decidedBy,
                decidedAt = award.decidedAt?.toString(),
            )
        },
        rejection = pack.rejection?.let { RejectionDto(it.by, it.at.toString(), it.reason, it.proposedBy, it.totalCents) },
        orders = orders.map { it.row(pack, vendors[it.supplierId], today) },
        settings = procurementSettings.get().dto(),
        recommendedOffers = RECOMMENDED_OFFERS,
        createdBy = pack.createdBy,
        createdAt = pack.createdAt.toString(),
        updatedAt = pack.updatedAt.toString(),
    )
}

internal suspend fun BuildingRecords.orderDto(order: PurchaseOrder, today: LocalDate): OrderDto {
    val project = projects.findById(order.projectId)
    val pack = purchasePackages.findById(order.packageId)
    val vendor = suppliers.findById(order.supplierId)
    val match = ProcurementRules.match(order)
    return OrderDto(
        id = order.id.toHexString(),
        number = order.number,
        projectId = order.projectId.toHexString(),
        projectNumber = project?.number.orEmpty(),
        projectName = project?.name.orEmpty(),
        packageId = order.packageId.toHexString(),
        packageNumber = pack?.number.orEmpty(),
        packageName = pack?.name.orEmpty(),
        supplierId = order.supplierId.toHexString(),
        supplierName = vendor?.name.orEmpty(),
        supplierPhone = vendor?.phone,
        kind = order.kind.name,
        state = ProcurementRules.state(order),
        stage = order.stage.name,
        status = order.status.name,
        delivery = ProcurementRules.deliveryState(order).name,
        notes = order.notes,
        expectedOn = order.expectedOn?.toString(),
        late = ProcurementRules.isLate(order, today),
        installedOn = order.installedOn?.toString(),
        lines = order.lines.map {
            OrderLineDto(it.id, it.itemId, it.description, it.unit, it.quantity, it.unitPriceCents, it.totalCents, order.delivered(it.id), ProcurementRules.pending(order, it.id))
        },
        deliveries = order.deliveries.map { d -> DeliveryDto(d.id, d.date.toString(), d.reference, d.lines.map { DeliveryLineDto(it.lineId, it.quantity) }, d.notes, d.by, d.at.toString()) },
        invoices = order.invoices.map { InvoiceDto(it.id, it.number, it.date.toString(), it.amountCents, it.notes, it.by, it.at.toString()) },
        orderedCents = match.orderedCents,
        deliveredCents = match.deliveredCents,
        invoicedCents = match.invoicedCents,
        flags = match.flags,
        issuedBy = order.issuedBy,
        issuedAt = order.issuedAt.toString(),
        closedAt = order.closedAt?.toString(),
        cancelledAt = order.cancelledAt?.toString(),
        updatedAt = order.updatedAt.toString(),
    )
}

private const val RECOMMENDED_OFFERS = 3
