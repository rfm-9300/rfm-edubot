package com.rfm.edubot.dashboard.building

import com.rfm.edubot.agents.runtime.AgentContextBuilder
import com.rfm.edubot.building.PurchaseDeadlineWatch
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.tenant.TenantRepository
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A package supplies an activity of the project's plan, so the plan says by which day it has to be awarded and that day moves
 * when the plan does: what the Purchasing tab and the package show, what the link refuses, how an award ends the question,
 * what an agent reads, and what the hourly watch says (once per step and due day, to the admins). The watch is driven
 * with plans in 2030 so that the real today is far before them and only the clock the test gives the watch moves.
 */
class PurchaseDeadlineTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("purchase_deadline")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private fun watchOn(tenants: TenantRepository, day: String) = PurchaseDeadlineWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }

    private fun JsonObject.flag(name: String) = this[name]?.jsonPrimitive?.content

    /** A project with one activity, Divisórias, that cannot start before [startNoEarlier] and needs [lead] calendar days to be bought. */
    private class Planned(val project: String, val activity: String)

    private suspend fun DashboardApi.planned(
        company: TestCompany, startNoEarlier: String, lead: Int? = 14, status: String = "ACTIVE", name: String = "Divisórias",
    ): Planned {
        val project = project(company) { put("status", status) }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!
        val plan = company.post("$api/projects/$project/schedule/activities") {
            put("name", name); put("durationDays", 3); put("startNoEarlierThan", startNoEarlier); lead?.let { put("leadDays", it) }
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }
        return Planned(project, plan.list("activities").single().str("id")!!)
    }

    private suspend fun DashboardApi.supplying(company: TestCompany, projectId: String, activity: String?, name: String = "Divisórias") =
        company.post("$api/projects/$projectId/purchasing/packages") {
            put("name", name)
            activity?.let { put("activityId", it) }
            putJsonArray("items") { addJsonObject { put("description", "Painéis"); put("quantity", 20.0); put("unit", "m2") } }
        }

    private suspend fun DashboardApi.award(company: TestCompany, packageId: String) {
        val supplier = company.post("/app/api/crm/suppliers") { put("name", "Divisórias do Sul"); put("phone", "+351 22${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!
        val item = company.get("$api/purchasing/packages/$packageId").list("items").single().str("id")!!
        val request = company.post("$api/purchasing/packages/$packageId/requests") { putJsonArray("supplierIds") { add(supplier) } }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.list("requests").single().str("id")!!
        company.put("$api/purchasing/requests/$request/offer") { putJsonArray("lines") { addJsonObject { put("itemId", item); put("unitPriceEur", 60.0) } } }
            .also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
        company.post("$api/purchasing/packages/$packageId/award") { putJsonArray("choices") { addJsonObject { put("itemId", item); put("requestId", request) } } }
            .also { assertEquals(HttpStatusCode.OK, it.status, it.toString()) }
    }

    @Test
    fun `a package shows the day its award is due from the plan, which moves with the plan, and an award ends the question`() = dashboardApiTest(mongo) {
        val a = company()
        val (project, activity) = planned(a, a.day(40)).let { it.project to it.activity }
        val today = LocalDate.parse(a.day())

        val created = supplying(a, project, activity)
        assertEquals(HttpStatusCode.Created, created.status, created.toString())
        val pack = created.text("id")!!
        suspend fun awardBy() = a.get("$api/projects/$project/schedule").list("activities").single().str("awardBy")

        val far = a.get("$api/purchasing/packages/$pack")
        assertEquals(listOf(activity, "1", "Divisórias"), listOf("activityId", "activityCode", "activityName").map { far.text(it) })
        assertEquals(awardBy(), far.text("awardBy"), "the plan's own day")
        assertEquals(today.daysUntil(LocalDate.parse(awardBy()!!)), far.int("awardDays"))
        assertEquals("OK", far.text("awardTiming"), "about a month away")

        val tab = a.get("$api/projects/$project/purchasing")
        val row = tab.list("packages").single()
        assertEquals(listOf("1 · Divisórias", "OK"), listOf(row.str("activity"), row.str("awardTiming")))
        assertEquals(0, tab.obj["totals"]!!.jsonObject.int("deadlines"))
        val offered = tab.list("activities").single()
        assertEquals(listOf(activity, "1", "Divisórias", "NOT_STARTED", "14"), listOf("id", "code", "name", "state", "leadDays").map { offered.str(it) })
        assertEquals(awardBy(), offered.str("awardBy"))
        assertEquals(today.daysUntil(LocalDate.parse(awardBy()!!)), offered.int("awardDays"), "the picker says how far the day is")

        // The plan slips closer: the same package is now close to its award day, and the tab counts it.
        assertEquals(HttpStatusCode.OK, a.patch("$api/projects/$project/schedule/activities/$activity") { put("startNoEarlierThan", a.day(15)) }.status)
        val near = a.get("$api/purchasing/packages/$pack")
        assertEquals("NEAR", near.text("awardTiming"), "less than ten days to go")
        assertTrue(near.int("awardDays") in 0..9, near.toString())
        assertEquals(1, a.get("$api/projects/$project/purchasing").obj["totals"]!!.jsonObject.int("deadlines"))

        assertEquals(HttpStatusCode.OK, a.patch("$api/projects/$project/schedule/activities/$activity") { put("startNoEarlierThan", a.day(5)) }.status)
        val late = a.get("$api/purchasing/packages/$pack")
        assertEquals("OVERDUE", late.text("awardTiming"), "its day passed")
        assertTrue(late.int("awardDays") < 0, late.toString())

        // An award ends it, whatever the day.
        award(a, pack)
        val done = a.get("$api/purchasing/packages/$pack")
        assertEquals(listOf("DONE", "AWARDED"), listOf(done.text("awardTiming"), done.text("status")))
        assertEquals(0, a.get("$api/projects/$project/purchasing").obj["totals"]!!.jsonObject.int("deadlines"))
    }

    @Test
    fun `the link has to be an activity of the project's plan, can be taken away, and outlives an activity that leaves the plan`() = dashboardApiTest(mongo) {
        val a = company()
        val mine = planned(a, a.day(40))
        val other = planned(a, a.day(40), name = "Pavimento")

        assertEquals("activity_not_found", supplying(a, mine.project, "nao-existe").error)
        assertEquals("activity_not_found", supplying(a, mine.project, other.activity).error, "an activity of another project's plan")
        assertEquals(HttpStatusCode.Created, supplying(a, mine.project, null).status, "a package may supply nothing")

        val pack = supplying(a, mine.project, mine.activity).text("id")!!
        assertEquals(mine.activity, a.get("$api/purchasing/packages/$pack").text("activityId"))
        assertEquals("activity_not_found", a.patch("$api/purchasing/packages/$pack") { put("activityId", other.activity) }.error)

        val renamed = a.patch("$api/purchasing/packages/$pack") { put("name", "Divisórias e portas") }
        assertEquals(mine.activity, renamed.text("activityId"), "an edit that doesn't mention it leaves the link")

        // The activity leaves the plan: the package no longer shows it, but is still editable and keeps what it stored.
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/${mine.project}/schedule/activities/${mine.activity}").status)
        val gone = a.get("$api/purchasing/packages/$pack")
        assertNull(gone.text("activityId"))
        assertNull(gone.text("awardTiming"))
        assertEquals(HttpStatusCode.OK, a.patch("$api/purchasing/packages/$pack") { put("notes", "Sem atividade") }.status, "the stale link is not a reason to refuse an edit")

        // A package takes its link away with an empty id.
        val linked = supplying(a, other.project, other.activity).text("id")!!
        val cleared = a.patch("$api/purchasing/packages/$linked") { put("activityId", "") }
        assertEquals(HttpStatusCode.OK, cleared.status, cleared.toString())
        assertNull(cleared.text("activityId"))
        assertNull(a.get("$api/projects/${other.project}/purchasing").list("packages").single().str("activity"))

        // Another company's project and package are not found.
        val b = company()
        assertEquals(HttpStatusCode.NotFound, b.patch("$api/purchasing/packages/$linked") { put("activityId", other.activity) }.status)
    }

    @Test
    fun `an agent reads where the package stands against the plan`() = dashboardApiTest(mongo) {
        val a = company()
        val (project, activity) = planned(a, a.day(15)).let { it.project to it.activity }
        val pack = supplying(a, project, activity).text("id")!!
        val tenant = tenants.findById(a.tenant.id)!!
        val context = AgentContextBuilder(mongo) { Clock.System.now() }.build(tenant, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, pack))
        val vars = context.variables["purchase"]!!.jsonObject
        assertEquals(listOf("1 · Divisórias", "NEAR"), listOf("activity", "awardTiming").map { vars.flag(it) })
        assertEquals(a.get("$api/purchasing/packages/$pack").text("awardBy"), vars.flag("awardBy"))
        assertEquals(a.get("$api/purchasing/packages/$pack").text("awardDays"), vars.flag("daysToAward"))
        val loose = supplying(a, project, null, "Sem plano").text("id")!!
        val none = AgentContextBuilder(mongo) { Clock.System.now() }.build(tenant, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, loose)).variables["purchase"]!!.jsonObject
        assertNull(none["awardTiming"], "a package that supplies nothing has no deadline to read")
    }

    @Test
    fun `the watch tells the admins once when an award gets close and once when its day passes, and starts over when the plan moves it`() = dashboardApiTest(mongo) {
        val a = company()
        // Partitions that cannot start before Monday 15 July 2030, bought 14 days ahead: award them by 1 July.
        val (project, activity) = planned(a, "2030-07-15").let { it.project to it.activity }
        val pack = supplying(a, project, activity).text("id")!!
        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        suspend fun told(type: String) = events.timeline(tenant.id, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, pack)).filter { it.type == type }

        assertEquals(0, watchOn(tenants, "2030-06-20").check(tenant), "eleven days to go: in time")
        assertEquals(1, watchOn(tenants, "2030-06-22").check(tenant), "nine days to go: close")
        assertEquals(0, watchOn(tenants, "2030-06-22").check(tenant), "said once")
        assertEquals(0, watchOn(tenants, "2030-06-30").check(tenant), "and not again as the day nears")
        assertEquals(1, watchOn(tenants, "2030-07-02").check(tenant), "the day has passed")
        assertEquals(0, watchOn(tenants, "2030-07-10").check(tenant), "and that too is said once")

        val near = told(DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_NEAR).single()
        assertEquals(listOf("PC-001", "1", "Divisórias", "2030-07-01", "9"), listOf("number", "activityCode", "activityName", "awardBy", "daysLeft").map { near.payload[it]!!.jsonPrimitive.content })
        val passed = told(DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_PASSED).single()
        assertEquals(listOf("2030-07-01", "-1"), listOf("awardBy", "daysLeft").map { passed.payload[it]!!.jsonPrimitive.content })

        val bell = a.get("/app/api/notifications").list("items")
        val nearBell = bell.single { it.str("kind") == "procurement_deadline_near" }["params"]!!.jsonObject
        assertEquals(listOf("PC-001", "Divisórias", "1 · Divisórias", "9", "2030-07-01"), listOf("number", "name", "activity", "days", "awardBy").map { nearBell.str(it) })
        val passedBell = bell.single { it.str("kind") == "procurement_deadline_passed" }["params"]!!.jsonObject
        assertEquals("1", passedBell.str("days"), "days past, not a negative number")
        assertEquals(0, a.get("/app/api/notifications", a.memberToken).list("items").count { it.str("kind").orEmpty().startsWith("procurement_deadline") }, "the admins hear, a member does not")

        // The plan moves the day later: a new situation, so it is told again once it gets close.
        assertEquals(HttpStatusCode.OK, a.patch("$api/projects/$project/schedule/activities/$activity") { put("startNoEarlierThan", "2030-09-02") }.status)
        assertEquals(0, watchOn(tenants, "2030-07-10").check(tenant), "the new day is 19 August")
        assertEquals(1, watchOn(tenants, "2030-08-12").check(tenant), "seven days to go")
        assertEquals(2, told(DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_NEAR).size)
    }

    @Test
    fun `the watch says when the work began with nothing awarded, and is silent for what is awarded, paused or without a lead time`() = dashboardApiTest(mongo) {
        val a = company()
        val started = planned(a, "2030-07-15")
        val awarded = planned(a, "2030-07-15")
        val paused = planned(a, "2030-07-15", status = "ON_HOLD")
        val noLead = planned(a, "2030-07-15", lead = null)
        val startedPack = supplying(a, started.project, started.activity).text("id")!!
        val awardedPack = supplying(a, awarded.project, awarded.activity).text("id")!!
        supplying(a, paused.project, paused.activity)
        supplying(a, noLead.project, noLead.activity)
        award(a, awardedPack)
        assertEquals(HttpStatusCode.OK, a.post("$api/projects/${started.project}/schedule/activities/${started.activity}/progress") { put("progressPct", 30) }.status)
        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)

        assertEquals(1, watchOn(tenants, "2030-06-20").check(tenant), "only the package whose work began: the others are in time, awarded, paused or have no day")
        assertEquals(0, watchOn(tenants, "2030-06-21").check(tenant), "said once")
        val passed = events.timeline(tenant.id, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, startedPack)).single { it.type == DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_PASSED }
        assertEquals("1", passed.payload["activityCode"]!!.jsonPrimitive.content)
        assertNull(passed.payload["awardBy"], "there is no day left to tell by")
        val bell = a.get("/app/api/notifications").list("items").single { it.str("kind") == "procurement_deadline_passed" }["params"]!!.jsonObject
        assertEquals(listOf("PC-001", "", ""), listOf("number", "days", "awardBy").map { bell.str(it) }, "no day to count from")

        // Close to their days, the awarded and the paused one stay quiet.
        assertEquals(0, watchOn(tenants, "2030-06-25").check(tenant))
        assertEquals(0, events.timeline(tenant.id, SubjectRef(SubjectTypes.PURCHASE_PACKAGE, awardedPack)).count { it.type.startsWith("purchase_package.deadline") })
        assertEquals("DONE", a.get("$api/purchasing/packages/$awardedPack").text("awardTiming"))
    }
}
