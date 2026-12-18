package com.rfm.edubot.building

import com.rfm.edubot.building.model.Delivery
import com.rfm.edubot.building.model.DeliveryLine
import com.rfm.edubot.building.model.OrderInvoice
import com.rfm.edubot.building.model.OrderLine
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PurchaseOrder
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a job is expected to cost in all: spent, committed with suppliers, and still to come, never counting the same money twice. */
class CostForecastTest {
    private val tenant = ObjectId()
    private val project = ObjectId()
    private val t0 = Instant.fromEpochMilliseconds(1_000)
    private val day = LocalDate.parse("2030-06-15")

    private val concrete = ObjectId()
    private val steel = ObjectId()

    private fun order(
        supplier: ObjectId, cents: Long, status: OrderStatus = OrderStatus.OPEN,
        delivered: Double = 0.0, invoiced: Long? = null,
    ) = PurchaseOrder(
        tenantId = tenant, projectId = project, packageId = ObjectId(), number = "EC-001", supplierId = supplier,
        lines = listOf(OrderLine("l1", "i1", "Linha", "un", 1.0, cents)), status = status,
        deliveries = if (delivered > 0) listOf(Delivery(ObjectId().toHexString(), day, null, listOf(DeliveryLine("l1", delivered)), null, "x", t0)) else emptyList(),
        invoices = invoiced?.let { listOf(OrderInvoice(ObjectId().toHexString(), "F-1", day, it, null, "x", t0)) } ?: emptyList(),
        issuedBy = "x", issuedAt = t0, updatedAt = t0,
    )

    private fun forecast(
        spent: Long = 0, orders: List<PurchaseOrder> = emptyList(), billed: Map<ObjectId, Long> = emptyMap(),
        budget: Long? = null, typed: Long? = null, contract: Long = 1_000_000,
    ) = CostForecast.of(spent, orders, billed, budget, typed, contract)

    @Test
    fun `an order is committed until the supplier's bills catch up with it, and never on top of them`() {
        // 5,000.00 ordered from the concrete supplier, nothing billed yet: all of it is committed.
        val open = forecast(orders = listOf(order(concrete, 500_000)))
        assertEquals(500_000, open.committedCents)

        // They billed 2,000.00 on the project: it is spent (and in the cost passed in), so only 3,000.00 stays committed.
        val part = forecast(spent = 200_000, orders = listOf(order(concrete, 500_000)), billed = mapOf(concrete to 200_000))
        assertEquals(300_000, part.committedCents)
        assertEquals(500_000, part.spentCents + part.committedCents, "spent and committed together are the order's value: the same money once")

        // Billed in full: nothing is committed any more.
        val done = forecast(spent = 500_000, orders = listOf(order(concrete, 500_000)), billed = mapOf(concrete to 500_000))
        assertEquals(0, done.committedCents)
        assertEquals(500_000, done.finalCostCents)
    }

    @Test
    fun `a supplier who billed more than ordered, or who has no order, commits nothing`() {
        val extra = forecast(spent = 650_000, orders = listOf(order(concrete, 500_000)), billed = mapOf(concrete to 650_000))
        assertEquals(0, extra.committedCents, "billed above the order: an extra, spent and not committed")
        assertEquals(650_000, extra.finalCostCents)

        val unordered = forecast(spent = 90_000, orders = emptyList(), billed = mapOf(steel to 90_000))
        assertEquals(0, unordered.committedCents)
        assertEquals(emptyList(), unordered.committed)
    }

    @Test
    fun `a supplier's orders add up and their bills are set against the sum, not against each order`() {
        val orders = listOf(order(concrete, 300_000), order(concrete, 200_000), order(steel, 400_000))
        val f = forecast(spent = 350_000, orders = orders, billed = mapOf(concrete to 350_000))
        val byName = f.committed.associateBy { it.supplierId }
        assertEquals(150_000, byName.getValue(concrete).toComeCents, "5,000.00 ordered less 3,500.00 billed")
        assertEquals(400_000, byName.getValue(steel).toComeCents)
        assertEquals(550_000, f.committedCents)
        assertEquals(listOf(steel, concrete), f.committed.map { it.supplierId }, "the one with most still to come first")
    }

