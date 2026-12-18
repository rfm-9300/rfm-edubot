package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.AwardChoice
import com.rfm.edubot.building.model.AwardStatus
import com.rfm.edubot.building.model.Delivery
import com.rfm.edubot.building.model.DeliveryLine
import com.rfm.edubot.building.model.Offer
import com.rfm.edubot.building.model.OfferLine
import com.rfm.edubot.building.model.OrderInvoice
import com.rfm.edubot.building.model.OrderLine
import com.rfm.edubot.building.model.OrderStage
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PackageAward
import com.rfm.edubot.building.model.PackageItem
import com.rfm.edubot.building.model.PackageStatus
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.RequestStatus
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a package stands, what offers come to, who is cheapest, what has arrived and what was invoiced, without a database. */
class ProcurementRulesTest {
    private val tenant = ObjectId()
    private val project = ObjectId()
    private val t0 = Instant.fromEpochMilliseconds(1_000)
    private val today = LocalDate.parse("2030-06-15")

    private fun item(id: String, quantity: Double = 10.0, budgetUnitCents: Long? = null) =
        PackageItem(id = id, description = "Item $id", unit = "m2", quantity = quantity, budgetUnitCents = budgetUnitCents)

    private fun pack(vararg items: PackageItem, award: PackageAward? = null) = PurchasePackage(
        tenantId = tenant, projectId = project, number = "PC-001", name = "Pavimentos", items = items.toList(), award = award,
        createdBy = "x", createdAt = t0, updatedAt = t0,
    )

    private fun request(pack: PurchasePackage, status: RequestStatus = RequestStatus.SENT, offer: Offer? = null, supplier: ObjectId = ObjectId()) = PriceRequest(
        tenantId = tenant, projectId = project, packageId = pack.id, supplierId = supplier, status = status, offer = offer,
        sentBy = "x", sentAt = t0, updatedAt = t0,
    )

    private fun offer(vararg prices: Pair<String, Long>, at: Long = 5_000) =
        Offer(lines = prices.map { OfferLine(it.first, it.second) }, receivedAt = Instant.fromEpochMilliseconds(at), receivedBy = "x")

    private fun received(pack: PurchasePackage, vararg prices: Pair<String, Long>, at: Long = 5_000) =
        request(pack, RequestStatus.RECEIVED, offer(*prices, at = at))

    private fun order(
        pack: PurchasePackage, lines: List<OrderLine>, status: OrderStatus = OrderStatus.OPEN, stage: OrderStage = OrderStage.ORDERED,
        deliveries: List<Delivery> = emptyList(), invoices: List<OrderInvoice> = emptyList(), expectedOn: LocalDate? = null, installedOn: LocalDate? = null,
    ) = PurchaseOrder(
        tenantId = tenant, projectId = project, packageId = pack.id, number = "EC-001", supplierId = ObjectId(), lines = lines, status = status, stage = stage,
        deliveries = deliveries, invoices = invoices, expectedOn = expectedOn, installedOn = installedOn, issuedBy = "x", issuedAt = t0, updatedAt = t0,
    )

    private fun line(id: String, quantity: Double, unitPriceCents: Long) = OrderLine(id, "item-$id", "Linha $id", "m2", quantity, unitPriceCents)

    private fun delivery(vararg lines: Pair<String, Double>) =
        Delivery(id = ObjectId().toHexString(), date = today, reference = null, lines = lines.map { DeliveryLine(it.first, it.second) }, notes = null, by = "x", at = t0)

    private fun invoice(number: String, amountCents: Long) =
        OrderInvoice(id = ObjectId().toHexString(), number = number, date = today, amountCents = amountCents, notes = null, by = "x", at = t0)

    private fun award(status: AwardStatus) = PackageAward(status, emptyList(), 0, "x", t0)

