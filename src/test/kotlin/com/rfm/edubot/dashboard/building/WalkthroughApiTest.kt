package com.rfm.edubot.dashboard.building

import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.ActorType
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.office.XlsxReader
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.tenant.model.TenantStatus
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.Reply
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Clock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Snag lists (walkthroughs) over HTTP: what the team makes of them, how their items are the project's issues, the page a
 * client follows a joint list from and the answers they give there, and the PDF and workbook of each.
 */
class WalkthroughApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("building_walkthroughs")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }

        private fun textOf(bytes: ByteArray): String = Loader.loadPDF(bytes).use { PDFTextStripper().getText(it) }
    }

    private val api = BUILDING_API

    private fun listsOf(projectId: String) = "$api/projects/$projectId/walkthroughs"
    private fun listAt(id: String) = "$api/walkthroughs/$id"

    private suspend fun DashboardApi.makeList(company: TestCompany, projectId: String, title: String = "Vistoria final", body: JsonObjectBuilder.() -> Unit = {}): Reply =
        company.post(listsOf(projectId)) { put("title", title); body() }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private fun Reply.record(): JsonObject = obj["walkthrough"]!!.jsonObject
    private fun Reply.listId(): String = record().str("id")!!
    private fun JsonObject.counts(): JsonObject = this["counts"]!!.jsonObject
    private fun Reply.counts(): JsonObject = record().counts()
    private fun JsonObject.numbers(): List<Int> = listOf("total", "open", "fixed", "closed", "criticalOpen", "overdue").map { int(it) }

    private suspend fun DashboardApi.issue(company: TestCompany, projectId: String, title: String, listId: String? = null, body: JsonObjectBuilder.() -> Unit = {}): String =
        company.post("$api/issues") { put("projectId", projectId); put("title", title); listId?.let { put("walkthroughId", it) }; body() }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.move(company: TestCompany, issueId: String, status: String, note: String? = null) =
        company.patch("$api/issues/$issueId") { put("status", status); note?.let { put("note", it) } }.also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }

    /** Whether the issue's list has its page on, so that the client sees the issue and its photos ("true" or "false"). */
    private suspend fun DashboardApi.seenByClient(company: TestCompany, issueId: String): String =
        company.get("$api/issues/$issueId").obj["walkthroughShared"]!!.jsonPrimitive.content

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** A joint list of the project with its client page on: the list's id and the page's token. */
    private suspend fun DashboardApi.sharedList(company: TestCompany, projectId: String, title: String = "Vistoria conjunta"): Pair<String, String> {
        val id = makeList(company, projectId, title) { put("kind", "JOINT") }.listId()
        val shared = company.post("${listAt(id)}/share")
        assertEquals(HttpStatusCode.OK, shared.status, shared.toString())
        return id to shared.record().str("clientToken")!!
    }

    private suspend fun DashboardApi.page(token: String) = call("GET", "/app/share/snags/$token/data", null)

    private suspend fun DashboardApi.answer(token: String, issueId: String, decision: String, name: String, note: String? = null) =
        call(
            "POST", "/app/share/snags/$token/decision", null,
            buildString {
                append("""{"issueId":"$issueId","decision":"$decision","name":"$name"""")
                if (note != null) append(""","note":"$note"""")
                append("}")
            },
            headers = mapOf("X-Forwarded-For" to "85.240.1.2, 10.0.0.9", "User-Agent" to "Mozilla/5.0 (iPhone) Safari/604.1"),
        )

    private fun Reply.item(number: String): JsonObject = list("items").single { it.str("number") == number }

    // ── Access and input ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `snag lists answer 403 without the projects or the issues module, 404 for another company's records, and refuse bad input`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        // Projects alone is not enough (the items are issues), and neither is a company with no building pages.
        listOf(company(listOf(DashboardModules.CLIENTS, DashboardModules.PROJECTS)), company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))).forEach { off ->
            assertEquals(HttpStatusCode.Forbidden, off.get(listsOf(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post(listsOf(missing)) { put("title", "x") }.status)
            assertEquals(HttpStatusCode.Forbidden, off.get(listAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.patch(listAt(missing)) { put("title", "x") }.status)
            assertEquals(HttpStatusCode.Forbidden, off.delete(listAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${listAt(missing)}/items") { putJsonArray("issueIds") { add(missing) } }.status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${listAt(missing)}/share").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${listAt(missing)}/share/rotate").status)
            assertEquals(HttpStatusCode.Forbidden, off.delete("${listAt(missing)}/share").status)
            assertEquals(HttpStatusCode.Forbidden, off.get("${listAt(missing)}/pdf").status)
            assertEquals(HttpStatusCode.Forbidden, off.get("${listAt(missing)}/xlsx").status)
        }

        val a = company()
        val b = company()
        val projectId = project(a).text("id")!!
        val id = makeList(a, projectId).listId()
        val theirs = issue(b, project(b).text("id")!!, "Alheio")
        assertEquals(HttpStatusCode.NotFound, b.get(listsOf(projectId)).status)
        assertEquals(HttpStatusCode.NotFound, b.post(listsOf(projectId)) { put("title", "x") }.status, "a project of another company is not found")
        assertEquals(HttpStatusCode.NotFound, b.get(listAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.patch(listAt(id)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete(listAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${listAt(id)}/items") { putJsonArray("issueIds") { add(theirs) } }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("${listAt(id)}/share").status)
        assertEquals(HttpStatusCode.NotFound, b.post("${listAt(id)}/share/rotate").status)
        assertEquals(HttpStatusCode.NotFound, b.delete("${listAt(id)}/share").status)
        assertEquals(HttpStatusCode.NotFound, b.get("${listAt(id)}/pdf").status)
        assertEquals(HttpStatusCode.NotFound, b.get("${listAt(id)}/xlsx").status)
        assertEquals(HttpStatusCode.NotFound, a.get(listsOf(missing)).status, "no such project")
        assertEquals(HttpStatusCode.NotFound, a.get(listAt(missing)).status, "no such list")
        assertEquals("invalid_id", a.get(listAt("not-an-id")).error)

        fun refused(reply: Reply, error: String, detail: String?) {
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error to detail, reply.error to reply.detail)
        }
        refused(a.post(listsOf(projectId)) { put("title", "  ") }, "title_required", "title")
        refused(a.post(listsOf(projectId)) { put("date", a.day()) }, "title_required", "title")
        refused(a.post(listsOf(projectId)) { put("title", "x".repeat(161)) }, "title_too_long", "title")
        refused(a.post(listsOf(projectId)) { put("title", "Vistoria"); put("kind", "SECRET") }, "invalid_kind", "kind")
        refused(a.post(listsOf(projectId)) { put("title", "Vistoria"); put("date", "amanhã") }, "invalid_date", "date")
        refused(a.post(listsOf(projectId)) { put("title", "Vistoria"); put("date", "") }, "date_required", "date")
        refused(a.post(listsOf(projectId)) { put("title", "Vistoria"); put("participants", "x".repeat(1001)) }, "participants_too_long", null)
        refused(a.post(listsOf(projectId)) { put("title", "Vistoria"); put("notes", "x".repeat(4001)) }, "notes_too_long", null)
        refused(a.patch(listAt(id)) { put("title", "") }, "title_required", "title")
        assertEquals("invalid_body", a.sendMalformed("POST", listsOf(projectId)).error)
        assertEquals("invalid_body", a.sendMalformed("PATCH", listAt(id)).error)
        assertEquals(1, a.get(listsOf(projectId)).list("walkthroughs").size, "a refused list is not made")
    }

    // ── The list and its items ─────────────────────────────────────────────────────────────────────

    @Test
    fun `lists number on from one for each company, count their items, and an issue says which list it is on and whether it is critical`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val first = makeList(a, projectId, "Vistoria final") { put("date", a.day(-3)); put("participants", "Diretor de obra, Ana Costa"); put("notes", "Piso 0") }
        val firstId = first.listId()
        assertEquals(listOf("VS-001", "INTERNAL", "Vistoria final", a.day(-3), "Diretor de obra, Ana Costa", "Piso 0"), listOf("number", "kind", "title", "date", "participants", "notes").map { first.record().str(it) })
        assertEquals(listOf(0, 0, 0, 0, 0, 0), first.counts().numbers())
        assertFalse(first.counts().getValue("done").jsonPrimitive.content.toBoolean())
        assertEquals(projectId, first.record().str("projectId"))
        assertEquals("Moradia Silva", first.record().str("projectName"))

        val second = makeList(a, projectId, "Visita com o cliente") { put("kind", "JOINT") }
        val secondId = second.listId()
        assertEquals(listOf("VS-002", "JOINT", a.day()), listOf("number", "kind", "date").map { second.record().str(it) }, "the day of the visit is today unless it says otherwise")
        val b = company()
        assertEquals("VS-001", makeList(b, project(b).text("id")!!).record().str("number"), "another company starts again")

        val wall = issue(a, projectId, "Parede por pintar", firstId) { put("critical", true); put("location", "Sala"); put("dueDate", a.day(5)) }
        val tap = issue(a, projectId, "Torneira a pingar", firstId)
        val loose = issue(a, projectId, "Guarda solta") { put("critical", true) }
        val seen = a.get("$api/issues/$wall")
        assertEquals(listOf(firstId, "VS-001", "INTERNAL", "true"), listOf("walkthroughId", "walkthroughNumber", "walkthroughKind", "critical").map { seen.text(it) })
        assertEquals(listOf("false"), listOf(a.get("$api/issues/$tap").text("critical")), "not critical unless it says so")
        assertNull(a.get("$api/issues/$loose").text("walkthroughId"), "an issue needs no list")

        val lists = a.get(listsOf(projectId))
        assertEquals(listOf("VS-002", "VS-001"), lists.list("walkthroughs").map { it.str("number") }, "the newest visit first")
        assertEquals(listOf(2, 2, 0, 0, 1, 0), lists.list("walkthroughs").single { it.str("number") == "VS-001" }.counts().numbers())
        assertEquals(setOf("Parede por pintar", "Guarda solta"), lists.list("criticalOpen").map { it.str("title")!! }.toSet(), "what the handover waits for, on a list or not")

        // Fixed is not checked: the critical item keeps standing in the way until it is closed.
        move(a, wall, "RESOLVED")
        assertEquals(listOf(2, 1, 1, 0, 1, 0), a.get(listAt(firstId)).counts().numbers())
        assertEquals(2, a.get(listsOf(projectId)).list("criticalOpen").size)
        move(a, wall, "CLOSED")
        move(a, tap, "CLOSED")
        val done = a.get(listAt(firstId))
        assertEquals(listOf(2, 0, 0, 2, 0, 0), done.counts().numbers())
        assertTrue(done.counts().getValue("done").jsonPrimitive.content.toBoolean())
        assertEquals(listOf("Guarda solta"), a.get(listsOf(projectId)).list("criticalOpen").map { it.str("title") })
        assertEquals(setOf(wall, tap), done.list("items").map { it.str("id")!! }.toSet())

        // An edit that doesn't mention the list keeps it, a blank takes the item off it, another list of the project moves it.
        assertEquals(firstId, a.patch("$api/issues/$tap") { put("title", "Torneira") }.text("walkthroughId"))
        assertEquals("false", a.patch("$api/issues/$wall") { put("critical", false) }.text("critical"))
        assertEquals(firstId, a.get("$api/issues/$wall").text("walkthroughId"), "taking the flag off keeps the list")
        assertEquals(secondId to "VS-002", a.patch("$api/issues/$tap") { put("walkthroughId", secondId) }.let { it.text("walkthroughId") to it.text("walkthroughNumber") })
        val cleared = a.patch("$api/issues/$tap") { put("walkthroughId", "") }
        assertEquals(listOf(null, null), listOf(cleared.text("walkthroughId"), cleared.text("walkthroughNumber")))

        // A list of another project, or one that doesn't exist, is refused.
        val elsewhere = project(a) { put("name", "Outra obra") }.text("id")!!
        val foreignList = makeList(a, elsewhere, "De outra obra").listId()
        assertEquals("walkthrough_not_found", a.patch("$api/issues/$tap") { put("walkthroughId", foreignList) }.error)
        assertEquals("walkthrough_not_found", a.patch("$api/issues/$tap") { put("walkthroughId", ObjectId().toHexString()) }.error)
        assertEquals("walkthrough_not_found", a.post("$api/issues") { put("projectId", projectId); put("title", "Nova"); put("walkthroughId", foreignList) }.error)
        assertNull(a.get("$api/issues/$tap").text("walkthroughId"))
    }

    @Test
    fun `editing a list keeps its kind, and what the edit leaves out stays`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val id = makeList(a, projectId, "Vistoria") { put("participants", "Ana"); put("notes", "Piso 0") }.listId()

        val edited = a.patch(listAt(id)) { put("title", "Vistoria final"); put("date", a.day(2)); put("participants", "") }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals(listOf("Vistoria final", a.day(2), null, "Piso 0"), listOf("title", "date", "participants", "notes").map { edited.record().str(it) }, "a blank clears, an omitted field stays")
        assertEquals("kind_locked" to "kind", a.patch(listAt(id)) { put("kind", "JOINT") }.let { it.error to it.detail })
        assertEquals(HttpStatusCode.Conflict, a.patch(listAt(id)) { put("kind", "JOINT") }.status)
        assertEquals(HttpStatusCode.OK, a.patch(listAt(id)) { put("kind", "INTERNAL") }.status, "saying the kind it already has is no change")
        assertEquals("INTERNAL", a.get(listAt(id)).record().str("kind"))
    }

    @Test
    fun `issues the project already has can be put on a list, one list each, and deleting a list keeps them`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val one = makeList(a, projectId, "Primeira").listId()
        val two = makeList(a, projectId, "Segunda").listId()
        val x = issue(a, projectId, "Item X")
        val y = issue(a, projectId, "Item Y")
        val z = issue(a, projectId, "Item Z")
        val foreign = issue(a, project(a) { put("name", "Outra obra") }.text("id")!!, "Alheio")

        val moved = a.post("${listAt(one)}/items") { putJsonArray("issueIds") { add(x); add(y); add(x) } }
        assertEquals(HttpStatusCode.OK, moved.status, moved.toString())
        assertEquals(2, moved.int("moved"), "the same id twice counts once")
        assertEquals(2, moved.obj["walkthrough"]!!.jsonObject.counts().int("total"))
        assertEquals(0, a.post("${listAt(one)}/items") { putJsonArray("issueIds") { add(x) } }.int("moved"), "already on the list")

        // An item is on one list: the one it joins is the one it leaves.
        assertEquals(1, a.post("${listAt(two)}/items") { putJsonArray("issueIds") { add(y) } }.int("moved"))
        assertEquals(setOf(x), a.get(listAt(one)).list("items").map { it.str("id")!! }.toSet())
        assertEquals(setOf(y), a.get(listAt(two)).list("items").map { it.str("id")!! }.toSet())

        fun refused(reply: Reply, error: String) {
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error to "issueIds", reply.error to reply.detail)
        }
        refused(a.post("${listAt(one)}/items") { putJsonArray("issueIds") { add(z); add(foreign) } }, "issue_not_found")
        assertNull(a.get("$api/issues/$z").text("walkthroughId"), "nothing moves unless every issue is the project's")
        refused(a.post("${listAt(one)}/items") { putJsonArray("issueIds") { add(z); add(ObjectId().toHexString()) } }, "issue_not_found")
        refused(a.post("${listAt(one)}/items") { putJsonArray("issueIds") { add("nope") } }, "issue_not_found")
        refused(a.post("${listAt(one)}/items") { putJsonArray("issueIds") {} }, "no_items")
        refused(a.post("${listAt(one)}/items") { putJsonArray("issueIds") { repeat(201) { add(ObjectId().toHexString()) } } }, "too_many_items")

        val gone = a.delete(listAt(one))
        assertEquals(HttpStatusCode.OK, gone.status, gone.toString())
        assertEquals(HttpStatusCode.NotFound, a.get(listAt(one)).status)
        val kept = a.get("$api/issues/$x")
        assertEquals(HttpStatusCode.OK, kept.status, "the issue stays on the project")
        assertNull(kept.text("walkthroughId"))
        assertEquals(listOf("Segunda"), a.get(listsOf(projectId)).list("walkthroughs").map { it.str("title") })
    }

    @Test
    fun `deleting a project takes its lists with it`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val id = makeList(a, projectId).listId()
        issue(a, projectId, "Item", id)
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$projectId").status)
        assertEquals(HttpStatusCode.NotFound, a.get(listAt(id)).status)
    }

    // ── The client's page ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `only a joint list can be shared, and its page shows what was agreed and nothing of the team's side`() = dashboardApiTest(mongo) {
        val a = company()
        val clientId = client(a, name = "Ana Costa")
        val projectId = project(a) { put("clientId", clientId); put("address", "Rua das Flores 1") }.text("id")!!
        val internal = makeList(a, projectId, "Interna").listId()
        assertEquals("internal_list", a.post("${listAt(internal)}/share").error)
        assertEquals(HttpStatusCode.Conflict, a.post("${listAt(internal)}/share").status)
        assertEquals("not_shared", a.post("${listAt(internal)}/share/rotate").error)
        assertNull(a.get(listAt(internal)).record().str("clientToken"))

        val plumber = supplier(a, "Canalizacoes Lda")
        val joint = makeList(a, projectId, "Visita com a Ana") { put("kind", "JOINT"); put("date", a.day(-1)); put("participants", "Equipa interna"); put("notes", "Nota interna") }.listId()
        val open = issue(a, projectId, "Fuga na casa de banho", joint) {
            put("critical", true); put("priority", "HIGH"); put("location", "WC"); put("description", "Pinga do teto"); put("supplierId", plumber); put("dueDate", a.day(-2))
        }
        val fixed = issue(a, projectId, "Porta a raspar", joint) { put("location", "Quarto") }
        val closed = issue(a, projectId, "Pintura retocada", joint)
        move(a, fixed, "RESOLVED")
        move(a, closed, "CLOSED")
        val numbers = listOf(open, fixed, closed).map { a.get("$api/issues/$it").text("number")!! }

        assertNull(a.get(listAt(joint)).record().str("clientToken"), "not shared yet")
        assertEquals(HttpStatusCode.NotFound, page("a-made-up-token").status)
        val own = issue(a, projectId, "So para a equipa", internal)
        assertEquals("false", seenByClient(a, open), "the client sees nothing before the page is on")

        val shared = a.post("${listAt(joint)}/share")
        assertEquals(HttpStatusCode.OK, shared.status, shared.toString())
        val token = shared.record().str("clientToken")!!
        assertTrue(token.length >= 43, "a link nobody can guess")
        assertEquals("true", shared.record()["shared"]!!.jsonPrimitive.content)
        assertEquals(token, a.post("${listAt(joint)}/share").record().str("clientToken"), "sharing again is no new link")
        assertEquals("Ana Costa", shared.record().str("clientName"), "who the link is for, so the page can offer WhatsApp to them")
        assertTrue(shared.record().str("clientPhone")!!.startsWith("+351"))
        val summary = a.get(listsOf(projectId)).list("walkthroughs").first()
        assertEquals(listOf(null, null, null), listOf("clientToken", "clientName", "clientPhone").map { summary.str(it) }, "the list of lists carries neither the secret nor the client")
        assertEquals(listOf("true", "false"), listOf(open, own).map { seenByClient(a, it) }, "an item on the shared list is seen with its photos; one on the internal list never is")

        val html = call("GET", "/app/share/snags/$token", null)
        assertEquals(HttpStatusCode.OK, html.status)
        assertTrue(html.body.contains("/app/share/assets/snags.js"), "the page loads its own script")
        assertEquals(HttpStatusCode.OK, call("GET", "/app/share/assets/snags.js", null).status)

        val data = page(token)
        assertEquals(HttpStatusCode.OK, data.status, data.toString())
        assertEquals(listOf("VS-002", "Visita com a Ana", a.day(-1), "Rua das Flores 1", "Moradia Silva"), listOf("number", "title", "date", "address", "projectName").map { data.text(it) })
        assertEquals(listOf("Obras Silva"), listOf(data.text("company")))
        assertEquals(listOf(3, 1, 1, 1), listOf("total", "open", "fixed", "closed").map { data.obj["counts"]!!.jsonObject.int(it) })
        for (hidden in listOf("id", "projectId", "clientToken", "participants", "notes", "createdBy", "criticalOpen", "sharedBy", "walkthrough")) assertFalse(hidden in data.obj, "the page never shows $hidden")
        for (hidden in listOf("criticalOpen", "overdue", "done")) assertFalse(hidden in data.obj["counts"]!!.jsonObject, "the client's counts have no $hidden")

        val leak = data.item(numbers[0])
        assertEquals(listOf("Fuga na casa de banho", "WC", "Pinga do teto", "OPEN", a.day(-2), "true"), listOf("title", "location", "description", "status", "dueDate", "overdue").map { leak.str(it) })
        assertEquals(listOf("RESOLVED", "CLOSED"), listOf(numbers[1], numbers[2]).map { data.item(it).str("status") })
        assertEquals(3, data.list("items").size)
        for (item in data.list("items")) {
            for (hidden in listOf("priority", "critical", "assigneeName", "employeeId", "supplierId", "supplierPhone", "supplierLinkToken", "history", "kind", "phaseId", "phaseName", "projectId", "walkthroughId", "createdBy", "photos", "checkId")) {
                assertFalse(hidden in item, "an item never shows $hidden")
            }
            assertFalse(item.toString().contains("Canalizacoes"), "nor who is to fix it")
        }

        // Turning it on is recorded; a new link ends the old one; turning it off ends the page.
        val rotated = a.post("${listAt(joint)}/share/rotate")
        assertEquals(HttpStatusCode.OK, rotated.status, rotated.toString())
        val second = rotated.record().str("clientToken")!!
        assertNotEquals(token, second)
        assertEquals(HttpStatusCode.NotFound, page(token).status)
        assertEquals(HttpStatusCode.NotFound, call("GET", "/app/share/snags/$token/pdf", null).status)
        assertEquals(HttpStatusCode.OK, page(second).status)

        tenants.setStatus(a.tenant.slug, TenantStatus.SUSPENDED, Clock.System.now())
        assertEquals(HttpStatusCode.NotFound, page(second).status, "a company that isn't active has no page")
        tenants.setStatus(a.tenant.slug, TenantStatus.ACTIVE, Clock.System.now())
        assertEquals(HttpStatusCode.OK, page(second).status)

        val off = a.delete("${listAt(joint)}/share")
        assertEquals(HttpStatusCode.OK, off.status, off.toString())
        assertNull(off.record().str("clientToken"))
        assertEquals("false", seenByClient(a, open), "nobody sees it once the page is off")
        assertEquals(HttpStatusCode.NotFound, page(second).status)
        assertEquals(HttpStatusCode.OK, a.delete("${listAt(joint)}/share").status, "turning off what is off is no error")
        val third = a.post("${listAt(joint)}/share").record().str("clientToken")!!
        assertTrue(third != token && third != second)

        val changes = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT, projectId)).filter { it.type == DomainEventTypes.PROJECT_SNAGS_SHARE_CHANGED }
        assertEquals(listOf("on", "off", "rotated", "on"), changes.map { it.payload["action"]?.jsonPrimitive?.contentOrNull }, "newest first: on, rotated, off, on")
        assertTrue(changes.all { it.payload["walkthroughNumber"]?.jsonPrimitive?.contentOrNull == "VS-002" })

        // Deleting the list ends its page, and says so.
        assertEquals(HttpStatusCode.OK, a.delete(listAt(joint)).status)
        assertEquals(HttpStatusCode.NotFound, page(third).status)
        val afterDelete = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT, projectId)).filter { it.type == DomainEventTypes.PROJECT_SNAGS_SHARE_CHANGED }
        assertEquals(5, afterDelete.size)
        assertEquals("off", afterDelete.first().payload["action"]?.jsonPrimitive?.contentOrNull, "the newest event: the list was deleted while it was shared")
    }

    @Test
    fun `the client accepts a fixed item or reopens it with a reason, each answer kept with who said it and from where`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val (listId, token) = sharedList(a, projectId)
        val fixed = issue(a, projectId, "Porta a raspar", listId)
        val broken = issue(a, projectId, "Janela partida", listId)
        val closed = issue(a, projectId, "Pintura retocada", listId)
        val untouched = issue(a, projectId, "Ainda por fazer", listId)
        val outside = issue(a, projectId, "Fora da lista")
        move(a, fixed, "RESOLVED")
        move(a, broken, "RESOLVED")
        move(a, outside, "RESOLVED")
        move(a, closed, "CLOSED")
        suspend fun number(id: String) = a.get("$api/issues/$id").text("number")!!

        // Refused answers change nothing.
        val nameless = answer(token, fixed, "ACCEPT", " ")
        assertEquals(HttpStatusCode.BadRequest, nameless.status)
        assertEquals("name_required" to "name", nameless.error to nameless.detail)
        assertEquals("invalid_decision" to "decision", answer(token, fixed, "MAYBE", "Ana Costa").let { it.error to it.detail })
        assertEquals("invalid_transition", answer(token, untouched, "ACCEPT", "Ana Costa").error, "an item still to do can't be accepted")
        assertEquals(HttpStatusCode.Conflict, answer(token, closed, "ACCEPT", "Ana Costa").status, "nor one that is closed already")
        val noReason = answer(token, broken, "REOPEN", "Ana Costa")
        assertEquals("note_required" to "note", noReason.error to noReason.detail)
        assertEquals("note_required", answer(token, broken, "REOPEN", "Ana Costa", note = "  ").error)
        assertEquals("invalid_transition", answer(token, untouched, "REOPEN", "Ana Costa", note = "Falta pintar").error, "an item still to do has nothing to take back")
        assertEquals(HttpStatusCode.NotFound, answer(token, outside, "ACCEPT", "Ana Costa").status, "an item that isn't on the list")
        assertEquals(HttpStatusCode.NotFound, answer(token, ObjectId().toHexString(), "ACCEPT", "Ana Costa").status)
        assertEquals(HttpStatusCode.NotFound, answer(token, "nope", "ACCEPT", "Ana Costa").status)
        assertEquals(HttpStatusCode.NotFound, answer("a-made-up-token", fixed, "ACCEPT", "Ana Costa").status)
        assertEquals(listOf("RESOLVED", "RESOLVED", "OPEN"), listOf(fixed, broken, untouched).map { a.get("$api/issues/$it").text("status") })

        // Accepting a fix closes the item, in the name they typed.
        val accepted = answer(token, fixed, "ACCEPT", "Ana Costa")
        assertEquals(HttpStatusCode.OK, accepted.status, accepted.toString())
        val acceptedItem = accepted.item(number(fixed))
        assertEquals(listOf("CLOSED", "ACCEPTED", "Ana Costa"), listOf("status", "decision", "decidedBy").map { acceptedItem.str(it) })
        assertEquals(listOf(4, 1, 1, 2), listOf("total", "open", "fixed", "closed").map { accepted.obj["counts"]!!.jsonObject.int(it) }, "the answer comes back with the page as it stands")
        for (hidden in listOf("ip", "device", "history", "decisionIp")) assertFalse(hidden in acceptedItem, "the client never gets $hidden back")

        val team = a.get("$api/issues/$fixed")
        assertEquals("CLOSED", team.text("status"))
        assertTrue(team.text("closedAt") != null)
        val step = team.list("history").last()
        assertEquals(listOf("Ana Costa", "RESOLVED", "CLOSED", "CLIENT_LINK", "85.240.1.2", "Mozilla/5.0 (iPhone) Safari/604.1"), listOf("by", "from", "to", "via", "ip", "device").map { step.str(it) }, "the first forwarded address")

        // Saying it is still wrong sends it back to open, with the reason, and the same goes for what was accepted.
        val reopened = answer(token, broken, "REOPEN", "Ana Costa", note = "O vidro continua partido")
        assertEquals(HttpStatusCode.OK, reopened.status, reopened.toString())
        val reopenedItem = reopened.item(number(broken))
        assertEquals(listOf("OPEN", "REOPENED", "Ana Costa", "O vidro continua partido"), listOf("status", "decision", "decidedBy", "decisionNote").map { reopenedItem.str(it) })
        val teamBroken = a.get("$api/issues/$broken")
        assertEquals(listOf("OPEN", null), listOf(teamBroken.text("status"), teamBroken.text("resolvedAt")), "it is open again, not waiting for a check")
        assertEquals(listOf("RESOLVED", "OPEN", "CLIENT_LINK", "O vidro continua partido"), teamBroken.list("history").last().let { s -> listOf("from", "to", "via", "note").map { s.str(it) } })
        val takenBack = answer(token, closed, "REOPEN", "Rui Costa", note = "Há uma mancha")
        assertEquals(HttpStatusCode.OK, takenBack.status, takenBack.toString())
        assertEquals("OPEN", takenBack.item(number(closed)).str("status"))
        assertNull(a.get("$api/issues/$closed").text("closedAt"))

        // The client's answer shows while it is the last thing that happened to the item, and not after the team moves it on.
        a.patch("$api/issues/$broken") { put("status", "IN_PROGRESS") }
        val moved = page(token)
        assertNull(moved.item(number(broken)).str("decision"))
        assertEquals("REOPENED", moved.item(number(closed)).str("decision"))

        // The team hears of each answer, from the client, on the bell and in the log.
        val bell = a.get("/app/api/notifications", a.memberToken).list("items").filter { it.str("kind") == "site_issue_client" }
        assertEquals(3, bell.size)
        val byIssue = bell.associateBy { it["subject"]!!.jsonObject.str("id") }
        val acceptance = byIssue.getValue(fixed)["params"]!!.jsonObject
        assertEquals(listOf("Ana Costa", number(fixed), "Porta a raspar", "Moradia Silva", "VS-001", "ACCEPTED"), listOf("name", "number", "title", "project", "list", "decision").map { acceptance.str(it) })
        assertEquals("REOPENED", byIssue.getValue(broken)["params"]!!.jsonObject.str("decision"))
        assertEquals(SubjectTypes.SITE_ISSUE, byIssue.getValue(fixed)["subject"]!!.jsonObject.str("type"))
        val logged = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.SITE_ISSUE, fixed)).filter { it.type == DomainEventTypes.SITE_ISSUE_STATUS_CHANGED }
        // The log reads newest first: the client's acceptance, then the team's earlier "fixed".
        assertEquals(listOf("CLOSED", "RESOLVED"), logged.map { it.payload["to"]?.jsonPrimitive?.contentOrNull })
        assertEquals(listOf("CLIENT_LINK", "TEAM"), logged.map { it.payload["via"]?.jsonPrimitive?.contentOrNull })
        assertEquals(ActorType.CLIENT to "Ana Costa", logged.first().actor.let { it.type to it.name })
        assertNotEquals(ActorType.CLIENT, logged.last().actor.type)

        // Without the page there is nothing to answer from.
        a.delete("${listAt(listId)}/share")
        assertEquals(HttpStatusCode.NotFound, answer(token, broken, "REOPEN", "Ana Costa", note = "Outra vez").status)
    }

    @Test
    fun `the client's page shows the photos of the list's items and no others`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val (listId, token) = sharedList(a, projectId)
        val onList = issue(a, projectId, "Na lista", listId)
        val elsewhere = issue(a, projectId, "Fora da lista")
        val photo = a.upload("$api/projects/$projectId/photos", "a.jpg", JPEG_BYTES, mapOf("issueId" to onList)).text("id")!!
        val offList = a.upload("$api/projects/$projectId/photos", "b.jpg", JPEG_BYTES, mapOf("issueId" to elsewhere)).text("id")!!
        val general = a.upload("$api/projects/$projectId/photos", "c.jpg", JPEG_BYTES).text("id")!!

        val item = page(token).list("items").single()
        assertEquals(listOf(photo), item["photoIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        val shown = publicDownload("/app/share/snags/$token/photos/$photo")
        assertEquals(HttpStatusCode.OK, shown.status)
        assertEquals(ContentType.Image.JPEG, shown.contentType?.withoutParameters())
        assertEquals(HttpStatusCode.OK, publicDownload("/app/share/snags/$token/photos/$photo?size=thumb").status)
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/$token/photos/$offList").status, "a photo of an issue that isn't on the list")
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/$token/photos/$general").status, "a photo of the project")
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/$token/photos/not-an-id").status)
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/a-made-up-token/photos/$photo").status)

        // Moving the item off the list takes its photos off the page.
        val other = makeList(a, projectId, "Interna").listId()
        a.post("${listAt(other)}/items") { putJsonArray("issueIds") { add(onList) } }
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/$token/photos/$photo").status)
        assertEquals(0, page(token).list("items").size)
    }

    // ── The PDF and the workbook ───────────────────────────────────────────────────────────────────

    @Test
    fun `a list exports as a PDF and a workbook, the internal one with who is to fix what and the joint one only what was agreed`() = dashboardApiTest(mongo) {
        val a = company()
        val clientId = client(a, name = "Ana Costa")
        val projectId = project(a) { put("clientId", clientId); put("address", "Rua das Flores 1") }.text("id")!!
        val plumber = supplier(a, "Canalizacoes Lda")

        val internal = makeList(a, projectId, "Interna") { put("participants", "Diretor de obra") }.listId()
        val leak = issue(a, projectId, "Fuga no lavatorio", internal) { put("critical", true); put("supplierId", plumber); put("priority", "HIGH"); put("location", "WC") }
        val leakNumber = a.get("$api/issues/$leak").text("number")!!
        val pdf = a.download("${listAt(internal)}/pdf")
        assertEquals(HttpStatusCode.OK, pdf.status)
        assertEquals(ContentType.Application.Pdf, pdf.contentType?.withoutParameters())
        assertEquals("%PDF-", String(pdf.bytes.copyOfRange(0, 5)))
        assertTrue(pdf.headers[HttpHeaders.ContentDisposition]!!.contains("snags-VS-001"))
        val text = textOf(pdf.bytes)
        for (shown in listOf("VS-001", leakNumber, "Fuga no lavatorio", "Canalizacoes Lda", "Diretor de obra", "Ana Costa")) assertTrue(text.contains(shown), "the internal PDF shows $shown: $text")

        val sheet = XlsxReader.read(a.download("${listAt(internal)}/xlsx").bytes).single()
        assertEquals(12, sheet.rows.first().size, "the internal workbook has who, how urgent and whether it is critical")
        assertEquals(listOf(leakNumber, "WC", "Fuga no lavatorio"), sheet.rows[1].take(3))
        assertTrue("Canalizacoes Lda" in sheet.rows[1])
        val xlsx = a.download("${listAt(internal)}/xlsx")
        assertEquals(HttpStatusCode.OK, xlsx.status)
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx.contentType?.withoutParameters()?.toString())
        assertTrue(xlsx.headers[HttpHeaders.ContentDisposition]!!.contains(".xlsx"))

        // What goes to the client is only what was agreed.
        val (jointId, token) = sharedList(a, projectId, "Conjunta")
        val door = issue(a, projectId, "Porta a raspar", jointId) { put("critical", true); put("supplierId", plumber); put("priority", "HIGH"); put("location", "Quarto") }
        val doorNumber = a.get("$api/issues/$door").text("number")!!
        val team = a.download("${listAt(jointId)}/pdf")
        val client = publicDownload("/app/share/snags/$token/pdf")
        for (copy in listOf(team, client)) {
            assertEquals(HttpStatusCode.OK, copy.status)
            assertEquals("%PDF-", String(copy.bytes.copyOfRange(0, 5)))
            val words = textOf(copy.bytes)
            assertTrue(words.contains("VS-002") && words.contains("Porta a raspar") && words.contains(doorNumber), words)
            assertFalse(words.contains("Canalizacoes"), "a joint list never names who fixes an item: $words")
        }
        val jointSheet = XlsxReader.read(a.download("${listAt(jointId)}/xlsx").bytes).single()
        assertEquals(8, jointSheet.rows.first().size, "the joint workbook has no assignee, priority or critical columns")
        assertEquals(listOf(doorNumber, "Quarto", "Porta a raspar"), jointSheet.rows[1].take(3))
        assertFalse(jointSheet.rows.flatten().any { it.contains("Canalizacoes") })

        // A list with no items still exports, and a stopped page has no PDF.
        val empty = makeList(a, projectId, "Vazia").listId()
        assertEquals(HttpStatusCode.OK, a.download("${listAt(empty)}/pdf").status)
        assertEquals(1, XlsxReader.read(a.download("${listAt(empty)}/xlsx").bytes).single().rows.size, "only the header row")
        a.delete("${listAt(jointId)}/share")
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/share/snags/$token/pdf").status)
    }
}