    @Test
    fun `a cancelled order commits nothing, a closed one what arrived, and an over-invoiced one what was invoiced`() {
        assertEquals(0, CostForecast.expectedCents(order(concrete, 500_000, OrderStatus.CANCELLED)))
        assertEquals(0, forecast(orders = listOf(order(concrete, 500_000, OrderStatus.CANCELLED))).committed.size, "a cancelled order has no row at all")

        // Closed with 40% of a 1,000.00 line delivered: the rest was dropped.
        val closed = order(concrete, 100_000, OrderStatus.CLOSED, delivered = 0.4)
        assertEquals(40_000, CostForecast.expectedCents(closed))
        // …or what the supplier invoiced, if that is more than arrived.
        assertEquals(55_000, CostForecast.expectedCents(order(concrete, 100_000, OrderStatus.CLOSED, delivered = 0.4, invoiced = 55_000)))

        // Open and invoiced above the order: the invoice is what it will cost.
        assertEquals(620_000, CostForecast.expectedCents(order(concrete, 500_000, invoiced = 620_000)))
        assertEquals(500_000, CostForecast.expectedCents(order(concrete, 500_000, invoiced = 120_000)), "an invoice below the order leaves the order's value")
    }

    @Test
    fun `the budget less what is spent and committed is the suggestion, what is typed wins, and the final margin follows`() {
        val orders = listOf(order(concrete, 300_000))
        // Budget 10,000.00; spent 4,000.00; committed 3,000.00 → 3,000.00 suggested for the rest.
        val suggested = forecast(spent = 400_000, orders = orders, billed = emptyMap(), budget = 1_000_000, contract = 1_500_000)
        assertEquals(300_000, suggested.suggestedRemainingCents)
        assertEquals(300_000, suggested.remainingCents)
        assertEquals(400_000 + 300_000 + 300_000, suggested.finalCostCents)
        assertEquals(500_000, suggested.finalMarginCents, "15,000.00 contract less 10,000.00 expected")
        assertEquals(0, suggested.deviationCents, "the suggestion fills the budget exactly")
        assertNull(suggested.typedRemainingCents)

        // The team knows better: 1,000.00 more to come, so the work finishes 2,000.00 under the budget.
        val typed = forecast(spent = 400_000, orders = orders, budget = 1_000_000, typed = 100_000, contract = 1_500_000)
        assertEquals(100_000, typed.remainingCents)
        assertEquals(800_000, typed.finalCostCents)
        assertEquals(-200_000, typed.deviationCents)
        assertEquals(700_000, typed.finalMarginCents)

        // Zero is an answer, not "unset".
        val none = forecast(spent = 400_000, orders = orders, budget = 1_000_000, typed = 0, contract = 1_500_000)
        assertEquals(0, none.remainingCents)
        assertEquals(700_000, none.finalCostCents)
    }

    @Test
    fun `past the budget nothing more is suggested, and without a budget the forecast is what is known`() {
        // Spent 9,000.00 and committed 3,000.00 against a 10,000.00 budget: already 2,000.00 over, suggested rest is zero (never negative).
        val over = forecast(spent = 900_000, orders = listOf(order(concrete, 300_000)), budget = 1_000_000)
        assertEquals(0, over.suggestedRemainingCents)
        assertEquals(1_200_000, over.finalCostCents)
        assertEquals(200_000, over.deviationCents)

        val noBudget = forecast(spent = 400_000, orders = listOf(order(concrete, 300_000)), budget = null, contract = 1_000_000)
        assertEquals(0, noBudget.suggestedRemainingCents)
        assertEquals(700_000, noBudget.finalCostCents)
        assertEquals(300_000, noBudget.finalMarginCents)
        assertNull(noBudget.deviationCents)
    }
}
