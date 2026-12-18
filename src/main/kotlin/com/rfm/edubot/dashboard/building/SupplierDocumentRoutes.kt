package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.DocumentFileType
import com.rfm.edubot.building.SupplierDocumentDraft
import com.rfm.edubot.building.SupplierDocumentService
import com.rfm.edubot.building.SupplierDocumentStore
import com.rfm.edubot.building.api.dtos
import com.rfm.edubot.building.api.supplierDocumentDtos
import com.rfm.edubot.building.api.supplierDocumentList
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.ErrorBody
import com.rfm.edubot.http.idParam
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray

/**
 * `/building/suppliers/{id}/documents` and `/building/supplier-documents/{id}`: the papers suppliers gave the company
 * (insurances, licences, certificates) with the day each ends, and the file behind each. The company has them under a
 * supplier's record, so they need the suppliers and the projects modules (the construction suite's purchasing).
 * `/building/supplier-documents/summary` is what the suppliers' list shows beside each supplier.
 */
internal object SupplierDocumentRoutes : DashboardFeature(DashboardModules.SUPPLIERS, DashboardModules.PROJECTS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/suppliers/{id}/documents") {
                val b = deps.building(call)
                val supplier = b.records.suppliers.findById(call.idParam("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.supplierDocumentList(supplier.id, b.stamp.today))
            }
            post("/suppliers/{id}/documents") {
                val b = deps.building(call)
                val supplier = b.records.suppliers.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                val form = call.receiveDocumentForm() ?: return@post
                call.respondOutcome(b.supplierDocuments.add(supplier.id, form.draft, form.upload, b.tenant.slug, b.stamp), HttpStatusCode.Created) {
                    b.records.supplierDocumentDtos(listOf(it), b.stamp.today).single()
                }
            }
            get("/supplier-documents/summary") {
                val b = deps.building(call)
                call.respond(b.supplierDocuments.summaries(b.stamp.today).dtos())
            }
            get("/supplier-documents/{documentId}") {
                val b = deps.building(call)
                val document = b.records.supplierDocuments.findById(call.idParam("documentId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.supplierDocumentDtos(listOf(document), b.stamp.today).single())
            }
            patch("/supplier-documents/{documentId}") {
                val b = deps.building(call)
                val id = call.idParam("documentId")
                val form = call.receiveDocumentForm() ?: return@patch
                call.respondOutcome(b.supplierDocuments.update(id, form.draft, form.upload, form.removeFile, b.tenant.slug, b.stamp)) {
                    b.records.supplierDocumentDtos(listOf(it), b.stamp.today).single()
                }
            }
            delete("/supplier-documents/{documentId}") {
                val b = deps.building(call)
                b.supplierDocuments.delete(call.idParam("documentId")) ?: return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }
            get("/supplier-documents/{documentId}/file") {
                val b = deps.building(call)
                val file = b.records.supplierDocuments.findById(call.idParam("documentId"))?.file ?: return@get call.respond(HttpStatusCode.NotFound)
                val bytes = b.supplierDocuments.bytes(file) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Inline.withParameter(ContentDisposition.Parameters.FileName, file.name).toString())
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                // The type came from the file's first bytes when it was uploaded; the browser must not guess another.
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respondBytes(bytes, ContentType.parse(file.contentType))
            }
        }
    }
}

/** What a document's form sends: the fields, the file when there is one and `removeFile` when it was taken away. */
internal class DocumentForm(val draft: SupplierDocumentDraft, val upload: SupplierDocumentService.Upload?, val removeFile: Boolean)

/**
 * The document the browser sends as a multipart form: its fields, and the `file` part (a PDF, a JPEG or a PNG of at most
 * [SupplierDocumentStore.MAX_BYTES]). Null after answering why not: too large (413) or not one of those (415). The type is
 * read from the first bytes; the name and type the browser gives are not trusted.
 */
internal suspend fun ApplicationCall.receiveDocumentForm(): DocumentForm? {
    var bytes: ByteArray? = null
    var name: String? = null
    var tooLarge = false
    val fields = mutableMapOf<String, String>()
    receiveMultipart().forEachPart { part ->
        when (part) {
            is PartData.FileItem -> if (part.name == "file") {
                name = part.originalFileName
                val read = part.provider().readRemaining(SupplierDocumentStore.MAX_BYTES + 1L).readByteArray()
                if (read.size > SupplierDocumentStore.MAX_BYTES) tooLarge = true else bytes = read
            }
            is PartData.FormItem -> fields[part.name.orEmpty()] = part.value
            else -> Unit
        }
        part.dispose()
    }
    if (tooLarge) {
        respond(HttpStatusCode.PayloadTooLarge, ErrorBody("file_too_large"))
        return null
    }
    val upload = bytes?.takeIf { it.isNotEmpty() }?.let { raw ->
        val type = DocumentFileType.of(raw) ?: run {
            respond(HttpStatusCode.UnsupportedMediaType, ErrorBody("file_type"))
            return null
        }
        SupplierDocumentService.Upload(raw, type, name)
    }
    val draft = SupplierDocumentDraft(
        kind = fields["kind"], title = fields["title"], reference = fields["reference"], issuer = fields["issuer"],
        issuedOn = fields["issuedOn"], expiresOn = fields["expiresOn"], notes = fields["notes"],
    )
    return DocumentForm(draft, upload, removeFile = fields["removeFile"]?.toBooleanStrictOrNull() == true)
}
