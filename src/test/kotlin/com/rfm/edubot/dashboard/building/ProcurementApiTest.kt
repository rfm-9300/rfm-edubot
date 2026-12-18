package com.rfm.edubot.dashboard.building

import com.rfm.edubot.agents.runtime.AgentContextBuilder
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.Reply
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Clock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A project's purchasing over HTTP: packages of lines (typed, or made of contract lines), the suppliers asked for a
 * price and their offers, the comparison and the award, the company's approval limit and its rule about expired
 * papers, the orders an award issues, and the deliveries and invoices set against each, with what an agent run and the
 * activity log see of it all.
 */
class ProcurementApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("procurement_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun purchasingOf(projectId: String) = "$api/projects/$projectId/purchasing"

    private fun packs(projectId: String) = "${purchasingOf(projectId)}/packages"

    private fun packAt(packageId: String) = "$api/purchasing/packages/$packageId"

    private fun requestAt(requestId: String) = "$api/purchasing/requests/$requestId"

    private fun orderAt(orderId: String) = "$api/purchasing/orders/$orderId"

    private val settingsAt = "$api/purchasing/settings"

    private fun Reply.items(): List<JsonObject> = list("items")

    private fun Reply.requests(): List<JsonObject> = list("requests")

    private fun Reply.request(id: String): JsonObject = requests().single { it.str("id") == id }

    private fun Reply.orders(): List<JsonObject> = list("orders")

    private fun Reply.award(): JsonObject? = obj["award"] as? JsonObject

    private fun JsonObject.cents(name: String): Long = this[name]!!.jsonPrimitive.long

    private fun JsonObject.num(name: String): Double = this[name]!!.jsonPrimitive.double

    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

    private fun Reply.obj(name: String): JsonObject? = obj.obj(name)

    /** A number that may be null in the answer (a budget nobody gave, a limit nobody set). */
    private fun JsonObject.centsOrNull(name: String): Long? = this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long

    private fun JsonObject.flag(name: String): Boolean = this[name]!!.jsonPrimitive.content.toBoolean()

    private fun Reply.cents(name: String): Long = obj.cents(name)

    private fun Reply.flags(): List<String> = obj["flags"]!!.jsonArray.map { it.jsonPrimitive.content }

    private fun Reply.flag(name: String): Boolean = obj.flag(name)

    private suspend fun DashboardApi.newProject(company: TestCompany): String =
        project(company).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** A project with three contract lines (4 000 €, 300 € and 2 000 €: 6 300 €), and the id of each. */
    private suspend fun DashboardApi.projectWithContract(company: TestCompany): Pair<String, List<String>> {
        val id = project(company) {
            put("status", "ACTIVE")
            putJsonArray("contract") {
                addJsonObject { put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2"); put("unitPriceEur", 40.0) }
                addJsonObject { put("description", "Rodapé"); put("quantity", 60.0); put("unit", "ml"); put("unitPriceEur", 5.0) }
                addJsonObject { put("description", "Pintura"); put("quantity", 200.0); put("unit", "m2"); put("unitPriceEur", 10.0) }
            }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!
        return id to company.get("$api/projects/$id").list("contract").map { it.str("id")!! }
    }

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String = "Pisos do Norte"): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 22${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** A package of two lines (100 m² of Soalho, 60 ml of Rodapé) unless [lines] says others. */
    private suspend fun DashboardApi.newPackage(
        company: TestCompany,
        projectId: String,
        name: String = "Pavimentos",
        lines: List<Triple<String, Double, String>> = listOf(Triple("Soalho", 100.0, "m2"), Triple("Rodapé", 60.0, "ml")),
        body: JsonObjectBuilder.() -> Unit = {},
    ): Reply = company.post(packs(projectId)) {
        put("name", name)
        putJsonArray("items") { lines.forEach { (text, quantity, unit) -> addJsonObject { put("description", text); put("quantity", quantity); put("unit", unit) } } }
        body()
    }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private suspend fun DashboardApi.ask(company: TestCompany, packageId: String, vararg suppliers: String, body: JsonObjectBuilder.() -> Unit = {}): Reply =
        company.post("${packAt(packageId)}/requests") { putJsonArray("supplierIds") { suppliers.forEach { add(it) } }; body() }

    private suspend fun DashboardApi.offer(
        company: TestCompany, requestId: String, prices: List<Pair<String, Double?>>, lead: Int? = null, body: JsonObjectBuilder.() -> Unit = {},
    ): Reply = company.put("${requestAt(requestId)}/offer") {
        putJsonArray("lines") { prices.forEach { (item, price) -> addJsonObject { put("itemId", item); price?.let { put("unitPriceEur", it) } } } }
        lead?.let { put("leadTimeDays", it) }
        body()
    }

    private suspend fun DashboardApi.award(
        company: TestCompany, packageId: String, picks: Map<String, String>, token: String = company.token, body: JsonObjectBuilder.() -> Unit = {},
    ): Reply = company.post("${packAt(packageId)}/award", token) {
        putJsonArray("choices") { picks.forEach { (item, request) -> addJsonObject { put("itemId", item); put("requestId", request) } } }
        body()
    }

    /** What a supplier answers for the two lines of the default package; null is a line it did not price. */
    private class Bid(val supplier: String, val soalho: Double?, val rodape: Double?, val lead: Int? = null)

    /** A default package, asked of the suppliers of [bids] and answered by those that priced something. */
    private class Quoted(val pack: String, val soalho: String, val rodape: String, val requests: Map<String, String>, val suppliers: Map<String, String>)

    private suspend fun DashboardApi.quoted(
        company: TestCompany, projectId: String, vararg bids: Bid, name: String = "Pavimentos", reuse: Map<String, String> = emptyMap(),
    ): Quoted {
        val created = newPackage(company, projectId, name)
        val (soalho, rodape) = created.items().map { it.str("id")!! }
        val suppliers = bids.associate { it.supplier to (reuse[it.supplier] ?: supplier(company, it.supplier)) }
        val asked = ask(company, created.text("id")!!, *suppliers.values.toTypedArray())
        assertEquals(HttpStatusCode.Created, asked.status, asked.toString())
        val requests = asked.requests().associate { it.str("supplierName")!! to it.str("id")!! }
        bids.forEach { bid ->
            val prices = listOf(soalho to bid.soalho, rodape to bid.rodape).filter { it.second != null }
            if (prices.isNotEmpty()) assertEquals(HttpStatusCode.OK, offer(company, requests.getValue(bid.supplier), prices, bid.lead).status)
        }
        return Quoted(created.text("id")!!, soalho, rodape, requests, suppliers)
    }

    /** The orders an awarded package issued, by their supplier's name. */
    private suspend fun DashboardApi.ordersOf(company: TestCompany, packageId: String): Map<String, JsonObject> =
        company.get(packAt(packageId)).orders().associateBy { it.str("supplierName")!! }

    private suspend fun DashboardApi.eventTypes(company: TestCompany, type: String, id: String): List<String> =
        DomainEventLog(mongo).timeline(company.tenant.id, SubjectRef(type, id)).map { it.type }

    @Test
    fun `purchasing answers 403 without the projects or the suppliers module, 404 for another company's records, and refuses a malformed body`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        listOf(company(listOf(DashboardModules.CLIENTS, DashboardModules.PROJECTS)), company(listOf(DashboardModules.CLIENTS, DashboardModules.SUPPLIERS))).forEach { off ->
            assertEquals(HttpStatusCode.Forbidden, off.get(purchasingOf(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post(packs(missing)) { put("name", "x") }.status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${packs(missing)}/from-contract").status)
            assertEquals(HttpStatusCode.Forbidden, off.get(packAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.patch(packAt(missing)) { put("name", "x") }.status)
            assertEquals(HttpStatusCode.Forbidden, off.delete(packAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${packAt(missing)}/requests").status)
            assertEquals(HttpStatusCode.Forbidden, off.put("${requestAt(missing)}/offer").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${requestAt(missing)}/decline").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${requestAt(missing)}/link").status)
            assertEquals(HttpStatusCode.Forbidden, off.get("${requestAt(missing)}/link/email").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${packAt(missing)}/award").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${packAt(missing)}/approve").status)
            assertEquals(HttpStatusCode.Forbidden, off.get(orderAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.get("${orderAt(missing)}/pdf").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${orderAt(missing)}/deliveries").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${orderAt(missing)}/invoices").status)
            assertEquals(HttpStatusCode.Forbidden, off.get(settingsAt).status)
        }

        val a = company()
        val b = company()
        val project = newProject(a)
        val pack = newPackage(a, project).text("id")!!
        val vendor = supplier(a)
        val request = ask(a, pack, vendor).requests().single().str("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(purchasingOf(project)).status, "a project of another company is not found")
        assertEquals(HttpStatusCode.NotFound, b.post(packs(project)) { put("name", "x"); putJsonArray("items") { addJsonObject { put("description", "y"); put("quantity", 1.0) } } }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add("x") } }.status)
        assertEquals(HttpStatusCode.NotFound, b.get(packAt(pack)).status)
        assertEquals(HttpStatusCode.NotFound, b.patch(packAt(pack)) { put("name", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete(packAt(pack)).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${packAt(pack)}/requests") { putJsonArray("supplierIds") { add(vendor) } }.status)
        assertEquals(HttpStatusCode.NotFound, b.put("${requestAt(request)}/offer") { putJsonArray("lines") { } }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("${requestAt(request)}/decline").status)
        assertEquals(HttpStatusCode.NotFound, b.delete(requestAt(request)).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${packAt(pack)}/award") { putJsonArray("choices") { } }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("${packAt(pack)}/approve").status)
        assertEquals(HttpStatusCode.NotFound, b.post("${packAt(pack)}/reject").status)
        assertEquals("Pavimentos", a.get(packAt(pack)).text("name"), "and none of it touched the package")
        assertEquals(1, a.get(packAt(pack)).requests().size)
        assertEquals(HttpStatusCode.NotFound, a.get(packAt(missing)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(orderAt(missing)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(purchasingOf(missing)).status)
        assertEquals("invalid_id", a.get(packAt("not-an-id")).error)
        assertEquals("invalid_body", a.sendMalformed("POST", packs(project)).error)
        assertEquals("invalid_body", a.sendMalformed("PATCH", packAt(pack)).error)
        assertEquals("invalid_body", a.sendMalformed("POST", "${packAt(pack)}/requests").error)
        assertEquals("invalid_body", a.sendMalformed("PUT", "${requestAt(request)}/offer").error)
        assertEquals("invalid_body", a.sendMalformed("POST", "${packAt(pack)}/award").error)
        assertEquals("invalid_body", a.sendMalformed("PUT", settingsAt).error)
    }

    @Test
    fun `a package is numbered per company, refuses what is malformed, keeps a line's id when it is edited and goes only while nothing was ordered`() = dashboardApiTest(mongo) {
        val a = company()
        val b = company()
        val project = newProject(a)
        val created = newPackage(a, project, "  Pavimentos  ") {
            put("kind", "purchase"); put("needBy", a.day(30)); put("notes", "Entrega no piso 2")
        }
        assertEquals(listOf("PC-001", "Pavimentos", "PURCHASE", "TO_CONSULT", a.day(30), "Entrega no piso 2"), listOf("number", "name", "kind", "status", "needBy", "notes").map { created.text(it) })
        assertEquals(listOf(100.0, 60.0), created.items().map { it.num("quantity") })
        assertEquals("PC-002", newPackage(a, project, "Tintas").text("number"))
        assertEquals("PC-001", newPackage(b, newProject(b)).text("number"), "the other company counts its own")

        val withBudget = a.post(packs(project)) {
            put("name", "Com orçamento")
            putJsonArray("items") {
                addJsonObject { put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2"); put("budgetUnitEur", 12.5) }
                addJsonObject { put("description", "Cola"); put("quantity", 10.0); put("unit", "un") }
            }
        }
        assertEquals(125_000L, withBudget.cents("budgetCents"), "100 m² at 12,50 €; a line with no budget adds nothing")
        assertEquals(listOf(1250L, null), withBudget.items().map { it.centsOrNull("budgetUnitCents") })

        suspend fun refused(error: String, body: JsonObjectBuilder.() -> Unit) {
            val reply = a.post(packs(project), body = body)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error)
        }
        val one: JsonObjectBuilder.() -> Unit = { putJsonArray("items") { addJsonObject { put("description", "x"); put("quantity", 1.0) } } }
        refused("name_required") { one() }
        refused("name_required") { put("name", "  "); one() }
        refused("items_required") { put("name", "Sem linhas") }
        refused("items_required") { put("name", "Sem linhas"); putJsonArray("items") { } }
        refused("name_too_long") { put("name", "x".repeat(161)); one() }
        refused("invalid_kind") { put("name", "x"); put("kind", "OTHER"); one() }
        refused("invalid_date") { put("name", "x"); put("needBy", "breve"); one() }
        refused("notes_too_long") { put("name", "x"); put("notes", "y".repeat(1001)); one() }
        refused("item_description_required") { put("name", "x"); putJsonArray("items") { addJsonObject { put("description", " "); put("quantity", 1.0) } } }
        refused("invalid_quantity") { put("name", "x"); putJsonArray("items") { addJsonObject { put("description", "y"); put("quantity", 0.0) } } }
        refused("invalid_quantity") { put("name", "x"); putJsonArray("items") { addJsonObject { put("description", "y") } } }
        refused("invalid_price") { put("name", "x"); putJsonArray("items") { addJsonObject { put("description", "y"); put("quantity", 1.0); put("budgetUnitEur", -2.0) } } }
        refused("too_many_items") { put("name", "x"); putJsonArray("items") { repeat(301) { n -> addJsonObject { put("description", "Linha $n"); put("quantity", 1.0) } } } }
        assertEquals(3, a.get(purchasingOf(project)).list("packages").size, "none of the refused ones was kept")

        val id = created.text("id")!!
        val soalho = created.items()[0].str("id")!!
        val renamed = a.patch(packAt(id)) { put("name", "Soalhos"); put("needBy", "") }
        assertEquals(listOf("Soalhos", null, 2), listOf(renamed.text("name"), renamed.text("needBy"), renamed.items().size), "an edit without lines keeps them, and an empty day clears")
        val edited = a.patch(packAt(id)) {
            putJsonArray("items") {
                addJsonObject { put("id", soalho); put("description", "Soalho flutuante"); put("quantity", 120.0); put("unit", "m2") }
                addJsonObject { put("description", "Cola"); put("quantity", 10.0); put("unit", "un") }
            }
        }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals(soalho, edited.items()[0].str("id"), "the line sent back with its id keeps it")
        assertEquals(listOf("Soalho flutuante", "Cola"), edited.items().map { it.str("description")!! }, "and the one left out is gone")
        assertNotEquals(created.items()[1].str("id"), edited.items()[1].str("id"))
        val same = a.patch(packAt(id)) { put("name", "Soalhos") }
        assertEquals(edited.text("updatedAt"), same.text("updatedAt"), "an edit that changes nothing writes nothing")
        assertEquals("items_required", a.patch(packAt(id)) { putJsonArray("items") { } }.error)
        assertEquals("name_required", a.patch(packAt(id)) { put("name", " ") }.error)
        assertEquals("invalid_kind", a.patch(packAt(id)) { put("kind", "x") }.error)
        assertEquals(HttpStatusCode.NotFound, a.patch(packAt(ObjectId().toHexString())) { put("name", "x") }.status)

        val vendor = supplier(a)
        val request = ask(a, id, vendor).requests().single().str("id")!!
        assertEquals(HttpStatusCode.OK, a.delete(packAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, a.delete(packAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(packAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, a.put("${requestAt(request)}/offer") { putJsonArray("lines") { } }.status, "the requests made for it went with it")
        assertEquals(listOf(DomainEventTypes.PURCHASE_PACKAGE_DELETED), eventTypes(a, SubjectTypes.PURCHASE_PACKAGE, id).take(1))
    }

    @Test
    fun `a package can be made of contract lines, each in one package only, and the contract's coverage follows`() = dashboardApiTest(mongo) {
        val a = company()
        val (project, lines) = projectWithContract(a)
        val before = a.get(purchasingOf(project)).obj["coverage"]!!.jsonObject
        assertEquals(listOf<Any>(630_000L, 0L, 3, 0, 3), listOf(before.cents("contractCents"), before.cents("coveredCents"), before.int("lines"), before.int("coveredLines"), before.list("uncovered").size))
        assertEquals(listOf("Soalho", "Rodapé", "Pintura"), before.list("uncovered").map { it.str("description")!! })

        assertEquals("lines_required", a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { } }.error)
        assertEquals("lines_required", a.post("${packs(project)}/from-contract").error)
        assertEquals("line_not_found", a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add("nope") } }.error)
        assertEquals("invalid_kind", a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[0]) }; put("kind", "x") }.error)
        assertEquals("name_too_long", a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[0]) }; put("name", "x".repeat(161)) }.error)
        assertEquals(0, a.get(purchasingOf(project)).list("packages").size, "none of the refused ones was kept")

        val made = a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[0]); add(lines[1]) }; put("kind", "subcontract") }
        assertEquals(HttpStatusCode.Created, made.status, made.toString())
        assertEquals(listOf("PC-001", "Soalho", "SUBCONTRACT"), listOf(made.text("number"), made.text("name"), made.text("kind")), "named after its first line unless told")
        assertEquals(listOf("Soalho" to 100.0, "Rodapé" to 60.0), made.items().map { it.str("description")!! to it.num("quantity") })
        assertEquals(lines.take(2), made.items().map { it.str("contractLineId")!! }, "each line remembers the contract line it buys")
        assertEquals(0L, made.cents("budgetCents"), "the contract's price is what the client pays, not what the line may cost")

        val covered = a.get(purchasingOf(project)).obj["coverage"]!!.jsonObject
        assertEquals(listOf<Any>(430_000L, 2, 1), listOf(covered.cents("coveredCents"), covered.int("coveredLines"), covered.list("uncovered").size))
        assertEquals(68.25, covered.num("pct"), 0.01, "by value: 4 300 € of 6 300 €")
        assertEquals("Pintura", covered.list("uncovered").single().str("description"))

        val named = a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[2]) }; put("name", "  Pinturas  ") }
        assertEquals(listOf("PC-002", "Pinturas", "PURCHASE"), listOf(named.text("number"), named.text("name"), named.text("kind")))
        assertEquals(100.0, a.get(purchasingOf(project)).obj["coverage"]!!.jsonObject.num("pct"), 0.001)

        val taken = a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[1]) } }
        assertEquals(HttpStatusCode.Conflict, taken.status, taken.toString())
        assertEquals(listOf("line_already_in_package", lines[1]), listOf(taken.error, taken.detail))
        // Taking a line out of its package gives it back to the contract.
        val soalhoLine = made.items()[0]
        val trimmed = a.patch(packAt(made.text("id")!!)) { putJsonArray("items") { addJsonObject { put("id", soalhoLine.str("id")!!); put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2") } } }
        assertEquals(listOf(lines[0]), trimmed.items().map { it.str("contractLineId")!! }, "a line edited keeps its link")
        val after = a.get(purchasingOf(project)).obj["coverage"]!!.jsonObject
        assertEquals(listOf("Rodapé"), after.list("uncovered").map { it.str("description")!! })
        assertEquals(HttpStatusCode.Created, a.post("${packs(project)}/from-contract") { putJsonArray("lineIds") { add(lines[1]) } }.status, "and it can be put in another package")
    }

    @Test
    fun `suppliers are asked once each, answer with an offer or a refusal, and can be taken off the list until the package is awarded`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val pack = newPackage(a, project)
        val id = pack.text("id")!!
        val (soalho, rodape) = pack.items().map { it.str("id")!! }
        val norte = supplier(a, "Pisos do Norte")
        val sul = supplier(a, "Madeiras do Sul")

        val asked = ask(a, id, norte, sul) { put("replyBy", a.day(-1)) }
        assertEquals(HttpStatusCode.Created, asked.status, asked.toString())
        assertEquals("CONSULTING", asked.text("status"))
        assertEquals(listOf("Madeiras do Sul", "Pisos do Norte"), asked.requests().map { it.str("supplierName")!! }.sorted())
        val rows = asked.requests()
        assertEquals(listOf("SENT"), rows.map { it.str("status") }.distinct())
        assertEquals(listOf(a.day(-1)), rows.map { it.str("replyBy") }.distinct())
        assertEquals(listOf("true"), rows.map { it.str("overdue") }.distinct(), "unanswered after the day it was asked to answer by")
        assertTrue(rows.all { it["offer"] is JsonNull }, "nothing answered yet")
        assertEquals(listOf(DomainEventTypes.PURCHASE_PACKAGE_CONSULTED), eventTypes(a, SubjectTypes.PURCHASE_PACKAGE, id).take(1))

        val nova = supplier(a, "Tintas Novas")
        val more = ask(a, id, norte, nova)
        assertEquals(HttpStatusCode.Created, more.status, more.toString())
        assertEquals(3, more.requests().size, "the supplier already asked was left as it was, and the new one added")
        val again = ask(a, id, norte, sul)
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals("already_asked", again.error)
        assertEquals(HttpStatusCode.BadRequest, ask(a, id).status)
        assertEquals("suppliers_required", ask(a, id).error)
        assertEquals("supplier_not_found", ask(a, id, ObjectId().toHexString()).error)
        assertEquals("supplier_not_found", ask(a, id, "nope").error)
        assertEquals("invalid_date", ask(a, id, nova) { put("replyBy", "breve") }.error)
        val retired = supplier(a, "Fechou")
        assertEquals(HttpStatusCode.OK, a.post("/app/api/crm/suppliers/$retired/archive").status)
        assertEquals("supplier_archived", ask(a, id, retired).error, "an archived supplier is not asked")
        assertEquals(HttpStatusCode.NotFound, ask(a, ObjectId().toHexString(), norte).status)

        val request = more.requests().single { it.str("supplierName") == "Pisos do Norte" }.str("id")!!
        val received = offer(a, request, listOf(soalho to 12.5, rodape to null), lead = 14) {
            put("validUntil", a.day(30)); put("exclusions", "Transporte"); put("notes", "Preço para 100 m² ou mais")
        }
        assertEquals(HttpStatusCode.OK, received.status, received.toString())
        assertEquals("OFFERS_IN", received.text("status"))
        val answered = received.request(request)
        assertEquals("RECEIVED", answered.str("status"))
        val priced = answered.obj("offer")!!
        assertEquals(listOf(1, false), listOf(priced.int("priced"), priced["complete"]!!.jsonPrimitive.content.toBoolean()), "it priced one of the two lines")
        assertEquals(125_000L, priced.cents("totalCents"), "100 m² at 12,50 €")
        assertEquals(listOf(14, a.day(30), "Transporte", "Preço para 100 m² ou mais", "TEAM"), listOf(priced.int("leadTimeDays"), priced.str("validUntil"), priced.str("exclusions"), priced.str("notes"), priced.str("via")))
        assertTrue(priced.str("receivedBy")!!.startsWith("admin-"), "who typed it in")
        assertEquals(listOf(DomainEventTypes.PURCHASE_PACKAGE_OFFER_RECEIVED), eventTypes(a, SubjectTypes.PURCHASE_PACKAGE, id).take(1))

        val whole = offer(a, request, listOf(soalho to 12.0, rodape to 3.5))
        assertEquals(true, whole.request(request).obj("offer")!!["complete"]!!.jsonPrimitive.content.toBoolean(), "a new offer replaces the old one whole")
        assertEquals(141_000L, whole.request(request).obj("offer")!!.cents("totalCents"), "100 m² at 12 € and 60 ml at 3,50 €")
        assertTrue(whole.request(request).obj("offer")!!["leadTimeDays"] is JsonNull, "what it didn't say again is gone")

        suspend fun badOffer(error: String, prices: List<Pair<String, Double?>>, body: JsonObjectBuilder.() -> Unit = {}) {
            val reply = offer(a, request, prices, body = body)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error)
        }
        badOffer("prices_required", emptyList())
        badOffer("prices_required", listOf(soalho to null))
        badOffer("item_not_found", listOf("nope" to 1.0))
        badOffer("duplicate_item", listOf(soalho to 1.0, soalho to 2.0))
        badOffer("invalid_price", listOf(soalho to -1.0))
        badOffer("invalid_lead_time", listOf(soalho to 1.0)) { put("leadTimeDays", -2) }
        badOffer("invalid_date", listOf(soalho to 1.0)) { put("validUntil", "breve") }
        badOffer("exclusions_too_long", listOf(soalho to 1.0)) { put("exclusions", "y".repeat(1001)) }
        assertEquals(HttpStatusCode.NotFound, offer(a, ObjectId().toHexString(), listOf(soalho to 1.0)).status)
        assertEquals(141_000L, a.get(packAt(id)).request(request).obj("offer")!!.cents("totalCents"), "none of the refused ones was kept")

        val declined = a.post("${requestAt(request)}/decline") { put("note", "Sem stock") }
        assertEquals(HttpStatusCode.OK, declined.status, declined.toString())
        assertEquals(listOf("DECLINED", "Sem stock"), listOf(declined.request(request).str("status"), declined.request(request).str("declinedNote")))
        assertTrue(declined.request(request)["offer"] is JsonNull, "a refusal drops the offer it replaces")
        assertEquals("CONSULTING", declined.text("status"))
        assertEquals("note_too_long", a.post("${requestAt(request)}/decline") { put("note", "y".repeat(1001)) }.error)
        val back = offer(a, request, listOf(soalho to 11.0))
        assertEquals(listOf("RECEIVED", "OFFERS_IN"), listOf(back.request(request).str("status"), back.text("status")), "a supplier that said no can still send a price")
        assertTrue(back.request(request)["declinedNote"] is JsonNull)

        assertEquals(HttpStatusCode.OK, a.delete(requestAt(request)).status)
        assertEquals(HttpStatusCode.NotFound, a.delete(requestAt(request)).status)
        assertEquals(2, a.get(packAt(id)).requests().size)

        // One package takes at most twenty suppliers.
        val crowded = newPackage(a, project, "Muitos").text("id")!!
        val twenty = (1..20).map { supplier(a, "Fornecedor $it") }
        assertEquals(HttpStatusCode.Created, ask(a, crowded, *twenty.toTypedArray()).status)
        assertEquals("too_many_suppliers", ask(a, crowded, supplier(a, "O vigésimo primeiro")).error)
    }

    @Test
    fun `the offers are set side by side, an award needs a received price for every line, and it issues one order per supplier it chose`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val q = quoted(a, project, Bid("Pisos do Norte", 10.0, 3.0), Bid("Madeiras do Sul", 9.0, 4.0, lead = 20), Bid("Só Soalhos", 8.5, null), Bid("Calado", null, null))
        val before = a.get(packAt(q.pack))
        val norte = q.requests.getValue("Pisos do Norte")
        val sul = q.requests.getValue("Madeiras do Sul")
        val parcial = q.requests.getValue("Só Soalhos")
        val calado = q.requests.getValue("Calado")
        val cheapest = before.obj["cheapest"]!!.jsonObject
        assertEquals(listOf(parcial, norte), listOf(cheapest[q.soalho]!!.jsonPrimitive.content, cheapest[q.rodape]!!.jsonPrimitive.content), "the lowest price for each line, among the offers that priced it")
        assertEquals(listOf(3, 1), listOf(before.requests().count { it.str("status") == "RECEIVED" }, before.requests().count { it.str("status") == "SENT" }))
        assertEquals(3, before.int("recommendedOffers"))

        suspend fun refused(error: String, detail: String?, picks: Map<String, String>) {
            val reply = award(a, q.pack, picks)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(listOf(error, detail), listOf(reply.error, reply.detail))
        }
        refused("item_not_chosen", q.soalho, emptyMap())
        refused("item_not_chosen", q.rodape, mapOf(q.soalho to sul))
        refused("offer_not_priced", q.rodape, mapOf(q.soalho to sul, q.rodape to parcial))
        refused("offer_not_priced", q.soalho, mapOf(q.soalho to calado, q.rodape to norte))
        refused("item_not_found", "choices", mapOf("nope" to sul))
        refused("request_not_found", "choices", mapOf(q.soalho to ObjectId().toHexString(), q.rodape to norte))
        refused("request_not_found", "choices", mapOf(q.soalho to "nope", q.rodape to norte))
        val twice = a.post("${packAt(q.pack)}/award") {
            putJsonArray("choices") {
                addJsonObject { put("itemId", q.soalho); put("requestId", sul) }
                addJsonObject { put("itemId", q.soalho); put("requestId", norte) }
            }
        }
        assertEquals("duplicate_item", twice.error)
        assertEquals("note_too_long", award(a, q.pack, mapOf(q.soalho to sul, q.rodape to norte)) { put("note", "y".repeat(1001)) }.error)
        assertNull(a.get(packAt(q.pack)).award(), "none of the refused ones was kept")

        val awarded = award(a, q.pack, mapOf(q.soalho to sul, q.rodape to norte)) { put("note", "Melhor prazo no soalho") }
        assertEquals(HttpStatusCode.OK, awarded.status, awarded.toString())
        assertEquals("AWARDED", awarded.text("status"))
        val award = awarded.award()!!
        assertEquals(listOf("APPROVED", 108_000L, "Melhor prazo no soalho"), listOf(award.str("status"), award.cents("totalCents"), award.str("note")), "100 m² at 9 € and 60 ml at 3 €")
        assertTrue(award.str("proposedBy")!!.startsWith("admin-") && award.str("decidedBy") == award.str("proposedBy"), "nobody's approval was needed: the one who awarded decided")
        val orders = ordersOf(a, q.pack)
        assertEquals(setOf("Madeiras do Sul", "Pisos do Norte"), orders.keys, "one order for each supplier that won a line")
        assertEquals(listOf(90_000L, 18_000L), listOf(orders.getValue("Madeiras do Sul").cents("totalCents"), orders.getValue("Pisos do Norte").cents("totalCents")))
        assertEquals(setOf("EC-001", "EC-002"), orders.values.map { it.str("number")!! }.toSet())

        val sulOrder = a.get(orderAt(orders.getValue("Madeiras do Sul").str("id")!!))
        assertEquals(listOf("Soalho", 100.0, "m2", 900L, 90_000L), sulOrder.list("lines").single().let { listOf(it.str("description"), it.num("quantity"), it.str("unit"), it.cents("unitPriceCents"), it.cents("totalCents")) })
        assertEquals(listOf(a.day(20), "ORDERED", "OPEN", "NONE", "PURCHASE"), listOf(sulOrder.text("expectedOn"), sulOrder.text("state"), sulOrder.text("status"), sulOrder.text("delivery"), sulOrder.text("kind")), "its offer's lead time gives the day it is expected")
        val norteOrder = a.get(orderAt(orders.getValue("Pisos do Norte").str("id")!!))
        assertEquals(listOf("Rodapé", 60.0, 300L), norteOrder.list("lines").single().let { listOf(it.str("description"), it.num("quantity"), it.cents("unitPriceCents")) })
        assertNull(norteOrder.text("expectedOn"), "an offer without a lead time promises no day")
        assertEquals(listOf("Pavimentos", "PC-001"), listOf(norteOrder.text("packageName"), norteOrder.text("packageNumber")))

        // Once awarded the package is settled: its lines and its suppliers don't move.
        assertEquals("already_awarded", award(a, q.pack, mapOf(q.soalho to sul, q.rodape to norte)).error)
        assertEquals(HttpStatusCode.Conflict, award(a, q.pack, mapOf(q.soalho to sul, q.rodape to norte)).status)
        assertEquals("already_awarded", ask(a, q.pack, supplier(a, "Tarde")).error)
        assertEquals("already_awarded", offer(a, norte, listOf(q.rodape to 1.0)).error)
        assertEquals("already_awarded", a.post("${requestAt(norte)}/decline").error)
        assertEquals("already_awarded", a.delete(requestAt(norte)).error)
        assertEquals("package_locked", a.patch(packAt(q.pack)) { putJsonArray("items") { addJsonObject { put("description", "Outra"); put("quantity", 1.0) } } }.error)
        assertEquals("package_locked", a.patch(packAt(q.pack)) { put("kind", "subcontract") }.error)
        assertEquals("Soalhos", a.patch(packAt(q.pack)) { put("name", "Soalhos"); put("needBy", a.day(40)) }.text("name"), "its words can still be corrected")
        assertEquals("has_orders", a.delete(packAt(q.pack)).error)
        assertEquals(HttpStatusCode.Conflict, a.delete(packAt(q.pack)).status)

        val types = eventTypes(a, SubjectTypes.PURCHASE_PACKAGE, q.pack)
        assertTrue(listOf(DomainEventTypes.PURCHASE_PACKAGE_AWARDED, DomainEventTypes.PURCHASE_PACKAGE_OFFER_RECEIVED, DomainEventTypes.PURCHASE_PACKAGE_CONSULTED, DomainEventTypes.PURCHASE_PACKAGE_CREATED).all { it in types }, types.toString())
        val issued = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PURCHASE_ORDER, orders.getValue("Madeiras do Sul").str("id")!!))
        assertEquals(listOf(DomainEventTypes.PURCHASE_ORDER_ISSUED), issued.map { it.type })
    }

    @Test
    fun `an award above the company's approval limit waits for an admin, who approves it or sends it back with a reason`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        assertEquals(HttpStatusCode.Forbidden, a.put(settingsAt, a.memberToken) { put("approvalLimitEur", 500.0) }.status)
        assertEquals("not_allowed", a.put(settingsAt, a.memberToken) { put("approvalLimitEur", 500.0) }.error)
        assertNull(a.get(settingsAt).obj.centsOrNull("approvalLimitCents"), "a company starts with no limit")
        val limited = a.put(settingsAt) { put("approvalLimitEur", 500.0) }
        assertEquals(HttpStatusCode.OK, limited.status, limited.toString())
        assertEquals(50_000L, limited.cents("approvalLimitCents"))
        assertTrue(limited.text("updatedBy")!!.startsWith("admin-"))
        assertEquals(50_000L, a.get(settingsAt, a.memberToken).cents("approvalLimitCents"), "everyone can read the rule")
        assertEquals("invalid_limit", a.put(settingsAt) { put("approvalLimitEur", -1.0) }.error)
        assertEquals("invalid_limit", a.put(settingsAt) { put("approvalLimitEur", 1e9) }.error)
        assertEquals(50_000L, a.put(settingsAt) { put("blockExpiredDocuments", false) }.cents("approvalLimitCents"), "what is left out stays")

        val q = quoted(a, project, Bid("Pisos do Norte", 10.0, 3.0), Bid("Madeiras do Sul", 9.0, 4.0))
        val picks = mapOf(q.soalho to q.requests.getValue("Madeiras do Sul"), q.rodape to q.requests.getValue("Pisos do Norte"))
        val proposed = award(a, q.pack, picks, a.memberToken)
        assertEquals(HttpStatusCode.OK, proposed.status, proposed.toString())
        assertEquals(listOf("IN_APPROVAL", "PROPOSED", 108_000L), listOf(proposed.text("status"), proposed.award()!!.str("status"), proposed.award()!!.cents("totalCents")))
        assertTrue(proposed.award()!!.str("proposedBy")!!.startsWith("member-"))
        assertTrue(proposed.award()!!["decidedBy"] is JsonNull)
        assertEquals(0, proposed.orders().size, "no order yet: nobody with the authority has said yes")
        assertEquals(listOf(DomainEventTypes.PURCHASE_PACKAGE_AWARD_PROPOSED), eventTypes(a, SubjectTypes.PURCHASE_PACKAGE, q.pack).take(1))
        val bell = a.get("/app/api/notifications").list("items").single { it.str("kind") == "procurement_approval_needed" }
        assertEquals(listOf("PC-001", "Pavimentos"), listOf("number", "name").map { bell.obj("params")!!.str(it) })
        assertEquals(0, a.get("/app/api/notifications", a.memberToken).list("items").count { it.str("kind") == "procurement_approval_needed" }, "the admins hear, a member does not")

        assertEquals("already_awarded", award(a, q.pack, picks, a.memberToken).error, "a proposal stands until it is decided")
        assertEquals("already_awarded", offer(a, q.requests.getValue("Pisos do Norte"), listOf(q.rodape to 1.0)).error, "and the offers it was made on stay as they are")
        assertEquals(HttpStatusCode.Forbidden, a.post("${packAt(q.pack)}/approve", a.memberToken).status)
        assertEquals(HttpStatusCode.Forbidden, a.post("${packAt(q.pack)}/reject", a.memberToken) { put("reason", "x") }.status)
        assertEquals("not_allowed", a.post("${packAt(q.pack)}/approve", a.memberToken).error)

        val rejected = a.post("${packAt(q.pack)}/reject") { put("reason", "Pedir mais uma proposta") }
        assertEquals(HttpStatusCode.OK, rejected.status, rejected.toString())
        assertEquals(listOf("OFFERS_IN", null), listOf(rejected.text("status"), rejected.award()?.str("status")), "back to the offers, free to be awarded again")
        val why = rejected.obj("rejection")!!
        assertEquals(listOf("Pedir mais uma proposta", 108_000L), listOf(why.str("reason"), why.cents("totalCents")))
        assertTrue(why.str("by")!!.startsWith("admin-") && why.str("proposedBy")!!.startsWith("member-"))
        assertEquals("not_proposed", a.post("${packAt(q.pack)}/reject").error)
        assertEquals("not_proposed", a.post("${packAt(q.pack)}/approve").error)

        // Proposed again, the old rejection is cleared; approved, the award issues its orders.
        val again = award(a, q.pack, picks, a.memberToken)
        assertEquals(listOf("IN_APPROVAL", true), listOf(again.text("status"), again.obj["rejection"] is JsonNull), "a new proposal clears the old rejection")
        assertEquals("reason_too_long", a.post("${packAt(q.pack)}/reject") { put("reason", "y".repeat(501)) }.error)
        val approved = a.post("${packAt(q.pack)}/approve")
        assertEquals(HttpStatusCode.OK, approved.status, approved.toString())
        assertEquals(listOf("AWARDED", "APPROVED"), listOf(approved.text("status"), approved.award()!!.str("status")))
        assertTrue(approved.award()!!.str("decidedBy")!!.startsWith("admin-") && approved.award()!!.str("proposedBy")!!.startsWith("member-"), "who proposed and who decided are both kept")
        assertEquals(2, approved.orders().size)
        assertEquals("not_proposed", a.post("${packAt(q.pack)}/approve").error, "once")

        // Within the limit anyone awards; above it an admin does without waiting.
        val cheap = quoted(a, project, Bid("Barato", 2.0, 1.0), name = "Pequeno")
        val direct = award(a, cheap.pack, mapOf(cheap.soalho to cheap.requests.getValue("Barato"), cheap.rodape to cheap.requests.getValue("Barato")), a.memberToken)
        assertEquals(listOf("AWARDED", "APPROVED", 26_000L), listOf(direct.text("status"), direct.award()!!.str("status"), direct.award()!!.cents("totalCents")), "260 €, within the limit")
        assertTrue(direct.award()!!.str("decidedBy")!!.startsWith("member-"))
        val big = quoted(a, project, Bid("Caro", 10.0, 3.0), name = "Grande")
        val byAdmin = award(a, big.pack, mapOf(big.soalho to big.requests.getValue("Caro"), big.rodape to big.requests.getValue("Caro")))
        assertEquals(listOf("AWARDED", "APPROVED"), listOf(byAdmin.text("status"), byAdmin.award()!!.str("status")), "an admin's award is final whatever it comes to")

        assertNull(a.put(settingsAt) { put("approvalLimitEur", 0.0) }.obj.centsOrNull("approvalLimitCents"), "zero takes the limit away")
        val free = quoted(a, project, Bid("Livre", 10.0, 3.0), name = "Livre")
        assertEquals("AWARDED", award(a, free.pack, mapOf(free.soalho to free.requests.getValue("Livre"), free.rodape to free.requests.getValue("Livre")), a.memberToken).text("status"), "without a limit nothing waits")
    }

    @Test
    fun `an expired paper of a chosen supplier has to be acknowledged, or blocks the award when the company says so`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val q = quoted(a, project, Bid("Pisos do Norte", 10.0, 3.0), Bid("Madeiras do Sul", 9.0, 4.0))
        val sul = q.suppliers.getValue("Madeiras do Sul")
        val expired = a.form("POST", "$api/suppliers/$sul/documents", mapOf("title" to "Seguro de responsabilidade civil", "kind" to "INSURANCE", "expiresOn" to a.day(-3)))
        assertEquals(HttpStatusCode.Created, expired.status, expired.toString())
        a.form("POST", "$api/suppliers/${q.suppliers.getValue("Pisos do Norte")}/documents", mapOf("title" to "Alvará", "kind" to "LICENCE", "expiresOn" to a.day(20)))
        val shown = a.get(packAt(q.pack))
        assertEquals(listOf(1, 0), shown.requests().single { it.str("supplierName") == "Madeiras do Sul" }.let { listOf(it.int("expiredDocuments"), it.int("expiringDocuments")) })
        assertEquals(listOf(0, 1), shown.requests().single { it.str("supplierName") == "Pisos do Norte" }.let { listOf(it.int("expiredDocuments"), it.int("expiringDocuments")) }, "a paper that ends soon is told, and doesn't stop anything")

        val picks = mapOf(q.soalho to q.requests.getValue("Madeiras do Sul"), q.rodape to q.requests.getValue("Pisos do Norte"))
        val stopped = award(a, q.pack, picks)
        assertEquals(HttpStatusCode.Conflict, stopped.status, stopped.toString())
        assertEquals(listOf("supplier_documents_expired", sul), listOf(stopped.error, stopped.detail))
        assertNull(a.get(packAt(q.pack)).award(), "nothing was awarded")
        val clean = award(a, q.pack, mapOf(q.soalho to q.requests.getValue("Pisos do Norte"), q.rodape to q.requests.getValue("Pisos do Norte")))
        assertEquals("APPROVED", clean.award()!!.str("status"), "a supplier with nothing expired is chosen without any question")

        val other = quoted(a, project, Bid("Pisos do Norte 2", 10.0, 3.0), Bid("Madeiras do Sul 2", 9.0, 4.0), name = "Segundo")
        a.form("POST", "$api/suppliers/${other.suppliers.getValue("Madeiras do Sul 2")}/documents", mapOf("title" to "Seguro", "expiresOn" to a.day(-1)))
        val otherPicks = mapOf(other.soalho to other.requests.getValue("Madeiras do Sul 2"), other.rodape to other.requests.getValue("Pisos do Norte 2"))
        val knowingly = award(a, other.pack, otherPicks) { put("acknowledgeExpired", true) }
        assertEquals(HttpStatusCode.OK, knowingly.status, knowingly.toString())
        assertEquals(listOf("Madeiras do Sul 2"), knowingly.award()!!["acknowledged"]!!.jsonArray.map { it.jsonPrimitive.content }, "the award remembers who it was made to in spite of an expired paper")

        assertEquals(true, a.put(settingsAt) { put("blockExpiredDocuments", true) }.obj["blockExpiredDocuments"]!!.jsonPrimitive.content.toBoolean())
        val third = quoted(a, project, Bid("Pisos do Norte 3", 10.0, 3.0), Bid("Madeiras do Sul 3", 9.0, 4.0), name = "Terceiro")
        val doc = a.form("POST", "$api/suppliers/${third.suppliers.getValue("Madeiras do Sul 3")}/documents", mapOf("title" to "Seguro", "expiresOn" to a.day(-1))).text("id")!!
        val thirdPicks = mapOf(third.soalho to third.requests.getValue("Madeiras do Sul 3"), third.rodape to third.requests.getValue("Pisos do Norte 3"))
        val blocked = award(a, third.pack, thirdPicks) { put("acknowledgeExpired", true) }
        assertEquals(HttpStatusCode.Conflict, blocked.status, blocked.toString())
        assertEquals("supplier_documents_blocked", blocked.error, "when the company turned it on, acknowledging is no way round")
        assertEquals(HttpStatusCode.OK, a.form("PATCH", "$api/supplier-documents/$doc", mapOf("expiresOn" to a.day(200))).status)
        assertEquals(HttpStatusCode.OK, award(a, third.pack, thirdPicks).status, "renewed, the paper no longer stands in the way")
    }

    @Test
    fun `deliveries are recorded by line and quantity and never exceed the order, and the order's state follows what arrived`() = dashboardApiTest(mongo) {
        val a = company()
        val b = company()
        val project = newProject(a)
        val q = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0))
        val request = q.requests.getValue("Pisos do Norte")
        award(a, q.pack, mapOf(q.soalho to request, q.rodape to request))
        val id = ordersOf(a, q.pack).getValue("Pisos do Norte").str("id")!!
        val order = a.get(orderAt(id))
        val (soalho, rodape) = order.list("lines").map { it.str("id")!! }
        assertEquals(listOf("EC-001", "ORDERED", 108_000L, 0L, 0L, false), listOf(order.text("number"), order.text("state"), order.cents("orderedCents"), order.cents("deliveredCents"), order.cents("invoicedCents"), order.flag("late")))
        assertEquals(listOf(100.0, 0.0, 100.0), order.list("lines")[0].let { listOf(it.num("quantity"), it.num("delivered"), it.num("pending")) })
        assertEquals(HttpStatusCode.NotFound, b.get(orderAt(id)).status, "another company's order is not found")
        assertEquals(HttpStatusCode.NotFound, b.post("${orderAt(id)}/deliveries") { put("date", b.day()) }.status)
        assertEquals(HttpStatusCode.NotFound, b.patch(orderAt(id)) { put("stage", "DRAWINGS") }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("${orderAt(id)}/close").status)
        assertEquals(HttpStatusCode.NotFound, b.get("${orderAt(id)}/pdf").status)

        // How far the supplier has got, and the day it was promised for.
        val manufacturing = a.patch(orderAt(id)) { put("stage", "manufacturing"); put("expectedOn", a.day(-2)); put("notes", "Lote 2") }
        assertEquals(HttpStatusCode.OK, manufacturing.status, manufacturing.toString())
        assertEquals(listOf("MANUFACTURING", "MANUFACTURING", a.day(-2), "Lote 2", true), listOf(manufacturing.text("state"), manufacturing.text("stage"), manufacturing.text("expectedOn"), manufacturing.text("notes"), manufacturing.flag("late")), "expected two days ago and not here: late")
        assertEquals("invalid_stage", a.patch(orderAt(id)) { put("stage", "lost") }.error)
        assertEquals("invalid_date", a.patch(orderAt(id)) { put("expectedOn", "breve") }.error)
        assertEquals("notes_too_long", a.patch(orderAt(id)) { put("notes", "y".repeat(1001)) }.error)
        assertEquals("not_delivered", a.patch(orderAt(id)) { put("installedOn", a.day()) }.error, "nothing can be put to use before it arrives")
        assertEquals(manufacturing.text("updatedAt"), a.patch(orderAt(id)) { put("stage", "MANUFACTURING") }.text("updatedAt"), "an edit that changes nothing writes nothing")

        suspend fun deliver(date: String? = a.day(), vararg lines: Pair<String, Double>, reference: String? = null): Reply =
            a.post("${orderAt(id)}/deliveries") {
                date?.let { put("date", it) }
                reference?.let { put("reference", it) }
                putJsonArray("lines") { lines.forEach { (line, quantity) -> addJsonObject { put("lineId", line); put("quantity", quantity) } } }
            }
        val first = deliver(a.day(-1), soalho to 40.0, reference = "GR 77")
        assertEquals(HttpStatusCode.Created, first.status, first.toString())
        assertEquals(listOf("PART_DELIVERED", "PARTIAL", 36_000L), listOf(first.text("state"), first.text("delivery"), first.cents("deliveredCents")), "40 m² of 100")
        assertEquals(listOf(40.0, 60.0), first.list("lines")[0].let { listOf(it.num("delivered"), it.num("pending")) })
        assertEquals(listOf("GR 77", a.day(-1)), first.list("deliveries").single().let { listOf(it.str("reference"), it.str("date")) })
        assertTrue(first.list("deliveries").single().str("by")!!.startsWith("admin-"))
        assertEquals(listOf("to_invoice"), first.flags(), "what arrived and was not invoiced is said")
        assertTrue(first.flag("late"), "a part delivery doesn't end the lateness")

        val over = deliver(a.day(), soalho to 60.5)
        assertEquals(HttpStatusCode.Conflict, over.status, over.toString())
        assertEquals(listOf("over_delivery", soalho), listOf(over.error, over.detail), "a line can't receive more than is still to come")
        assertEquals("date_in_future", deliver(a.day(1), soalho to 1.0).error)
        assertEquals("date_required", deliver(null, soalho to 1.0).error)
        assertEquals("invalid_date", deliver("breve", soalho to 1.0).error)
        assertEquals("lines_required", deliver(a.day()).error)
        assertEquals("lines_required", deliver(a.day(), soalho to 0.0).error)
        assertEquals("line_not_found", deliver(a.day(), "nope" to 1.0).error)
        assertEquals("invalid_quantity", deliver(a.day(), soalho to -1.0).error)
        assertEquals("reference_too_long", deliver(a.day(), soalho to 1.0, reference = "r".repeat(81)).error)
        assertEquals("duplicate_line", a.post("${orderAt(id)}/deliveries") { put("date", a.day()); putJsonArray("lines") { repeat(2) { addJsonObject { put("lineId", soalho); put("quantity", 1.0) } } } }.error)
        assertEquals(1, a.get(orderAt(id)).list("deliveries").size, "none of the refused ones was kept")

        val rest = deliver(a.day(), soalho to 60.0, rodape to 60.0)
        assertEquals(HttpStatusCode.Created, rest.status, rest.toString())
        assertEquals(listOf("DELIVERED", "FULL", 108_000L, false), listOf(rest.text("state"), rest.text("delivery"), rest.cents("deliveredCents"), rest.flag("late")))
        assertEquals("over_delivery", deliver(a.day(), rodape to 0.5).error, "it has all arrived")
        val types = eventTypes(a, SubjectTypes.PURCHASE_ORDER, id)
        assertEquals(listOf(2, 1), listOf(DomainEventTypes.PURCHASE_ORDER_DELIVERY_RECORDED, DomainEventTypes.PURCHASE_ORDER_DELIVERED).map { type -> types.count { it == type } }, "the last delivery says the order is delivered, once")

        val installed = a.patch(orderAt(id)) { put("installedOn", a.day()) }
        assertEquals("INSTALLED", installed.text("state"))
        assertEquals("date_in_future", a.patch(orderAt(id)) { put("installedOn", a.day(1)) }.error)
        assertEquals("DELIVERED", a.patch(orderAt(id)) { put("installedOn", "") }.text("state"), "an empty day clears it")

        // A delivery entered by mistake can be taken back.
        val last = rest.list("deliveries").last().str("id")!!
        val undone = a.delete("${orderAt(id)}/deliveries/$last")
        assertEquals(HttpStatusCode.OK, undone.status, undone.toString())
        assertEquals(listOf("PART_DELIVERED", 36_000L, 1), listOf(undone.text("state"), undone.cents("deliveredCents"), undone.list("deliveries").size))
        assertEquals(HttpStatusCode.NotFound, a.delete("${orderAt(id)}/deliveries/nope").status)
        deliver(a.day(), soalho to 60.0, rodape to 60.0)
        a.patch(orderAt(id)) { put("installedOn", a.day(-1)) }
        val trimmed = a.delete("${orderAt(id)}/deliveries/${a.get(orderAt(id)).list("deliveries").first().str("id")}")
        assertEquals("INSTALLED", trimmed.text("state"), "still delivered, so still put to use")
        a.delete("${orderAt(id)}/deliveries/${trimmed.list("deliveries").single().str("id")}")
        assertTrue(a.get(orderAt(id)).obj["installedOn"] is JsonNull, "with nothing delivered, nothing is installed")

        // Closing and reopening.
        assertEquals("nothing_delivered", a.post("${orderAt(id)}/close").error, "an order nothing arrived of is cancelled, not closed")
        deliver(a.day(), soalho to 100.0, rodape to 60.0)
        val closed = a.post("${orderAt(id)}/close")
        assertEquals(listOf("CLOSED", "CLOSED"), listOf(closed.text("state"), closed.text("status")))
        assertEquals("CLOSED", a.get(packAt(q.pack)).text("status"), "the package is closed when its orders are")
        assertEquals("order_not_open", deliver(a.day(), soalho to 1.0).error)
        assertEquals("order_not_open", a.patch(orderAt(id)) { put("notes", "x") }.error)
        assertEquals("order_not_open", a.post("${orderAt(id)}/close").error)
        assertEquals("order_not_open", a.post("${orderAt(id)}/cancel").error)
        assertEquals("order_not_open", a.delete("${orderAt(id)}/deliveries/x").error)
        assertEquals("OPEN", a.post("${orderAt(id)}/reopen").text("status"))
        assertEquals("order_not_closed", a.post("${orderAt(id)}/reopen").error)
        assertEquals("AWARDED", a.get(packAt(q.pack)).text("status"))
        assertEquals(1, eventTypes(a, SubjectTypes.PURCHASE_ORDER, id).count { it == DomainEventTypes.PURCHASE_ORDER_CLOSED })
    }

    @Test
    fun `an invoice is set against what was ordered and delivered, the same number of the same supplier is entered once, and what doesn't agree is flagged`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val first = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0), name = "Primeiro")
        val second = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0), name = "Segundo", reuse = first.suppliers)
        val third = quoted(a, project, Bid("Outro Fornecedor", 9.0, 3.0), name = "Terceiro")
        suspend fun order(q: Quoted): String {
            val request = q.requests.values.single()
            award(a, q.pack, mapOf(q.soalho to request, q.rodape to request))
            return a.get(packAt(q.pack)).orders().single().str("id")!!
        }
        val one = order(first)
        val lines = a.get(orderAt(one)).list("lines").map { it.str("id")!! }
        a.post("${orderAt(one)}/deliveries") { put("date", a.day()); putJsonArray("lines") { lines.zip(listOf(100.0, 60.0)).forEach { (line, quantity) -> addJsonObject { put("lineId", line); put("quantity", quantity) } } } }

        suspend fun invoice(order: String, number: String?, amount: Double? = 540.0, date: String? = a.day(-2), notes: String? = null): Reply =
            a.post("${orderAt(order)}/invoices") {
                number?.let { put("number", it) }; amount?.let { put("amountEur", it) }; date?.let { put("date", it) }; notes?.let { put("notes", it) }
            }
        val partial = invoice(one, "FT 2030/15", 540.0, notes = "Primeira metade")
        assertEquals(HttpStatusCode.Created, partial.status, partial.toString())
        assertEquals(listOf<Any>(54_000L, 108_000L), listOf(partial.cents("invoicedCents"), partial.cents("deliveredCents")), "half of what arrived was invoiced")
        assertEquals(listOf("to_invoice"), partial.flags())
        assertEquals(listOf("FT 2030/15", 54_000L, a.day(-2), "Primeira metade"), partial.list("invoices").single().let { listOf(it.str("number"), it.cents("amountCents"), it.str("date"), it.str("notes")) })
        assertTrue(partial.list("invoices").single().str("by")!!.startsWith("admin-"))
        val dup = invoice(one, " ft  2030/15 ")
        assertEquals(HttpStatusCode.Conflict, dup.status, dup.toString())
        assertEquals(listOf("duplicate_invoice", "EC-001"), listOf(dup.error, dup.detail), "the same bill twice is how it gets paid twice: refused, naming the order that has it")
        assertEquals(listOf("matched"), invoice(one, "FT 2030/16", 540.0).flags(), "ordered, delivered and invoiced agree")
        val over = invoice(one, "FT 2030/17", 100.0)
        assertEquals(listOf("invoice_over_delivered", "invoice_over_order"), over.flags(), "more invoiced than was ordered")
        val withdrawn = a.delete("${orderAt(one)}/invoices/${over.list("invoices").last().str("id")}")
        assertEquals(listOf("matched"), withdrawn.flags())
        assertEquals(HttpStatusCode.NotFound, a.delete("${orderAt(one)}/invoices/nope").status)
        assertEquals(HttpStatusCode.Created, invoice(one, "FT 2030/17", 1.0).status, "a removed invoice's number can be entered again")

        // The same supplier's other order sees the same numbers; another supplier's does not.
        val two = order(second)
        val same = invoice(two, "FT 2030/15")
        assertEquals(HttpStatusCode.Conflict, same.status, same.toString())
        assertEquals(listOf("duplicate_invoice", "EC-001"), listOf(same.error, same.detail), "a supplier's number is checked across all of its orders")
        assertEquals(HttpStatusCode.Created, invoice(two, "FT 2030/99").status)
        val elsewhere = invoice(order(third), "FT 2030/15")
        assertEquals(HttpStatusCode.Created, elsewhere.status, "another supplier may use the number: $elsewhere")
    }

    @Test
    fun `invoices refuse what is malformed, and an order is cancelled only while nothing arrived or was invoiced, which frees its package`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val q = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0), Bid("Madeiras do Sul", 10.0, 2.0))
        val norte = q.requests.getValue("Pisos do Norte")
        val sul = q.requests.getValue("Madeiras do Sul")
        award(a, q.pack, mapOf(q.soalho to norte, q.rodape to sul))
        val orders = ordersOf(a, q.pack)
        val soalhoOrder = orders.getValue("Pisos do Norte").str("id")!!
        val rodapeOrder = orders.getValue("Madeiras do Sul").str("id")!!

        suspend fun refused(error: String, body: JsonObjectBuilder.() -> Unit) {
            val reply = a.post("${orderAt(soalhoOrder)}/invoices", body = body)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error)
        }
        val ok: JsonObjectBuilder.() -> Unit = { put("number", "FT 1"); put("date", a.day()); put("amountEur", 10.0) }
        refused("number_required") { put("date", a.day()); put("amountEur", 10.0) }
        refused("number_required") { put("number", " "); put("date", a.day()); put("amountEur", 10.0) }
        refused("number_too_long") { put("number", "n".repeat(81)); put("date", a.day()); put("amountEur", 10.0) }
        refused("date_required") { put("number", "FT 1"); put("amountEur", 10.0) }
        refused("invalid_date") { put("number", "FT 1"); put("date", "ontem"); put("amountEur", 10.0) }
        refused("amount_required") { put("number", "FT 1"); put("date", a.day()) }
        refused("invalid_amount") { put("number", "FT 1"); put("date", a.day()); put("amountEur", 0.0) }
        refused("invalid_amount") { put("number", "FT 1"); put("date", a.day()); put("amountEur", -5.0) }
        refused("notes_too_long") { ok(); put("notes", "y".repeat(1001)) }
        assertEquals(0, a.get(orderAt(soalhoOrder)).list("invoices").size, "none of the refused ones was kept")

        // An order with a delivery, or an invoice, stays.
        val line = a.get(orderAt(soalhoOrder)).list("lines").single().str("id")!!
        a.post("${orderAt(soalhoOrder)}/deliveries") { put("date", a.day()); putJsonArray("lines") { addJsonObject { put("lineId", line); put("quantity", 1.0) } } }
        assertEquals("order_in_use", a.post("${orderAt(soalhoOrder)}/cancel").error)
        a.post("${orderAt(rodapeOrder)}/invoices") { ok() }
        assertEquals("order_in_use", a.post("${orderAt(rodapeOrder)}/cancel").error, "an invoice keeps it too")
        a.delete("${orderAt(rodapeOrder)}/invoices/${a.get(orderAt(rodapeOrder)).list("invoices").single().str("id")}")

        // Cancelled, one of two orders leaves the package awarded; the last one withdraws the award.
        val cancelled = a.post("${orderAt(rodapeOrder)}/cancel")
        assertEquals(HttpStatusCode.OK, cancelled.status, cancelled.toString())
        assertEquals(listOf("CANCELLED", "CANCELLED"), listOf(cancelled.text("state"), cancelled.text("status")))
        assertEquals("AWARDED", a.get(packAt(q.pack)).text("status"), "the other order still stands")
        assertEquals("order_cancelled", a.post("${orderAt(rodapeOrder)}/invoices") { ok() }.error)
        assertEquals("order_not_open", a.post("${orderAt(rodapeOrder)}/cancel").error)
        assertEquals("order_not_open", a.post("${orderAt(rodapeOrder)}/deliveries") { put("date", a.day()) }.error)
        assertEquals("order_cancelled", a.delete("${orderAt(rodapeOrder)}/invoices/x").error)

        val lone = quoted(a, project, Bid("Só Um", 9.0, 3.0), name = "Sozinho")
        val request = lone.requests.values.single()
        award(a, lone.pack, mapOf(lone.soalho to request, lone.rodape to request))
        val only = a.get(packAt(lone.pack)).orders().single().str("id")!!
        assertEquals("nothing_delivered", a.post("${orderAt(only)}/close").error)
        assertEquals("CANCELLED", a.post("${orderAt(only)}/cancel").text("status"))
        val freed = a.get(packAt(lone.pack))
        assertEquals(listOf("OFFERS_IN", null), listOf(freed.text("status"), freed.award()?.str("status")), "no order left that counts: the award is withdrawn, the offers stay")
        assertEquals(1, freed.orders().size, "and the cancelled order stays in the record")
        val again = award(a, lone.pack, mapOf(lone.soalho to request, lone.rodape to request))
        assertEquals(HttpStatusCode.OK, again.status, again.toString())
        assertEquals(setOf("CANCELLED", "OPEN"), again.orders().map { it.str("status")!! }.toSet())
        assertEquals(setOf("EC-003", "EC-004"), again.orders().map { it.str("number")!! }.toSet(), "numbers are never reused")
        assertEquals(1, eventTypes(a, SubjectTypes.PURCHASE_ORDER, only).count { it == DomainEventTypes.PURCHASE_ORDER_CANCELLED })
    }

    @Test
    fun `an order has a PDF in the company's language, with its lines, its total and boxes for both signatures`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val q = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0, lead = 10))
        val request = q.requests.getValue("Pisos do Norte")
        award(a, q.pack, mapOf(q.soalho to request, q.rodape to request))
        val id = a.get(packAt(q.pack)).orders().single().str("id")!!
        a.patch(orderAt(id)) { put("notes", "Entregar antes das 9h") }

        val pdf = a.download("${orderAt(id)}/pdf")
        assertEquals(HttpStatusCode.OK, pdf.status)
        assertEquals(ContentType.Application.Pdf, pdf.contentType?.withoutParameters())
        assertTrue(String(pdf.bytes.copyOf(5)) == "%PDF-")
        assertTrue(pdf.headers["Content-Disposition"]!!.contains("order-EC-001-OB-001.pdf"), pdf.headers["Content-Disposition"].toString())
        val text = Loader.loadPDF(pdf.bytes).use { PDFTextStripper().getText(it) }
        listOf(
            "Nota de encomenda EC-001", "EM CURSO", "Pisos do Norte", "PC-001", "Pavimentos", "Soalho", "Rodapé", "900,00 €", "180,00 €",
            "1 080,00 €", "Total da encomenda", "Entregar antes das 9h", "A empresa", "O fornecedor", "Página 1 de 1",
        ).forEach { assertTrue(it in text, "$it in:\n$text") }
        assertEquals(HttpStatusCode.NotFound, a.download("${orderAt(ObjectId().toHexString())}/pdf").status)
    }

    @Test
    fun `a project's purchasing tab adds up its packages and orders, a project with live orders and a supplier with requests are kept, and the rest goes with them`() = dashboardApiTest(mongo) {
        val a = company()
        val (project, _) = projectWithContract(a)
        assertEquals(0, a.get(purchasingOf(project)).list("packages").size)
        val q = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0), Bid("Madeiras do Sul", 10.0, 2.0))
        val waiting = newPackage(a, project, "Por consultar")
        val norte = q.requests.getValue("Pisos do Norte")
        val sul = q.requests.getValue("Madeiras do Sul")
        award(a, q.pack, mapOf(q.soalho to norte, q.rodape to sul))
        val orders = ordersOf(a, q.pack)
        val soalhoOrder = orders.getValue("Pisos do Norte").str("id")!!
        val line = a.get(orderAt(soalhoOrder)).list("lines").single().str("id")!!
        a.patch(orderAt(soalhoOrder)) { put("expectedOn", a.day(-1)) }
        a.post("${orderAt(soalhoOrder)}/deliveries") { put("date", a.day()); putJsonArray("lines") { addJsonObject { put("lineId", line); put("quantity", 50.0) } } }
        a.post("${orderAt(soalhoOrder)}/invoices") { put("number", "FT 7"); put("date", a.day()); put("amountEur", 450.0) }

        val tab = a.get(purchasingOf(project))
        assertEquals(mapOf("PC-001" to "AWARDED", "PC-002" to "TO_CONSULT"), tab.list("packages").associate { it.str("number")!! to it.str("status")!! })
        val row = tab.list("packages").single { it.str("id") == q.pack }
        assertEquals(listOf<Any?>("PC-001", 2, 2, 2, 102_000L, "APPROVED"), listOf(row.str("number"), row.int("items"), row.int("asked"), row.int("offers"), row.cents("awardCents"), row.str("awardStatus")), "100 m² at 9 € and 60 ml at 2 €")
        assertEquals(2, row.int("orders"))
        assertEquals(setOf("PC-001 Pavimentos"), tab.list("orders").map { "${it.str("packageNumber")} ${it.str("packageName")}" }.toSet())
        val shown = tab.list("orders").single { it.str("id") == soalhoOrder }
        assertEquals(listOf("PART_DELIVERED", 90_000L, 45_000L, 45_000L, true), listOf(shown.str("state"), shown.cents("totalCents"), shown.cents("deliveredCents"), shown.cents("invoicedCents"), shown.flag("late")))
        val totals = tab.obj["totals"]!!.jsonObject
        assertEquals(listOf(2, 1, 0, 2, 1), listOf("packages", "toAward", "inApproval", "openOrders", "lateOrders").map { totals.int(it) })
        assertEquals(listOf(102_000L, 45_000L, 45_000L), listOf("orderedCents", "deliveredCents", "invoicedCents").map { totals.cents(it) })
        val asMember = a.get(purchasingOf(project), a.memberToken)
        assertEquals(HttpStatusCode.OK, asMember.status, "the team sees it all, whatever its role")
        assertEquals(listOf(true, false), listOf(tab.flag("admin"), asMember.flag("admin")), "but only an admin decides on an award")

        // What is bought is not deleted from under the record.
        val refusedProject = a.delete("$api/projects/$project")
        assertEquals(HttpStatusCode.Conflict, refusedProject.status, refusedProject.toString())
        assertEquals("has_purchases", refusedProject.error)
        val vendor = q.suppliers.getValue("Pisos do Norte")
        val refusedSupplier = a.delete("/app/api/crm/suppliers/$vendor")
        assertEquals(HttpStatusCode.Conflict, refusedSupplier.status, refusedSupplier.toString())
        assertEquals("in_use", refusedSupplier.error)
        assertEquals(HttpStatusCode.OK, a.post("/app/api/crm/suppliers/$vendor/archive").status)
        assertEquals(HttpStatusCode.OK, a.get(orderAt(soalhoOrder)).status, "an archived supplier's orders stay")
        assertEquals("Pisos do Norte", a.get(orderAt(soalhoOrder)).text("supplierName"))

        // With every order cancelled, the project can go, and takes its packages, requests and orders with it.
        val other = ordersOf(a, q.pack).getValue("Madeiras do Sul").str("id")!!
        assertEquals("CANCELLED", a.post("${orderAt(other)}/cancel").text("status"))
        assertEquals("has_purchases", a.delete("$api/projects/$project").error, "the order with deliveries is still live")
        val tidy = quoted(a, newProject(a), Bid("Pisos do Norte", 9.0, 3.0), name = "Sem entregas")
        val tidyRequest = tidy.requests.values.single()
        award(a, tidy.pack, mapOf(tidy.soalho to tidyRequest, tidy.rodape to tidyRequest))
        val tidyOrder = a.get(packAt(tidy.pack)).orders().single().str("id")!!
        val tidyProject = a.get(packAt(tidy.pack)).text("projectId")!!
        a.post("${orderAt(tidyOrder)}/cancel")
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$tidyProject").status)
        assertEquals(HttpStatusCode.NotFound, a.get(packAt(tidy.pack)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(orderAt(tidyOrder)).status)
        assertEquals(HttpStatusCode.NotFound, a.put("${requestAt(tidyRequest)}/offer") { putJsonArray("lines") { } }.status)
    }

    @Test
    fun `the activity log, the agents and their triggers see packages and orders`() = dashboardApiTest(mongo) {
        val a = company()
        val clientId = client(a, "Marta Marques")
        val project = project(a) { put("clientId", clientId) }.text("id")!!
        val q = quoted(a, project, Bid("Pisos do Norte", 9.0, 3.0, lead = 10))
        val request = q.requests.getValue("Pisos do Norte")
        award(a, q.pack, mapOf(q.soalho to request, q.rodape to request))
        val order = a.get(packAt(q.pack)).orders().single().str("id")!!

        val log = a.get("/app/api/activity").list("items")
        val created = log.single { it.str("type") == DomainEventTypes.PURCHASE_PACKAGE_CREATED }
        assertEquals(listOf(SubjectTypes.PURCHASE_PACKAGE, "PC-001 · Pavimentos", q.pack), listOf(created.str("subjectType"), created.str("label"), created.str("subjectId")))
        val issued = log.single { it.str("type") == DomainEventTypes.PURCHASE_ORDER_ISSUED }
        assertEquals(listOf(SubjectTypes.PURCHASE_ORDER, "EC-001 · Pisos do Norte"), listOf(issued.str("subjectType"), issued.str("label")))
        val awarded = log.single { it.str("type") == DomainEventTypes.PURCHASE_PACKAGE_AWARDED }
        assertEquals("108000", awarded.obj("facts")!!.str("awardCents"), "what it came to is told on the row")
        val history = a.get("/app/api/activity/records/${SubjectTypes.PURCHASE_PACKAGE}/${q.pack}")
        assertEquals(HttpStatusCode.OK, history.status, history.toString())

        val tenant = tenants.findById(a.tenant.id)!!
        val builder = AgentContextBuilder(mongo) { Clock.System.now() }
        val pack = builder.build(tenant, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, q.pack))
        assertTrue(pack.exists)
        assertEquals(clientId, pack.clientId?.toHexString(), "steps that message the client have one")
        val vars = pack.variables["purchase"]!!.jsonObject
        assertEquals(listOf("PC-001", "Pavimentos", "AWARDED", "2", "1", "1"), listOf("number", "name", "status", "itemCount", "asked", "offers").map { vars.str(it) })
        assertEquals("108000", vars.str("awardCents"))
        assertEquals("Marta Marques", pack.variables["client"]!!.jsonObject.str("name"))

        val run = builder.build(tenant, SubjectRef(SubjectTypes.PURCHASE_ORDER, order))
        val ov = run.variables["order"]!!.jsonObject
        assertEquals(listOf("EC-001", "ORDERED", "PC-001", "Pisos do Norte", "108000", "0"), listOf("number", "status", "packageNumber", "supplierName", "totalCents", "deliveredCents").map { ov.str(it) })
        assertNotEquals(null, ov.str("supplierPhone"), "a step can write to the supplier")
        assertEquals("false", ov.str("isLate"))
        assertTrue(ov.str("expectedOn") != null)

        // The event types an agent can be triggered by.
        val types = DomainEventTypes.specs.map { it.type }
        assertTrue(
            listOf(
                DomainEventTypes.PURCHASE_PACKAGE_AWARD_PROPOSED, DomainEventTypes.PURCHASE_ORDER_ISSUED, DomainEventTypes.PURCHASE_ORDER_DELIVERED, DomainEventTypes.PURCHASE_ORDER_LATE,
                DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_NEAR, DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_PASSED,
            ).all { it in types },
        )
        assertTrue(DomainEventTypes.PURCHASE_PACKAGE_CREATED !in types && DomainEventTypes.PURCHASE_ORDER_INVOICE_ADDED !in types, "the rest is history, not a trigger")
    }
}
