package com.rfm.edubot.dashboard.building

import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.ActorType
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
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A supplier answers the price requests the company sent them from their own link: what the page shows (what is asked,
 * never what the company expects to pay or what the others offered), an offer or a refusal in the name typed with where
 * it came from, what the team sees and is told, and when the package is decided and the link stops taking answers.
 */
class SupplierRequestLinkTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("building_supplier_request_links")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun JsonObject.cents(name: String): Long = this[name]!!.jsonPrimitive.long

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 22${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** The supplier's link and what the company asked: a package of two lines with a budget price and a team note. */
    private class Asked(val project: String, val pack: String, val soalho: String, val rodape: String, val requests: Map<String, String>, val links: Map<String, String>)

    private suspend fun DashboardApi.asked(company: TestCompany, vararg suppliers: String): Asked {
        val project = project(company) { put("address", "Rua das Flores 1") }.text("id")!!
        val pack = company.post("$api/projects/$project/purchasing/packages") {
            put("name", "Pavimentos")
            put("notes", "Segredo interno da equipa")
            putJsonArray("items") {
                addJsonObject { put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2"); put("budgetUnitEur", 41.5) }
                addJsonObject { put("description", "Rodapé"); put("quantity", 60.0); put("unit", "ml") }
            }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        val ids = suppliers.associateWith { supplier(company, it) }
        val asked = company.post("$api/purchasing/packages/${pack.text("id")}/requests") {
            putJsonArray("supplierIds") { ids.values.forEach { add(it) } }
            put("replyBy", company.day(5))
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        val items = pack.list("items").map { it.str("id")!! }
        val links = ids.mapValues { (_, id) -> company.post("$api/suppliers/$id/link").text("token")!! }
        return Asked(project, pack.text("id")!!, items[0], items[1], asked.list("requests").associate { it.str("supplierName")!! to it.str("id")!! }, links)
    }

    private suspend fun DashboardApi.data(token: String) = call("GET", "/app/share/issues/$token/data", null)

    private suspend fun DashboardApi.sendOffer(token: String, requestId: String, name: String, vararg prices: Pair<String, Double?>, body: JsonObjectBuilder.() -> Unit = {}): Reply =
        call(
            "POST", "/app/share/issues/$token/requests/$requestId/offer", null,
            kotlinx.serialization.json.buildJsonObject {
                put("name", name)
                putJsonArray("lines") { prices.forEach { (item, price) -> addJsonObject { put("itemId", item); price?.let { put("unitPriceEur", it) } } } }
                body()
            }.toString(),
            headers = mapOf("X-Forwarded-For" to "94.60.0.7", "User-Agent" to "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) Safari/604.1"),
        )

    private suspend fun DashboardApi.sendRefusal(token: String, requestId: String, name: String, note: String? = null): Reply =
        call(
            "POST", "/app/share/issues/$token/requests/$requestId/decline", null,
            kotlinx.serialization.json.buildJsonObject { put("name", name); note?.let { put("note", it) } }.toString(),
            headers = mapOf("X-Forwarded-For" to "94.60.0.9"),
        )

    private fun Reply.theirRequest(): JsonObject = list("requests").single()

    @Test
    fun `a company that buys without tracking site issues makes the supplier's link from a request, and the page it opens works`() = dashboardApiTest(mongo) {
        val a = company(listOf(DashboardModules.PROJECTS, DashboardModules.SUPPLIERS))
        val project = project(a).text("id")!!
        val pack = a.post("$api/projects/$project/purchasing/packages") {
            put("name", "Pavimentos")
            putJsonArray("items") { addJsonObject { put("description", "Soalho"); put("quantity", 100.0); put("unit", "m2") } }
        }.text("id")!!
        val supplier = supplier(a, "Pisos do Norte")
        val request = a.post("$api/purchasing/packages/$pack/requests") { putJsonArray("supplierIds") { add(supplier) } }.list("requests").single().str("id")!!

        assertEquals(HttpStatusCode.Forbidden, a.post("$api/suppliers/$supplier/link").status, "the issues area stays closed to a company without it")
        assertNull(a.get("$api/purchasing/packages/$pack").list("requests").single().str("supplierLinkToken"), "no link until the team makes one")
        val made = a.post("$api/purchasing/requests/$request/link")
        assertEquals(HttpStatusCode.OK, made.status, made.toString())
        val token = made.text("token")!!
        assertEquals(token, a.post("$api/purchasing/requests/$request/link").text("token"), "making it again keeps the link")
        assertEquals(token, a.get("$api/purchasing/packages/$pack").list("requests").single().str("supplierLinkToken"))
        assertEquals(supplier, a.get("$api/purchasing/packages/$pack").list("requests").single().str("supplierId"))
        assertTrue(a.get("$api/purchasing/packages/$pack").list("requests").single().str("supplierPhone")!!.startsWith("+351"), "so the team can send it by WhatsApp")

        val page = data(token)
        assertEquals(HttpStatusCode.OK, page.status, page.toString())
        assertEquals(listOf(request), page.list("requests").map { it.str("id") })
        val item = a.get("$api/purchasing/packages/$pack").list("items").single().str("id")!!
        assertEquals(HttpStatusCode.OK, sendOffer(token, request, "Rui", item to 44.0).status)

        val other = company()
        assertEquals(HttpStatusCode.NotFound, other.post("$api/purchasing/requests/$request/link").status, "another company's request")
        assertEquals(HttpStatusCode.NotFound, a.post("$api/purchasing/requests/000000000000000000000000/link").status)
    }

    @Test
    fun `a supplier sees what is asked of them and nothing of what the company expects to pay, of the others or of its notes`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte", "Madeiras Lusitânia")

        val html = call("GET", "/app/share/issues/${asked.links.getValue("Pisos do Norte")}", null)
        assertTrue("/app/share/assets/requests.js" in html.body, "the page loads the script that draws the requests")
        val script = call("GET", "/app/share/assets/requests.js", null)
        assertEquals(HttpStatusCode.OK, script.status)
        assertTrue("ShareRequests" in script.body)

        val page = data(asked.links.getValue("Pisos do Norte"))
        assertEquals(HttpStatusCode.OK, page.status, page.toString())
        val request = page.theirRequest()
        assertEquals(asked.requests.getValue("Pisos do Norte"), request.str("id"))
        assertEquals(listOf("Pavimentos", "PC-001", "SENT", "true"), listOf("packageName", "packageNumber", "status", "open").map { request.str(it) })
        assertEquals("Rua das Flores 1", request.str("address"))
        assertEquals(a.day(5), request.str("replyBy"))
        assertEquals(listOf("Soalho" to 100.0, "Rodapé" to 60.0), request.list("items").map { it.str("description")!! to it["quantity"]!!.jsonPrimitive.content.toDouble() })
        assertNull(request["offer"]?.takeIf { it !is kotlinx.serialization.json.JsonNull })

        assertFalse(page.body.contains("Madeiras"), "never another supplier")
        assertFalse(page.body.contains("Segredo interno"), "never the team's notes")
        assertTrue(request.keys.none { it.contains("budget", ignoreCase = true) } && request.list("items").all { item -> item.keys == setOf("id", "description", "unit", "quantity") }, "never what the company expects to pay: $request")
        assertEquals(1, data(asked.links.getValue("Madeiras Lusitânia")).list("requests").size, "each supplier's own request")
    }

    @Test
    fun `a supplier sends an offer from their link in their own name, and the team sees it, with where it came from, and is told`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte", "Madeiras Lusitânia")
        val token = asked.links.getValue("Pisos do Norte")
        val request = asked.requests.getValue("Pisos do Norte")

        val sent = sendOffer(token, request, "Rui", asked.soalho to 45.0, asked.rodape to 6.5) {
            put("leadTimeDays", 15); put("validUntil", a.day(30)); put("exclusions", "Transporte"); put("notes", "Pagamento a 30 dias")
        }
        assertEquals(HttpStatusCode.OK, sent.status, sent.toString())
        val theirs = sent.theirRequest()
        assertEquals("RECEIVED", theirs.str("status"))
        val offer = theirs["offer"]!!.jsonObject
        assertEquals(100 * 4500L + 60 * 650L, offer.cents("totalCents"), "what their prices come to at the package's quantities")
        assertEquals(listOf("15", a.day(30), "Transporte"), listOf("leadTimeDays", "validUntil", "exclusions").map { offer[it]!!.jsonPrimitive.content })
        assertEquals("Rui · Pisos do Norte", offer.str("receivedBy"))
        assertFalse(sent.body.contains("94.60.0.7"), "the supplier never gets the proof back")

        val team = a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("id") == request }
        assertEquals("RECEIVED", team.str("status"))
        val seen = team["offer"]!!.jsonObject
        assertEquals(listOf("SUPPLIER_LINK", "Rui · Pisos do Norte", "94.60.0.7"), listOf("via", "receivedBy", "ip").map { seen.str(it) })
        assertTrue(seen.str("device")!!.contains("iPhone"), seen.toString())
        assertEquals(token, team.str("supplierLinkToken"), "the team can send the supplier this link")
        assertEquals("SENT", a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("supplierName") == "Madeiras Lusitânia" }.str("status"), "the other supplier hasn't answered")

        val events = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, asked.pack)).filter { it.type == DomainEventTypes.PURCHASE_PACKAGE_OFFER_RECEIVED }
        assertEquals(1, events.size)
        assertEquals(ActorType.SUPPLIER, events.single().actor.type)
        assertEquals("SUPPLIER_LINK", events.single().payload["via"]?.jsonPrimitive?.contentOrNull)

        val bell = a.get("/app/api/notifications", a.memberToken).list("items").filter { it.str("kind") == "procurement_offer_received" }
        assertEquals(1, bell.size, bell.toString())
        val params = bell.single()["params"]!!.jsonObject
        assertEquals(listOf("PC-001", "Pisos do Norte", "Rui · Pisos do Norte", (100 * 4500L + 60 * 650L).toString(), "true"), listOf("number", "supplier", "by", "totalCents", "complete").map { params.str(it) })

        // It is an offer like the team's own: it stands in the comparison and can be awarded.
        val award = a.post("$api/purchasing/packages/${asked.pack}/award") {
            putJsonArray("choices") {
                addJsonObject { put("itemId", asked.soalho); put("requestId", request) }
                addJsonObject { put("itemId", asked.rodape); put("requestId", request) }
            }
        }
        assertEquals(HttpStatusCode.OK, award.status, award.toString())
        assertEquals("AWARDED", award.text("status"))
    }

    @Test
    fun `an offer the team typed in shows on the supplier's page without the staff member who typed it`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte")
        val token = asked.links.getValue("Pisos do Norte")
        val request = asked.requests.getValue("Pisos do Norte")

        val typed = a.put("$api/purchasing/requests/$request/offer") {
            putJsonArray("lines") { addJsonObject { put("itemId", asked.soalho); put("unitPriceEur", 44.0) } }
        }
        assertEquals(HttpStatusCode.OK, typed.status, typed.toString())
        val page = data(token)
        val offer = page.theirRequest()["offer"]!!.jsonObject
        assertEquals(100 * 4400L, offer.cents("totalCents"))
        assertNull(offer.str("receivedBy"), "the stamp is the staff member's e-mail: not the supplier's to see")
        assertFalse(page.body.contains(a.admin.email), "no staff e-mail address on a supplier's page")
        val seen = a.get("$api/purchasing/packages/${asked.pack}").list("requests").single()["offer"]!!.jsonObject
        assertEquals(listOf("TEAM", a.admin.email), listOf("via", "receivedBy").map { seen.str(it) }, "the team still sees who typed it")
    }

    @Test
    fun `a supplier changes their offer until the package is decided, then the link shows it as they left it and takes no more`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte")
        val token = asked.links.getValue("Pisos do Norte")
        val request = asked.requests.getValue("Pisos do Norte")

        assertEquals(HttpStatusCode.OK, sendOffer(token, request, "Rui", asked.soalho to 45.0, asked.rodape to 6.5).status)
        val changed = sendOffer(token, request, "Rui", asked.soalho to 44.0, asked.rodape to 6.0)
        assertEquals(HttpStatusCode.OK, changed.status, changed.toString())
        assertEquals(100 * 4400L + 60 * 600L, changed.theirRequest()["offer"]!!.jsonObject.cents("totalCents"), "the new offer replaces the old whole")
        assertEquals(1, a.get("$api/purchasing/packages/${asked.pack}").list("requests").size, "still one request")

        val award = a.post("$api/purchasing/packages/${asked.pack}/award") {
            putJsonArray("choices") {
                addJsonObject { put("itemId", asked.soalho); put("requestId", request) }
                addJsonObject { put("itemId", asked.rodape); put("requestId", request) }
            }
        }
        assertEquals(HttpStatusCode.OK, award.status, award.toString())

        val late = sendOffer(token, request, "Rui", asked.soalho to 10.0, asked.rodape to 1.0)
        assertEquals(HttpStatusCode.Conflict to "already_awarded", late.status to late.error)
        assertEquals(HttpStatusCode.Conflict to "already_awarded", sendRefusal(token, request, "Rui").let { it.status to it.error })
        val closed = data(token).theirRequest()
        assertEquals("false", closed.str("open"), "decided: the page only shows it")
        assertEquals(100 * 4400L + 60 * 600L, closed["offer"]!!.jsonObject.cents("totalCents"), "as they left it")
        assertFalse(closed.toString().contains("AWARDED"), "and not who won")
    }

    @Test
    fun `a supplier says they will not bid with a note, the team sees who said it and from where, and an offer can still follow`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte", "Madeiras Lusitânia")
        val token = asked.links.getValue("Madeiras Lusitânia")
        val request = asked.requests.getValue("Madeiras Lusitânia")

        assertEquals("name_required" to "name", sendRefusal(token, request, " ").let { it.error to it.detail })
        val refused = sendRefusal(token, request, "Ana", note = "Sem stock até março")
        assertEquals(HttpStatusCode.OK, refused.status, refused.toString())
        assertEquals(listOf("DECLINED", "Sem stock até março"), listOf("status", "declinedNote").map { refused.theirRequest().str(it) })

        val team = a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("id") == request }
        assertEquals(listOf("DECLINED", "Ana · Madeiras Lusitânia", "SUPPLIER_LINK", "94.60.0.9"), listOf("status", "declinedBy", "declinedVia", "declinedIp").map { team.str(it) })

        val bell = a.get("/app/api/notifications", a.memberToken).list("items").filter { it.str("kind") == "procurement_offer_declined" }
        assertEquals(1, bell.size, bell.toString())
        val log = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, asked.pack)).filter { it.type == DomainEventTypes.PURCHASE_PACKAGE_OFFER_DECLINED }
        assertEquals(listOf(ActorType.SUPPLIER), log.map { it.actor.type })

        // They can change their mind while it is open: the refusal is gone.
        val back = sendOffer(token, request, "Ana", asked.soalho to 47.0, asked.rodape to 7.0)
        assertEquals(HttpStatusCode.OK, back.status, back.toString())
        assertEquals("RECEIVED", back.theirRequest().str("status"))
        assertNull(back.theirRequest().str("declinedNote"))
        assertNull(a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("id") == request }.str("declinedBy"))
    }

    @Test
    fun `an offer from a link is refused for the usual reasons, for another supplier's request, and once the link is off`() = dashboardApiTest(mongo) {
        val a = company()
        val asked = asked(a, "Pisos do Norte", "Madeiras Lusitânia")
        val token = asked.links.getValue("Pisos do Norte")
        val own = asked.requests.getValue("Pisos do Norte")
        val others = asked.requests.getValue("Madeiras Lusitânia")

        assertEquals("name_required" to "name", sendOffer(token, own, "R", asked.soalho to 45.0).let { it.error to it.detail })
        assertEquals("prices_required", sendOffer(token, own, "Rui").error)
        assertEquals("prices_required", sendOffer(token, own, "Rui", asked.soalho to null).error)
        assertEquals("invalid_price", sendOffer(token, own, "Rui", asked.soalho to -1.0).error)
        assertEquals("item_not_found", sendOffer(token, own, "Rui", "000000000000000000000000" to 3.0).error)
        assertEquals("invalid_lead_time", sendOffer(token, own, "Rui", asked.soalho to 45.0) { put("leadTimeDays", -1) }.error)
        assertEquals("invalid_date", sendOffer(token, own, "Rui", asked.soalho to 45.0) { put("validUntil", "tomorrow") }.error)
        assertEquals(HttpStatusCode.NotFound, sendOffer(token, others, "Rui", asked.soalho to 45.0).status, "a request addressed to another supplier")
        assertEquals(HttpStatusCode.NotFound, sendRefusal(token, others, "Rui").status)
        assertEquals(HttpStatusCode.NotFound, sendOffer(token, "000000000000000000000000", "Rui", asked.soalho to 45.0).status)
        assertEquals(HttpStatusCode.NotFound, sendOffer("not-a-token", own, "Rui", asked.soalho to 45.0).status)
        assertEquals("SENT", a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("id") == own }.str("status"), "none of that took")

        val supplierId = a.get("$api/purchasing/packages/${asked.pack}").list("requests").single { it.str("id") == own }.str("supplierId")!!
        assertEquals(HttpStatusCode.OK, a.delete("$api/suppliers/$supplierId/link").status)
        assertEquals(HttpStatusCode.NotFound, sendOffer(token, own, "Rui", asked.soalho to 45.0).status, "a link that is off takes nothing")
        assertEquals(HttpStatusCode.NotFound, data(token).status)
    }
}
