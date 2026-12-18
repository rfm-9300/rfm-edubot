package com.rfm.edubot.building

import com.rfm.edubot.building.model.OrderLine
import com.rfm.edubot.building.model.OrderStage
import com.rfm.edubot.building.model.PackageItem
import com.rfm.edubot.building.model.PackageKind
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.Delivery
import com.rfm.edubot.building.model.DeliveryLine
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What staff type for purchasing, read into records and refused where it can't be, without a database. */
class ProcurementDraftsTest {
    private val t0 = Instant.fromEpochMilliseconds(1_000)
    private val today = LocalDate.parse("2030-06-15")

    private fun pack(vararg items: PackageItem) = PurchasePackage(
        tenantId = ObjectId(), projectId = ObjectId(), number = "PC-001", name = "Pavimentos", items = items.toList(),
        createdBy = "x", createdAt = t0, updatedAt = t0,
    )

    private fun order(vararg lines: OrderLine, deliveries: List<Delivery> = emptyList()) = PurchaseOrder(
        tenantId = ObjectId(), projectId = ObjectId(), packageId = ObjectId(), number = "EC-001", supplierId = ObjectId(), lines = lines.toList(),
        deliveries = deliveries, issuedBy = "x", issuedAt = t0, updatedAt = t0,
    )

    private fun item(id: String = "a", contractLineId: String? = null) = PackageItem(id, "Soalho", "m2", 10.0, 500, contractLineId)

    private fun <T> Parsed<T>.good(): T = (this as? Parsed.Good)?.value ?: error("refused: $this")
    private fun <T> Parsed<T>.bad(): String = (this as Parsed.Bad).let { "${it.error}:${it.detail}" }

    @Test
    fun `a package's lines keep the id and the contract line of the line they edit, and a new one gets its own`() {
        val current = listOf(item("a", contractLineId = "c1"), item("b"))
        val edited = packageItemsFrom(
            listOf(
                PackageItemDraft(id = "a", description = " Soalho flutuante ", unit = "m2", quantity = 12.0, budgetUnitEur = 7.5),
                PackageItemDraft(id = "ghost", description = "Rodapé", unit = "ml", quantity = 30.0),
                PackageItemDraft(id = "a", description = "Repetida", unit = "m2", quantity = 1.0),
            ),
            current,
        ).good()
        assertEquals(listOf("a", "Soalho flutuante", 12.0, 750L, "c1"), edited[0].let { listOf(it.id, it.description, it.quantity, it.budgetUnitCents, it.contractLineId) })
        assertTrue(edited[1].id != "ghost" && edited[1].contractLineId == null, "an id nobody knows is a new line")
        assertTrue(edited[2].id != "a" && edited[2].contractLineId == null, "a second line can't take the first one's id or its contract line")
        assertNull(packageItemsFrom(listOf(PackageItemDraft(description = "x", quantity = 1.0, budgetUnitEur = 0.0)), emptyList()).good()[0].budgetUnitCents, "zero is no budget")
    }

    @Test
    fun `a package's lines refuse what is malformed`() {
        fun refused(vararg drafts: PackageItemDraft) = packageItemsFrom(drafts.toList(), emptyList()).bad()
        assertEquals("item_description_required:items", refused(PackageItemDraft(description = "  ", quantity = 1.0)))
        assertEquals("item_description_too_long:items", refused(PackageItemDraft(description = "x".repeat(301), quantity = 1.0)))
        assertEquals("item_unit_too_long:items", refused(PackageItemDraft(description = "x", unit = "y".repeat(21), quantity = 1.0)))
        assertEquals("invalid_quantity:items", refused(PackageItemDraft(description = "x", quantity = 0.0)))
        assertEquals("invalid_quantity:items", refused(PackageItemDraft(description = "x")))
        assertEquals("invalid_quantity:items", refused(PackageItemDraft(description = "x", quantity = Double.NaN)))
        assertEquals("invalid_quantity:items", refused(PackageItemDraft(description = "x", quantity = 2e9)))
        assertEquals("invalid_price:items", refused(PackageItemDraft(description = "x", quantity = 1.0, budgetUnitEur = -1.0)))
        assertEquals("too_many_items:items", packageItemsFrom(List(301) { PackageItemDraft(description = "x$it", quantity = 1.0) }, emptyList()).bad())
    }

