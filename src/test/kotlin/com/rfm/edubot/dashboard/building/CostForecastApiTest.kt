package com.rfm.edubot.dashboard.building

import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.Reply
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A job's forecast: what is spent, what orders commit above their supplier's bills, and what the team says is still to come. */
class CostForecastApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("cost_forecast")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun costsOf(projectId: String) = "$api/projects/$projectId/costs"

    private fun remainingOf(projectId: String) = "${costsOf(projectId)}/remaining"

    private val Reply.forecast: JsonObject get() = obj["forecast"]!!.jsonObject

    private fun JsonObject.flag(name: String): Boolean = this[name]!!.jsonPrimitive.boolean

    private fun JsonObject.eurOrNull(name: String): Double? = if (this[name] == null || this[name] == JsonNull) null else eur(name)

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 21${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** An active project with a 15 000 € contract and a 10 000 € cost budget. */
    private suspend fun DashboardApi.budgeted(company: TestCompany, budget: Double? = 10_000.0): String =
        project(company) {
            put("status", "ACTIVE")
            budget?.let { put("costBudgetEur", it) }
            putJsonArray("contract") { addJsonObject { put("description", "Obra"); put("quantity", 1.0); put("unit", "vg"); put("unitPriceEur", 15_000.0) } }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** A package of 100 m³ of concrete bought from [supplierId] at [unitEur]: an open order of 100 × [unitEur]; returns the order's id. */
    private suspend fun DashboardApi.ordered(company: TestCompany, projectId: String, supplierId: String, unitEur: Double, name: String = "Estrutura"): String {
        val pack = company.post("$api/projects/$projectId/purchasing/packages") {
            put("name", name)
            putJsonArray("items") { addJsonObject { put("description", "Betão"); put("quantity", 100.0); put("unit", "m3") } }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        val packageId = pack.text("id")!!
        val itemId = pack.list("items").single().str("id")!!
        val asked = company.post("$api/purchasing/packages/$packageId/requests") { putJsonArray("supplierIds") { add(supplierId) } }
        assertEquals(HttpStatusCode.Created, asked.status, asked.toString())
        val requestId = asked.list("requests").single().str("id")!!
        val offered = company.put("$api/purchasing/requests/$requestId/offer") {
            putJsonArray("lines") { addJsonObject { put("itemId", itemId); put("unitPriceEur", unitEur) } }
        }
        assertEquals(HttpStatusCode.OK, offered.status, offered.toString())
        val awarded = company.post("$api/purchasing/packages/$packageId/award") {
            putJsonArray("choices") { addJsonObject { put("itemId", itemId); put("requestId", requestId) } }
        }
        assertEquals(HttpStatusCode.OK, awarded.status, awarded.toString())
        return company.get("$api/purchasing/packages/$packageId").list("orders").single().str("id")!!
    }

    private suspend fun DashboardApi.bill(company: TestCompany, supplierId: String, amount: Double, projectId: String) {
        val reply = company.post("/app/api/crm/payments") {
            put("supplierId", supplierId); put("dueDate", company.day(14)); put("projectId", projectId)
            putJsonArray("items") { addJsonObject { put("description", "Material"); put("quantity", 1.0); put("unitPriceEur", amount) } }
        }
        assertEquals(HttpStatusCode.Created, reply.status, reply.toString())
    }

    @Test
    fun `an order is committed until its supplier's bills catch up with it, so spent and committed never count a euro twice`() = dashboardApiTest(mongo) {
        val a = company()
        val id = budgeted(a)
        val betao = supplier(a, "Betão do Norte")
        val aco = supplier(a, "Aço Lusitano")
        ordered(a, id, betao, 50.0)

        // 5 000 € ordered and nothing billed: all of it is committed, the rest of the 10 000 € budget is still to come.
        val first = a.get(costsOf(id)).forecast
        assertEquals(listOf(0.0, 5_000.0, 5_000.0, 5_000.0), listOf("spentEur", "committedEur", "suggestedRemainingEur", "remainingEur").map(first::eur))
        assertEquals(listOf(10_000.0, 5_000.0, 0.0), listOf(first.eur("finalCostEur"), first.eur("finalMarginEur"), first.eur("deviationEur")), "15 000 € of contract less 10 000 € expected; on budget")
        assertEquals(false, first.flag("remainingTyped"))
        val row = first.list("committed").single()
        assertEquals(listOf("Betão do Norte", 5_000.0, 0.0, 5_000.0), listOf(row.str("name"), row.eur("orderedEur"), row.eur("billedEur"), row.eur("toComeEur")))

        // They bill 2 000 € on the project: it is spent, and only the 3 000 € above it is still committed.
        bill(a, betao, 2_000.0, id)
        val part = a.get(costsOf(id))
        assertEquals(2_000.0, part.eur("totalCostEur"), "the bill is a cost of the job")
        assertEquals(listOf(2_000.0, 3_000.0, 5_000.0, 10_000.0), listOf("spentEur", "committedEur", "remainingEur", "finalCostEur").map(part.forecast::eur))
        assertEquals(listOf(2_000.0, 3_000.0), part.forecast.list("committed").single().let { listOf(it.eur("billedEur"), it.eur("toComeEur")) })

        // A bill from someone with no order is spent and commits nothing.
        bill(a, aco, 700.0, id)
        val other = a.get(costsOf(id)).forecast
        assertEquals(listOf(2_700.0, 3_000.0, 4_300.0), listOf("spentEur", "committedEur", "remainingEur").map(other::eur))
        assertEquals(1, other.list("committed").size, "the steel supplier has no row: they have no order")

        // They bill more than was ordered: an extra, spent; nothing is left committed, and the budget has less to suggest.
        bill(a, betao, 3_600.0, id)
        val over = a.get(costsOf(id)).forecast
        assertEquals(listOf(6_300.0, 0.0, 3_700.0, 10_000.0), listOf("spentEur", "committedEur", "remainingEur", "finalCostEur").map(over::eur))
        assertEquals(0.0, over.list("committed").single().eur("toComeEur"))
    }

    @Test
    fun `what is still to come is typed in euros, zero is an answer, empty goes back to the suggestion, and nonsense is refused`() = dashboardApiTest(mongo) {
        val a = company()
        val id = budgeted(a)
        ordered(a, id, supplier(a, "Betão do Norte"), 50.0)

        // The team knows better: 1 000 € more to come, so the work is expected to cost 6 000 €: 4 000 € under its budget, leaving 9 000 € of the contract.
        val typed = a.put(remainingOf(id)) { put("remainingCostEur", 1_000.0) }
        assertEquals(HttpStatusCode.OK, typed.status, typed.toString())
        assertEquals(listOf(true, 1_000.0, 6_000.0, 9_000.0, -4_000.0), typed.forecast.let { listOf(it.flag("remainingTyped"), it.eur("remainingEur"), it.eur("finalCostEur"), it.eur("finalMarginEur"), it.eur("deviationEur")) })
        assertEquals(5_000.0, typed.forecast.eur("suggestedRemainingEur"), "the suggestion stays beside what was typed")
        assertEquals(1_000.0, a.get(costsOf(id)).forecast.eur("remainingEur"), "kept, not only answered")

        // Zero is a real answer: nothing more to come.
        val none = a.put(remainingOf(id)) { put("remainingCostEur", 0.0) }
        assertEquals(listOf(true, 0.0, 5_000.0), none.forecast.let { listOf(it.flag("remainingTyped"), it.eur("remainingEur"), it.eur("finalCostEur")) })

        // Nonsense is refused and leaves what was there.
        a.put(remainingOf(id)) { put("remainingCostEur", 250.0) }
        listOf(-1.0, 1e12).forEach { value ->
            val refused = a.put(remainingOf(id)) { put("remainingCostEur", value) }
            assertEquals(HttpStatusCode.BadRequest, refused.status, refused.toString())
            assertEquals("invalid_remaining", refused.error)
        }
        assertEquals(250.0, a.get(costsOf(id)).forecast.eur("remainingEur"))

        // Empty goes back to the suggestion.
        val back = a.put(remainingOf(id)) { put("remainingCostEur", JsonNull) }
        assertEquals(listOf(false, 5_000.0), back.forecast.let { listOf(it.flag("remainingTyped"), it.eur("remainingEur")) })

        // Another company's project is not found; one of the same company that does not exist neither.
        val b = company(name = "Outra Obra")
        assertEquals(HttpStatusCode.NotFound, b.put(remainingOf(id)) { put("remainingCostEur", 1.0) }.status)
        assertEquals(HttpStatusCode.NotFound, a.put(remainingOf(ObjectId().toHexString())) { put("remainingCostEur", 1.0) }.status)
    }

    @Test
    fun `a cancelled order and another project's order commit nothing, and without a budget nothing is suggested`() = dashboardApiTest(mongo) {
        val a = company()
        val id = budgeted(a, budget = null)
        val betao = supplier(a, "Betão do Norte")
        val aco = supplier(a, "Aço Lusitano")
        ordered(a, id, betao, 50.0)
        val steel = ordered(a, id, aco, 30.0, name = "Armaduras")
        val elsewhere = budgeted(a)
        ordered(a, elsewhere, betao, 10.0)

        val both = a.get(costsOf(id)).forecast
        assertEquals(8_000.0, both.eur("committedEur"), "5 000 € and 3 000 €; the other project's 1 000 € is not here")
        assertEquals(listOf(0.0, 8_000.0), listOf(both.eur("suggestedRemainingEur"), both.eur("finalCostEur")), "no budget: nothing is suggested, the forecast is what is known")
        assertTrue(both["budgetEur"] == null || both["budgetEur"] == JsonNull)
        assertEquals(null, both.eurOrNull("deviationEur"))

        assertEquals(HttpStatusCode.OK, a.post("$api/purchasing/orders/$steel/cancel").status)
        val cancelled = a.get(costsOf(id)).forecast
        assertEquals(5_000.0, cancelled.eur("committedEur"))
        assertEquals(listOf("Betão do Norte"), cancelled.list("committed").map { it.str("name") })
    }

    @Test
    fun `the forecast is for a company with purchasing, so without it the costs carry none and the answer is refused`() = dashboardApiTest(mongo) {
        val a = company(listOf(DashboardModules.PROJECTS)) // Payments would bring Suppliers with it
        val id = budgeted(a)
        val costs = a.get(costsOf(id))
        assertEquals(HttpStatusCode.OK, costs.status, costs.toString())
        assertTrue(costs.obj["forecast"] == null || costs.obj["forecast"] == JsonNull, "no purchasing, no forecast")
        assertEquals(HttpStatusCode.Forbidden, a.put(remainingOf(id)) { put("remainingCostEur", 100.0) }.status)
    }
}
