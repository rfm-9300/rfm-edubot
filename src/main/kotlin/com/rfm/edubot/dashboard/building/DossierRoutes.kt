package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.DocumentFileType
import com.rfm.edubot.building.DossierItemDraft
import com.rfm.edubot.building.DossierService
import com.rfm.edubot.building.DossierStore
import com.rfm.edubot.building.api.DossierAddedDto
import com.rfm.edubot.building.api.dossierDto
import com.rfm.edubot.building.api.dossierItemDtos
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
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray

/**
 * `/building/projects/{id}/dossier` and `/building/dossier/{id}`: the final dossier of a project, the list of papers it
 * must hold (as-built drawings, test reports, certificates, manuals, warranties…) put together during the work. Each
 * paper is missing or received, with or without its file; the list exports as an index PDF and as a ZIP with the files.
 * It is a tab of the project's record, so it needs the Projects module.
 */
internal object DossierRoutes : DashboardFeature(DashboardModules.PROJECTS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/dossier") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.dossierDto(id))
            }
            post("/projects/{id}/dossier") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                val form = call.receiveDossierForm() ?: return@post
                call.respondOutcome(b.dossier.create(project.id, form.draft, form.upload, b.tenant.slug, b.stamp), HttpStatusCode.Created) {
                    b.records.dossierItemDtos(listOf(it)).single()
                }
            }
            // Adds the papers a final dossier usually holds that the list doesn't have yet.
            post("/projects/{id}/dossier/usual") {
                val b = deps.building(call)
                val id = call.idParam("id")
                call.respondOutcome(b.dossier.addUsual(id, b.tenant.locale, b.stamp)) { DossierAddedDto(it, b.records.dossierDto(id)) }
            }
            patch("/dossier/{itemId}") {
                val b = deps.building(call)
                val id = call.idParam("itemId")
                val form = call.receiveDossierForm() ?: return@patch
                call.respondOutcome(b.dossier.update(id, form.draft, form.upload, form.removeFile, b.tenant.slug, b.stamp)) {
                    b.records.dossierItemDtos(listOf(it)).single()
                }
            }
            delete("/dossier/{itemId}") {
                val b = deps.building(call)
                b.dossier.delete(call.idParam("itemId")) ?: return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }
            get("/dossier/{itemId}/file") {
                val b = deps.building(call)
                val file = b.records.dossier.findById(call.idParam("itemId"))?.file ?: return@get call.respond(HttpStatusCode.NotFound)
                val bytes = b.dossier.bytes(file) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Inline.withParameter(ContentDisposition.Parameters.FileName, file.name).toString())
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                // The type came from the file's first bytes when it was uploaded; the browser must not guess another.
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respondBytes(bytes, ContentType.parse(file.contentType))
            }
            get("/projects/{id}/dossier/pdf") {
                val b = deps.building(call)
                val document = b.documents.dossierIndex(call.idParam("id"), b.template, b.tenant.locale, b.stamp) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondPdf(document)
            }
            // The index and every file kept, streamed one file at a time.
            get("/projects/{id}/dossier/zip") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, "dossier-${project.number}.zip").toString())
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respondOutputStream(ContentType.Application.Zip) {
                    b.documents.dossierZip(project.id, b.template, b.tenant.locale, b.stamp, this) { b.dossier.bytes(it) }
                }
            }
        }
    }
}

/** What a paper's form sends: the fields, the file when there is one and `removeFile` when the file was taken away. */
internal class DossierForm(val draft: DossierItemDraft, val upload: DossierService.Upload?, val removeFile: Boolean)

/**
 * The paper the browser sends as a multipart form: its fields, and the `file` part (a PDF, a JPEG or a PNG of at most
 * [DossierStore.MAX_BYTES]). Null after answering why not: too large (413) or not one of those (415). The type is read from
 * the first bytes; the name and type the browser gives are not trusted.
 */
internal suspend fun ApplicationCall.receiveDossierForm(): DossierForm? {
    var bytes: ByteArray? = null
    var name: String? = null
    var tooLarge = false
    val fields = mutableMapOf<String, String>()
    receiveMultipart().forEachPart { part ->
        when (part) {
            is PartData.FileItem -> if (part.name == "file") {
                name = part.originalFileName
                val read = part.provider().readRemaining(DossierStore.MAX_BYTES + 1L).readByteArray()
                if (read.size > DossierStore.MAX_BYTES) tooLarge = true else bytes = read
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
        DossierService.Upload(raw, type, name)
    }
    val draft = DossierItemDraft(
        title = fields["title"], category = fields["category"], required = fields["required"]?.toBooleanStrictOrNull(),
        supplierId = fields["supplierId"], receivedOn = fields["receivedOn"], notes = fields["notes"],
    )
    return DossierForm(draft, upload, removeFile = fields["removeFile"]?.toBooleanStrictOrNull() == true)
}