    @Test
    fun `a package moves from to consult to closed as its requests, award and orders do, and nothing of it is stored`() {
        val p = pack(item("a"))
        assertEquals(PackageStatus.TO_CONSULT, ProcurementRules.status(p, emptyList(), emptyList()))
        val asked = request(p)
        assertEquals(PackageStatus.CONSULTING, ProcurementRules.status(p, listOf(asked), emptyList()))
        assertEquals(PackageStatus.CONSULTING, ProcurementRules.status(p, listOf(request(p, RequestStatus.DECLINED)), emptyList()), "a refusal is not an offer")
        assertEquals(PackageStatus.OFFERS_IN, ProcurementRules.status(p, listOf(asked, received(p, "a" to 100)), emptyList()))

        assertEquals(PackageStatus.IN_APPROVAL, ProcurementRules.status(p.copy(award = award(AwardStatus.PROPOSED)), listOf(received(p, "a" to 100)), emptyList()))
        val awarded = p.copy(award = award(AwardStatus.APPROVED))
        assertEquals(PackageStatus.AWARDED, ProcurementRules.status(awarded, emptyList(), emptyList()))

        val open = order(p, listOf(line("a", 10.0, 100)))
        val closed = open.copy(status = OrderStatus.CLOSED)
        val cancelled = open.copy(status = OrderStatus.CANCELLED)
        assertEquals(PackageStatus.AWARDED, ProcurementRules.status(awarded, emptyList(), listOf(open)))
        assertEquals(PackageStatus.CLOSED, ProcurementRules.status(awarded, emptyList(), listOf(closed)))
        assertEquals(PackageStatus.CLOSED, ProcurementRules.status(awarded, emptyList(), listOf(closed, cancelled)), "a cancelled order doesn't hold the package open")
        assertEquals(PackageStatus.AWARDED, ProcurementRules.status(awarded, emptyList(), listOf(closed, open)), "one order still open")
        assertEquals(PackageStatus.AWARDED, ProcurementRules.status(awarded, emptyList(), listOf(cancelled)), "no live order is not a closed package")
    }

    @Test
    fun `an offer comes to what its priced lines cost at the package's quantities, and is complete when it priced every line`() {
        val p = pack(item("a", 10.0), item("b", 2.5), item("c", 1.0))
        val partial = ProcurementRules.totals(p, offer("a" to 1_000, "b" to 400))
        assertEquals(listOf<Any>(3, 2, 11_000L), listOf(partial.items, partial.priced, partial.totalCents))
        assertFalse(partial.complete)
        val whole = ProcurementRules.totals(p, offer("a" to 1_000, "b" to 400, "c" to 50))
        assertEquals(11_050L, whole.totalCents)
        assertTrue(whole.complete)
        assertEquals(10_000L, ProcurementRules.totals(p, offer("a" to 1_000, "gone" to 99_999)).totalCents, "a line for an item the package no longer has counts for nothing")
        assertFalse(ProcurementRules.totals(pack(), offer()).complete, "a package with no lines has nothing to be complete about")
        assertEquals(250L, ProcurementRules.totals(pack(item("a", 0.333)), offer("a" to 750)).totalCents, "rounded to the cent")
    }

    @Test
    fun `the cheapest offer for an item is among the received ones that priced it, and of two the same the earlier answer wins`() {
        val p = pack(item("a"), item("b"))
        val dear = received(p, "a" to 500, "b" to 90, at = 3_000)
        val cheap = received(p, "a" to 400, at = 9_000)
        val tie = received(p, "a" to 400, "b" to 90, at = 2_000)
        val sent = request(p, offer = offer("a" to 1))
        val declined = request(p, RequestStatus.DECLINED, offer("a" to 1))
        val all = listOf(dear, cheap, tie, sent, declined)
        assertEquals(tie.id, ProcurementRules.cheapest(all, "a"), "the lowest, and the first to answer of those")
        assertEquals(tie.id, ProcurementRules.cheapest(all, "b"))
        assertEquals(dear.id, ProcurementRules.cheapest(listOf(dear, cheap), "b"), "an offer that didn't price the item is not in the running")
        assertNull(ProcurementRules.cheapest(listOf(sent, declined), "a"), "only a received offer counts")
        assertNull(ProcurementRules.cheapest(all, "nope"))
        assertEquals(null, ProcurementRules.priceOf(sent, "a"))
        assertEquals(400L, ProcurementRules.priceOf(cheap, "a"))
    }

    @Test
    fun `an award costs what its chosen offers charge for the quantities`() {
        val p = pack(item("a", 10.0), item("b", 3.0))
        val one = received(p, "a" to 100, "b" to 200)
        val two = received(p, "a" to 90)
        val choices = listOf(AwardChoice("a", two.id), AwardChoice("b", one.id))
        assertEquals(900L + 600L, ProcurementRules.awardTotal(p, listOf(one, two), choices))
        assertEquals(0L, ProcurementRules.awardTotal(p, listOf(one), listOf(AwardChoice("b", two.id))), "a choice of an offer that is not there counts for nothing")
        assertEquals(0L, ProcurementRules.awardTotal(p, listOf(two), listOf(AwardChoice("b", two.id))), "and neither does one that didn't price the item")
    }

