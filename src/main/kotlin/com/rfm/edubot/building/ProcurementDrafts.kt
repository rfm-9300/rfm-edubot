package com.rfm.edubot.building

import com.rfm.edubot.building.model.Delivery
import com.rfm.edubot.building.model.DeliveryLine
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.Offer
import com.rfm.edubot.building.model.OfferLine
import com.rfm.edubot.building.model.OfferVia
import com.rfm.edubot.building.model.OrderInvoice
import com.rfm.edubot.building.model.PackageItem
import com.rfm.edubot.building.model.PackageKind
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.OrderStage
import com.rfm.edubot.crm.eurToCents
import kotlinx.datetime.LocalDate
import kotlin.math.abs

// What staff type for purchasing. As elsewhere in Building, an omitted (null) field of an edit keeps what is stored and
// an empty string clears it; the service checks what needs a lookup (a supplier, an item of the package, a line of an order).

/** A line of a package as typed: [id] is the one the page was given, so editing the words keeps the line (and what it buys). */
data class PackageItemDraft(
    val id: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val quantity: Double? = null,
    /** What the budget allows per unit; empty or zero leaves it unknown. */
    val budgetUnitEur: Double? = null,
)

data class PackageDraft(
    val name: String? = null,
    val kind: String? = null,
    /** `yyyy-MM-dd`: when the goods are needed on site. */
    val needBy: String? = null,
    val notes: String? = null,
    val items: List<PackageItemDraft>? = null,
    /** The plan activity the package supplies; empty takes the link away, null leaves it. */
    val activityId: String? = null,
)

/** A package made of lines of the project's contract that no package has yet. */
data class FromContractDraft(
    val lineIds: List<String>? = null,
    val name: String? = null,
    val kind: String? = null,
)

data class AskDraft(
    val supplierIds: List<String>? = null,
    /** `yyyy-MM-dd`: the day the suppliers are asked to answer by. */
    val replyBy: String? = null,
)

data class OfferLineDraft(val itemId: String? = null, val unitPriceEur: Double? = null)

data class OfferDraft(
    val lines: List<OfferLineDraft>? = null,
    val leadTimeDays: Int? = null,
    val validUntil: String? = null,
    val exclusions: String? = null,
    val notes: String? = null,
)

data class DeclineDraft(val note: String? = null)

data class AwardChoiceDraft(val itemId: String? = null, val requestId: String? = null)

data class AwardDraft(
    val choices: List<AwardChoiceDraft>? = null,
    val note: String? = null,
    /** True when the person knows a supplier chosen has a paper that has ended, and awards anyway. */
    val acknowledgeExpired: Boolean? = null,
)

data class RejectDraft(val reason: String? = null)

data class OrderDraft(
    val stage: String? = null,
    val expectedOn: String? = null,
    val notes: String? = null,
    val installedOn: String? = null,
)

data class DeliveryLineDraft(val lineId: String? = null, val quantity: Double? = null)

data class DeliveryDraft(
    val date: String? = null,
    val reference: String? = null,
    val lines: List<DeliveryLineDraft>? = null,
    val notes: String? = null,
)

data class InvoiceDraft(
    val number: String? = null,
    val date: String? = null,
    val amountEur: Double? = null,
    val notes: String? = null,
)

/** Zero clears the limit, like the project's budget; null keeps either setting. */
data class ProcurementSettingsDraft(val approvalLimitEur: Double? = null, val blockExpiredDocuments: Boolean? = null)

internal object ProcurementLimits {
    const val PACKAGES = 500
    const val ITEMS = 300
    const val SUPPLIERS_PER_PACKAGE = 20
    const val DELIVERIES = 200
    const val INVOICES = 100
    const val LEAD_TIME_DAYS = 3650
    const val APPROVAL_LIMIT_EUR = 100_000_000.0
    const val ACTIVITY_ID = 64

    /** An invoice this close to what was delivered counts as matching it: invoices are rounded by hand. */
    const val MATCH_TOLERANCE_CENTS = 100L
}

private fun finite(value: Double) = value.isFinite()

