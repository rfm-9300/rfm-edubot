package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.SupplierDocumentRepository
import com.rfm.edubot.building.SupplierDocumentWatch
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.SupplierDocumentKind
import com.rfm.edubot.dashboard.DashboardModules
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the hourly watch of suppliers' documents says: each line (60, 30 and 15 days to go, and ended) once, the line the
 * document is at when the watch was off, a renewal starting over, nothing for an archived supplier, and who hears.
 * Documents end in 2030, so the real today is far before every window and only the clock the test gives the watch moves.
 */
class SupplierDocumentWatchTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("supplier_document_watch")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }
    }

    private val api = BUILDING_API

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String = "Seguros Lda"): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 21${(1..7).map { (0..9).random() }.joinToString("")}") }.text("id")!!

    private suspend fun DashboardApi.document(company: TestCompany, supplierId: String, title: String, expiresOn: String?): String =
        company.form("POST", "$api/suppliers/$supplierId/documents", buildMap { put("title", title); put("kind", "INSURANCE"); expiresOn?.let { put("expiresOn", it) } })
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private fun watchOn(tenants: TenantRepository, day: String) = SupplierDocumentWatch(mongo, tenants) { Instant.parse("${day}T12:00:00Z") }

    @Test
    fun `the watch tells each line once as a document nears its end, then that it ended, and tells the admins`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val policy = document(a, supplier, "Apólice RC", "2030-06-30")
        val never = document(a, supplier, "Contrato", null)
        val far = document(a, supplier, "Alvará", "2031-12-31")

        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        suspend fun told(id: String, type: String) = events.timeline(tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).filter { it.type == type }

        assertEquals(0, watchOn(tenants, "2030-04-30").check(tenant), "61 days to go: nothing yet")
        assertEquals(0, told(policy, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING).size + told(policy, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRED).size)

        assertEquals(1, watchOn(tenants, "2030-05-01").check(tenant), "60 days to go: the first line (and only that document)")
        assertEquals(0, watchOn(tenants, "2030-05-01").check(tenant), "the same day it is not said again")
        assertEquals(0, watchOn(tenants, "2030-05-20").check(tenant), "nor while it stays inside the same window")
        assertEquals(1, watchOn(tenants, "2030-05-31").check(tenant), "30 days to go: the second line")
        assertEquals(1, watchOn(tenants, "2030-06-15").check(tenant), "15 days to go: the third")
        assertEquals(0, watchOn(tenants, "2030-06-30").check(tenant), "its last day it is still valid and has been told")
        assertEquals(1, watchOn(tenants, "2030-07-02").check(tenant), "ended two days ago")
        assertEquals(0, watchOn(tenants, "2030-09-01").check(tenant), "and once told it has ended, the watch is done with it")

        val expiring = told(policy, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING)
        val expired = told(policy, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRED)
        assertEquals(listOf(60, 30, 15), expiring.reversed().map { it.payload["window"]!!.toString().toInt() })
        assertEquals(listOf(60, 30, 15), expiring.reversed().map { it.payload["days"]!!.toString().toInt() })
        assertEquals(listOf(2), expired.map { it.payload["days"]!!.toString().toInt() })
        assertEquals("Seguros Lda", expired.single().payload["supplierName"]!!.jsonPrimitive.content)
        assertEquals(listOf(0, 0), listOf(never, far).map { told(it, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING).size + told(it, DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRED).size })

        val bell = a.get("/app/api/notifications").list("items")
        val expiringBell = bell.filter { it.str("kind") == "supplier_document_expiring" }
        assertEquals(3, expiringBell.size)
        assertEquals(listOf("60", "30", "15"), expiringBell.reversed().map { it["params"]!!.jsonObject.str("window") })
        val first = expiringBell.last()["params"]!!.jsonObject
        assertEquals(listOf("Apólice RC", "Seguros Lda", "60"), listOf("title", "supplier", "days").map { first.str(it) })
        val endedBell = bell.single { it.str("kind") == "supplier_document_expired" }["params"]!!.jsonObject
        assertEquals(listOf("Apólice RC", "2"), listOf("title", "days").map { endedBell.str(it) })
        assertEquals(0, a.get("/app/api/notifications", a.memberToken).list("items").count { it.str("kind").orEmpty().startsWith("supplier_document") }, "the admins hear, a member does not")
    }

    @Test
    fun `a watch that was off says the line the document is at, not each one it missed, and a renewal starts over`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val id = document(a, supplier, "Seguro de obra", "2030-06-30")
        val tenant = tenants.findById(a.tenant.id)!!
        val events = DomainEventLog(mongo)
        suspend fun windows() = events.timeline(tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).filter { it.type == DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING }
            .reversed().map { it.payload["window"]!!.toString().toInt() }

        assertEquals(1, watchOn(tenants, "2030-06-20").check(tenant), "first seen with ten days to go")
        assertEquals(listOf(15), windows(), "it says 15, not 60 and 30 as well")

        // A renewal: the new day is a long way off, so the old alerts are over and the next window is announced afresh.
        val renewed = a.form("PATCH", "$api/supplier-documents/$id", mapOf("expiresOn" to "2031-06-30"))
        assertEquals(HttpStatusCode.OK, renewed.status, renewed.toString())
        assertEquals(0, watchOn(tenants, "2030-06-21").check(tenant))
        assertEquals(0, watchOn(tenants, "2031-04-30").check(tenant), "61 days before the new day")
        assertEquals(1, watchOn(tenants, "2031-05-01").check(tenant), "60 days before it")
        assertEquals(listOf(15, 60), windows())
    }

    @Test
    fun `the documents of an archived supplier are left alone until it is restored`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a, "Fornecedor antigo")
        val id = document(a, supplier, "Alvará", "2030-06-30")
        val tenant = tenants.findById(a.tenant.id)!!
        a.post("/app/api/crm/suppliers/$supplier/archive")
        assertEquals(0, watchOn(tenants, "2030-06-20").check(tenant), "an archived supplier's paper is nobody's business")
        assertEquals(0, a.get("/app/api/notifications").list("items").count { it.str("kind").orEmpty().startsWith("supplier_document") })
        a.post("/app/api/crm/suppliers/$supplier/restore")
        assertEquals(1, watchOn(tenants, "2030-06-20").check(tenant))
        assertEquals(1, DomainEventLog(mongo).timeline(tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).count { it.type == DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING })
    }

    @Test
    fun `only companies with both the suppliers and the projects modules are watched, and each in its own day`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val id = document(a, supplier, "Seguro", "2030-06-30")
        val noProjects = company(listOf(DashboardModules.SUPPLIERS))
        val orphan = SupplierDocument(
            tenantId = noProjects.tenant.id, supplierId = ObjectId(), kind = SupplierDocumentKind.OTHER, title = "Fora do módulo",
            expiresOn = LocalDate.parse("2030-06-30"), createdBy = "x", createdAt = Clock.System.now(), updatedAt = Clock.System.now(),
        )
        SupplierDocumentRepository(mongo, noProjects.tenant.id).insert(orphan)

        watchOn(tenants, "2030-06-20").check()
        val events = DomainEventLog(mongo)
        assertEquals(1, events.timeline(a.tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).count { it.type == DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING })
        assertEquals(0, events.timeline(noProjects.tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, orphan.id.toHexString())).size, "a company without the projects module has no use for it")
        assertEquals(3, SupplierDocumentRepository(mongo, a.tenant.id).findById(ObjectId(id))!!.alerted, "ten days to go: three lines crossed, stored on the document")
    }
}
