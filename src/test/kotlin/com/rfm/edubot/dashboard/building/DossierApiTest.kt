package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.DossierRepository
import com.rfm.edubot.building.model.DossierItem
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.testing.DashboardApi
import com.rfm.edubot.testing.Reply
import com.rfm.edubot.testing.TestCompany
import com.rfm.edubot.testing.TestMongo
import com.rfm.edubot.testing.dashboardApiTest
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The final dossier over HTTP: the gate and isolation between companies, what a paper refuses and keeps, the usual papers
 * a list starts from, the file (what is accepted, how it is served, that it goes from the disk when replaced, removed or
 * with its project), the counts, and the index PDF and the ZIP.
 */
class DossierApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("building_dossier")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }

        private val PDF_BYTES = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n".toByteArray()
        private fun textOf(bytes: ByteArray): String = Loader.loadPDF(bytes).use { PDFTextStripper().getText(it) }
        private fun pagesOf(bytes: ByteArray): Int = Loader.loadPDF(bytes).use { it.numberOfPages }

        /** The entries of a ZIP, by name. */
        private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
            val out = linkedMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.forEach { out[it.name] = zip.readBytes() } }
            return out
        }
    }

    private val api = BUILDING_API

    private fun dossierOf(projectId: String) = "$api/projects/$projectId/dossier"
    private fun itemAt(id: String) = "$api/dossier/$id"

    private suspend fun DashboardApi.supplier(company: TestCompany, name: String = "Eletricidade Lda"): String =
        company.post("/app/api/crm/suppliers") { put("name", name); put("phone", "+351 91${(1..7).map { (0..9).random() }.joinToString("")}") }
            .also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }.text("id")!!

    /** A paper of the project's dossier, sent as the browser's form is. */
    private suspend fun DashboardApi.paper(company: TestCompany, projectId: String, fields: Map<String, String>, file: Pair<String, ByteArray>? = null): Reply =
        company.form("POST", dossierOf(projectId), fields, file).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private fun Reply.items(): List<JsonObject> = list("items")
    private suspend fun DashboardApi.papers(company: TestCompany, projectId: String): List<JsonObject> = company.get(dossierOf(projectId)).items()
    private fun Reply.counts(): List<Int> = obj["counts"]!!.jsonObject.let { c -> listOf("total", "required", "received", "requiredReceived", "missing").map { c.int(it) } }
    private fun Reply.complete(): Boolean = obj["counts"]!!.jsonObject["complete"]!!.jsonPrimitive.boolean

    private suspend fun stored(company: TestCompany, id: String) = DossierRepository(mongo, company.tenant.id).findById(ObjectId(id))

    // ── Access and input ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `the dossier needs the projects module, another company's records are not found, and bad input is refused`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        assertEquals(HttpStatusCode.Forbidden, off.get(dossierOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.form("POST", dossierOf(missing), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.Forbidden, off.post("${dossierOf(missing)}/usual").status)
        assertEquals(HttpStatusCode.Forbidden, off.form("PATCH", itemAt(missing), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.Forbidden, off.delete(itemAt(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${itemAt(missing)}/file").status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${dossierOf(missing)}/pdf").status)
        assertEquals(HttpStatusCode.Forbidden, off.get("${dossierOf(missing)}/zip").status)

        val a = company()
        val b = company()
        val projectId = project(a).text("id")!!
        val id = paper(a, projectId, mapOf("title" to "Planta final"), "planta.pdf" to PDF_BYTES).text("id")!!
        assertEquals(HttpStatusCode.NotFound, b.get(dossierOf(projectId)).status)
        assertEquals(HttpStatusCode.NotFound, b.form("POST", dossierOf(projectId), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, b.post("${dossierOf(projectId)}/usual").status)
        assertEquals(HttpStatusCode.NotFound, b.form("PATCH", itemAt(id), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, b.delete(itemAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.get("${itemAt(id)}/file").status)
        assertEquals(HttpStatusCode.NotFound, b.get("${dossierOf(projectId)}/pdf").status)
        assertEquals(HttpStatusCode.NotFound, b.get("${dossierOf(projectId)}/zip").status)
        assertEquals(HttpStatusCode.NotFound, a.get(dossierOf(missing)).status, "no such project")
        assertEquals(HttpStatusCode.NotFound, a.form("POST", dossierOf(missing), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, a.get("${dossierOf(missing)}/pdf").status)
        assertEquals(HttpStatusCode.NotFound, a.get("${dossierOf(missing)}/zip").status)
        assertEquals(HttpStatusCode.NotFound, a.form("PATCH", itemAt(missing), mapOf("title" to "x")).status)
        assertEquals(HttpStatusCode.NotFound, a.delete(itemAt(missing)).status)
        assertEquals(1, a.get(dossierOf(projectId)).items().size, "the other company changed nothing")

        fun refused(error: String, detail: String?, reply: Reply) {
            assertEquals(HttpStatusCode.BadRequest, reply.status, reply.toString())
            assertEquals(error, reply.error, reply.toString())
            if (detail != null) assertEquals(detail, reply.detail, reply.toString())
        }
        refused("title_required", "title", a.form("POST", dossierOf(projectId), mapOf("notes" to "sem título")))
        refused("title_required", "title", a.form("POST", dossierOf(projectId), mapOf("title" to "   ")))
        refused("title_too_long", "title", a.form("POST", dossierOf(projectId), mapOf("title" to "x".repeat(161))))
        refused("invalid_category", "category", a.form("POST", dossierOf(projectId), mapOf("title" to "x", "category" to "NOPE")))
        refused("supplier_not_found", "supplierId", a.form("POST", dossierOf(projectId), mapOf("title" to "x", "supplierId" to ObjectId().toHexString())))
        refused("supplier_not_found", "supplierId", a.form("POST", dossierOf(projectId), mapOf("title" to "x", "supplierId" to "not-an-id")))
        refused("invalid_date", "receivedOn", a.form("POST", dossierOf(projectId), mapOf("title" to "x", "receivedOn" to "ontem")))
        refused("notes_too_long", null, a.form("POST", dossierOf(projectId), mapOf("title" to "x", "notes" to "x".repeat(1001))))
        refused("title_required", "title", a.form("PATCH", itemAt(id), mapOf("title" to "")))
        assertEquals(1, a.get(dossierOf(projectId)).items().size, "a refused paper is not stored")
        // A supplier of another company is not one of this company's.
        val foreign = supplier(b)
        refused("supplier_not_found", "supplierId", a.form("POST", dossierOf(projectId), mapOf("title" to "x", "supplierId" to foreign)))
    }

    // ── The papers ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a paper is added, edited keeping what the edit omits, counted and deleted`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val electrician = supplier(a)
        assertEquals(listOf(0, 0, 0, 0, 0), a.get(dossierOf(projectId)).counts())
        assertFalse(a.get(dossierOf(projectId)).complete(), "an empty dossier is not complete")

        val cert = paper(a, projectId, mapOf("title" to "  Certificado de instalação elétrica  ", "category" to "CERTIFICATES", "supplierId" to electrician, "notes" to "Original em papel"))
        val certId = cert.text("id")!!
        assertEquals(listOf("Certificado de instalação elétrica", "CERTIFICATES", "true", electrician, "Eletricidade Lda", "false", "false"),
            listOf("title", "category", "required", "supplierId", "supplierName", "received", "hasFile").map { cert.obj.str(it) })
        assertNull(cert.text("receivedOn"))
        val plan = paper(a, projectId, mapOf("title" to "Planta do piso 0", "category" to "AS_BUILT", "receivedOn" to a.day(-3))).text("id")!!
        val photos = paper(a, projectId, mapOf("title" to "Fotografias finais", "category" to "PHOTOS", "required" to "false")).text("id")!!
        paper(a, projectId, mapOf("title" to "Sem categoria")) // Other

        // Listed by kind in the dossier's order, then as they were made; counted by what is required.
        val list = a.get(dossierOf(projectId))
        assertEquals(listOf("Planta do piso 0", "Certificado de instalação elétrica", "Fotografias finais", "Sem categoria"), list.items().map { it.str("title") })
        assertEquals(listOf(4, 3, 1, 1, 2), list.counts(), "four papers, three required, one received (the plan), so two required are missing")
        assertFalse(list.complete())

        // An edit keeps what it omits, changes what it carries and clears what it empties.
        val kept = a.form("PATCH", itemAt(certId), mapOf("notes" to "Entregue ao cliente"))
        assertEquals(HttpStatusCode.OK, kept.status, kept.toString())
        assertEquals(listOf("Certificado de instalação elétrica", "CERTIFICATES", electrician, "Entregue ao cliente"), listOf("title", "category", "supplierId", "notes").map { kept.obj.str(it) })
        val received = a.form("PATCH", itemAt(certId), mapOf("receivedOn" to a.day(), "supplierId" to "", "notes" to "", "category" to "TESTS", "title" to "Ensaio da instalação elétrica"))
        assertEquals(listOf("TESTS", "Ensaio da instalação elétrica", a.day(), "true"), listOf("category", "title", "receivedOn", "received").map { received.obj.str(it) })
        assertEquals(listOf(null, null, null), listOf("supplierId", "supplierName", "notes").map { received.obj.str(it) })
        val cleared = a.form("PATCH", itemAt(certId), mapOf("receivedOn" to ""))
        assertEquals(listOf(null, "false"), listOf("receivedOn", "received").map { cleared.obj.str(it) })
        a.form("PATCH", itemAt(certId), mapOf("receivedOn" to a.day(-1)))
        a.form("PATCH", itemAt(photos), mapOf("required" to "true"))

        // Complete once every required paper is received, and an optional one that is missing doesn't count.
        assertEquals(listOf(4, 4, 2, 2, 2), a.get(dossierOf(projectId)).counts())
        val stillMissing = papers(a, projectId).filter { it.str("received") == "false" }.map { it.str("title") }
        assertEquals(listOf("Fotografias finais", "Sem categoria"), stillMissing)
        a.form("PATCH", itemAt(photos), mapOf("receivedOn" to a.day()))
        a.form("PATCH", "$api/dossier/${papers(a, projectId).single { it.str("title") == "Sem categoria" }.str("id")}", mapOf("required" to "false"))
        val done = a.get(dossierOf(projectId))
        assertEquals(listOf(4, 3, 3, 3, 0), done.counts())
        assertTrue(done.complete(), "everything required is in")

        // A paper goes.
        assertEquals(HttpStatusCode.OK, a.delete(itemAt(plan)).status)
        assertEquals(HttpStatusCode.NotFound, a.delete(itemAt(plan)).status)
        assertEquals(3, a.get(dossierOf(projectId)).items().size)
        assertNull(stored(a, plan))
    }


    // ── The usual papers ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `the usual papers are added once each, only those the list lacks, and the list is capped`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val first = a.post("${dossierOf(projectId)}/usual")
        assertEquals(HttpStatusCode.OK, first.status, first.toString())
        assertEquals(8, first.int("added"))
        val usual = first.obj["dossier"]!!.jsonObject
        assertEquals(8, (usual["items"] as JsonArray).size)
        assertEquals(listOf(8, 8, 0, 0, 8), listOf("total", "required", "received", "requiredReceived", "missing").map { usual["counts"]!!.jsonObject.int(it) }, "all required and none received")
        val titles = usual.list("items").map { it.str("title")!! }
        assertEquals(8, titles.toSet().size)
        assertEquals(setOf("AS_BUILT", "TESTS", "CERTIFICATES", "DATASHEETS", "DECLARATIONS", "MANUALS", "WARRANTIES", "PHOTOS"), usual.list("items").map { it.str("category")!! }.toSet(), "one for each kind but Other")
        assertTrue("Telas finais" in titles && "Manuais e instruções de manutenção" in titles, "the company's language is Portuguese: $titles")

        // Again: nothing to add. A paper the team has renamed in capitals still counts as there.
        assertEquals(0, a.post("${dossierOf(projectId)}/usual").int("added"))
        val manuals = usual.list("items").single { it.str("category") == "MANUALS" }
        a.form("PATCH", itemAt(manuals.str("id")!!), mapOf("title" to manuals.str("title")!!.uppercase()))
        assertEquals(0, a.post("${dossierOf(projectId)}/usual").int("added"), "same title, other case")

        // A deleted one comes back; a paper made by hand with a usual title is not added twice.
        val tests = usual.list("items").single { it.str("category") == "TESTS" }
        assertEquals(HttpStatusCode.OK, a.delete(itemAt(tests.str("id")!!)).status)
        assertEquals(1, a.post("${dossierOf(projectId)}/usual").int("added"))
        val other = project(a).text("id")!!
        paper(a, other, mapOf("title" to titles.first().lowercase(), "category" to "OTHER"))
        assertEquals(7, a.post("${dossierOf(other)}/usual").int("added"))
        assertEquals(HttpStatusCode.NotFound, a.post("${dossierOf(ObjectId().toHexString())}/usual").status)

        // The list holds a limited number of papers: the usual ones stop where it stops, and so does a new one.
        val full = project(a).text("id")!!
        val repository = DossierRepository(mongo, a.tenant.id)
        val now = Clock.System.now()
        repeat(300) { n ->
            repository.insert(DossierItem(tenantId = a.tenant.id, projectId = ObjectId(full), title = "Papel $n", createdBy = "x", createdAt = now, updatedAt = now))
        }
        assertEquals(0, a.post("${dossierOf(full)}/usual").int("added"))
        val over = a.form("POST", dossierOf(full), mapOf("title" to "Mais um"))
        assertEquals(HttpStatusCode.Conflict, over.status, over.toString())
        assertEquals("too_many_items", over.error)
    }

    // ── The file ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a file is checked by its first bytes, served as what it is, and goes from the disk when replaced, removed or deleted`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val created = paper(a, projectId, mapOf("title" to "Telas finais", "category" to "AS_BUILT"), "../../etc/Telas finais 2026.pdf" to PDF_BYTES)
        val id = created.text("id")!!
        assertEquals(
            listOf("true", "Telas finais 2026.pdf", "application/pdf", PDF_BYTES.size.toString(), "true", a.day()),
            listOf("hasFile", "fileName", "fileType", "fileBytes", "received", "receivedOn").map { created.obj.str(it) },
            "a file that is here has been received, today unless the team said another day",
        )
        val dated = paper(a, projectId, mapOf("title" to "Garantia", "receivedOn" to a.day(-5)), "garantia.png" to PNG_BYTES)
        assertEquals(listOf("image/png", a.day(-5)), listOf("fileType", "receivedOn").map { dated.obj.str(it) }, "the day the team gave is kept")

        val served = a.download("${itemAt(id)}/file")
        assertEquals(HttpStatusCode.OK, served.status)
        assertContentEquals(PDF_BYTES, served.bytes)
        assertEquals(ContentType.Application.Pdf, served.contentType?.withoutParameters())
        assertEquals("nosniff", served.headers["X-Content-Type-Options"])
        assertEquals("private, no-store", served.headers[HttpHeaders.CacheControl])
        assertTrue(served.headers[HttpHeaders.ContentDisposition].orEmpty().let { it.contains("inline") && it.contains("Telas") }, served.headers[HttpHeaders.ContentDisposition])

        val first = File(stored(a, id)!!.file!!.path)
        assertTrue(first.isFile, "the file is on the volume")

        // A picture replaces it: the type is what the bytes say, whatever the name claims; what the form omits stays.
        val replaced = a.form("PATCH", itemAt(id), file = "scan.pdf" to JPEG_BYTES)
        assertEquals(HttpStatusCode.OK, replaced.status, replaced.toString())
        assertEquals(listOf("image/jpeg", "scan.pdf", "Telas finais", "AS_BUILT", a.day()), listOf("fileType", "fileName", "title", "category", "receivedOn").map { replaced.obj.str(it) })
        assertFalse(first.exists(), "the old file went with the replacement")
        val second = File(stored(a, id)!!.file!!.path)
        assertTrue(second.isFile)
        assertContentEquals(JPEG_BYTES, a.download("${itemAt(id)}/file").bytes)

        // A refused replacement leaves the file it had.
        assertEquals(HttpStatusCode.UnsupportedMediaType, a.form("PATCH", itemAt(id), file = "mau.pdf" to "texto".toByteArray()).status)
        assertTrue(second.isFile)
        assertEquals("scan.pdf", papers(a, projectId).single { it.str("id") == id }.str("fileName"))

        // A paper that keeps its file has a day: clearing it in an edit sets today, because the paper is here.
        a.form("PATCH", itemAt(id), mapOf("receivedOn" to a.day(-2)))
        val kept = a.form("PATCH", itemAt(id), mapOf("receivedOn" to ""))
        assertEquals(listOf("true", "true", a.day()), listOf("hasFile", "received", "receivedOn").map { kept.obj.str(it) })

        // Taking the file away keeps the paper, and the day it was received.
        val removed = a.form("PATCH", itemAt(id), mapOf("removeFile" to "true"))
        assertEquals(listOf("false", null, "true"), listOf("hasFile", "fileName", "received").map { removed.obj.str(it) })
        assertFalse(second.exists())
        assertEquals(HttpStatusCode.NotFound, a.get("${itemAt(id)}/file").status)

        // Deleting a paper takes its file too.
        val datedPath = File(stored(a, dated.text("id")!!)!!.file!!.path)
        assertTrue(datedPath.isFile)
        assertEquals(HttpStatusCode.OK, a.delete(itemAt(dated.text("id")!!)).status)
        assertFalse(datedPath.exists())
        assertEquals(HttpStatusCode.NotFound, a.get("${itemAt(dated.text("id")!!)}/file").status)
    }

    @Test
    fun `a file that is too large, or neither a PDF nor a picture, is refused and nothing is stored`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val text = a.form("POST", dossierOf(projectId), mapOf("title" to "Nota"), "nota.pdf" to "isto não é um PDF".toByteArray())
        assertEquals(HttpStatusCode.UnsupportedMediaType, text.status, "a name that says .pdf doesn't make it one")
        assertEquals("file_type", text.error)
        val script = a.form("POST", dossierOf(projectId), mapOf("title" to "Script"), "x.png" to "<script>alert(1)</script>".toByteArray())
        assertEquals(HttpStatusCode.UnsupportedMediaType, script.status)
        val huge = a.form("POST", dossierOf(projectId), mapOf("title" to "Enorme"), "grande.pdf" to PDF_BYTES + ByteArray(8 * 1024 * 1024) { 1 })
        assertEquals(HttpStatusCode.PayloadTooLarge, huge.status)
        assertEquals("file_too_large", huge.error)
        assertEquals(0, papers(a, projectId).size, "nothing was stored")

        // A paper with a refused field and a good file stores neither the paper nor the file.
        val folder = File(File(stored(a, paper(a, projectId, mapOf("title" to "Boa"), "boa.pdf" to PDF_BYTES).text("id")!!)!!.file!!.path).parent)
        val before = folder.list()!!.size
        assertEquals(HttpStatusCode.BadRequest, a.form("POST", dossierOf(projectId), mapOf("title" to "", "category" to "TESTS"), "outra.pdf" to PDF_BYTES).status)
        assertEquals(before, folder.list()!!.size, "no file is kept for a paper that was refused")
    }

    @Test
    fun `deleting the project takes the papers and their files with it`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val ids = listOf("a.pdf" to PDF_BYTES, "b.jpg" to JPEG_BYTES).map { (name, bytes) -> paper(a, projectId, mapOf("title" to name), name to bytes).text("id")!! }
        paper(a, projectId, mapOf("title" to "Sem ficheiro"))
        val files = ids.map { File(stored(a, it)!!.file!!.path) }
        assertTrue(files.all { it.isFile })

        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$projectId").status)
        assertTrue(files.none { it.exists() }, "the files are gone")
        assertEquals(emptyList(), DossierRepository(mongo, a.tenant.id).forProject(ObjectId(projectId)), "and so are the papers")
        assertEquals(HttpStatusCode.NotFound, a.get(dossierOf(projectId)).status)
    }

    // ── The exports ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the index PDF lists each paper with who gives it and where it stands, and the ZIP holds the index and every file by kind`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a) { put("address", "Rua das Flores 1") }.text("id")!!
        val projectNumber = a.get("$api/projects/$projectId").text("number")!!
        val electrician = supplier(a)
        paper(a, projectId, mapOf("title" to "Planta do piso 0", "category" to "AS_BUILT"), "p0.pdf" to PDF_BYTES)
        paper(a, projectId, mapOf("title" to "Planta do piso 1", "category" to "AS_BUILT"), "p1.jpg" to JPEG_BYTES)
        paper(a, projectId, mapOf("title" to "Certificado elétrico", "category" to "CERTIFICATES", "supplierId" to electrician))
        paper(a, projectId, mapOf("title" to "Fotografias finais", "category" to "PHOTOS", "required" to "false"))
        paper(a, projectId, mapOf("title" to "Manual: caldeira / bomba", "category" to "MANUALS", "receivedOn" to a.day(-2)))

        val pdf = a.download("${dossierOf(projectId)}/pdf")
        assertEquals(HttpStatusCode.OK, pdf.status)
        assertEquals(ContentType.Application.Pdf, pdf.contentType?.withoutParameters())
        assertEquals("%PDF-", String(pdf.bytes.copyOfRange(0, 5)))
        assertTrue(pdf.headers[HttpHeaders.ContentDisposition]!!.contains("dossier-$projectNumber"), pdf.headers[HttpHeaders.ContentDisposition])
        val text = textOf(pdf.bytes)
        for (shown in listOf(
            "Dossier final", projectNumber, "Rua das Flores 1", "TELAS FINAIS", "CERTIFICADOS", "FOTOGRAFIAS", "MANUAIS", "Planta do piso 0", "Planta do piso 1", "Certificado elétrico",
            "Eletricidade Lda", "Em falta", "Opcional, não recebido", "Recebido em", "p0.pdf", "p1.jpg",
            "Documentos exigidos: 4",
        )) assertTrue(text.contains(shown), "the index shows $shown: $text")

        val zip = a.download("${dossierOf(projectId)}/zip")
        assertEquals(HttpStatusCode.OK, zip.status)
        assertEquals(ContentType.Application.Zip, zip.contentType?.withoutParameters())
        assertTrue(zip.headers[HttpHeaders.ContentDisposition]!!.let { it.contains("attachment") && it.contains("dossier-$projectNumber.zip") }, zip.headers[HttpHeaders.ContentDisposition])
        val entries = unzip(zip.bytes)
        assertEquals(listOf("00-index.pdf", "01-Telas finais/01-Planta do piso 0.pdf", "01-Telas finais/02-Planta do piso 1.jpg"), entries.keys.toList(), "the index first, then each file in a folder for its kind; papers with no file are in the index only")
        assertEquals("%PDF-", String(entries.getValue("00-index.pdf").copyOfRange(0, 5)))
        assertContentEquals(PDF_BYTES, entries.getValue("01-Telas finais/01-Planta do piso 0.pdf"))
        assertContentEquals(JPEG_BYTES, entries.getValue("01-Telas finais/02-Planta do piso 1.jpg"))
        assertTrue(textOf(entries.getValue("00-index.pdf")).contains("Planta do piso 1"), "the index in the ZIP is the same one")
    }

    @Test
    fun `an empty dossier still exports, and a long one runs over several pages without losing a paper`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val empty = a.download("${dossierOf(projectId)}/pdf")
        assertEquals(HttpStatusCode.OK, empty.status)
        assertTrue(textOf(empty.bytes).contains("O dossier ainda não tem documentos."), textOf(empty.bytes))
        val emptyZip = unzip(a.download("${dossierOf(projectId)}/zip").bytes)
        assertEquals(listOf("00-index.pdf"), emptyZip.keys.toList())

        val categories = listOf("AS_BUILT", "TESTS", "CERTIFICATES", "DATASHEETS", "MANUALS", "WARRANTIES", "PHOTOS", "OTHER")
        repeat(64) { n ->
            paper(a, projectId, mapOf("title" to "Documento ${n + 1} ${"com um nome bastante comprido ".repeat(if (n % 9 == 0) 4 else 1)}".trim(), "category" to categories[n % categories.size], "required" to (n % 3 != 0).toString()))
        }
        val long = a.download("${dossierOf(projectId)}/pdf")
        assertTrue(pagesOf(long.bytes) >= 2, "sixty-four papers don't fit a page: ${pagesOf(long.bytes)}")
        val text = textOf(long.bytes)
        for (n in listOf(1, 2, 31, 63, 64)) assertTrue(text.contains("Documento $n "), "paper $n is in the index")
        assertTrue(text.contains("Em falta"))
        assertEquals(listOf("00-index.pdf"), unzip(a.download("${dossierOf(projectId)}/zip").bytes).keys.toList(), "none of them has a file")
        assertEquals(64, papers(a, projectId).size)
    }
}