/** The items typed for a package: a line keeps its id, and the contract line it buys, when it names one of [current]'s. */
internal fun packageItemsFrom(drafts: List<PackageItemDraft>, current: List<PackageItem>): Parsed<List<PackageItem>> {
    if (drafts.size > ProcurementLimits.ITEMS) return Parsed.Bad("too_many_items", "items")
    val known = current.associateBy { it.id }
    val used = mutableSetOf<String>()
    return Parsed.Good(
        drafts.map { draft ->
            val description = draft.description?.trim().orEmpty()
            val unit = draft.unit?.trim().orEmpty()
            val quantity = draft.quantity ?: 0.0
            when {
                description.isEmpty() -> return Parsed.Bad("item_description_required", "items")
                description.length > BuildingLimits.LINE_DESCRIPTION -> return Parsed.Bad("item_description_too_long", "items")
                unit.length > BuildingLimits.UNIT -> return Parsed.Bad("item_unit_too_long", "items")
                !finite(quantity) || quantity <= 0 || quantity > BuildingLimits.QUANTITY -> return Parsed.Bad("invalid_quantity", "items")
                draft.budgetUnitEur != null && (!finite(draft.budgetUnitEur) || draft.budgetUnitEur < 0 || draft.budgetUnitEur > BuildingLimits.PRICE_EUR) ->
                    return Parsed.Bad("invalid_price", "items")
            }
            val id = draft.id?.takeIf { it in known && used.add(it) } ?: newLineId().also { used.add(it) }
            PackageItem(
                id = id,
                description = description,
                unit = unit,
                quantity = quantity,
                budgetUnitCents = draft.budgetUnitEur?.takeIf { it > 0 }?.let(::eurToCents),
                contractLineId = known[id]?.contractLineId,
            )
        },
    )
}

