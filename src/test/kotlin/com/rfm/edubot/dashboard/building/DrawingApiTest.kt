package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.DrawingRepository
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A project's drawings over HTTP: the gate and isolation between companies, which files are taken (told by their first
 * bytes), the revisions (labels, the current one, taking one away), how a file is served, and that files leave the disk
 * with their revision, their drawing and their project.
 */
class DrawingApiTest {

    companion object {
        private lateinit var mongo: MongoModule

        @BeforeAll
        @JvmStatic
        fun setUp() {
            mongo = TestMongo.module("building_drawings")
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            mongo.shutdown()
        }

        private val PDF = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n".toByteArray()
        private val DXF = "999\nmade by hand\n  0\nSECTION\n  2\nENTITIES\n  0\nLINE\n  8\n0\n 10\n0\n 20\n0\n 30\n0\n 11\n10\n 21\n5\n 31\n2\n  0\nENDSEC\n  0\nEOF\n".toByteArray()
        private val IFC = "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');\nFILE_NAME('casa.ifc','2026-12-19T10:00:00',(''),(''),'','','');\nFILE_SCHEMA(('IFC4'));\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;\n".toByteArray()
        private val STEP_PART = "ISO-10303-21;\nHEADER;\nFILE_SCHEMA(('AUTOMOTIVE_DESIGN'));\nENDSEC;\n".toByteArray()
        private val DWG = "AC1032".toByteArray() + ByteArray(200) { 1 }
        private val BINARY_DXF = "AutoCAD Binary DXF\r\n".toByteArray() + byteArrayOf(0x1A, 0) + ByteArray(100)
    }

    private val api = BUILDING_API

    private fun drawingsOf(projectId: String) = "$api/projects/$projectId/drawings"
    private fun drawingAt(id: String) = "$api/drawings/$id"
    private fun fileOf(id: String, revisionId: String) = "${drawingAt(id)}/revisions/$revisionId/file"

    private suspend fun DashboardApi.drawing(company: TestCompany, projectId: String, file: Pair<String, ByteArray>, fields: Map<String, String> = emptyMap()): Reply =
        company.form("POST", drawingsOf(projectId), fields, file).also { assertEquals(HttpStatusCode.Created, it.status, it.toString()) }

    private suspend fun DashboardApi.revision(company: TestCompany, id: String, file: Pair<String, ByteArray>, fields: Map<String, String> = emptyMap()): Reply =
        company.form("POST", "${drawingAt(id)}/revisions", fields, file)

    private fun Reply.revisions(): List<JsonObject> = obj["revisions"]!!.jsonArray.map { it.jsonObject }
    private fun Reply.current(): JsonObject = obj["current"]!!.jsonObject
    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content

    private suspend fun filesOf(company: TestCompany, id: String): List<File> =
        DrawingRepository(mongo, company.tenant.id).findById(ObjectId(id))!!.revisions.map { File(it.file.path) }