    @Test
    fun `an order is told by what has arrived, then by its stage, and ends closed or cancelled`() {
        val p = pack(item("a"))
        val base = order(p, listOf(line("a", 10.0, 100), line("b", 4.0, 250)))
        assertEquals(DeliveryState.NONE, ProcurementRules.deliveryState(base))
        assertEquals("ORDERED", ProcurementRules.state(base))
        assertEquals("MANUFACTURING", ProcurementRules.state(base.copy(stage = OrderStage.MANUFACTURING)), "the stage says how far the supplier has got")

        val some = base.copy(deliveries = listOf(delivery("a" to 10.0, "b" to 1.0)))
        assertEquals(DeliveryState.PARTIAL, ProcurementRules.deliveryState(some))
        assertEquals("PART_DELIVERED", ProcurementRules.state(some.copy(stage = OrderStage.DISPATCHED)), "what arrived outweighs the stage")
        assertEquals(3.0, ProcurementRules.pending(some, "b"), 1e-9)
        assertEquals(0.0, ProcurementRules.pending(some, "a"), 1e-9)
        assertEquals(0.0, ProcurementRules.pending(some, "nope"), 1e-9)

        val whole = some.copy(deliveries = some.deliveries + delivery("b" to 3.0))
        assertEquals(DeliveryState.FULL, ProcurementRules.deliveryState(whole))
        assertEquals("DELIVERED", ProcurementRules.state(whole))
        assertEquals("INSTALLED", ProcurementRules.state(whole.copy(installedOn = today)))
        assertEquals("CLOSED", ProcurementRules.state(whole.copy(installedOn = today, status = OrderStatus.CLOSED)))
        assertEquals("CANCELLED", ProcurementRules.state(base.copy(status = OrderStatus.CANCELLED)))
        assertEquals(DeliveryState.NONE, ProcurementRules.deliveryState(base.copy(lines = emptyList())))
        assertTrue(OrderStage.entries.all { it.name in ProcurementRules.ORDER_STATES }, "an agent can ask for any stage")
        assertTrue(listOf("PART_DELIVERED", "DELIVERED", "INSTALLED", "CLOSED", "CANCELLED").all { it in ProcurementRules.ORDER_STATES }, "and for any other word an order is told by")
    }

    @Test
    fun `ordered, delivered and invoiced are set side by side and what doesn't agree is flagged`() {
        val p = pack(item("a"))
        val lines = listOf(line("a", 10.0, 1_000), line("b", 5.0, 400)) // ordered 10 000 + 2 000
        val fresh = order(p, lines)
        assertEquals(listOf(12_000L, 0L, 0L), ProcurementRules.match(fresh).let { listOf(it.orderedCents, it.deliveredCents, it.invoicedCents) })
        assertEquals(emptyList<String>(), ProcurementRules.match(fresh).flags, "nothing arrived, nothing invoiced: nothing to say")

        val some = fresh.copy(deliveries = listOf(delivery("a" to 10.0)))
        assertEquals(listOf(ProcurementRules.TO_INVOICE), ProcurementRules.match(some).flags, "delivered and not yet invoiced")

        val billedMore = some.copy(invoices = listOf(invoice("FT 1/30", 11_000)))
        assertEquals(listOf(ProcurementRules.INVOICE_OVER_DELIVERED), ProcurementRules.match(billedMore).flags, "invoiced for more than arrived")

        val whole = fresh.copy(deliveries = listOf(delivery("a" to 10.0, "b" to 5.0)))
        assertEquals(listOf(ProcurementRules.TO_INVOICE), ProcurementRules.match(whole).flags)
        assertEquals(listOf(ProcurementRules.MATCHED), ProcurementRules.match(whole.copy(invoices = listOf(invoice("FT 2/30", 12_000)))).flags, "all of it arrived and was invoiced: the three agree")
        assertEquals(listOf(ProcurementRules.MATCHED), ProcurementRules.match(whole.copy(invoices = listOf(invoice("FT 3/30", 7_000), invoice("FT 4/30", 5_050)))).flags, "invoices add up, to within a euro")
        val over = whole.copy(invoices = listOf(invoice("FT 5/30", 12_500)))
        assertEquals(listOf(ProcurementRules.INVOICE_OVER_DELIVERED, ProcurementRules.INVOICE_OVER_ORDER), ProcurementRules.match(over).flags, "more than was ordered, and so more than arrived")
        assertFalse(ProcurementRules.MATCHED in ProcurementRules.match(whole.copy(invoices = listOf(invoice("FT 6/30", 11_000)))).flags, "a part invoice is not a match")
    }

