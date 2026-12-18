package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.PurchaseOrderWatch
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.tenant.TenantRepository
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Instant
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the hourly watch of purchase orders says: an order still open and not delivered in full the day after its
 * expected day is told once (an event for the activity log and for agents, and a bell for the admins); a new expected
 * day starts over; and what has arrived, been cancelled, has no day or belongs to a project that isn't being built is
 * left alone. Orders are expected in 2030, so the real today is far before them and only the clock the test gives the
 * watch moves.
 */
class PurchaseOrderWatchTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("purchase_order_watch")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun watchOn(tenants: TenantRepository, day: String) = PurchaseOrderWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }

    /** A package of 100 m² of one line, bought from a new supplier at 44 € and awarded: the id of the order that came of it. */
    private suspend fun DashboardApi.ordered(company: TestCompany, projectId: String, supplierName: String = "Pisos do Norte", expectedOn: String? = "2030-06-10"): String {
        val supplier = company.post("/app/api/crm/suppliers") { put("name", supplierName); put("phone", "+351 22${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!
        val pack = company.post("$api/projects/$projectId/purchasing/packages") {
            put("name", "Pavimentos")
            putJsonArray("items") { addJsonObject { put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2") } }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        val item = pack.list("items").single().str("id")!!
        val request = company.post("$api/purchasing/packages/${pack.text("id")}/requests") { putJsonArray("supplierIds") { add(supplier) } }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.list("requests").single().str("id")!!
        company.put("$api/purchasing/requests/$request/offer") { putJsonArray("lines") { addJsonObject { put("itemId", item); put("unitPriceEur", 44.0) } } }
            .also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
        company.post("$api/purchasing/packages/${pack.text("id")}/award") { putJsonArray("choices") { addJsonObject { put("itemId", item); put("requestId", request) } } }
            .also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
        val order = company.get("$api/purchasing/packages/${pack.text("id")}").list("orders").single().str("id")!!
        // An offer without a lead time promises no day, so an order only has one when the team gives it.
        if (expectedOn != null) {
            company.patch("$api/purchasing/orders/$order") { put("expectedOn", expectedOn) }.also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
        }
        return order
    }

    private suspend fun DashboardApi.deliver(company: TestCompany, orderId: String, quantity: Double) {
        val line = company.get("$api/purchasing/orders/$orderId").list("lines").single().str("id")!!
        company.post("$api/purchasing/orders/$orderId/deliveries") {
            put("date", company.day())
            putJsonArray("lines") { addJsonObject { put("lineId", line); put("quantity", quantity) } }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
    }

    @Test
    fun `an order the day after its expected day is told once, as late, to the admins, and not again as it gets later`() = dashboardApiTest(mongo) {
        val a = company()
        val project = project(a) { put("status", "ACTIVE") }.text("id")!!
        val order = ordered(a, project)
        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        suspend fun told() = events.timeline(tenant.id, SubjectRef(SubjectTypes.PURCHASE_ORDER, order)).filter { it.type == DomainEventTypes.PURCHASE_ORDER_LATE }

        assertEquals(0, watchOn(tenants, "2030-06-09").check(tenant), "before its day")
        assertEquals(0, watchOn(tenants, "2030-06-10").check(tenant), "on its day it is not late yet")
        assertEquals(0, told().size)

        assertEquals(1, watchOn(tenants, "2030-06-11").check(tenant), "the day after it is")
        assertEquals(0, watchOn(tenants, "2030-06-11").check(tenant), "said once, however often the watch looks")
        assertEquals(0, watchOn(tenants, "2030-06-25").check(tenant), "and not again as it gets later")

        val late = told().single()
        assertEquals(listOf("EC-001", "Pisos do Norte", "2030-06-10", "1"), listOf("number", "supplierName", "expectedOn", "daysLate").map { late.payload[it]!!.jsonPrimitive.content })
        assertEquals(1, late.related.count { it.type == SubjectTypes.SUPPLIER }, "it is in the supplier's history too")

        val bell = a.get("/app/api/notifications").list("items").single { it.str("kind") == "procurement_order_late" }["params"]!!.jsonObject
        assertEquals(listOf("EC-001", "Pisos do Norte", "1"), listOf("number", "supplier", "days").map { bell.str(it) })
        assertEquals(0, a.get("/app/api/notifications", a.memberToken).list("items").count { it.str("kind") == "procurement_order_late" }, "the admins hear, a member does not")
    }

    @Test
    fun `a new expected day starts over, a part delivery does not stop it, and what arrived, was cancelled or has no day is left alone`() = dashboardApiTest(mongo) {
        val a = company()
        val active = project(a) { put("status", "ACTIVE") }.text("id")!!
        val paused = project(a) { put("status", "ON_HOLD") }.text("id")!!
        val moved = ordered(a, active, "Fornecedor A")
        val part = ordered(a, active, "Fornecedor B")
        val whole = ordered(a, active, "Fornecedor C")
        val cancelled = ordered(a, active, "Fornecedor D")
        val noDay = ordered(a, active, "Fornecedor E", expectedOn = null)
        val onHold = ordered(a, paused, "Fornecedor F")
        deliver(a, part, 40.0)
        deliver(a, whole, 100.0)
        assertEquals(HttpStatusCode.OK, a.post("$api/purchasing/orders/$cancelled/cancel").status)
        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        suspend fun told(order: String) = events.timeline(tenant.id, SubjectRef(SubjectTypes.PURCHASE_ORDER, order)).count { it.type == DomainEventTypes.PURCHASE_ORDER_LATE }

        assertEquals(2, watchOn(tenants, "2030-06-11").check(tenant), "the one moved later and the one only part delivered; not what arrived in full, what was cancelled, what has no day, or the paused project's")
        assertEquals(listOf(1, 1, 0, 0, 0, 0), listOf(moved, part, whole, cancelled, noDay, onHold).map { told(it) })

        assertEquals(HttpStatusCode.OK, a.patch("$api/purchasing/orders/$moved") { put("expectedOn", "2030-06-30") }.status)
        assertEquals(0, watchOn(tenants, "2030-06-20").check(tenant), "a new day is a new promise: not late again until it passes")
        assertEquals(1, watchOn(tenants, "2030-07-01").check(tenant), "late for the new day, and only that order: the other was told for its own")
        assertEquals(listOf(2, 1), listOf(moved, part).map { told(it) })
        assertEquals(0, watchOn(tenants, "2030-07-01").check(tenant))

        assertEquals(HttpStatusCode.OK, a.patch("$api/purchasing/orders/$noDay") { put("expectedOn", "2030-06-01") }.status)
        deliver(a, part, 60.0)
        assertEquals(1, watchOn(tenants, "2030-07-02").check(tenant), "an order given a day in the past is late at the next look; the part delivered one that has now arrived in full is not")
        assertEquals(1, told(noDay))
        assertEquals(1, told(part))
    }
}