    @Test
    fun `a package is its words and lines laid over what it was, and an omitted field keeps what is stored`() {
        val base = pack(item("a")).copy(notes = "Antigas", needBy = today)
        val kept = packageFrom(PackageDraft(), base).good()
        assertEquals(base, kept)
        val edited = packageFrom(PackageDraft(name = " Soalhos ", kind = "subcontract", needBy = "", notes = "Novas"), base).good()
        assertEquals(listOf("Soalhos", PackageKind.SUBCONTRACT, null, "Novas"), listOf(edited.name, edited.kind, edited.needBy, edited.notes))
        assertEquals("name_too_long:name", packageFrom(PackageDraft(name = "x".repeat(161)), base).bad())
        assertEquals("invalid_kind:kind", packageFrom(PackageDraft(kind = "other"), base).bad())
        assertEquals("invalid_date:needBy", packageFrom(PackageDraft(needBy = "amanhã"), base).bad())
        assertEquals("notes_too_long:null", packageFrom(PackageDraft(notes = "y".repeat(1001)), base).bad())
    }

    @Test
    fun `an offer prices lines of the package only, each once, and says nothing negative`() {
        val p = pack(item("a"), item("b"))
        fun offer(vararg lines: OfferLineDraft, lead: Int? = null, validUntil: String? = null) =
            offerFrom(OfferDraft(lines.toList(), lead, validUntil), p, "x", t0)
        val ok = offer(OfferLineDraft("a", 12.5), OfferLineDraft("b", null), lead = 14, validUntil = "2030-07-01").good()
        assertEquals(listOf("a" to 1250L), ok.lines.map { it.itemId to it.unitPriceCents }, "a line without a price is not priced")
        assertEquals(listOf(14, LocalDate.parse("2030-07-01")), listOf(ok.leadTimeDays, ok.validUntil))
        assertEquals("prices_required:lines", offer().bad())
        assertEquals("prices_required:lines", offer(OfferLineDraft("a", null)).bad())
        assertEquals("item_not_found:lines", offer(OfferLineDraft("zzz", 1.0)).bad())
        assertEquals("duplicate_item:lines", offer(OfferLineDraft("a", 1.0), OfferLineDraft("a", 2.0)).bad())
        assertEquals("invalid_price:lines", offer(OfferLineDraft("a", -0.01)).bad())
        assertEquals("invalid_price:lines", offer(OfferLineDraft("a", Double.POSITIVE_INFINITY)).bad())
        assertEquals("invalid_lead_time:leadTimeDays", offer(OfferLineDraft("a", 1.0), lead = -1).bad())
        assertEquals("invalid_lead_time:leadTimeDays", offer(OfferLineDraft("a", 1.0), lead = 3651).bad())
        assertEquals("invalid_date:validUntil", offer(OfferLineDraft("a", 1.0), validUntil = "breve").bad())
        assertEquals(0L, offer(OfferLineDraft("a", 0.0)).good().lines.single().unitPriceCents, "a free line is a price")
    }

