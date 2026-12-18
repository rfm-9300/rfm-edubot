package com.rfm.edubot.building

import com.rfm.edubot.building.model.AwardChoice
import com.rfm.edubot.building.model.AwardStatus
import com.rfm.edubot.building.model.Offer
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PackageStatus
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.RequestStatus
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import org.bson.types.ObjectId
import kotlin.math.abs
import kotlin.math.roundToLong

/** What an offer comes to for the package it answers: how many of the package's items it priced and what those cost. */
internal data class OfferTotals(val items: Int, val priced: Int, val totalCents: Long) {
    /** An offer that priced every item, and so can be set against another and awarded as a whole. */
    val complete: Boolean get() = items > 0 && priced == items
}

/** An order's money side by side: what was ordered, what arrived and what the supplier invoiced. */
internal data class OrderMatch(val orderedCents: Long, val deliveredCents: Long, val invoicedCents: Long, val flags: List<String>)

internal enum class DeliveryState { NONE, PARTIAL, FULL }

/**
 * Where a package stands against the plan: awarded, in time, close to the day its award is due, past it (or the work it
 * supplies has begun without one), or the activity has no lead time to tell by.
 */
internal enum class AwardTiming { DONE, OK, NEAR, OVERDUE, NO_DATE }

/** [awardBy] is null without a lead time or once the work began; [daysLeft] is negative once it has passed. */
internal data class AwardDeadline(val awardBy: LocalDate?, val daysLeft: Int?, val timing: AwardTiming)

/**
 * The arithmetic of buying, apart from any storage so it can be tested on its own: where a package stands, what an offer
 * comes to, who is cheapest per item, what an award costs, what has arrived of an order and whether its invoices agree.
 */
internal object ProcurementRules {
    const val INVOICE_OVER_DELIVERED = "invoice_over_delivered"
    const val INVOICE_OVER_ORDER = "invoice_over_order"
    const val TO_INVOICE = "to_invoice"
    const val MATCHED = "matched"

    private const val EPS = 1e-9

    /** Every word [state] can say, in the order an order goes through them. */
    val ORDER_STATES = listOf("ORDERED", "DRAWINGS", "MEASURES_CHECK", "MANUFACTURING", "DISPATCHED", "PART_DELIVERED", "DELIVERED", "INSTALLED", "CLOSED", "CANCELLED")

    /** Where a package stands; nothing of it is stored, so it can't drift from the requests, the award and the orders. */
    fun status(pack: PurchasePackage, requests: List<PriceRequest>, orders: List<PurchaseOrder>): PackageStatus {
        val live = orders.filter { it.status != OrderStatus.CANCELLED }
        return when {
            pack.award?.status == AwardStatus.APPROVED ->
                if (live.isNotEmpty() && live.all { it.status == OrderStatus.CLOSED }) PackageStatus.CLOSED else PackageStatus.AWARDED
            pack.award != null -> PackageStatus.IN_APPROVAL
            requests.any { it.status == RequestStatus.RECEIVED } -> PackageStatus.OFFERS_IN
            requests.isNotEmpty() -> PackageStatus.CONSULTING
            else -> PackageStatus.TO_CONSULT
        }
    }

    fun totals(pack: PurchasePackage, offer: Offer): OfferTotals {
        val prices = offer.lines.associate { it.itemId to it.unitPriceCents }
        var priced = 0
        var total = 0L
        for (item in pack.items) {
            val price = prices[item.id] ?: continue
            priced++
            total += (item.quantity * price).roundToLong()
        }
        return OfferTotals(pack.items.size, priced, total)
    }

    /** What the supplier of [request] asks per unit of [itemId], when it has answered and priced it. */
    fun priceOf(request: PriceRequest, itemId: String): Long? =
        request.offer?.takeIf { request.status == RequestStatus.RECEIVED }?.lines?.firstOrNull { it.itemId == itemId }?.unitPriceCents

    /** The request whose offer prices [itemId] lowest; of two at the same price, the one answered first. */
    fun cheapest(requests: List<PriceRequest>, itemId: String): ObjectId? =
        requests.mapNotNull { r -> priceOf(r, itemId)?.let { price -> Triple(r, price, r.offer?.receivedAt) } }
            .minWithOrNull(compareBy<Triple<PriceRequest, Long, kotlinx.datetime.Instant?>> { it.second }.thenBy { it.third })
            ?.first?.id

