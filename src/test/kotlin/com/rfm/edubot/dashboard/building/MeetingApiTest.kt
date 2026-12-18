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
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `/app/api/building/projects/{id}/meetings` and `/meetings/{id}` over HTTP: the gate and isolation, what the minutes
 * refuse, how an edit keeps what a decision became, the decision's task, and what deleting either leaves behind.
 */
class MeetingApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("meeting_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun meetingsOf(projectId: String) = "$api/projects/$projectId/meetings"

    private suspend fun DashboardApi.newProject(company: TestCompany): String =
        project(company).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.newMeeting(company: TestCompany, projectId: String, body: JsonObjectBuilder.() -> Unit = { put("title", "Reunião de obra") }): Reply =
        company.post(meetingsOf(projectId), body = body).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private suspend fun DashboardApi.employee(company: TestCompany, name: String = "Rui Pinto"): String =
        company.post("/app/api/crm/employees") { put("name", name); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!

    private suspend fun DashboardApi.refused(company: TestCompany, projectId: String, error: String, body: JsonObjectBuilder.() -> Unit) {
        val reply = company.post(meetingsOf(projectId)) { put("title", "Reunião"); body() }
        assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
        assertEquals(error, reply.error)
    }

    private fun Reply.decisions(): List<JsonObject> = list("decisions")

    @Test
    fun `minutes answer 403 without the projects module, 404 for another company's records, and refuse a malformed body`() = dashboardApiTest(mongo) {
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        val missing = ObjectId().toHexString()
        assertEquals(HttpStatusCode.Forbidden, off.get(meetingsOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.get("$api/meetings/$missing").status)
        assertEquals(HttpStatusCode.Forbidden, off.post(meetingsOf(missing)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.patch("$api/meetings/$missing") { put("title", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.delete("$api/meetings/$missing").status)
        assertEquals(HttpStatusCode.Forbidden, off.post("$api/meetings/$missing/decisions/x/task").status)

        val a = company()
        val b = company()
        val project = newProject(a)
        val meeting = newMeeting(a, project) { put("title", "Reunião de obra"); putJsonArray("decisions") { addJsonObject { put("text", "Trocar o fornecedor") } } }
        val id = meeting.text("id")!!
        val decision = meeting.decisions().single().str("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(meetingsOf(project)).status)
        assertEquals(HttpStatusCode.NotFound, b.get("$api/meetings/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.get("$api/meetings/$missing").status)
        val read = a.get("$api/meetings/$id")
        assertEquals(HttpStatusCode.OK, read.status, read.toString())
        assertEquals(id, read.text("id"))
        assertEquals("Reunião de obra", read.text("title"))
        assertEquals(decision, read.decisions().single().str("id"))
        assertEquals(HttpStatusCode.NotFound, b.post(meetingsOf(project)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.patch("$api/meetings/$id") { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.post("$api/meetings/$id/decisions/$decision/task").status)
        assertEquals(HttpStatusCode.NotFound, b.delete("$api/meetings/$id").status)
        assertEquals(1, a.get(meetingsOf(project)).array.size, "and none of it touched the minutes")
        assertEquals(HttpStatusCode.NotFound, a.get(meetingsOf(missing)).status)
        assertEquals("invalid_id", a.get(meetingsOf("not-an-id")).error)
        assertEquals("invalid_body", a.sendMalformed("POST", meetingsOf(project)).error)
        assertEquals("invalid_body", a.sendMalformed("PATCH", "$api/meetings/$id").error)
    }

    @Test
    fun `minutes are numbered per company, dated today unless said, and keep who came, what was said and what was decided`() = dashboardApiTest(mongo) {
        val a = company()
        val b = company()
        val project = newProject(a)
        val person = employee(a, "Rui Pinto")
        val first = newMeeting(a, project) {
            put("title", "  Reunião de obra  ")
            put("location", "Estaleiro")
            putJsonArray("attendees") {
                addJsonObject { put("name", "Ana Costa (dono de obra)") }
                addJsonObject { put("employeeId", person) }
                addJsonObject { put("name", "Rui (encarregado)"); put("employeeId", person) }
            }
            putJsonArray("points") { add("  Betonagem da laje  "); add("   "); add("Prazo das caixilharias") }
            putJsonArray("decisions") {
                addJsonObject { put("text", "Betonar na quinta-feira") }
                addJsonObject { put("text", "  ") }
                addJsonObject { put("text", "Pedir nova proposta de caixilharia") }
            }
            put("notes", "Próxima reunião na semana seguinte.")
        }
        assertEquals(listOf("AT-001", "Reunião de obra", a.day(0), "Estaleiro"), listOf("number", "title", "date", "location").map { first.text(it) })
        assertEquals(listOf("Ana Costa (dono de obra)", "Rui Pinto", "Rui (encarregado)"), first.list("attendees").map { it.str("name") }, "an employee's name is the default")
        assertEquals(listOf(null, person, person), first.list("attendees").map { it.str("employeeId") })
        assertEquals(listOf("Betonagem da laje", "Prazo das caixilharias"), first.obj["points"]!!.jsonArray.map { it.jsonPrimitive.content }, "blank points are dropped")
        assertEquals(listOf("Betonar na quinta-feira", "Pedir nova proposta de caixilharia"), first.decisions().map { it.str("text") }, "a blank decision is dropped")
        assertTrue(first.decisions().all { it.str("id")!!.isNotBlank() && it.child("task") == null })
        assertEquals(2, first.decisions().map { it.str("id") }.toSet().size)

        val dated = newMeeting(a, project) { put("title", "Reunião com o cliente"); put("date", a.day(-7)) }
        assertEquals(listOf("AT-002", a.day(-7)), listOf("number", "date").map { dated.text(it) })
        assertEquals("AT-001", newMeeting(b, newProject(b)).text("number"), "the other company counts its own")
        assertEquals(listOf("AT-001", "AT-002"), a.get(meetingsOf(project)).array.map { it.jsonObject.str("number")!! }.sorted())
        assertEquals(a.day(0), a.get(meetingsOf(project)).array.first().jsonObject.str("date"), "the latest day comes first")
    }

    @Test
    fun `minutes refuse what cannot be kept and name the field`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        fun JsonObjectBuilder.crowd(n: Int) = putJsonArray("attendees") { repeat(n) { addJsonObject { put("name", "Pessoa $it") } } }
        a.post(meetingsOf(project)) { put("notes", "sem título") }.also { assertEquals("title_required", it.error) }
        refused(a, project, "title_required") { put("title", "  ") }
        refused(a, project, "title_too_long") { put("title", "x".repeat(161)) }
        refused(a, project, "invalid_date") { put("date", "ontem") }
        refused(a, project, "date_required") { put("date", "") }
        refused(a, project, "location_too_long") { put("location", "x".repeat(161)) }
        refused(a, project, "notes_too_long") { put("notes", "x".repeat(4001)) }
        refused(a, project, "employee_not_found") { putJsonArray("attendees") { addJsonObject { put("employeeId", ObjectId().toHexString()) } } }
        refused(a, project, "employee_not_found") { putJsonArray("attendees") { addJsonObject { put("name", "Ana"); put("employeeId", "not-an-id") } } }
        refused(a, project, "name_required") { putJsonArray("attendees") { addJsonObject { put("name", "  ") } } }
        refused(a, project, "name_too_long") { putJsonArray("attendees") { addJsonObject { put("name", "x".repeat(161)) } } }
        refused(a, project, "too_many_attendees") { crowd(41) }
        refused(a, project, "too_many_points") { putJsonArray("points") { repeat(61) { add("ponto $it") } } }
        refused(a, project, "point_too_long") { putJsonArray("points") { add("x".repeat(1001)) } }
        refused(a, project, "too_many_decisions") { putJsonArray("decisions") { repeat(41) { addJsonObject { put("text", "decisão $it") } } } }
        refused(a, project, "decision_too_long") { putJsonArray("decisions") { addJsonObject { put("text", "x".repeat(1001)) } } }
        newMeeting(a, project) { crowd(40); put("title", "Cheia") }
        assertEquals(1, a.get(meetingsOf(project)).array.size, "a refused meeting is not stored")
    }

    @Test
    fun `editing the minutes keeps what a decision became, and an edit that changes nothing writes nothing`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val meeting = newMeeting(a, project) {
            put("title", "Reunião de obra")
            putJsonArray("decisions") { addJsonObject { put("text", "Betonar na quinta") }; addJsonObject { put("text", "Rever caixilharia") } }
        }
        val id = meeting.text("id")!!
        val (concrete, windows) = meeting.decisions().map { it.str("id")!! }
        val owner = employee(a)
        val task = a.post("$api/meetings/$id/decisions/$concrete/task") { put("ownerId", owner) }
        assertEquals(HttpStatusCode.Created, task.status, task.toString())

        val before = a.get(meetingsOf(project)).array.single().jsonObject.str("updatedAt")
        val same = a.patch("$api/meetings/$id") { put("title", "Reunião de obra") }
        assertEquals(HttpStatusCode.OK, same.status, same.toString())
        assertEquals(before, same.text("updatedAt"), "nothing changed, nothing was written")

        val edited = a.patch("$api/meetings/$id") {
            put("title", "Reunião de obra nº 4")
            putJsonArray("decisions") {
                addJsonObject { put("id", windows); put("text", "Rever a proposta de caixilharia") }
                addJsonObject { put("id", concrete); put("text", "Betonar na quinta-feira de manhã") }
                addJsonObject { put("text", "Marcar visita do dono de obra") }
            }
        }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals("Reunião de obra nº 4", edited.text("title"))
        val kept = edited.decisions()
        assertEquals(listOf(windows, concrete), kept.take(2).map { it.str("id") }, "sent back with their ids, they are the same decisions")
        assertEquals("Betonar na quinta-feira de manhã", kept[1].str("text"))
        assertEquals(task.text("number"), kept[1].child("task")?.str("number"), "and the one that has a task keeps it")
        assertNull(kept[0].child("task"))
        assertNotNull(kept[2].str("id"), "a decision without an id is new")

        val dropped = a.patch("$api/meetings/$id") { putJsonArray("decisions") { addJsonObject { put("id", windows); put("text", "Rever a proposta de caixilharia") } } }
        assertEquals(1, dropped.decisions().size)
        assertEquals("OPEN", a.get("$api/tasks/${task.text("id")}").text("status"), "the task of a decision that left the minutes stays")

        val types = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.MEETING, id)).map { it.type }
        assertTrue(DomainEventTypes.MEETING_RECORDED in types && DomainEventTypes.MEETING_UPDATED in types, types.toString())
        assertEquals(2, types.count { it == DomainEventTypes.MEETING_UPDATED }, "the edit that changed nothing left no event")
    }

    @Test
    fun `a decision turns into a task with the decision's words, once, and the minutes show how it is going`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val person = employee(a, "Rui Pinto")
        val long = "Pedir três propostas de caixilharia com vidro duplo, comparar preços e prazos de entrega e decidir com o dono de obra antes do fim do mês, " +
            "incluindo a opção de alumínio com corte térmico e a de PVC"
        val meeting = newMeeting(a, project) {
            put("title", "Reunião de obra")
            putJsonArray("decisions") { addJsonObject { put("text", "Betonar na quinta-feira") }; addJsonObject { put("text", long) }; addJsonObject { put("text", "Rever o orçamento") } }
        }
        val id = meeting.text("id")!!
        val (short, cut, third) = meeting.decisions().map { it.str("id")!! }

        val first = a.post("$api/meetings/$id/decisions/$short/task") { put("ownerId", person); put("dueDate", a.day(-1)); put("priority", "HIGH") }
        assertEquals(HttpStatusCode.Created, first.status, first.toString())
        assertEquals(listOf("Betonar na quinta-feira", "HIGH", "Rui Pinto", a.day(-1), meeting.text("number"), short), listOf("title", "priority", "ownerName", "dueDate", "meetingNumber", "decisionId").map { first.text(it) })
        assertEquals(null, first.text("notes"))

        val again = a.post("$api/meetings/$id/decisions/$short/task")
        assertEquals(HttpStatusCode.Conflict, again.status, again.toString())
        assertEquals("decision_has_task", again.error)
        assertEquals(first.text("number"), again.detail, "it says which task is already there")
        assertEquals(1, a.get("$api/projects/$project/tasks").list("tasks").size)

        val second = a.post("$api/meetings/$id/decisions/$cut/task")
        assertEquals(HttpStatusCode.Created, second.status, second.toString())
        assertEquals(long.take(159).trimEnd() + "…", second.text("title"), "a long decision is cut to a title")
        assertEquals(long, second.text("notes"), "and kept whole in the notes")

        val shown = a.get(meetingsOf(project)).array.single().jsonObject.list("decisions")
        val outcome = shown.first().child("task")!!
        assertEquals(listOf(first.text("number"), "OPEN", "true", "Rui Pinto"), listOf("number", "status", "overdue", "ownerName").map { outcome.str(it) })
        a.patch("$api/tasks/${first.text("id")}") { put("status", "DONE") }
        assertEquals("DONE", a.get(meetingsOf(project)).array.single().jsonObject.list("decisions").first().child("task")!!.str("status"))

        assertEquals(HttpStatusCode.NotFound, a.post("$api/meetings/$id/decisions/${ObjectId().toHexString()}/task").status)
        assertEquals(HttpStatusCode.NotFound, a.post("$api/meetings/${ObjectId().toHexString()}/decisions/$short/task").status)
        val bad = a.post("$api/meetings/$id/decisions/$third/task") { put("priority", "URGENT") }
        assertEquals(HttpStatusCode.BadRequest, bad.status, bad.toString())
        assertEquals("invalid_priority", bad.error)
        assertEquals(2, a.get("$api/projects/$project/tasks").list("tasks").size, "a refused task is not stored")
        assertNull(a.get(meetingsOf(project)).array.single().jsonObject.list("decisions")[2].child("task"), "and the decision stays free")
    }

    @Test
    fun `deleting a task frees its decision, and deleting the minutes leaves the tasks standing`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val meeting = newMeeting(a, project) { put("title", "Reunião de obra"); putJsonArray("decisions") { addJsonObject { put("text", "Betonar na quinta") } } }
        val id = meeting.text("id")!!
        val decision = meeting.decisions().single().str("id")!!

        val task = a.post("$api/meetings/$id/decisions/$decision/task").text("id")!!
        assertEquals(HttpStatusCode.OK, a.delete("$api/tasks/$task").status)
        assertNull(a.get(meetingsOf(project)).array.single().jsonObject.list("decisions").single().child("task"), "the decision has no task any more")
        val again = a.post("$api/meetings/$id/decisions/$decision/task")
        assertEquals(HttpStatusCode.Created, again.status, "so it can have another: $again")

        val kept = again.text("id")!!
        assertEquals(HttpStatusCode.OK, a.delete("$api/meetings/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.delete("$api/meetings/$id").status)
        val left = a.get("$api/tasks/$kept")
        assertEquals(HttpStatusCode.OK, left.status, left.toString())
        assertEquals(listOf(null, null), listOf("meetingId", "meetingNumber").map { left.text(it) }, "it no longer points at minutes that are gone")
        assertEquals(DomainEventTypes.MEETING_DELETED, DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.MEETING, id)).first().type)
    }

    @Test
    fun `the project counts its meetings, and deleting the project deletes them`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val other = newProject(a)
        newMeeting(a, project)
        val second = newMeeting(a, project).text("id")!!
        newMeeting(a, other)
        suspend fun counts(id: String) = a.get("$api/projects").array.map { it.jsonObject }.single { it.str("id") == id }.int("meetingCount")
        assertEquals(2, counts(project))
        assertEquals(1, counts(other))

        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$project").status)
        assertEquals(HttpStatusCode.NotFound, a.patch("$api/meetings/$second") { put("title", "x") }.status)
        assertEquals(1, a.get(meetingsOf(other)).array.size, "the other project keeps its minutes")
    }

    private fun JsonObject.child(name: String): JsonObject? = this[name] as? JsonObject
}