    @Test
    fun `a delivery names lines of the order, none twice, on a day that has come`() {
        val o = order(OrderLine("l1", "a", "Soalho", "m2", 10.0, 500), OrderLine("l2", "b", "Rodapé", "ml", 30.0, 100))
        fun delivery(date: String? = "2030-06-15", vararg lines: DeliveryLineDraft) = deliveryFrom(DeliveryDraft(date, "GR 77", lines.toList()), o, "x", t0, today)
        val ok = delivery(lines = arrayOf(DeliveryLineDraft("l1", 4.0), DeliveryLineDraft("l2", 0.0))).good()
        assertEquals(listOf("l1" to 4.0), ok.lines.map { it.lineId to it.quantity }, "a line with nothing of it arrived is left out")
        assertEquals("GR 77", ok.reference)
        assertEquals("date_required:date", delivery(null, DeliveryLineDraft("l1", 1.0)).bad())
        assertEquals("invalid_date:date", delivery("hoje", DeliveryLineDraft("l1", 1.0)).bad())
        assertEquals("date_in_future:date", delivery("2030-06-16", DeliveryLineDraft("l1", 1.0)).bad())
        assertEquals("lines_required:lines", delivery().bad())
        assertEquals("lines_required:lines", delivery(lines = arrayOf(DeliveryLineDraft("l1", 0.0))).bad())
        assertEquals("line_not_found:lines", delivery(lines = arrayOf(DeliveryLineDraft("zzz", 1.0))).bad())
        assertEquals("duplicate_line:lines", delivery(lines = arrayOf(DeliveryLineDraft("l1", 1.0), DeliveryLineDraft("l1", 1.0))).bad())
        assertEquals("invalid_quantity:lines", delivery(lines = arrayOf(DeliveryLineDraft("l1", -1.0))).bad())
        assertEquals("reference_too_long:null", deliveryFrom(DeliveryDraft("2030-06-15", "r".repeat(81), listOf(DeliveryLineDraft("l1", 1.0))), o, "x", t0, today).bad())
        assertIs<Parsed.Good<Delivery>>(delivery("2030-01-01", DeliveryLineDraft("l1", 1.0)))
        assertEquals(DeliveryLine("l1", 1.0), delivery("2030-01-01", DeliveryLineDraft("l1", 1.0)).good().lines.single())
    }

    @Test
    fun `an invoice has a number, a day and an amount above zero`() {
        fun invoice(number: String? = "FT 15", date: String? = "2030-06-10", amount: Double? = 120.5) = invoiceFrom(InvoiceDraft(number, date, amount), "x", t0)
        val ok = invoice().good()
        assertEquals(listOf("FT 15", LocalDate.parse("2030-06-10"), 12_050L), listOf(ok.number, ok.date, ok.amountCents))
        assertEquals("number_required:number", invoice(number = " ").bad())
        assertEquals("number_too_long:number", invoice(number = "n".repeat(81)).bad())
        assertEquals("date_required:date", invoice(date = null).bad())
        assertEquals("invalid_date:date", invoice(date = "ontem").bad())
        assertEquals("amount_required:amountEur", invoice(amount = null).bad())
        assertEquals("invalid_amount:amountEur", invoice(amount = 0.0).bad())
        assertEquals("invalid_amount:amountEur", invoice(amount = -3.0).bad())
        assertEquals("invalid_amount:amountEur", invoice(amount = 2e8).bad())
    }

    @Test
    fun `an open order takes a stage, a day expected, notes and the day it was put to use`() {
        val base = order(OrderLine("l1", "a", "Soalho", "m2", 10.0, 500)).copy(stage = OrderStage.DRAWINGS, expectedOn = today, notes = "Antigas")
        assertEquals(OrderEdit(OrderStage.DRAWINGS, today, "Antigas", null), orderFrom(OrderDraft(), base).good(), "nothing said keeps it all")
        val edited = orderFrom(OrderDraft(stage = "dispatched", expectedOn = "", notes = "", installedOn = "2030-06-14"), base).good()
        assertEquals(OrderEdit(OrderStage.DISPATCHED, null, null, LocalDate.parse("2030-06-14")), edited)
        assertEquals("invalid_stage:stage", orderFrom(OrderDraft(stage = "lost"), base).bad())
        assertEquals("invalid_date:expectedOn", orderFrom(OrderDraft(expectedOn = "breve"), base).bad())
        assertEquals("notes_too_long:null", orderFrom(OrderDraft(notes = "y".repeat(1001)), base).bad())
    }
}