    /** What the [choices] cost at the prices of the offers they name; a choice without a price counts as nothing (the service refuses it first). */
    fun awardTotal(pack: PurchasePackage, requests: List<PriceRequest>, choices: List<AwardChoice>): Long {
        val byId = requests.associateBy { it.id }
        val items = pack.items.associateBy { it.id }
        return choices.sumOf { c ->
            val item = items[c.itemId] ?: return@sumOf 0L
            val price = byId[c.requestId]?.let { priceOf(it, c.itemId) } ?: return@sumOf 0L
            (item.quantity * price).roundToLong()
        }
    }

    fun delivered(order: PurchaseOrder, lineId: String): Double = order.delivered(lineId)

    /** What is still to arrive of a line. */
    fun pending(order: PurchaseOrder, lineId: String): Double {
        val line = order.lines.firstOrNull { it.id == lineId } ?: return 0.0
        return (line.quantity - order.delivered(lineId)).coerceAtLeast(0.0)
    }

    fun deliveryState(order: PurchaseOrder): DeliveryState {
        if (order.lines.isEmpty()) return DeliveryState.NONE
        val any = order.lines.any { order.delivered(it.id) > EPS }
        if (!any) return DeliveryState.NONE
        return if (order.lines.all { order.delivered(it.id) >= it.quantity - EPS }) DeliveryState.FULL else DeliveryState.PARTIAL
    }

    /** The one word for where an order is: cancelled, closed, installed, delivered (in part or whole), or the stage it is at. */
    fun state(order: PurchaseOrder): String = when {
        order.status == OrderStatus.CANCELLED -> "CANCELLED"
        order.status == OrderStatus.CLOSED -> "CLOSED"
        order.installedOn != null -> "INSTALLED"
        deliveryState(order) == DeliveryState.FULL -> "DELIVERED"
        deliveryState(order) == DeliveryState.PARTIAL -> "PART_DELIVERED"
        else -> order.stage.name
    }

    /** How many days before its award day a package is called close: the plan's purchases are warned about inside ten. */
    const val AWARD_WARNING_DAYS = 10

    /**
     * Where [pack] stands against the plan, told from the [activity] it supplies as the plan computes it today (null when
     * it supplies none, or the activity is gone). Awarded is done whatever the day. Otherwise the day the award is due
     * ([ScheduledActivity.awardBy]: the latest start that doesn't move the end of the project, less the lead time) decides:
     * passed, close (fewer than [AWARD_WARNING_DAYS] days left, the day itself included) or in time. An activity that has
     * begun has no such day left to tell, and a package still unawarded for it is overdue; one without a lead time has
     * nothing to tell by.
     */
    fun awardDeadline(pack: PurchasePackage, activity: ScheduledActivity?, today: LocalDate): AwardDeadline? {
        if (activity == null || pack.activityId == null) return null
        val by = activity.awardBy
        val left = by?.let { today.daysUntil(it) }
        if (pack.award?.status == AwardStatus.APPROVED) return AwardDeadline(by, left, AwardTiming.DONE)
        if (by == null || left == null) return AwardDeadline(null, null, if (activity.state == ActivityState.NOT_STARTED) AwardTiming.NO_DATE else AwardTiming.OVERDUE)
        return AwardDeadline(by, left, if (left < 0) AwardTiming.OVERDUE else if (left < AWARD_WARNING_DAYS) AwardTiming.NEAR else AwardTiming.OK)
    }

    /** An order that should have arrived by now: open, expected before [today], and not yet delivered in full. */
    fun isLate(order: PurchaseOrder, today: LocalDate): Boolean =
        order.isOpen && order.expectedOn?.let { it < today } == true && deliveryState(order) != DeliveryState.FULL

    /** Ordered, delivered and invoiced side by side, with what doesn't agree (within a euro, as invoices are rounded by hand). */
    fun match(order: PurchaseOrder): OrderMatch {
        val ordered = order.totalCents
        val delivered = order.deliveredCents
        val invoiced = order.invoicedCents
        val tolerance = ProcurementLimits.MATCH_TOLERANCE_CENTS
        val flags = mutableListOf<String>()
        if (invoiced > delivered + tolerance) flags += INVOICE_OVER_DELIVERED
        if (invoiced > ordered + tolerance) flags += INVOICE_OVER_ORDER
        if (delivered > invoiced + tolerance) flags += TO_INVOICE
        val whole = deliveryState(order) == DeliveryState.FULL && abs(invoiced - delivered) <= tolerance && abs(delivered - ordered) <= tolerance
        if (flags.isEmpty() && whole) flags += MATCHED
        return OrderMatch(ordered, delivered, invoiced, flags)
    }
}
