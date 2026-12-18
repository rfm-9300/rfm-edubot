package com.rfm.edubot.building

import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PurchaseOrder
import org.bson.types.ObjectId

/**
 * What the work is expected to cost in all, and what is left of the contract once it has: what is **spent** (the bills linked to
 * the project and the hours clocked on it), what is **committed** (the orders placed with suppliers and not yet billed) and what
 * the team says is **still to come** beyond both. All in cents.
 *
 * The same money is never counted twice. A supplier's orders are what the project expects to pay them; what they billed on the
 * project (their payments) counts as spent, and only what the orders come to above it is committed: an order's value is
 * committed until the supplier's bills catch up with it, and never in addition to them. A supplier who billed more than was
 * ordered (an extra) leaves nothing committed, and a bill from someone with no order is spent and commits nothing.
 */
data class CostForecast(
    val spentCents: Long,
    val committed: List<Commitment>,
    val budgetCents: Long?,
    /** What is left of the budget once what is spent and committed is taken off it (zero past the budget); nothing without one. */
    val suggestedRemainingCents: Long,
    /** What the team typed as still to come, or null to take the suggestion. */
    val typedRemainingCents: Long?,
    val currentContractCents: Long,
) {
    val committedCents: Long get() = committed.sumOf { it.toComeCents }
    val remainingCents: Long get() = typedRemainingCents ?: suggestedRemainingCents
    val finalCostCents: Long get() = spentCents + committedCents + remainingCents

    /** What is left of the current contract when the work has cost [finalCostCents]. */
    val finalMarginCents: Long get() = currentContractCents - finalCostCents

    /** What the work is expected to cost above (positive) or below the budget; null without one. */
    val deviationCents: Long? get() = budgetCents?.let { finalCostCents - it }

    /**
     * One supplier's share of it: what their live orders come to, what they billed on the project, and what is still to come
     * from them ([toComeCents]: the orders above the bills, never below zero).
     */
    data class Commitment(val supplierId: ObjectId, val orderedCents: Long, val billedCents: Long) {
        val toComeCents: Long get() = maxOf(0L, orderedCents - billedCents)
    }

    companion object {
        /**
         * What one order is expected to cost: nothing once cancelled; what was delivered, or invoiced if more, once closed (the
         * rest of it was dropped); otherwise what was ordered, or invoiced if more.
         */
        fun expectedCents(order: PurchaseOrder): Long = when (order.status) {
            OrderStatus.CANCELLED -> 0L
            OrderStatus.CLOSED -> maxOf(order.deliveredCents, order.invoicedCents)
            OrderStatus.OPEN -> maxOf(order.totalCents, order.invoicedCents)
        }

        /** The commitments of [orders] against what each supplier [billed] (cents by supplier), the suppliers with something to come first. */
        fun commitments(orders: List<PurchaseOrder>, billed: Map<ObjectId, Long>): List<Commitment> =
            orders.filter { it.status != OrderStatus.CANCELLED }.groupBy { it.supplierId }.map { (supplier, own) ->
                Commitment(supplier, own.sumOf(::expectedCents), billed[supplier] ?: 0L)
            }.sortedWith(compareByDescending<Commitment> { it.toComeCents }.thenByDescending { it.orderedCents })

        fun of(
            spentCents: Long,
            orders: List<PurchaseOrder>,
            billed: Map<ObjectId, Long>,
            budgetCents: Long?,
            typedRemainingCents: Long?,
            currentContractCents: Long,
        ): CostForecast {
            val committed = commitments(orders, billed)
            val taken = spentCents + committed.sumOf { it.toComeCents }
            return CostForecast(
                spentCents, committed, budgetCents,
                suggestedRemainingCents = budgetCents?.let { maxOf(0L, it - taken) } ?: 0L,
                typedRemainingCents, currentContractCents,
            )
        }
    }
}
