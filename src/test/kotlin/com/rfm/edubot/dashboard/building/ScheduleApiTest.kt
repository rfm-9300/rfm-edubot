package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.ScheduleExchange
import com.rfm.edubot.building.ScheduleRepository
import com.rfm.edubot.building.ScheduleWatch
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
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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
 * `/app/api/building/projects/{id}/schedule` over HTTP: the gate and isolation between companies, the plan the
 * logic works out, what each write refuses, progress feeding the phases, the baseline, the calendar, and plans in
 * and out as files. 2030-03-04 is a Monday, and a project that hasn't started shows its plan as written.
 */
class ScheduleApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("schedule_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun path(projectId: String) = "$api/projects/$projectId/schedule"

    private suspend fun DashboardApi.plannedProject(company: TestCompany): String =
        project(company) { put("plannedStart", "2030-03-04") }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.addActivity(company: TestCompany, projectId: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): Reply =
        company.post("${path(projectId)}/activities", body = body).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    /** Fundações (3 days), Pilares (2 days after it), and a milestone after those. */
    private suspend fun DashboardApi.threeActivities(company: TestCompany, projectId: String): Reply {
        addActivity(company, projectId) { put("name", "Fundações"); put("durationDays", 3) }
        addActivity(company, projectId) { put("name", "Pilares"); put("durationDays", 2); put("predecessors", "1") }
        return addActivity(company, projectId) { put("name", "Estrutura concluída"); put("durationDays", 0); put("predecessors", "2") }
    }

    private fun Reply.activity(code: String): JsonObject = list("activities").single { it.str("code") == code }

    private fun Reply.span(code: String) = activity(code).let { "${it.str("start")}..${it.str("finish")}" }

    @Test
    fun `the plan answers 403 without the projects module, 404 for another company's project, and refuses a malformed body`() = dashboardApiTest(mongo) {
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        val missing = ObjectId().toHexString()
        assertEquals(HttpStatusCode.Forbidden, off.get(path(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.post("${path(missing)}/activities") { put("name", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${path(missing)}/export?format=xlsx").status)
        assertEquals(HttpStatusCode.Forbidden, off.upload("${path(missing)}/import", "plan.xml", "<Project/>".toByteArray()).status)

        val a = company()
        val b = company()
        val id = plannedProject(a)
        assertEquals(HttpStatusCode.NotFound, b.get(path(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${path(id)}/activities") { put("name", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.get("${path(id)}/export?format=xml").status)
        assertEquals(HttpStatusCode.NotFound, b.post("${path(id)}/baseline").status)
        assertEquals(HttpStatusCode.NotFound, a.get(path(missing)).status)
        assertEquals(HttpStatusCode.BadRequest, a.get(path("not-an-id")).status)
        assertEquals("invalid_id", a.get(path("not-an-id")).error)

        val malformed = a.sendMalformed("POST", "${path(id)}/activities")
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertEquals("invalid_body", malformed.error)
    }

    @Test
    fun `a project with no plan has an empty one starting where the project does`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val empty = a.get(path(id))
        assertEquals(HttpStatusCode.OK, empty.status, empty.toString())
        assertEquals("2030-03-04", empty.text("start"))
        assertEquals(listOf(1, 2, 3, 4, 5), empty.obj["workDays"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(0, empty.list("activities").size)
        assertEquals(0, (empty.obj["summary"] as JsonObject).int("activityCount"))
        assertEquals(a.day(), empty.text("today"))

        val noStart = project(a).text("id")!!
        assertEquals(a.day(), a.get(path(noStart)).text("start"), "a project without a planned start begins today")
    }

    @Test
    fun `the project carries how many activities its plan has, for the tab`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val bare = plannedProject(a)
        assertEquals(0, a.get("$api/projects/$id").int("activityCount"), "no plan is no activities")
        threeActivities(a, id)
        assertEquals(3, a.get("$api/projects/$id").int("activityCount"))
        assertEquals(0, a.get("$api/projects/$bare").int("activityCount"), "another project's plan is not counted")
        val listed = a.get("$api/projects").array.map { it as JsonObject }
        assertEquals(3, listed.single { it.str("id") == id }.int("activityCount"))
        assertEquals(0, listed.single { it.str("id") == bare }.int("activityCount"))
    }

    @Test
    fun `activities follow each other and the dates come out of the logic`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val first = addActivity(a, id) { put("name", "Fundações"); put("durationDays", 3) }
        assertEquals("1", first.list("activities").single().str("code"), "an activity without a code takes the next number")
        addActivity(a, id) { put("name", "Pilares"); put("durationDays", 2); put("predecessors", "1") }
        val plan = addActivity(a, id) { put("name", "Estrutura concluída"); put("durationDays", 0); put("predecessors", "2") }

        assertEquals("2030-03-04..2030-03-06", plan.span("1"))
        assertEquals("2030-03-07..2030-03-08", plan.span("2"))
        assertEquals("2030-03-08..2030-03-08", plan.span("3"), "a milestone sits on the day the work before it ends")
        assertTrue(plan.activity("3").str("milestone").toBoolean())
        assertEquals("1", plan.activity("2").str("predecessors"))
        val summary = plan.obj["summary"] as JsonObject
        assertEquals("2030-03-08", summary.str("finish"))
        assertEquals(3, summary.int("activityCount"))
        assertEquals(3, (summary["criticalPath"] as kotlinx.serialization.json.JsonArray).size, "a single chain is all critical")
        assertTrue(plan.list("activities").all { it.str("critical").toBoolean() && it.int("floatDays") == 0 })
        assertEquals("3", plan.text("version"), "each write is a version")

        // Typing the logic: start to start with a lag, finish to finish, and a start no earlier than.
        val moved = a.patch("${path(id)}/activities/${plan.activity("2").str("id")}") { put("predecessors", "1SS+1, 3"); put("startNoEarlierThan", "2030-03-11") }
        assertEquals(HttpStatusCode.Conflict, moved.status, "activity 3 follows 2: that would loop")
        assertEquals("cycle", moved.error)
        assertEquals(setOf("2", "3"), moved.detail!!.split(", ").toSet())
        val fixed = a.patch("${path(id)}/activities/${plan.activity("2").str("id")}") { put("predecessors", "1SS+1"); put("startNoEarlierThan", "2030-03-11") }
        assertEquals(HttpStatusCode.OK, fixed.status, fixed.toString())
        assertEquals("2030-03-11..2030-03-12", fixed.span("2"), "held back to the Monday asked for")
        assertEquals("1SS+1", fixed.activity("2").str("predecessors"))
        assertEquals("2030-03-11", fixed.activity("2").str("startNoEarlierThan"))
        assertEquals(4, fixed.activity("1").int("floatDays"), "it has to start by Friday for the second one to start on Monday, so it can slip four working days")
        assertEquals(false, fixed.activity("1").str("critical").toBoolean())

        a.patch("${path(id)}/activities/${plan.activity("2").str("id")}") { put("startNoEarlierThan", "") }
            .also { assertNull(it.activity("2").str("startNoEarlierThan"), "an empty string clears it") }

        val deleted = a.delete("${path(id)}/activities/${plan.activity("1").str("id")}")
        assertEquals(HttpStatusCode.OK, deleted.status)
        assertEquals(listOf("2", "3"), deleted.list("activities").map { it.str("code") })
        assertEquals("", deleted.activity("2").str("predecessors"), "what followed it loses the link")
        assertEquals("2030-03-04..2030-03-05", deleted.span("2"))
    }

    @Test
    fun `a blank code is no code, so a new activity takes the next number and an edited one keeps its own`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val first = addActivity(a, id) { put("name", "Fundações"); put("code", "") }
        assertEquals(listOf("1"), first.list("activities").map { it.str("code") }, "a form leaves the code empty to have one given")
        val renamed = a.patch("${path(id)}/activities/${first.activity("1").str("id")}") { put("code", " "); put("name", "Fundações e pilares") }
        assertEquals(HttpStatusCode.OK, renamed.status, renamed.toString())
        assertEquals(listOf("1"), renamed.list("activities").map { it.str("code") })
        assertEquals("Fundações e pilares", renamed.activity("1").str("name"))
    }

    @Test
    fun `each write that can't be made says why and leaves the plan as it was`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val plan = threeActivities(a, id)
        val version = plan.obj["version"]!!.jsonPrimitive.content
        suspend fun refused(error: String, detail: String? = null, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
            val it = a.post("${path(id)}/activities", body = body)
            assertEquals(HttpStatusCode.BadRequest, it.status, it.toString())
            assertEquals(error, it.error, it.toString())
            if (detail != null) assertEquals(detail, it.detail, it.toString())
        }

        refused("name_required") { put("durationDays", 1) }
        refused("code_taken", "1") { put("name", "Outra"); put("code", "1") }
        refused("code_taken", "2") { put("name", "Outra"); put("code", "2") }
        refused("invalid_code") { put("name", "Outra"); put("code", "com espaço") }
        refused("unknown_predecessor", "9") { put("name", "Outra"); put("predecessors", "9") }
        refused("invalid_links", "??") { put("name", "Outra"); put("predecessors", "1, ??") }
        refused("invalid_duration") { put("name", "Outra"); put("durationDays", -1) }
        refused("invalid_duration") { put("name", "Outra"); put("durationDays", 4000) }
        refused("phase_not_found") { put("name", "Outra"); put("phaseId", "nope") }
        refused("employee_not_found") { put("name", "Outra"); put("employeeId", ObjectId().toHexString()) }
        refused("supplier_not_found") { put("name", "Outra"); put("supplierId", ObjectId().toHexString()) }
        refused("invalid_date", "startNoEarlierThan") { put("name", "Outra"); put("startNoEarlierThan", "amanhã") }
        refused("invalid_lead") { put("name", "Outra"); put("leadDays", 99999) }
        refused("name_too_long") { put("name", "x".repeat(201)) }

        val self = a.patch("${path(id)}/activities/${plan.activity("1").str("id")}") { put("predecessors", "1") }
        assertEquals(HttpStatusCode.BadRequest, self.status)
        assertEquals("self_link", self.error)
        val twice = a.patch("${path(id)}/activities/${plan.activity("3").str("id")}") { put("predecessors", "1, 1SS") }
        assertEquals("duplicate_link", twice.error)
        val gone = a.patch("${path(id)}/activities/${ObjectId().toHexString()}") { put("name", "x") }
        assertEquals("activity_not_found", gone.error)

        val after = a.get(path(id))
        assertEquals(3, after.list("activities").size)
        assertEquals(version, after.obj["version"]!!.jsonPrimitive.content, "a refused write doesn't count as a version")
    }

    @Test
    fun `progress stamps the days, follows the zones, and moves the phases the activities feed`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val phases = twoPhases(a, id)
        val foundations = phases.list("phases")[0].str("id")!!
        val structure = phases.list("phases")[1].str("id")!!
        addActivity(a, id) { put("name", "Fundações"); put("durationDays", 3); put("phaseId", structure) }
        val plan = addActivity(a, id) { put("name", "Pilares"); put("durationDays", 2); put("predecessors", "1"); put("phaseId", structure) }
        val one = plan.activity("1").str("id")!!

        val half = a.post("${path(id)}/activities/$one/progress") { put("progressPct", 50) }
        assertEquals(HttpStatusCode.OK, half.status, half.toString())
        assertEquals(50, half.activity("1").int("progressPct"))
        assertEquals("IN_PROGRESS", half.activity("1").str("state"))
        assertEquals(a.day(), half.activity("1").str("actualStart"), "the day it first moved")
        assertNull(half.activity("1").str("actualFinish"))
        assertEquals(30, a.get("$api/projects/$id").list("phases")[1].int("progressPct"), "3 days at 50% and 2 days at 0% weigh 30%")
        assertEquals(100, a.get("$api/projects/$id").list("phases")[0].int("progressPct"), "a phase with no activities keeps what it had")
        assertEquals(foundations, a.get("$api/projects/$id").list("phases")[0].str("id"))

        val done = a.post("${path(id)}/activities/$one/progress") { put("progressPct", 100) }
        assertEquals("DONE", done.activity("1").str("state"))
        assertEquals(a.day(), done.activity("1").str("actualFinish"), "reaching 100% finishes it today")
        assertEquals(60, a.get("$api/projects/$id").list("phases")[1].int("progressPct"))

        val zoned = a.post("${path(id)}/activities/$one/progress") {
            putJsonArray("zones") {
                addJsonObject { put("name", "Piso 0"); put("progressPct", 100) }
                addJsonObject { put("name", "Piso 1"); put("progressPct", 50) }
            }
        }
        assertEquals(75, zoned.activity("1").int("progressPct"), "the average of the zones")
        assertEquals(2, zoned.activity("1").list("zones").size)
        assertNull(zoned.activity("1").str("actualFinish"), "no longer at 100%")

        val reset = a.post("${path(id)}/activities/$one/progress") { put("progressPct", 0); putJsonArray("zones") {} }
        assertEquals(0, reset.activity("1").int("progressPct"))
        assertNull(reset.activity("1").str("actualStart"), "back to the start clears the days it was worked")
        assertEquals(0, a.get("$api/projects/$id").list("phases")[1].int("progressPct"))

        suspend fun refused(error: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
            val it = a.post("${path(id)}/activities/$one/progress", body = body)
            assertEquals(HttpStatusCode.BadRequest, it.status, it.toString())
            assertEquals(error, it.error, it.toString())
        }
        refused("invalid_progress") { put("progressPct", 101) }
        refused("invalid_progress") { putJsonArray("zones") { addJsonObject { put("name", "Piso 0"); put("progressPct", -1) } } }
        refused("duplicate_zone") { putJsonArray("zones") { addJsonObject { put("name", "Piso 0"); put("progressPct", 1) }; addJsonObject { put("name", "piso 0"); put("progressPct", 2) } } }
        refused("zone_name_required") { putJsonArray("zones") { addJsonObject { put("name", " "); put("progressPct", 1) } } }
        refused("future_day") { put("progressPct", 10); put("actualStart", a.day(3)) }
        refused("invalid_dates") { put("progressPct", 100); put("actualStart", a.day(-1)); put("actualFinish", a.day(-3)) }
        refused("invalid_date") { put("progressPct", 10); put("actualStart", "ontem") }

        val dated = a.post("${path(id)}/activities/$one/progress") { put("progressPct", 100); put("actualStart", a.day(-4)); put("actualFinish", a.day(-1)) }
        assertEquals(listOf(a.day(-4), a.day(-1)), listOf(dated.activity("1").str("actualStart"), dated.activity("1").str("actualFinish")), "the days it was really done, when told")
    }

    @Test
    fun `the baseline holds the plan to the dates it had and the variance shows in working days`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val none = a.post("${path(id)}/baseline")
        assertEquals(HttpStatusCode.BadRequest, none.status)
        assertEquals("no_activities", none.error)

        val plan = threeActivities(a, id)
        assertNull(plan.text("baselineAt"))
        val fixed = a.post("${path(id)}/baseline")
        assertEquals(HttpStatusCode.OK, fixed.status, fixed.toString())
        assertNotNull(fixed.text("baselineAt"))
        assertEquals(a.admin.email, fixed.text("baselineBy"))
        assertEquals(fixed.span("2"), "${fixed.activity("2").str("baselineStart")}..${fixed.activity("2").str("baselineFinish")}")
        assertEquals(0, (fixed.obj["summary"] as JsonObject).int("finishVarianceDays"))

        val late = a.patch("${path(id)}/activities/${plan.activity("1").str("id")}") { put("durationDays", 5) }
        assertEquals(2, (late.obj["summary"] as JsonObject).int("finishVarianceDays"), "two working days past the baseline")
        assertEquals(2, late.activity("2").int("startVarianceDays"))
        assertEquals(0, late.activity("1").int("startVarianceDays"))
        assertEquals("2030-03-08", (late.obj["summary"] as JsonObject).str("baselineFinish"))

        val cleared = a.delete("${path(id)}/baseline")
        assertEquals(HttpStatusCode.OK, cleared.status)
        assertNull(cleared.text("baselineAt"))
        assertNull(cleared.activity("1").str("baselineStart"))
        assertNull((cleared.obj["summary"] as JsonObject).str("baselineFinish"))
    }

    @Test
    fun `the calendar sets the days worked and the days off`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        threeActivities(a, id)
        val sixDays = a.put("${path(id)}/calendar") {
            putJsonArray("workDays") { (1..6).forEach { add(it) } }
            putJsonArray("holidays") { add("2030-03-05") }
        }
        assertEquals(HttpStatusCode.OK, sixDays.status, sixDays.toString())
        assertEquals(listOf(1, 2, 3, 4, 5, 6), sixDays.obj["workDays"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(listOf("2030-03-05"), sixDays.obj["holidays"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("2030-03-04..2030-03-07", sixDays.span("1"), "Tuesday is a holiday")
        assertEquals("2030-03-08..2030-03-09", sixDays.span("2"), "Saturday is a working day")

        val moved = a.put("${path(id)}/calendar") { put("start", "2030-03-11") }
        assertEquals("2030-03-11", moved.text("start"))
        assertEquals("2030-03-11..2030-03-13", moved.span("1"), "the days and holidays stay when only the start is sent")

        suspend fun refused(error: String, detail: String? = null, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
            val it = a.put("${path(id)}/calendar", body = body)
            assertEquals(HttpStatusCode.BadRequest, it.status, it.toString())
            assertEquals(error, it.error, it.toString())
            if (detail != null) assertEquals(detail, it.detail)
        }
        refused("invalid_work_days") { putJsonArray("workDays") {} }
        refused("invalid_work_days") { putJsonArray("workDays") { add(0) } }
        refused("invalid_work_days") { putJsonArray("workDays") { add(8) } }
        refused("invalid_date", "holidays") { putJsonArray("holidays") { add("Natal") } }
        refused("invalid_date", "start") { put("start", "segunda") }
        refused("too_many_holidays") { putJsonArray("holidays") { (1..1001).forEach { add("2030-01-01") } } }
    }

    private val projectXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Project xmlns="http://schemas.microsoft.com/project">
          <StartDate>2030-04-01T08:00:00</StartDate><MinutesPerDay>480</MinutesPerDay>
          <Calendars><Calendar><UID>1</UID><IsBaseCalendar>1</IsBaseCalendar><WeekDays>
            <WeekDay><DayType>1</DayType><DayWorking>0</DayWorking></WeekDay><WeekDay><DayType>2</DayType><DayWorking>1</DayWorking></WeekDay>
            <WeekDay><DayType>3</DayType><DayWorking>1</DayWorking></WeekDay><WeekDay><DayType>4</DayType><DayWorking>1</DayWorking></WeekDay>
            <WeekDay><DayType>5</DayType><DayWorking>1</DayWorking></WeekDay><WeekDay><DayType>6</DayType><DayWorking>1</DayWorking></WeekDay>
            <WeekDay><DayType>7</DayType><DayWorking>0</DayWorking></WeekDay>
            <WeekDay><DayType>0</DayType><TimePeriod><FromDate>2030-04-19T00:00:00</FromDate><ToDate>2030-04-19T23:59:00</ToDate></TimePeriod><DayWorking>0</DayWorking></WeekDay>
          </WeekDays></Calendar></Calendars>
          <Tasks>
            <Task><UID>1</UID><ID>1</ID><Name>Estrutura</Name><OutlineLevel>1</OutlineLevel><Summary>1</Summary></Task>
            <Task><UID>2</UID><ID>2</ID><Name>Fundações</Name><OutlineLevel>2</OutlineLevel><Duration>PT40H0M0S</Duration><PercentComplete>20</PercentComplete></Task>
            <Task><UID>3</UID><ID>3</ID><Name>Pilares</Name><OutlineLevel>2</OutlineLevel><Duration>PT16H0M0S</Duration>
              <PredecessorLink><PredecessorUID>2</PredecessorUID><Type>1</Type><LinkLag>4800</LinkLag><LagFormat>7</LagFormat></PredecessorLink></Task>
            <Task><UID>4</UID><ID>4</ID><Name>Marco</Name><OutlineLevel>1</OutlineLevel><Milestone>1</Milestone><Duration>PT0H0M0S</Duration>
              <PredecessorLink><PredecessorUID>3</PredecessorUID><Type>1</Type></PredecessorLink>
              <PredecessorLink><PredecessorUID>1</PredecessorUID><Type>1</Type></PredecessorLink></Task>
          </Tasks>
        </Project>""".toByteArray()

    @Test
    fun `a plan file replaces or extends the activities, keeps what the plan knows about them, and says what it left out`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        threeActivities(a, id)

        val imported = a.upload("${path(id)}/import", "plano.xml", projectXml)
        assertEquals(HttpStatusCode.OK, imported.status, imported.toString())
        assertEquals(listOf("2", "3", "4"), imported.list("activities").map { it.str("code") }, "the row numbers of the file, instead of the three that were there")
        assertEquals("2030-04-01", imported.text("start"))
        assertEquals(listOf(1, 2, 3, 4, 5), imported.obj["workDays"]!!.jsonArray.map { it.jsonPrimitive.int }, "Sunday and Saturday are the days off in the file")
        assertEquals(listOf("2030-04-19"), imported.obj["holidays"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("Estrutura", imported.activity("2").str("group"))
        assertEquals(20, imported.activity("2").int("progressPct"))
        assertEquals("2FS+1", imported.activity("3").str("predecessors"), "a day of lag after the foundations")
        assertEquals(5, imported.activity("2").int("durationDays"))
        assertEquals(2, imported.activity("3").int("durationDays"))
        assertEquals(0, imported.activity("4").int("durationDays"))
        assertEquals(listOf("summary_links_skipped"), imported.obj["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }, "the milestone's link to a summary row is the one thing left out")

        // What the plan knows about an activity by its code survives a second import: the phase it feeds and the person on it.
        val phases = twoPhases(a, id)
        val structure = phases.list("phases")[1].str("id")!!
        val person = a.post("/app/api/crm/employees") { put("name", "Rui Pinto"); put("phone", "+351 93${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!
        val two = imported.activity("2").str("id")!!
        a.patch("${path(id)}/activities/$two") { put("phaseId", structure); put("employeeId", person) }.also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
        val again = a.upload("${path(id)}/import", "plano.xml", projectXml)
        assertEquals(two, again.activity("2").str("id"), "the same activity")
        assertEquals(structure, again.activity("2").str("phaseId"))
        assertEquals("Rui Pinto", again.activity("2").str("employeeName"))

        // The zones a file can't carry survive it while it says the same thing about the progress, and give way when it doesn't.
        val zones = a.post("${path(id)}/activities/$two/progress") {
            putJsonArray("zones") { addJsonObject { put("name", "Piso 0"); put("progressPct", 40) }; addJsonObject { put("name", "Piso 1"); put("progressPct", 0) } }
        }
        assertEquals(20, zones.activity("2").int("progressPct"), "the average of the zones, the 20% the file says")
        val kept = a.upload("${path(id)}/import", "plano.xml", projectXml)
        assertEquals(2, kept.activity("2").list("zones").size, "the file repeats the 20% the zones add up to")
        a.post("${path(id)}/activities/$two/progress") {
            putJsonArray("zones") { addJsonObject { put("name", "Piso 0"); put("progressPct", 100) }; addJsonObject { put("name", "Piso 1"); put("progressPct", 0) } }
        }.also { assertEquals(50, it.activity("2").int("progressPct")) }
        val replaced = a.upload("${path(id)}/import", "plano.xml", projectXml)
        assertEquals(20, replaced.activity("2").int("progressPct"), "the file says 20% where the zones said 50%")
        assertTrue(replaced.activity("2").list("zones").isEmpty(), "so the zones that disagree are dropped")

        // Appending adds after the plan, and a code that is already there is refused.
        val clash = a.upload("${path(id)}/import?mode=append", "plano.xml", projectXml)
        assertEquals(HttpStatusCode.BadRequest, clash.status)
        assertEquals("code_taken", clash.error)
        val appended = a.upload("${path(id)}/import?mode=append", "extra.xml", String(projectXml).replace("<ID>", "<ID>9").toByteArray())
        assertEquals(HttpStatusCode.OK, appended.status, appended.toString())
        assertEquals(listOf("2", "3", "4", "92", "93", "94"), appended.list("activities").map { it.str("code") })

        assertEquals("invalid_request", a.upload("${path(id)}/import?mode=merge", "plano.xml", projectXml).error)
    }

    @Test
    fun `a file that is not a plan, or is too large, is refused before it touches the plan`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val plan = threeActivities(a, id)

        val text = a.upload("${path(id)}/import", "plano.xml", "isto não é um plano".toByteArray())
        assertEquals(HttpStatusCode.BadRequest, text.status)
        assertEquals("not_a_plan_file", text.error)
        assertEquals("empty_plan", a.upload("${path(id)}/import", "plano.xml", "<Project><Tasks/></Project>".toByteArray()).error)
        val empty = a.upload("${path(id)}/import", "plano.xml", ByteArray(0))
        assertEquals("no_file", empty.error)
        val bomb = a.upload("${path(id)}/import", "plano.xlsx", "PK\u0003\u0004 not a workbook".toByteArray())
        assertEquals("not_a_plan_file", bomb.error)
        val doctype = a.upload("${path(id)}/import", "plano.xml", """<?xml version="1.0"?><!DOCTYPE Project [<!ENTITY x SYSTEM "file:///etc/hosts">]><Project><Tasks/></Project>""".toByteArray())
        assertEquals("not_a_plan_file", doctype.error)
        val huge = a.upload("${path(id)}/import", "plano.xml", ByteArray(8 * 1024 * 1024 + 1) { 'a'.code.toByte() })
        assertEquals(HttpStatusCode.PayloadTooLarge, huge.status)
        assertEquals("payload_too_large", huge.error)

        assertEquals(3, a.get(path(id)).list("activities").size, "none of them touched the plan")
        assertEquals(plan.obj["version"]!!.jsonPrimitive.content, a.get(path(id)).obj["version"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the plan downloads as project xml or a workbook, and a workbook reads back into another project`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        threeActivities(a, id)

        val xml = a.download("${path(id)}/export?format=xml")
        assertEquals(HttpStatusCode.OK, xml.status)
        assertEquals("application/xml", xml.contentType?.withoutParameters()?.toString())
        assertEquals("attachment; filename=schedule-moradia-silva.xml", xml.headers[HttpHeaders.ContentDisposition]?.replace("\"", ""))
        assertEquals(listOf("1", "2", "3"), ScheduleExchange.read(xml.bytes).activities.map { it.code })

        val xlsx = a.download("${path(id)}/export?format=XLSX")
        assertEquals(HttpStatusCode.OK, xlsx.status)
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx.contentType?.withoutParameters()?.toString())
        assertTrue(xlsx.headers[HttpHeaders.ContentDisposition]!!.contains("schedule-moradia-silva.xlsx"))

        val other = plannedProject(a)
        val copy = a.upload("${path(other)}/import", "plano.xlsx", xlsx.bytes)
        assertEquals(HttpStatusCode.OK, copy.status, copy.toString())
        assertEquals(listOf("Fundações", "Pilares", "Estrutura concluída"), copy.list("activities").map { it.str("name") })
        assertEquals("1", copy.activity("2").str("predecessors"))
        assertEquals("2030-03-04..2030-03-06", copy.span("1"))
        assertEquals("2030-03-04", copy.text("start"), "a workbook has no start of its own, so the project's stays")

        assertEquals("invalid_request", a.get("${path(id)}/export?format=pdf").error)
        assertEquals("invalid_request", a.get("${path(id)}/export").error)
    }

    @Test
    fun `the schedule watch says once that critical work fell behind the baseline, and again if it clears and returns`() = dashboardApiTest(mongo) {
        val a = company()
        val id = project(a) { put("plannedStart", "2030-03-04"); put("status", "ACTIVE") }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!
        threeActivities(a, id)
        val noBaseline = project(a) { put("plannedStart", "2030-03-04"); put("status", "ACTIVE") }.text("id")!!
        threeActivities(a, noBaseline)
        a.post("${path(id)}/baseline").also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }

        val tenant = tenants.findById(a.tenant.id)!!
        fun watchOn(day: String) = ScheduleWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }
        suspend fun announcements() = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT, id)).filter { it.type == DomainEventTypes.PROJECT_CRITICAL_DELAYED }

        assertEquals(0, watchOn("2030-03-04").check(tenant), "on the first day nothing is late")
        // A week later nothing has started: the 3 + 2 days of the chain can only run from then on, 5 working days behind.
        assertEquals(1, watchOn("2030-03-11").check(tenant), "the project with a baseline is announced, the other one is not")
        val event = announcements().single()
        assertEquals("5", event.payload["days"]?.jsonPrimitive?.contentOrNull)
        assertEquals("1, 2, 3", event.payload["activities"]?.jsonPrimitive?.contentOrNull, "the three activities of the chain, in the plan's words")
        assertEquals(0, watchOn("2030-03-12").check(tenant), "the same delay is not said twice")
        assertEquals(1, announcements().size)

        assertEquals(0, watchOn("2030-03-04").check(tenant), "back on schedule it clears without a word")
        assertEquals(1, watchOn("2030-03-11").check(tenant), "and falling behind again is news again")
        assertEquals(2, announcements().size)
        assertEquals(emptyList(), DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT, noBaseline)).filter { it.type == DomainEventTypes.PROJECT_CRITICAL_DELAYED })
    }

    @Test
    fun `deleting the project deletes its plan`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        threeActivities(a, id)
        val repository = ScheduleRepository(mongo, a.tenant.id)
        assertNotNull(repository.forProject(ObjectId(id)))
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$id").status)
        assertNull(repository.forProject(ObjectId(id)))
    }

    @Test
    fun `writes to the plan are logged on the project for the activity log`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        val plan = threeActivities(a, id)
        a.post("${path(id)}/activities/${plan.activity("1").str("id")}/progress") { put("progressPct", 10) }
        a.post("${path(id)}/baseline")
        a.upload("${path(id)}/import", "plano.xml", projectXml)

        val onProject = DomainEventLog(mongo).timeline(a.tenant.id, SubjectRef(SubjectTypes.PROJECT, id), limit = 100)
        val types = onProject.map { it.type }
        assertEquals(3 + 1, types.count { it == DomainEventTypes.PROJECT_SCHEDULE_CHANGED }, "three activities added and one progress")
        assertEquals(1, types.count { it == DomainEventTypes.PROJECT_BASELINE_SET })
        assertEquals(1, types.count { it == DomainEventTypes.PROJECT_SCHEDULE_IMPORTED })
        val progress = onProject.first { it.type == DomainEventTypes.PROJECT_SCHEDULE_CHANGED && it.payload["action"]?.jsonPrimitive?.content == "progress" }
        assertEquals(SubjectRef(SubjectTypes.PROJECT, id), progress.subject)
    }

    @Test
    fun `people editing the plan at once don't lose each other's activities`() = dashboardApiTest(mongo) {
        val a = company()
        val id = plannedProject(a)
        addActivity(a, id) { put("name", "Primeira") }
        val replies = coroutineScope { (1..4).map { n -> async { a.post("${path(id)}/activities") { put("name", "Em paralelo $n") } } }.awaitAll() }
        val stored = a.get(path(id)).list("activities")
        val created = replies.count { it.status == HttpStatusCode.Created }
        assertTrue(created >= 1, replies.joinToString { it.status.toString() })
        assertEquals(1 + created, stored.size, "every write that answered 201 is in the plan")
        assertEquals(stored.size, stored.map { it.str("code") }.toSet().size, "no two activities share a code")
        replies.filter { it.status != HttpStatusCode.Created }.forEach {
            assertEquals(HttpStatusCode.Conflict, it.status, "a write that lost the race says so, it isn't silently dropped: $it")
            assertEquals("conflict", it.error)
        }
    }
}