    @Test
    fun `drawings need the projects module, another company's are not found, and bad input is refused`() = dashboardApiTest(mongo) {
        val missing = ObjectId().toHexString()
        val off = company(listOf(DashboardModules.CLIENTS, DashboardModules.QUOTES))
        assertEquals(HttpStatusCode.Forbidden, off.get(drawingsOf(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.form("POST", drawingsOf(missing), emptyMap(), "a.pdf" to PDF).status)
        assertEquals(HttpStatusCode.Forbidden, off.patch(drawingAt(missing)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.Forbidden, off.delete(drawingAt(missing)).status)
        assertEquals(HttpStatusCode.Forbidden, off.form("POST", "${drawingAt(missing)}/revisions", emptyMap(), "a.pdf" to PDF).status)
        assertEquals(HttpStatusCode.Forbidden, off.delete("${drawingAt(missing)}/revisions/$missing").status)
        assertEquals(HttpStatusCode.Forbidden, off.get(fileOf(missing, missing)).status)

        val a = company()
        val b = company()
        val projectId = project(a).text("id")!!
        val made = drawing(a, projectId, "planta.pdf" to PDF)
        val id = made.text("id")!!
        val revisionId = made.current().str("id")
        assertEquals(HttpStatusCode.NotFound, b.get(drawingsOf(projectId)).status)
        assertEquals(HttpStatusCode.NotFound, b.form("POST", drawingsOf(projectId), emptyMap(), "a.pdf" to PDF).status)
        assertEquals(HttpStatusCode.NotFound, b.patch(drawingAt(id)) { put("title", "x") }.status)
        assertEquals(HttpStatusCode.NotFound, b.delete(drawingAt(id)).status)
        assertEquals(HttpStatusCode.NotFound, b.form("POST", "${drawingAt(id)}/revisions", emptyMap(), "a.pdf" to PDF).status)
        assertEquals(HttpStatusCode.NotFound, b.delete("${drawingAt(id)}/revisions/$revisionId").status)
        assertEquals(HttpStatusCode.NotFound, b.get(fileOf(id, revisionId)).status)
        assertEquals(HttpStatusCode.NotFound, a.get(drawingsOf(missing)).status, "no such project")
        assertEquals(HttpStatusCode.NotFound, a.form("POST", drawingsOf(missing), emptyMap(), "a.pdf" to PDF).status)
        assertEquals(HttpStatusCode.NotFound, a.get(fileOf(id, missing)).status, "no such revision")
        assertEquals(1, a.get(drawingsOf(projectId)).list("items").size, "the other company changed nothing")

        fun refused(status: HttpStatusCode, error: String, reply: Reply) {
            assertEquals(status, reply.status, reply.toString())
            assertEquals(error, reply.error, reply.toString())
        }
        refused(HttpStatusCode.BadRequest, "file_required", a.form("POST", drawingsOf(projectId), mapOf("title" to "Sem ficheiro")))
        refused(HttpStatusCode.UnsupportedMediaType, "file_type", a.form("POST", drawingsOf(projectId), emptyMap(), "notas.txt" to "só texto".toByteArray()))
        refused(HttpStatusCode.UnsupportedMediaType, "file_type", a.form("POST", drawingsOf(projectId), emptyMap(), "peca.step" to STEP_PART))
        refused(HttpStatusCode.UnsupportedMediaType, "file_type", a.form("POST", drawingsOf(projectId), emptyMap(), "binario.dxf" to BINARY_DXF))
        refused(HttpStatusCode.BadRequest, "title_too_long", a.form("POST", drawingsOf(projectId), mapOf("title" to "x".repeat(161)), "a.pdf" to PDF))
        refused(HttpStatusCode.BadRequest, "code_too_long", a.form("POST", drawingsOf(projectId), mapOf("code" to "x".repeat(41)), "a.pdf" to PDF))
        refused(HttpStatusCode.BadRequest, "invalid_discipline", a.form("POST", drawingsOf(projectId), mapOf("discipline" to "MAGIC"), "a.pdf" to PDF))
        refused(HttpStatusCode.BadRequest, "label_too_long", a.form("POST", drawingsOf(projectId), mapOf("label" to "x".repeat(21)), "a.pdf" to PDF))
        refused(HttpStatusCode.BadRequest, "title_required", a.patch(drawingAt(id)) { put("title", "  ") })
        assertEquals(1, a.get(drawingsOf(projectId)).list("items").size, "a refused drawing is not stored")
        val incoming = File(filesOf(a, id).single().parentFile.parentFile.parentFile, "incoming")
        assertTrue(incoming.listFiles().orEmpty().isEmpty(), "nothing refused stays on disk: ${incoming.listFiles()?.toList()}")
    }

    @Test
    fun `each kind of drawing is told by its bytes, takes its title from the file, and is served as it was sent`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val sent = listOf(
            "Planta_piso_0.pdf" to PDF, "Implantacao.png" to PNG_BYTES, "foto-alçado.jpg" to JPEG_BYTES,
            "levantamento.dxf" to DXF, "estrutura.dwg" to DWG, "modelo.ifc" to IFC,
        )
        val formats = sent.map { file -> drawing(a, projectId, file).current().str("format") }
        assertEquals(listOf("PDF", "PNG", "JPEG", "DXF", "DWG", "IFC"), formats)

        val listed = a.get(drawingsOf(projectId))
        assertEquals(100L * 1024 * 1024, listed.obj["maxBytes"]!!.jsonPrimitive.long)
        val byFormat = listed.list("items").associateBy { it["current"]!!.jsonObject.str("format") }
        assertEquals("Planta piso 0", byFormat["PDF"]!!.str("title"), "the file's name without its extension")
        assertEquals("0", byFormat["PDF"]!!["current"]!!.jsonObject.str("label"), "a first revision is 0 unless typed")

        val pdf = byFormat["PDF"]!!
        val served = a.download(fileOf(pdf.str("id"), pdf["current"]!!.jsonObject.str("id")))
        assertEquals(HttpStatusCode.OK, served.status)
        assertContentEquals(PDF, served.bytes)
        assertEquals(ContentType.Application.Pdf, served.contentType?.withoutParameters())
        assertEquals("nosniff", served.headers["X-Content-Type-Options"])
        assertTrue(served.headers[HttpHeaders.ContentDisposition].orEmpty().startsWith("inline"), served.headers[HttpHeaders.ContentDisposition])

        val ifc = byFormat["IFC"]!!
        val model = a.download(fileOf(ifc.str("id"), ifc["current"]!!.jsonObject.str("id")))
        assertContentEquals(IFC, model.bytes)
        assertEquals(ContentType.Application.OctetStream, model.contentType?.withoutParameters(), "a model is never something the browser opens")
        assertTrue(model.headers[HttpHeaders.ContentDisposition].orEmpty().let { it.startsWith("attachment") && it.contains("modelo.ifc") })

        val edited = a.patch(drawingAt(pdf.str("id"))) { put("code", "A-101"); put("title", "Planta do piso 0"); put("discipline", "architecture"); put("notes", "Escala 1:100") }
        assertEquals(HttpStatusCode.OK, edited.status, edited.toString())
        assertEquals(listOf("A-101", "Planta do piso 0", "ARCHITECTURE", "Escala 1:100"), listOf("code", "title", "discipline", "notes").map { edited.text(it) })
        assertEquals(null, a.patch(drawingAt(pdf.str("id"))) { put("code", "") }.text("code"), "a blank number clears it")
    }

    @Test
    fun `revisions follow one another, the last one stands, and a file leaves the disk with what it belongs to`() = dashboardApiTest(mongo) {
        val a = company()
        val projectId = project(a).text("id")!!
        val id = drawing(a, projectId, "planta.pdf" to PDF, mapOf("label" to "A", "note" to "Para licenciamento")).text("id")!!

        val second = revision(a, id, "planta-b.pdf" to PDF + "B".toByteArray())
        assertEquals(HttpStatusCode.Created, second.status, second.toString())
        assertEquals("B", second.current().str("label"), "the letter after A")
        assertEquals(listOf("B", "A"), second.revisions().map { it.str("label") }, "newest first")
        assertEquals("Para licenciamento", second.revisions().last().str("note"))

        val typed = revision(a, id, "planta-c.dxf" to DXF, mapOf("label" to "C1", "note" to "Passou a DXF"))
        assertEquals(HttpStatusCode.Created, typed.status, typed.toString())
        assertEquals("DXF", typed.current().str("format"), "a revision may come in another format")
        val after = revision(a, id, "planta-c2.pdf" to PDF)
        assertEquals("C2", after.current().str("label"))

        val again = revision(a, id, "x.pdf" to PDF, mapOf("label" to "b"))
        assertEquals(HttpStatusCode.Conflict, again.status, again.toString())
        assertEquals("revision_exists", again.error)
        assertEquals(HttpStatusCode.UnsupportedMediaType, revision(a, id, "x.txt" to "texto".toByteArray()).status)

        // The revision sent by mistake goes, with its file; the one before it stands again.
        val files = filesOf(a, id)
        assertEquals(4, files.size)
        assertTrue(files.all { it.exists() })
        val mistake = after.current().str("id")
        val undone = a.delete("${drawingAt(id)}/revisions/$mistake")
        assertEquals(HttpStatusCode.OK, undone.status, undone.toString())
        assertEquals("C1", undone.current().str("label"))
        assertFalse(files.last().exists(), "the file went with its revision")
        assertEquals(HttpStatusCode.NotFound, a.get(fileOf(id, mistake)).status)

        // A drawing keeps one revision at least; deleting the drawing takes them all.
        val single = drawing(a, projectId, "corte.pdf" to PDF)
        val last = a.delete("${drawingAt(single.text("id")!!)}/revisions/${single.current().str("id")}")
        assertEquals(HttpStatusCode.Conflict, last.status)
        assertEquals("last_revision", last.error)
        val remaining = filesOf(a, id)
        assertEquals(HttpStatusCode.OK, a.delete(drawingAt(id)).status)
        assertTrue(remaining.none { it.exists() }, "every revision's file is gone")
        assertEquals(HttpStatusCode.NotFound, a.delete(drawingAt(id)).status)

        // Deleting the project takes its drawings and their files.
        val left = filesOf(a, single.text("id")!!)
        assertEquals(HttpStatusCode.OK, a.delete("$api/projects/$projectId").status)
        assertTrue(left.none { it.exists() })
        assertEquals(0, DrawingRepository(mongo, a.tenant.id).forProject(ObjectId(projectId)).size)
    }

    @Test
    fun `the viewer's libraries are served once and then revalidated`() = dashboardApiTest(mongo) {
        val plain = publicDownload("/app/vendor/three.js")
        assertEquals(HttpStatusCode.OK, plain.status)
        assertEquals(ContentType.Application.JavaScript, plain.contentType?.withoutParameters())
        val etag = plain.headers[HttpHeaders.ETag]!!
        val zipped = publicDownload("/app/vendor/three.js", mapOf(HttpHeaders.AcceptEncoding to "gzip"))
        assertEquals("gzip", zipped.headers[HttpHeaders.ContentEncoding])
        assertTrue(zipped.bytes.size < plain.bytes.size)
        assertEquals(HttpStatusCode.NotModified, publicDownload("/app/vendor/three.js", mapOf(HttpHeaders.IfNoneMatch to etag)).status)
        assertEquals("application/wasm", publicDownload("/app/vendor/web-ifc.wasm").contentType?.toString())
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/vendor/THIRD-PARTY-NOTICES.txt").status, "only the files the viewer loads")
        assertEquals(HttpStatusCode.NotFound, publicDownload("/app/vendor/missing.js").status)
    }
}
