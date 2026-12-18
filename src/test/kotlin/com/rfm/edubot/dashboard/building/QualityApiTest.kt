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
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Clock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Quality control over HTTP: the templates of a company, the checks made from them, the answer to each point, the
 * signature that locks a check and the rules it keeps, the correction with its reason, the issue raised for a
 * non-conform point, the photos that are evidence, and what a project and an agent run see of it all.
 */
class QualityApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("quality_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun checksOf(projectId: String) = "$api/projects/$projectId/quality"

    private fun checkAt(checkId: String) = "$api/quality/checks/$checkId"

    private suspend fun DashboardApi.newProject(company: TestCompany): String =
        project(company).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.employee(company: TestCompany, name: String = "Rui Pinto"): String =
        company.post("/app/api/crm/employees") { put("name", name); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String = "Betão do Norte"): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!

    /** A template with the given points (text to whether a photo is required). */
    private suspend fun DashboardApi.template(company: TestCompany, name: String, kind: String = "CHECKLIST", vararg points: Pair<String, Boolean>): Reply =
        company.post("$api/quality/templates") {
            put("name", name)
            put("kind", kind)
            putJsonArray("items") { points.forEach { (text, photo) -> addJsonObject { put("text", text); put("requirePhoto", photo) } } }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    /** A check of [projectId] typed point by point (two points when none are given). */
    private suspend fun DashboardApi.newCheck(company: TestCompany, projectId: String, title: String = "Armaduras", vararg points: String, body: JsonObjectBuilder.() -> Unit = {}): Reply =
        checkOf(company, projectId, title, points.toList().ifEmpty { listOf("Espaçamento dos varões", "Recobrimento") }, body)

    private suspend fun DashboardApi.checkOf(company: TestCompany, projectId: String, title: String, points: List<String>, body: JsonObjectBuilder.() -> Unit): Reply =
        company.post(checksOf(projectId)) {
            put("title", title)
            putJsonArray("items") { points.forEach { addJsonObject { put("text", it) } } }
            body()
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private fun Reply.points(): List<JsonObject> = list("items")

    /** What stands in the way of signing the check, as the codes it carries. */
    private fun Reply.blockers(): List<String> = obj["blockers"]!!.jsonArray.map { it.jsonPrimitive.content }

    private fun Reply.pointId(index: Int): String = points()[index].str("id")!!

    private suspend fun DashboardApi.answer(company: TestCompany, checkId: String, pointId: String, result: String, note: String? = null): Reply =
        company.patch("${checkAt(checkId)}/items/$pointId") { put("result", result); note?.let { put("note", it) } }

    private suspend fun DashboardApi.photoOf(company: TestCompany, projectId: String, checkId: String?, pointId: String? = null): Reply =
        company.upload(
            "$api/projects/$projectId/photos", "ponto.jpg", JPEG_BYTES,
            listOfNotNull(checkId?.let { "checkId" to it }, pointId?.let { "checkItemId" to it }).toMap(),
        )

    private suspend fun DashboardApi.raise(company: TestCompany, checkId: String, pointId: String, owner: String?, due: String?): Reply =
        company.post("${checkAt(checkId)}/items/$pointId/issue") { owner?.let { put("employeeId", it) }; due?.let { put("dueDate", it) } }

    private suspend fun DashboardApi.signOffOf(company: TestCompany, checkId: String): Reply = company.post("${checkAt(checkId)}/sign-off")

    /** A check whose points are all answered conform, signed off. */
    private suspend fun DashboardApi.signedCheck(company: TestCompany, projectId: String, vararg points: String, body: JsonObjectBuilder.() -> Unit = {}): Reply {
        val check = checkOf(company, projectId, "Assinada", points.toList(), body)
        val id = check.text("id")!!
        check.points().forEach { assertEquals(HttpStatusCode.OK, answer(company, id, it.str("id")!!, "CONFORM").status) }
        return signOffOf(company, id).also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
    }

    @Test
    fun `quality answers 403 without the projects or the issues module, 404 for another company's records, and refuses a malformed body`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        // Projects alone is not enough (its non-conformities are issues), and neither is a company with no building pages.
        listOf(company(listOf(DashboardModules.CLIENTS, DashboardModules.PROJECTS)), company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))).forEach { off ->
            assertEquals(HttpStatusCode.Forbidden, off.get("$api/quality/templates").status)
            assertEquals(HttpStatusCode.Forbidden, off.get(checksOf(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post(checksOf(missing)) { put("title", "x") }.status)
            assertEquals(HttpStatusCode.Forbidden, off.get(checkAt(missing)).status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${checkAt(missing)}/sign-off").status)
            assertEquals(HttpStatusCode.Forbidden, off.post("${checkAt(missing)}/correct") { put("reason", "x") }.status)
        }

        val a = company()
        val b = company()
        val project = newProject(a)
        val tpl = template(a, "Betonagem", "CHECKLIST", "Armaduras" to false).text("id")!!
        val check = newCheck(a, project).text("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(checksOf(project)).status)
        assertEquals(HttpStatusCode.NotFound, b.post(checksOf(project)) { put("title", "x") }.status, "a project of another company is not found")
        assertEquals(HttpStatusCode.NotFound, b.get(checkAt(check)).status)
        assertEquals(HttpStatusCode.NotFound, b.patch(checkAt(check)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete(checkAt(check)).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${checkAt(check)}/sign-off").status)
        assertEquals(HttpStatusCode.NotFound, b.post("${checkAt(check)}/correct") { put("reason", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.patch("$api/quality/templates/$tpl") { put("name", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete("$api/quality/templates/$tpl").status)
        assertEquals(0, b.get("$api/quality/templates").array.size, "a company lists its own templates")
        assertEquals("Armaduras", a.get(checkAt(check)).text("title"), "and none of it touched the check")
        assertEquals(HttpStatusCode.NotFound, a.get(checkAt(missing)).status)
        assertEquals("invalid_id", a.get(checkAt("not-an-id")).error)
        assertEquals("invalid_body", a.sendMalformed("POST", checksOf(project)).error)
        assertEquals("invalid_body", a.sendMalformed("PATCH", checkAt(check)).error)
        assertEquals("invalid_body", a.sendMalformed("POST", "$api/quality/templates").error)
    }

    @Test
    fun `templates are a company's, refuse what is malformed and keep a point's id when it is edited`() = dashboardApiTest(mongo) {
        val a = company()
        val created = a.post("$api/quality/templates") {
            put("name", "  Betonagem de laje  ")
            put("kind", "HIDDEN_WORK")
            put("description", "Antes de cobrir")
            putJsonArray("items") {
                addJsonObject { put("text", "Armaduras limpas"); put("requirePhoto", true) }
                addJsonObject { put("text", "   ") }
                addJsonObject { put("text", "Cofragem estanque") }
            }
        }
        assertEquals(HttpStatusCode.Created, created.status, created.toString())
        assertEquals(listOf("Betonagem de laje", "HIDDEN_WORK", "Antes de cobrir"), listOf("name", "kind", "description").map { created.text(it) })
        assertEquals(listOf("Armaduras limpas" to true, "Cofragem estanque" to false), created.list("items").map { it.str("text")!! to (it.str("requirePhoto") == "true") }, "a blank row is dropped")

        suspend fun refused(error: String, body: JsonObjectBuilder.() -> Unit) {
            val reply = a.post("$api/quality/templates", body = body)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error)
        }
        val one: JsonObjectBuilder.() -> Unit = { putJsonArray("items") { addJsonObject { put("text", "x") } } }
        refused("name_required") { one() }
        refused("name_required") { put("name", "  "); one() }
        refused("items_required") { put("name", "Sem pontos") }
        refused("items_required") { put("name", "Só vazios"); putJsonArray("items") { addJsonObject { put("text", " ") } } }
        refused("name_too_long") { put("name", "x".repeat(161)); one() }
        refused("invalid_kind") { put("name", "x"); put("kind", "OTHER"); one() }
        refused("description_too_long") { put("name", "x"); put("description", "y".repeat(1001)); one() }
        refused("item_text_too_long") { put("name", "x"); putJsonArray("items") { addJsonObject { put("text", "y".repeat(301)) } } }
        refused("too_many_items") { put("name", "x"); putJsonArray("items") { repeat(101) { n -> addJsonObject { put("text", "Ponto $n") } } } }

        val id = created.text("id")!!
        val first = created.list("items")[0].str("id")!!
        val kept = a.patch("$api/quality/templates/$id") { put("name", "Betonagem") }
        assertEquals(listOf("Betonagem", "2"), listOf(kept.text("name"), kept.list("items").size.toString()), "an edit without points keeps them")
        val edited = a.patch("$api/quality/templates/$id") {
            putJsonArray("items") {
                addJsonObject { put("id", first); put("text", "Armaduras limpas e sem óxido") }
                addJsonObject { put("text", "Distanciadores colocados") }
            }
        }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals(listOf(first), edited.list("items").map { it.str("id")!! }.take(1), "the point sent back with its id keeps it")
        assertEquals(listOf("Armaduras limpas e sem óxido", "Distanciadores colocados"), edited.list("items").map { it.str("text")!! })
        assertEquals(true, edited.list("items")[0].str("requirePhoto") == "true", "and what it asked for")
        assertEquals("items_required", a.patch("$api/quality/templates/$id") { putJsonArray("items") { } }.error)
        val same = a.patch("$api/quality/templates/$id") { put("name", "Betonagem") }
        assertEquals(edited.text("updatedAt"), same.text("updatedAt"), "nothing changed, nothing was written")

        template(a, "Alvenarias", "CHECKLIST", "Prumo" to false)
        assertEquals(listOf("Alvenarias", "Betonagem"), a.get("$api/quality/templates").array.map { it.jsonObject.str("name")!! }, "listed by name")

        assertEquals(HttpStatusCode.OK, a.delete("$api/quality/templates/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.delete("$api/quality/templates/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.patch("$api/quality/templates/$id") { put("name", "x") }.status)
    }

    @Test
    fun `a check starts with a copy of its template's points, is numbered per company and refuses what is malformed`() = dashboardApiTest(mongo) {
        val a = company()
        val b = company()
        val project = newProject(a)
        twoPhases(a, project)
        val phase = a.get("$api/projects/$project").list("phases")[1].str("id")!!
        val person = employee(a)
        val tpl = template(a, "Betonagem de laje", "HIDDEN_WORK", "Armaduras limpas" to true, "Cofragem estanque" to false, "Espessura da laje" to false)
        val templatePoints = tpl.list("items").map { it.str("id")!! }

        val check = a.post(checksOf(project)) {
            put("templateId", tpl.text("id")!!)
            put("location", "Piso 2, bloco B")
            put("inspectorId", person)
            put("phaseId", phase)
        }
        assertEquals(HttpStatusCode.Created, check.status, check.toString())
        assertEquals(listOf("FV-001", "Betonagem de laje", "HIDDEN_WORK", "OPEN", a.day()), listOf("number", "title", "kind", "status", "date").map { check.text(it) })
        assertEquals(listOf("Rui Pinto", "Estrutura", "Betonagem de laje", "Piso 2, bloco B"), listOf("inspectorName", "phaseName", "templateName", "location").map { check.text(it) })
        assertEquals(listOf("Armaduras limpas", "Cofragem estanque", "Espessura da laje"), check.points().map { it.str("text")!! })
        assertEquals(listOf("PENDING"), check.points().map { it.str("result") }.distinct(), "every point starts unanswered")
        assertEquals(true, check.points()[0].str("requirePhoto") == "true")
        assertTrue(check.points().none { it.str("id") in templatePoints }, "the points are the check's own")
        assertEquals(listOf("pending_items", "photo_missing"), check.blockers(), "an unanswered check of hidden work also lacks its photo")
        assertEquals(3, check.int("pending"))

        a.patch("$api/quality/templates/${tpl.text("id")}") { put("name", "Outro nome"); putJsonArray("items") { addJsonObject { put("text", "Só um") } } }
        assertEquals(listOf("Betonagem de laje", 3), a.get(checkAt(check.text("id")!!)).let { listOf(it.text("title"), it.points().size) }, "editing the template changes no check made from it")

        val typed = newCheck(a, project, "Rebocos", "Planeza", "Aderência")
        assertEquals(listOf("FV-002", "CHECKLIST", "Rebocos"), listOf("number", "kind", "title").map { typed.text(it) })
        assertEquals("FV-001", newCheck(b, newProject(b)).text("number"), "the other company counts its own")

        suspend fun refused(error: String, body: JsonObjectBuilder.() -> Unit) {
            val reply = a.post(checksOf(project), body = body)
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error)
        }
        val points: JsonObjectBuilder.() -> Unit = { putJsonArray("items") { addJsonObject { put("text", "Ponto") } } }
        refused("title_required") { points() }
        refused("title_required") { put("title", "  "); points() }
        refused("items_required") { put("title", "Sem pontos") }
        refused("title_too_long") { put("title", "x".repeat(161)); points() }
        refused("invalid_kind") { put("title", "x"); put("kind", "OTHER"); points() }
        refused("location_too_long") { put("title", "x"); put("location", "y".repeat(161)); points() }
        refused("notes_too_long") { put("title", "x"); put("notes", "y".repeat(4001)); points() }
        refused("invalid_date") { put("title", "x"); put("date", "ontem"); points() }
        refused("phase_not_found") { put("title", "x"); put("phaseId", "nope"); points() }
        refused("employee_not_found") { put("title", "x"); put("inspectorId", ObjectId().toHexString()); points() }
        refused("template_not_found") { put("templateId", ObjectId().toHexString()) }
        refused("template_not_found") { put("templateId", "not-an-id") }
        refused("item_text_too_long") { put("title", "x"); putJsonArray("items") { addJsonObject { put("text", "y".repeat(301)) } } }
        refused("invalid_result") { put("title", "x"); putJsonArray("items") { addJsonObject { put("text", "p"); put("result", "MAYBE") } } }
        refused("too_many_items") { put("title", "x"); putJsonArray("items") { repeat(101) { n -> addJsonObject { put("text", "Ponto $n") } } } }
        assertEquals(HttpStatusCode.NotFound, a.post(checksOf(ObjectId().toHexString())) { put("title", "x"); points() }.status)
        assertEquals("2", a.get(checksOf(project)).int("open").toString(), "none of the refused ones was kept")

        val dated = newCheck(a, project, "Com dia", "Ponto") { put("date", a.day(-3)) }
        assertEquals(a.day(-3), dated.text("date"))
    }

    @Test
    fun `a point is answered with a result and a note, an open check is edited as a whole, and what it refuses names the field`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val check = newCheck(a, project, "Armaduras", "Espaçamento", "Recobrimento", "Diâmetro")
        val id = check.text("id")!!
        val (first, second) = check.pointId(0) to check.pointId(1)

        val answered = answer(a, id, first, "conform", "Medido com fita")
        assertEquals(HttpStatusCode.OK, answered.status, answered.toString())
        assertEquals(listOf("CONFORM", "Medido com fita"), listOf("result", "note").map { answered.points()[0].str(it) })
        assertEquals(listOf(1, 2, 0, 0), listOf(answered.int("conform"), answered.int("pending"), answered.int("nonConform"), answered.int("notApplicable")))
        val same = answer(a, id, first, "CONFORM")
        assertEquals(answered.text("updatedAt"), same.text("updatedAt"), "an answer that changes nothing writes nothing")
        assertEquals("", answer(a, id, first, "CONFORM", "").points()[0].str("note").orEmpty(), "a blank note clears it")

        assertEquals("invalid_result", answer(a, id, first, "MAYBE").error)
        assertEquals("note_too_long", answer(a, id, first, "CONFORM", "x".repeat(1001)).error)
        assertEquals(HttpStatusCode.NotFound, answer(a, id, "no-such-point", "CONFORM").status)
        assertEquals(HttpStatusCode.NotFound, answer(a, ObjectId().toHexString(), first, "CONFORM").status)
        val events = DomainEventLog(mongo)
        suspend fun types() = events.timeline(a.tenant.id, SubjectRef(SubjectTypes.QUALITY_CHECK, id)).map { it.type }
        assertEquals(listOf(DomainEventTypes.QUALITY_CHECK_CREATED), types(), "answering a point is not an event of its own")

        val edited = a.patch(checkAt(id)) {
            put("title", "Armaduras do piso 2")
            put("location", "Piso 2")
            put("notes", "Visita com o projetista")
            putJsonArray("items") {
                addJsonObject { put("id", first); put("text", "Espaçamento dos varões"); put("result", "NON_CONFORM") }
                addJsonObject { put("id", second); put("note", "Falta medir") }
                addJsonObject { put("text", "Distanciadores") }
                addJsonObject { put("text", "  ") }
            }
        }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals(listOf("Armaduras do piso 2", "Piso 2", "Visita com o projetista"), listOf("title", "location", "notes").map { edited.text(it) })
        assertEquals(listOf(first, second), edited.points().take(2).map { it.str("id")!! }, "the points sent back keep their ids")
        assertEquals(listOf("NON_CONFORM", "PENDING", "PENDING"), edited.points().map { it.str("result") })
        assertEquals(listOf("Espaçamento dos varões", "Recobrimento", "Distanciadores"), edited.points().map { it.str("text")!! }, "a point sent without its text keeps it; a blank row is dropped")
        assertEquals("Falta medir", edited.points()[1].str("note"))
        assertEquals(listOf(DomainEventTypes.QUALITY_CHECK_UPDATED, DomainEventTypes.QUALITY_CHECK_CREATED), types())

        val unchanged = a.patch(checkAt(id)) { put("title", "Armaduras do piso 2") }
        assertEquals(edited.text("updatedAt"), unchanged.text("updatedAt"), "an edit that changes nothing writes nothing")
        assertEquals("items_required", a.patch(checkAt(id)) { putJsonArray("items") { } }.error)
        assertEquals("title_required", a.patch(checkAt(id)) { put("title", " ") }.error)
        assertEquals("invalid_result", a.patch(checkAt(id)) { putJsonArray("items") { addJsonObject { put("text", "p"); put("result", "X") } } }.error)
        assertEquals("", a.patch(checkAt(id)) { put("location", "") }.text("location").orEmpty(), "a blank place clears it")
    }

    @Test
    fun `a check is signed off only when it is complete, and is locked once it is`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val tpl = template(a, "Pavimento", "CHECKLIST", "Planeza" to true, "Juntas" to false)
        val check = a.post(checksOf(project)) { put("templateId", tpl.text("id")!!) }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        val id = check.text("id")!!
        val (flat, joints) = check.pointId(0) to check.pointId(1)

        suspend fun blockedBy(vararg codes: String) {
            val reply = signOffOf(a, id)
            assertEquals(HttpStatusCode.Conflict, reply.status, reply.toString())
            assertEquals("sign_off_blocked", reply.error)
            assertEquals(codes.toList(), reply.detail!!.split(","))
        }
        blockedBy("pending_items")
        answer(a, id, flat, "CONFORM")
        answer(a, id, joints, "NOT_APPLICABLE")
        blockedBy("photo_missing")
        assertEquals(listOf("photo_missing"), a.get(checkAt(id)).blockers())
        val photo = photoOf(a, project, id, flat)
        assertEquals(HttpStatusCode.Created, photo.status, photo.toString())
        assertEquals(emptyList(), a.get(checkAt(id)).blockers(), "nothing is in the way now")

        val signedOff = signOffOf(a, id)
        assertEquals(HttpStatusCode.OK, signedOff.status, signedOff.toString())
        assertEquals(listOf("SIGNED_OFF", a.admin.email), listOf(signedOff.text("status"), signedOff.text("signedOffBy")))
        assertNotNull(signedOff.text("signedOffAt"))
        val events = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.QUALITY_CHECK, id)).map { it.type }
        assertEquals(listOf(DomainEventTypes.QUALITY_CHECK_SIGNED_OFF, DomainEventTypes.QUALITY_CHECK_CREATED), events)

        assertEquals("signed_off", signOffOf(a, id).error)
        assertEquals(HttpStatusCode.Conflict, a.patch(checkAt(id)) { put("title", "Outro") }.status)
        assertEquals("signed_off", a.patch(checkAt(id)) { put("title", "Outro") }.error)
        assertEquals("signed_off", answer(a, id, flat, "NON_CONFORM").error)
        assertEquals("signed_off", a.delete(checkAt(id)).error)
        assertEquals(HttpStatusCode.OK, a.get(checkAt(id)).status, "and it is still there")
        assertEquals("Pavimento", a.get(checkAt(id)).text("title"))

        // Work about to be covered: a photo of the check, and every point conform.
        val hidden = newCheck(a, project, "Tubagens antes do enchimento", "Pressão", "Isolamento") { put("kind", "HIDDEN_WORK") }
        val hiddenId = hidden.text("id")!!
        hidden.points().forEach { answer(a, hiddenId, it.str("id")!!, "CONFORM") }
        val withoutPhoto = signOffOf(a, hiddenId)
        assertEquals(listOf("sign_off_blocked", "photo_missing"), listOf(withoutPhoto.error, withoutPhoto.detail), "a check of hidden work needs a photo even when no point asks for one")
        photoOf(a, project, hiddenId)
        assertEquals(HttpStatusCode.OK, signOffOf(a, hiddenId).status, "a photo of the check as a whole is enough")

        val faulty = newCheck(a, project, "Pintura", "Cobertura") { put("kind", "HIDDEN_WORK") }
        val faultyId = faulty.text("id")!!
        answer(a, faultyId, faulty.pointId(0), "NON_CONFORM")
        photoOf(a, project, faultyId)
        val notCovered = signOffOf(a, faultyId)
        assertEquals(listOf("non_conformity_missing", "hidden_work_not_conform"), notCovered.detail!!.split(","), "work that is not conform is not approved to be covered, issue or no")

    }

    @Test
    fun `a non-conform point raises an issue with an owner and a day, and the issue knows where it came from`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val person = employee(a)
        val vendor = supplier(a)
        val check = newCheck(a, project, "Fachada", "Planeza do reboco", "Cor") { put("location", "Alçado norte") }
        val id = check.text("id")!!
        val (flat, colour) = check.pointId(0) to check.pointId(1)
        answer(a, id, flat, "NON_CONFORM", "Desvio de 2 cm em 2 m")
        answer(a, id, colour, "CONFORM")
        assertEquals(1, a.get(checkAt(id)).int("openNonConformities"), "a non-conform point with no issue yet is still to follow up")

        assertEquals("item_not_non_conform", raise(a, id, colour, person, a.day(7)).error)
        assertEquals(HttpStatusCode.NotFound, raise(a, id, "no-such-point", person, a.day(7)).status)
        assertEquals("owner_required", raise(a, id, flat, null, a.day(7)).error)
        assertEquals("due_date_required", raise(a, id, flat, person, null).error)
        assertEquals("invalid_date", raise(a, id, flat, person, "amanhã").error)
        assertEquals("employee_not_found", raise(a, id, flat, ObjectId().toHexString(), a.day(7)).error)

        val raised = raise(a, id, flat, person, a.day(7))
        assertEquals(HttpStatusCode.Created, raised.status, raised.toString())
        val issue = raised.points()[0]["issue"]!!.jsonObject
        assertEquals(listOf("OC-001", "Planeza do reboco", "OPEN", a.day(7), "Rui Pinto"), listOf("number", "title", "status", "dueDate", "assigneeName").map { issue.str(it) })

        val stored = a.get("$api/issues/${issue.str("id")}")
        assertEquals(listOf("DEFECT", "Alçado norte", person, "FV-001", "Fachada"), listOf("kind", "location", "employeeId", "checkNumber", "checkTitle").map { stored.text(it) }, "the issue is a defect placed where the check was, and says where it came from")
        assertEquals("Desvio de 2 cm em 2 m", stored.text("description"), "the inspector's note is what the issue says")
        assertEquals(1, raised.int("openNonConformities"), "an open issue is still a non-conformity to follow up")

        val again = raise(a, id, flat, person, a.day(7))
        assertEquals(listOf(HttpStatusCode.Conflict, "item_has_issue", "OC-001"), listOf(again.status, again.error, again.detail))

        a.patch("$api/issues/${issue.str("id")}") { put("status", "RESOLVED") }
        assertEquals(0, a.get(checkAt(id)).int("openNonConformities"), "a resolved issue has been followed up")
        assertEquals(HttpStatusCode.OK, signOffOf(a, id).status, "with an issue for the non-conformity the check can be signed")

        // A supplier can answer for it, and a deleted issue leaves the point to be followed up again.
        val second = newCheck(a, project, "Cobertura", "Impermeabilização")
        val secondId = second.text("id")!!
        answer(a, secondId, second.pointId(0), "NON_CONFORM")
        val bySupplier = a.post("${checkAt(secondId)}/items/${second.pointId(0)}/issue") { put("supplierId", vendor); put("dueDate", a.day(3)); put("title", "Refazer impermeabilização") }
        assertEquals(HttpStatusCode.Created, bySupplier.status, bySupplier.toString())
        assertEquals(listOf("Refazer impermeabilização", "Betão do Norte"), listOf("title", "assigneeName").map { bySupplier.points()[0]["issue"]!!.jsonObject.str(it) })
        a.delete("$api/issues/${bySupplier.points()[0]["issue"]!!.jsonObject.str("id")}")
        val afterDelete = a.get(checkAt(secondId))
        assertTrue(afterDelete.points()[0]["issue"] is JsonNull, "the point no longer has an issue")
        assertEquals(1, afterDelete.int("openNonConformities"))
        assertEquals(HttpStatusCode.Created, raise(a, secondId, second.pointId(0), person, a.day(2)).status, "and it can be raised again")
    }

    @Test
    fun `a signed-off check is corrected only with a reason, which stays with what changed`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val person = employee(a)
        val open = newCheck(a, project, "Em curso", "Ponto")
        assertEquals("not_signed_off", a.post("${checkAt(open.text("id")!!)}/correct") { put("reason", "x") }.error, "an open check is just edited")

        val check = signedCheck(a, project, "Espessura", "Planeza")
        val id = check.text("id")!!
        val (thickness, flat) = check.pointId(0) to check.pointId(1)
        suspend fun correct(reason: String?, vararg changes: Triple<String, String?, String?>) = a.post("${checkAt(id)}/correct") {
            reason?.let { put("reason", it) }
            putJsonArray("items") { changes.forEach { (item, result, note) -> addJsonObject { put("id", item); result?.let { r -> put("result", r) }; note?.let { n -> put("note", n) } } } }
        }

        assertEquals("reason_required", correct(null, Triple(thickness, "NON_CONFORM", null)).error)
        assertEquals("reason_required", correct("   ", Triple(thickness, "NON_CONFORM", null)).error)
        assertEquals("reason_too_long", correct("r".repeat(501), Triple(thickness, "NON_CONFORM", null)).error)
        assertEquals("nothing_to_correct", correct("Engano").error)
        assertEquals("nothing_to_correct", correct("Engano", Triple(thickness, "CONFORM", null)).error, "the same result is no correction")
        assertEquals("invalid_result", correct("Engano", Triple(thickness, "PENDING", null)).error, "a signed-off point is never unanswered again")
        assertEquals("invalid_result", correct("Engano", Triple(thickness, "MAYBE", null)).error)
        assertEquals("item_not_found", correct("Engano", Triple("no-such-point", "CONFORM", null)).error)
        assertEquals("note_too_long", correct("Engano", Triple(thickness, null, "n".repeat(1001))).error)

        val done = correct("Medição refeita com o fiscal", Triple(thickness, "NON_CONFORM", "Só 9 cm"), Triple(flat, null, "Confirmado"))
        assertEquals(HttpStatusCode.OK, done.status, done.toString())
        assertEquals(listOf("SIGNED_OFF", "NON_CONFORM", "Só 9 cm", "Confirmado"), listOf(done.text("status"), done.points()[0].str("result"), done.points()[0].str("note"), done.points()[1].str("note")))
        val log = done.list("corrections").single()
        assertEquals(listOf("Medição refeita com o fiscal", a.admin.email), listOf("reason", "by").map { log.str(it) })
        val changes = log.list("changes")
        assertEquals(listOf(listOf(thickness, "Espessura", "CONFORM", "NON_CONFORM"), listOf(flat, "Planeza", "CONFORM", "CONFORM")), changes.map { c -> listOf("itemId", "text", "from", "to").map { c.str(it)!! } }, "a note-only change has the same result both sides")
        assertEquals(1, done.int("openNonConformities"), "the point that turned non-conform has no issue yet")
        assertTrue(DomainEventTypes.QUALITY_CHECK_CORRECTED in DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.QUALITY_CHECK, id)).map { it.type })

        val followUp = raise(a, id, thickness, person, a.day(5))
        assertEquals(HttpStatusCode.Created, followUp.status, "a signed-off check can still be given its follow-up: " + followUp.toString())
        assertEquals("SIGNED_OFF", followUp.text("status"))
        assertEquals(1, followUp.list("corrections").size, "raising the issue is no correction")

        val twice = correct("Outra vez", Triple(flat, "NON_CONFORM", null))
        assertEquals(2, twice.list("corrections").size, "every correction stays")

        // Covered work that was approved can't be corrected into one that is not conform.
        val hidden = newCheck(a, project, "Antes de cobrir", "Estanquidade") { put("kind", "HIDDEN_WORK") }
        val hiddenId = hidden.text("id")!!
        answer(a, hiddenId, hidden.pointId(0), "CONFORM")
        photoOf(a, project, hiddenId)
        signOffOf(a, hiddenId)
        val blocked = a.post("${checkAt(hiddenId)}/correct") { put("reason", "Descoberto depois"); putJsonArray("items") { addJsonObject { put("id", hidden.pointId(0)); put("result", "NON_CONFORM") } } }
        assertEquals(listOf(HttpStatusCode.Conflict, "correction_blocked", "hidden_work_not_conform"), listOf(blocked.status, blocked.error, blocked.detail))
        assertEquals("CONFORM", a.get(checkAt(hiddenId)).points()[0].str("result"), "and nothing was changed")

        // A point that was not applicable can't become conform without the photo it asks for.
        val template = template(a, "Com foto", "CHECKLIST", "Marcação" to true)
        val photoCheck = a.post(checksOf(project)) { put("templateId", template.text("id")!!) }
        val photoCheckId = photoCheck.text("id")!!
        answer(a, photoCheckId, photoCheck.pointId(0), "NOT_APPLICABLE")
        signOffOf(a, photoCheckId)
        val noPhoto = a.post("${checkAt(photoCheckId)}/correct") { put("reason", "Afinal aplica-se"); putJsonArray("items") { addJsonObject { put("id", photoCheck.pointId(0)); put("result", "CONFORM") } } }
        assertEquals(listOf("correction_blocked", "photo_missing"), listOf(noPhoto.error, noPhoto.detail))
        photoOf(a, project, photoCheckId, photoCheck.pointId(0))
        assertEquals(HttpStatusCode.OK, a.post("${checkAt(photoCheckId)}/correct") { put("reason", "Afinal aplica-se"); putJsonArray("items") { addJsonObject { put("id", photoCheck.pointId(0)); put("result", "CONFORM") } } }.status)
    }

    @Test
    fun `photos are evidence for a check or one of its points, stay inside the team by default and can't be taken from a signed-off check`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val elsewhere = newProject(a)
        val check = newCheck(a, project, "Armaduras", "Espaçamento", "Recobrimento")
        val id = check.text("id")!!
        val point = check.pointId(0)

        assertEquals("check_not_found", photoOf(a, project, ObjectId().toHexString()).error)
        assertEquals("check_not_found", photoOf(a, project, "not-an-id").error)
        assertEquals("check_not_found", photoOf(a, elsewhere, id).error, "a check of another project is not its evidence")
        assertEquals("check_item_not_found", photoOf(a, project, id, "no-such-point").error)
        assertEquals("check_item_not_found", photoOf(a, project, null, point).error, "a point without its check is nothing")

        val ofPoint = photoOf(a, project, id, point)
        assertEquals(HttpStatusCode.Created, ofPoint.status, ofPoint.toString())
        assertEquals(listOf(id, point, "false"), listOf("checkId", "checkItemId", "shared").map { ofPoint.text(it) }, "evidence stays inside the team unless it is shared on purpose")
        val ofCheck = photoOf(a, project, id)
        assertEquals(HttpStatusCode.Created, ofCheck.status, ofCheck.toString())
        val shown = a.get(checkAt(id))
        assertEquals(listOf(1, 0), shown.points().map { it.int("photoCount") })
        assertEquals(listOf(point, null), shown.list("photos").map { it.str("checkItemId") }, "the check's photos say which point they are of, or none")
        assertEquals(2, a.get("$api/projects/$project/photos").array.count { it.jsonObject.str("checkId") == id })

        assertEquals(HttpStatusCode.OK, a.delete("$api/photos/${ofCheck.text("id")}").status, "the photo of an open check can go")
        val signed = newCheck(a, project, "Para assinar", "Ponto")
        val signedId = signed.text("id")!!
        answer(a, signedId, signed.pointId(0), "CONFORM")
        val kept = photoOf(a, project, signedId, signed.pointId(0))
        signOffOf(a, signedId)
        val refused = a.delete("$api/photos/${kept.text("id")}")
        assertEquals(listOf(HttpStatusCode.Conflict, "check_signed_off"), listOf(refused.status, refused.error))
        assertEquals(HttpStatusCode.OK, a.get("$api/photos/${kept.text("id")}").status, "the evidence of a signature stays")
        assertEquals(HttpStatusCode.Created, photoOf(a, project, signedId).status, "more evidence can be added")

        assertEquals(HttpStatusCode.OK, a.delete(checkAt(id)).status)
        val loose = a.get("$api/projects/$project/photos").array.map { it.jsonObject }.first { it.str("id") == ofPoint.text("id") }
        assertEquals(listOf(null, null), listOf(loose.str("checkId"), loose.str("checkItemId")), "a deleted check leaves its photos in the gallery, of no point")
    }

    @Test
    fun `a project counts the checks not signed off, lists them with what they found and takes them with it when it is deleted`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        assertEquals(0, a.get("$api/projects/$project").int("openCheckCount"))
        val empty = a.get(checksOf(project))
        assertEquals(listOf(0, 0, 0, 0), listOf(empty.list("checks").size, empty.int("open"), empty.int("signedOff"), empty.int("openNonConformities")))

        val first = newCheck(a, project, "Primeira", "A", "B") { put("date", a.day(-2)) }
        val second = newCheck(a, project, "Segunda", "C") { put("date", a.day(-1)) }
        val signed = signedCheck(a, project, "D") { put("title", "Assinada"); put("date", a.day(0)) }
        answer(a, first.text("id")!!, first.pointId(0), "NON_CONFORM")
        answer(a, first.text("id")!!, first.pointId(1), "CONFORM")
        assertEquals(2, a.get("$api/projects/$project").int("openCheckCount"), "the signed one is not counted")

        val list = a.get(checksOf(project))
        assertEquals(listOf(2, 1, 1), listOf(list.int("open"), list.int("signedOff"), list.int("openNonConformities")))
        val rows = list.list("checks")
        assertEquals(listOf("Segunda", "Primeira", "Assinada"), rows.map { it.str("title")!! }, "open ones first, the latest day first, then the signed ones")
        val firstRow = rows[1]
        assertEquals(listOf(2, 1, 1, 0, 0, 1), listOf("items", "conform", "nonConform", "notApplicable", "pending", "openNonConformities").map { firstRow.int(it) })
        assertEquals(listOf("FV-001", "OPEN", false.toString()), listOf(firstRow.str("number"), firstRow.str("status"), firstRow.str("corrected")))
        assertEquals("SIGNED_OFF", rows[2].str("status"))
        assertNotEquals(null, signed.text("signedOffAt"))
        assertEquals(HttpStatusCode.Created, template(a, "Fica", "CHECKLIST", "Ponto" to false).status)

        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$project").status)
        assertEquals(HttpStatusCode.NotFound, a.get(checkAt(first.text("id")!!)).status, "the project's checks went with it")
        assertEquals(HttpStatusCode.NotFound, a.get(checkAt(signed.text("id")!!)).status, "even a signed one")
        assertEquals(1, a.get("$api/quality/templates").array.size, "the company's templates stay")
        assertNotNull(second.text("id"))
    }

    @Test
    fun `an agent run on a check sees its figures, its inspector and the project's client, and an event of it is one an agent can listen for`() = dashboardApiTest(mongo) {
        val a = company()
        val clientId = client(a, "Marta Marques")
        val project = project(a) { put("clientId", clientId) }.text("id")!!
        val person = employee(a, "Rui Pinto")
        val check = newCheck(a, project, "Impermeabilização", "Sobreposição", "Remates") { put("inspectorId", person); put("location", "Cobertura") }
        val id = check.text("id")!!
        answer(a, id, check.pointId(0), "NON_CONFORM")
        answer(a, id, check.pointId(1), "CONFORM")
        raise(a, id, check.pointId(0), person, a.day(4))

        val tenant = tenants.findById(a.tenant.id)!!
        val builder = AgentContextBuilder(mongo) { Clock.System.now() }
        val run = builder.build(tenant, SubjectRef(SubjectTypes.QUALITY_CHECK, id))
        assertTrue(run.exists)
        assertEquals(clientId, run.clientId?.toHexString(), "steps that message the client have one")
        val vars = run.variables["check"]!!.jsonObject
        assertEquals(listOf("FV-001", "Impermeabilização", "OPEN", "Cobertura", "Rui Pinto"), listOf("number", "title", "status", "location", "inspectorName").map { vars.str(it) })
        assertNotNull(vars.str("inspectorPhone"), "a step can write to the inspector")
        assertEquals(listOf(2, 1, 1, 0, 1, 0), listOf("items", "nonConform", "conform", "pending", "openNonConformities", "corrections").map { vars.str(it)!!.toInt() })
        assertEquals("Marta Marques", run.variables["client"]!!.jsonObject.str("name"))

        // The event types an agent can be triggered by.
        val types = DomainEventTypes.specs.map { it.type }
        assertTrue(DomainEventTypes.QUALITY_CHECK_SIGNED_OFF in types && DomainEventTypes.QUALITY_CHECK_CORRECTED in types)
        assertTrue(DomainEventTypes.QUALITY_CHECK_CREATED !in types, "creating one is history, not a trigger")

        a.delete(checkAt(id))
        assertEquals(false, builder.build(tenant, SubjectRef(SubjectTypes.QUALITY_CHECK, id)).exists, "a deleted check skips the run")
    }
}