    @Test
    fun `an order is late when it is open, expected before today and not wholly delivered`() {
        val p = pack(item("a"))
        val lines = listOf(line("a", 10.0, 100))
        val yesterday = LocalDate.parse("2030-06-14")
        assertTrue(ProcurementRules.isLate(order(p, lines, expectedOn = yesterday), today))
        assertFalse(ProcurementRules.isLate(order(p, lines, expectedOn = today), today), "the day itself is not late yet")
        assertFalse(ProcurementRules.isLate(order(p, lines), today), "nothing was promised")
        assertFalse(ProcurementRules.isLate(order(p, lines, expectedOn = yesterday, deliveries = listOf(delivery("a" to 10.0))), today))
        assertTrue(ProcurementRules.isLate(order(p, lines, expectedOn = yesterday, deliveries = listOf(delivery("a" to 4.0))), today), "a part delivery doesn't end it")
        assertFalse(ProcurementRules.isLate(order(p, lines, expectedOn = yesterday, status = OrderStatus.CLOSED), today))
        assertFalse(ProcurementRules.isLate(order(p, lines, expectedOn = yesterday, status = OrderStatus.CANCELLED), today))
    }

    /** An activity of the plan as the engine computes it, due to be awarded by [awardBy] (none: no lead time, or work already begun). */
    private fun planned(awardBy: LocalDate?, state: ActivityState = ActivityState.NOT_STARTED) = ScheduledActivity(
        activity = Activity(id = "act-1", code = "3.2", name = "Divisórias"), progressPct = if (state == ActivityState.IN_PROGRESS) 40 else 0, state = state,
        start = today, finish = today, lateStart = today, lateFinish = today, floatDays = 0, critical = true, remainingDays = 1,
        startVarianceDays = null, finishVarianceDays = null, awardBy = awardBy,
    )

    @Test
    fun `a package that supplies an activity is in time, close to its award day, past it or without a day, told from the plan`() {
        fun at(awardBy: String?, state: ActivityState = ActivityState.NOT_STARTED, award: PackageAward? = null) =
            ProcurementRules.awardDeadline(pack(item("a"), award = award).copy(activityId = "act-1"), planned(awardBy?.let(LocalDate::parse), state), today)!!

        assertNull(ProcurementRules.awardDeadline(pack(item("a")), planned(today), today), "it supplies no activity")
        assertNull(ProcurementRules.awardDeadline(pack(item("a")).copy(activityId = "act-1"), null, today), "the activity has left the plan")

        assertEquals(listOf(AwardTiming.OK, 10), at("2030-06-25").let { listOf(it.timing, it.daysLeft) }, "ten days left is still in time: the warning is for fewer than ten")
        assertEquals(listOf(AwardTiming.NEAR, 9), at("2030-06-24").let { listOf(it.timing, it.daysLeft) })
        assertEquals(listOf(AwardTiming.NEAR, 0), at("2030-06-15").let { listOf(it.timing, it.daysLeft) }, "due today, it can still be awarded in time")
        assertEquals(listOf(AwardTiming.OVERDUE, -1), at("2030-06-14").let { listOf(it.timing, it.daysLeft) })
        assertEquals(LocalDate.parse("2030-06-24"), at("2030-06-24").awardBy)

        assertEquals(listOf(AwardTiming.NO_DATE, null, null), at(null).let { listOf(it.timing, it.awardBy, it.daysLeft) }, "no lead time on the activity: nothing to tell by")
        assertEquals(listOf(AwardTiming.OVERDUE, null), at(null, ActivityState.IN_PROGRESS).let { listOf(it.timing, it.awardBy) }, "the work began and nothing was awarded")
        assertEquals(AwardTiming.OVERDUE, at(null, ActivityState.DONE).timing)

        assertEquals(AwardTiming.NEAR, at("2030-06-20", award = award(AwardStatus.PROPOSED)).timing, "an award waiting for an admin is not an award yet")
        assertEquals(AwardTiming.DONE, at("2030-06-14", award = award(AwardStatus.APPROVED)).timing, "approved, it is done whatever the day")
        assertEquals(AwardTiming.DONE, at(null, ActivityState.IN_PROGRESS, award(AwardStatus.APPROVED)).timing)
    }

    @Test
    fun `the same invoice number written with other capitals or spaces is the same invoice`() {
        assertEquals(invoiceKey("FT 2030/15"), invoiceKey("  ft   2030/15 "))
        assertEquals("ft 2030/15", invoiceKey("FT  2030/15"))
        assertTrue(invoiceKey("FT 2030/15") != invoiceKey("FT 2030/16"))
    }
}
