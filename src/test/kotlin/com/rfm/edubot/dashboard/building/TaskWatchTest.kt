package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.TaskWatch
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the hourly task watch counts as late and says about it. 2030-03-04 is a Monday: the 8th is a Friday, the 11th the
 * Monday after.
 */
class TaskWatchTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("task_watch")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun late(due: String, today: String, calendar: WorkCalendar = WorkCalendar()) =
        TaskWatch.workingDaysLate(LocalDate.parse(due), LocalDate.parse(today), calendar)

    @Test
    fun `a task is late by the working days since its day, not by the calendar's`() {
        assertEquals(0, late("2030-03-08", "2030-03-07"), "before its day")
        assertEquals(0, late("2030-03-08", "2030-03-08"), "on its day")
        assertEquals(1, late("2030-03-07", "2030-03-08"), "the day after")
        assertEquals(0, late("2030-03-08", "2030-03-09"), "a Saturday after a Friday is no working day")
        assertEquals(0, late("2030-03-08", "2030-03-10"), "nor is the Sunday")
        assertEquals(1, late("2030-03-08", "2030-03-11"), "the Monday is the first working day late")
        assertEquals(2, late("2030-03-08", "2030-03-12"))
        assertEquals(5, late("2030-03-08", "2030-03-15"))
        assertEquals(6, late("2030-03-08", "2030-03-18"), "a weekend in between counts no days")
        assertEquals(1, late("2030-03-09", "2030-03-11"), "due on a Saturday, it is one day late on the Monday")
        assertEquals(0, late("2030-03-09", "2030-03-10"))
    }

    @Test
    fun `holidays and the company's own working days change the count`() {
        val monday = LocalDate.parse("2030-03-11")
        val holiday = WorkCalendar(holidays = setOf(monday))
        assertEquals(0, late("2030-03-08", "2030-03-11", holiday), "a holiday is not a working day late")
        assertEquals(1, late("2030-03-08", "2030-03-12", holiday))
        assertEquals(2, late("2030-03-08", "2030-03-13", holiday))

        val saturdays = WorkCalendar(workDays = WorkCalendar.DEFAULT_WORK_DAYS + DayOfWeek.SATURDAY)
        assertEquals(1, late("2030-03-08", "2030-03-09", saturdays), "a company that works Saturdays is late on one")
        assertEquals(2, late("2030-03-08", "2030-03-11", saturdays))
    }

    @Test
    fun `the watch says once that a task is overdue, escalates it after two working days, tells the admins, and starts over when its day moves`() = dashboardApiTest(mongo) {
        val a = company()
        val person = a.post("/app/api/crm/employees") { put("name", "Rui Pinto"); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!
        val project = project(a) { put("status", "ACTIVE") }.text("id")!!
        val onHold = project(a) { put("status", "ON_HOLD") }.text("id")!!
        suspend fun task(projectId: String, title: String, due: String, owner: String? = null, status: String? = null): String =
            a.post("$api/projects/$projectId/tasks") {
                put("title", title); put("dueDate", due); owner?.let { put("ownerId", it) }; status?.let { put("status", it) }
            }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

        val late = task(project, "Entregar o projeto de águas", "2030-03-08", person)
        val finished = task(project, "Já entregue", "2030-03-01", status = "DONE")
        val noDay = a.post("$api/projects/$project/tasks") { put("title", "Sem data") }.text("id")!!
        val paused = task(onHold, "Projeto parado", "2030-03-01")

        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        fun watchOn(day: String) = TaskWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }
        suspend fun told(id: String, type: String) = events.timeline(tenant.id, SubjectRef(SubjectTypes.PROJECT_TASK, id)).count { it.type == type }

        assertEquals(0, watchOn("2030-03-08").check(tenant), "on its day it is not late")
        assertEquals(0, watchOn("2030-03-10").check(tenant), "nor over the weekend")
        assertEquals(1, watchOn("2030-03-11").check(tenant), "on Monday it is a working day late: only that task, not the done one, the one with no day, or the paused project's")
        assertEquals(listOf(1, 0), listOf(told(late, DomainEventTypes.TASK_OVERDUE), told(late, DomainEventTypes.TASK_ESCALATED)))
        assertEquals(listOf(0, 0, 0), listOf(finished, noDay, paused).map { told(it, DomainEventTypes.TASK_OVERDUE) + told(it, DomainEventTypes.TASK_ESCALATED) })
        assertEquals(0, watchOn("2030-03-11").check(tenant), "the same lateness is not said twice")
        assertEquals(0, a.get("/app/api/notifications").list("items").count { it.str("kind") == "task_escalated" }, "the direction hears at two days, not one")

        assertEquals(1, watchOn("2030-03-12").check(tenant), "on Tuesday it is two working days late")
        assertEquals(listOf(1, 1), listOf(told(late, DomainEventTypes.TASK_OVERDUE), told(late, DomainEventTypes.TASK_ESCALATED)))
        val escalated = events.timeline(tenant.id, SubjectRef(SubjectTypes.PROJECT_TASK, late)).single { it.type == DomainEventTypes.TASK_ESCALATED }
        assertEquals("2", escalated.payload["days"]?.toString())
        assertEquals(0, watchOn("2030-03-20").check(tenant), "and that is said once too")
        assertEquals(1, told(late, DomainEventTypes.TASK_ESCALATED))

        val bell = a.get("/app/api/notifications").list("items").filter { it.str("kind") == "task_escalated" }
        assertEquals(1, bell.size, "the admins are told once")
        val params = bell.single()["params"]!!.jsonObject
        assertEquals(listOf("TF-001", "Entregar o projeto de águas", "Moradia Silva", "2", "Rui Pinto"), listOf("number", "title", "project", "days", "owner").map { params.str(it) })
        assertEquals(0, a.get("/app/api/notifications", a.memberToken).list("items").count { it.str("kind") == "task_escalated" }, "a member is not the direction")

        // A new day for the task starts it over: it is late again from that day.
        a.patch("$api/tasks/$late") { put("dueDate", "2030-03-13") }
        assertEquals(0, watchOn("2030-03-13").check(tenant), "moved to the day, it is on time")
        assertEquals(1, watchOn("2030-03-14").check(tenant), "a day later it is overdue again")
        assertEquals(listOf(2, 1), listOf(told(late, DomainEventTypes.TASK_OVERDUE), told(late, DomainEventTypes.TASK_ESCALATED)))

        // Done, it is nobody's concern; taken back, it is chased from scratch.
        a.patch("$api/tasks/$late") { put("status", "DONE") }
        assertEquals(0, watchOn("2030-03-25").check(tenant))
        a.patch("$api/tasks/$late") { put("status", "OPEN") }
        assertEquals(1, watchOn("2030-03-25").check(tenant), "reopened and long past its day it is overdue and escalated at once")
        assertEquals(listOf(3, 2), listOf(told(late, DomainEventTypes.TASK_OVERDUE), told(late, DomainEventTypes.TASK_ESCALATED)))
    }

    @Test
    fun `the project's own working days decide when a task is two days late`() = dashboardApiTest(mongo) {
        val a = company()
        val project = project(a) { put("status", "ACTIVE"); put("plannedStart", "2030-03-04") }.text("id")!!
        val calendar = a.put("$api/projects/$project/schedule/calendar") { putJsonArray("holidays") { add("2030-03-11") } }
        assertEquals(HttpStatusCode.OK, calendar.status, calendar.toString())
        val id = a.post("$api/projects/$project/tasks") { put("title", "Entregar"); put("dueDate", "2030-03-08") }.text("id")!!

        val tenant = tenants.findById(a.tenant.id)!!
        fun watchOn(day: String) = TaskWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }
        val events = DomainEventLog(mongo)
        val said = setOf(DomainEventTypes.TASK_OVERDUE, DomainEventTypes.TASK_ESCALATED)
        suspend fun types() = events.timeline(tenant.id, SubjectRef(SubjectTypes.PROJECT_TASK, id)).map { it.type }.filter { it in said }

        assertEquals(0, watchOn("2030-03-11").check(tenant), "Monday is a holiday of the plan: no working day has passed")
        assertEquals(1, watchOn("2030-03-12").check(tenant))
        assertEquals(listOf(DomainEventTypes.TASK_OVERDUE), types(), "one working day late is overdue, not yet escalated")
        assertEquals(1, watchOn("2030-03-13").check(tenant))
        assertEquals(listOf(DomainEventTypes.TASK_ESCALATED, DomainEventTypes.TASK_OVERDUE), types())
    }
}
