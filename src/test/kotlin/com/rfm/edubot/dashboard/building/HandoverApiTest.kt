package com.rfm.edubot.dashboard.building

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
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Handovers over HTTP: the gate and isolation between companies, what a draft refuses and keeps, signing on the screen
 * (both names, the drawn pictures, who, when and from what device), the critical items that stand in the way and the
 * administrator who can sign anyway with a reason, what a signed record never allows again, and the PDF of each.
 */
class HandoverApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("building_handovers")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }

        private fun textOf(bytes: ByteArray): String = Loader.loadPDF(bytes).use { PDFTextStripper().getText(it) }
        private fun pagesOf(bytes: ByteArray): Int = Loader.loadPDF(bytes).use { it.numberOfPages }

        /** A picture a canvas could give: a few strokes on a transparent ground. */
        private fun drawnPng(width: Int = 400, height: Int = 160, shift: Int = 0): ByteArray {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            g.color = Color.BLACK
            g.stroke = BasicStroke(3f)
            g.drawLine(20, 120 - shift, 150, 30)
            g.drawLine(150, 30, 260, 110 + shift)
            g.drawLine(260, 110 + shift, 380, 40)
            g.dispose()
            return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        }

        private val CLIENT_PNG = drawnPng()
        private val COMPANY_PNG = drawnPng(shift = 20)

        private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

        private val BLANK_PNG = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(400, 160, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()
    }

    private val api = BUILDING_API

    private fun handoversOf(projectId: String) = "$api/projects/$projectId/handovers"
    private fun handoverAt(id: String) = "$api/handovers/$id"

    private val phone = mapOf(
        "X-Forwarded-For" to "85.240.1.2, 10.0.0.9",
        "User-Agent" to "Mozilla/5.0 (iPhone; CPU iPhone OS 17_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.2 Mobile/15E148 Safari/604.1",
    )

    private suspend fun DashboardApi.draft(company: TestCompany, projectId: String, body: JsonObjectBuilder.() -> Unit = {}): Reply =
        company.post(handoversOf(projectId)) { body() }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private fun signing(overrideReason: String? = null, extra: JsonObjectBuilder.() -> Unit = {}): JsonObjectBuilder.() -> Unit = {
        put("clientName", "Maria Silva")
        put("clientSignature", "data:image/png;base64,${base64(CLIENT_PNG)}")
        put("companyName", "Joana Costa")
        put("companySignature", base64(COMPANY_PNG))
        overrideReason?.let { put("overrideReason", it) }
        extra()
    }

    /** Signs from a phone (its address and browser are what the record keeps); [token] is who signs. */
    private suspend fun DashboardApi.sign(company: TestCompany, id: String, token: String = company.token, body: JsonObjectBuilder.() -> Unit = signing()): Reply =
        call("POST", "${handoverAt(id)}/sign", token, buildJsonObject(body).toString(), headers = phone)

    private suspend fun DashboardApi.issue(company: TestCompany, projectId: String, title: String, body: JsonObjectBuilder.() -> Unit = {}): String =
        company.post("$api/issues") { put("projectId", projectId); put("title", title); body() }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.move(company: TestCompany, issueId: String, status: String) =
        company.patch("$api/issues/$issueId") { put("status", status) }.also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }

    private suspend fun DashboardApi.numberOf(company: TestCompany, issueId: String): String = company.get("$api/issues/$issueId").text("number")!!

    private fun Reply.signature(): JsonObject = obj["signature"]!!.jsonObject
    private fun JsonObject.items(): List<String?> = list("openItems").map { it.str("title") }
    private fun JsonObject.strings(name: String): List<String> = (this[name] as JsonArray).map { it.jsonPrimitive.content }

    private suspend fun DashboardApi.events(company: TestCompany, projectId: String) =
        DomainEventLog(mongo).timeline(company.tenant.id, SubjectRef(SubjectTypes.PROJECT, projectId)).filter { it.type == DomainEventTypes.PROJECT_HANDOVER_SIGNED }

    // ── Access and input ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `handovers need the projects module, another company's records are not found, and bad input is refused`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        assertEquals(HttpStatusCode.Forbidden, off.get(handoversOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.post(handoversOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.get(handoverAt(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.patch(handoverAt(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.delete(handoverAt(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.post("${handoverAt(missing)}/sign", body = signing()).status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${handoverAt(missing)}/pdf").status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${handoverAt(missing)}/signature/client").status)

        val a = company()
        val b = company()
        val projectId = project(a).text("id")!!
        val id = draft(a, projectId).text("id")!!
        // Another company sees neither the project nor the handover.
        assertEquals(HttpStatusCode.NotFound, b.get(handoversOf(projectId)).status)
        assertEquals(HttpStatusCode.NotFound, b.post(handoversOf(projectId)).status)
        assertEquals(HttpStatusCode.NotFound, b.get(handoverAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.patch(handoverAt(id)) { put("notes", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete(handoverAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.get("${handoverAt(id)}/pdf").status)
        assertEquals(HttpStatusCode.NotFound, sign(b, id).status)
        assertEquals(HttpStatusCode.NotFound, b.get("${handoverAt(id)}/signature/client").status)
        assertEquals(HttpStatusCode.NotFound, a.get(handoversOf(missing)).status, "no such project")
        assertEquals(HttpStatusCode.NotFound, a.post(handoversOf(missing)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(handoverAt(missing)).status)

        // What a draft refuses.
        fun bad(error: String, detail: String?, reply: Reply) {
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error, reply.toString())
            if (detail != null) assertEquals(detail, reply.detail, reply.toString())
        }
        bad("invalid_kind", "kind", a.post(handoversOf(projectId)) { put("kind", "FINAL") })
        bad("invalid_date", "date", a.post(handoversOf(projectId)) { put("date", "tomorrow") })
        bad("date_required", "date", a.patch(handoverAt(id)) { put("date", " ") })
        bad("invalid_warranty", "warrantyMonths", a.post(handoversOf(projectId)) { put("warrantyMonths", 601) })
        bad("invalid_warranty", "warrantyMonths", a.post(handoversOf(projectId)) { put("warrantyMonths", -1) })
        bad("name_too_long", null, a.post(handoversOf(projectId)) { put("clientRepName", "x".repeat(161)) })
        bad("role_too_long", null, a.post(handoversOf(projectId)) { put("clientRepRole", "x".repeat(161)) })
        bad("notes_too_long", null, a.post(handoversOf(projectId)) { put("notes", "x".repeat(4001)) })
        bad("too_many_lines", "reservations", a.post(handoversOf(projectId)) { putJsonArray("reservations") { repeat(51) { add("linha $it") } } })
        bad("line_too_long", "delivered", a.post(handoversOf(projectId)) { putJsonArray("delivered") { add("x".repeat(301)) } })
        assertEquals(HttpStatusCode.BadRequest, a.sendMalformed("POST", handoversOf(projectId)).status)
        assertEquals(1, a.get(handoversOf(projectId)).list("handovers").size, "nothing was stored by a refused request")
    }

    // ── The draft ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a draft is written with what the team knows, an edit keeps what it omits, and the numbers are the company's own`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val today = a.day()

        val empty = draft(a, projectId)
        assertEquals(listOf("AR-001", "PROVISIONAL", today, "false"), listOf("number", "kind", "date", "signed").map { empty.obj.str(it) })
        assertNull(empty.obj.str("warrantyEnds"))
        assertEquals(emptyList(), empty.obj.strings("reservations"))

        val full = draft(a, projectId) {
            put("kind", "DEFINITIVE"); put("date", "2024-02-29")
            put("clientRepName", "  Maria Silva "); put("clientRepRole", "Proprietária"); put("companyRepName", "Joana Costa")
            putJsonArray("reservations") { add("  Pintura do teto do quarto  "); add(" "); add("Rodapé da sala") }
            putJsonArray("delivered") { add("3 jogos de chaves"); add("Manual da caldeira") }
            put("warrantyMonths", 12); put("notes", "Receção na presença do cliente")
        }
        val id = full.text("id")!!
        assertEquals("AR-002", full.text("number"))
        assertEquals(listOf("DEFINITIVE", "2024-02-29", "Maria Silva", "Proprietária", "Joana Costa"), listOf("kind", "date", "clientRepName", "clientRepRole", "companyRepName").map { full.obj.str(it) })
        assertEquals(listOf("Pintura do teto do quarto", "Rodapé da sala"), full.obj.strings("reservations"), "lines are trimmed and blanks dropped")
        assertEquals("2025-02-28", full.text("warrantyEnds"), "twelve months from the 29th of February ends on the last day of February")

        // An edit keeps what it doesn't mention, changes what it does, and clears what it empties.
        val kept = a.patch(handoverAt(id)) { put("notes", "Outra nota") }
        assertEquals(HttpStatusCode.OK, kept.status, kept.toString())
        assertEquals(listOf("Outra nota", "Maria Silva", "DEFINITIVE", "12"), listOf("notes", "clientRepName", "kind", "warrantyMonths").map { kept.obj.str(it) })
        assertEquals(listOf("3 jogos de chaves", "Manual da caldeira"), kept.obj.strings("delivered"))
        val cleared = a.patch(handoverAt(id)) {
            put("clientRepName", ""); put("warrantyMonths", 0); putJsonArray("reservations") {}; put("notes", " ")
        }
        assertEquals(listOf(null, null, null, null), listOf("clientRepName", "warrantyMonths", "warrantyEnds", "notes").map { cleared.obj.str(it) })
        assertEquals(emptyList(), cleared.obj.strings("reservations"))
        assertEquals("Joana Costa", cleared.text("companyRepName"), "what the edit didn't mention stays")

        // Newest day first in the project's list.
        draft(a, projectId) { put("date", "2025-06-01") }
        val list = a.get(handoversOf(projectId))
        assertEquals(listOf(today, "2025-06-01", "2024-02-29"), list.list("handovers").map { it.str("date") })
        assertEquals(listOf(true, 0), listOf(list.obj["canOverride"]!!.jsonPrimitive.boolean, list.list("criticalOpen").size))

        // Another company starts again at 1, and a project holds a limited number.
        val b = company()
        assertEquals("AR-001", draft(b, project(b).text("id")!!).text("number"))
        repeat(17) { draft(a, projectId) }
        assertEquals(20, a.get(handoversOf(projectId)).list("handovers").size)
        val over = a.post(handoversOf(projectId))
        assertEquals(HttpStatusCode.Conflict, over.status, over.toString())
        assertEquals("too_many_handovers", over.error)

        // A draft goes.
        assertEquals(HttpStatusCode.OK, a.delete(handoverAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(handoverAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, a.delete(handoverAt(id)).status)
    }

    // ── Signing ───────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `signing needs both names and the client's drawn signature, and says which picture is wrong`() = dashboardApiTest(mongo) {
        val a = company()
        val id = draft(a, project(a).text("id")!!).text("id")!!
        fun refused(error: String, detail: String, reply: Reply) {
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(listOf(error, detail), listOf(reply.error, reply.detail), reply.toString())
        }
        val client = "data:image/png;base64,${base64(CLIENT_PNG)}"
        refused("client_name_required", "clientName", sign(a, id) { put("clientSignature", client); put("companyName", "Joana") })
        refused("client_name_required", "clientName", sign(a, id) { put("clientName", "  "); put("clientSignature", client); put("companyName", "Joana") })
        refused("company_name_required", "companyName", sign(a, id) { put("clientName", "Maria"); put("clientSignature", client) })
        refused("name_too_long", "clientName", sign(a, id) { put("clientName", "x".repeat(161)); put("clientSignature", client); put("companyName", "Joana") })
        refused("name_too_long", "companyName", sign(a, id) { put("clientName", "Maria"); put("clientSignature", client); put("companyName", "x".repeat(161)) })
        refused("signature_required", "clientSignature", sign(a, id) { put("clientName", "Maria"); put("companyName", "Joana") })
        refused("invalid_signature", "clientSignature", sign(a, id) { put("clientName", "Maria"); put("companyName", "Joana"); put("clientSignature", "isto nao e uma imagem") })
        refused("signature_empty", "clientSignature", sign(a, id) { put("clientName", "Maria"); put("companyName", "Joana"); put("clientSignature", base64(BLANK_PNG)) })
        refused("invalid_signature", "companySignature", sign(a, id) { put("clientName", "Maria"); put("companyName", "Joana"); put("clientSignature", client); put("companySignature", "xx") })
        refused("signature_empty", "companySignature", sign(a, id) { put("clientName", "Maria"); put("companyName", "Joana"); put("clientSignature", client); put("companySignature", base64(BLANK_PNG)) })
        refused("reason_too_long", "overrideReason", sign(a, id, body = signing(overrideReason = "x".repeat(1001))))
        assertEquals(HttpStatusCode.BadRequest, a.sendMalformed("POST", "${handoverAt(id)}/sign").status)
        assertEquals("false", a.get(handoverAt(id)).text("signed"), "every refusal left it a draft")
        assertEquals(0, events(a, a.get(handoverAt(id)).text("projectId")!!).size)

        // The company's side may sign on paper: only the client's drawn signature is required.
        val signed = sign(a, id) { put("clientName", "Maria"); put("clientSignature", client); put("companyName", "Joana") }
        assertEquals(HttpStatusCode.OK, signed.status, signed.toString())
        assertEquals(false, signed.signature()["hasCompanySignature"]!!.jsonPrimitive.boolean)
        assertEquals(HttpStatusCode.NotFound, a.get("${handoverAt(id)}/signature/company").status, "no picture, nothing to serve")
    }

    @Test
    fun `a signed handover keeps who signed, when, from what device and the pending items, and nothing changes it again`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val low = issue(a, projectId, "Tinta riscada no corredor") { put("priority", "LOW") }
        val high = issue(a, projectId, "Porta da sala a raspar") { put("priority", "HIGH"); put("location", "Sala") }
        val mid = issue(a, projectId, "Silicone da banheira") { put("priority", "MEDIUM") }
        val fixed = issue(a, projectId, "Torneira a pingar") { put("priority", "HIGH") }
        val done = issue(a, projectId, "Lâmpada fundida")
        move(a, fixed, "RESOLVED")
        move(a, done, "CLOSED")

        val id = draft(a, projectId) { put("kind", "DEFINITIVE"); put("clientRepName", "Maria Silva"); put("warrantyMonths", 24) }.text("id")!!
        val signed = sign(a, id)
        assertEquals(HttpStatusCode.OK, signed.status, signed.toString())
        assertEquals("true", signed.text("signed"))
        val proof = signed.signature()
        assertEquals(listOf("Maria Silva", "Joana Costa", a.admin.email), listOf("clientName", "companyName", "signedBy").map { proof.str(it) })
        assertEquals(true, proof["hasCompanySignature"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("85.240.1.2", "Safari · iOS"), listOf("ip", "device").map { proof.str(it) }, "the first address of the forwarded list, and the browser read from the device")
        assertTrue(proof.str("at")!!.startsWith(a.day().take(4)), proof.str("at"))
        assertEquals(listOf("Porta da sala a raspar", "Torneira a pingar", "Silicone da banheira", "Tinta riscada no corredor"), proof.items(), "highest priority first, then by number; the closed one is not pending")
        assertEquals(4, proof.int("openTotal"))
        assertEquals(listOf(numberOf(a, high), "HIGH", "Sala", "OPEN"), proof.list("openItems").first().let { listOf(it.str("number"), it.str("priority"), it.str("location"), it.str("status")) })
        assertEquals("RESOLVED", proof.list("openItems")[1].str("status"))
        assertNull(proof["override"] as? JsonObject, "nothing was left critical: no decision to record")

        // The pending items are what they were when it was signed.
        move(a, high, "CLOSED"); move(a, mid, "CLOSED")
        issue(a, projectId, "Nova pendência depois da assinatura")
        val after = a.get(handoverAt(id))
        assertEquals(4, after.signature().int("openTotal"))
        assertEquals(proof.items(), after.signature().items())
        assertEquals(proof.str("at"), after.signature().str("at"))
        assertEquals(proof.str("signedBy"), after.signature().str("signedBy"))

        // Locked for good.
        for (reply in listOf(a.patch(handoverAt(id)) { put("notes", "mudança") }, a.delete(handoverAt(id)))) {
            assertEquals(HttpStatusCode.Conflict, reply.status, reply.toString())
            assertEquals("signed_locked", reply.error)
        }
        val again = sign(a, id)
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals("already_signed", again.error)
        assertNull(a.get(handoverAt(id)).text("notes"), "the refused edit changed nothing")
        assertEquals(proof.str("at"), a.get(handoverAt(id)).signature().str("at"))

        // The pictures are served as they were drawn, to the team only.
        for ((who, png) in listOf("client" to CLIENT_PNG, "company" to COMPANY_PNG)) {
            val picture = a.download("${handoverAt(id)}/signature/$who")
            assertEquals(HttpStatusCode.OK, picture.status)
            assertEquals(ContentType.Image.PNG, picture.contentType?.withoutParameters())
            assertContentEquals(png, picture.bytes)
            assertEquals("nosniff", picture.headers["X-Content-Type-Options"])
            assertEquals("private, no-store", picture.headers[HttpHeaders.CacheControl])
        }
        assertEquals(HttpStatusCode.NotFound, a.get("${handoverAt(id)}/signature/anyone").status)

        // The project's timeline says it was signed, and what was left.
        val logged = events(a, projectId)
        assertEquals(1, logged.size)
        assertEquals(listOf("AR-001", "DEFINITIVE", "false", "4"), listOf("handoverNumber", "kind", "override", "pendingItems").map { logged.single().payload[it]?.jsonPrimitive?.contentOrNull })

        // A draft has no picture to serve.
        val other = draft(a, projectId).text("id")!!
        assertEquals(HttpStatusCode.NotFound, a.get("${handoverAt(other)}/signature/client").status)
    }

    @Test
    fun `a critical item open stops the signing, and only an administrator can sign anyway with a reason that stays on the record`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        issue(a, projectId, "Cor do rodapé") { put("priority", "HIGH") }
        val leak = issue(a, projectId, "Fuga na casa de banho") { put("critical", true); put("priority", "MEDIUM") }
        val id = draft(a, projectId).text("id")!!

        // What stands in the way is on the project's list, and who may get past it.
        val list = a.get(handoversOf(projectId))
        assertEquals(listOf("Fuga na casa de banho"), list.list("criticalOpen").map { it.str("title") })
        assertEquals(true, list.obj["canOverride"]!!.jsonPrimitive.boolean)
        assertEquals(false, a.get(handoversOf(projectId), a.memberToken).obj["canOverride"]!!.jsonPrimitive.boolean)

        val blocked = sign(a, id)
        assertEquals(HttpStatusCode.Conflict, blocked.status, blocked.toString())
        assertEquals(listOf("critical_open", "1"), listOf(blocked.error, blocked.detail))
        assertEquals(HttpStatusCode.Conflict, sign(a, id, body = signing(overrideReason = "   ")).status, "a reason of blanks is no reason")
        assertEquals("critical_open", sign(a, id, a.memberToken, signing(overrideReason = " ")).error, "and a member who sends none of substance is only told what is open")

        // A member can sign; giving a reason to get past a critical item is the administrator's decision.
        val memberReason = sign(a, id, a.memberToken, signing(overrideReason = "O cliente aceita"))
        assertEquals(HttpStatusCode.Forbidden, memberReason.status, memberReason.toString())
        assertEquals("not_allowed", memberReason.error)
        assertEquals("false", a.get(handoverAt(id)).text("signed"))

        // A fix still waiting to be checked is open too.
        move(a, leak, "RESOLVED")
        assertEquals("critical_open", sign(a, id).error)

        // The administrator signs anyway: the reason, who and how many are on the record, and the critical item leads the pending ones.
        move(a, leak, "OPEN")
        val signed = sign(a, id, body = signing(overrideReason = "  O cliente aceita a fuga, será reparada na semana seguinte  "))
        assertEquals(HttpStatusCode.OK, signed.status, signed.toString())
        val override = signed.signature()["override"]!!.jsonObject
        assertEquals(listOf("O cliente aceita a fuga, será reparada na semana seguinte", a.admin.email, "1"), listOf(override.str("reason"), override.str("by"), override.str("count")))
        assertEquals(listOf("Fuga na casa de banho", "Cor do rodapé"), signed.signature().items(), "the critical item first, whatever its priority")
        assertEquals(true, signed.signature().list("openItems").first()["critical"]!!.jsonPrimitive.boolean)
        assertEquals("true", events(a, projectId).single().payload["override"]?.jsonPrimitive?.contentOrNull)

        // Without a critical item open nobody needs a reason, and a member who sends one is refused all the same.
        val clean = company()
        val cleanProject = project(clean).text("id")!!
        issue(clean, cleanProject, "Retoque") { put("critical", true) }.also { move(clean, it, "CLOSED") }
        val first = draft(clean, cleanProject).text("id")!!
        assertEquals(HttpStatusCode.Forbidden, sign(clean, first, clean.memberToken, signing(overrideReason = "só por precaução")).status)
        val noOverride = sign(clean, first, clean.memberToken)
        assertEquals(HttpStatusCode.OK, noOverride.status, noOverride.toString())
        assertNull(noOverride.signature()["override"] as? JsonObject)
        assertEquals("false", events(clean, cleanProject).single().payload["override"]?.jsonPrimitive?.contentOrNull)

        // An operator opening the company stands for its administrator.
        val operatorCompany = company()
        val operatorProject = project(operatorCompany).text("id")!!
        issue(operatorCompany, operatorProject, "Quadro elétrico") { put("critical", true) }
        val viaOperator = draft(operatorCompany, operatorProject).text("id")!!
        val byOperator = sign(operatorCompany, viaOperator, operatorCompany.operatorToken, signing(overrideReason = "Autorizado pelo diretor"))
        assertEquals(HttpStatusCode.OK, byOperator.status, byOperator.toString())
        assertEquals("Autorizado pelo diretor", byOperator.signature()["override"]!!.jsonObject.str("reason"))
    }

    @Test
    fun `a project with a signed handover cannot be deleted, and one with only drafts takes them along`() = dashboardApiTest(mongo) {
        val a = company()
        val withDraft = project(a).text("id")!!
        val draftId = draft(a, withDraft).text("id")!!
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$withDraft").status)
        assertEquals(HttpStatusCode.NotFound, a.get(handoverAt(draftId)).status, "the draft went with its project")

        val signedProject = project(a).text("id")!!
        val signedId = draft(a, signedProject).text("id")!!
        assertEquals(HttpStatusCode.OK, sign(a, signedId).status)
        val refused = a.delete("$api/projects/$signedProject")
        assertEquals(HttpStatusCode.Conflict, refused.status, refused.toString())
        assertEquals("has_handover", refused.error)
        assertEquals("true", a.get(handoverAt(signedId)).text("signed"), "the refusal deleted nothing")
        assertEquals(HttpStatusCode.OK, a.get("$api/projects/$signedProject").status)
    }

    // ── The PDF ───────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the PDF of a draft shows what is open today and boxes to sign, and a signed one shows the signatures and how they were made`() = dashboardApiTest(mongo) {
        val a = company()
        val projectNumber: String
        val projectId = project(a) { put("address", "Rua das Flores 1") }.also { projectNumber = it.text("number")!! }.text("id")!!
        issue(a, projectId, "Porta da sala a raspar") { put("priority", "HIGH"); put("location", "Sala") }
        val id = draft(a, projectId) {
            put("kind", "DEFINITIVE"); put("clientRepName", "Maria Silva"); put("clientRepRole", "Proprietária")
            putJsonArray("reservations") { add("Pintura do teto do quarto") }; putJsonArray("delivered") { add("3 jogos de chaves") }
            put("warrantyMonths", 24); put("notes", "Receção na presença do cliente")
        }.text("id")!!

        val pdf = a.download("${handoverAt(id)}/pdf")
        assertEquals(HttpStatusCode.OK, pdf.status)
        assertEquals(ContentType.Application.Pdf, pdf.contentType?.withoutParameters())
        assertEquals("%PDF-", String(pdf.bytes.copyOfRange(0, 5)))
        assertTrue(pdf.headers[HttpHeaders.ContentDisposition]!!.contains("handover-AR-001-$projectNumber"), pdf.headers[HttpHeaders.ContentDisposition])
        val before = textOf(pdf.bytes)
        for (shown in listOf("AR-001", projectNumber, "Rua das Flores 1", "Maria Silva", "Proprietária", "Pintura do teto do quarto", "3 jogos de chaves", "Receção na presença do cliente", "Porta da sala a raspar")) {
            assertTrue(before.contains(shown), "the draft's PDF shows $shown: $before")
        }
        assertTrue(before.uppercase().contains("RASCUNHO"), "and says it is a draft (the status line is in capitals): $before")

        // Signed: the record's own pending items, the names, when and from where.
        issue(a, projectId, "Pendência de depois")
        assertEquals(HttpStatusCode.OK, sign(a, id).status)
        val signedText = textOf(a.download("${handoverAt(id)}/pdf").bytes)
        for (shown in listOf("Maria Silva", "Joana Costa", "Porta da sala a raspar", "85.240.1.2", "Safari")) assertTrue(signedText.contains(shown), "the signed PDF shows $shown: $signedText")
        assertFalse(signedText.uppercase().contains("RASCUNHO"), "a signed record is no draft: $signedText")
        assertFalse(signedText.contains(a.admin.email), "the staff member's e-mail is not printed: $signedText")
        assertTrue(signedText.contains("Pendência de depois"), "the items open when it was signed, which includes the one made after the draft's PDF: $signedText")

        // The critical items left open are said, with the reason.
        val b = company()
        val projectB = project(b).text("id")!!
        issue(b, projectB, "Fuga na casa de banho") { put("critical", true) }
        val idB = draft(b, projectB).text("id")!!
        assertEquals(HttpStatusCode.OK, sign(b, idB, body = signing(overrideReason = "Reparação marcada para segunda")).status)
        val overridden = textOf(b.download("${handoverAt(idB)}/pdf").bytes)
        assertTrue(overridden.uppercase().contains("ITENS CRÍTICOS DEIXADOS EM ABERTO") && overridden.contains("Itens críticos por fechar: 1") && overridden.contains("Reparação marcada para segunda") && overridden.contains("Fuga na casa de banho"), overridden)
    }

    @Test
    fun `the PDF holds long wording and a long list of pending items over several pages without losing any`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val longTitle = "Reparar o remate da janela do quarto virado a norte onde se vê a infiltração ".repeat(2).trim().take(150)
        issue(a, projectId, longTitle) { put("location", "x".repeat(120)); put("priority", "HIGH") }
        repeat(39) { issue(a, projectId, "Pendência ${it + 1}") }
        val id = draft(a, projectId) {
            putJsonArray("reservations") { repeat(30) { add("Reserva número ${it + 1}: ${"detalhe ".repeat(20)}".trim()) } }
            put("notes", "Nota ".repeat(300).trim())
        }.text("id")!!
        val draftPdf = a.download("${handoverAt(id)}/pdf")
        assertEquals(HttpStatusCode.OK, draftPdf.status)
        assertTrue(pagesOf(draftPdf.bytes) >= 2, "the draft runs to several pages")

        assertEquals(HttpStatusCode.OK, sign(a, id).status)
        val signed = a.download("${handoverAt(id)}/pdf")
        val text = textOf(signed.bytes)
        assertTrue(pagesOf(signed.bytes) >= 3, "the signed one too: ${pagesOf(signed.bytes)}")
        for (shown in listOf("Pendência 1", "Pendência 20", "Pendência 39", "Reserva número 30", "Maria Silva", "Joana Costa")) assertTrue(text.contains(shown), "missing $shown")
        assertTrue(text.contains("Reparar o remate da janela"), "the long title is there")
        assertEquals(HttpStatusCode.OK, a.get("${handoverAt(id)}/pdf").status)
    }
}
