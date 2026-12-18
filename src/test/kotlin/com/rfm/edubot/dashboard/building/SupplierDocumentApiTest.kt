package com.rfm.edubot.dashboard.building

import com.rfm.edubot.agents.runtime.AgentContextBuilder
import com.rfm.edubot.building.SupplierDocumentRepository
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
import kotlinx.datetime.Clock
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `/app/api/building/suppliers/{id}/documents` and `/supplier-documents/{id}` over HTTP: the gate (both modules) and
 * isolation between companies, what a document refuses, the state each is in against its day, the file (what is
 * accepted, how it is served, that it goes from the disk when replaced or removed), the alerts' starting point, the
 * summary the suppliers' list shows, a supplier that has documents, and what an agent run on one sees.
 */
class SupplierDocumentApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("supplier_document_api")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }

        private val PDF_BYTES = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n".toByteArray()
    }

    private val api = BUILDING_API

    private fun documentsOf(supplierId: String) = "$api/suppliers/$supplierId/documents"

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String = "Seguros Lda"): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 21${(1..7).map { (0..9).random() }.joinToString("")}"); put("type", "Seguradora") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    private suspend fun DashboardApi.newDocument(
        company: TestCompany, supplierId: String, fields: Map<String, String>, file: Pair<String, ByteArray>? = null,
    ): Reply = company.form("POST", documentsOf(supplierId), fields, file).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private suspend fun DashboardApi.refused(company: TestCompany, supplierId: String, error: String, fields: Map<String, String>) {
        val reply = company.form("POST", documentsOf(supplierId), fields)
        assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
        assertEquals(error, reply.error)
    }

    private suspend fun stored(company: TestCompany, id: String) = SupplierDocumentRepository(mongo, company.tenant.id).findById(ObjectId(id))

    @Test
    fun `documents need the suppliers and the projects modules, and another company's records are not found`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        for (modules in listOf(listOf(DashboardModules.SUPPLIERS), listOf(DashboardModules.PROJECTS), listOf(DashboardModules.CLIENTS))) {
            val off = company(modules)
            assertEquals(HttpStatusCode.Forbidden, off.get(documentsOf(missing)).status, modules.toString())
            assertEquals(HttpStatusCode.Forbidden, off.form("POST", documentsOf(missing), mapOf("title" to "x")).status)
            assertEquals(HttpStatusCode.Forbidden, off.get("$api/supplier-documents/summary").status)
            assertEquals(HttpStatusCode.Forbidden, off.get("$api/supplier-documents/$missing").status)
            assertEquals(HttpStatusCode.Forbidden, off.get("$api/supplier-documents/$missing/file").status)
            assertEquals(HttpStatusCode.Forbidden, off.form("PATCH", "$api/supplier-documents/$missing", mapOf("title" to "x")).status)
            assertEquals(HttpStatusCode.Forbidden, off.delete("$api/supplier-documents/$missing").status)
        }

        val a = company()
        val b = company()
        val supplier = supplier(a)
        val id = newDocument(a, supplier, mapOf("title" to "Apólice 2026", "kind" to "INSURANCE"), "apolice.pdf" to PDF_BYTES).text("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(documentsOf(supplier)).status, "a supplier of another company is not found")
        assertEquals(HttpStatusCode.NotFound, b.form("POST", documentsOf(supplier), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, b.get("$api/supplier-documents/$id").status)
        assertEquals(HttpStatusCode.NotFound, b.get("$api/supplier-documents/$id/file").status)
        assertEquals(HttpStatusCode.NotFound, b.form("PATCH", "$api/supplier-documents/$id", mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, b.delete("$api/supplier-documents/$id").status)
        assertEquals("Apólice 2026", a.get("$api/supplier-documents/$id").text("title"), "and none of it touched the document")
        assertEquals(0, b.get("$api/supplier-documents/summary").array.size)
        assertEquals(HttpStatusCode.NotFound, a.get(documentsOf(missing)).status)
        assertEquals("invalid_id", a.get(documentsOf("not-an-id")).error)
    }

    @Test
    fun `a document refuses what is wrong with it and names the field`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        refused(a, supplier, "title_required", mapOf("kind" to "LICENCE"))
        refused(a, supplier, "title_required", mapOf("title" to "   "))
        refused(a, supplier, "title_too_long", mapOf("title" to "x".repeat(161)))
        refused(a, supplier, "invalid_kind", mapOf("title" to "ok", "kind" to "PASSPORT"))
        refused(a, supplier, "invalid_date", mapOf("title" to "ok", "expiresOn" to "amanhã"))
        refused(a, supplier, "invalid_date", mapOf("title" to "ok", "issuedOn" to "2026-13-40"))
        refused(a, supplier, "expiry_before_issue", mapOf("title" to "ok", "issuedOn" to a.day(10), "expiresOn" to a.day(5)))
        refused(a, supplier, "reference_too_long", mapOf("title" to "ok", "reference" to "x".repeat(81)))
        refused(a, supplier, "issuer_too_long", mapOf("title" to "ok", "issuer" to "x".repeat(161)))
        refused(a, supplier, "notes_too_long", mapOf("title" to "ok", "notes" to "x".repeat(1001)))
        assertEquals(0, a.get(documentsOf(supplier)).list("documents").size, "a refused document is not stored")

        val bare = newDocument(a, supplier, mapOf("title" to "Sem data"))
        assertEquals(listOf("OTHER", "NO_EXPIRY", null, "false"), listOf("kind", "state", "daysLeft", "hasFile").map { bare.obj.str(it) })
    }

    @Test
    fun `each document is in a state against its last valid day, and the list puts what ends first on top`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val far = newDocument(a, supplier, mapOf("title" to "Licença", "kind" to "LICENCE", "expiresOn" to a.day(100))).text("id")!!
        val never = newDocument(a, supplier, mapOf("title" to "Contrato", "kind" to "CONTRACT")).text("id")!!
        val soon = newDocument(a, supplier, mapOf("title" to "Seguro", "kind" to "INSURANCE", "expiresOn" to a.day(10))).text("id")!!
        val today = newDocument(a, supplier, mapOf("title" to "Certidão", "kind" to "TAX_CLEARANCE", "expiresOn" to a.day(0))).text("id")!!
        val ended = newDocument(a, supplier, mapOf("title" to "Alvará", "kind" to "LICENCE", "expiresOn" to a.day(-3))).text("id")!!
        val edge = newDocument(a, supplier, mapOf("title" to "Limite", "expiresOn" to a.day(60))).text("id")!!
        val past = newDocument(a, supplier, mapOf("title" to "Depois do limite", "expiresOn" to a.day(61))).text("id")!!

        val list = a.get(documentsOf(supplier))
        val byId = list.list("documents").associateBy { it.str("id") }
        fun state(id: String) = byId.getValue(id).let { it.str("state") to it.str("daysLeft") }
        assertEquals("EXPIRED" to "-3", state(ended))
        assertEquals("EXPIRING" to "0", state(today), "valid through its last day")
        assertEquals("EXPIRING" to "10", state(soon))
        assertEquals("EXPIRING" to "60", state(edge), "sixty days to go is inside the first window")
        assertEquals("VALID" to "61", state(past))
        assertEquals("VALID" to "100", state(far))
        assertEquals("NO_EXPIRY" to null, state(never))
        assertEquals(listOf(ended, today, soon, edge, past, far, never), list.list("documents").map { it.str("id") })
        assertEquals(listOf(7, 3, 1), listOf(list.int("total"), list.int("expiring"), list.int("expired")))
        assertEquals("Seguros Lda", byId.getValue(soon).str("supplierName"))
    }

    @Test
    fun `the file is checked by its first bytes, served as what it is, and goes from the disk when replaced, removed or deleted`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val created = newDocument(a, supplier, mapOf("title" to "Apólice"), "../../etc/Apólice 2026.pdf" to PDF_BYTES)
        val id = created.text("id")!!
        assertEquals(listOf("true", "Apólice 2026.pdf", "application/pdf", PDF_BYTES.size.toString()), listOf("hasFile", "fileName", "fileType", "fileBytes").map { created.obj.str(it) })

        val served = a.download("$api/supplier-documents/$id/file")
        assertEquals(HttpStatusCode.OK, served.status)
        assertContentEquals(PDF_BYTES, served.bytes)
        assertEquals("application/pdf", served.contentType?.withoutParameters()?.toString())
        assertEquals("nosniff", served.headers["X-Content-Type-Options"])
        assertTrue(served.headers[HttpHeaders.ContentDisposition].orEmpty().contains("Ap"), served.headers[HttpHeaders.ContentDisposition])

        val first = File(stored(a, id)!!.file!!.path)
        assertTrue(first.isFile, "the file is on the volume")

        // A picture replaces it: the new type is what the bytes say, whatever the name claims.
        val replaced = a.form("PATCH", "$api/supplier-documents/$id", file = "scan.pdf" to JPEG_BYTES)
        assertEquals(HttpStatusCode.OK, replaced.status, replaced.toString())
        assertEquals(listOf("image/jpeg", "scan.pdf", "Apólice"), listOf("fileType", "fileName", "title").map { replaced.obj.str(it) }, "a form without the other fields keeps them")
        assertFalse(first.exists(), "the old file went with the replacement")
        val second = File(stored(a, id)!!.file!!.path)
        assertTrue(second.isFile)
        assertContentEquals(JPEG_BYTES, a.download("$api/supplier-documents/$id/file").bytes)

        // PNG is the third thing accepted.
        val png = newDocument(a, supplier, mapOf("title" to "Foto do alvará"), "alvara.png" to PNG_BYTES)
        assertEquals("image/png", png.obj.str("fileType"))

        // Taking the file away keeps the document.
        val removed = a.form("PATCH", "$api/supplier-documents/$id", mapOf("removeFile" to "true"))
        assertEquals(listOf("false", null), listOf("hasFile", "fileName").map { removed.obj.str(it) })
        assertFalse(second.exists())
        assertEquals(HttpStatusCode.NotFound, a.get("$api/supplier-documents/$id/file").status)

        // Deleting the document takes its file too.
        val pngPath = File(stored(a, png.text("id")!!)!!.file!!.path)
        assertEquals(HttpStatusCode.OK, a.delete("$api/supplier-documents/${png.text("id")}").status)
        assertFalse(pngPath.exists())
        assertEquals(HttpStatusCode.NotFound, a.delete("$api/supplier-documents/${png.text("id")}").status)
    }

    @Test
    fun `a file that is too large, or neither a PDF nor a picture, is refused and nothing is stored`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val text = a.form("POST", documentsOf(supplier), mapOf("title" to "Nota"), "nota.pdf" to "isto não é um PDF".toByteArray())
        assertEquals(HttpStatusCode.UnsupportedMediaType, text.status, "a name that says .pdf doesn't make it one")
        assertEquals("file_type", text.error)
        val script = a.form("POST", documentsOf(supplier), mapOf("title" to "Script"), "x.png" to "<script>alert(1)</script>".toByteArray())
        assertEquals(HttpStatusCode.UnsupportedMediaType, script.status)
        val huge = a.form("POST", documentsOf(supplier), mapOf("title" to "Enorme"), "grande.pdf" to PDF_BYTES + ByteArray(8 * 1024 * 1024) { 1 })
        assertEquals(HttpStatusCode.PayloadTooLarge, huge.status)
        assertEquals("file_too_large", huge.error)
        assertEquals(0, a.get(documentsOf(supplier)).list("documents").size)

        val id = newDocument(a, supplier, mapOf("title" to "Boa"), "boa.pdf" to PDF_BYTES).text("id")!!
        val before = File(stored(a, id)!!.file!!.path)
        assertEquals(HttpStatusCode.UnsupportedMediaType, a.form("PATCH", "$api/supplier-documents/$id", file = "mau.pdf" to "texto".toByteArray()).status)
        assertTrue(before.isFile, "a refused replacement leaves the file it had")
        assertEquals("boa.pdf", a.get("$api/supplier-documents/$id").text("fileName"))
    }

    @Test
    fun `an edit keeps what it omits, clears what it empties, and an edit that changes nothing writes nothing`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val id = newDocument(
            a, supplier,
            mapOf("title" to "Apólice", "kind" to "INSURANCE", "reference" to "AP-1", "issuer" to "Seguradora Sul", "issuedOn" to a.day(-300), "expiresOn" to a.day(65), "notes" to "Renovar com o corretor"),
        ).text("id")!!
        val events = DomainEventLog(mongo)
        suspend fun types() = events.timeline(a.tenant.id, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).map { it.type }
        assertEquals(listOf(DomainEventTypes.SUPPLIER_DOCUMENT_ADDED), types())
        val created = a.get("$api/supplier-documents/$id")

        val same = a.form("PATCH", "$api/supplier-documents/$id", mapOf("title" to "Apólice", "kind" to "INSURANCE"))
        assertEquals(created.text("updatedAt"), same.text("updatedAt"), "nothing changed, nothing was written")
        assertEquals(listOf(DomainEventTypes.SUPPLIER_DOCUMENT_ADDED), types())

        val moved = a.form("PATCH", "$api/supplier-documents/$id", mapOf("reference" to "AP-2", "notes" to ""))
        assertEquals(listOf("Apólice", "AP-2", "Seguradora Sul", null), listOf("title", "reference", "issuer", "notes").map { moved.text(it) })
        assertEquals(listOf(a.day(-300), a.day(65)), listOf("issuedOn", "expiresOn").map { moved.text(it) })
        assertEquals(DomainEventTypes.SUPPLIER_DOCUMENT_UPDATED, types().first())

        val forever = a.form("PATCH", "$api/supplier-documents/$id", mapOf("expiresOn" to ""))
        assertEquals(listOf(null, "NO_EXPIRY"), listOf("expiresOn", "state").map { forever.text(it) })

        assertEquals("title_required", a.form("PATCH", "$api/supplier-documents/$id", mapOf("title" to " ")).error)
        assertEquals("expiry_before_issue", a.form("PATCH", "$api/supplier-documents/$id", mapOf("expiresOn" to a.day(-400))).error)
        assertEquals("invalid_kind", a.form("PATCH", "$api/supplier-documents/$id", mapOf("kind" to "VISA")).error)
        assertEquals("Apólice", a.get("$api/supplier-documents/$id").text("title"), "a refused edit changes nothing")

        assertEquals(HttpStatusCode.OK, a.delete("$api/supplier-documents/$id").status)
        assertEquals(DomainEventTypes.SUPPLIER_DOCUMENT_DELETED, types().first())
        assertTrue(
            events.timeline(a.tenant.id, SubjectRef(SubjectTypes.SUPPLIER, supplier)).any { it.type == DomainEventTypes.SUPPLIER_DOCUMENT_ADDED },
            "the supplier's own history carries its documents",
        )
    }

    @Test
    fun `saving an expiry day counts as seeing where the document stands, so only the next line is announced`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        suspend fun alerted(id: String) = stored(a, id)!!.alerted
        suspend fun add(offset: Int?) = newDocument(a, supplier, buildMap { put("title", "Doc $offset"); offset?.let { put("expiresOn", a.day(it)) } }).text("id")!!

        assertEquals(0, alerted(add(100)))
        assertEquals(1, alerted(add(45)), "inside the 60-day window")
        assertEquals(2, alerted(add(30)), "thirty days to go is the second line")
        assertEquals(3, alerted(add(15)))
        assertEquals(3, alerted(add(0)))
        assertEquals(4, alerted(add(-1)), "ended: told, however long ago")
        assertEquals(0, alerted(add(null)))

        val id = add(10)
        assertEquals(3, alerted(id))
        a.form("PATCH", "$api/supplier-documents/$id", mapOf("notes" to "só uma nota"))
        assertEquals(3, alerted(id), "an edit that leaves the day alone leaves the alerts alone")
        a.form("PATCH", "$api/supplier-documents/$id", mapOf("expiresOn" to a.day(400)))
        assertEquals(0, alerted(id), "a renewal starts over")
        a.form("PATCH", "$api/supplier-documents/$id", mapOf("expiresOn" to a.day(25)))
        assertEquals(2, alerted(id), "the new day is where it stands now")
    }

    @Test
    fun `the summary adds up each supplier's documents for the suppliers' list`() = dashboardApiTest(mongo) {
        val a = company()
        val first = supplier(a, "Seguros Lda")
        val second = supplier(a, "Elétricas SA")
        val bare = supplier(a, "Sem papéis")
        newDocument(a, first, mapOf("title" to "Acabou", "expiresOn" to a.day(-5)))
        newDocument(a, first, mapOf("title" to "Acaba", "expiresOn" to a.day(20)))
        newDocument(a, first, mapOf("title" to "Acaba mais tarde", "expiresOn" to a.day(200)))
        newDocument(a, first, mapOf("title" to "Nunca"))
        newDocument(a, second, mapOf("title" to "Tudo bem", "expiresOn" to a.day(300)))

        val rows = a.get("$api/supplier-documents/summary").array.map { it.jsonObject }.associateBy { it.str("supplierId") }
        assertEquals(setOf(first, second), rows.keys, "a supplier with no documents has no row")
        assertFalse(bare in rows)
        val one = rows.getValue(first)
        assertEquals(listOf(4, 1, 1, a.day(20)), listOf(one.int("total"), one.int("expired"), one.int("expiring"), one.str("nextExpiry")))
        val two = rows.getValue(second)
        assertEquals(listOf(1, 0, 0, a.day(300)), listOf(two.int("total"), two.int("expired"), two.int("expiring"), two.str("nextExpiry")))
    }

    @Test
    fun `a supplier that has documents is archived instead of deleted until they are gone`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a)
        val id = newDocument(a, supplier, mapOf("title" to "Apólice"), "apolice.pdf" to PDF_BYTES).text("id")!!
        val refused = a.delete("/app/api/crm/suppliers/$supplier")
        assertEquals(HttpStatusCode.Conflict, refused.status, refused.toString())
        assertEquals("in_use", refused.error)
        assertEquals(HttpStatusCode.OK, a.post("/app/api/crm/suppliers/$supplier/archive").status)
        assertEquals(HttpStatusCode.OK, a.post("/app/api/crm/suppliers/$supplier/restore").status)
        assertEquals(HttpStatusCode.OK, a.get("$api/supplier-documents/$id").status, "the document survives the archive")

        assertEquals(HttpStatusCode.OK, a.delete("$api/supplier-documents/$id").status)
        assertEquals(HttpStatusCode.OK, a.delete("/app/api/crm/suppliers/$supplier").status, "with no documents left it can go")
    }

    @Test
    fun `an agent run on a document sees what it is, how long it has, and the supplier to write to`() = dashboardApiTest(mongo) {
        val a = company()
        val supplier = supplier(a, "Seguros Lda")
        val id = newDocument(a, supplier, mapOf("title" to "Apólice RC", "kind" to "INSURANCE", "reference" to "AP-9", "issuer" to "Seguradora Sul", "expiresOn" to a.day(12))).text("id")!!
        val ended = newDocument(a, supplier, mapOf("title" to "Alvará", "expiresOn" to a.day(-4))).text("id")!!

        val tenant = tenants.findById(a.tenant.id)!!
        val builder = AgentContextBuilder(mongo) { Clock.System.now() }
        val run = builder.build(tenant, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id))
        assertTrue(run.exists)
        assertEquals(null, run.clientId, "a supplier's paper has no client")
        val document = run.variables["document"]!!.jsonObject
        assertEquals(
            listOf("Apólice RC", "INSURANCE", "AP-9", "Seguradora Sul", "EXPIRING", "12", "false", "Seguros Lda", "Seguradora"),
            listOf("title", "kind", "reference", "issuer", "status", "daysLeft", "isExpired", "supplierName", "supplierType").map { document.str(it) },
        )
        assertNotNull(document.str("supplierPhone"), "a step can write to the supplier")
        assertEquals(a.day(12), document.str("expiresOn"))
        val late = builder.build(tenant, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, ended)).variables["document"]!!.jsonObject
        assertEquals(listOf("EXPIRED", "-4", "true"), listOf("status", "daysLeft", "isExpired").map { late.str(it) })

        a.delete("$api/supplier-documents/$id")
        assertFalse(builder.build(tenant, SubjectRef(SubjectTypes.SUPPLIER_DOCUMENT, id)).exists, "a deleted document skips the run")
    }
}