/** [draft]'s facts laid over [base] (the stored package, or a new one); the service decides what an edit may change. */
internal fun packageFrom(draft: PackageDraft, base: PurchasePackage): Parsed<PurchasePackage> {
    val name = draft.name?.trim() ?: base.name
    if (name.length > BuildingLimits.NAME) return Parsed.Bad("name_too_long", "name")
    val kind = draft.kind?.let { enumOf<PackageKind>(it) ?: return Parsed.Bad("invalid_kind", "kind") } ?: base.kind
    val needBy = date(draft.needBy, base.needBy, "needBy").orElse { return it }
    val notes = text(draft.notes, base.notes, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
    val items = draft.items?.let { packageItemsFrom(it, base.items).orElse { bad -> return bad } } ?: base.items
    val activityId = when (val raw = draft.activityId?.trim()) {
        null -> base.activityId
        "" -> null
        else -> raw.takeIf { it.length <= ProcurementLimits.ACTIVITY_ID } ?: return Parsed.Bad("activity_not_found", "activityId")
    }
    return Parsed.Good(base.copy(name = name, kind = kind, needBy = needBy, notes = notes, items = items, activityId = activityId))
}

/**
 * The offer a supplier made, as typed: only lines for items of the package, each with a price, and nothing negative.
 * [via] says who typed it (the team for the supplier, or the supplier from their link, with [proof] of where it came from).
 */
internal fun offerFrom(
    draft: OfferDraft, pack: PurchasePackage, receivedBy: String, receivedAt: kotlinx.datetime.Instant,
    via: OfferVia = OfferVia.TEAM, proof: LinkProof? = null,
): Parsed<Offer> {
    val itemIds = pack.items.map { it.id }.toSet()
    val seen = mutableSetOf<String>()
    val lines = draft.lines.orEmpty().mapNotNull { line ->
        val id = line.itemId?.trim().orEmpty()
        if (id !in itemIds) return Parsed.Bad("item_not_found", "lines")
        if (!seen.add(id)) return Parsed.Bad("duplicate_item", "lines")
        val price = line.unitPriceEur ?: return@mapNotNull null
        if (!finite(price) || price < 0 || price > BuildingLimits.PRICE_EUR) return Parsed.Bad("invalid_price", "lines")
        OfferLine(id, eurToCents(price))
    }
    if (lines.isEmpty()) return Parsed.Bad("prices_required", "lines")
    val lead = draft.leadTimeDays
    if (lead != null && (lead < 0 || lead > ProcurementLimits.LEAD_TIME_DAYS)) return Parsed.Bad("invalid_lead_time", "leadTimeDays")
    val validUntil = date(draft.validUntil, null, "validUntil").orElse { return it }
    val exclusions = text(draft.exclusions, null, BuildingLimits.NOTE, "exclusions_too_long").orElse { return it }
    val notes = text(draft.notes, null, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
    return Parsed.Good(Offer(lines, lead, validUntil, exclusions, notes, receivedAt, receivedBy, via, proof))
}

/** What staff changed on an open order: its stage, the day it is expected, its notes and the day it was installed. */
internal data class OrderEdit(val stage: OrderStage, val expectedOn: LocalDate?, val notes: String?, val installedOn: LocalDate?)

internal fun orderFrom(draft: OrderDraft, base: PurchaseOrder): Parsed<OrderEdit> {
    val stage = draft.stage?.let { enumOf<OrderStage>(it) ?: return Parsed.Bad("invalid_stage", "stage") } ?: base.stage
    val expectedOn = date(draft.expectedOn, base.expectedOn, "expectedOn").orElse { return it }
    val notes = text(draft.notes, base.notes, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
    val installedOn = date(draft.installedOn, base.installedOn, "installedOn").orElse { return it }
    return Parsed.Good(OrderEdit(stage, expectedOn, notes, installedOn))
}

/** A delivery as typed, against [order]: at least one line, each of a line of the order and a quantity above zero. */
internal fun deliveryFrom(draft: DeliveryDraft, order: PurchaseOrder, by: String, at: kotlinx.datetime.Instant, today: LocalDate): Parsed<Delivery> {
    val day = draft.date?.takeIf { it.isNotBlank() }?.let { raw -> runCatching { LocalDate.parse(raw.trim()) }.getOrNull() ?: return Parsed.Bad("invalid_date", "date") }
        ?: return Parsed.Bad("date_required", "date")
    if (day > today) return Parsed.Bad("date_in_future", "date")
    val reference = text(draft.reference, null, BuildingLimits.DOCUMENT_REFERENCE, "reference_too_long").orElse { return it }
    val notes = text(draft.notes, null, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
    val lineIds = order.lines.map { it.id }.toSet()
    val seen = mutableSetOf<String>()
    val lines = draft.lines.orEmpty().mapNotNull { line ->
        val id = line.lineId?.trim().orEmpty()
        if (id !in lineIds) return Parsed.Bad("line_not_found", "lines")
        if (!seen.add(id)) return Parsed.Bad("duplicate_line", "lines")
        val quantity = line.quantity ?: return@mapNotNull null
        if (!finite(quantity) || quantity < 0 || quantity > BuildingLimits.QUANTITY) return Parsed.Bad("invalid_quantity", "lines")
        if (quantity == 0.0) return@mapNotNull null
        DeliveryLine(id, quantity)
    }
    if (lines.isEmpty()) return Parsed.Bad("lines_required", "lines")
    return Parsed.Good(Delivery(newLineId(), day, reference, lines, notes, by, at))
}

internal fun invoiceFrom(draft: InvoiceDraft, by: String, at: kotlinx.datetime.Instant): Parsed<OrderInvoice> {
    val number = draft.number?.trim().orEmpty()
    if (number.isEmpty()) return Parsed.Bad("number_required", "number")
    if (number.length > BuildingLimits.DOCUMENT_REFERENCE) return Parsed.Bad("number_too_long", "number")
    val day = draft.date?.takeIf { it.isNotBlank() }?.let { raw -> runCatching { LocalDate.parse(raw.trim()) }.getOrNull() ?: return Parsed.Bad("invalid_date", "date") }
        ?: return Parsed.Bad("date_required", "date")
    val amount = draft.amountEur ?: return Parsed.Bad("amount_required", "amountEur")
    if (!finite(amount) || amount <= 0 || abs(amount) > BuildingLimits.PRICE_EUR) return Parsed.Bad("invalid_amount", "amountEur")
    val notes = text(draft.notes, null, BuildingLimits.NOTE, "notes_too_long").orElse { return it }
    return Parsed.Good(OrderInvoice(newLineId(), number, day, eurToCents(amount), notes, by, at))
}
