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
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `/app/api/building/projects/{id}/tasks` and `/tasks/{id}` over HTTP: the gate and isolation between companies, what a
 * task refuses, its numbering and order, doing and reopening it, the events it leaves, the project that carries
 * the count of what is open, and what an agent run on a task sees.
 */
class TaskApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("task_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun tasksOf(projectId: String) = "$api/projects/$projectId/tasks"

    private suspend fun DashboardApi.newProject(company: TestCompany): String =
        project(company).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.newTask(company: TestCompany, projectId: String, body: JsonObjectBuilder.() -> Unit): Reply =
        company.post(tasksOf(projectId), body = body).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private suspend fun DashboardApi.employee(company: TestCompany, name: String = "Rui Pinto"): String =
        company.post("/app/api/crm/employees") { put("name", name); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!

    private suspend fun DashboardApi.refused(company: TestCompany, projectId: String, error: String, body: JsonObjectBuilder.() -> Unit) {
        val reply = company.post(tasksOf(projectId), body = body)
        assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
        assertEquals(error, reply.error)
    }

    @Test
    fun `tasks answer 403 without the projects module, 404 for another company's records, and refuse a malformed body`() = dashboardApiTest(mongo) {
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        val missing = ObjectId().toHexString()
        assertEquals(HttpStatusCode.Forbidden, off.get(tasksOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.post(tasksOf(missing)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.get("$api/tasks/$missing").status)
        assertEquals(HttpStatusCode.Forbidden, off.patch("$api/tasks/$missing") { put("title", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.delete("$api/tasks/$missing").status)

        val a = company()
        val b = company()
        val project = newProject(a)
        val task = newTask(a, project) { put("title", "Pedir licença") }.text("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(tasksOf(project)).status)
        assertEquals(HttpStatusCode.NotFound, b.post(tasksOf(project)) { put("title", "x") }.status, "a project of another company is not found")
        assertEquals(HttpStatusCode.NotFound, b.get("$api/tasks/$task").status)
        assertEquals(HttpStatusCode.NotFound, b.patch("$api/tasks/$task") { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete("$api/tasks/$task").status)
        assertEquals("Pedir licença", a.get("$api/tasks/$task").text("title"), "and none of it touched the task")
        assertEquals(HttpStatusCode.NotFound, a.get(tasksOf(missing)).status)
        assertEquals("invalid_id", a.get(tasksOf("not-an-id")).error)
        assertEquals("invalid_body", a.sendMalformed("POST", tasksOf(project)).error)
        assertEquals("invalid_body", a.sendMalformed("PATCH", "$api/tasks/$task").error)
    }

    @Test
    fun `a task is numbered per company, and what it refuses names the field`() = dashboardApiTest(mongo) {
        val a = company()
        val b = company()
        val project = newProject(a)
        val first = newTask(a, project) { put("title", "Pedir licença") }
        assertEquals("TF-001", first.text("number"))
        assertEquals("TF-002", newTask(a, project) { put("title", "Medir o terreno") }.text("number"))
        assertEquals("TF-001", newTask(b, newProject(b)) { put("title", "Outra") }.text("number"), "the other company counts its own")
        assertEquals(listOf("OPEN", "NORMAL", null, null), listOf("status", "priority", "dueDate", "ownerId").map { first.text(it) })

        refused(a, project, "title_required") { put("title", "   ") }
        refused(a, project, "title_required") { put("notes", "sem título") }
        refused(a, project, "title_too_long") { put("title", "x".repeat(161)) }
        refused(a, project, "notes_too_long") { put("title", "ok"); put("notes", "x".repeat(4001)) }
        refused(a, project, "invalid_priority") { put("title", "ok"); put("priority", "URGENT") }
        refused(a, project, "invalid_status") { put("title", "ok"); put("status", "LATER") }
        refused(a, project, "invalid_date") { put("title", "ok"); put("dueDate", "amanhã") }
        refused(a, project, "employee_not_found") { put("title", "ok"); put("ownerId", ObjectId().toHexString()) }
        refused(a, project, "employee_not_found") { put("title", "ok"); put("ownerId", "not-an-id") }
        assertEquals(HttpStatusCode.NotFound, a.post(tasksOf(ObjectId().toHexString())) { put("title", "x") }.status)
        assertEquals(2, a.get(tasksOf(project)).list("tasks").size, "a refused task is not stored")
    }

    @Test
    fun `the list puts what is open first, soonest first, then what is done, and counts each`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val later = newTask(a, project) { put("title", "Daqui a cinco dias"); put("dueDate", a.day(5)) }.text("id")!!
        val high = newTask(a, project) { put("title", "Atrasada, importante"); put("dueDate", a.day(-2)); put("priority", "HIGH") }.text("id")!!
        val open = newTask(a, project) { put("title", "Sem data") }.text("id")!!
        val critical = newTask(a, project) { put("title", "Atrasada, crítica"); put("dueDate", a.day(-2)); put("priority", "CRITICAL") }.text("id")!!
        val finished = newTask(a, project) { put("title", "Já feita"); put("dueDate", a.day(-9)) }.text("id")!!
        a.patch("$api/tasks/$finished") { put("status", "DONE") }.also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }

        val list = a.get(tasksOf(project))
        assertEquals(listOf(critical, high, later, open, finished), list.list("tasks").map { it.str("id") })
        assertEquals(listOf(4, 2, 1), listOf(list.int("open"), list.int("overdue"), list.int("done")))
        val overdue = list.list("tasks").first()
        assertEquals("true", overdue.str("overdue"))
        assertEquals(2, overdue.int("daysLate"))
        val done = list.list("tasks").last()
        assertEquals("false", done.str("overdue"), "a task that is done is never overdue")
        assertEquals(0, done.int("daysLate"))
    }

    @Test
    fun `doing a task stamps who and when, taking it back clears them, and an edit that changes nothing writes nothing`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val person = employee(a)
        val id = newTask(a, project) { put("title", "Pedir licença"); put("ownerId", person); put("dueDate", a.day(3)) }.text("id")!!
        val events = DomainEventLog(mongo)
        suspend fun types() = events.timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT_TASK, id)).map { it.type }
        assertEquals(listOf(DomainEventTypes.TASK_CREATED), types())
        val created = a.get("$api/tasks/$id")
        assertEquals("Rui Pinto", created.text("ownerName"))

        val same = a.patch("$api/tasks/$id") { put("title", "Pedir licença"); put("priority", "NORMAL") }
        assertEquals(HttpStatusCode.OK, same.status, same.toString())
        assertEquals(created.text("updatedAt"), same.text("updatedAt"), "nothing changed, nothing was written")
        assertEquals(listOf(DomainEventTypes.TASK_CREATED), types())

        val edited = a.patch("$api/tasks/$id") { put("notes", "Câmara municipal"); put("priority", "HIGH") }
        assertEquals(listOf("Câmara municipal", "HIGH"), listOf("notes", "priority").map { edited.text(it) })
        assertEquals(DomainEventTypes.TASK_UPDATED, types().first())

        val done = a.patch("$api/tasks/$id") { put("status", "DONE") }
        assertEquals("DONE", done.text("status"))
        assertNotNull(done.text("completedAt"))
        assertEquals(a.admin.email, done.text("completedBy"))
        assertEquals(DomainEventTypes.TASK_COMPLETED, types().first())

        val reopened = a.patch("$api/tasks/$id") { put("status", "OPEN") }
        assertEquals("OPEN", reopened.text("status"))
        assertEquals(listOf(null, null), listOf("completedAt", "completedBy").map { reopened.text(it) })
        assertEquals(DomainEventTypes.TASK_REOPENED, types().first())

        val cleared = a.patch("$api/tasks/$id") { put("ownerId", ""); put("dueDate", ""); put("notes", "") }
        assertEquals(listOf(null, null, null), listOf("ownerId", "dueDate", "notes").map { cleared.text(it) })
        assertEquals(
            listOf(
                DomainEventTypes.TASK_CREATED, DomainEventTypes.TASK_UPDATED, DomainEventTypes.TASK_COMPLETED, DomainEventTypes.TASK_REOPENED, DomainEventTypes.TASK_UPDATED,
            ),
            types().reversed(),
        )
    }

    @Test
    fun `a task can be created already done, deleted, and the owner's history carries it`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val person = employee(a)
        val done = newTask(a, project) { put("title", "Feita ontem"); put("status", "DONE"); put("ownerId", person) }
        assertEquals("DONE", done.text("status"))
        assertNotNull(done.text("completedAt"))

        val events = DomainEventLog(mongo)
        val owner = events.timeline(a.tenant.id, SubjectRef(SubjectTypes.EMPLOYEE, person)).map { it.type }
        assertTrue(DomainEventTypes.TASK_CREATED in owner, owner.toString())

        val id = done.text("id")!!
        assertEquals(HttpStatusCode.OK, a.delete("$api/tasks/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.get("$api/tasks/$id").status)
        assertEquals(HttpStatusCode.NotFound, a.delete("$api/tasks/$id").status)
        assertEquals(DomainEventTypes.TASK_DELETED, events.timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT_TASK, id)).first().type)
    }

    @Test
    fun `the project carries how many tasks are open, and deleting it deletes its tasks`() = dashboardApiTest(mongo) {
        val a = company()
        val project = newProject(a)
        val other = newProject(a)
        newTask(a, project) { put("title", "Um") }
        val two = newTask(a, project) { put("title", "Dois") }.text("id")!!
        newTask(a, other) { put("title", "Outro projeto") }
        suspend fun counts(id: String) = a.get("$api/projects").array.map { it.jsonObject }.single { it.str("id") == id }.let { it.int("openTaskCount") to it.int("meetingCount") }

        assertEquals(2 to 0, counts(project))
        assertEquals(1 to 0, counts(other))
        a.patch("$api/tasks/$two") { put("status", "DONE") }
        assertEquals(1 to 0, counts(project), "a task that is done is not counted")

        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$project").status)
        assertEquals(HttpStatusCode.NotFound, a.get("$api/tasks/$two").status)
        assertEquals(1, a.get(tasksOf(other)).list("tasks").size, "the other project keeps its task")
    }

    @Test
    fun `an agent run on a task sees it, its owner, its project and the client to write to`() = dashboardApiTest(mongo) {
        val a = company()
        val clientId = client(a, name = "Marta Marques")
        val project = project(a) { put("clientId", clientId); put("status", "ACTIVE") }.text("id")!!
        val person = employee(a, "Rui Pinto")
        val id = newTask(a, project) { put("title", "Entregar projeto de águas"); put("ownerId", person); put("dueDate", a.day(-3)); put("priority", "HIGH") }.text("id")!!
        newTask(a, project) { put("title", "Outra em dia"); put("dueDate", a.day(4)) }

        val tenant = tenants.findById(a.tenant.id)!!
        val builder = AgentContextBuilder(mongo) { Clock.System.now() }
        val run = builder.build(tenant, SubjectRef(SubjectTypes.PROJECT_TASK, id))
        assertTrue(run.exists)
        assertEquals(clientId, run.clientId?.toHexString(), "steps that message the client have one")
        val vars = run.variables
        val task = vars["task"]!!.jsonObject
        assertEquals(listOf("Entregar projeto de águas", "HIGH", "OPEN", "true", "3", "Rui Pinto"), listOf("title", "priority", "status", "isOverdue", "daysLate", "ownerName").map { task.str(it) })
        assertNotNull(task.str("ownerPhone"), "a step can write to the person who owes it")
        assertEquals(listOf("2", "1"), listOf("openTasks", "openTasksOverdue").map { vars["project"]!!.jsonObject.str(it) })
        assertEquals("Marta Marques", vars["client"]!!.jsonObject.str("name"))

        a.delete("$api/tasks/$id")
        assertEquals(false, builder.build(tenant, SubjectRef(SubjectTypes.PROJECT_TASK, id)).exists, "a deleted task skips the run")
    }
}
